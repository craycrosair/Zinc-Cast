package com.zinccast.app.cast

import kotlin.math.abs

/** What the receiver can do: [UNKNOWN] until it says so, never guessed. */
enum class Capability { UNKNOWN, AVAILABLE, UNAVAILABLE }

/** Whether the TV behind the receiver is on; many receivers never report it. */
enum class Standby { UNKNOWN, ACTIVE, STANDBY }

/** One control of the remote; each has at most one command on its way. */
enum class RemoteControl { PLAY_PAUSE, SEEK, STOP, VOLUME, MUTE }

/** What a receiver reports about itself, read in one go; null or UNKNOWN means it didn't say. */
data class ReceiverReading(
    val volumePercent: Int? = null,
    val muted: Boolean? = null,
    val standby: Standby = Standby.UNKNOWN,
    val volumeControl: Capability = Capability.UNKNOWN,
    val muteControl: Capability = Capability.UNKNOWN,
    val seekControl: Capability = Capability.UNKNOWN,
)

/**
 * Everything the remote shows about the Chromecast session, immutable. [volumePercent] and [muted]
 * are the Chromecast's own, never the phone's; while a command is on its way they hold what the
 * person asked for. [key] names the session: 0 is none, and a new session never reuses a number.
 */
data class RemoteSessionState(
    val key: Long = 0L,
    val connection: ChromecastManager.SessionState = ChromecastManager.SessionState.NONE,
    val deviceName: String? = null,
    val volumePercent: Int? = null,
    val muted: Boolean? = null,
    val standby: Standby = Standby.UNKNOWN,
    val volumeControl: Capability = Capability.UNKNOWN,
    val muteControl: Capability = Capability.UNKNOWN,
    val seekControl: Capability = Capability.UNKNOWN,
    val pending: Set<RemoteControl> = emptySet(),
    /** The control whose last command got no answer or was refused; cleared by its next command. */
    val failed: RemoteControl? = null,
) {
    /** The volume slider is offered only with a level to show and nothing saying it can't change. */
    val showsVolume: Boolean
        get() = connection == ChromecastManager.SessionState.CONNECTED && volumePercent != null && volumeControl != Capability.UNAVAILABLE
    val showsMute: Boolean
        get() = showsVolume && muted != null && muteControl != Capability.UNAVAILABLE
}

/**
 * The remote's state and commands for one Chromecast session at a time. Pure: the Cast SDK sits
 * behind [Port], time behind [now], so the rules run in JVM tests. Main thread only.
 *
 * - One command per control is on its way; a newer one waits and only the newest is sent.
 * - Volume and mute have no reply of their own: the receiver's next report is the answer. Reports
 *   of older values that arrive meanwhile (echoes) don't move the slider.
 * - Every command belongs to the session it was sent to. Answers, timeouts and waiting commands of
 *   an ended or replaced session are dropped.
 */
