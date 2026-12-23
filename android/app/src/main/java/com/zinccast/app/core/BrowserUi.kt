package com.zinccast.app.core

import com.zinccast.app.model.Visit
import java.net.URI

/**
 * What the Browser capsule's cast control shows. Derived only from the page's real detection
 * result and the engine's casting state — never from a guess (docs/UX_AUDIT_AND_REMEDIATION.md B-3).
 * Blocked or protected content never reaches player/others.
 */
sealed class CastControl {
    /** Nothing playable on this page and nothing casting: no cast control at all. */
    data object Hidden : CastControl()

    /** A playable stream was identified: ember "Cast" pill. [sources] counts every castable candidate. */
    data class Ready(val provider: String, val sources: Int) : CastControl()

    /** A player or media links exist but no stream has been identified yet (e.g. not started). */
    data class Waiting(val provider: String?) : CastControl()

    /** Something is casting and this page offers nothing new: opens the remote. */
    data class Casting(val tv: String) : CastControl()

    companion object {
        fun of(d: Detection, casting: Boolean, tv: String?): CastControl = when {
            d.active != null -> Ready(d.player?.provider ?: "this page", 1 + d.others.size)
            casting -> Casting(tv ?: "TV")
            d.hasAnything -> Waiting(d.player?.provider)
            else -> Hidden
        }

        /** Spoken label for the control (TalkBack). */
        fun describe(c: CastControl): String = when (c) {
            CastControl.Hidden -> ""
            is Ready -> "Cast video. Found in the ${c.provider} player" +
                if (c.sources > 1) ", ${c.sources - 1} other source${if (c.sources == 2) "" else "s"}" else ""
            is Waiting -> (c.provider?.let { "$it player found" } ?: "Video links found") + ". Start the video, then cast it"
            is Casting -> "Casting to ${c.tv}. Open cast controls"
        }
    }
}

object BrowserText {

    /**
     * Typed text that is clearly a broken address rather than a search (a scheme other than
     * http/https, or "http(s)://" with no usable host). Returns the reason to show, or null.
     */
    fun invalidAddress(raw: String): String? {
        val t = raw.trim()
        if (t.isEmpty() || t.contains(' ') || !t.contains("://")) return null
        val scheme = t.substringBefore("://").lowercase()
        return when {
            scheme != "http" && scheme != "https" -> "${Edition.NAME} opens web pages (https). “$scheme” links can't be opened here."
            !Input.isValidHttpUrl(t) -> "That web address is incomplete or has a typo."
            else -> null
        }
    }

    /**
     * Recently visited, as shown on New Tab: newest first, one row per page title (redirects and
     * repeat visits of the same page otherwise appear several times), at most [max] rows.
     */
    fun recent(history: List<Visit>, max: Int = 8): List<Visit> =
        history.sortedByDescending { it.at }
            .distinctBy { it.title.trim().lowercase().ifEmpty { it.url } }
            .take(max)

    /** Shown in the capsule: the host only, never the path or query. */
    fun displayHost(url: String): String =
        runCatching { URI(url).host?.removePrefix("www.") }.getOrNull()?.takeIf { it.isNotEmpty() } ?: url

    /** A page load still running after this long gets the "still loading" notice. */
    const val SLOW_MS = 8_000L

    const val CRASHED_TITLE = "This page crashed"
    const val CRASHED_BODY = "${Edition.NAME} stopped the page to keep the app running. Reload to try again."
    const val RECLAIMED_TITLE = "This page was closed to save memory"
    const val RECLAIMED_BODY = "Android closed the page to free memory. Reload to open it again."
    const val POPUP_BLOCKED = "Pop-up blocked"
    const val AD_WINDOW_BLOCKED = "Ad window blocked"
    const val CLEARING = "Clearing browsing data…"
    const val CLEARED_COMPLETE = "History, cookies, cache and site storage cleared"
    const val CLEARED_PARTIAL = "History, cookies and cache cleared. Some site data may remain because this device's WebView can't remove all of it."
    const val CLEAR_UNFINISHED = "Cookies, cache and site storage cleared. Your browsing and cast history will finish clearing the next time ${Edition.NAME} starts."
    const val CLEAR_UNFINISHED_PARTIAL = "Cookies and cache cleared. Some site data may remain because this device's WebView can't remove all of it. Your browsing and cast history will finish clearing the next time ${Edition.NAME} starts."
}

enum class PopupDecision { OPEN_IN_NEW_TAB, BLOCK }

/**
 * Decides whether a WebView `onCreateWindow` request opens a new tab or is blocked.
 * Non-gesture, dialog, and at-limit pop-ups are blocked so pop-ups never evict user tabs.
 */
fun popupDecision(isUserGesture: Boolean, isDialog: Boolean, tabCount: Int, maxTabs: Int): PopupDecision =
    if (!isUserGesture || isDialog || tabCount >= maxTabs) PopupDecision.BLOCK else PopupDecision.OPEN_IN_NEW_TAB

