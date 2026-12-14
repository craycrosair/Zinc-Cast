package com.zinccast.app

import com.zinccast.app.core.queue.MediaQueue
import com.zinccast.app.core.queue.QueueItem
import com.zinccast.app.core.queue.QueueKind
import com.zinccast.app.core.queue.QueueOps
import com.zinccast.app.core.queue.QueueResult
import com.zinccast.app.core.queue.RepeatMode
import com.zinccast.app.media.MusicLogic
import com.zinccast.app.media.MusicUiState
import com.zinccast.app.media.PendingCommandBuffer
import com.zinccast.app.media.PendingMusicCommand
import com.zinccast.app.media.PreviousAction
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MusicPlaybackLogicTest {

    private fun musicItem(index: Int, durationMs: Long = 180_000L) = QueueItem(
        entryId = 0L,
        kind = QueueKind.MUSIC,
        uri = "content://media/external/audio/media/$index",
        title = "Song $index",
        mime = "audio/mpeg",
        durationMs = durationMs,
        mediaId = index.toLong(),
    )

    private fun queueOf(
        count: Int,
        repeat: RepeatMode = RepeatMode.OFF,
        durationMs: Long = 180_000L,
    ): MediaQueue {
        var q = MediaQueue(QueueKind.MUSIC, repeat = repeat)
        if (count > 0) {
            val items = (1..count).map { musicItem(it, durationMs = durationMs) }
            q = (QueueOps.addAll(q, items) as QueueResult.Ok).queue
        }
        return q
    }

    @Test
    fun restoredState_emptyQueueIsIdle() {
        val empty = queueOf(0, repeat = RepeatMode.ALL)
        val state = MusicLogic.restoredState(empty)

        assertEquals(MusicUiState.Phase.IDLE, state.phase)
        assertNull(state.item)
        assertEquals(0L, state.positionMs)
        assertEquals(0L, state.durationMs)
        assertEquals(RepeatMode.ALL, state.repeat)
        assertFalse(state.hasNext)
        assertFalse(state.hasPrevious)
        assertNull(state.error)
    }

    @Test
    fun restoredState_withItemRestoresPositionAndRepeat() {
        val q0 = queueOf(3, repeat = RepeatMode.ALL, durationMs = 200_000L)
        val q1 = (QueueOps.next(q0) as QueueResult.Ok).queue
        val qPos = (QueueOps.setPosition(q1, 45_000L) as QueueResult.Ok).queue

        val state = MusicLogic.restoredState(qPos)

        assertEquals(MusicUiState.Phase.RESTORED, state.phase)
        assertEquals(qPos.items[1], state.item)
        assertEquals(45_000L, state.positionMs)
        assertEquals(200_000L, state.durationMs)
        assertEquals(RepeatMode.ALL, state.repeat)
        assertTrue(state.hasNext)
        assertTrue(state.hasPrevious)
    }

    @Test
    fun restoredState_clampsPositionToKnownDuration() {
        val q = (QueueOps.setPosition(queueOf(1, durationMs = 120_000L), 150_000L) as QueueResult.Ok).queue
        val state = MusicLogic.restoredState(q)

        assertEquals(MusicUiState.Phase.RESTORED, state.phase)
        assertEquals(120_000L, state.positionMs)
        assertEquals(120_000L, state.durationMs)
        assertFalse(state.hasNext)
        assertFalse(state.hasPrevious)
    }

    @Test
    fun previousAction_restartsOnlyStrictlyAboveThreeSeconds() {
        assertEquals(PreviousAction.PREVIOUS, MusicLogic.previousAction(-100L))
        assertEquals(PreviousAction.PREVIOUS, MusicLogic.previousAction(0L))
        assertEquals(PreviousAction.PREVIOUS, MusicLogic.previousAction(2_999L))
        assertEquals(PreviousAction.PREVIOUS, MusicLogic.previousAction(3_000L))
        assertEquals(PreviousAction.RESTART, MusicLogic.previousAction(3_001L))
        assertEquals(PreviousAction.RESTART, MusicLogic.previousAction(30_000L))
    }

    @Test
    fun shouldPersist_respectsIntervalAndNegativeLastSaved() {
        assertTrue(MusicLogic.shouldPersist(-1L, 0L))
        assertFalse(MusicLogic.shouldPersist(0L, 4_999L))
        assertTrue(MusicLogic.shouldPersist(0L, 5_000L))
        assertFalse(MusicLogic.shouldPersist(1_000L, 5_999L))
        assertTrue(MusicLogic.shouldPersist(1_000L, 6_000L))
        assertTrue(MusicLogic.shouldPersist(1_000L, 9_500L))
        assertTrue(MusicLogic.shouldPersist(1_000L, 3_000L, intervalMs = 2_000L))
        assertFalse(MusicLogic.shouldPersist(5_000L, 4_000L))
    }

    @Test
    fun shuffled_isDeterministicAndValidPermutation() {
        val input = (1..20).toList()
        val a = MusicLogic.shuffled(input, seed = 42L)
        val b = MusicLogic.shuffled(input, seed = 42L)
        val c = MusicLogic.shuffled(input, seed = 99L)

        assertEquals(a, b)
        assertNotEquals(a, c)
        assertNotEquals(input, a)
        assertEquals(input.size, a.size)
        assertEquals(input.sorted(), a.sorted())
    }

    @Test
    fun shuffled_placesRequestedStartItemFirstDeterministically() {
        val input = (0..11).toList()
        val a = MusicLogic.shuffled(input, seed = 1234L, startIndex = 5)
        val b = MusicLogic.shuffled(input, seed = 1234L, startIndex = 5)

        assertEquals(5, a.first())
        assertEquals(a, b)
        assertEquals(input.size, a.size)
        assertEquals(input.sorted(), a.sorted())

        assertEquals(emptyList<Int>(), MusicLogic.shuffled(emptyList<Int>(), seed = 1L))
        assertEquals(listOf(7), MusicLogic.shuffled(listOf(7), seed = 1L, startIndex = 0))
    }

    @Test
    fun progressFraction_handlesZeroDurationNegativeAndOverrun() {
        assertEquals(0f, MusicLogic.progressFraction(0L, 0L), 0.0001f)
        assertEquals(0f, MusicLogic.progressFraction(5_000L, 0L), 0.0001f)
        assertEquals(0f, MusicLogic.progressFraction(5_000L, -100L), 0.0001f)
        assertEquals(0f, MusicLogic.progressFraction(-50L, 1_000L), 0.0001f)
        assertEquals(0.25f, MusicLogic.progressFraction(250L, 1_000L), 0.0001f)
        assertEquals(1f, MusicLogic.progressFraction(1_000L, 1_000L), 0.0001f)
        assertEquals(1f, MusicLogic.progressFraction(2_500L, 1_000L), 0.0001f)
    }

    @Test
    fun shouldBeForeground_keepsForegroundOnBufferingAndTransientFocusLoss() {
        assertTrue(MusicLogic.shouldBeForeground(playWhenReady = true, MusicUiState.Phase.PREPARING))
        assertTrue(MusicLogic.shouldBeForeground(playWhenReady = true, MusicUiState.Phase.PLAYING))
        // Transient audio-focus loss (e.g. phone call): isPlaying is false/paused while playWhenReady stays true.
        assertTrue(MusicLogic.shouldBeForeground(playWhenReady = true, MusicUiState.Phase.PAUSED))

        assertFalse(MusicLogic.shouldBeForeground(playWhenReady = false, MusicUiState.Phase.PREPARING))
        assertFalse(MusicLogic.shouldBeForeground(playWhenReady = false, MusicUiState.Phase.PLAYING))
        assertFalse(MusicLogic.shouldBeForeground(playWhenReady = false, MusicUiState.Phase.PAUSED))

        for (phase in listOf(
            MusicUiState.Phase.IDLE,
            MusicUiState.Phase.RESTORED,
            MusicUiState.Phase.ENDED,
            MusicUiState.Phase.ERROR,
        )) {
            assertFalse(MusicLogic.shouldBeForeground(playWhenReady = true, phase))
            assertFalse(MusicLogic.shouldBeForeground(playWhenReady = false, phase))
        }
    }

    @Test
    fun isPlayableUri_requiresContentScheme() {
        assertTrue(MusicLogic.isPlayableUri("content://media/external/audio/media/42"))
        assertFalse(MusicLogic.isPlayableUri("file:///sdcard/Music/song.mp3"))
        assertFalse(MusicLogic.isPlayableUri("http://127.0.0.1/song.mp3"))
        assertFalse(MusicLogic.isPlayableUri("https://example.com/song.mp3"))
        assertFalse(MusicLogic.isPlayableUri(""))
        assertFalse(MusicLogic.isPlayableUri("   "))
        assertFalse(MusicLogic.isPlayableUri(null))
    }

    @Test
    fun pendingCommandBuffer_queuesInOrderAndTracksIntendedPlayOnToggle() {
        val buf = PendingCommandBuffer()
        assertTrue(buf.isEmpty)

        // Play -> Pause quickly before attach should end paused.
        buf.enqueuePlayQueue(5L)
        buf.enqueueToggle()
        assertFalse(buf.isEmpty)
        val batch1 = buf.drain()
        assertEquals(listOf(PendingMusicCommand.PlayQueue(5L)), batch1.commands)
        assertEquals(false, batch1.intendedPlay)
        assertTrue(buf.isEmpty)

        // Play -> Next -> Previous preserves order; Toggle flips intendedPlay.
        buf.enqueuePlayQueue(10L)
        buf.enqueueNext()
        buf.enqueuePrevious()
        buf.enqueueSeekTo(-500L)
        buf.enqueueToggle()
        val batch2 = buf.drain()
        assertEquals(
            listOf(
                PendingMusicCommand.PlayQueue(10L),
                PendingMusicCommand.Next,
                PendingMusicCommand.Previous,
                PendingMusicCommand.SeekTo(0L),
            ),
            batch2.commands,
        )
        assertEquals(false, batch2.intendedPlay)

        // Double toggle before attach starts paused.
        buf.enqueueToggle()
        buf.enqueueToggle()
        val batch3 = buf.drain()
        assertEquals(listOf(PendingMusicCommand.Toggle), batch3.commands)
        assertEquals(false, batch3.intendedPlay)

        // Stop supersedes prior pending commands.
        buf.enqueueNext()
        buf.enqueueStop()
        val batch4 = buf.drain()
        assertEquals(listOf(PendingMusicCommand.Stop), batch4.commands)
        assertEquals(false, batch4.intendedPlay)
    }
}