class RemoteSession(
    private val port: Port,
    private val now: () -> Long,
    private val onChange: (RemoteSessionState) -> Unit,
) {
    sealed interface Command {
        val control: RemoteControl

        data object Play : Command { override val control get() = RemoteControl.PLAY_PAUSE }
        data object Pause : Command { override val control get() = RemoteControl.PLAY_PAUSE }
        data object Stop : Command { override val control get() = RemoteControl.STOP }
        data class Seek(val positionMs: Long) : Command { override val control get() = RemoteControl.SEEK }
        data class Volume(val percent: Int) : Command { override val control get() = RemoteControl.VOLUME }
        data class Mute(val on: Boolean) : Command { override val control get() = RemoteControl.MUTE }
    }

    /** Proof of which command, in which session, an answer belongs to. */
    class Ticket internal constructor(val key: Long, val command: Command, internal val deadlineMs: Long)

    /** The receiver of the session currently attached. */
    interface Port {
        /** Sends [Ticket.command] now; false when it can't be sent. Media commands answer through [onResult]. */
        fun send(ticket: Ticket): Boolean
        /** Asks the receiver for a fresh status report. */
        fun refresh()
        /** Calls [onDeadline] in [delayMs]; one call at a time, a new one replaces the last. */
        fun schedule(delayMs: Long)
    }

    var state = RemoteSessionState()
        private set

    private var session: Any? = null
    private var lastKey = 0L
    private var reading = ReceiverReading()
    private val inFlight = LinkedHashMap<RemoteControl, Ticket>()
    private val waiting = LinkedHashMap<RemoteControl, Command>()

    /** A session is being set up: nothing can be controlled yet. */
    fun connecting(name: String?) {
        dropCommands()
        session = null
        reading = ReceiverReading()
        publish(RemoteSessionState(connection = ChromecastManager.SessionState.CONNECTING, deviceName = name))
    }

    /** [s] is connected (new, resumed or found again after a restart). The same session keeps its [RemoteSessionState.key]. */
    fun attach(s: Any, name: String?, first: ReceiverReading) {
        if (session !== s) {
            dropCommands()
            session = s
            lastKey++
        }
        reading = first
        publish(state.copy(key = lastKey, connection = ChromecastManager.SessionState.CONNECTED, deviceName = name, failed = null))
        port.refresh()
    }

    /** The network dropped; the Cast framework may bring the same session back. */
    fun suspended() {
        if (session == null) return
        dropCommands()
        publish(state.copy(connection = ChromecastManager.SessionState.SUSPENDED, failed = null))
    }

    /** The session ended, failed or was left by the app. */
    fun detach() {
        dropCommands()
        session = null
        reading = ReceiverReading()
        publish(RemoteSessionState())
    }

    /** The receiver of [s] reported something; reports of any other session are ignored. */
    fun onReading(s: Any, r: ReceiverReading) {
        if (session !== s) return
        reading = r
        settle(RemoteControl.VOLUME) { (it as Command.Volume).percent.let { want -> r.volumePercent != null && abs(r.volumePercent - want) <= 1 } }
        settle(RemoteControl.MUTE) { (it as Command.Mute).on == r.muted }
        publish(state)
    }

    /**
     * Sends [c] to the session the person sees, or keeps it as the control's next command. False when
     * no session is connected or the receiver can't do it.
     */
    fun submit(c: Command): Boolean {
        if (session == null || state.connection != ChromecastManager.SessionState.CONNECTED) return false
        if (c is Command.Volume && reading.volumeControl == Capability.UNAVAILABLE) return false
        if (c is Command.Mute && reading.muteControl == Capability.UNAVAILABLE) return false
        if (c is Command.Seek && reading.seekControl == Capability.UNAVAILABLE) return false
        if (c is Command.Stop) waiting.clear()
        if (state.failed == c.control) state = state.copy(failed = null)
        if (inFlight.containsKey(c.control)) waiting[c.control] = c else send(c)
        publish(state)
        return true
    }

    /** The receiver answered a media command. Late or foreign answers change nothing. */
    fun onResult(ticket: Ticket, ok: Boolean) {
        val control = ticket.command.control
        if (inFlight[control] !== ticket) return
        inFlight.remove(control)
        if (!ok) fail(control)
        sendWaiting(control)
        publish(state)
    }

    /** Called by [Port.schedule]: gives up on commands nobody answered, so no control stays stuck. */
    fun onDeadline() {
        val late = inFlight.values.filter { it.deadlineMs <= now() }
        for (t in late) {
            val control = t.command.control
            inFlight.remove(control)
            fail(control)
            sendWaiting(control)
        }
        if (late.isNotEmpty() && session != null) port.refresh()
        publish(state)
    }

    private fun settle(control: RemoteControl, done: (Command) -> Boolean) {
        val t = inFlight[control] ?: return
        if (!done(t.command)) return
        inFlight.remove(control)
        sendWaiting(control)
    }

    private fun send(c: Command) {
        val t = Ticket(lastKey, c, now() + TIMEOUT_MS)
        inFlight[c.control] = t
        if (!port.send(t) && inFlight[c.control] === t) {
            inFlight.remove(c.control)
            fail(c.control)
        }
    }

    private fun sendWaiting(control: RemoteControl) {
        val next = waiting.remove(control) ?: return
        // A newer command follows at once: the older one's failure no longer matters.
        if (state.failed == control) state = state.copy(failed = null)
        send(next)
    }

    private fun fail(control: RemoteControl) { state = state.copy(failed = control) }

    private fun dropCommands() { inFlight.clear(); waiting.clear() }

    private fun publish(base: RemoteSessionState) {
        val volume = (waiting[RemoteControl.VOLUME] ?: inFlight[RemoteControl.VOLUME]?.command) as? Command.Volume
        val mute = (waiting[RemoteControl.MUTE] ?: inFlight[RemoteControl.MUTE]?.command) as? Command.Mute
        val next = base.copy(
            volumePercent = volume?.percent ?: reading.volumePercent,
            muted = mute?.on ?: reading.muted,
            standby = reading.standby,
            volumeControl = reading.volumeControl,
            muteControl = reading.muteControl,
            seekControl = reading.seekControl,
            pending = inFlight.keys.toSet(),
        )
        inFlight.values.minOfOrNull { it.deadlineMs }?.let { port.schedule((it - now()).coerceAtLeast(0L)) }
        if (next == state && lastPublished === state) return
        state = next
        lastPublished = next
        onChange(next)
    }

    private var lastPublished: RemoteSessionState? = null

    companion object {
        /** Longer than a slow Wi-Fi round trip, short enough that a dead control is noticed. */
        const val TIMEOUT_MS = 5_000L
    }
}

/**
 * Numbers the cast target a notification was made for, so a button on an old notification can't
 * control the TV chosen after it. The number changes whenever the target does.
 */
class TargetEpoch {
    private var target: String? = null
    var current = 0
        private set

    fun of(targetKey: String?): Int {
        if (targetKey != target) { target = targetKey; current++ }
        return current
    }

    /** True when a control made for [epoch] may still act. */
    fun accepts(epoch: Int): Boolean = target != null && epoch == current
}
