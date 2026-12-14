package com.zinccast.app

import com.zinccast.app.core.queue.MediaQueue
import com.zinccast.app.core.queue.QueueItem
import com.zinccast.app.core.queue.QueueKind
import com.zinccast.app.core.queue.QueueOps
import com.zinccast.app.core.queue.QueueResult
import com.zinccast.app.core.queue.RepeatMode
import com.zinccast.app.player.PlaybackRequest
import com.zinccast.app.player.QueuePlayback
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class QueuePlaybackTest {

    private fun videoItem(index: Int, title: String = "Video $index", durationMs: Long = 60_000L) = QueueItem(
        entryId = 0L,
        kind = QueueKind.VIDEOS,
        uri = "content://media/external/video/media/$index",
        title = title,
        mime = "video/mp4",
        durationMs = durationMs,
        mediaId = index.toLong(),
    )

    private fun queueOf(
        count: Int,
        repeat: RepeatMode = RepeatMode.OFF,
        durationMs: Long = 60_000L,
    ): MediaQueue {
        var q = MediaQueue(QueueKind.VIDEOS)
        if (count > 0) {
            val items = (1..count).map { videoItem(it, durationMs = durationMs) }
            q = (QueueOps.addAll(q, items) as QueueResult.Ok).queue
        }
        if (repeat != RepeatMode.OFF) {
            q = (QueueOps.setRepeat(q, repeat) as QueueResult.Ok).queue
        }
        return q
    }

    @Test
    fun startOnEmptyAndNonEmpty() {
        val empty = queueOf(0)
        assertEquals(QueuePlayback.Step.Stop, QueuePlayback.start(empty))

        val q0 = queueOf(2)
        val q1 = (QueueOps.next(q0) as QueueResult.Ok).queue
        val qPos = (QueueOps.setPosition(q1, 14_500L) as QueueResult.Ok).queue

        assertEquals(
            QueuePlayback.Step.Open(qPos.items[1], 14_500L),
            QueuePlayback.start(qPos),
        )
    }

    @Test
    fun endedMidQueueAtEndOffAndAtEndAll() {
        val qStart = (QueueOps.setPosition(queueOf(3), 8_000L) as QueueResult.Ok).queue
        val (qAfterFirst, step1) = QueuePlayback.ended(qStart)
        assertEquals(0, qStart.currentIndex)
        assertEquals(8_000L, qStart.positionMs)
        assertEquals(1, qAfterFirst.currentIndex)
        assertEquals(0L, qAfterFirst.positionMs)
        assertEquals(QueuePlayback.Step.Open(qStart.items[1], 0L), step1)

        val qLast = (QueueOps.next(qAfterFirst) as QueueResult.Ok).queue
        assertEquals(2, qLast.currentIndex)
        val (qStopped, stopStep) = QueuePlayback.ended(qLast)
        assertSame(qLast, qStopped)
        assertEquals(QueuePlayback.Step.Stop, stopStep)
        assertEquals(2, qLast.currentIndex)

        val qAll = (QueueOps.setRepeat(qLast, RepeatMode.ALL) as QueueResult.Ok).queue
        val (qWrapped, wrapStep) = QueuePlayback.ended(qAll)
        assertEquals(2, qAll.currentIndex)
        assertEquals(0, qWrapped.currentIndex)
        assertEquals(0L, qWrapped.positionMs)
        assertEquals(QueuePlayback.Step.Open(qAll.items[0], 0L), wrapStep)
    }

    @Test
    fun skipForwardAndBackAtEdgesWithOffAndAll() {
        val q0 = (QueueOps.setPosition(queueOf(2), 5_000L) as QueueResult.Ok).queue
        val (backAtStart, backStep) = QueuePlayback.skip(q0, forward = false)
        assertSame(q0, backAtStart)
        assertEquals(QueuePlayback.Step.Nothing, backStep)

        val (q1, nextStep) = QueuePlayback.skip(q0, forward = true)
        assertEquals(0, q0.currentIndex)
        assertEquals(5_000L, q0.positionMs)
        assertEquals(1, q1.currentIndex)
        assertEquals(0L, q1.positionMs)
        assertEquals(QueuePlayback.Step.Open(q0.items[1], 0L), nextStep)

        val (fwdAtEnd, fwdStep) = QueuePlayback.skip(q1, forward = true)
        assertSame(q1, fwdAtEnd)
        assertEquals(QueuePlayback.Step.Nothing, fwdStep)

        val (qBack, prevStep) = QueuePlayback.skip(q1, forward = false)
        assertEquals(1, q1.currentIndex)
        assertEquals(0, qBack.currentIndex)
        assertEquals(0L, qBack.positionMs)
        assertEquals(QueuePlayback.Step.Open(q1.items[0], 0L), prevStep)

        val qAll0 = (QueueOps.setRepeat(q0, RepeatMode.ALL) as QueueResult.Ok).queue
        val (qAllLast, wrapBackStep) = QueuePlayback.skip(qAll0, forward = false)
        assertEquals(0, qAll0.currentIndex)
        assertEquals(1, qAllLast.currentIndex)
        assertEquals(0L, qAllLast.positionMs)
        assertEquals(QueuePlayback.Step.Open(qAll0.items[1], 0L), wrapBackStep)

        val (qAllFirst, wrapFwdStep) = QueuePlayback.skip(qAllLast, forward = true)
        assertEquals(1, qAllLast.currentIndex)
        assertEquals(0, qAllFirst.currentIndex)
        assertEquals(0L, qAllFirst.positionMs)
        assertEquals(QueuePlayback.Step.Open(qAllLast.items[0], 0L), wrapFwdStep)

        val singleAll = queueOf(1, RepeatMode.ALL)
        val (sNextQ, sNextStep) = QueuePlayback.skip(singleAll, forward = true)
        val (sPrevQ, sPrevStep) = QueuePlayback.skip(singleAll, forward = false)
        assertSame(singleAll, sNextQ)
        assertSame(singleAll, sPrevQ)
        assertEquals(QueuePlayback.Step.Nothing, sNextStep)
        assertEquals(QueuePlayback.Step.Nothing, sPrevStep)
    }

    @Test
    fun hasNextAndHasPreviousForZeroOneTwoItemsAndBothRepeatModes() {
        for (mode in RepeatMode.entries) {
            val empty = queueOf(0, mode)
            assertFalse(QueuePlayback.hasNext(empty))
            assertFalse(QueuePlayback.hasPrevious(empty))

            val single = queueOf(1, mode)
            assertFalse(QueuePlayback.hasNext(single))
            assertFalse(QueuePlayback.hasPrevious(single))
        }

        val twoOff0 = queueOf(2, RepeatMode.OFF)
        assertTrue(QueuePlayback.hasNext(twoOff0))
        assertFalse(QueuePlayback.hasPrevious(twoOff0))

        val twoOff1 = (QueueOps.next(twoOff0) as QueueResult.Ok).queue
        assertFalse(QueuePlayback.hasNext(twoOff1))
        assertTrue(QueuePlayback.hasPrevious(twoOff1))

        val twoAll0 = queueOf(2, RepeatMode.ALL)
        assertTrue(QueuePlayback.hasNext(twoAll0))
        assertTrue(QueuePlayback.hasPrevious(twoAll0))

        val twoAll1 = (QueueOps.next(twoAll0) as QueueResult.Ok).queue
        assertTrue(QueuePlayback.hasNext(twoAll1))
        assertTrue(QueuePlayback.hasPrevious(twoAll1))
    }

    @Test
    fun toRequestMapsFields() {
        val item = QueueItem(
            entryId = 9L,
            kind = QueueKind.VIDEOS,
            uri = "content://media/external/video/media/99",
            title = "Holiday Trip",
            mime = "video/x-matroska",
            durationMs = 123_456L,
            mediaId = 99L,
        )
        assertEquals(
            PlaybackRequest("content://media/external/video/media/99", "Holiday Trip", "video/x-matroska"),
            QueuePlayback.toRequest(item),
        )

        val noMime = item.copy(mime = null)
        assertEquals(
            PlaybackRequest("content://media/external/video/media/99", "Holiday Trip", null),
            QueuePlayback.toRequest(noMime),
        )
    }

    @Test
    fun startClampsNearEndWhenDurationKnownAndKeepsPositionWhenZero() {
        val qKnown = queueOf(1, durationMs = 60_000L)
        val beforeThreshold = (QueueOps.setPosition(qKnown, 58_999L) as QueueResult.Ok).queue
        assertEquals(
            QueuePlayback.Step.Open(beforeThreshold.items[0], 58_999L),
            QueuePlayback.start(beforeThreshold),
        )

        val atThreshold = (QueueOps.setPosition(qKnown, 59_000L) as QueueResult.Ok).queue
        assertEquals(
            QueuePlayback.Step.Open(atThreshold.items[0], 0L),
            QueuePlayback.start(atThreshold),
        )

        val atEnd = (QueueOps.setPosition(qKnown, 60_000L) as QueueResult.Ok).queue
        assertEquals(
            QueuePlayback.Step.Open(atEnd.items[0], 0L),
            QueuePlayback.start(atEnd),
        )

        val pastEnd = (QueueOps.setPosition(qKnown, 65_000L) as QueueResult.Ok).queue
        assertEquals(
            QueuePlayback.Step.Open(pastEnd.items[0], 0L),
            QueuePlayback.start(pastEnd),
        )

        val shortItem = queueOf(1, durationMs = 500L)
        val shortPos = (QueueOps.setPosition(shortItem, 200L) as QueueResult.Ok).queue
        assertEquals(
            QueuePlayback.Step.Open(shortPos.items[0], 0L),
            QueuePlayback.start(shortPos),
        )

        val unknownDuration = queueOf(1, durationMs = 0L)
        val unknownPos = (QueueOps.setPosition(unknownDuration, 25_000L) as QueueResult.Ok).queue
        assertEquals(
            QueuePlayback.Step.Open(unknownPos.items[0], 25_000L),
            QueuePlayback.start(unknownPos),
        )
    }

    @Test
    fun isPlayingChecksNullEmptyAndCurrentEntryId() {
        val empty = queueOf(0)
        assertFalse(QueuePlayback.isPlaying(empty, null))
        assertFalse(QueuePlayback.isPlaying(empty, 1L))

        val q = queueOf(3)
        val firstId = q.items[0].entryId
        val secondId = q.items[1].entryId
        val thirdId = q.items[2].entryId

        assertFalse(QueuePlayback.isPlaying(q, null))
        assertTrue(QueuePlayback.isPlaying(q, firstId))
        assertFalse(QueuePlayback.isPlaying(q, secondId))
        assertFalse(QueuePlayback.isPlaying(q, 999L))

        val selected = (QueueOps.select(q, thirdId) as QueueResult.Ok).queue
        assertFalse(QueuePlayback.isPlaying(selected, firstId))
        assertTrue(QueuePlayback.isPlaying(selected, thirdId))
    }
}
