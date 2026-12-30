package com.zinccast.app.cast

import com.zinccast.app.player.MatroskaIndex
import com.zinccast.app.player.MatroskaIndex.MalformedException
import com.zinccast.app.player.MatroskaIndex.Reader
import com.zinccast.app.player.MatroskaIndex.children
import com.zinccast.app.player.MatroskaIndex.uint
import com.zinccast.app.player.TrackOptions
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.util.Locale
import java.util.zip.Inflater

/**
 * The sounds and subtitles inside a film file (Matroska, MP4), and how to give a TV only some of them.
 *
 * DLNA has no command for "the second sound", and TVs pick one by rules of their own. So the phone
 * decides: the TV gets the same file in which a few bytes make every other sound a kind of track
 * that players pass over ([Patch]). The file keeps its length and every other byte, so skipping
 * works as before, nothing is converted and nothing is written to storage.
 *
 * Matroska: the track's type becomes "control" and its format one that nobody knows; most players
 * go by the type, those built on Android's Media3 only by the format. Removing its entry instead would be tidier, but then
 * the film's data names a track that doesn't exist, and FFmpeg drops the rest of the block group
 * there (tried on 2026-12-29: 10 of 480 pictures were left). MP4: the track's box becomes free space.
 *
 * The input is untrusted: sizes are checked, and what is read into memory is capped. Pure.
 */
object FilmTracks {
    enum class Kind { PICTURE, SOUND, SUBTITLE }

    /** [bytes] to put in place of what the file has [at] this position. */
    class Patch(val at: Long, val bytes: ByteArray)

    class Track internal constructor(
        /** The file's own number for it. */
        val number: Long,
        val kind: Kind,
        /** As Media3 names it, or null for a format not known here. */
        val mime: String?,
        val language: String?,
        val name: String?,
        val channels: Int,
        /** Makes players pass over this track. */
        val hide: List<Patch>,
        /** Makes them take it by themselves. */
        val prefer: List<Patch>,
        internal val packing: Packing = Packing.None,
        internal val table: LongRange? = null,
        internal val timescale: Long = 0,
    ) {
        /** Subtitles made of words, which can be sent beside the film. Others are pictures. */
        val isText: Boolean get() = mime in TEXTS && packing != Packing.Unknown

        val title: String get() {
            val language = TrackOptions.languageLabel(language)
            val name = name?.trim()?.takeIf { it.isNotEmpty() && !it.equals(language, ignoreCase = true) }
            return when {
                name == null -> language
                kind == Kind.SUBTITLE || this.language == null || this.language.equals("und", ignoreCase = true) -> name
                else -> "$language · $name"
            }
        }

        val detail: String get() = listOfNotNull(
            TrackOptions.codecLabel(mime) ?: TrackOptions.textFormatLabel(mime, null) ?: "Timed text".takeIf { mime == TX3G },
            TrackOptions.channelLabel(channels).takeIf { kind == Kind.SOUND },
        ).joinToString(" · ")
    }

    class Film internal constructor(
        val tracks: List<Track>,
        internal val matroska: Matroska?,
        /** What to change so that a TV shows an upright phone film steadily ([SteadyPictures]). */
        val steady: List<Patch> = emptyList(),
    ) {
        val sounds = tracks.filter { it.kind == Kind.SOUND }
        val subtitles = tracks.filter { it.kind == Kind.SUBTITLE }
    }

    /** Where the parts of a Matroska file are. */
    internal class Matroska(val segment: Long, val end: Long, val firstCluster: Long, val cues: Long, val scaleNs: Long)

    /** How the blocks of a track are packed. */
    internal sealed interface Packing {
        data object None : Packing
        data object Zlib : Packing
        class Prefix(val bytes: ByteArray) : Packing
        data object Unknown : Packing
    }

    private const val SRT = "application/x-subrip"
    private const val SSA = "text/x-ssa"
    private const val VTT = "text/vtt"
    private const val TX3G = "application/x-quicktime-tx3g"
    private val TEXTS = setOf(SRT, SSA, VTT, TX3G)

    private const val MOST_TRACKS = 200
    private const val MOST_HEADER = 4L shl 20
    private const val MOST_CUES = 32L shl 20
    private const val MOST_MOOV = 64L shl 20
    private const val MOST_LINES = 60_000
    private const val LONGEST_LINE = 64 * 1024

