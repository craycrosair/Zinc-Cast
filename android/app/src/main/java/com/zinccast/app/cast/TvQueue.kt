package com.zinccast.app.cast

import com.zinccast.app.core.queue.MediaQueue
import com.zinccast.app.core.queue.QueueItem
import com.zinccast.app.core.queue.QueueKind
import com.zinccast.app.core.queue.QueueResult
import com.zinccast.app.player.QueuePlayback

/**
 * Which queue plays on the TV. A queue goes on there as it does on the phone: when an item ends,
 * the next one is cast. It ends as soon as anything else is cast. Pure; the activity casts.
 */
class TvQueue {
    /** The item on the TV, or null if what plays there is from no queue. */
    var item: QueueItem? = null; private set
    val kind: QueueKind? get() = item?.kind

    /** Where the TV was when it last played. */
    private var last: Long = 0
    private var length: Long? = null

    fun began(item: QueueItem) { this.item = item; last = 0; length = null }

    /** Something is cast: the queue goes on only if that is its own item. */
    fun casting(url: String) { if (item?.uri != url) item = null }

    fun clear() { item = null }

    fun played(positionMs: Long, durationMs: Long?) {
        last = positionMs
        length = durationMs?.takeIf { it > 0 } ?: length
    }

    /**
     * The TV stopped: did the item end by itself? Somebody who presses Stop on the TV's own remote
     * in the middle doesn't want the next one. Without a known length nobody can tell.
     */
    fun endedByItself(): Boolean {
        val length = length ?: item?.durationMs?.takeIf { it > 0 } ?: return false
        return length - last <= maxOf(NEAR_END_MS, length / 50)
    }

    /** The queue after its item ended, and what to cast now; null if [q] has moved on or is over. */
    fun next(q: MediaQueue): Pair<MediaQueue, QueueItem>? {
        if (!QueuePlayback.isPlaying(q, item?.entryId)) return null
        val (after, step) = QueuePlayback.ended(q)
        return (step as? QueuePlayback.Step.Open)?.let { after to it.item }
    }

    /** What would be cast next. */
    fun upcoming(q: MediaQueue?): QueueItem? = q?.let { next(it)?.second }

    /** [next] as an operation on the stored queue; [take] gets the item. */
    fun advance(take: (QueueItem) -> Unit): (MediaQueue) -> QueueResult = { q ->
        next(q)?.let { (after, item) -> take(item); QueueResult.Ok(after) }
            ?: QueueResult.Rejected(QueueResult.Reason.NO_CHANGE)
    }

    companion object {
        /** A TV is asked every two seconds and may stop a little before the last frame. */
        const val NEAR_END_MS = 10_000L
    }
}
