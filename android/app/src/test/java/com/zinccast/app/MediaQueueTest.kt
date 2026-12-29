package com.zinccast.app

import com.zinccast.app.core.queue.MediaQueue
import com.zinccast.app.core.queue.QueueItem
import com.zinccast.app.core.queue.QueueKind
import com.zinccast.app.core.queue.QueueLimits
import com.zinccast.app.core.queue.QueueOps
import com.zinccast.app.core.queue.QueueResult
import com.zinccast.app.core.queue.RepeatMode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Random

class MediaQueueTest {

    private fun item(
        kind: QueueKind = QueueKind.MUSIC,
        uri: String = "content://media/external/audio/media/1",
        title: String = "Track",
        mime: String? = "audio/mpeg",
        durationMs: Long = 10_000L,
        mediaId: Long = 1L,
        entryId: Long = 0L,
    ) = QueueItem(
        entryId = entryId,
        kind = kind,
        uri = uri,
        title = title,
        mime = mime,
        durationMs = durationMs,
        mediaId = mediaId,
    )

    private fun QueueResult.requireOk(): MediaQueue {
        assertTrue("Expected Ok, got $this", this is QueueResult.Ok)
        val q = (this as QueueResult.Ok).queue
        assertTrue("Queue invariant failed: $q", q.isValid())
        return q
    }

    private fun QueueResult.requireRejected(expected: QueueResult.Reason) {
        assertTrue("Expected Rejected($expected), got $this", this is QueueResult.Rejected)
        assertEquals(expected, (this as QueueResult.Rejected).reason)
    }

    @Test
    fun wrongKindRejectedAcrossAllOpsAndKindPairs() {
        for (queueKind in QueueKind.entries) {
            val empty = MediaQueue(queueKind)
            val valid = item(kind = queueKind)
            val nonEmpty = QueueOps.add(empty, valid).requireOk()

            for (itemKind in QueueKind.entries) {
                if (itemKind == queueKind) continue
                val wrong = item(kind = itemKind)

                QueueOps.add(empty, wrong).requireRejected(QueueResult.Reason.WRONG_QUEUE)
                QueueOps.add(nonEmpty, wrong).requireRejected(QueueResult.Reason.WRONG_QUEUE)
                QueueOps.playNext(empty, wrong).requireRejected(QueueResult.Reason.WRONG_QUEUE)
                QueueOps.playNext(nonEmpty, wrong).requireRejected(QueueResult.Reason.WRONG_QUEUE)
                QueueOps.addAll(empty, listOf(valid, wrong))
                    .requireRejected(QueueResult.Reason.WRONG_QUEUE)
                QueueOps.addAll(nonEmpty, listOf(wrong))
                    .requireRejected(QueueResult.Reason.WRONG_QUEUE)
            }
        }
    }

    @Test
    fun badUriCasesRejected() {
        val badUris = listOf(
            "http://example.com/a.mp3",
            "https://example.com/a.mp3",
            "file:///sdcard/a.mp3",
            "",
            "   ",
            "content://",
            "content://a b",
            "content://a\nb",
            "content://a\rb",
            "content://a\tb",
            "content://a\u0000b",
            "content://a\u007Fb",
            " content://media/1",
            "content://media/1 ",
            "CONTENT://media/1",
            "CONTENT://x",
            "Content://x",
            "content://" + "a".repeat(QueueLimits.MAX_URI - "content://".length + 1),
        )
        val q = MediaQueue(QueueKind.VIDEOS)
        for (uri in badUris) {
            val bad = item(kind = QueueKind.VIDEOS, uri = uri)
            assertNull("Expected null from sanitize for '$uri'", QueueOps.sanitize(bad))
            QueueOps.add(q, bad).requireRejected(QueueResult.Reason.BAD_URI)
            QueueOps.playNext(q, bad).requireRejected(QueueResult.Reason.BAD_URI)
            QueueOps.addAll(q, listOf(item(kind = QueueKind.VIDEOS), bad))
                .requireRejected(QueueResult.Reason.BAD_URI)
        }
    }

    @Test
    fun validUriEdgeCasesAccepted() {
        val maxUri = "content://" + "a".repeat(QueueLimits.MAX_URI - "content://".length)
        assertEquals(QueueLimits.MAX_URI, maxUri.length)

        for (uri in listOf("content://media/1", "content://x", maxUri)) {
            val clean = QueueOps.sanitize(item(uri = uri))
            assertNotNull("Expected valid sanitize for '$uri'", clean)
        }
    }