    /** Null for a file of another kind, or one that can't be made sense of. */
    fun read(src: MatroskaIndex.Source): Film? = try {
        val r = Reader(src, 4 * 1024)
        val head = r.bytes(0, 12)
        when {
            uint(head, 0, 4) == 0x1A45DFA3L -> readMatroska(r)
            text(head, 4) in setOf("ftyp", "moov", "free", "skip", "wide", "mdat") -> readMp4(r)
            else -> null
        }
    } catch (_: IOException) {
        null
    }

    // ------------------------------------------------------------------ Matroska

    private fun readMatroska(r: Reader): Film? {
        var pos = 0L
        var segment = -1L
        var end = r.length.takeIf { it >= 0 } ?: Long.MAX_VALUE
        while (segment < 0) {
            val id = r.readId(pos) ?: return null
            val size = r.readSize(id.end) ?: return null
            if (id.value == MatroskaIndex.ID_SEGMENT) {
                segment = size.end
                size.value?.let { end = minOf(end, size.end + it) }
            } else pos = size.end + (size.value ?: return null)
        }
        var scaleNs = 1_000_000L
        var tracksAt = -1L
        var cues = -1L
        var cluster = -1L
        pos = segment
        while (pos < end) {
            val id = r.readId(pos) ?: break
            val size = r.readSize(id.end) ?: break
            when (id.value) {
                MatroskaIndex.ID_CLUSTER -> { cluster = pos; break }
                MatroskaIndex.ID_TRACKS -> tracksAt = pos
                MatroskaIndex.ID_CUES -> cues = pos
                MatroskaIndex.ID_SEEK_HEAD -> for ((target, at) in MatroskaIndex.parseSeekHead(content(r, size, MOST_HEADER))) {
                    if (target == MatroskaIndex.ID_CUES && cues < 0) cues = segment + at
                    if (target == MatroskaIndex.ID_TRACKS && tracksAt < 0) tracksAt = segment + at
                }
                MatroskaIndex.ID_INFO -> {
                    val b = content(r, size, MOST_HEADER)
                    children(b, 0, b.size) { i, s, e -> if (i == MatroskaIndex.ID_TIMESTAMP_SCALE) uint(b, s, e)?.takeIf { it > 0 }?.let { scaleNs = it } }
                }
            }
            pos = size.end + (size.value ?: break)
        }
        val id = r.readId(tracksAt)?.takeIf { it.value == MatroskaIndex.ID_TRACKS } ?: return null
        val size = r.readSize(id.end) ?: return null
        val b = content(r, size, MOST_HEADER)
        val tracks = ArrayList<Track>()
        children(b, 0, b.size) { i, s, e ->
            if (i == 0xAEL && tracks.size < MOST_TRACKS) matroskaTrack(b, s, e, size.end)?.let { tracks += it }
        }
        return Film(tracks, Matroska(segment, end, cluster, cues, scaleNs))
    }

    private fun content(r: Reader, size: MatroskaIndex.Vint, most: Long): ByteArray {
        val n = size.value ?: throw MalformedException()
        if (n > most) throw MalformedException()
        return r.bytes(size.end, n.toInt())
    }

