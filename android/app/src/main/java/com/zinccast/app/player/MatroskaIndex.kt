package com.zinccast.app.player

import java.io.File
import java.io.RandomAccessFile

/**
 * Reads the top-level layout of a Matroska/WebM file: whether it carries a seek index (`Cues`),
 * the position and start time of every `Cluster`, the duration and the chapters.
 *
 * Why: Media3's `MatroskaExtractor` can only seek with `Cues`. Files without them (live
 * recordings, some muxers and editors, truncated downloads) are reported as `SeekMap.Unseekable`,
 * so the player had no skip buttons and a dead timeline. Media3 also ignores `Chapters`.
 * [MatroskaSeeking] gives Media3 the cluster index built here instead.
 *
 * Only element headers are read: cluster bodies of known size are skipped, so a 2-hour file is
 * a few thousand small reads. Input is untrusted: every size is bounds-checked, nothing is
 * allocated from a size field beyond small fixed caps, and any structural problem ends the scan
 * with what was found so far (never an exception to the caller).
 *
 * Pure JVM code (no Android types): unit-tested against real sample files.
 */
object MatroskaIndex {

    data class Chapter(val startUs: Long, val title: String)

    data class Layout(
        /** The file has a reachable `Cues` element, so Media3 seeks by itself. */
        val hasCues: Boolean,
        /** Absolute byte position of each Cluster element (its ID), ascending. Empty if [hasCues]. */
        val clusterPositions: LongArray,
        /** Start time of each cluster, microseconds, same order as [clusterPositions]. */
        val clusterTimesUs: LongArray,
        /** From `Info/Duration`, or the last cluster's time when absent; `-1` if unknown. */
        val durationUs: Long,
        val chapters: List<Chapter>,
    ) {
        /** Whether this layout can make an otherwise unseekable file seekable. */
        val canIndex: Boolean get() = !hasCues && clusterPositions.size >= 2
    }

    /** Random-access bytes. [length] may be -1 when unknown. */
    interface Source {
        val length: Long
        /** Reads up to [len] bytes at [pos]; returns the count, or -1 at end of input. */
        fun read(pos: Long, dst: ByteArray, off: Int, len: Int): Int
    }

    class FileSource(file: File) : Source, AutoCloseable {
        private val raf = RandomAccessFile(file, "r")
        override val length: Long = raf.length()
        override fun read(pos: Long, dst: ByteArray, off: Int, len: Int): Int {
            raf.seek(pos); return raf.read(dst, off, len)
        }
        override fun close() = raf.close()
    }

    // EBML / Matroska element IDs (with their length markers, as written in the file).
    private const val ID_EBML = 0x1A45DFA3L
    internal const val ID_SEGMENT = 0x18538067L
    internal const val ID_SEEK_HEAD = 0x114D9B74L
    private const val ID_SEEK = 0x4DBBL
    private const val ID_SEEK_ID = 0x53ABL
    private const val ID_SEEK_POSITION = 0x53ACL
    internal const val ID_INFO = 0x1549A966L
    internal const val ID_TIMESTAMP_SCALE = 0x2AD7B1L
    private const val ID_DURATION = 0x4489L
    internal const val ID_TRACKS = 0x1654AE6BL
    internal const val ID_CLUSTER = 0x1F43B675L
    internal const val ID_CLUSTER_TIMESTAMP = 0xE7L
    internal const val ID_CUES = 0x1C53BB6BL
    private const val ID_CHAPTERS = 0x1043A770L
    private const val ID_EDITION_ENTRY = 0x45B9L
    private const val ID_EDITION_FLAG_DEFAULT = 0x45DBL
    private const val ID_EDITION_FLAG_HIDDEN = 0x45BDL
    private const val ID_CHAPTER_ATOM = 0xB6L
    private const val ID_CHAPTER_TIME_START = 0x91L
    private const val ID_CHAPTER_FLAG_HIDDEN = 0x98L
    private const val ID_CHAPTER_FLAG_ENABLED = 0x4598L
    private const val ID_CHAPTER_DISPLAY = 0x80L
    private const val ID_CHAP_STRING = 0x85L
    private const val ID_TAGS = 0x1254C367L
    private const val ID_ATTACHMENTS = 0x1941A469L

