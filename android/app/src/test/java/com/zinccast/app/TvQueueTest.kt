package com.zinccast.app

import com.zinccast.app.cast.TvQueue
import com.zinccast.app.core.queue.MediaQueue
import com.zinccast.app.core.queue.QueueItem
import com.zinccast.app.core.queue.QueueKind
import com.zinccast.app.core.queue.QueueResult
import com.zinccast.app.core.queue.RepeatMode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TvQueueTest {
    private fun item(id: Long) = QueueItem(id, QueueKind.VIDEOS, "content://media/video/$id", "Video $id", "video/mp4", 600_000, id)
    private val items = (1L..3L).map(::item)
    private fun queue(at: Int, repeat: RepeatMode = RepeatMode.OFF) =
        MediaQueue(QueueKind.VIDEOS, items, currentIndex = at, nextEntryId = 4, repeat = repeat)

    @Test fun theNextItemFollowsWhenOneEnds() {
        val tv = TvQueue().apply { began(items[0]) }
        tv.played(596_000, 600_000)
        assertTrue(tv.endedByItself())
        var next: QueueItem? = null
        val r = tv.advance { next = it }(queue(0)) as QueueResult.Ok
        assertEquals(items[1], next)
        assertEquals(1, r.queue.currentIndex)
    }

    @Test fun stoppingInTheMiddleIsNoEnd() {
        val tv = TvQueue().apply { began(items[0]) }
        tv.played(300_000, null) // the queue knows the length even if the TV doesn't say it
        assertFalse(tv.endedByItself())
        tv.played(595_000, null)
        assertTrue(tv.endedByItself())
        tv.began(items[1].copy(durationMs = 0))
        tv.played(300_000, null)
        assertFalse("no length, no end", tv.endedByItself())
    }

    @Test fun theLastItemIsTheEndUnlessTheQueueRepeats() {
        val tv = TvQueue().apply { began(items[2]) }
        assertNull(tv.next(queue(2)))
        assertEquals(items[0], tv.next(queue(2, RepeatMode.ALL))?.second)
        assertEquals(items[0], tv.upcoming(queue(2, RepeatMode.ALL)))
    }

    @Test fun aQueueThatMovedOnElsewhereIsLeftAlone() {
        val tv = TvQueue().apply { began(items[0]) }
        assertNull("the phone plays another item of it now", tv.next(queue(1)))
    }

    @Test fun anotherCastEndsTheQueue() {
        val tv = TvQueue().apply { began(items[0]) }
        tv.casting(items[0].uri)
        assertEquals(items[0], tv.item)
        tv.casting("https://site.example/film.mp4")
        assertNull(tv.item)
        assertNull(tv.next(queue(0)))
    }
}
