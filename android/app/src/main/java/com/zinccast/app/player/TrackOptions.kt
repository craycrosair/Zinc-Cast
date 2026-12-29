package com.zinccast.app.player

import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.Tracks
import androidx.media3.common.util.UnstableApi
import java.util.Locale

data class TrackOption(
    val groupIndex: Int,
    val trackIndex: Int,
    val title: String,
    val detail: String,
    val language: String?,
    val supported: Boolean,
    val selected: Boolean,
    val importedId: String?,
    /** The file's or stream's own name for the track, the same every time it is opened. */
    val id: String? = null,
)

@OptIn(UnstableApi::class)
object TrackOptions {
    const val IMPORTED_ID_PREFIX = "zinc-sub:"

    private const val MEDIA3_CUES_MIME = "application/x-media3-cues"

    fun audio(tracks: Tracks): List<TrackOption> {
        val out = ArrayList<TrackOption>()
        for ((groupIndex, group) in tracks.groups.withIndex()) {
            if (group.type != C.TRACK_TYPE_AUDIO) continue
            for (trackIndex in 0 until group.length) {
                val format = group.getTrackFormat(trackIndex)
                val supported = group.isTrackSupported(trackIndex)
                val selected = group.isTrackSelected(trackIndex)
                val langLabel = languageLabel(format.language)
                val rawLabel = format.label?.trim()?.takeIf { it.isNotEmpty() }
                val title = if (rawLabel != null && !rawLabel.equals(langLabel, ignoreCase = true)) {
                    "$langLabel · $rawLabel"
                } else {
                    langLabel
                }
                val parts = ArrayList<String>(4)
                codecLabel(format.sampleMimeType)?.let { parts.add(it) }
                channelLabel(format.channelCount)?.let { parts.add(it) }
                if (format.bitrate > 0) parts.add("${format.bitrate / 1000} kbit/s")
                if (!supported) parts.add("Not supported on this phone")
                out.add(
                    TrackOption(
                        groupIndex = groupIndex,
                        trackIndex = trackIndex,
                        title = title,
                        detail = parts.joinToString(" · "),
                        language = format.language,
                        supported = supported,
                        selected = selected,
                        importedId = null,
                        id = idOf(format),
                    )
                )
            }
        }
        return out
    }

    fun text(tracks: Tracks): List<TrackOption> {
        val out = ArrayList<TrackOption>()
        for ((groupIndex, group) in tracks.groups.withIndex()) {
            if (group.type != C.TRACK_TYPE_TEXT) continue
            for (trackIndex in 0 until group.length) {
                val format = group.getTrackFormat(trackIndex)
                val supported = group.isTrackSupported(trackIndex)
                val selected = group.isTrackSelected(trackIndex)
                val importedId = importedIdOf(format)
                val rawLabel = format.label?.trim()?.takeIf { it.isNotEmpty() }
                val title = rawLabel ?: languageLabel(format.language)
                val parts = ArrayList<String>(2)
                textFormatLabel(format.sampleMimeType, format.codecs)?.let { parts.add(it) }
                if (format.selectionFlags and C.SELECTION_FLAG_FORCED != 0) parts.add("Forced")
                out.add(
                    TrackOption(
                        groupIndex = groupIndex,
                        trackIndex = trackIndex,
                        title = title,
                        detail = parts.joinToString(" · "),
                        language = format.language,
                        supported = supported,
                        selected = selected,
                        importedId = importedId,
                        id = idOf(format).takeIf { importedId == null },
                    )
                )
            }
        }
        return out
    }

    /** Without the numbers that Media3 puts in front ("1:2") when subtitle files play along. */
    fun idOf(format: Format): String? = format.id?.let { PLACES.replaceFirst(it, "") }?.ifEmpty { null }
    private val PLACES = Regex("^(\\d+:)+")

    /** The one of [all] that was in use before: by its [id] if the language is still that, or else by [language]. */
    fun again(all: List<TrackOption>, id: String?, language: String?): TrackOption? =
        all.firstOrNull { it.supported && it.id != null && it.id == id && (language == null || sameLanguage(it.language, language)) }
            ?: all.firstOrNull { it.supported && sameLanguage(it.language, language) }

    fun importedIdOf(format: Format): String? {
        val id = format.id ?: return null
        val idx = id.indexOf(IMPORTED_ID_PREFIX)
        if (idx < 0) return null
        return id.substring(idx + IMPORTED_ID_PREFIX.length).ifEmpty { null }
    }

    /** Whether two language codes mean the same language: "hin", "hi" and "hi-IN" do. */
    fun sameLanguage(a: String?, b: String?): Boolean {
        fun main(code: String?) = code?.trim()?.replace('_', '-')?.let { androidx.media3.common.util.Util.normalizeLanguageCode(it) }?.substringBefore('-')
        val one = main(a)
        return !one.isNullOrEmpty() && one != "und" && one == main(b)
    }

