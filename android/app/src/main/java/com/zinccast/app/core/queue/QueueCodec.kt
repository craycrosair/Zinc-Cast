package com.zinccast.app.core.queue

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.util.zip.CRC32

/**
 * Binary codec for [MediaQueue] persistence.
 *
 * Format (big-endian via [DataOutputStream]):
 * - MAGIC (Int = 0x5A435155, "ZCQU")
 * - FORMAT (Int = 1)
 * - kind.fileKey (UTF)
 * - revision (Long)
 * - nextEntryId (Long)
 * - currentIndex (Int)
 * - positionMs (Long)
 * - repeat.name (UTF)
 * - itemCount (Int)
 * - items[itemCount]: entryId (Long), uri (UTF), title (UTF), hasMime (Boolean),
 *   [mime (UTF) if hasMime], durationMs (Long), mediaId (Long)
 * - CRC32 (4 bytes, unsigned 32-bit big-endian) over all preceding bytes
 */
object QueueCodec {
    const val MAGIC = 0x5A435155 // "ZCQU"
    const val FORMAT = 1
    const val MAX_ENCODED_BYTES = 4 * 1024 * 1024 // 4 MiB
    const val MAX_MIME = 256

    private const val MIN_ENCODED_BYTES = 12

    fun encode(q: MediaQueue): ByteArray {
        require(q.isValid()) { "Cannot encode invalid MediaQueue" }

        val baos = ByteArrayOutputStream(64 + q.items.size * 96)
        val out = DataOutputStream(baos)
        out.writeInt(MAGIC)
        out.writeInt(FORMAT)
        out.writeUTF(q.kind.fileKey)
        out.writeLong(q.revision)
        out.writeLong(q.nextEntryId)
        out.writeInt(q.currentIndex)
        out.writeLong(q.positionMs)
        out.writeUTF(q.repeat.name)
        out.writeInt(q.items.size)
        for (item in q.items) {
            out.writeLong(item.entryId)
            out.writeUTF(item.uri)
            out.writeUTF(item.title)
            val mime = item.mime
            if (mime != null) {
                out.writeBoolean(true)
                out.writeUTF(mime)
            } else {
                out.writeBoolean(false)
            }
            out.writeLong(item.durationMs)
            out.writeLong(item.mediaId)
        }
        out.flush()

        val payload = baos.toByteArray()
        val crc = CRC32()
        crc.update(payload)
        val crcVal = crc.value

        val total = ByteArray(payload.size + 4)
        System.arraycopy(payload, 0, total, 0, payload.size)
        val off = payload.size
        total[off] = (crcVal ushr 24).toByte()
        total[off + 1] = (crcVal ushr 16).toByte()
        total[off + 2] = (crcVal ushr 8).toByte()
        total[off + 3] = (crcVal and 0xFF).toByte()

        require(total.size <= MAX_ENCODED_BYTES) {
            "Encoded queue size ${total.size} exceeds limit $MAX_ENCODED_BYTES"
        }
        return total
    }

    fun decode(bytes: ByteArray, expected: QueueKind): MediaQueue? {
        if (bytes.size < MIN_ENCODED_BYTES || bytes.size > MAX_ENCODED_BYTES) return null

        val payloadLen = bytes.size - 4
        val crc = CRC32()
        crc.update(bytes, 0, payloadLen)
        val expectedCrc = crc.value
        val storedCrc = ((bytes[payloadLen].toLong() and 0xFF) shl 24) or
            ((bytes[payloadLen + 1].toLong() and 0xFF) shl 16) or
            ((bytes[payloadLen + 2].toLong() and 0xFF) shl 8) or
            (bytes[payloadLen + 3].toLong() and 0xFF)
        if (expectedCrc != storedCrc) return null

        return try {
            val bais = ByteArrayInputStream(bytes, 0, payloadLen)
            val inp = DataInputStream(bais)

            if (inp.readInt() != MAGIC) return null
            if (inp.readInt() != FORMAT) return null

            val kindKey = inp.readUTF()
            if (kindKey != expected.fileKey) return null

            val revision = inp.readLong()
            if (revision < 0L) return null

            val nextEntryId = inp.readLong()
            if (nextEntryId < 1L) return null

            val currentIndex = inp.readInt()
            val positionMs = inp.readLong()

            val repeatName = inp.readUTF()
            val repeat = when (repeatName) {
                RepeatMode.OFF.name -> RepeatMode.OFF
                RepeatMode.ALL.name -> RepeatMode.ALL
                else -> return null
            }

            val count = inp.readInt()
            if (count < 0 || count > QueueLimits.MAX_ITEMS) return null

            val items = ArrayList<QueueItem>(count)
            for (i in 0 until count) {
                val entryId = inp.readLong()
                val uri = inp.readUTF()
                if (uri.length > QueueLimits.MAX_URI) return null
                val title = inp.readUTF()
                if (title.length > QueueLimits.MAX_TITLE) return null
                val hasMime = inp.readBoolean()
                val mime = if (hasMime) {
                    val value = inp.readUTF()
                    if (value.length > MAX_MIME) return null
                    value
                } else {
                    null
                }
                val durationMs = inp.readLong()
                val mediaId = inp.readLong()
                items.add(
                    QueueItem(
                        entryId = entryId,
                        kind = expected,
                        uri = uri,
                        title = title,
                        mime = mime,
                        durationMs = durationMs,
                        mediaId = mediaId,
                    )
                )
            }

            if (bais.available() != 0) return null

            val decoded = MediaQueue(
                kind = expected,
                items = items,
                currentIndex = currentIndex,
                positionMs = positionMs,
                repeat = repeat,
                nextEntryId = nextEntryId,
                revision = revision,
            )
            if (!decoded.isValid()) return null
            decoded
        } catch (_: Exception) {
            null
        }
    }
}