    @Test
    fun sanitizeTitleTruncationBlankAndNegativeNumbers() {
        val blank = QueueOps.sanitize(item(title = "   \t\n  ", durationMs = -50L, mediaId = -9L))
        assertNotNull(blank)
        assertEquals("Untitled", blank!!.title)
        assertEquals(0L, blank.durationMs)
        assertEquals(0L, blank.mediaId)

        val longTitle = "  " + "x".repeat(QueueLimits.MAX_TITLE + 100) + "  "
        val truncated = QueueOps.sanitize(item(title = longTitle))
        assertNotNull(truncated)
        assertEquals(QueueLimits.MAX_TITLE, truncated!!.title.length)
        assertEquals("x".repeat(QueueLimits.MAX_TITLE), truncated.title)
    }

    @Test
    fun sanitizeMimeTrimBlankAndOverLimit() {
        assertNull(QueueOps.sanitize(item(mime = null))?.mime)
        assertNull(QueueOps.sanitize(item(mime = ""))?.mime)
        assertNull(QueueOps.sanitize(item(mime = "   \t\n  "))?.mime)

        val trimmed = QueueOps.sanitize(item(mime = "  audio/mpeg  "))
        assertEquals("audio/mpeg", trimmed?.mime)

        val maxMime = "m".repeat(QueueLimits.MAX_MIME)
        assertEquals(maxMime, QueueOps.sanitize(item(mime = maxMime))?.mime)
        assertEquals(maxMime, QueueOps.sanitize(item(mime = "  $maxMime  "))?.mime)

        val overMime = "m".repeat(QueueLimits.MAX_MIME + 1)
        assertNull(QueueOps.sanitize(item(mime = overMime))?.mime)
    }

    @Test
    fun capacityLimitAndAddAllAllOrNothing() {
        var q = MediaQueue(QueueKind.PHOTOS)
        val initialBatch = (1..1_996).map { idx ->
            item(kind = QueueKind.PHOTOS, uri = "content://photos/$idx", title = "P$idx", durationMs = 0L)
        }
        q = QueueOps.addAll(q, initialBatch).requireOk()
        assertEquals(1_996, q.size)

        // 5 items would make 2001 -> rejected all-or-nothing
        val overflowBatch = (1..5).map { idx ->
            item(kind = QueueKind.PHOTOS, uri = "content://photos/extra/$idx")
        }
        QueueOps.addAll(q, overflowBatch).requireRejected(QueueResult.Reason.QUEUE_FULL)
        assertEquals(1_996, q.size)

        // 4 items fit exactly to 2000
        q = QueueOps.addAll(q, overflowBatch.take(4)).requireOk()
        assertEquals(QueueLimits.MAX_ITEMS, q.size)

        // Adding 1 more via add or playNext fails
        val oneMore = item(kind = QueueKind.PHOTOS, uri = "content://photos/overflow")
        QueueOps.add(q, oneMore).requireRejected(QueueResult.Reason.QUEUE_FULL)
        QueueOps.playNext(q, oneMore).requireRejected(QueueResult.Reason.QUEUE_FULL)
        assertEquals(QueueLimits.MAX_ITEMS, q.size)

        // Empty addAll is NO_CHANGE
        QueueOps.addAll(q, emptyList()).requireRejected(QueueResult.Reason.NO_CHANGE)
    }

    @Test
    fun playNextOnEmptyAndMidQueue() {
        var q = MediaQueue(QueueKind.MUSIC)
        q = QueueOps.playNext(q, item(uri = "content://m/1", title = "First")).requireOk()
        assertEquals(1, q.size)
        assertEquals(0, q.currentIndex)
        assertEquals(0L, q.positionMs)

        q = QueueOps.add(q, item(uri = "content://m/2", title = "Third")).requireOk()
        q = QueueOps.setPosition(q, 4_200L).requireOk()

        // Insert right after current (index 0 -> inserted at 1)
        q = QueueOps.playNext(q, item(uri = "content://m/3", title = "Second")).requireOk()
        assertEquals(listOf("First", "Second", "Third"), q.items.map { it.title })
        assertEquals(0, q.currentIndex)
        assertEquals(4_200L, q.positionMs)

        // Advance to index 1 and playNext -> inserted at 2
        q = QueueOps.next(q).requireOk()
        assertEquals(1, q.currentIndex)
        q = QueueOps.playNext(q, item(uri = "content://m/4", title = "AfterSecond")).requireOk()
        assertEquals(listOf("First", "Second", "AfterSecond", "Third"), q.items.map { it.title })
        assertEquals(1, q.currentIndex)
    }

