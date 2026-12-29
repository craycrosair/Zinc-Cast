package com.zinccast.app.core

import android.content.Context
import android.os.SystemClock
import com.zinccast.app.model.LocalVideo
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** The videos on this phone as last seen, for Home, the search and what plays next. */
object PhoneVideos {
    class Shelf(val videos: List<LocalVideo>, val library: VideoSeries.Library, internal val at: Long)

    @Volatile var shelf: Shelf? = null
        private set

    /** Videos scanned anyway. Not on the main thread: names are read for series. */
    fun seen(videos: List<LocalVideo>): Shelf =
        Shelf(videos, VideoSeries.group(videos), SystemClock.elapsedRealtime()).also { shelf = it }

    /** Null without access to videos; what was seen before if the phone can't be asked now. */
    suspend fun load(context: Context, maxAgeMs: Long = MAX_AGE_MS): Shelf? {
        if (!LocalMedia.hasPermission(context)) { shelf = null; return null }
        shelf?.takeIf { SystemClock.elapsedRealtime() - it.at < maxAgeMs }?.let { return it }
        return try {
            val videos = LocalMedia.scan(context)
            withContext(Dispatchers.Default) { seen(videos) }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            shelf
        }
    }

    private const val MAX_AGE_MS = 30_000L
}
