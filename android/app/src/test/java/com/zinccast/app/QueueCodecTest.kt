package com.zinccast.app

import com.zinccast.app.core.queue.MediaQueue
import com.zinccast.app.core.queue.QueueCodec
import com.zinccast.app.core.queue.QueueItem
import com.zinccast.app.core.queue.QueueKind
import com.zinccast.app.core.queue.QueueLimits
import com.zinccast.app.core.queue.QueueOps
import com.zinccast.app.core.queue.QueueResult
import com.zinccast.app.core.queue.RepeatMode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.util.zip.CRC32

class QueueCodecTest {

    private fun item(
        kind: QueueKind,
        index: Int,
        mime: String? = "audio/mpeg",
        title: String = "Track $index",
        durationMs: Long = 123_456L + index,
        mediaId: Long = 10_000L + index,
        entryId: Long = index.toLong(),
    ) = QueueItem(
        entryId = entryId,
        kind = kind,
        uri = "content://media/external/${kind.fileKey}/media/$index",
        title = title,
        mime = mime,
        durationMs = durationMs,
        mediaId = mediaId,
    )

    private fun buildWithCrc(build: (DataOutputStream) -> Unit): ByteArray {
        val baos = ByteArrayOutputStream()
        val out = DataOutputStream(baos)
        build(out)
        out.flush()
        val payload = baos.toByteArray()
        val crc = CRC32()
        crc.update(payload)
        val crcVal = crc.value
        val result = ByteArray(payload.size + 4)
        System.arraycopy(payload, 0, result, 0, payload.size)
        val off = payload.size
        result[off] = (crcVal ushr 24).toByte()
        result[off + 1] = (crcVal ushr 16).toByte()
        result[off + 2] = (crcVal ushr 8).toByte()
        result[off + 3] = (crcVal and 0xFF).toByte()
        return result
    }

    private fun writeHeader(
        out: DataOutputStream,
        magic: Int = QueueCodec.MAGIC,
        format: Int = QueueCodec.FORMAT,
        kindKey: String = QueueKind.MUSIC.fileKey,
        revision: Long = 1L,
        nextEntryId: Long = 2L,
        currentIndex: Int = 0,
        positionMs: Long = 0L,
        repeatName: String = RepeatMode.OFF.name,
        count: Int = 1,
    ) {
        out.writeInt(magic)
        out.writeInt(format)
        out.writeUTF(kindKey)
        out.writeLong(revision)
        out.writeLong(nextEntryId)
        out.writeInt(currentIndex)
        out.writeLong(positionMs)
        out.writeUTF(repeatName)
        out.writeInt(count)
    }

    private fun writeItem(
        out: DataOutputStream,
        entryId: Long = 1L,
        uri: String = "content://media/external/music/media/1",
        title: String = "Song",
        mime: String? = "audio/mpeg",
        durationMs: Long = 5_000L,
        mediaId: Long = 42L,
    ) {
        out.writeLong(entryId)
        out.writeUTF(uri)
        out.writeUTF(title)
        if (mime != null) {
            out.writeBoolean(true)
            out.writeUTF(mime)
        } else {
            out.writeBoolean(false)
        }
        out.writeLong(durationMs)
        out.writeLong(mediaId)
    }

    @Test
    fun roundTripAllFieldsAndEdgeCasesForEachKind() {
        val unicodeTitles = listOf(
            "🎵 Canción — 日本語 테스트",
            "Кириллица & Ελληνικά — Ümlaut",
            "Simple ASCII Title",
        )
        for (kind in QueueKind.entries) {
            // Empty queue round-trip
            val empty = MediaQueue(kind = kind, repeat = RepeatMode.ALL, nextEntryId = 9L, revision = 17L)
            val emptyBytes = QueueCodec.encode(empty)
            assertEquals(empty, QueueCodec.decode(emptyBytes, kind))

            // Multi-item queue with null/non-null mime, unicode titles, non-zero position/index/revision
            val items = listOf(
                item(kind, index = 1, mime = null, title = unicodeTitles[0], entryId = 3L),
                item(kind, index = 2, mime = "${kind.fileKey}/mp4", title = unicodeTitles[1], entryId = 7L),
                item(kind, index = 3, mime = null, title = unicodeTitles[2], durationMs = 0L, mediaId = 0L, entryId = 12L),
            )
            val queue = MediaQueue(
                kind = kind,
                items = items,
                currentIndex = 1,
                positionMs = 45_678L,
                repeat = RepeatMode.ALL,
                nextEntryId = 13L,
                revision = 99L,
            )
            val encoded = QueueCodec.encode(queue)
            val decoded = QueueCodec.decode(encoded, kind)
            assertNotNull("Expected non-null decode for $kind", decoded)
            assertEquals(queue, decoded)
        }
    }

