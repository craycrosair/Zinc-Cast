package com.zinccast.app.core

import java.util.Locale

/**
 * Makes URLs safe to show or log: the host only, never userinfo, path, query or fragment.
 * Playlist and stream URLs often carry credentials (`user:pass@`, Xtream `/live/user/pass/1.ts`
 * paths, `?token=`, percent-encoded forms), and the Rust core's error texts keep URL paths (and
 * up to 64 raw characters of a URL it could not parse), so every Kotlin log line or user text that
 * carries a URL or a core error message goes through here. Pure; unit-tested.
 */
object UrlRedaction {
    /** Shown when no host can be determined. */
    const val UNKNOWN = "playlist link"

    /** Longest text examined; longer input is cut first (bounds regex work on hostile input). */
    private const val MAX_INPUT = 4096

    private const val STOP = "\\s\"'<>"

    // `scheme%3A%2F%2F…` / `scheme%3A//…`, also double- or multiply-encoded (`%253A%252F%252F`).
    private val ENCODED_URL_REGEX =
        Regex("(?i)[a-z][a-z0-9+.\\-]*%(?:25)*3A(?:%(?:25)*2F|/){2}[^$STOP]*+")

    // `scheme://` or `scheme:\\` (any mix of slashes); a scheme glued to other text (`1https://`,
    // `_http://`) is still found, from its first letter. A URL
    // continues across whitespace while the next word looks like more URL (contains / @ % or a
    // backslash): the core's 64-character excerpt of an unparseable URL may contain raw spaces.
    // `=` and `?` do not continue it, so status words such as `upnpCode=718` after a URL survive.
    private val URL_REGEX = Regex(
        "(?i)([a-z][a-z0-9+.\\-]*):[/\\\\]{2}" +
            "([^$STOP]*+(?:\\s++(?=[^$STOP]*[/@%\\\\])[^$STOP]++)*+)",
    )

    // A bare scheme-relative authority with userinfo: `//user:pass@host/…`.
    private val SCHEME_RELATIVE_USERINFO = Regex("(?<![a-zA-Z0-9+.\\-:/\\\\])//[^$STOP/]*@[^$STOP]*+")

    private val ENCODED_SCHEME_CHECK = Regex("(?i)%(?:25)*3A(?:%(?:25)*2F|/){2}")

    // A title that is itself a link: a URL scheme followed by `//` or `\\`, or a known media scheme.
    private val LINK_TITLE = Regex(
        "(?i)^\\s*(?:[a-z][a-z0-9+.\\-]*:[/\\\\]{2}|(?:https?|rtsps?|rtmp[st]?|rtmps|mms[ht]?|udp|rtp|srt):)",
    )

    private val TRAILING_PUNCTUATION = setOf('.', ',', ';', ':', '!', '?', ')', ']', '}')
    private val NON_HTTP_HOST_REGEX = Regex("^[a-z0-9.\\-]+$")
    private val IPV6_LITERAL_REGEX = Regex("^\\[[0-9a-f:.]+\\]$")
    private val DIGITS = Regex("^[0-9]*$")

    /** Lower-case host of an http(s) URL without a leading `www.`; null when there is none. Never any other part. */
    fun host(url: String?): String? =
        httpHost(url)?.removePrefix("www.")?.takeIf { it.isNotEmpty() }

    /** Display label for a playlist (or stream) link: [host], else [UNKNOWN]. */
    fun playlistLabel(url: String?): String =
        host(url) ?: UNKNOWN

    /**
     * [text] with every URL reduced to `scheme://host` (`scheme://…` when the host can't be determined),
     * every percent-encoded URL (`scheme%3A%2F%2F…`, any case, also double-encoded) replaced by `[link]`,
     * and every scheme-relative `//user@host…` replaced by `[link]`. Other text is unchanged, so status
     * details such as "HTTP 403" or "upnpCode=716" survive. null → "". Input is cut at 4,096 characters.
     */
    fun scrub(text: String?): String {
        if (text == null) return ""
        val bounded = if (text.length > MAX_INPUT) text.substring(0, MAX_INPUT) else text
        val step1 = ENCODED_URL_REGEX.replace(bounded, "[link]")
        val step2 = URL_REGEX.replace(step1) { match ->
            val rawScheme = match.groupValues[1]
            val scheme = rawScheme.lowercase(Locale.ROOT)
            val rawRest = match.groupValues[2]

            var end = rawRest.length
            while (end > 0 && rawRest[end - 1] in TRAILING_PUNCTUATION) {
                end--
            }
            val cleanRest = rawRest.substring(0, end)
            val trailingPunctuation = rawRest.substring(end)

            val host = if (scheme == "http" || scheme == "https") {
                httpHost("$rawScheme://$cleanRest")
            } else {
                extractNonHttpHost(cleanRest)
            }

            "$scheme://${host ?: "…"}$trailingPunctuation"
        }
        return SCHEME_RELATIVE_USERINFO.replace(step2, "[link]")
    }

    /**
     * A saved playlist title for display. Older builds could save the raw link (possibly with spaces,
     * credentials or tokens) as the title. A title that is itself a link becomes its [playlistLabel]
     * (the host is cut after the last `@` of the authority, spaces included); any other title
     * containing a link is [scrub]bed.
     */
    fun safeTitle(title: String): String = when {
        LINK_TITLE.containsMatchIn(title) -> playlistLabel(title.trim().replace('\\', '/'))
        "://" in title || ":\\\\" in title || "//" in title || ENCODED_SCHEME_CHECK.containsMatchIn(title) ->
            scrub(title).trim().ifEmpty { UNKNOWN }
        else -> title
    }

    /**
     * The http(s) host, or null. Refuses an authority whose `:` is not followed by a numeric port:
     * that is userinfo whose `@` was encoded (`user:pass%40host`), and the part before `:` would be
     * the user name.
     */
    private fun httpHost(url: String?): String? {
        if (url == null) return null
        val schemeEnd = url.indexOf(':')
        if (schemeEnd < 0) return null
        val rest = url.substring(schemeEnd + 1).replace('\\', '/').trimStart('/')
        val authEnd = rest.indexOfFirst { it == '/' || it == '?' || it == '#' }
        val authority = (if (authEnd >= 0) rest.substring(0, authEnd) else rest).substringAfterLast('@')
        if (!authority.startsWith('[') && ':' in authority && !DIGITS.matches(authority.substringAfter(':'))) {
            return null
        }
        return RestrictedSites.host(url)
    }

    private fun extractNonHttpHost(cleanRest: String): String? {
        val endOfAuth = cleanRest.indexOfFirst { it == '/' || it == '?' || it == '#' || it == '\\' }
        val auth = if (endOfAuth >= 0) cleanRest.substring(0, endOfAuth) else cleanRest
        val afterAt = auth.substringAfterLast('@')
        val candidate = if (afterAt.startsWith('[')) {
            val close = afterAt.indexOf(']')
            if (close == -1) return null
            afterAt.substring(0, close + 1)
        } else {
            if (':' in afterAt && !DIGITS.matches(afterAt.substringAfter(':'))) return null
            afterAt.substringBefore(':')
        }.lowercase(Locale.ROOT)
        return if (candidate.isNotEmpty() && (NON_HTTP_HOST_REGEX.matches(candidate) || IPV6_LITERAL_REGEX.matches(candidate))) {
            candidate
        } else {
            null
        }
    }
}
