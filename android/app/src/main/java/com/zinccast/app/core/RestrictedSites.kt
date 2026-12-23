package com.zinccast.app.core

import java.net.URI
import java.util.Locale

/**
 * Policy for streaming platforms and copyright-controlled services where detection, casting and
 * extraction are disabled.
 *
 * Browsing is never blocked: users can freely visit and watch these services within the Browser
 * or hand off to official apps. Detection and casting candidates are suppressed.
 */
data class RestrictedSite(val provider: String, val suffixes: List<String>, val appHosts: List<String>)

sealed class Handoff {
    data object Allowed : Handoff()
    data object Malformed : Handoff()
    data class Refused(val site: RestrictedSite, val appUrl: String?) : Handoff()
}

object RestrictedSites {
    val SITES: List<RestrictedSite> = listOf(
        RestrictedSite(
            "YouTube",
            listOf("youtube.com", "youtu.be", "youtube-nocookie.com", "googlevideo.com", "youtubekids.com"),
            listOf("youtube.com", "youtu.be", "youtubekids.com"),
        ),
        RestrictedSite(
            "Netflix",
            listOf("netflix.com", "nflxvideo.net"),
            listOf("netflix.com"),
        ),
        RestrictedSite(
            "JioHotstar",
            listOf("hotstar.com", "jiohotstar.com"),
            listOf("hotstar.com", "jiohotstar.com"),
        ),
        RestrictedSite(
            "Prime Video",
            listOf("primevideo.com", "aiv-cdn.net"),
            listOf("primevideo.com"),
        ),
        RestrictedSite(
            "Disney+",
            listOf("disneyplus.com", "dssott.com"),
            listOf("disneyplus.com"),
        ),
    )

    private val SCHEME_PREFIX = Regex("^[A-Za-z][A-Za-z0-9+.-]*:")
    private val FORBIDDEN_HOST_CHARS = setOf(
        '<', '>', '^', '|', '"', '{', '}', '\\',
        '#', '%', '/', ':', '?', '@', '[', ']'
    )

    private fun cleanUrl(url: String?): String? {
        if (url == null) return null
        val s = url.replace("\t", "").replace("\r", "").replace("\n", "").trim { it <= ' ' }
        return s.ifEmpty { null }
    }

    private fun hexVal(c: Char): Int = when (c) {
        in '0'..'9' -> c - '0'
        in 'a'..'f' -> c - 'a' + 10
        in 'A'..'F' -> c - 'A' + 10
        else -> -1
    }

    private fun decodePercentUtf8(s: String): String? {
        val baos = java.io.ByteArrayOutputStream(s.length)
        var i = 0
        while (i < s.length) {
            val c = s[i]
            if (c == '%') {
                if (i + 2 >= s.length) return null
                val h1 = hexVal(s[i + 1])
                val h2 = hexVal(s[i + 2])
                if (h1 == -1 || h2 == -1) return null
                baos.write((h1 shl 4) or h2)
                i += 3
            } else {
                if (c.isHighSurrogate()) {
                    if (i + 1 >= s.length || !s[i + 1].isLowSurrogate()) return null
                    val cp = Character.toCodePoint(c, s[i + 1])
                    val chars = Character.toChars(cp)
                    val bytes = String(chars).toByteArray(Charsets.UTF_8)
                    baos.write(bytes, 0, bytes.size)
                    i += 2
                } else if (c.isLowSurrogate()) {
                    return null
                } else {
                    val bytes = c.toString().toByteArray(Charsets.UTF_8)
                    baos.write(bytes, 0, bytes.size)
                    i++
                }
            }
        }
        return runCatching {
            val decoder = java.nio.charset.StandardCharsets.UTF_8.newDecoder()
                .onMalformedInput(java.nio.charset.CodingErrorAction.REPORT)
                .onUnmappableCharacter(java.nio.charset.CodingErrorAction.REPORT)
            decoder.decode(java.nio.ByteBuffer.wrap(baos.toByteArray())).toString()
        }.getOrNull()
    }

    /**
     * Returns true when steps 1–2 of the lenient host extractor succeed with http or https.
     */
    fun isHttp(url: String?): Boolean {
        val s = cleanUrl(url) ?: return false
        val match = SCHEME_PREFIX.find(s) ?: return false
        val scheme = s.substring(0, match.value.length - 1).lowercase(Locale.ROOT)
        return scheme == "http" || scheme == "https"
    }