    @Test
    fun removeBeforeCurrentAfterLastAndOnly() {
        var q = MediaQueue(QueueKind.VIDEOS)
        q = QueueOps.addAll(
            q,
            listOf(
                item(kind = QueueKind.VIDEOS, uri = "content://v/1", title = "A"),
                item(kind = QueueKind.VIDEOS, uri = "content://v/2", title = "B"),
                item(kind = QueueKind.VIDEOS, uri = "content://v/3", title = "C"),
                item(kind = QueueKind.VIDEOS, uri = "content://v/4", title = "D"),
            )
        ).requireOk()
        val ids = q.items.map { it.entryId }

        // Select C (index 2) and set position
        q = QueueOps.select(q, ids[2]).requireOk()
        q = QueueOps.setPosition(q, 5_000L).requireOk()
        assertEquals(2, q.currentIndex)

        // Remove A (before current) -> index shifts 2 -> 1, position kept
        q = QueueOps.remove(q, ids[0]).requireOk()
        assertEquals(1, q.currentIndex)
        assertEquals("C", q.current?.title)
        assertEquals(5_000L, q.positionMs)

        // Remove current (C at index 1) -> D becomes current at index 1, position resets to 0
        q = QueueOps.remove(q, ids[2]).requireOk()
        assertEquals(1, q.currentIndex)
        assertEquals("D", q.current?.title)
        assertEquals(0L, q.positionMs)

        // Remove current when it is last (D at index 1) -> B becomes current at index 0
        q = QueueOps.setPosition(q, 2_000L).requireOk()
        q = QueueOps.remove(q, ids[3]).requireOk()
        assertEquals(0, q.currentIndex)
        assertEquals("B", q.current?.title)
        assertEquals(0L, q.positionMs)

        // Unknown id -> NOT_FOUND
        QueueOps.remove(q, 999L).requireRejected(QueueResult.Reason.NOT_FOUND)

        // Remove only remaining item (B) -> empty, index -1
        q = QueueOps.remove(q, ids[1]).requireOk()
        assertTrue(q.isEmpty)
        assertEquals(-1, q.currentIndex)
        assertEquals(0L, q.positionMs)

        // Remove on empty -> NOT_FOUND
        QueueOps.remove(q, ids[1]).requireRejected(QueueResult.Reason.NOT_FOUND)
    }

    @Test
    fun moveForwardBackwardCurrentAndOutOfRange() {
        var q = MediaQueue(QueueKind.MUSIC)
        q = QueueOps.addAll(
            q,
            listOf("A", "B", "C", "D").mapIndexed { i, t -> item(uri = "content://m/$i", title = t) }
        ).requireOk()
        q = QueueOps.select(q, q.items[1].entryId).requireOk() // current = B (1)
        q = QueueOps.setPosition(q, 1_500L).requireOk()

        // Move before current -> after current: A (0 -> 2), current B shifts 1 -> 0
        q = QueueOps.move(q, 0, 2).requireOk()
        assertEquals(listOf("B", "C", "A", "D"), q.items.map { it.title })
        assertEquals(0, q.currentIndex)
        assertEquals("B", q.current?.title)
        assertEquals(1_500L, q.positionMs)

        // Move current forward: B (0 -> 2)
        q = QueueOps.move(q, 0, 2).requireOk()
        assertEquals(listOf("C", "A", "B", "D"), q.items.map { it.title })
        assertEquals(2, q.currentIndex)
        assertEquals("B", q.current?.title)

        // Move after current -> before current: D (3 -> 1), current B shifts 2 -> 3
        q = QueueOps.move(q, 3, 1).requireOk()
        assertEquals(listOf("C", "D", "A", "B"), q.items.map { it.title })
        assertEquals(3, q.currentIndex)
        assertEquals("B", q.current?.title)

        // Move current backward: B (3 -> 0)
        q = QueueOps.move(q, 3, 0).requireOk()
        assertEquals(listOf("B", "C", "D", "A"), q.items.map { it.title })
        assertEquals(0, q.currentIndex)

        // Move out of range and same index
        QueueOps.move(q, 1, 1).requireRejected(QueueResult.Reason.NO_CHANGE)
        QueueOps.move(q, -1, 0).requireRejected(QueueResult.Reason.NOT_FOUND)
        QueueOps.move(q, 0, 4).requireRejected(QueueResult.Reason.NOT_FOUND)
        QueueOps.move(MediaQueue(QueueKind.MUSIC), 0, 0)
            .requireRejected(QueueResult.Reason.NOT_FOUND)
    }