    /** The entry b[from, to); [base] is where b begins in the file. */
    private fun matroskaTrack(b: ByteArray, from: Int, to: Int, base: Long): Track? {
        var number = 0L
        var type = 0L
        var typeAt = -1
        var defaultAt = -1
        var codec = ""
        var codecAt = -1
        var language: String? = null
        var tag: String? = null
        var name: String? = null
        var channels = 0
        var packing: Packing = Packing.None
        children(b, from, to) { id, s, e ->
            when (id) {
                0xD7L -> number = uint(b, s, e) ?: 0
                0x83L -> { type = uint(b, s, e) ?: 0; typeAt = e - 1 }
                0x88L -> if (e > s) defaultAt = e - 1
                0x86L -> { codec = string(b, s, e); if (e > s) codecAt = s }
                0x22B59CL -> language = string(b, s, e)
                0x22B59DL -> tag = string(b, s, e)
                0x536EL -> name = string(b, s, e)
                0xE1L -> children(b, s, e) { i, cs, ce -> if (i == 0x9FL) channels = uint(b, cs, ce)?.toInt() ?: 0 }
                0x6D80L -> packing = packing(b, s, e)
            }
        }
        val kind = when (type) { 1L -> Kind.PICTURE; 2L -> Kind.SOUND; 0x11L -> Kind.SUBTITLE; else -> return null }
        if (number <= 0) return null
        return Track(
            number, kind, matroskaMime(codec),
            // Without a language a Matroska track counts as English, by the format's own rule.
            tag?.ifBlank { null } ?: language?.ifBlank { null } ?: "eng",
            name, if (kind == Kind.SOUND) maxOf(channels, 1) else 0,
            hide = listOf(typeAt to CONTROL, codecAt to 'X'.code.toByte()).filter { it.first >= 0 }.map { (at, byte) -> Patch(base + at, byteArrayOf(byte)) },
            prefer = if (defaultAt >= 0) listOf(Patch(base + defaultAt, byteArrayOf(1))) else emptyList(),
            packing = packing,
        )
    }

    /** The Matroska track type for menus, which nobody plays. */
    private const val CONTROL: Byte = 0x20

    private fun packing(b: ByteArray, from: Int, to: Int): Packing {
        var found: Packing = Packing.None
        children(b, from, to) { id, s, e ->
            if (id != 0x6240L) return@children
            var algorithm = 0L
            var settings = ByteArray(0)
            var compressed = false
            var type = 0L
            children(b, s, e) { i, cs, ce ->
                if (i == 0x5033L) type = uint(b, cs, ce) ?: 0
                if (i == 0x5034L) {
                    compressed = true
                    children(b, cs, ce) { k, ks, ke ->
                        if (k == 0x4254L) algorithm = uint(b, ks, ke) ?: 0
                        if (k == 0x4255L) settings = b.copyOfRange(ks, ke)
                    }
                }
            }
            found = when {
                type != 0L || !compressed || found != Packing.None -> Packing.Unknown // encrypted, or packed twice
                algorithm == 0L -> Packing.Zlib
                algorithm == 3L -> Packing.Prefix(settings)
                else -> Packing.Unknown
            }
        }
        return found
    }

    private fun matroskaMime(codec: String): String? = when {
        codec.startsWith("A_AAC") -> "audio/mp4a-latm"
        codec == "A_AC3" || codec.startsWith("A_AC3/") -> "audio/ac3"
        codec == "A_EAC3" -> "audio/eac3"
        codec == "A_DTS" -> "audio/vnd.dts"
        codec == "A_DTS/EXPRESS" || codec == "A_DTS/LOSSLESS" -> "audio/vnd.dts.hd"
        codec == "A_TRUEHD" -> "audio/true-hd"
        codec == "A_OPUS" -> "audio/opus"
        codec == "A_VORBIS" -> "audio/vorbis"
        codec == "A_FLAC" -> "audio/flac"
        codec == "A_MPEG/L3" -> "audio/mpeg"
        codec == "A_MPEG/L2" -> "audio/mpeg-L2"
        codec.startsWith("A_PCM") -> "audio/raw"
        codec == "S_TEXT/UTF8" || codec == "S_TEXT/ASCII" -> SRT
        codec in setOf("S_TEXT/ASS", "S_TEXT/SSA", "S_ASS", "S_SSA") -> SSA
        codec == "S_TEXT/WEBVTT" -> VTT
        codec == "S_HDMV/PGS" -> "application/pgs"
        codec == "S_VOBSUB" -> "application/vobsub"
        codec == "S_DVBSUB" -> "application/dvbsubs"
        codec == "V_MPEGH/ISO/HEVC" -> "video/hevc"
        codec == "V_MPEG4/ISO/AVC" -> "video/avc"
        else -> null
    }

    // ------------------------------------------------------------------ MP4

    private class Box(val type: String, val at: Long, val from: Long, val to: Long)