    fun languageLabel(lang: String?): String {
        val trimmed = lang?.trim()
        if (trimmed.isNullOrEmpty() || trimmed.equals("und", ignoreCase = true)) {
            return "Unknown language"
        }
        val locale = Locale.getDefault()
        val display = Locale.forLanguageTag(trimmed.replace('_', '-')).getDisplayLanguage(locale)
        if (display.isBlank() || display.equals("und", ignoreCase = true)) {
            return trimmed
        }
        return display.replaceFirstChar { ch ->
            if (ch.isLowerCase()) ch.titlecase(locale) else ch.toString()
        }
    }

    fun channelLabel(count: Int): String? = when (count) {
        1 -> "Mono"
        2 -> "Stereo"
        6 -> "5.1"
        8 -> "7.1"
        else -> if (count > 0) "$count ch" else null
    }

    fun codecLabel(sampleMimeType: String?): String? {
        val mime = sampleMimeType?.lowercase(Locale.ROOT) ?: return null
        return when {
            mime == "audio/mp4a-latm" -> "AAC"
            mime == "audio/opus" -> "Opus"
            mime == "audio/ac3" -> "AC-3"
            mime == "audio/eac3" || mime == "audio/eac3-joc" -> "E-AC-3"
            mime.startsWith("audio/vnd.dts") -> "DTS"
            mime == "audio/true-hd" -> "TrueHD"
            mime == "audio/mpeg" -> "MP3"
            mime == "audio/flac" -> "FLAC"
            mime == "audio/vorbis" -> "Vorbis"
            mime == "audio/raw" -> "PCM"
            mime == "video/avc" -> "H.264"
            mime == "video/hevc" -> "HEVC"
            mime == "video/av01" -> "AV1"
            mime == "video/x-vnd.on2.vp9" -> "VP9"
            mime == "video/mp4v-es" -> "MPEG-4"
            mime == "video/mpeg2" -> "MPEG-2"
            else -> null
        }
    }

    fun textFormatLabel(sampleMimeType: String?, codecs: String?): String? {
        val mime = sampleMimeType?.lowercase(Locale.ROOT) ?: return null
        val effective = if (mime == MEDIA3_CUES_MIME) codecs?.lowercase(Locale.ROOT) else mime
        return when (effective) {
            "application/x-subrip" -> "SRT"
            "text/vtt" -> "WebVTT"
            "text/x-ssa" -> "ASS/SSA"
            "application/ttml+xml" -> "TTML"
            "application/cea-608" -> "CEA-608"
            "application/cea-708" -> "CEA-708"
            "application/pgs" -> "PGS"
            "application/dvbsubs" -> "DVB"
            "application/vobsub" -> "VobSub"
            else -> null
        }
    }

    fun mediaInfoRows(
        video: Format?,
        audio: Format?,
        containerMime: String?,
        videoDecoder: String?,
        audioDecoder: String?,
        hardware: Boolean?,
    ): List<Pair<String, String>> {
        val rows = ArrayList<Pair<String, String>>(9)

        val containerRaw = containerMime?.trim()?.takeIf { it.isNotEmpty() }
        if (containerRaw != null) {
            rows.add("Container" to containerLabel(containerRaw))
        }

        if (video != null) {
            codecLabel(video.sampleMimeType)?.let { rows.add("Video" to it) }
            if (video.width > 0 && video.height > 0) {
                rows.add("Resolution" to "${video.width} × ${video.height}")
            }
            if (video.frameRate > 0f) {
                rows.add("Frame rate" to String.format(Locale.US, "%.3g fps", video.frameRate))
            }
            when (video.colorInfo?.colorTransfer) {
                C.COLOR_TRANSFER_ST2084 -> rows.add("HDR" to "HDR10 (PQ)")
                C.COLOR_TRANSFER_HLG -> rows.add("HDR" to "HLG")
            }
            if (video.bitrate > 0) {
                rows.add("Video bitrate" to String.format(Locale.US, "%.1f Mbit/s", video.bitrate / 1_000_000.0))
            }
        }

        if (audio != null) {
            val audioParts = ArrayList<String>(3)
            codecLabel(audio.sampleMimeType)?.let { audioParts.add(it) }
            channelLabel(audio.channelCount)?.let { audioParts.add(it) }
            if (audio.sampleRate > 0) audioParts.add("${audio.sampleRate} Hz")
            if (audioParts.isNotEmpty()) {
                rows.add("Audio" to audioParts.joinToString(" · "))
            }
        }

        val vDec = videoDecoder?.trim()?.takeIf { it.isNotEmpty() }
        if (vDec != null) {
            val suffix = when (hardware) {
                true -> " (hardware)"
                false -> " (software)"
                null -> ""
            }
            rows.add("Video decoder" to "$vDec$suffix")
        }

        val aDec = audioDecoder?.trim()?.takeIf { it.isNotEmpty() }
        if (aDec != null) {
            rows.add("Audio decoder" to aDec)
        }

        return rows
    }

    private fun containerLabel(mime: String): String = when (mime.lowercase(Locale.ROOT)) {
        "video/mp4" -> "MP4"
        "video/x-matroska" -> "Matroska"
        "video/webm" -> "WebM"
        "video/mp2t" -> "MPEG-TS"
        "application/x-mpegurl" -> "HLS"
        "application/dash+xml" -> "DASH"
        else -> mime
    }
}
