package com.zinccast.app.core

import java.net.URI
import java.net.URLEncoder

/** What the Smart Search field should do with typed text (N1/N6). Pure; unit-tested. */
sealed class InputIntent {
    data class OpenPage(val url: String) : InputIntent()
    data class Media(val url: String) : InputIntent()
    data class Search(val url: String, val query: String) : InputIntent()
}

object Input {
    private val MEDIA_EXT = listOf(".mp4", ".m4v", ".mkv", ".webm", ".mov", ".m3u8", ".mpd", ".ts", ".mp3", ".aac", ".m4a", ".flac", ".ogg")
    private val HOST = Regex("^[a-z0-9]([a-z0-9-]*[a-z0-9])?(\\.[a-z0-9]([a-z0-9-]*[a-z0-9])?)+(:\\d{1,5})?(/.*)?$", RegexOption.IGNORE_CASE)

    fun classify(raw: String, searchBase: String = "https://duckduckgo.com/?q="): InputIntent? {
        val text = raw.trim()
        if (text.isEmpty()) return null
        val url = when {
            text.startsWith("http://", true) || text.startsWith("https://", true) -> text
            !text.contains(' ') && HOST.matches(text) -> "https://$text"
            else -> null
        }
        if (url == null || !isValidHttpUrl(url)) {
            return InputIntent.Search(searchBase + URLEncoder.encode(text, "UTF-8"), text)
        }
        return if (isMediaUrl(url)) InputIntent.Media(url) else InputIntent.OpenPage(url)
    }

    fun isValidHttpUrl(url: String): Boolean = runCatching {
        val u = URI(url); (u.scheme == "http" || u.scheme == "https") && !u.host.isNullOrEmpty()
    }.getOrDefault(false)

    /** Media by path extension (query/fragment ignored). */
    fun isMediaUrl(url: String): Boolean {
        val path = runCatching { URI(url).path }.getOrNull()?.lowercase() ?: return false
        return MEDIA_EXT.any { path.endsWith(it) }
    }

    /** Streaming segments that should never be listed as castable videos. */
    fun isSegment(url: String): Boolean {
        val path = runCatching { URI(url).path }.getOrNull()?.lowercase() ?: return false
        return path.endsWith(".ts") || path.endsWith(".m4s") || path.endsWith(".aac") && path.contains("seg")
    }

    fun mediaKind(url: String): String {
        val path = runCatching { URI(url).path }.getOrNull()?.lowercase() ?: ""
        return when {
            path.endsWith(".m3u8") -> "HLS stream"
            path.endsWith(".mpd") -> "DASH stream"
            else -> path.substringAfterLast('.', "").uppercase().ifEmpty { "Video" }
        }
    }

    /**
     * Readable name for a media URL: last path segment without extension, or the host. Never the URL
     * itself: an unparseable URL (for example a Kodi-style `…|User-Agent=` stream) yields its host only.
     */
    fun mediaTitle(url: String): String {
        val u = runCatching { URI(url) }.getOrNull() ?: return UrlRedaction.playlistLabel(url)
        val seg = u.path?.trimEnd('/')?.substringAfterLast('/')?.substringBeforeLast('.')
            ?.let { runCatching { java.net.URLDecoder.decode(it, "UTF-8") }.getOrDefault(it) }
            ?.replace('_', ' ')?.replace('-', ' ')?.trim()
        return if (!seg.isNullOrEmpty()) seg else UrlRedaction.playlistLabel(url)
    }

    /**
     * Copied-link preview (N4, privacy): domain + path only. The query string and fragment are
     * never displayed. Returns null for anything that is not an http(s) URL.
     */
    fun redactForPreview(clip: String): String? {
        val t = clip.trim()
        if (!isValidHttpUrl(t)) return null
        val u = URI(t)
        val host = u.host.removePrefix("www.")
        val path = u.rawPath.orEmpty().trimEnd('/')
        val hidden = !u.rawQuery.isNullOrEmpty() || !u.rawFragment.isNullOrEmpty()
        return host + path + if (hidden) " · query hidden" else ""
    }
}