    /** The boxes in [from, to); stops quietly where one makes no sense. */
    private fun boxes(r: Reader, from: Long, to: Long): Sequence<Box> = sequence {
        var pos = from
        var n = 0
        while (pos + 8 <= to && n++ < 10_000) {
            val h = r.bytes(pos, 8)
            var size = uint(h, 0, 4)!!
            var head = 8
            if (size == 1L) { size = uint(r.bytes(pos + 8, 8), 0, 8)!!; head = 16 }
            if (size == 0L) size = to - pos
            if (size < head || size > to - pos) return@sequence
            yield(Box(text(h, 4), pos, pos + head, pos + size))
            pos += size
        }
    }

    private fun Sequence<Box>.of(type: String) = firstOrNull { it.type == type }

    private fun readMp4(r: Reader): Film? {
        if (r.length < 0) return null
        val moov = boxes(r, 0, r.length).of("moov") ?: return null
        val traks = boxes(r, moov.from, moov.to).filter { it.type == "trak" }.take(MOST_TRACKS).toList()
        val steady = try { traks.flatMap { steady(r, it) } } catch (_: IOException) { emptyList() } // the film is still a film
        return Film(traks.mapNotNull { mp4Track(r, it) }, null, steady)
    }

    /** For a picture track with a mark to turn it by a quarter; nothing for any other. */
    private fun steady(r: Reader, trak: Box): List<Patch> {
        val tkhd = boxes(r, trak.from, trak.to).of("tkhd") ?: return emptyList()
        val mark = tkhd.from + if (r.bytes(tkhd.from, 1)[0].toInt() == 1) 52 else 40
        val turned = r.bytes(mark, 20).let { m -> uint(m, 0, 4) == 0L && uint(m, 4, 8) != 0L && uint(m, 12, 16) != 0L && uint(m, 16, 20) == 0L }
        if (!turned) return emptyList()
        val media = boxes(r, trak.from, trak.to).of("mdia")?.let { boxes(r, it.from, it.to).toList() } ?: return emptyList()
        if (media.firstOrNull { it.type == "hdlr" }?.let { text(r.bytes(it.from, 12), 8) } != "vide") return emptyList()
        val mdhd = media.firstOrNull { it.type == "mdhd" } ?: return emptyList()
        val scale = r.bytes(mdhd.from, 24).let { if (it[0].toInt() == 1) uint(it, 20, 24) else uint(it, 12, 16) } ?: return emptyList()
        val minf = media.firstOrNull { it.type == "minf" } ?: return emptyList()
        val stbl = boxes(r, minf.from, minf.to).of("stbl")?.let { boxes(r, it.from, it.to).toList() } ?: return emptyList()
        return buildList {
            val stsd = stbl.firstOrNull { it.type == "stsd" }
            val entry = stsd?.let { boxes(r, it.from + 8, it.to).firstOrNull() }
            entry?.let { boxes(r, it.from + PICTURE_ENTRY, it.to).of("colr") }?.takeIf { it.to - it.from >= 10 }?.let { colr ->
                SteadyPictures.colour(r.bytes(colr.from, 10))?.let { add(Patch(colr.from + SteadyPictures.COLOUR_AT, it)) }
            }
            // With pictures out of order ("ctts") the times are the sum of two tables; phones' cameras don't write it.
            val stts = stbl.firstOrNull { it.type == "stts" }?.takeIf { it.to - it.from <= MOST_HEADER }
            if (stts != null && stbl.none { it.type == "ctts" }) {
                SteadyPictures.even(r.bytes(stts.from, (stts.to - stts.from).toInt()), scale)?.let { add(Patch(stts.from, it)) }
            }
        }
    }

    /** What stands before the boxes in a picture track's entry. */
    private const val PICTURE_ENTRY = 78