    @Test
    fun nextPreviousAndOnEndedEdgesWithOffAndAll() {
        val empty = MediaQueue(QueueKind.MUSIC)
        QueueOps.next(empty).requireRejected(QueueResult.Reason.NO_CHANGE)
        QueueOps.previous(empty).requireRejected(QueueResult.Reason.NO_CHANGE)
        QueueOps.onEnded(empty).requireRejected(QueueResult.Reason.NO_CHANGE)

        var q = QueueOps.addAll(
            empty,
            listOf(item(uri = "content://m/1", title = "A"), item(uri = "content://m/2", title = "B"))
        ).requireOk()

        // At first with OFF: previous rejected, next moves to B and resets position
        QueueOps.previous(q).requireRejected(QueueResult.Reason.NO_CHANGE)
        q = QueueOps.setPosition(q, 3_000L).requireOk()
        q = QueueOps.next(q).requireOk()
        assertEquals(1, q.currentIndex)
        assertEquals(0L, q.positionMs)

        // At last with OFF: next and onEnded rejected
        QueueOps.next(q).requireRejected(QueueResult.Reason.NO_CHANGE)
        QueueOps.onEnded(q).requireRejected(QueueResult.Reason.NO_CHANGE)

        // Previous goes back to 0 and resets position
        q = QueueOps.setPosition(q, 900L).requireOk()
        q = QueueOps.previous(q).requireOk()
        assertEquals(0, q.currentIndex)
        assertEquals(0L, q.positionMs)

        // With ALL: previous at 0 wraps to last; next/onEnded at last wrap to 0
        q = QueueOps.setRepeat(q, RepeatMode.ALL).requireOk()
        QueueOps.setRepeat(q, RepeatMode.ALL).requireRejected(QueueResult.Reason.NO_CHANGE)

        q = QueueOps.previous(q).requireOk()
        assertEquals(1, q.currentIndex)
        assertEquals(0L, q.positionMs)

        q = QueueOps.setPosition(q, 500L).requireOk()
        q = QueueOps.next(q).requireOk()
        assertEquals(0, q.currentIndex)
        assertEquals(0L, q.positionMs)

        q = QueueOps.next(q).requireOk()
        assertEquals(1, q.currentIndex)
        q = QueueOps.onEnded(q).requireOk()
        assertEquals(0, q.currentIndex)
    }

    @Test
    fun clearSelectSetPositionDuplicatesRevisionAndImmutability() {
        val q0 = MediaQueue(QueueKind.MUSIC)
        QueueOps.clear(q0).requireRejected(QueueResult.Reason.NO_CHANGE)
        QueueOps.select(q0, 1L).requireRejected(QueueResult.Reason.NO_CHANGE)
        QueueOps.setPosition(q0, 100L).requireRejected(QueueResult.Reason.NO_CHANGE)

        val dup = item(uri = "content://m/dup", title = "Dup", entryId = 999L)
        val q1 = QueueOps.add(q0, dup).requireOk()
        val q2 = QueueOps.add(q1, dup).requireOk()
        assertEquals(1L, q1.revision)
        assertEquals(2L, q2.revision)
        assertEquals(2, q2.size)
        // Incoming entryId ignored; duplicates receive distinct entryIds
        assertEquals(1L, q2.items[0].entryId)
        assertEquals(2L, q2.items[1].entryId)
        assertNotEquals(q2.items[0].entryId, q2.items[1].entryId)
        // Inputs not mutated
        assertTrue(q0.isEmpty)
        assertEquals(0L, q0.revision)
        assertEquals(1, q1.size)

        val q3 = QueueOps.setPosition(q2, 750L).requireOk()
        assertEquals(750L, q3.positionMs)
        assertEquals(0L, q2.positionMs)
        QueueOps.setPosition(q3, 750L).requireRejected(QueueResult.Reason.NO_CHANGE)

        val q4 = QueueOps.setPosition(q3, -10L).requireOk()
        assertEquals(0L, q4.positionMs)
        QueueOps.setPosition(q4, -5L).requireRejected(QueueResult.Reason.NO_CHANGE)

        QueueOps.select(q4, 404L).requireRejected(QueueResult.Reason.NOT_FOUND)
        val q5 = QueueOps.select(QueueOps.setPosition(q4, 200L).requireOk(), 2L).requireOk()
        assertEquals(1, q5.currentIndex)
        assertEquals(0L, q5.positionMs)

        val qRepeat = QueueOps.setRepeat(q5, RepeatMode.ALL).requireOk()
        val qCleared = QueueOps.clear(qRepeat).requireOk()
        assertTrue(qCleared.isEmpty)
        assertEquals(-1, qCleared.currentIndex)
        assertEquals(0L, qCleared.positionMs)
        assertEquals(RepeatMode.ALL, qCleared.repeat)
        assertEquals(qRepeat.nextEntryId, qCleared.nextEntryId)
        assertEquals(qRepeat.revision + 1L, qCleared.revision)

        val qAfterClear = QueueOps.add(qCleared, dup).requireOk()
        assertEquals(3L, qAfterClear.items[0].entryId)
    }

