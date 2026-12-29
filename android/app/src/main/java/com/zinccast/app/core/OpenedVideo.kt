package com.zinccast.app.core

/**
 * What another app opened with Zinc Cast ([com.zinccast.app.OpenVideoActivity]). Pure; unit-tested.
 * The manifest says for what Zinc Cast is offered; any app can still send anything here directly.
 */
object OpenedVideo {
    /** Why [url] isn't opened, in words for the person, or null when the player may have it. */
    fun refusal(url: String?, authority: String?, ownPackage: String): String? {
        if (url == null) return CANT_OPEN
        return when (url.substringBefore(':', "").lowercase()) {
            "content" -> if (SharedItem.acceptsFile("content", authority, ownPackage)) null else CANT_OPEN
            "http", "https" -> when (val h = RestrictedSites.handoff(url)) {
                is Handoff.Refused -> RestrictedSites.refusal(h.site)
                Handoff.Malformed -> CANT_OPEN
                Handoff.Allowed -> null
            }
            else -> CANT_OPEN
        }
    }

    /**
     * The title the other app gave, on one line, else one made of a link's address. Null for a file
     * without one: the player asks its app for the name.
     */
    fun title(url: String, given: String?): String? =
        given?.take(MAX_TITLE)?.replace(Regex("[\\p{Cntrl}\\s]+"), " ")?.trim()?.takeIf { it.isNotEmpty() }
            ?: if (url.startsWith("http", ignoreCase = true)) Input.mediaTitle(url) else null

    /**
     * The type worth telling the player. Apps call any stream "video/mp4" or just "video", so for a link
     * only a playlist type counts (HLS, DASH); otherwise the player looks at the stream itself.
     */
    fun type(url: String, given: String?): String? =
        given?.takeIf { '*' !in it && (url.startsWith("content", ignoreCase = true) || PLAYLIST.containsMatchIn(it)) }

    private val PLAYLIST = Regex("mpegurl|dash\\+xml", RegexOption.IGNORE_CASE)
    private const val CANT_OPEN = "Zinc Cast can't open this. It plays videos and video links."
    private const val MAX_TITLE = 200
}