    internal val LEVEL1 = setOf(ID_SEEK_HEAD, ID_INFO, ID_TRACKS, ID_CLUSTER, ID_CUES, ID_CHAPTERS, ID_TAGS, ID_ATTACHMENTS)

    const val MAX_CLUSTERS = 500_000
    private const val MAX_CHAPTERS = 1_000
    private const val MAX_SMALL_ELEMENT = 1L shl 20 // SeekHead / Info / Chapters read into memory
    private const val RESYNC_WINDOW = 1L shl 20

    /** Scans [src]. Returns null if it is not Matroska/WebM. Never throws on malformed input. */
    fun scan(src: Source, maxClusters: Int = MAX_CLUSTERS): Layout? {
        val r = Reader(src)
        return try {
            scanInternal(r, maxClusters)
        } catch (_: java.io.IOException) {
            null
        }
    }

    fun scan(file: File): Layout? = FileSource(file).use { scan(it) }

    internal class MalformedException : java.io.IOException()

    private fun scanInternal(r: Reader, maxClusters: Int): Layout? {
        // EBML header.
        val headId = r.readId(0) ?: return null
        if (headId.value != ID_EBML) return null
        val headSize = r.readSize(headId.end) ?: return null
        var pos = headSize.end + (headSize.value ?: return null)
        // Segment (skip anything else at the top level, e.g. a second EBML head).
        var segDataStart = -1L
        var segEnd = Long.MAX_VALUE
        while (segDataStart < 0) {
            val id = r.readId(pos) ?: return null
            val size = r.readSize(id.end) ?: return null
            if (id.value == ID_SEGMENT) {
                segDataStart = size.end
                size.value?.let { segEnd = size.end + it }
            } else {
                pos = size.end + (size.value ?: return null)
            }
        }
        if (r.length >= 0) segEnd = minOf(segEnd, r.length)

        var timestampScaleNs = 1_000_000L
        var durationTicks = -1.0
        var cuesAt = -1L
        var chaptersAt = -1L
        var sawCues = false
        var chapters: List<Chapter> = emptyList()
        val positions = LongArrayBuilder()
        val times = LongArrayBuilder()
        val pendingClusterTicks = LongArrayBuilder()

        pos = segDataStart
        while (pos < segEnd) {
            val id = r.readId(pos)
            val size = id?.let { r.readSize(it.end) }
            if (id == null || size == null || (id.value !in LEVEL1 && id.value != 0xECL && id.value != 0xBFL)) {
                // Junk or damage between top-level elements: resynchronise on the next level-1 ID.
                pos = r.resync(pos + 1, minOf(segEnd, pos + RESYNC_WINDOW), LEVEL1) ?: break
                continue
            }
            val dataStart = size.end
            val dataSize = size.value
            when (id.value) {
                ID_SEEK_HEAD -> if (dataSize != null && dataSize <= MAX_SMALL_ELEMENT) {
                    for ((target, rel) in parseSeekHead(r.bytes(dataStart, dataSize.toInt()))) {
                        if (target == ID_CUES) cuesAt = segDataStart + rel
                        if (target == ID_CHAPTERS) chaptersAt = segDataStart + rel
                    }
                }
                ID_INFO -> if (dataSize != null && dataSize <= MAX_SMALL_ELEMENT) {
                    val info = parseInfo(r.bytes(dataStart, dataSize.toInt()))
                    info.first?.let { if (it > 0) timestampScaleNs = it }
                    info.second?.let { durationTicks = it }
                }
                ID_CUES -> sawCues = true
                ID_CHAPTERS -> if (dataSize != null && dataSize <= MAX_SMALL_ELEMENT && chapters.isEmpty()) {
                    chapters = parseChapters(r.bytes(dataStart, dataSize.toInt()))
                }
                ID_CLUSTER -> {
                    // Media3 seeks by itself when the SeekHead points at real Cues: stop scanning
                    // clusters, only chapters (which may sit after the clusters) are still wanted.
                    if (cuesAt >= 0 && r.idAt(cuesAt) == ID_CUES) {
                        if (chapters.isEmpty() && chaptersAt >= 0) chapters = readChaptersAt(r, chaptersAt)
                        return Layout(true, LongArray(0), LongArray(0), durationUs(durationTicks, timestampScaleNs, -1), chapters)
                    }
                    if (positions.size >= maxClusters) break
                    val ticks = clusterTimestamp(r, dataStart, dataSize, segEnd)
                    if (ticks != null) { positions.add(pos); pendingClusterTicks.add(ticks) }
                    if (dataSize == null) {
                        // Unknown size (live recordings): walk the children to find its end.
                        pos = endOfUnknownCluster(r, dataStart, segEnd) ?: break
                        continue
                    }
                }
            }
            if (dataSize == null) break // unknown size on anything but a Cluster: can't continue
            pos = dataStart + dataSize
        }
        if (chapters.isEmpty() && chaptersAt >= 0) chapters = readChaptersAt(r, chaptersAt)
        val hasCues = sawCues || (cuesAt >= 0 && r.idAt(cuesAt) == ID_CUES)
        for (i in 0 until pendingClusterTicks.size) times.add(ticksToUs(pendingClusterTicks[i], timestampScaleNs))
        // Clusters must be in time order for a binary-searched index; drop any that go backwards.
        val (p, t) = monotonic(positions.toArray(), times.toArray())
        val lastUs = if (t.isNotEmpty()) t.last() else -1
        return Layout(hasCues, if (hasCues) LongArray(0) else p, if (hasCues) LongArray(0) else t,
            durationUs(durationTicks, timestampScaleNs, lastUs), chapters)
    }