    @Test
    fun selectCurrentRejectedWithNoChangeAndPositionKept() {
        var q = MediaQueue(QueueKind.MUSIC)
        q = QueueOps.addAll(
            q,
            listOf(
                item(uri = "content://m/1", title = "A"),
                item(uri = "content://m/2", title = "B"),
            )
        ).requireOk()
        q = QueueOps.select(q, q.items[1].entryId).requireOk()
        q = QueueOps.setPosition(q, 4_500L).requireOk()

        val currentId = q.current!!.entryId
        QueueOps.select(q, currentId).requireRejected(QueueResult.Reason.NO_CHANGE)
        assertEquals(1, q.currentIndex)
        assertEquals(4_500L, q.positionMs)
    }

    @Test
    fun isValidDetectsBrokenInvariants() {
        val validItem = item(entryId = 1L)
        assertTrue(MediaQueue(QueueKind.MUSIC).isValid())
        assertTrue(MediaQueue(QueueKind.MUSIC, listOf(validItem), currentIndex = 0, nextEntryId = 2L).isValid())

        assertFalse(MediaQueue(QueueKind.MUSIC, emptyList(), currentIndex = 0).isValid())
        assertFalse(MediaQueue(QueueKind.MUSIC, listOf(validItem), currentIndex = -1, nextEntryId = 2L).isValid())
        assertFalse(MediaQueue(QueueKind.MUSIC, listOf(validItem), currentIndex = 1, nextEntryId = 2L).isValid())
        assertFalse(MediaQueue(QueueKind.MUSIC, listOf(validItem), currentIndex = 0, positionMs = -1L, nextEntryId = 2L).isValid())
        assertFalse(MediaQueue(QueueKind.VIDEOS, listOf(validItem), currentIndex = 0, nextEntryId = 2L).isValid())
        assertFalse(MediaQueue(QueueKind.MUSIC, listOf(item(entryId = 0L)), currentIndex = 0, nextEntryId = 2L).isValid())
        assertFalse(MediaQueue(QueueKind.MUSIC, listOf(item(entryId = 2L)), currentIndex = 0, nextEntryId = 2L).isValid())
        assertFalse(MediaQueue(QueueKind.MUSIC, listOf(validItem, validItem), currentIndex = 0, nextEntryId = 3L).isValid())
        assertFalse(MediaQueue(QueueKind.MUSIC, listOf(item(entryId = 1L, uri = "http://bad")), currentIndex = 0, nextEntryId = 2L).isValid())
        assertFalse(MediaQueue(QueueKind.MUSIC, listOf(item(entryId = 1L, uri = "CONTENT://x")), currentIndex = 0, nextEntryId = 2L).isValid())
        assertTrue(
            MediaQueue(
                QueueKind.MUSIC,
                listOf(item(entryId = 1L, mime = "m".repeat(QueueLimits.MAX_MIME))),
                currentIndex = 0,
                nextEntryId = 2L,
            ).isValid()
        )
        assertFalse(
            MediaQueue(
                QueueKind.MUSIC,
                listOf(item(entryId = 1L, mime = "m".repeat(QueueLimits.MAX_MIME + 1))),
                currentIndex = 0,
                nextEntryId = 2L,
            ).isValid()
        )

        val overMax = (1..QueueLimits.MAX_ITEMS + 1).map {
            item(entryId = it.toLong(), uri = "content://m/$it")
        }
        assertFalse(
            MediaQueue(
                QueueKind.MUSIC,
                items = overMax,
                currentIndex = 0,
                nextEntryId = QueueLimits.MAX_ITEMS + 2L,
            ).isValid()
        )
    }