    private fun mp4Track(r: Reader, trak: Box): Track? {
        val inside = boxes(r, trak.from, trak.to).toList()
        val tkhd = inside.firstOrNull { it.type == "tkhd" } ?: return null
        val media = inside.firstOrNull { it.type == "mdia" }?.let { boxes(r, it.from, it.to).toList() } ?: return null
        val mdhd = media.firstOrNull { it.type == "mdhd" } ?: return null
        val handler = media.firstOrNull { it.type == "hdlr" }?.let { text(r.bytes(it.from, 12), 8) } ?: return null
        val minf = media.firstOrNull { it.type == "minf" } ?: return null
        val stbl = boxes(r, minf.from, minf.to).of("stbl") ?: return null
        val stsd = boxes(r, stbl.from, stbl.to).of("stsd") ?: return null
        val entry = boxes(r, stsd.from + 8, stsd.to).firstOrNull()
        val kind = when (handler) { "vide" -> Kind.PICTURE; "soun" -> Kind.SOUND; "sbtl", "subt", "text", "clcp" -> Kind.SUBTITLE; else -> return null }
        val head = r.bytes(tkhd.from, 24)
        val number = (if (head[0].toInt() == 1) uint(head, 20, 24) else uint(head, 12, 16)) ?: 0
        val wide = r.bytes(mdhd.from, 1)[0].toInt() == 1
        val times = r.bytes(mdhd.from, if (wide) 34 else 22)
        val language = media.firstOrNull { it.type == "elng" }?.let { words(r, it.from + 4, it.to) }
            ?: packedLanguage(uint(times, times.size - 2, times.size)!!.toInt())
        val name = inside.firstOrNull { it.type == "udta" }?.let { boxes(r, it.from, it.to).of("name") }?.let { words(r, it.from, it.to) }
        val flags = head[3].toInt() or 1 // "enabled"
        return Track(
            number, kind, entry?.let { mp4Mime(it.type) }, language, name,
            if (kind == Kind.SOUND && entry != null) uint(r.bytes(entry.from + 16, 2), 0, 2)!!.toInt() else 0,
            hide = listOf(Patch(trak.at + 4, "free".toByteArray())),
            prefer = listOf(Patch(tkhd.from + 3, byteArrayOf(flags.toByte()))),
            table = stbl.from until stbl.to,
            timescale = (if (wide) uint(times, 20, 24) else uint(times, 12, 16)) ?: 0,
        )
    }

    private fun words(r: Reader, from: Long, to: Long): String? {
        val n = (to - from).coerceIn(0, 200).toInt()
        return string(r.bytes(from, n), 0, n).ifBlank { null }
    }

    /** Three letters of five bits each. */
    private fun packedLanguage(v: Int): String? {
        val s = (2 downTo 0).map { ((v shr (it * 5)) and 0x1F) + 0x60 }
        return if (s.all { it in 'a'.code..'z'.code }) s.joinToString("") { it.toChar().toString() } else null
    }

    private fun mp4Mime(type: String): String? = when (type) {
        "mp4a" -> "audio/mp4a-latm"
        "ac-3" -> "audio/ac3"
        "ec-3" -> "audio/eac3"
        "dtsc", "dtse" -> "audio/vnd.dts"
        "dtsh", "dtsl" -> "audio/vnd.dts.hd"
        "mlpa" -> "audio/true-hd"
        "Opus" -> "audio/opus"
        "fLaC" -> "audio/flac"
        "alac" -> "audio/alac"
        ".mp3" -> "audio/mpeg"
        "tx3g" -> TX3G
        "avc1", "avc3" -> "video/avc"
        "hvc1", "hev1" -> "video/hevc"
        else -> null
    }

    // ------------------------------------------------------------------ what the TV gets

    /**
     * What to change in [film] so that a TV plays only [sound] and, with [subtitles], shows none of
     * the file's own subtitles but [keep]. Null [sound]: the TV picks.
     */
    fun patches(film: Film, sound: Track?, subtitles: Boolean, keep: Track?): List<Patch> = buildList {
        if (sound != null && film.sounds.size > 1) {
            film.sounds.filter { it !== sound }.forEach { addAll(it.hide) }
            addAll(sound.prefer)
        }
        if (subtitles) {
            film.subtitles.filter { it !== keep }.forEach { addAll(it.hide) }
            keep?.let { addAll(it.prefer) }
        }
    }.sortedBy { it.at }

    /** Puts the part of [patches] that falls into the [count] bytes of [data] read [at] into them. */
    fun apply(patches: List<Patch>, at: Long, data: ByteArray, count: Int) {
        for (p in patches) {
            val from = maxOf(p.at, at)
            val to = minOf(p.at + p.bytes.size, at + count)
            if (from < to) p.bytes.copyInto(data, (from - at).toInt(), (from - p.at).toInt(), (to - p.at).toInt())
        }
    }

    // ------------------------------------------------------------------ subtitles out of the file