    private fun monotonic(p: LongArray, t: LongArray): Pair<LongArray, LongArray> {
        val keepP = LongArrayBuilder(); val keepT = LongArrayBuilder()
        var last = Long.MIN_VALUE
        for (i in p.indices) if (t[i] > last || (i == 0)) { keepP.add(p[i]); keepT.add(t[i]); last = t[i] }
        return keepP.toArray() to keepT.toArray()
    }

    private fun durationUs(ticks: Double, scaleNs: Long, fallbackUs: Long): Long =
        if (ticks > 0 && ticks.isFinite()) (ticks * scaleNs / 1000.0).toLong() else fallbackUs

    private fun ticksToUs(ticks: Long, scaleNs: Long): Long =
        if (ticks > Long.MAX_VALUE / scaleNs) Long.MAX_VALUE / 1000 else ticks * scaleNs / 1000

    /** First `Timestamp` child of a cluster (it is required to come first; we look a little further). */
    private fun clusterTimestamp(r: Reader, dataStart: Long, dataSize: Long?, segEnd: Long): Long? {
        val end = if (dataSize != null) minOf(dataStart + dataSize, segEnd) else segEnd
        var p = dataStart
        repeat(4) {
            if (p >= end) return null
            val id = r.readId(p) ?: return null
            val size = r.readSize(id.end) ?: return null
            val len = size.value ?: return null
            if (id.value == ID_CLUSTER_TIMESTAMP) return if (len in 1..8) uint(r.bytes(size.end, len.toInt())) else null
            p = size.end + len
        }
        return null
    }

    /** Children of an unknown-size cluster end where the next level-1 element starts. */
    private fun endOfUnknownCluster(r: Reader, dataStart: Long, segEnd: Long): Long? {
        var p = dataStart
        while (p < segEnd) {
            val id = r.readId(p) ?: return r.resync(p + 1, minOf(segEnd, p + RESYNC_WINDOW), LEVEL1)
            if (id.value in LEVEL1) return p
            val size = r.readSize(id.end)?.takeIf { it.value != null }
                ?: return r.resync(p + 1, minOf(segEnd, p + RESYNC_WINDOW), LEVEL1)
            p = size.end + size.value!!
        }
        return null
    }

    private fun readChaptersAt(r: Reader, at: Long): List<Chapter> {
        val id = r.readId(at) ?: return emptyList()
        if (id.value != ID_CHAPTERS) return emptyList()
        val size = r.readSize(id.end) ?: return emptyList()
        val len = size.value ?: return emptyList()
        if (len > MAX_SMALL_ELEMENT) return emptyList()
        return parseChapters(r.bytes(size.end, len.toInt()))
    }

