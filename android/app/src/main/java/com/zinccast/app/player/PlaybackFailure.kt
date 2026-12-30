package com.zinccast.app.player

import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackException
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.HttpDataSource
import androidx.media3.exoplayer.ExoPlaybackException
import java.io.IOException
import java.net.ConnectException
import java.net.NoRouteToHostException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.security.cert.CertificateException
import javax.net.ssl.SSLException

/**
 * What went wrong, at which stage, in words a viewer can act on. The category is derived from
 * the actual exception chain, never guessed from the fact that a stream failed: a TLS error is
 * not "check your internet", an HTTP 404 is not "blocked in your region", a missing decoder is
 * not "unavailable".
 */
@OptIn(UnstableApi::class)
object PlaybackFailure {

    enum class Category(val stage: String, val retryable: Boolean) {
        OFFLINE("network", true),
        DNS("network", true),
        CONNECT("network", true),
        TIMEOUT("network", true),
        TLS("tls", false),
        CLEARTEXT("policy", false),
        LOCAL_ADDRESS("policy", false),
        HTTP_NOT_FOUND("server", false),
        HTTP_RESTRICTED("server", false),
        HTTP_SERVER_ERROR("server", true),
        HTTP_OTHER("server", false),
        MANIFEST_INVALID("manifest", false),
        CONTAINER_UNSUPPORTED("container", false),
        CODEC_UNSUPPORTED("decoder", false),
        DECODER_FAILED("decoder", false),
        DRM("drm", false),
        STALLED("buffering", true),
        BEHIND_LIVE("live", true),
        NO_ACCESS("local", false),
        /** Nothing is wrong with the video: the phone was too busy to let go of the picture in time (at Home). */
        PHONE_BUSY("phone", true),
        UNKNOWN("unknown", true),
    }

    data class Failure(val category: Category, val message: String, val detail: String) {
        val retryable: Boolean get() = category.retryable
    }

    /** [phoneFile]: the video is a file on this phone (or from another app), not a channel or web link. */
    fun classify(e: PlaybackException, offline: Boolean = false, phoneFile: Boolean = false): Failure {
        val rendererMime = (e as? ExoPlaybackException)
            ?.takeIf { it.type == ExoPlaybackException.TYPE_RENDERER }?.rendererFormat?.sampleMimeType
        return classify(e.errorCode, e.cause, rendererMime, offline, phoneFile)
    }

