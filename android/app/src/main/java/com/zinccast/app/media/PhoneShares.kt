package com.zinccast.app.media

import androidx.annotation.MainThread
import com.zinccast.core.PlaybackState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * What the engine's local media server shares from this phone, kept for the whole process
 * (Batch D: DL-30, DL-31, DL-32).
 *
 * The server shares one file (or one live relay) at a time and `stopSharing` ends whatever is
 * shared, so every conditional revoke goes through here:
 * - a timer or handler ends only the share it watched ([revokeIfCurrent]), never a newer one;
 * - while another cast is in flight ([beginCast]/[endCast]) nobody else revokes: that cast may
 *   already have replaced the share in the engine without having recorded it yet. A revoke
 *   blocked this way is remembered and carried out when the last cast in flight ends, if the
 *   watched share is still the current one (the newer cast didn't replace it);
 * - the served URL → phone URI mapping of the last phone-file share outlives the share and the
 *   Activity, so replay, Undo and history re-share the file instead of casting a dead URL.
 *
 * Main-thread confined: MainActivity and LocalCastService both use it from Main.
 */
@MainThread
class PhoneShares(private val backend: Backend) {

    /** The engine calls used here (an interface so the JVM tests run without the engine). */
    interface Backend {
        fun stopSharing()
        fun isSharing(): Boolean
    }

    /** A phone file served at [servedUrl] (one-time token) for the stable [phoneUri]. */
    data class Share(val servedUrl: String, val phoneUri: String)

    enum class Revoke {
        /** The watched share was current and has been ended. */
        REVOKED,
        /** Another cast is in flight; the revoke runs when it ends, if still due. */
        DEFERRED,
        /** The watched share is gone or was replaced; nothing ended. */
        NOT_CURRENT,
    }

    /** The phone file shared now; null when none (a live relay may still be shared). */
    var current: Share? = null
        private set

    /** Recent phone-file shares, kept after they end (mapping only, never served), newest last. */
    private val history = object : LinkedHashMap<String, String>() {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, String>?) = size > HISTORY
    }

    private var nextCast = 0L
    private val inFlight = LinkedHashSet<Long>()

    /** Revokes blocked by a cast in flight: the watched served URL, or [RELAY] for a live relay. */
    private val deferred = LinkedHashSet<String>()

    val castInFlight: Boolean get() = inFlight.isNotEmpty()

    /** Call before a cast that may create or replace a share; pass the token to [endCast]. */
    fun beginCast(): Long = (++nextCast).also { inFlight += it }

    /**
     * The cast [token] has ended (success, failure or cancellation). Idempotent. Returns true if
     * a deferred revoke ended a share (the caller then releases LocalCastService).
     */
    fun endCast(token: Long): Boolean {
        if (!inFlight.remove(token) || inFlight.isNotEmpty()) return false
        val due = deferred.toList()
        deferred.clear()
        return due.map { revokeIfCurrent(it.takeUnless { w -> w == RELAY }) }.any { it == Revoke.REVOKED }
    }

    /** The engine now serves [phoneUri] at [servedUrl] (it replaced any earlier share). */
    fun record(servedUrl: String, phoneUri: String) {
        current = Share(servedUrl, phoneUri)
        history.remove(servedUrl)
        history[servedUrl] = phoneUri
    }

    /** Whether [url] is the served URL of the phone file shared right now. */
    fun isLive(url: String?): Boolean = url != null && current?.servedUrl == url

    /** Whether [url] is the served URL of a recent phone-file share, current or ended. */
    fun isServedPhoneFile(url: String?): Boolean = url != null && history.containsKey(url)

    /** The stable phone URI behind a served URL (current or a recent share); other URLs unchanged. */
    fun stableUrl(url: String?): String? = if (url == null) null else history[url] ?: url

    /**
     * Ends the share [watched] (a served URL; null = a live relay, no phone file) if it is still
     * the current one. [byCast] is the caller's own cast token, so a cast can end the share it
     * created itself while it is in flight; any other cast in flight defers the revoke.
     */
    fun revokeIfCurrent(watched: String?, byCast: Long? = null): Revoke {
        if (current?.servedUrl != watched) return Revoke.NOT_CURRENT
        if (watched == null && !backend.isSharing()) return Revoke.NOT_CURRENT
        if (inFlight.any { it != byCast }) {
            deferred += watched ?: RELAY
            return Revoke.DEFERRED
        }
        backend.stopSharing()
        current = null
        return Revoke.REVOKED
    }

    /** Ends whatever is shared (the target changes, the user stops, a non-phone cast starts). */
    fun stopAll() {
        if (current != null || backend.isSharing()) backend.stopSharing()
        current = null
        deferred.clear()
    }

    /** The newest cast took the place of whatever was shared before: what was still to be ended is gone. */
    fun replaced() { deferred.clear() }

    private companion object {
        const val RELAY = "\u0000relay"
        /** Served URLs remembered after their share ends (status, Undo and history lag behind). */
        const val HISTORY = 16
    }
}

