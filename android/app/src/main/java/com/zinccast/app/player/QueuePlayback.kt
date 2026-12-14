package com.zinccast.app.player

import com.zinccast.app.core.queue.MediaQueue
import com.zinccast.app.core.queue.QueueItem
import com.zinccast.app.core.queue.QueueOps
import com.zinccast.app.core.queue.QueueResult
import com.zinccast.app.core.queue.RepeatMode

/**
 * Pure playback-transition helper for persistent [MediaQueue] playback.
 * Delegates state transitions to [QueueOps] without mutating inputs.
 */
object QueuePlayback {
    sealed class Step {
        data class Open(val item: QueueItem, val startMs: Long) : Step()
        object Stop : Step()
        object Nothing : Step()
    }

    private const val END_CLAMP_MS = 1_000L

    /**
     * What to open when the player starts in queue mode. Empty → Stop.
     * Starts at 0 when the saved position is within 1 s of a known duration.
     */
    fun start(q: MediaQueue): Step {
        val item = q.current ?: return Step.Stop
        val startMs = if (item.durationMs > 0L && q.positionMs >= item.durationMs - END_CLAMP_MS) 0L else q.positionMs
        return Step.Open(item, startMs)
    }

    /** True when [entryId] matches [q]'s current item. */
    fun isPlaying(q: MediaQueue, entryId: Long?): Boolean =
        entryId != null && q.current?.entryId == entryId

    /** After the current item ended: onEnded → Open(next, 0); NO_CHANGE (end, repeat OFF) → Stop. */
    fun ended(q: MediaQueue): Pair<MediaQueue, Step> {
        return when (val result = QueueOps.onEnded(q)) {
            is QueueResult.Ok -> {
                val item = result.queue.current
                if (item != null) result.queue to Step.Open(item, 0L) else q to Step.Stop
            }
            is QueueResult.Rejected -> q to Step.Stop
        }
    }

    /** User next/previous: Open(target, 0) or Nothing when there is none. */
    fun skip(q: MediaQueue, forward: Boolean): Pair<MediaQueue, Step> {
        val allowed = if (forward) hasNext(q) else hasPrevious(q)
        if (!allowed) return q to Step.Nothing
        val result = if (forward) QueueOps.next(q) else QueueOps.previous(q)
        return when (result) {
            is QueueResult.Ok -> {
                val item = result.queue.current
                if (item != null) result.queue to Step.Open(item, 0L) else q to Step.Nothing
            }
            is QueueResult.Rejected -> q to Step.Nothing
        }
    }

    fun hasNext(q: MediaQueue): Boolean =
        q.items.size >= 2 && (q.currentIndex in 0 until q.items.lastIndex || (q.repeat == RepeatMode.ALL && q.currentIndex in q.items.indices))

    fun hasPrevious(q: MediaQueue): Boolean =
        q.items.size >= 2 && (q.currentIndex > 0 || (q.repeat == RepeatMode.ALL && q.currentIndex in q.items.indices))

    fun toRequest(item: QueueItem): PlaybackRequest =
        PlaybackRequest(item.uri, item.title, item.mime)
}