    internal class Line(val startMs: Long, val endMs: Long?, val data: ByteArray)

    /**
     * The words of [track] as an SRT or ASS file, or null if it has none that can be read. Goes
     * through the whole film if the file has no index for them; [goOn] is asked now and then.
     */
    fun subtitleFile(src: MatroskaIndex.Source, film: Film, track: Track, goOn: () -> Boolean = { true }): ByteArray? {
        if (!track.isText) return null
        val r = Reader(src, 4 * 1024)
        val lines = try {
            film.matroska?.let { m ->
                val quick = try { indexed(r, m, track) } catch (_: IOException) { null } // a damaged index
                quick ?: scanned(r, m, track, goOn)
            } ?: track.table?.let { fromTable(r, it, track) }
        } catch (_: IOException) {
            null
        }
        return lines?.takeIf { it.isNotEmpty() }?.let { write(track, it) }
    }

    /** The lines that the film's index names; null if it doesn't name them exactly. */
    private fun indexed(r: Reader, m: Matroska, track: Track): List<Line>? {
        val id = r.readId(m.cues)?.takeIf { it.value == MatroskaIndex.ID_CUES } ?: return null
        val size = r.readSize(id.end)?.takeIf { (it.value ?: Long.MAX_VALUE) <= MOST_CUES } ?: return null
        val b = content(r, size, MOST_CUES)
        val places = ArrayList<LongArray>()
        var exact = true
        children(b, 0, b.size) { point, s, e ->
            if (point == 0xBBL) children(b, s, e) { positions, ps, pe ->
                if (positions == 0xB7L) {
                    var number = 0L; var cluster = -1L; var within = -1L
                    children(b, ps, pe) { i, cs, ce ->
                        when (i) {
                            0xF7L -> number = uint(b, cs, ce) ?: 0
                            0xF1L -> cluster = uint(b, cs, ce) ?: -1
                            0xF0L -> within = uint(b, cs, ce) ?: -1
                        }
                    }
                    if (number == track.number) {
                        if (cluster < 0 || within < 0 || places.size >= MOST_LINES) exact = false
                        else places += longArrayOf(m.segment + cluster, within)
                    }
                }
            }
        }
        if (!exact || places.isEmpty()) return null
        val out = ArrayList<Line>(places.size)
        var clusterAt = -1L
        var data = 0L
        var ticks = 0L
        for ((cluster, within) in places) {
            if (cluster != clusterAt) {
                val c = r.readId(cluster)?.takeIf { it.value == MatroskaIndex.ID_CLUSTER } ?: return null
                data = r.readSize(c.end)?.end ?: return null
                val t = r.readId(data)?.takeIf { it.value == MatroskaIndex.ID_CLUSTER_TIMESTAMP } ?: return null
                ticks = content(r, r.readSize(t.end) ?: return null, 8).let { uint(it, 0, it.size) } ?: return null
                clusterAt = cluster
            }
            val block = r.readId(data + within) ?: return null
            if (block.value != BLOCK_GROUP && block.value != SIMPLE_BLOCK) return null
            out += line(r, block, m, track, ticks) ?: return null
        }
        return out
    }

    private const val BLOCK_GROUP = 0xA0L
    private const val SIMPLE_BLOCK = 0xA3L

    /** Every line of the film, one after the other. Pictures and sound are passed over unread. */
    private fun scanned(r: Reader, m: Matroska, track: Track, goOn: () -> Boolean): List<Line>? {
        val out = ArrayList<Line>()
        var pos = m.firstCluster.takeIf { it >= 0 } ?: return null
        var ticks = 0L
        var seen = 0
        while (pos < m.end) {
            if (++seen and 0xFF == 0 && !goOn()) return null
            val id = r.readId(pos) ?: break
            val size = r.readSize(id.end) ?: break
            // What a cluster holds is read as if it stood by itself; that also fits clusters without a length.
            if (id.value == MatroskaIndex.ID_CLUSTER) { pos = size.end; continue }
            val length = size.value ?: break
            when (id.value) {
                MatroskaIndex.ID_CLUSTER_TIMESTAMP -> ticks = content(r, size, 8).let { uint(it, 0, it.size) } ?: ticks
                BLOCK_GROUP, SIMPLE_BLOCK -> if (out.size < MOST_LINES) line(r, id, m, track, ticks)?.let { out += it }
            }
            pos = size.end + length
        }
        return out
    }