/**
 * LocalCastService's idle rule, apart from Android so the JVM tests can drive it (DL-32).
 *
 * Each cast is one [watch] generation. When the TV stops playing (any state but playing, paused
 * or loading) for [graceMs] — Undo and "Play again" still work in that window — the watched share
 * is revoked through [PhoneShares.revokeIfCurrent], so a newer share is never ended. While a cast
 * is in flight the verdict waits ([retryMs] steps); [onDone] runs once the share is ended or gone.
 * A TV that stopped answering gets [lostGraceMs].
 */
@MainThread
class ShareIdleWatch(
    private val scope: CoroutineScope,
    private val shares: PhoneShares,
    private val graceMs: Long,
    private val retryMs: Long,
    /** For a TV that stopped answering, which is not the same as one that stopped playing. */
    private val lostGraceMs: Long = graceMs,
    private val onDone: () -> Unit,
) {
    private var generation = Long.MIN_VALUE
    private var watched: String? = null
    private var idleJob: Job? = null
    private var isLost = false

    /** The served URL being watched (null = a live relay or nothing). */
    val watchedUrl: String? get() = watched

    /** Starts watching cast [generation] serving [servedUrl]; a new generation restarts the timer. */
    fun watch(generation: Long, servedUrl: String?): Boolean {
        if (generation == this.generation) return false
        this.generation = generation
        watched = servedUrl
        cancel()
        return true
    }

    fun onState(state: PlaybackState) {
        when (state) {
            PlaybackState.PLAYING, PlaybackState.PAUSED, PlaybackState.LOADING -> cancel()
            else -> {
                val lost = state == PlaybackState.UNKNOWN
                if (idleJob != null && lost == isLost) return
                // It answers again and has stopped: now the short time counts. Lost after it had stopped: still that.
                if (idleJob != null && lost) return
                cancel()
                isLost = lost
                end(if (lost) lostGraceMs else graceMs)
            }
        }
    }

    private fun end(after: Long) {
        idleJob = scope.launch {
            delay(after)
            while (true) {
                val r = shares.revokeIfCurrent(watched)
                if (r == PhoneShares.Revoke.REVOKED) break
                if (r == PhoneShares.Revoke.NOT_CURRENT && !shares.castInFlight) break
                delay(retryMs)
            }
            idleJob = null
            onDone()
        }
    }

    fun cancel() {
        idleJob?.cancel()
        idleJob = null
    }
}

/**
 * Stops a service unless a newer start is already queued. A plain stop would drop that start: the
 * new cast would lose its keep-alive, and Android expects startForeground for it.
 */
class LatestStart(private val stopAlways: () -> Unit, private val stopIfLatest: (Int) -> Unit) {
    private var latest = 0

    fun onStart(startId: Int) { latest = startId }

    /** Android itself compares: a start it has queued has a higher id than the latest one seen here. */
    fun stop() { if (latest == 0) stopAlways() else stopIfLatest(latest) }
}