    @Test
    fun roundTripMaxItems2000ForEachKind() {
        for (kind in QueueKind.entries) {
            val batch = (1..QueueLimits.MAX_ITEMS).map { idx ->
                item(
                    kind = kind,
                    index = idx,
                    mime = if (idx % 2 == 0) null else "application/octet-stream",
                    title = "Item #$idx — 🎵",
                )
            }
            var q = MediaQueue(kind)
            q = (QueueOps.addAll(q, batch) as QueueResult.Ok).queue
            q = (QueueOps.select(q, q.items[1_234].entryId) as QueueResult.Ok).queue
            q = (QueueOps.setPosition(q, 12_345L) as QueueResult.Ok).queue
            q = (QueueOps.setRepeat(q, RepeatMode.ALL) as QueueResult.Ok).queue

            val encoded = QueueCodec.encode(q)
            assertTrue(encoded.size <= QueueCodec.MAX_ENCODED_BYTES)
            val decoded = QueueCodec.decode(encoded, kind)
            assertEquals(q, decoded)
        }
    }

    @Test
    fun decodeRejectsEveryTruncationLength() {
        val q = MediaQueue(
            kind = QueueKind.MUSIC,
            items = listOf(
                item(QueueKind.MUSIC, 1, mime = null),
                item(QueueKind.MUSIC, 2, mime = "audio/flac"),
            ),
            currentIndex = 1,
            positionMs = 1_500L,
            repeat = RepeatMode.ALL,
            nextEntryId = 3L,
            revision = 4L,
        )
        val encoded = QueueCodec.encode(q)
        assertNotNull(QueueCodec.decode(encoded, QueueKind.MUSIC))

        for (len in 0 until encoded.size) {
            val truncated = encoded.copyOf(len)
            assertNull("Expected null for truncation length $len/${encoded.size}", QueueCodec.decode(truncated, QueueKind.MUSIC))
        }
    }

    @Test
    fun decodeRejectsEverySingleByteFlip() {
        val q = MediaQueue(
            kind = QueueKind.VIDEOS,
            items = listOf(
                item(QueueKind.VIDEOS, 1, mime = "video/mp4", title = "Clip"),
            ),
            currentIndex = 0,
            positionMs = 777L,
            repeat = RepeatMode.OFF,
            nextEntryId = 2L,
            revision = 5L,
        )
        val encoded = QueueCodec.encode(q)
        for (i in encoded.indices) {
            val mutated = encoded.copyOf()
            mutated[i] = (mutated[i].toInt() xor 0x01).toByte()
            assertNull("Expected null when byte $i is flipped", QueueCodec.decode(mutated, QueueKind.VIDEOS))
        }
    }

    @Test
    fun decodeRejectsWrongMagicAndUnknownFormat() {
        val badMagic = buildWithCrc { out ->
            writeHeader(out, magic = 0x12345678, currentIndex = -1, count = 0)
        }
        assertNull(QueueCodec.decode(badMagic, QueueKind.MUSIC))

        for (badFormat in listOf(0, 2, -1, 999)) {
            val bytes = buildWithCrc { out ->
                writeHeader(out, format = badFormat, currentIndex = -1, count = 0)
            }
            assertNull("Expected null for format $badFormat", QueueCodec.decode(bytes, QueueKind.MUSIC))
        }
    }

    @Test
    fun decodeRejectsWrongExpectedKind() {
        for (encodedKind in QueueKind.entries) {
            val q = (QueueOps.add(
                MediaQueue(encodedKind),
                item(encodedKind, 1),
            ) as QueueResult.Ok).queue
            val bytes = QueueCodec.encode(q)

            for (expectedKind in QueueKind.entries) {
                if (expectedKind == encodedKind) {
                    assertEquals(q, QueueCodec.decode(bytes, expectedKind))
                } else {
                    assertNull(
                        "Expected null decoding $encodedKind as $expectedKind",
                        QueueCodec.decode(bytes, expectedKind),
                    )
                }
            }
        }
    }

    @Test
    fun decodeRejectsInvalidItemCountsWithoutOom() {
        val invalidCounts = listOf(-1, Int.MIN_VALUE, QueueLimits.MAX_ITEMS + 1, Int.MAX_VALUE)
        for (badCount in invalidCounts) {
            val bytes = buildWithCrc { out ->
                writeHeader(out, currentIndex = -1, count = badCount)
            }
            assertNull("Expected null for count $badCount", QueueCodec.decode(bytes, QueueKind.MUSIC))
        }
    }

    @Test
    fun decodeRejectsStringsOverLimits() {
        val overUri = "content://" + "a".repeat(QueueLimits.MAX_URI + 1)
        val badUriBytes = buildWithCrc { out ->
            writeHeader(out, count = 1)
            writeItem(out, uri = overUri)
        }
        assertNull(QueueCodec.decode(badUriBytes, QueueKind.MUSIC))

        val overTitle = "t".repeat(QueueLimits.MAX_TITLE + 1)
        val badTitleBytes = buildWithCrc { out ->
            writeHeader(out, count = 1)
            writeItem(out, title = overTitle)
        }
        assertNull(QueueCodec.decode(badTitleBytes, QueueKind.MUSIC))

        val overMime = "audio/" + "x".repeat(QueueCodec.MAX_MIME + 1)
        val badMimeBytes = buildWithCrc { out ->
            writeHeader(out, count = 1)
            writeItem(out, mime = overMime)
        }
        assertNull(QueueCodec.decode(badMimeBytes, QueueKind.MUSIC))
    }

