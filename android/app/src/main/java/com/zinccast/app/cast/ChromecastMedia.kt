package com.zinccast.app.cast

import com.google.android.gms.cast.MediaStatus
import com.zinccast.app.core.Edition
import com.zinccast.core.PlaybackState
import java.net.URI
import java.util.Locale

/**
 * Pure rules for sending media to a Chromecast (Google Default Media Receiver). No Android or
 * Cast SDK objects are created here, so the rules are unit-tested on the JVM.
 *
 * The receiver fetches the media itself, so only http(s) URLs it can reach are sent. Phone
 * files (content://, file://) are first shared by the phone's media server with the Chromecast
 * (Batch C2) and arrive here as that server's http URL; a raw phone URI is never sent.
 */
object ChromecastMedia {
    const val MAX_URL_LENGTH = 4096
    const val MAX_TITLE_LENGTH = 200
    const val HLS = "application/x-mpegURL"

    enum class Kind { VIDEO, AUDIO, PHOTO }

    /** What to ask the receiver to load. */
    data class LoadPlan(
        val url: String,
        val contentType: String,
        val kind: Kind,
        val live: Boolean,
        val title: String,
        /** Subtitle files served beside [url]; the first one is switched on. */
        val subtitles: List<SubtitleTrack> = emptyList(),
    )

    /** One WebVTT file the receiver can fetch. */
    data class SubtitleTrack(val url: String, val name: String, val language: String) {
        companion object { const val CONTENT_TYPE = "text/vtt" }
    }

    sealed interface Decision {
        data class Load(val plan: LoadPlan) : Decision
        /** [userMessage] is always one of this object's fixed texts (never an error's message). */
        data class Refuse(val userMessage: String) : Decision
    }

    const val NOT_CASTABLE = "This link can't be sent to a Chromecast."

    /** The receiver fetches by itself and can't send a channel's request headers (ADR-0002, LIM-33). */
    const val NEEDS_HEADERS = "This channel needs special request headers, which a Chromecast can't send. Play it on the phone or on a DLNA TV."

    /**
     * Decides whether [url] can be loaded by the Chromecast and how. [mimeHint] (the phone
     * file's type: the media server's URLs carry no useful extension) wins over the extension
     * when [mediaMime] accepts it. [live] marks a Live TV channel (stream type LIVE: no seek
     * bar, no duration). [needsHeaders]: the source requires request headers (always refused).
     */
    fun plan(
        url: String,
        title: String,
        isAudio: Boolean = false,
        isPhoto: Boolean = false,
        live: Boolean = false,
        mimeHint: String? = null,
        needsHeaders: Boolean = false,
    ): Decision {
        if (needsHeaders) return Decision.Refuse(NEEDS_HEADERS)
        val trimmed = url.trim()
        val lower = trimmed.lowercase(Locale.ROOT)
        // A phone URI means nothing to the receiver: it must come through the phone's media server.
        if (lower.startsWith("content:") || lower.startsWith("file:")) return Decision.Refuse(NOT_CASTABLE)
        if (trimmed.isEmpty() || trimmed.length > MAX_URL_LENGTH) return Decision.Refuse(NOT_CASTABLE)
        val uri = runCatching { URI(trimmed) }.getOrNull() ?: return Decision.Refuse(NOT_CASTABLE)
        val scheme = uri.scheme?.lowercase(Locale.ROOT)
        if (scheme != "http" && scheme != "https") return Decision.Refuse(NOT_CASTABLE)
        // Credentials in a URL would be handed to the TV and Google's receiver page: never send them.
        if (uri.rawUserInfo != null || uri.host.isNullOrBlank()) return Decision.Refuse(NOT_CASTABLE)
        val hint = mediaMime(mimeHint)
        val kind = when {
            isPhoto -> Kind.PHOTO
            isAudio -> Kind.AUDIO
            else -> kindFromMime(hint) ?: kindFromPath(uri.rawPath) ?: Kind.VIDEO
        }
        // A hint of another kind (a provider's odd type) is not sent: the kind's fallback is.
        val contentType = hint?.takeIf { kindFromMime(it) == kind }
            // A live channel without a telling extension is almost always HLS (the receiver can't
            // play a bare MPEG-TS stream); anything else falls back by kind.
            ?: if (live && kind == Kind.VIDEO && extension(uri.rawPath) == null) HLS else contentTypeFor(uri.rawPath, kind)
        return Decision.Load(
            LoadPlan(
                url = trimmed,
                contentType = contentType,
                kind = kind,
                live = live && kind != Kind.PHOTO,
                title = cleanTitle(title),
            )
        )
    }

    /**
     * [mime] lowercased if it is a clean audio/video/image type or an HLS/DASH manifest type, else
     * null. Content providers can report `application/octet-stream`, nothing, or arbitrary text;
     * the Chromecast then gets a type derived from the extension and kind instead.
     */
    fun mediaMime(mime: String?): String? {
        val m = mime?.trim()?.lowercase(Locale.ROOT) ?: return null
        if (m in MANIFEST_TYPES) return m
        return m.takeIf { MEDIA_TYPE.matches(it) }
    }

    private val MEDIA_TYPE = Regex("(audio|video|image)/[a-z0-9][a-z0-9.+-]{0,62}")
    private val MANIFEST_TYPES = setOf("application/x-mpegurl", "application/vnd.apple.mpegurl", "application/dash+xml")

    fun cleanTitle(title: String): String =
        title.replace(Regex("[\\p{Cntrl}]"), " ").trim().take(MAX_TITLE_LENGTH).ifEmpty { Edition.NAME }

