package com.zinccast.app.core

/**
 * What another app shared with Zinc Cast ([com.zinccast.app.ShareActivity]). Pure; unit-tested.
 *
 * A share only opens something to choose from: a page in the Browser, or the sheet that asks "TV or
 * phone?". It never starts a cast by itself (DL-20), because any app can send one.
 */
object SharedItem {
    private val LINK = Regex("https?://[^\\s<>\"“”]+", RegexOption.IGNORE_CASE)

    /**
     * The first link in shared [text]; apps put a title in front of it or words behind it. Null when
     * there is none: shared words are not searched for on the web.
     */
    fun link(text: String?): String? {
        for (m in LINK.findAll(text?.take(MAX_TEXT) ?: return null)) {
            var url = m.value.trimEnd('.', ',', ';', ':', '!', '?', '\'', '*', '…')
            // "(see https://a.example/x)" but not "https://a.example/x_(film)".
            while (url.endsWith(')') && url.count { it == ')' } > url.count { it == '(' }) url = url.dropLast(1)
            if (Input.isValidHttpUrl(url)) return url
        }
        return null
    }

    /**
     * Whether a shared file may be opened: only what another app offers by a `content://` address.
     * A `file://` path or one of Zinc Cast's own providers would let the sender point at files that
     * only Zinc Cast can read.
     */
    fun acceptsFile(scheme: String?, authority: String?, ownPackage: String): Boolean =
        scheme == "content" && !authority.isNullOrEmpty() &&
            authority.substringAfterLast('@').let { it != ownPackage && !it.startsWith("$ownPackage.") }

    private const val MAX_TEXT = 20_000
}