    fun classify(errorCode: Int, cause: Throwable?, rendererMime: String?, offline: Boolean, phoneFile: Boolean = false): Failure {
        val http = find<HttpDataSource.InvalidResponseCodeException>(cause)
        val name = PlaybackException.getErrorCodeName(errorCode)
        val codec = rendererMime?.let { codecName(it) }
        return when {
            find<SecurityException>(cause) != null ->
                Failure(Category.NO_ACCESS, "Zinc Cast isn't allowed to read this file. Open it again from the app that has it.", "$name [SecurityException]")
            phoneFile && errorCode == PlaybackException.ERROR_CODE_PARSING_CONTAINER_UNSUPPORTED ->
                Failure(Category.CONTAINER_UNSUPPORTED, "This file isn't a video that the built-in player reads. Try “Open in another app”.", name)
            phoneFile && (isNetworkIo(errorCode) || errorCode == PlaybackException.ERROR_CODE_IO_READ_POSITION_OUT_OF_RANGE) ->
                Failure(Category.NO_ACCESS, "This file couldn't be read. It may not be fully downloaded, or it was moved or deleted.", name)
            errorCode == PlaybackException.ERROR_CODE_BEHIND_LIVE_WINDOW ->
                Failure(Category.BEHIND_LIVE, "Rejoining the live broadcast…", name)
            isTls(cause) ->
                Failure(Category.TLS, "This channel's secure connection failed verification (its certificate isn't valid for this address), so Zinc Cast won't connect to it.", name + tlsDetail(cause))
            errorCode == PlaybackException.ERROR_CODE_IO_CLEARTEXT_NOT_PERMITTED ->
                Failure(Category.CLEARTEXT, "Android didn't allow this unencrypted (http) address. Try “Open in another app”.", name)
            find<PlainHttp.LocalAddressException>(cause) != null ->
                Failure(Category.LOCAL_ADDRESS, "This stream leads to a device on your own network that you didn't pick, so Zinc Cast won't open it.", name)
            http != null -> httpFailure(http.responseCode, name)
            offline && isNetworkIo(errorCode) ->
                Failure(Category.OFFLINE, "This phone is offline. Playback will resume when it reconnects.", name)
            find<UnknownHostException>(cause) != null ->
                Failure(Category.DNS, "The channel's server address couldn't be found. The channel may have moved or shut down.", name)
            errorCode == PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT || find<SocketTimeoutException>(cause) != null ->
                Failure(Category.TIMEOUT, "The channel's server stopped responding.", name)
            find<ConnectException>(cause) != null || find<NoRouteToHostException>(cause) != null ||
                errorCode == PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED ->
                Failure(Category.CONNECT, "Couldn't connect to the channel's server. It may be offline.", name)
            errorCode == PlaybackException.ERROR_CODE_IO_FILE_NOT_FOUND ->
                Failure(Category.HTTP_NOT_FOUND, "This file is no longer on the phone.", name)
            errorCode == PlaybackException.ERROR_CODE_IO_NO_PERMISSION ->
                Failure(Category.NO_ACCESS, "Zinc Cast no longer has access to this file.", name)
            errorCode == PlaybackException.ERROR_CODE_PARSING_MANIFEST_MALFORMED ||
                errorCode == PlaybackException.ERROR_CODE_PARSING_MANIFEST_UNSUPPORTED ->
                Failure(Category.MANIFEST_INVALID, "The channel's playlist is damaged or in a form this player doesn't read.", name)
            errorCode == PlaybackException.ERROR_CODE_PARSING_CONTAINER_UNSUPPORTED ->
                Failure(Category.CONTAINER_UNSUPPORTED, "This link isn't a video format the built-in player reads (it may be a web page, not a stream). Try “Open in another app”.", name)
            errorCode == PlaybackException.ERROR_CODE_PARSING_CONTAINER_MALFORMED ->
                Failure(Category.CONTAINER_UNSUPPORTED, "The video data is damaged or incomplete.", name)
            errorCode == PlaybackException.ERROR_CODE_DECODING_FORMAT_UNSUPPORTED ||
                errorCode == PlaybackException.ERROR_CODE_DECODING_FORMAT_EXCEEDS_CAPABILITIES ->
                Failure(Category.CODEC_UNSUPPORTED, "This phone has no decoder for ${codec ?: "this video's format"}. Try “Open in another app”.", name + (rendererMime?.let { " ($it)" } ?: ""))
            errorCode == PlaybackException.ERROR_CODE_DECODER_INIT_FAILED ||
                errorCode == PlaybackException.ERROR_CODE_DECODER_QUERY_FAILED ||
                errorCode == PlaybackException.ERROR_CODE_DECODING_FAILED ||
                errorCode == PlaybackException.ERROR_CODE_DECODING_RESOURCES_RECLAIMED ->
                Failure(Category.DECODER_FAILED, "This phone's ${codec ?: "video"} decoder failed while playing this stream.", name + (rendererMime?.let { " ($it)" } ?: ""))
            errorCode in 6000..6999 ->
                Failure(Category.DRM, PROTECTED, name)
            isNetworkIo(errorCode) ->
                Failure(Category.CONNECT, "The connection to the channel's server was interrupted.", name)
            errorCode == PlaybackException.ERROR_CODE_TIMEOUT ->
                Failure(Category.PHONE_BUSY, "This phone was too busy to go on playing. Try again.", name + (cause?.let { " [${it.message ?: it.javaClass.simpleName}]" } ?: ""))
            else -> Failure(Category.UNKNOWN, "This video couldn't be played.", name)
        }
    }

    /** Media3 has no part for this kind of stream in this app ([ZincPlayers.canRead]). */
    val UNKNOWN_KIND = Failure(Category.CONTAINER_UNSUPPORTED,
        "This link is a kind of stream that the built-in player doesn't read. Try “Open in another app”.", "stream kind without a reader")

    private const val PROTECTED = "This video is copy-protected (DRM). Only its own app or website can play it."

    private fun httpFailure(code: Int, name: String): Failure = when (code) {
        404, 410 -> Failure(Category.HTTP_NOT_FOUND, "The channel's server says this stream doesn't exist (HTTP $code). The playlist entry is probably out of date.", "$name HTTP $code")
        451 -> Failure(Category.HTTP_RESTRICTED, "The channel's server says this stream isn't allowed in your country (HTTP 451).", "$name HTTP $code")
        401, 403 -> Failure(Category.HTTP_RESTRICTED, "The channel's server refused to send this stream (HTTP $code). It may be limited to certain regions or apps.", "$name HTTP $code")
        in 500..599 -> Failure(Category.HTTP_SERVER_ERROR, "The channel's server has a problem (HTTP $code). Try again later.", "$name HTTP $code")
        else -> Failure(Category.HTTP_OTHER, "The channel's server answered with an error (HTTP $code).", "$name HTTP $code")
    }

    private fun isNetworkIo(code: Int) = code == PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED ||
        code == PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT || code == PlaybackException.ERROR_CODE_IO_UNSPECIFIED

    /** Load-level: is this error worth retrying? TLS, cleartext refusal and HTTP 4xx are not. */
    fun isTransient(e: IOException, mediaSegment: Boolean = false): Boolean {
        if (isTls(e) || find<SecurityException>(e) != null) return false
        val http = find<HttpDataSource.InvalidResponseCodeException>(e)
        if (http != null) {
            val c = http.responseCode
            return c == 408 || c == 429 || c >= 500 || (mediaSegment && (c == 404 || c == 410))
        }
        if (find<HttpDataSource.CleartextNotPermittedException>(e) != null) return false
        if (find<PlainHttp.LocalAddressException>(e) != null) return false
        if (e is androidx.media3.common.ParserException) return false
        if (find<androidx.media3.datasource.DataSourceException>(e)?.reason == PlaybackException.ERROR_CODE_IO_FILE_NOT_FOUND) return false
        return true
    }

    fun isTls(t: Throwable?): Boolean = find<SSLException>(t) != null || find<CertificateException>(t) != null

    private fun tlsDetail(t: Throwable?): String {
        val s = find<SSLException>(t) ?: find<CertificateException>(t) ?: return ""
        return " [${s.javaClass.simpleName}]"
    }

    inline fun <reified T : Throwable> find(t: Throwable?): T? {
        var c = t; var n = 0
        while (c != null && n++ < 10) { if (c is T) return c; c = c.cause }
        return null
    }

    /** Human name of a sample MIME type (the format the phone couldn't decode). */
    fun codecName(mime: String): String = when (mime) {
        MimeTypes.VIDEO_H264 -> "H.264 video"
        MimeTypes.VIDEO_H265 -> "HEVC (H.265) video"
        MimeTypes.VIDEO_MPEG2 -> "MPEG-2 video"
        MimeTypes.VIDEO_MPEG -> "MPEG-1 video"
        MimeTypes.VIDEO_MP4V -> "MPEG-4 Part 2 video"
        MimeTypes.VIDEO_VP8 -> "VP8 video"
        MimeTypes.VIDEO_VP9 -> "VP9 video"
        MimeTypes.VIDEO_AV1 -> "AV1 video"
        MimeTypes.VIDEO_DOLBY_VISION -> "Dolby Vision video"
        MimeTypes.VIDEO_H263 -> "H.263 video"
        MimeTypes.VIDEO_VC1 -> "VC-1 video"
        MimeTypes.VIDEO_MJPEG -> "Motion JPEG video"
        MimeTypes.AUDIO_AAC -> "AAC audio"
        MimeTypes.AUDIO_MPEG -> "MP3 audio"
        MimeTypes.AUDIO_MPEG_L1 -> "MPEG audio Layer I"
        MimeTypes.AUDIO_MPEG_L2 -> "MPEG audio Layer II (MP2)"
        MimeTypes.AUDIO_AC3 -> "Dolby Digital (AC-3) audio"
        MimeTypes.AUDIO_E_AC3, MimeTypes.AUDIO_E_AC3_JOC -> "Dolby Digital Plus (E-AC-3) audio"
        MimeTypes.AUDIO_AC4 -> "Dolby AC-4 audio"
        MimeTypes.AUDIO_TRUEHD -> "Dolby TrueHD audio"
        MimeTypes.AUDIO_DTS, MimeTypes.AUDIO_DTS_HD, MimeTypes.AUDIO_DTS_EXPRESS, MimeTypes.AUDIO_DTS_X -> "DTS audio"
        MimeTypes.AUDIO_OPUS -> "Opus audio"
        MimeTypes.AUDIO_VORBIS -> "Vorbis audio"
        MimeTypes.AUDIO_FLAC -> "FLAC audio"
        MimeTypes.AUDIO_ALAC -> "ALAC audio"
        MimeTypes.AUDIO_RAW -> "PCM audio"
        // Media3 could not even identify the codec (e.g. an unrecognised Video-for-Windows FourCC in MKV).
        MimeTypes.VIDEO_UNKNOWN -> "this video's codec (not recognised)"
        MimeTypes.AUDIO_UNKNOWN -> "this audio codec (not recognised)"
        else -> mime
    }

    /** Tracks the phone can't decode, as reported by Media3 (not an error by itself). */
    data class TrackInfo(val type: Int, val mime: String?, val supported: Boolean, val protected: Boolean = false)

    sealed class TrackVerdict {
        object Ok : TrackVerdict()
        /** Something plays, but not everything. */
        data class Partial(val message: String) : TrackVerdict()
        /** Nothing playable: shown as an error instead of a black, silent screen. */
        data class Unplayable(val failure: Failure) : TrackVerdict()
    }

    /**
     * Media3 silently skips tracks without a decoder: MPEG-2 video plays as black screen with
     * sound, MP2 audio as silent video. This turns that into words.
     */
    fun assessTracks(tracks: List<TrackInfo>): TrackVerdict {
        val video = tracks.filter { it.type == C.TRACK_TYPE_VIDEO }
        val audio = tracks.filter { it.type == C.TRACK_TYPE_AUDIO }
        val videoOk = video.isEmpty() || video.any { it.supported }
        val audioOk = audio.isEmpty() || audio.any { it.supported }
        fun names(l: List<TrackInfo>) = l.mapNotNull { it.mime }.distinct().joinToString(", ") { codecName(it) }
        return when {
            video.isEmpty() && audio.isEmpty() -> TrackVerdict.Ok
            // Not the phone's fault: with a licence it could play these.
            (video + audio).any { it.protected && !it.supported } && (!videoOk || !audioOk) ->
                TrackVerdict.Unplayable(Failure(Category.DRM, PROTECTED, "tracks protected"))
            !videoOk && (!audioOk || audio.isEmpty()) -> TrackVerdict.Unplayable(Failure(Category.CODEC_UNSUPPORTED,
                "This phone has no decoder for this stream (${names(video + audio)}). Try “Open in another app”.", "tracks unsupported"))
            !videoOk && video.isNotEmpty() -> TrackVerdict.Partial("Sound only: this phone has no decoder for ${names(video)}.")
            !audioOk -> TrackVerdict.Partial("No sound: this phone has no decoder for ${names(audio)}.")
            else -> TrackVerdict.Ok
        }
    }
}