    // ------------------------------------------------------------------ in-memory element parsing

    internal fun parseSeekHead(b: ByteArray): List<Pair<Long, Long>> {
        val out = ArrayList<Pair<Long, Long>>()
        children(b, 0, b.size) { id, s, e ->
            if (id == ID_SEEK) {
                var target = -1L; var position = -1L
                children(b, s, e) { cid, cs, ce ->
                    if (cid == ID_SEEK_ID) target = uint(b, cs, ce) ?: -1
                    if (cid == ID_SEEK_POSITION) position = uint(b, cs, ce) ?: -1
                }
                if (target >= 0 && position >= 0) out += target to position
            }
        }
        return out
    }

    /** (TimestampScale, Duration in ticks). */
    private fun parseInfo(b: ByteArray): Pair<Long?, Double?> {
        var scale: Long? = null; var dur: Double? = null
        children(b, 0, b.size) { id, s, e ->
            when (id) {
                ID_TIMESTAMP_SCALE -> scale = uint(b, s, e)
                ID_DURATION -> dur = when (e - s) {
                    4 -> java.lang.Float.intBitsToFloat(uint(b, s, e)!!.toInt()).toDouble()
                    8 -> java.lang.Double.longBitsToDouble(uint(b, s, e)!!)
                    else -> null
                }
            }
        }
        return scale to dur
    }

    /** Top-level atoms of the default (else first visible) edition, sorted by start time. */
    internal fun parseChapters(b: ByteArray): List<Chapter> {
        val editions = ArrayList<Pair<Boolean, List<Chapter>>>()
        children(b, 0, b.size) { id, s, e ->
            if (id != ID_EDITION_ENTRY) return@children
            var isDefault = false; var hidden = false
            val atoms = ArrayList<Chapter>()
            children(b, s, e) { cid, cs, ce ->
                when (cid) {
                    ID_EDITION_FLAG_DEFAULT -> isDefault = (uint(b, cs, ce) ?: 0) != 0L
                    ID_EDITION_FLAG_HIDDEN -> hidden = (uint(b, cs, ce) ?: 0) != 0L
                    ID_CHAPTER_ATOM -> if (atoms.size < MAX_CHAPTERS) parseAtom(b, cs, ce)?.let { atoms += it }
                }
            }
            if (!hidden) editions += isDefault to atoms
        }
        val chosen = editions.firstOrNull { it.first } ?: editions.firstOrNull() ?: return emptyList()
        return chosen.second.sortedBy { it.startUs }.distinctBy { it.startUs }
    }

    private fun parseAtom(b: ByteArray, s: Int, e: Int): Chapter? {
        var startNs = -1L; var title: String? = null; var hidden = false; var enabled = true
        children(b, s, e) { id, cs, ce ->
            when (id) {
                ID_CHAPTER_TIME_START -> startNs = uint(b, cs, ce) ?: -1
                ID_CHAPTER_FLAG_HIDDEN -> hidden = (uint(b, cs, ce) ?: 0) != 0L
                ID_CHAPTER_FLAG_ENABLED -> enabled = (uint(b, cs, ce) ?: 1) != 0L
                ID_CHAPTER_DISPLAY -> if (title == null) children(b, cs, ce) { did, ds, de ->
                    if (did == ID_CHAP_STRING && title == null) title = sanitize(String(b, ds, de - ds, Charsets.UTF_8))
                }
            }
        }
        if (startNs < 0 || hidden || !enabled) return null
        return Chapter(startNs / 1000, title?.takeIf { it.isNotBlank() } ?: "")
    }

    private fun sanitize(s: String): String =
        s.replace(Regex("[\\p{Cntrl}\\u200B-\\u200F\\u202A-\\u202E\\u2066-\\u2069]"), "").trim().take(100)