    /** The line in the block (or group) at [id], if it belongs to [track]. */
    private fun line(r: Reader, id: MatroskaIndex.Vint, m: Matroska, track: Track, clusterTicks: Long): Line? {
        val size = r.readSize(id.end) ?: return null
        val end = size.end + (size.value ?: return null)
        var from = size.end
        var to = end
        var duration: Long? = null
        if (id.value == BLOCK_GROUP) {
            from = -1
            var p = size.end
            while (p < end) {
                val i = r.readId(p) ?: break
                val s = r.readSize(i.end) ?: break
                val n = s.value ?: break
                if (i.value == 0xA1L) {
                    from = s.end; to = s.end + n
                    if (r.readSize(from)?.value != track.number) return null
                }
                if (i.value == 0x9BL && n in 1..8) duration = uint(r.bytes(s.end, n.toInt()), 0, n.toInt())
                p = s.end + n
            }
            if (from < 0) return null
        }
        val number = r.readSize(from) ?: return null
        if (number.value != track.number || to - number.end < 3 || to - number.end > LONGEST_LINE) return null
        val b = r.bytes(number.end, (to - number.end).toInt())
        if (b[2].toInt() and 0x06 != 0) return null // several in one block: not for subtitles
        val ticks = clusterTicks + ((b[0].toInt() shl 8) or (b[1].toInt() and 0xFF))
        val data = unpack(track.packing, b.copyOfRange(3, b.size)) ?: return null
        return Line(ms(ticks, m.scaleNs), duration?.let { ms(ticks + it, m.scaleNs) }, data)
    }

    private fun ms(ticks: Long, scaleNs: Long) = (ticks.toDouble() * scaleNs / 1e6).toLong()

    private fun unpack(packing: Packing, data: ByteArray): ByteArray? = when (packing) {
        Packing.None -> data
        is Packing.Prefix -> packing.bytes + data
        Packing.Zlib -> {
            val out = ByteArrayOutputStream()
            val z = Inflater()
            try {
                z.setInput(data)
                val part = ByteArray(4 * 1024)
                while (!z.finished() && out.size() < LONGEST_LINE) {
                    val n = z.inflate(part)
                    if (n == 0) break
                    out.write(part, 0, n)
                }
                out.toByteArray()
            } catch (_: java.util.zip.DataFormatException) {
                null
            } finally {
                z.end()
            }
        }
        Packing.Unknown -> null
    }

    /** The lines of an MP4 text track, found through its sample tables. */
    private fun fromTable(r: Reader, stbl: LongRange, track: Track): List<Line>? {
        if (track.timescale <= 0) return null
        val found = boxes(r, stbl.first, stbl.last + 1).associateBy { it.type }
        fun table(type: String): ByteArray? = found[type]?.let { if (it.to - it.from > MOST_MOOV) null else r.bytes(it.from, (it.to - it.from).toInt()) }
        fun ByteArray.number(at: Int, bytes: Int): Long =
            (if (at < 0 || at > size - bytes) null else uint(this, at, at + bytes)) ?: throw MalformedException()
        fun ByteArray.int(at: Int) = number(at, 4)
        val times = table("stts") ?: return null
        val sizes = table("stsz") ?: return null
        val runs = table("stsc") ?: return null
        val wide = table("co64")
        val places = wide ?: table("stco") ?: return null
        val chunks = places.int(4).toInt()
        fun place(i: Int) = if (wide != null) places.number(8 + i * 8, 8) else places.int(8 + i * 4)
        val one = sizes.int(4)
        val count = sizes.int(8).toInt()
        if (count < 0 || count > MOST_LINES * 2) return null
        val starts = LongArray(count + 1)
        var n = 0
        var t = 0L
        for (i in 0 until times.int(4).toInt()) {
            val many = times.int(8 + i * 8)
            val each = times.int(12 + i * 8)
            var k = 0L
            while (k++ < many && n < count) { starts[n++] = t; t += each }
        }
        while (n <= count) starts[n++] = t
        val out = ArrayList<Line>()
        var sample = 0
        var run = 0
        val runCount = runs.int(4).toInt()
        for (chunk in 0 until chunks) {
            while (run + 1 < runCount && runs.int(8 + (run + 1) * 12) <= chunk + 1) run++
            var at = place(chunk)
            for (i in 0 until runs.int(12 + run * 12)) {
                if (sample >= count) break
                val size = if (one > 0) one else sizes.int(12 + sample * 4)
                if (size in 3..LONGEST_LINE) {
                    val b = r.bytes(at, size.toInt())
                    val words = uint(b, 0, 2)!!.toInt().coerceAtMost(b.size - 2)
                    if (words > 0) out += Line(starts[sample] * 1000 / track.timescale, starts[sample + 1] * 1000 / track.timescale, b.copyOfRange(2, 2 + words))
                }
                at += size
                sample++
            }
        }
        return out
    }