    private fun kindFromMime(mime: String?): Kind? {
        val m = mime?.lowercase(Locale.ROOT) ?: return null
        return when {
            m.startsWith("image/") -> Kind.PHOTO
            m.startsWith("audio/") -> Kind.AUDIO
            m.startsWith("video/") || m.contains("mpegurl") || m.contains("dash") -> Kind.VIDEO
            else -> null
        }
    }

    private fun kindFromPath(path: String?): Kind? = when (extension(path)) {
        "jpg", "jpeg", "png", "webp", "gif" -> Kind.PHOTO
        "mp3", "aac", "m4a", "flac", "ogg", "opus", "wav" -> Kind.AUDIO
        else -> null
    }

    /**
     * MIME type from the path extension when it agrees with [kind] (or is an HLS/DASH manifest),
     * else [kind]'s fallback. The phone's media server names a file of unknown type `.mp4`, so a
     * song or photo must not inherit `video/mp4` from its served path.
     */
    fun contentTypeFor(path: String?, kind: Kind): String {
        val byExtension = typeForExtension(extension(path))
        // Audio in a video container keeps the container.
        if (kind == Kind.AUDIO && byExtension == "video/mp4") return "audio/mp4"
        if (kind == Kind.AUDIO && byExtension == "video/webm") return "audio/webm"
        return byExtension?.takeIf { it.lowercase(Locale.ROOT) in MANIFEST_TYPES || kindFromMime(it) == kind }
            ?: when (kind) {
                Kind.PHOTO -> "image/jpeg"
                Kind.AUDIO -> "audio/mpeg"
                Kind.VIDEO -> "video/mp4"
            }
    }

    private fun typeForExtension(ext: String?): String? = when (ext) {
        "m3u8" -> HLS
        "mpd" -> "application/dash+xml"
        "mp4", "m4v" -> "video/mp4"
        "webm" -> "video/webm"
        "mkv" -> "video/x-matroska"
        "ts" -> "video/mp2t"
        "mp3" -> "audio/mpeg"
        "aac" -> "audio/aac"
        "m4a" -> "audio/mp4"
        "flac" -> "audio/flac"
        "ogg", "opus" -> "audio/ogg"
        "wav" -> "audio/wav"
        "jpg", "jpeg" -> "image/jpeg"
        "png" -> "image/png"
        "webp" -> "image/webp"
        "gif" -> "image/gif"
        else -> null
    }

    private fun extension(path: String?): String? =
        path?.substringAfterLast('/')?.substringAfterLast('.', "")?.lowercase(Locale.ROOT)?.takeIf { it.isNotEmpty() }

    /** Receiver player state → the app's protocol-neutral state (same model as DLNA). */
    fun playbackState(playerState: Int, idleReason: Int): PlaybackState = when (playerState) {
        MediaStatus.PLAYER_STATE_PLAYING -> PlaybackState.PLAYING
        MediaStatus.PLAYER_STATE_PAUSED -> PlaybackState.PAUSED
        MediaStatus.PLAYER_STATE_BUFFERING, MediaStatus.PLAYER_STATE_LOADING -> PlaybackState.LOADING
        MediaStatus.PLAYER_STATE_IDLE -> when (idleReason) {
            MediaStatus.IDLE_REASON_FINISHED, MediaStatus.IDLE_REASON_CANCELED,
            MediaStatus.IDLE_REASON_INTERRUPTED, MediaStatus.IDLE_REASON_ERROR -> PlaybackState.STOPPED
            else -> PlaybackState.IDLE
        }
        else -> PlaybackState.UNKNOWN
    }

    /**
     * What the receiver is doing with [servedUrl], a file this phone serves. [playerState] is null
     * when there is no session or no status yet; [playingUrl] is what the receiver has loaded. Null
     * while the session is reconnecting: no verdict, so nothing stops being served.
     */
    fun servedState(servedUrl: String, reconnecting: Boolean, playerState: Int?, idleReason: Int, playingUrl: String?): PlaybackState? = when {
        reconnecting -> null
        playerState == null -> PlaybackState.UNKNOWN
        playingUrl != servedUrl -> PlaybackState.STOPPED
        else -> playbackState(playerState, idleReason)
    }

    /** True when the receiver stopped because the media failed (not because it ended or was replaced). */
    fun isLoadError(playerState: Int, idleReason: Int): Boolean =
        playerState == MediaStatus.PLAYER_STATE_IDLE && idleReason == MediaStatus.IDLE_REASON_ERROR

    /** Cast stream volume (0.0–1.0) ↔ the app's 0–100 scale. */
    fun toPercent(volume: Double): Int = (volume.coerceIn(0.0, 1.0) * 100.0 + 0.5).toInt().coerceIn(0, 100)
    fun fromPercent(percent: Int): Double = percent.coerceIn(0, 100) / 100.0

    const val LOAD_FAILED =
        "The Chromecast couldn't play this. The source may not allow casting, or the format isn't supported."
    const val SESSION_FAILED = "Couldn't connect to the Chromecast. Check that it's on and on the same Wi-Fi."
    const val SESSION_LOST = "The connection to the Chromecast was lost."
    /** The Chromecast has no usable IPv4 address on this network, so the phone can't serve it. */
    const val PHONE_FILE_UNREACHABLE =
        "Files on this phone can't reach this Chromecast on this network. Check that both are on the same Wi-Fi, or choose a DLNA TV."
}