    /** Iterates the child elements in b[start, end); stops quietly on malformed data. */
    internal inline fun children(b: ByteArray, start: Int, end: Int, f: (id: Long, s: Int, e: Int) -> Unit) {
        var p = start
        while (p < end) {
            val idLen = vintLength(b[p].toInt() and 0xFF)
            if (idLen == 0 || idLen > 4 || p + idLen > end) return
            var id = 0L
            for (i in 0 until idLen) id = (id shl 8) or (b[p + i].toLong() and 0xFF)
            p += idLen
            if (p >= end) return
            val sLen = vintLength(b[p].toInt() and 0xFF)
            if (sLen == 0 || p + sLen > end) return
            var size = (b[p].toLong() and 0xFF) and ((0xFF shr sLen).toLong())
            for (i in 1 until sLen) size = (size shl 8) or (b[p + i].toLong() and 0xFF)
            p += sLen
            if (size < 0 || size > end - p) return
            f(id, p, p + size.toInt())
            p += size.toInt()
        }
    }

    internal fun uint(b: ByteArray, s: Int, e: Int): Long? {
        if (e - s !in 1..8) return null
        var v = 0L
        for (i in s until e) v = (v shl 8) or (b[i].toLong() and 0xFF)
        return v
    }

    private fun uint(b: ByteArray): Long? = uint(b, 0, b.size)

    internal fun vintLength(first: Int): Int {
        if (first == 0) return 0
        var mask = 0x80; var n = 1
        while (first and mask == 0) { mask = mask shr 1; n++ }
        return n
    }

    // ------------------------------------------------------------------ buffered random reads

    internal class Vint(val value: Long?, val end: Long)

    /** [ahead]: how much is read at once; little where most of the file is passed over. */
    internal class Reader(private val src: Source, ahead: Int = 64 * 1024) {
        val length = src.length
        private val buf = ByteArray(ahead)
        private var bufPos = -1L
        private var bufLen = 0

        private fun byteAt(p: Long): Int {
            if (p < 0) return -1
            if (bufPos < 0 || p < bufPos || p >= bufPos + bufLen) {
                bufPos = p
                bufLen = maxOf(0, src.read(p, buf, 0, buf.size))
                if (bufLen == 0) return -1
            }
            return buf[(p - bufPos).toInt()].toInt() and 0xFF
        }

        fun bytes(p: Long, len: Int): ByteArray {
            if (len < 0 || p < 0) throw MalformedException()
            val out = ByteArray(len)
            var done = 0
            while (done < len) {
                val n = src.read(p + done, out, done, len - done)
                if (n <= 0) throw MalformedException()
                done += n
            }
            return out
        }

        /** An element ID (marker bits kept), 1–4 bytes. */
        fun readId(p: Long): Vint? {
            val first = byteAt(p); if (first <= 0) return null
            val n = vintLength(first); if (n > 4) return null
            var v = first.toLong()
            for (i in 1 until n) { val c = byteAt(p + i); if (c < 0) return null; v = (v shl 8) or c.toLong() }
            return Vint(v, p + n)
        }

        fun idAt(p: Long): Long? = readId(p)?.value

        /** An element size, 1–8 bytes; value null = "unknown size" (all ones). */
        fun readSize(p: Long): Vint? {
            val first = byteAt(p); if (first <= 0) return null
            val n = vintLength(first); if (n > 8) return null
            var v = (first and (0xFF shr n)).toLong()
            var allOnes = v == (0xFF shr n).toLong()
            for (i in 1 until n) {
                val c = byteAt(p + i); if (c < 0) return null
                v = (v shl 8) or c.toLong(); if (c != 0xFF) allOnes = false
            }
            return Vint(if (allOnes) null else v, p + n)
        }

        /** Position of the next 4-byte ID from [ids] in [from, until), or null. */
        fun resync(from: Long, until: Long, ids: Set<Long>): Long? {
            var p = from
            while (p + 4 <= until) {
                val b0 = byteAt(p); if (b0 < 0) return null
                if (b0 in 0x10..0x1F) {
                    val id = readId(p)
                    if (id != null && id.value in ids && readSize(id.end) != null) return p
                }
                p++
            }
            return null
        }
    }

    private class LongArrayBuilder {
        private var a = LongArray(64)
        var size = 0; private set
        fun add(v: Long) { if (size == a.size) a = a.copyOf(size * 2); a[size++] = v }
        operator fun get(i: Int) = a[i]
        fun toArray() = a.copyOf(size)
    }
}