    /**
     * Extracts and normalizes the host of [url] matching the WHATWG URL standard.
     */
    fun host(url: String?): String? {
        val s = cleanUrl(url) ?: return null
        val match = SCHEME_PREFIX.find(s) ?: return null
        val scheme = s.substring(0, match.value.length - 1).lowercase(Locale.ROOT)
        if (scheme != "http" && scheme != "https") return null
        var rest = s.substring(match.value.length).replace('\\', '/').trimStart('/')
        val endOfAuth = rest.indexOfFirst { it == '/' || it == '?' || it == '#' }
        var auth = if (endOfAuth >= 0) rest.substring(0, endOfAuth) else rest
        auth = auth.substringAfterLast('@')
        if (auth.startsWith('[')) {
            val close = auth.indexOf(']')
            if (close == -1) return null
            return auth.substring(0, close + 1).lowercase(Locale.ROOT)
        }
        var h = auth.substringBefore(':')
        if ('%' in h) {
            h = decodePercentUtf8(h) ?: return null
        }
        // UTS-46 (the engine's `url` crate) maps compatibility characters (fullwidth, circled,
        // squared, math letters) that java.net.IDN's IDNA2003/Unicode 3.2 tables leave alone.
        // NFKC + lowercase first, then the forbidden-code-point check on the mapped result.
        h = java.text.Normalizer.normalize(h, java.text.Normalizer.Form.NFKC).lowercase(Locale.ROOT)
        if (h.any { it <= ' ' || it in FORBIDDEN_HOST_CHARS }) return null
        h = h.trimEnd('.')
        if (h.isEmpty()) return null
        h = runCatching { java.net.IDN.toASCII(h, java.net.IDN.ALLOW_UNASSIGNED) }.getOrNull() ?: return null
        val result = h.lowercase(Locale.ROOT).trimEnd('.')
        return result.ifEmpty { null }
    }

    /**
     * Returns the first site where the host equals a suffix or ends with `.` + suffix.
     * Lookalikes (e.g. notyoutube.com, youtube.com.evil.example) never match.
     */
    fun match(url: String?): RestrictedSite? {
        val h = host(url) ?: return null
        return SITES.firstOrNull { site ->
            site.suffixes.any { s -> h == s || h.endsWith(".$s") }
        }
    }

    fun isRestricted(url: String?): Boolean = match(url) != null

    /**
     * Returns [pageUrl] (trimmed) if scheme is https, parser agreement holds between
     * java.net.URI and the lenient extractor, [match] is non-null, and the host
     * equals or ends with `.` + one of that site's [RestrictedSite.appHosts].
     * CDN hosts and embed domains never qualify. Otherwise returns null.
     */
    fun officialAppUrl(pageUrl: String?): String? {
        if (pageUrl == null) return null
        val trimmed = pageUrl.trim()
        if (trimmed.isEmpty()) return null
        val uri = runCatching { URI(trimmed) }.getOrNull() ?: return null
        val scheme = uri.scheme?.lowercase(Locale.ROOT) ?: return null
        if (scheme != "https") return null
        val uriHost = uri.host?.lowercase(Locale.ROOT)?.removeSuffix(".") ?: return null
        val lenientHost = host(trimmed) ?: return null
        if (uriHost != lenientHost) return null
        val site = match(trimmed) ?: return null
        val isApp = site.appHosts.any { appHost -> lenientHost == appHost || lenientHost.endsWith(".$appHost") }
        return if (isApp) trimmed else null
    }

    /**
     * Determines whether [url] can be played/cast (Allowed) or is refused with handoff info.
     */
    fun handoff(url: String?): Handoff {
        val site = match(url)
        if (site != null) {
            return Handoff.Refused(site, officialAppUrl(url))
        }
        if (isHttp(url) && host(url) == null) {
            return Handoff.Malformed
        }
        return Handoff.Allowed
    }

    fun refusal(site: RestrictedSite): String =
        "${Edition.NAME} can't cast or play ${site.provider} videos. Watch them in the Browser or the ${site.provider} app."
}