    @Test
    fun seededRandomSequenceOf2000OpsMaintainsInvariantsAcrossAllKinds() {
        val rng = Random(42L)
        val kinds = QueueKind.entries
        for (kind in kinds) {
            var q = MediaQueue(kind)
            repeat(2_000) { step ->
                val itemKind = if (rng.nextInt(15) == 0) kinds[rng.nextInt(kinds.size)] else kind
                val uri = if (rng.nextInt(20) == 0) "http://bad/$step" else "content://${kind.fileKey}/$step"
                val candidate = item(
                    kind = itemKind,
                    uri = uri,
                    title = "Item $step",
                    durationMs = if (kind == QueueKind.PHOTOS) 0L else step.toLong() * 100L,
                    mediaId = step.toLong(),
                )

                val result = when (rng.nextInt(12)) {
                    0 -> QueueOps.add(q, candidate)
                    1 -> {
                        val count = rng.nextInt(5)
                        val batch = List(count) { idx ->
                            candidate.copy(uri = "content://${kind.fileKey}/${step}_$idx")
                        }
                        QueueOps.addAll(q, batch)
                    }
                    2 -> QueueOps.playNext(q, candidate)
                    3 -> {
                        val targetId = if (q.isEmpty || rng.nextInt(5) == 0) {
                            step.toLong()
                        } else {
                            q.items[rng.nextInt(q.size)].entryId
                        }
                        QueueOps.remove(q, targetId)
                    }
                    4 -> {
                        val from = if (q.isEmpty) 0 else rng.nextInt(q.size + 1) - 1
                        val to = if (q.isEmpty) 0 else rng.nextInt(q.size + 1)
                        QueueOps.move(q, from, to)
                    }
                    5 -> if (rng.nextInt(8) == 0) QueueOps.clear(q) else QueueOps.add(q, candidate)
                    6 -> {
                        val targetId = if (q.isEmpty || rng.nextInt(5) == 0) {
                            999_999L
                        } else {
                            q.items[rng.nextInt(q.size)].entryId
                        }
                        QueueOps.select(q, targetId)
                    }
                    7 -> QueueOps.next(q)
                    8 -> QueueOps.previous(q)
                    9 -> QueueOps.onEnded(q)
                    10 -> QueueOps.setPosition(q, rng.nextInt(20_000).toLong() - 500L)
                    else -> QueueOps.setRepeat(q, RepeatMode.entries[rng.nextInt(RepeatMode.entries.size)])
                }

                when (result) {
                    is QueueResult.Ok -> {
                        assertEquals(q.revision + 1L, result.queue.revision)
                        assertEquals(kind, result.queue.kind)
                        assertTrue("Invalid queue at step $step for $kind", result.queue.isValid())
                        assertTrue(result.queue.items.all { it.kind == kind })
                        q = result.queue
                    }
                    is QueueResult.Rejected -> {
                        assertTrue(q.isValid())
                    }
                }
            }
        }
    }

    @Test fun aFolderTakesThePlaceOfTheQueue() {
        fun ep(n: Int) = item(QueueKind.VIDEOS, "content://media/external/video/media/$n", "Episode $n", "video/mp4")
        val old = (QueueOps.addAll(MediaQueue(QueueKind.VIDEOS), listOf(ep(7), ep(8))) as QueueResult.Ok).queue
        val q = (QueueOps.replaceAll(old, listOf(ep(2), ep(3)), 5_000) as QueueResult.Ok).queue
        assertTrue(q.isValid())
        assertEquals(listOf("Episode 2", "Episode 3"), q.items.map { it.title })
        assertEquals("Episode 2", q.current?.title)
        assertEquals(5_000L, q.positionMs)
        assertTrue("new entries, not the old ones", q.items.none { n -> old.items.any { it.entryId == n.entryId } })
        assertTrue(q.revision > old.revision)
        assertTrue(QueueOps.replaceAll(old, listOf(item()), 0) is QueueResult.Rejected)
    }
}