    private fun write(track: Track, lines: List<Line>): ByteArray {
        val ass = track.mime == SSA
        val out = StringBuilder(if (ass) "[Events]\nFormat: Layer, Start, End, Style, Name, MarginL, MarginR, MarginV, Effect, Text\n" else "")
        val sorted = lines.sortedBy { it.startMs }
        // Signs are often a new line for each picture: the same words without a gap are one line.
        val running = HashMap<String, Int>()
        val cues = ArrayList<Triple<Long, Long, String>>()
        for ((i, l) in sorted.withIndex()) {
            val words = words(track, l.data)
            if (words.isBlank()) continue
            val end = l.endMs ?: minOf(sorted.getOrNull(i + 1)?.startMs ?: Long.MAX_VALUE, l.startMs + 5_000)
            if (end <= l.startMs) continue
            val before = running[words]?.takeIf { l.startMs - cues[it].second <= SAME_LINE_MS }
            if (before != null) { cues[before] = cues[before].copy(second = maxOf(cues[before].second, end)); continue }
            running[words] = cues.size
            cues += Triple(l.startMs, end, words)
        }
        for ((i, c) in cues.withIndex()) {
            if (ass) out.append("Dialogue: 0,").append(time(c.first, '.')).append(',').append(time(c.second, '.')).append(",,,0,0,0,,").append(c.third).append('\n')
            else out.append(i + 1).append('\n').append(time(c.first, ',')).append(" --> ").append(time(c.second, ',')).append('\n').append(c.third).append("\n\n")
        }
        return out.toString().toByteArray()
    }

    private const val SAME_LINE_MS = 60L
    private val DRAWING = Regex("""\\p[1-9]""")
    private val OVERRIDES = Regex("""\{[^}]*\}""")
    private val POSITIONS = Regex("""\{\\[^}]*\}""")

    private fun words(track: Track, data: ByteArray): String {
        val raw = when {
            data.size >= 2 && data[0] == 0xFE.toByte() && data[1] == 0xFF.toByte() -> String(data, 2, data.size - 2, Charsets.UTF_16BE)
            else -> String(data, Charsets.UTF_8)
        }.trimEnd('\u0000')
        if (track.mime == SSA) {
            // ReadOrder, Layer, Style, Name, three margins, Effect, Text
            val text = raw.split(",", limit = 9).getOrNull(8) ?: return ""
            if (DRAWING.containsMatchIn(text)) return ""
            return OVERRIDES.replace(text, "").replace("\r", "").trim('\n', ' ').replace("\n", "\\N")
        }
        // An empty line would end the entry.
        val plain = if (track.mime == VTT) raw.replace("&nbsp;", " ").replace("&amp;", "&") else POSITIONS.replace(raw, "")
        return plain.lines().filter { it.isNotBlank() }.joinToString("\n")
    }

    private fun time(ms: Long, point: Char) =
        String.format(Locale.ROOT, "%d:%02d:%02d%c%03d", ms / 3_600_000, ms / 60_000 % 60, ms / 1000 % 60, point, ms % 1000)

    private fun text(b: ByteArray, at: Int) = String(b, at, 4, Charsets.ISO_8859_1)
    private fun string(b: ByteArray, s: Int, e: Int) = String(b, s, (e - s).coerceAtLeast(0), Charsets.UTF_8).substringBefore('\u0000')
}