enum class ClearOutcome { COMPLETE, PARTIAL }

/** Ordered steps performed by `BrowserScreen.clearBrowsingData` for the full vs fallback path. */
fun clearDataSteps(fullDeleteSupported: Boolean): List<String> =
    if (fullDeleteSupported) listOf("tabs", "deleteBrowsingData", "httpAuth", "flushCookies")
    else listOf("tabs", "cache", "storage", "httpAuth", "cookies", "flushCookies")

/** User-facing confirmation message for a completed `BrowserScreen.clearBrowsingData` call. */
fun clearedMessage(o: ClearOutcome): String = when (o) {
    ClearOutcome.COMPLETE -> BrowserText.CLEARED_COMPLETE
    ClearOutcome.PARTIAL -> BrowserText.CLEARED_PARTIAL
}

/**
 * The message once WebView data is cleared: [historyCleared] false means Zinc Cast's own history
 * could not be cleared yet (startup stalled or failed); the pending marker finishes it next start.
 */
fun clearedMessage(o: ClearOutcome, historyCleared: Boolean): String =
    when {
        historyCleared -> clearedMessage(o)
        o == ClearOutcome.COMPLETE -> BrowserText.CLEAR_UNFINISHED
        else -> BrowserText.CLEAR_UNFINISHED_PARTIAL
    }

/** Title/body pair shown when a tab's WebView renderer process is gone (crash vs reclamation). */
fun renderGoneText(didCrash: Boolean): Pair<String, String> =
    if (didCrash) BrowserText.CRASHED_TITLE to BrowserText.CRASHED_BODY
    else BrowserText.RECLAIMED_TITLE to BrowserText.RECLAIMED_BODY

/**
 * Address text for page-opened pop-ups while on an `about:` or blank URL, so the capsule shows
 * `"about:blank"` instead of an empty search field. Returns `null` for other tabs/URLs.
 */
fun addressText(webUrl: String?, openedByPage: Boolean): String? =
    if (openedByPage && (webUrl.isNullOrBlank() || webUrl.startsWith("about:"))) "about:blank" else null

/**
 * Per-frame message channels (WebView JavaScriptReplyProxy) of one tab, by object IDENTITY.
 * Frames sharing a URL keep separate entries. Bounded: at [capacity] the least recently seen
 * entry is evicted. Main thread only.
 *
 * Eviction and [clear] never lose a playing frame for good: the page reporter re-sends a
 * heartbeat while its media plays, which re-registers the frame, and while the tab is suspended
 * the caller answers every message with a pause ([seen] with `sendNow`). A frame missed by a
 * [broadcast] is therefore paused at its next heartbeat.
 */
class FrameChannels<T : Any>(val capacity: Int = 64) {
    init {
        require(capacity > 0) { "capacity must be positive: $capacity" }
    }

    private val map = LinkedHashMap<Key, T>()

    var evicted: Int = 0
        private set

    /** Channels removed because sending to them threw (frame gone). */
    var failed: Int = 0
        private set

    val size: Int
        get() = map.size

    /** Add, or move an existing (same instance) entry to newest. */
    fun seen(channel: T) {
        val key = Key(channel)
        if (map.containsKey(key)) {
            map.remove(key)
            map[key] = channel
        } else {
            if (map.size >= capacity) {
                val oldest = map.keys.first()
                map.remove(oldest)
                evicted++
            }
            map[key] = channel
        }
    }

    /**
     * Records a message from [channel] (as [seen]) and, when [sendNow] is true, runs [action] on that
     * channel at once (as [send]). Returns true when [action] ran without throwing.
     */
    fun seen(channel: T, sendNow: Boolean, action: (T) -> Unit): Boolean {
        seen(channel)
        return sendNow && send(channel, action)
    }

    /**
     * Runs [action] on [channel]. If it throws (the frame is gone), the channel is removed, [failed] is
     * counted and false is returned; the exception is not rethrown.
     */
    fun send(channel: T, action: (T) -> Unit): Boolean =
        try {
            action(channel)
            true
        } catch (e: Exception) {
            if (map.remove(Key(channel)) != null) failed++
            false
        }

    /** Runs [action] on every stored channel (snapshot, oldest first); returns how many succeeded. */
    fun broadcast(action: (T) -> Unit): Int {
        var delivered = 0
        ArrayList(map.values).forEach { if (send(it, action)) delivered++ }
        return delivered
    }

    /** Oldest → newest; iterate over a snapshot copy. */
    fun forEach(action: (T) -> Unit) {
        val snapshot = ArrayList(map.values)
        snapshot.forEach(action)
    }

    fun clear() {
        map.clear()
    }

    private class Key(val ref: Any) {
        override fun equals(other: Any?): Boolean = other is Key && other.ref === ref
        override fun hashCode(): Int = System.identityHashCode(ref)
    }
}

