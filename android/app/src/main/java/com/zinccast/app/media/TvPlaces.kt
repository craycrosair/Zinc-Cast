package com.zinccast.app.media

import com.zinccast.app.ZincApplication
import com.zinccast.app.player.PlaybackKeys
import com.zinccast.app.player.PlaybackMemory
import com.zinccast.core.PlaybackStatus
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Writes down where the TV is in a video, into the same memory as the phone player's place, so either
 * one can go on there. The main screen does it while it exists, because it knows most about the cast;
 * after the app was swiped away, the service that still feeds the TV does. Main thread.
 */
class TvPlaces(private val app: ZincApplication) {
    /** The main screen that takes care of it, if there is one. */
    var screen: Any? = null
    private var last = 0L

    fun remember(video: String, positionMs: Long, durationMs: Long, now: Long) {
        val memory = PlaybackMemory.shared(app)
        app.launchInApp { // also when the screen goes away right now
            withContext(Dispatchers.IO) {
                memory.load()
                memory.place(PlaybackKeys.of(video), positionMs, durationMs, now)
                memory.save()
            }
        }
    }

    /** From the service: only without a screen, and not for live channels (no length), songs and photos. */
    fun fromService(status: PlaybackStatus) {
        val now = System.currentTimeMillis()
        if (screen != null || now - last < 5_000) return
        val video = app.phoneShares.stableUrl(status.mediaUrl) ?: return
        val length = status.durationMs?.toLong() ?: 0
        val at = status.positionMs.toLong()
        if (at <= 0 || length <= 0 || video.startsWith("file:") || "/audio/" in video) return
        last = now
        remember(video, at, length, now)
    }
}