    @Test
    fun decodeRejectsTrailingBytesWithOrWithoutValidCrc() {
        val q = (QueueOps.add(MediaQueue(QueueKind.PHOTOS), item(QueueKind.PHOTOS, 1, mime = null)) as QueueResult.Ok).queue
        val valid = QueueCodec.encode(q)

        // Trailing byte without updating CRC
        assertNull(QueueCodec.decode(valid + byteArrayOf(0x00), QueueKind.PHOTOS))

        // Trailing byte WITH valid CRC over the extra byte
        val trailingWithValidCrc = buildWithCrc { out ->
            writeHeader(out, kindKey = QueueKind.PHOTOS.fileKey, count = 1)
            writeItem(out, uri = "content://media/external/photos/media/1", mime = null)
            out.writeByte(0x7F)
        }
        assertNull(QueueCodec.decode(trailingWithValidCrc, QueueKind.PHOTOS))
    }

    @Test
    fun decodeRejectsInputsLargerThan4MiB() {
        val oversized = ByteArray(QueueCodec.MAX_ENCODED_BYTES + 1)
        assertNull(QueueCodec.decode(oversized, QueueKind.MUSIC))
    }

    @Test
    fun decodeRejectsInvalidDecodedQueues() {
        // currentIndex out of range (1 item, index 1)
        val indexTooHigh = buildWithCrc { out ->
            writeHeader(out, currentIndex = 1, count = 1)
            writeItem(out)
        }
        assertNull(QueueCodec.decode(indexTooHigh, QueueKind.MUSIC))

        // currentIndex -1 with non-empty items
        val indexNegWithItems = buildWithCrc { out ->
            writeHeader(out, currentIndex = -1, count = 1)
            writeItem(out)
        }
        assertNull(QueueCodec.decode(indexNegWithItems, QueueKind.MUSIC))

        // currentIndex 0 with empty items
        val indexZeroEmpty = buildWithCrc { out ->
            writeHeader(out, currentIndex = 0, count = 0)
        }
        assertNull(QueueCodec.decode(indexZeroEmpty, QueueKind.MUSIC))

        // duplicate entryId
        val dupEntryId = buildWithCrc { out ->
            writeHeader(out, nextEntryId = 5L, currentIndex = 0, count = 2)
            writeItem(out, entryId = 1L)
            writeItem(out, entryId = 1L)
        }
        assertNull(QueueCodec.decode(dupEntryId, QueueKind.MUSIC))

        // entryId >= nextEntryId
        val badNextEntryId = buildWithCrc { out ->
            writeHeader(out, nextEntryId = 1L, currentIndex = 0, count = 1)
            writeItem(out, entryId = 1L)
        }
        assertNull(QueueCodec.decode(badNextEntryId, QueueKind.MUSIC))

        // bad URI scheme
        val badUri = buildWithCrc { out ->
            writeHeader(out, currentIndex = 0, count = 1)
            writeItem(out, uri = "https://example.com/a.mp3")
        }
        assertNull(QueueCodec.decode(badUri, QueueKind.MUSIC))

        // negative positionMs
        val negPosition = buildWithCrc { out ->
            writeHeader(out, currentIndex = 0, positionMs = -5L, count = 1)
            writeItem(out)
        }
        assertNull(QueueCodec.decode(negPosition, QueueKind.MUSIC))

        // unknown repeat mode name
        val badRepeat = buildWithCrc { out ->
            writeHeader(out, currentIndex = -1, repeatName = "ONE", count = 0)
        }
        assertNull(QueueCodec.decode(badRepeat, QueueKind.MUSIC))
    }

    @Test(expected = IllegalArgumentException::class)
    fun encodeRequiresValidQueue() {
        val invalid = MediaQueue(QueueKind.MUSIC, items = emptyList(), currentIndex = 0)
        QueueCodec.encode(invalid)
    }

    @Test
    fun maxMimeMatchesQueueLimits() {
        assertEquals(QueueLimits.MAX_MIME, QueueCodec.MAX_MIME)
    }

    @Test
    fun roundTripSanitizedOverlongMimeDecodesAsNull() {
        val overlongMime = "audio/" + "x".repeat(294)
        assertEquals(300, overlongMime.length)

        val q = (QueueOps.add(
            MediaQueue(QueueKind.MUSIC),
            item(QueueKind.MUSIC, 1, mime = overlongMime),
        ) as QueueResult.Ok).queue
        assertNull(q.items[0].mime)

        val encoded = QueueCodec.encode(q)
        val decoded = QueueCodec.decode(encoded, QueueKind.MUSIC)
        assertNotNull(decoded)
        assertEquals(q, decoded)
        assertNull(decoded!!.items[0].mime)
    }
}
