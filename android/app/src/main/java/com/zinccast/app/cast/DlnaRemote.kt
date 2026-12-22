package com.zinccast.app.cast

import com.zinccast.core.RendererVolume
import com.zinccast.core.ZincException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * Volume and mute of a DLNA TV while its remote is open, with the same rules as a Chromecast's
 * ([RemoteSession]). Main thread only.
 *
 * The TV's own reports win, whoever changed it (its remote control included). A TV without a mute
 * control loses the mute button and no error is shown.
 */
class DlnaRemote(
    private val scope: CoroutineScope,
    private val tv: Tv,
    now: () -> Long,
    private val onChange: (RemoteSessionState) -> Unit,
    /** A command that didn't work; the exception is null when the TV gave no answer in time. */
    private val onFailure: (RemoteControl, ZincException?) -> Unit,
) {
    /** The TV this remote was opened for. */
    interface Tv {
        /** False once another TV is the target: its volume must not be shown or changed here. */
        fun isTarget(): Boolean
        suspend fun volume(): Int
        suspend fun muted(): Boolean
        suspend fun setVolume(percent: Int)
        suspend fun setMuted(on: Boolean)
        fun changes(): Changes
    }

    /** The TV's reports; [stop] ends the subscription and makes a waiting [next] return null. */
    interface Changes {
        suspend fun next(): RendererVolume?
        fun stop()
    }

    private var reading = ReceiverReading()
    private var lastError: ZincException? = null
    private var reported: RemoteControl? = null
    private var deadline: Job? = null
    private var jobs: Job? = null

    private val port = object : RemoteSession.Port {
        override fun send(ticket: RemoteSession.Ticket): Boolean {
            if (!tv.isTarget()) return false
            launch { perform(ticket) }
            return true
        }
        override fun refresh() = Unit // the open subscription reports by itself
        override fun schedule(delayMs: Long) {
            deadline?.cancel()
            deadline = launch { delay(delayMs); session.onDeadline() }
        }
    }
    private val session: RemoteSession = RemoteSession(port, now, ::changed)

    val state: RemoteSessionState get() = session.state

    /** Reads the TV once, then follows its reports until [close]. */
    fun open(name: String?) {
        if (jobs != null) return
        val parent = Job(scope.coroutineContext[Job])
        jobs = parent
        session.attach(this, name, reading)
        launch {
            // Subscribed before the first read, so no change in between is missed.
            val changes = tv.changes()
            try {
                val volume = ask { tv.volume() }
                if (volume != null) update(reading.copy(volumePercent = volume))
                readMute()
                while (true) {
                    val v = changes.next() ?: break
                    update(reading.copy(
                        volumePercent = v.volume?.toInt() ?: reading.volumePercent,
                        muted = if (reading.muteControl == Capability.UNAVAILABLE) null else v.muted ?: reading.muted,
                    ))
                }
            } finally {
                changes.stop()
            }
        }
    }

    /** Ends the subscription and drops commands still on their way. */
    fun close() {
        val open = jobs ?: return
        jobs = null
        open.cancel()
        session.detach()
    }

    fun setVolume(percent: Int) = session.submit(RemoteSession.Command.Volume(percent.coerceIn(0, 100)))
    fun setMuted(on: Boolean) = session.submit(RemoteSession.Command.Mute(on))

    private suspend fun readMute() {
        try {
            val m = tv.muted()
            update(reading.copy(muted = m, muteControl = Capability.AVAILABLE))
        } catch (e: ZincException) {
            // Any other error: not known yet, a later report may still say it.
            if (saysNoMute(e)) withoutMute()
        }
    }

    private suspend fun perform(ticket: RemoteSession.Ticket) {
        try {
            when (val c = ticket.command) {
                is RemoteSession.Command.Volume -> {
                    tv.setVolume(c.percent)
                    update(reading.copy(volumePercent = c.percent))
                }
                is RemoteSession.Command.Mute -> {
                    tv.setMuted(c.on)
                    update(reading.copy(muted = c.on, muteControl = Capability.AVAILABLE))
                }
                else -> Unit // playback commands go straight to the engine
            }
            session.onResult(ticket, true)
        } catch (e: CancellationException) {
            throw e
        } catch (e: ZincException) {
            if (ticket.command is RemoteSession.Command.Mute && saysNoMute(e)) {
                withoutMute()
                session.onResult(ticket, true)
                return
            }
            lastError = e
            session.onResult(ticket, false)
            lastError = null
        }
    }

    /** The first time, a TV answers "no such action" (401 or 602) itself; after that the core knows. */
    private fun saysNoMute(e: ZincException) =
        e is ZincException.InvalidState || (e is ZincException.SoapFault && (e.upnpCode == 401u || e.upnpCode == 602u))

    private fun withoutMute() = update(reading.copy(muted = null, muteControl = Capability.UNAVAILABLE))

    private fun update(r: ReceiverReading) {
        reading = r
        session.onReading(this, r)
    }

    private fun changed(s: RemoteSessionState) {
        if (jobs == null) return
        onChange(s)
        val failed = s.failed
        if (failed != null && failed != reported) onFailure(failed, lastError)
        reported = failed
    }

    private suspend fun <T> ask(read: suspend () -> T): T? = try { read() } catch (_: ZincException) { null }

    private fun launch(block: suspend CoroutineScope.() -> Unit): Job? = jobs?.let { scope.launch(it, block = block) }
}
