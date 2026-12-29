package com.zinccast.app.ui.screens

import android.annotation.SuppressLint
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.graphics.Bitmap
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.InsetDrawable
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.Message
import android.os.Parcel
import android.os.SystemClock
import android.util.Log
import android.util.TypedValue
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup
import android.view.animation.PathInterpolator
import android.webkit.CookieManager
import android.webkit.RenderProcessGoneDetail
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebStorage
import android.webkit.WebView
import android.webkit.WebViewClient
import android.webkit.WebViewDatabase
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.widget.NestedScrollView
import com.zinccast.app.R
import com.zinccast.app.core.BrowserBackPolicy
import com.zinccast.app.core.BrowserBackStep
import com.zinccast.app.core.BrowserText
import com.zinccast.app.core.CastControl
import com.zinccast.app.core.ClearOutcome
import com.zinccast.app.core.Input
import com.zinccast.app.core.InputIntent
import com.zinccast.app.core.PopupDecision
import com.zinccast.app.core.ZincMotion
import com.zinccast.app.core.addressText
import com.zinccast.app.core.popupDecision
import com.zinccast.app.core.renderGoneText
import androidx.webkit.JavaScriptReplyProxy
import androidx.webkit.WebMessageCompat
import androidx.webkit.WebStorageCompat
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import com.zinccast.app.core.Detection
import com.zinccast.app.core.FrameChannels
import com.zinccast.app.core.FrameElement
import com.zinccast.app.core.FrameReport
import com.zinccast.app.core.MediaElement
import com.zinccast.app.core.MediaLink
import com.zinccast.app.core.NetworkHit
import com.zinccast.app.core.PageMeta
import com.zinccast.app.core.RestrictedSites
import com.zinccast.app.core.ServerOption
import com.zinccast.app.core.TabHistoryBudget
import com.zinccast.app.core.TrackElement
import com.zinccast.app.core.VideoDetection
import com.zinccast.app.model.Shortcut
import com.zinccast.app.model.Visit
import com.zinccast.app.ui.components.ShortcutsView
import com.zinccast.app.ui.components.SmartSearchView
import com.zinccast.app.ui.kit.GlassFrame
import com.zinccast.app.ui.kit.GlassMaterial
import com.zinccast.app.ui.kit.Zui
import com.zinccast.app.ui.kit.Zui.margins
import com.zinccast.app.ui.kit.ZType
import com.zinccast.app.ui.sheets.LinkSheet
import com.zinccast.app.ui.sheets.TabInfo
import com.zinccast.app.ui.sheets.TabsSheet
import org.json.JSONArray
import com.zinccast.app.zinc
import kotlin.math.abs

// F-10 diagnostics (temporary, debug builds only)
internal inline fun flickerLog(context: Context, message: () -> String) {
    if ((context.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE) != 0) {
        Log.d("ZincFlicker", message())
    }
}

/**
 * Browser (N1–N9, B1–B7). One frosted capsule at the top, below the status bar:
 *
 *   [Back] [lock · host …………] [Stop] [Cast] [Tabs] [Menu]          (reading a page)
 *   [search · typing……………… ✕] [Cancel]                              (editing the address)
 *
 * Like a regular mobile browser it has tabs (each its own WebView and its own video detection),
 * pull-to-refresh, pinch-zoom, fullscreen video, a long-press menu for links and images, and a
 * top bar that slides away while reading (scroll down) and returns on scroll up. Forward,
 * Reload, Add to shortcuts, Share and Desktop site live in the page menu. The Cast control
 * appears only for what detection actually found ([CastControl]). The page is never blurred:
 * over a web page the capsule uses its solid material; over New Tab it frosts the New Tab
 * content. WebViews are created on first use (no startup cost).
 */
class BrowserScreen(context: Context) : FrameLayout(context) {

    var onSearch: ((InputIntent) -> Unit)? = null
    /** Cast the video found on the page at once; [onCastButton] shows everything that was found. */
    var onCastNow: ((Detection) -> Unit)? = null
    var onCastButton: ((Detection) -> Unit)? = null
    /** A playable source was found (once per source per page: no repeated notices). */
    var onVideoFound: ((Detection) -> Unit)? = null
    var onPageMenu: (() -> Unit)? = null
    var onAddShortcut: (() -> Unit)? = null
    var onVisited: ((String, String) -> Unit)? = null
    var onFocusChanged: ((Boolean) -> Unit)? = null
    /** The top bar slid away (true) or came back (false); the host tucks the nav trigger with it. */
    var onChromeHidden: ((Boolean) -> Unit)? = null
    /**
     * The space reserved at the top for the capsule ([topChromeInset]) changed — either the bar
     * slid away/returned or the capsule height changed. The host places its Wi-Fi banner below
     * the bar.
     */
    var onTopChromeChanged: (() -> Unit)? = null
    /** A page asked for fullscreen video: show this view over everything (null = leave fullscreen). */
    var onFullscreen: ((View?) -> Unit)? = null
    /** Called when anything that decides Back may have changed (history, tab, page, fullscreen). */
    var onBackStateChanged: (() -> Unit)? = null
    /** Short confirmation (e.g. "Link copied"). */
    var onMessage: ((String) -> Unit)? = null

    /** One tab: its WebView (null on the start page) and everything detected on its page. */
    private inner class Tab {
        val id = nextTabId++
        var web: WebView? = null
        var crashedUrl: String? = null
        var rendererGone = false
        val proxies = FrameChannels<JavaScriptReplyProxy>()
        val reports = LinkedHashMap<String, FrameReport>()
        val hits = LinkedHashMap<String, NetworkHit>()
        /** Subtitle files that the page fetched. */
        val texts = LinkedHashMap<String, NetworkHit>()
        var hitSeq = 0L
        var detection = NO_DETECTION
        val noticed = mutableSetOf<String>()
        val redetect = Runnable { runDetection(this) }
        var reporterInstalled = false
        var loading = false
        var pageFailed = false
        /** 0..100 as WebView reports it; below 100 while a page loads. */
        var progress = 100
        var error: Pair<String, String?>? = null
        var lastUsed = SystemClock.uptimeMillis()
        var openedByPage = false
        /** The tab whose link opened this one in front; Back returns to it. Null once that tab is closed. */
        var opener: Tab? = null
        /**
         * Back went past the oldest page: the start page shows and [web] waits, hidden, for Forward.
         * Opening another page from here starts a new history, as in any browser.
         */
        var atStart = false
        /** The page history of a tab whose renderer is gone, for Reload and Back. */
        var lostHistory: Bundle? = null
        var lostCanGoBack = false
        var lastVisitedUrl: String? = null
        /** The page being shown or loaded, for the ad blocker's background threads. */
        @Volatile var pageUrl: String? = null
        /** The page that opened this window, until its own first page has arrived. */
        @Volatile var popupOf: String? = null
        /** The page asked for last has replaced the one before it (WebView history holds it). */
        var committed = true
        /** What WebView still named after a load was stopped: no longer on its way (see [askedPagePending]). */
        var stoppedUrl: String? = null
        /** A load was stopped: progress that WebView still reports for it is not a new load. */
        var stopped = false
        /** Back was pressed after a page failed but before its error page entered the history. */
        var backAfterError = false
        /** The page the tab shows; null on the start page. */
        val url: String? get() = if (atStart) null else web?.url?.takeIf { !it.startsWith("about:") } ?: crashedUrl
        val title: String? get() = url?.let { u -> web?.title?.takeIf { it.isNotBlank() && it != u } ?: BrowserText.displayHost(u) }
    }

    /** [t] is the active tab and its page (not the start page) is what the person sees. */
    private fun isShowingPage(t: Tab) = t === tab && !t.atStart

    private var nextTabId = 1L
    private val tabs = mutableListOf<Tab>()
    private var tab: Tab = Tab().also { tabs.add(it) }
    private val web: WebView? get() = tab.web
    private var clearing = false
    private var deletionStarted = false
    val isClearing: Boolean get() = clearing
    private var pendingOpen: String? = null
    private val diskExecutor = Executors.newSingleThreadExecutor()

    private val newTab = NestedScrollView(context)
    private val newTabColumn = Zui.vbox(context)
    private val shortcuts = ShortcutsView(context, columns = ShortcutsView.columnsFor(context))
    private val recent = Zui.vbox(context)
    private val recentHeader: View
    private val emptyNote: TextView
    private val errorView = FrameLayout(context)

    /** Everything at the top (capsule, field rows and notice). */
    val bar = Zui.vbox(context)
    private val notice = FrameLayout(context)
    private val capsule = GlassFrame(context, GlassMaterial.CHROME, 28f)
    private val capsuleRow = Zui.hbox(context)
    val search = SmartSearchView(context, clipAbove = false, embedded = true)
    private val backButton: ImageView
    private val reloadButton: ImageView
    private val menuButton: ImageView
    private val tabsButton: TextView
    private val cancelButton: TextView
    private val castSlot = FrameLayout(context)
    private val castPill: TextView
    /** Beside [castPill] when the page has more than one: how many, opens the list. */
    private val castMore: TextView
    private val castIcon: ImageView
    private val progress: ProgressBar
    private var control: CastControl = CastControl.Hidden
    private val slowCheck = Runnable { if (tab.loading) showSlowNotice() }
    private val autoHideNotice = Runnable { hideNotice() }

    // Pull-to-refresh puck (top centre), auto-hiding bar and fullscreen video.
    private val puck = FrameLayout(context)
    private val puckIcon: ImageView
    private var pulling = false
    private var pullStartY = 0f
    private var downY = 0f
    private var overscrolledTopAt = 0L
    private var chromeShown = true
    private var scrollAccum = 0
    private var dragging = false
    private var lastDragAt = 0L
    private var lastCapsuleInset = -1
    private var chromeAnimGen = 0L
    private var resizeGuardUntil = 0L
    private var bottomInsetPx = 0
    /** Room for the nav trigger's row while the bar shows (R-11): pages end above it. 0 = none. */
    private var fullscreenCallback: WebChromeClient.CustomViewCallback? = null
    private var fullscreenTab: Tab? = null
    /** True between the host Activity's onPause and onResume. */
    private var hostPaused = false
    private var destroyed = false
    private val easeDecel = PathInterpolator(0.2f, 0f, 0f, 1f)
    private val easeAccel = PathInterpolator(0.4f, 0f, 1f, 1f)
    private var fallbackScript: String? = null
    /** Visits behind the rows currently in [recent] (null until the first bind). */
    private var shownRecent: List<Visit>? = null
    /** The page reporter (read once, not from assets on every new tab). Null if the asset is missing. */
    private val reporterScript: String? by lazy {
        runCatching { context.assets.open("zinc_video_reporter.js").bufferedReader().use { it.readText() } }.getOrNull()
    }

    private val ads = BrowserAds(context, context.zinc.adBlock)

    private var casting = false
    var desktopMode = false
        set(v) { field = v; tabs.forEach { t -> t.web?.let { applyUserAgent(it) } }; web?.takeIf { it.url != null && !tab.atStart }?.let { tab.stopped = false; it.reload() } }

    /** A WebView is on screen, with or without a page in it. */
    val isWebViewShown: Boolean get() = isShown && web?.visibility == VISIBLE
    val hasPage: Boolean get() = web?.url != null && web?.visibility == VISIBLE
    val currentUrl: String? get() = web?.url?.takeIf { hasPage }
    val currentTitle: String? get() = web?.title?.takeIf { hasPage }
    val isLoading get() = tab.loading
    /** The bar is slid away for reading. */
    val chromeHidden get() = !chromeShown
    /** Space (px) reserved at the top for the capsule while shown, or 0 while slid away. */
    val topChromeInset: Int get() = if (chromeShown) capsuleInset() else 0
    val isFullscreen get() = fullscreenCallback != null

    init {
        setBackgroundColor(context.getColor(R.color.zinc_surface_0))

        // ------------------------------------------------------------ New Tab
        newTabColumn.setPadding(Zui.dp(context, Zui.S5), Zui.dp(context, Zui.S4), Zui.dp(context, Zui.S5), Zui.dp(context, 96))
        newTabColumn.addView(Zui.text(context, ZType.DISPLAY, value = "Browser").apply { ViewCompat.setAccessibilityHeading(this, true) })
        newTabColumn.addView(Zui.text(context, ZType.BODY, R.color.zinc_text_secondary,
            "Search the web or type an address in the bar above. Videos you find can be cast to your TV.").margins(top = 4, bottom = Zui.S6))
        newTabColumn.addView(Zui.sectionHeader(context, "Shortcuts"))
        shortcuts.onOpen = { load(it) }
        shortcuts.onAdd = { onAddShortcut?.invoke() }
        newTabColumn.addView(shortcuts)
        emptyNote = Zui.text(context, ZType.META, R.color.zinc_text_secondary, "Shortcuts you add here also appear on Home.")
        newTabColumn.addView(emptyNote)
        recentHeader = Zui.sectionHeader(context, "Recently visited").margins(top = Zui.S5)
        newTabColumn.addView(recentHeader)
        newTabColumn.addView(recent)
        newTab.addView(newTabColumn)
        newTab.isFillViewport = true
        newTab.clipToPadding = false
        addView(newTab, LayoutParams(-1, -1))

        // ------------------------------------------------------------ error (B5)
        errorView.visibility = GONE
        addView(errorView, LayoutParams(-1, -1))

        // ------------------------------------------------------------ the capsule
        backButton = Zui.iconButton(context, R.drawable.ic_zinc_back, "Back") { handleBack() }
        reloadButton = Zui.iconButton(context, R.drawable.ic_zinc_x, "Stop loading") { if (tab.loading) stopLoading() else reload() }
        menuButton = Zui.iconButton(context, R.drawable.ic_zinc_more, "Page menu: forward, reload, share and more") { onPageMenu?.invoke() }
        tabsButton = TextView(context).apply {
            gravity = Gravity.CENTER
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            typeface = Zui.typeface(context, 700)
            setTextColor(context.getColor(R.color.zinc_text_icon))
            includeFontPadding = false
            background = InsetDrawable(GradientDrawable().apply {
                cornerRadius = Zui.dpf(context, 6f)
                setStroke(Zui.dp(context, 2), context.getColor(R.color.zinc_text_icon))
            }, Zui.dp(context, 13))
            layoutParams = LinearLayout.LayoutParams(Zui.dp(context, 48), Zui.dp(context, 48))
            Zui.pressable(this, 24f)
            setOnClickListener { showTabs() }
        }
        cancelButton = Zui.ghostButton(context, "Cancel", null, R.color.zinc_text_primary) { search.dismissKeyboard() }.apply {
            minHeight = Zui.dp(context, 48); visibility = GONE
        }
        castPill = Zui.primaryButton(context, "Cast", R.drawable.ic_zinc_cast) {
            (onCastNow?.takeIf { control is CastControl.Ready } ?: onCastButton)?.invoke(tab.detection)
        }.apply {
            minHeight = Zui.dp(context, 48); minimumHeight = Zui.dp(context, 48)
            setPadding(Zui.dp(context, 14), 0, Zui.dp(context, 16), 0)
            compoundDrawablePadding = Zui.dp(context, 6)
            visibility = GONE
        }
        castIcon = Zui.iconButton(context, R.drawable.ic_zinc_cast, "Cast") { runDetection(tab); onCastButton?.invoke(tab.detection) }.apply { visibility = GONE }
        castMore = Zui.primaryButton(context, "") { onCastButton?.invoke(tab.detection) }.apply { setPadding(0, 0, 0, 0) }
        castSlot.addView(Zui.hbox(context).apply {
            addView(castPill, Zui.lp(ViewGroup.LayoutParams.WRAP_CONTENT, Zui.dp(context, 48)))
            addView(castMore, Zui.lp(Zui.dp(context, 48), Zui.dp(context, 48)).apply { marginStart = Zui.dp(context, 2) })
        }, LayoutParams(-2, Zui.dp(context, 48), Gravity.CENTER_VERTICAL))
        castSlot.addView(castIcon, LayoutParams(Zui.dp(context, 48), Zui.dp(context, 48), Gravity.CENTER_VERTICAL))

        search.onSubmit = { onSearch?.invoke(it) }
        search.onFocusChanged = { focused -> setEditing(focused); onFocusChanged?.invoke(focused) }
        search.setLeadIcon(R.drawable.ic_zinc_search)
        search.loadLine.visibility = GONE

        capsuleRow.setPadding(Zui.dp(context, 4), 0, Zui.dp(context, 4), 0)
        capsuleRow.addView(backButton)
        capsuleRow.addView(search, Zui.lp(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        capsuleRow.addView(reloadButton)
        capsuleRow.addView(castSlot, Zui.lp(ViewGroup.LayoutParams.WRAP_CONTENT, Zui.dp(context, 48)).apply { marginStart = Zui.dp(context, 2); marginEnd = Zui.dp(context, 2) })
        capsuleRow.addView(tabsButton)
        capsuleRow.addView(menuButton)
        capsuleRow.addView(cancelButton)
        capsule.addView(capsuleRow, LayoutParams(-1, Zui.dp(context, 56)))
        progress = ProgressBar(context, null, android.R.attr.progressBarStyleHorizontal).apply {
            max = 100
            progressTintList = android.content.res.ColorStateList.valueOf(context.getColor(R.color.zinc_accent))
            progressBackgroundTintList = android.content.res.ColorStateList.valueOf(0)
            visibility = GONE
            importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
        }
        capsule.addView(progress, LayoutParams(-1, Zui.dp(context, 2), Gravity.BOTTOM).apply {
            marginStart = Zui.dp(context, 24); marginEnd = Zui.dp(context, 24); bottomMargin = Zui.dp(context, 1)
        })
        capsule.elevation = Zui.dpf(context, 6f)
        capsule.setBackdrop(newTab)

        bar.apply {
            gravity = Gravity.CENTER_HORIZONTAL
            clipToPadding = false; clipChildren = false
            setPadding(Zui.dp(context, Zui.S3), Zui.dp(context, 8), Zui.dp(context, Zui.S3), Zui.dp(context, 8))
            // Copied link / invalid address (from the field) sit below the capsule, like the notice.
            addView(capsule, Zui.lp(h = Zui.dp(context, 56)))
            search.extraRows.forEach { addView(it, Zui.lp().apply { topMargin = Zui.dp(context, 8) }) }
            addView(notice, Zui.lp().apply { topMargin = Zui.dp(context, 8) })
        }
        notice.visibility = GONE
        addView(bar, LayoutParams(-1, -2, Gravity.TOP))
        bar.addOnLayoutChangeListener { _, _, top, _, bottom, _, oldTop, _, oldBottom ->
            val heightChanged = (bottom - top) != (oldBottom - oldTop)
            val insetChanged = capsuleInset() != lastCapsuleInset
            if (heightChanged || insetChanged) {
                bar.post {
                    if (!chromeShown) bar.translationY = hiddenOffset()
                    val latest = capsuleInset()
                    if (latest != lastCapsuleInset) {
                        lastCapsuleInset = latest
                        updateNewTabPadding()
                        applyContentInsets()
                        onTopChromeChanged?.invoke()
                    }
                }
            }
        }

        // ------------------------------------------------------------ pull-to-refresh puck
        puckIcon = Zui.icon(context, R.drawable.ic_zinc_refresh, 20, R.color.zinc_accent).apply {
            layoutParams = LayoutParams(Zui.dp(context, 20), Zui.dp(context, 20), Gravity.CENTER)
        }
        puck.apply {
            background = Zui.surface(context, R.color.zinc_surface_raised, 20f, R.color.zinc_line_field)
            elevation = Zui.dpf(context, 6f)
            addView(puckIcon)
            visibility = GONE
            importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
        }
        addView(puck, LayoutParams(Zui.dp(context, 40), Zui.dp(context, 40), Gravity.TOP or Gravity.CENTER_HORIZONTAL))
        updateChrome()
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        // Tablets / landscape: a centred capsule, not a phone bar stretched across the screen.
        val max = Zui.dp(context, 680)
        (capsule.layoutParams as LinearLayout.LayoutParams).width = if (w - bar.paddingLeft - bar.paddingRight > max) max else -1
        (notice.layoutParams as LinearLayout.LayoutParams).width = if (w - bar.paddingLeft - bar.paddingRight > max) max else -1
        search.extraRows.forEach { (it.layoutParams as LinearLayout.LayoutParams).width = if (w - bar.paddingLeft - bar.paddingRight > max) max else -1 }
        Zui.constrainWidth(newTabColumn, w)
        // Text set after this layout pass: changed during it, the pill kept its old ("Cast") width and
        // ellipsized "Cast video" to "C…" (LDPlayer Round 1, F5). requestLayout on the pill re-measures it.
        val label = if (w >= Zui.dp(context, 400)) "Cast video" else "Cast"
        // Only the Ready pill shows this label: a cast in progress keeps "On TV" (review M1).
        post {
            if (control is CastControl.Ready) castPill.text = label
            castPill.requestLayout()
            bar.requestLayout()
            if (!chromeShown) bar.translationY = hiddenOffset()
            updateNewTabPadding()
            applyContentInsets()
        }
    }

    fun setBottomInset(px: Int) {
        // The bar stays at the top; content and New Tab clear the system inset or keyboard at the bottom.
        bottomInsetPx = px
        bar.post {
            updateNewTabPadding()
            applyContentInsets()
        }
    }

    /**
     * Pages run to the bottom edge (system bar only). A reserved strip for the nav trigger left an empty
     * black gap under every page (owner, 2026-12-05); the trigger floats over the page and tucks away
     * while the page scrolls down, so the page's own bottom controls stay reachable.
     */
    private fun contentBottom(): Int = bottomInsetPx

    private fun capsuleInset(): Int =
        (if (capsule.height > 0) capsule.height else Zui.dp(context, 56)) + bar.paddingTop + bar.paddingBottom

    private fun updateNewTabPadding() {
        val top = capsuleInset() + Zui.dp(context, Zui.S4)
        val bottom = bottomInsetPx + Zui.dp(context, 96)
        if (newTabColumn.paddingTop != top || newTabColumn.paddingBottom != bottom) {
            newTabColumn.setPadding(newTabColumn.paddingLeft, top, newTabColumn.paddingRight, bottom)
        }
    }

    private fun setViewMargins(v: View, top: Int, bottom: Int): Boolean {
        val lp = v.layoutParams as LayoutParams
        if (lp.topMargin == top && lp.bottomMargin == bottom) return false
        val oldTop = lp.topMargin
        val oldBottom = lp.bottomMargin
        lp.topMargin = top
        lp.bottomMargin = bottom
        v.requestLayout()
        // F-10 diagnostics (temporary, debug builds only)
        if (v === tab.web) flickerLog(context) { "applyContentInsets web margins ($oldTop,$oldBottom) -> ($top,$bottom)" }
        else if (v === errorView) flickerLog(context) { "applyContentInsets error margins ($oldTop,$oldBottom) -> ($top,$bottom)" }
        return true
    }

    private fun contentViews(): List<View> = buildList {
        tabs.forEach { it.web?.let(::add) }
        add(errorView)
    }

    /** Pages start below the capsule while it shows (and use the full height while it is slid away), and end above the system inset or keyboard. */
    private fun applyContentInsets() {
        val gen = ++chromeAnimGen
        val top = if (chromeShown) capsuleInset() else 0
        val bottom = contentBottom()
        var resized = false
        contentViews().forEach { v ->
            v.animate().cancel()
            if (setViewMargins(v, top, bottom)) resized = true
            v.translationY = 0f
        }
        // A resize scrolls some pages by itself; don't read that as the person scrolling.
        if (resized && gen == chromeAnimGen) resizeGuardUntil = SystemClock.uptimeMillis() + 400
    }

    private fun applyContentChrome(show: Boolean, dur: Long) {
        val gen = ++chromeAnimGen
        val inset = capsuleInset()
        val bottom = contentBottom()
        var resized = false
        contentViews().forEach { v ->
            v.animate().cancel()
            if (dur <= 0L) {
                if (setViewMargins(v, if (show) inset else 0, bottom)) resized = true
                v.translationY = 0f
            } else if (show) {
                val lp = v.layoutParams as LayoutParams
                val startY = lp.topMargin + v.translationY
                if (setViewMargins(v, 0, bottom)) resized = true
                v.translationY = startY
                v.animate()
                    .translationY(inset.toFloat())
                    .setDuration(dur)
                    .setInterpolator(easeDecel)
                    .withEndAction {
                        if (chromeShown && gen == chromeAnimGen && (v === errorView || tabs.any { it.web === v })) {
                            if (setViewMargins(v, capsuleInset(), contentBottom())) {
                                resizeGuardUntil = SystemClock.uptimeMillis() + 400
                            }
                            v.translationY = 0f
                        }
                    }
                    .start()
            } else {
                val lp = v.layoutParams as LayoutParams
                val startY = lp.topMargin + v.translationY
                if (setViewMargins(v, 0, bottom)) resized = true
                v.translationY = startY
                v.animate()
                    .translationY(0f)
                    .setDuration(dur)
                    .setInterpolator(easeAccel)
                    .start()
            }
        }
        if (resized) resizeGuardUntil = SystemClock.uptimeMillis() + 400
    }

    private fun hiddenOffset() = -(bar.height + Zui.dp(context, 8)).toFloat()

    /** Slide the bar away while reading, or bring it back. */
    fun showChrome(show: Boolean, animate: Boolean = true) {
        if (show == chromeShown) return
        // F-10 diagnostics (temporary, debug builds only)
        flickerLog(context) { "showChrome show=$show animate=$animate" }
        chromeShown = show
        onTopChromeChanged?.invoke()
        scrollAccum = 0
        bar.animate().cancel()
        val dur = if (!animate || ZincMotion.reduced(context)) 0L else if (show) 240L else 200L
        if (dur == 0L) {
            bar.translationY = if (show) 0f else hiddenOffset()
        } else if (show) {
            bar.animate().translationY(0f).setDuration(dur).setInterpolator(easeDecel).start()
        } else {
            bar.animate().translationY(hiddenOffset()).setDuration(dur).setInterpolator(easeAccel).start()
        }
        applyContentChrome(show, dur)
        onChromeHidden?.invoke(!show)
    }

    /** Re-reads Reduce transparency / theme for the capsule. */
    fun refreshGlass() = capsule.refreshMode()

    fun bindNewTab(items: List<Shortcut>, history: List<Visit>) {
        shortcuts.bind(items)
        emptyNote.visibility = if (items.isEmpty()) VISIBLE else GONE
        val rows = BrowserText.recent(history)
        // Called on every store change (cast progress included): same rows, same views.
        if (rows == shownRecent) return
        shownRecent = rows
        recent.removeAllViews()
        recentHeader.visibility = if (rows.isEmpty()) GONE else VISIBLE
        rows.forEach { v -> recent.addView(visitRow(v)) }
    }

    private fun visitRow(v: Visit): View {
        val host = BrowserText.displayHost(v.url)
        return Zui.hbox(context).apply {
            minimumHeight = Zui.dp(context, 64)
            setPadding(0, Zui.dp(context, 8), 0, Zui.dp(context, 8))
            addView(Zui.text(context, ZType.LABEL, R.color.zinc_text_primary, host.take(1).uppercase()).apply {
                gravity = Gravity.CENTER
                background = Zui.surface(context, R.color.zinc_surface_tile, Zui.R_SM, R.color.zinc_line_field)
                layoutParams = Zui.lp(Zui.dp(context, 40), Zui.dp(context, 40)).apply { marginEnd = Zui.dp(context, Zui.S3) }
                importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
            })
            addView(Zui.vbox(context).apply {
                layoutParams = Zui.lp(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                addView(Zui.text(context, ZType.BODY_STRONG, value = v.title, lines = 1))
                addView(Zui.text(context, ZType.META, R.color.zinc_text_secondary, host, 1).margins(top = 2))
            })
            contentDescription = "${v.title}, $host"
            Zui.pressable(this, Zui.R_MD, scale = false)
            setOnClickListener { load(v.url) }
        }
    }

    private var tvName: String? = null
    fun setCasting(active: Boolean, tv: String?) { casting = active; tvName = tv; updateCastButton() }

    /** Cast control from the real detection result and casting state only. */
    private fun updateCastButton() {
        val c = CastControl.of(if (tab.atStart) NO_DETECTION else tab.detection, casting, tvName)
        val changed = c != control
        control = c
        castPill.visibility = GONE; castIcon.visibility = GONE; castMore.visibility = GONE
        when (c) {
            CastControl.Hidden -> Unit
            is CastControl.Ready -> {
                castPill.visibility = VISIBLE
                Zui.style(castPill, ZType.LABEL)
                val several = c.sources > 1 && onCastNow != null
                setPillBackground(if (several) half(start = true) else Zui.cta(context, 20f))
                if (several) {
                    castMore.visibility = VISIBLE
                    castMore.text = c.sources.toString()
                    castMore.background = InsetDrawable(half(start = false), 0, Zui.dp(context, 4), 0, Zui.dp(context, 4))
                    castMore.contentDescription = "${c.sources} videos found. Choose one"
                }
                castPill.setTextColor(context.getColor(R.color.zinc_text_on_accent))
                castPill.compoundDrawablesRelative[0]?.setTint(context.getColor(R.color.zinc_text_on_accent))
                castPill.text = if (width >= Zui.dp(context, 400)) "Cast video" else "Cast"
            }
            is CastControl.Casting -> {
                castPill.visibility = VISIBLE
                setPillBackground(Zui.surface(context, R.color.zinc_surface_selected, 20f, R.color.zinc_accent_hairline))
                castPill.setTextColor(context.getColor(R.color.zinc_text_primary))
                castPill.compoundDrawablesRelative[0]?.setTint(context.getColor(R.color.zinc_accent))
                castPill.text = "On TV"
            }
            is CastControl.Waiting -> {
                castIcon.visibility = VISIBLE
                castIcon.setColorFilter(context.getColor(R.color.zinc_text_icon))
            }
        }
        val label = CastControl.describe(c)
        castPill.contentDescription = label; castIcon.contentDescription = label
        updateChrome()
        if (changed && c is CastControl.Ready) {
            // A video was found: bring the bar back so the Cast button is seen.
            showChrome(true)
            announceForAccessibility("Video found in the ${c.provider} player. Cast video button available.")
            if (!ZincMotion.reduced(context)) {
                castPill.scaleX = 0.9f; castPill.scaleY = 0.9f
                castPill.animate().scaleX(1f).scaleY(1f).setDuration(220).start()
            }
        }
    }

    /** One half of the split button. */
    private fun half(start: Boolean) = Zui.cta(context, 20f).apply {
        val round = Zui.dpf(context, 20f); val flat = Zui.dpf(context, 4f)
        val (l, r) = if (start) round to flat else flat to round
        cornerRadii = floatArrayOf(l, l, r, r, r, r, l, l)
    }

    /** 40 dp visual pill inside a 48 dp touch target; keeps the pill's own padding. */
    private fun setPillBackground(d: android.graphics.drawable.Drawable) {
        val l = castPill.paddingLeft; val r = castPill.paddingRight
        castPill.background = InsetDrawable(d, 0, Zui.dp(context, 4), 0, Zui.dp(context, 4))
        castPill.setPadding(l, 0, r, 0)
    }

    /** Back, stop, tabs and menu reflect the active tab; hidden while editing the address. */
    private fun updateChrome() {
        val editing = search.edit.hasFocus()
        val page = hasPage || ((web?.visibility == VISIBLE || tab.rendererGone || tab.error != null) && errorView.visibility == VISIBLE)
        backButton.visibility = if (!editing && page) VISIBLE else GONE
        // Reload lives in pull-to-refresh and the page menu; the bar only offers Stop while loading,
        // so the address stays readable at 360 dp next to Cast, Tabs and Menu.
        reloadButton.visibility = if (!editing && page && tab.loading) VISIBLE else GONE
        menuButton.visibility = if (editing) GONE else VISIBLE
        tabsButton.visibility = if (editing) GONE else VISIBLE
        val n = tabs.size
        tabsButton.text = if (n > 99) ":)" else n.toString()
        tabsButton.contentDescription = if (n == 1) "1 open tab. Show tabs" else "$n open tabs. Show tabs"
        cancelButton.visibility = if (editing) VISIBLE else GONE
        castSlot.visibility = if (editing || control == CastControl.Hidden) GONE else VISIBLE
        capsuleRow.setPadding(Zui.dp(context, if (page && !editing) 4 else 8), 0, Zui.dp(context, 4), 0)
        // Never blur a web page: frost only the New Tab content.
        capsule.setBackdrop(if (newTab.visibility == VISIBLE) newTab else null)
        onBackStateChanged?.invoke()
    }

    private fun setEditing(focused: Boolean) {
        if (focused) { search.setLeadIcon(R.drawable.ic_zinc_search); showChrome(true, animate = false) }
        else currentUrl?.let { showAddress(it) } ?: addressText(tab.web?.url, tab.openedByPage)?.let { showBlankAddress(it) }
        updateChrome()
    }

    private fun showSlowNotice() {
        removeCallbacks(autoHideNotice)
        val host = currentUrl?.let { BrowserText.displayHost(it) } ?: "This page"
        notice.removeAllViews()
        notice.addView(Zui.notice(context, R.drawable.ic_zinc_clock, "Still loading $host…",
            "The site is slow to respond. You can keep waiting or stop.", R.color.zinc_status_warning, "Stop") { stopLoading() })
        notice.visibility = VISIBLE
        showChrome(true)
    }

    private fun showInfoNotice(text: String) {
        removeCallbacks(autoHideNotice)
        notice.removeAllViews()
        notice.addView(Zui.notice(context, R.drawable.ic_zinc_alert, text))
        notice.visibility = VISIBLE
        showChrome(true)
        postDelayed(autoHideNotice, 3_500L)
    }

    private fun hideNotice() {
        removeCallbacks(slowCheck)
        removeCallbacks(autoHideNotice)
        if (notice.visibility != GONE) { notice.visibility = GONE; notice.removeAllViews() }
    }

    // ================================================================ tabs

    private fun showTabs() {
        TabsSheet(context, tabs.map { t ->
            TabInfo(t.id, t.title ?: "New tab", t.url, t === tab, t.loading)
        }, onSelect = { id -> tabs.firstOrNull { it.id == id }?.let { switchTo(it) } },
            onClose = { id -> tabs.firstOrNull { it.id == id }?.let { closeTab(it) } },
            onNewTab = { showNewTab() },
            onCloseAll = { closeAllTabs() }).show()
    }

    private fun addTab(): Tab {
        if (tabs.size >= MAX_TABS) tabs.filter { it !== tab }.minByOrNull { it.lastUsed }?.let { closeTab(it) }
        return Tab().also { tabs.add(it) }
    }

    private fun switchTo(t: Tab) {
        if (t !== tab) {
            pauseTabMedia(tab)
            tab.web?.let { it.onPause(); it.visibility = GONE }
            tab = t
            showWeb(t)
        }
        t.lastUsed = SystemClock.uptimeMillis()
        renderTab()
    }

    /** Brings back the page of [t], unless its start page is what shows. */
    private fun showWeb(t: Tab) {
        if (!t.atStart) t.web?.let { it.visibility = VISIBLE; it.onResume() }
    }

    /** Shows the active tab: its page or the start page, its error, progress, address and Cast state. */
    private fun renderTab() {
        val t = tab
        hideNotice()
        removePuck()
        newTab.visibility = if (t.atStart || (t.web == null && !t.rendererGone && t.error == null)) VISIBLE else GONE
        if (newTab.visibility == VISIBLE) newTab.scrollTo(0, 0)
        val err = t.error.takeIf { !t.atStart }
        if (err != null) showError(err.first, err.second) else errorView.visibility = GONE
        progress.progress = t.progress
        progress.visibility = if (t.loading && !t.atStart && t.progress in 1..99) VISIBLE else GONE
        val u = t.url
        val blank = if (u == null && !t.atStart) addressText(t.web?.url, t.openedByPage) else null
        when {
            u != null -> showAddress(u)
            blank != null -> showBlankAddress(blank)
            else -> {
                search.currentFull = null; search.idleDisplay = null
                search.edit.setText("")
                search.setLeadIcon(R.drawable.ic_zinc_search)
            }
        }
        showChrome(true, animate = false)
        updateCastButton()
        onBackStateChanged?.invoke()
    }

    private fun closeTab(t: Tab) {
        val i = tabs.indexOf(t); if (i < 0) return
        if (fullscreenTab === t) exitFullscreen()
        tabs.removeAt(i)
        removeCallbacks(t.redetect)
        pauseTabMedia(t)
        t.web?.let { w -> w.animate().cancel(); removeView(w); w.destroy() }
        t.web = null
        t.crashedUrl = null
        t.rendererGone = false
        t.lostHistory = null
        t.proxies.clear()
        tabs.forEach { if (it.opener === t) it.opener = null }
        if (tabs.isEmpty()) tabs.add(Tab())
        if (t === tab) {
            tab = t.opener?.takeIf { it in tabs } ?: tabs.maxByOrNull { it.lastUsed }!!
            showWeb(tab)
            renderTab()
        } else updateChrome()
    }

    /** A page opened this window for an ad: back to that page. */
    private fun closeAdWindow(t: Tab) {
        if (t !in tabs || !t.openedByPage) return
        val shown = t === tab
        closeTab(t)
        if (shown) showInfoNotice(BrowserText.AD_WINDOW_BLOCKED)
    }

    private fun closeAllTabs() {
        exitFullscreen()
        tabs.forEach { t ->
            removeCallbacks(t.redetect)
            t.proxies.clear()
            t.web?.let { w -> w.animate().cancel(); removeView(w); w.destroy() }
            t.web = null
            t.crashedUrl = null
            t.rendererGone = false
        }
        tabs.clear()
        tab = Tab().also { tabs.add(it) }
        renderTab()
    }

    /** Opens [url] in a new tab, in front or behind the current one. */
    fun openInNewTab(url: String, background: Boolean = false) {
        if (destroyed) return
        if (clearing) {
            pendingOpen = url
            showInfoNotice(BrowserText.CLEARING)
            return
        }
        val from = tab
        val t = addTab()
        if (!background) { t.opener = from; switchTo(t); open(url); return }
        val w = ensureWeb(t)
        w.onPause()
        load(t, w, url)
        updateChrome()
        onMessage?.invoke("Opened in a background tab")
    }

    /** Addresses of the open tabs that show a page. */
    val tabUrls: ArrayList<String> get() = ArrayList(tabs.mapNotNull { it.url })

    /**
     * Every tab for the recreated activity (theme change, process death): its page, its own history
     * while [TabHistoryBudget] allows, the tab that opened it and which one is active. Null when only
     * a blank start page is open.
     */
    fun saveTabs(): Bundle? {
        if (tabs.none { it.url != null }) return null
        val histories = tabs.map { t -> if (t.atStart) null else t.lostHistory ?: t.web?.let(::historyOf) }
        val recentFirst = tabs.indices.sortedByDescending { if (tabs[it] === tab) Long.MAX_VALUE else tabs[it].lastUsed }
        val kept = TabHistoryBudget.keep(histories.map { it?.let(::parcelSize) ?: 0 }, recentFirst)
        return Bundle().apply {
            putParcelableArrayList(KEY_TABS, ArrayList(tabs.mapIndexed { i, t ->
                Bundle().apply {
                    putString(KEY_URL, t.url)
                    putInt(KEY_OPENER, tabs.indexOf(t.opener))
                    if (i in kept) putBundle(KEY_HISTORY, histories[i])
                }
            }))
            putInt(KEY_ACTIVE, tabs.indexOf(tab))
        }
    }

    /** Reopens the tabs of [saved] ([saveTabs]), each with its own history where it was kept. */
    @Suppress("DEPRECATION") // the typed getter needs API 33
    fun restoreTabs(saved: Bundle) {
        val list = saved.getParcelableArrayList<Bundle>(KEY_TABS).orEmpty()
        if (clearing || destroyed || list.isEmpty()) return
        val restored = list.mapIndexed { i, b ->
            val t = if (i == 0 && tab.web == null && !tab.rendererGone) tab else addTab()
            b.getString(KEY_URL)?.let { url ->
                val w = ensureWeb(t).apply { if (t !== tab) onPause() }
                if (!restoreHistory(w, b.getBundle(KEY_HISTORY))) load(t, w, url)
            }
            t
        }
        list.forEachIndexed { i, b -> restored[i].opener = restored.getOrNull(b.getInt(KEY_OPENER, -1))?.takeIf { it in tabs } }
        val active = restored.getOrNull(saved.getInt(KEY_ACTIVE, 0))
        if (active != null && active in tabs) switchTo(active) else renderTab()
    }

    private fun historyOf(w: WebView): Bundle? = Bundle().takeIf { w.saveState(it) != null }

    /** Loads the current page of [history] into the new [w]. False when there is nothing to restore. */
    private fun restoreHistory(w: WebView, history: Bundle?): Boolean =
        history != null && (w.restoreState(history)?.size ?: 0) > 0

    private fun parcelSize(b: Bundle): Int {
        val p = Parcel.obtain()
        try {
            p.writeBundle(b)
            return p.dataSize()
        } finally {
            p.recycle()
        }
    }

    private fun pauseTabMedia(t: Tab) {
        // A tab without a page has nothing to pause (its frame channels are cleared with its
        // WebView). Returning here also keeps the feature check below from loading the WebView
        // engine at startup, when the hidden Browser gets its first visibility change (perf P1).
        val web = t.web ?: return
        web.evaluateJavascript("document.querySelectorAll('video,audio').forEach(function(m){try{m.pause()}catch(e){}})", null)
        if (WebViewFeature.isFeatureSupported(WebViewFeature.WEB_MESSAGE_LISTENER)) {
            t.proxies.broadcast { it.postMessage(PAUSE_MESSAGE) }
        }
    }

    private fun pauseAllMedia() = tabs.forEach { pauseTabMedia(it) }

    /**
     * A tab whose media must stay paused: a background tab, a page behind the start page, or any tab while Browser is hidden or the
     * app is in the background. Its frames are told to pause whenever they message us (reports and
     * the playing heartbeat), which catches frames missed by [pauseTabMedia] (channel evicted at the
     * frame limit, or cleared at page start).
     */
    private fun isMediaSuspended(t: Tab) = t !== tab || t.atStart || hostPaused || !isShown

    // ================================================================ scrolling, pull-to-refresh, long-press

    private fun onPageScrolled(t: Tab, y: Int, oldY: Int) {
        if (t !== tab) return
        val now = SystemClock.uptimeMillis()
        // Only scrolling the person caused (drags and the flings after them), never a resize or script.
        if (now < resizeGuardUntil || search.edit.hasFocus()) return
        if (y <= 0) { showChrome(true); return }
        if (!dragging || now - lastDragAt > 1_500) return
        val dy = y - oldY
        scrollAccum = if ((dy > 0) == (scrollAccum > 0)) scrollAccum + dy else dy
        val threshold = Zui.dp(context, 28)
        if (scrollAccum > threshold && chromeShown && notice.visibility != VISIBLE) showChrome(false)
        else if (scrollAccum < -threshold && !chromeShown) showChrome(true)
    }

    private fun puckBaseY(): Float = if (chromeShown) capsuleInset().toFloat() else 0f

    @SuppressLint("ClickableViewAccessibility")
    private fun trackTouch(w: WebView, e: MotionEvent): Boolean {
        val now = SystemClock.uptimeMillis()
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> { downY = e.y; dragging = false; pulling = false; overscrolledTopAt = 0L }
            MotionEvent.ACTION_MOVE -> {
                if (!dragging && abs(e.y - downY) > ViewConfiguration.get(context).scaledTouchSlop) {
                    dragging = true
                }
                if (dragging) lastDragAt = now
                val atTop = w.scrollY <= 0 && !w.canScrollVertically(-1)
                if (!pulling) {
                    // Arm only when the page itself reported an overscroll at the top, so a page that
                    // scrolls inside its own container never refreshes by accident.
                    val overscrolled = now - overscrolledTopAt < 250
                    if (atTop && overscrolled && e.y - downY > Zui.dp(context, 8) && !tab.loading) {
                        pulling = true; pullStartY = e.y
                        puck.animate().cancel()
                        puck.translationY = puckBaseY() + Zui.dpf(context, -40f)
                        puck.visibility = VISIBLE; puck.alpha = 0f
                    }
                }
                if (pulling) {
                    if (!atTop) { removePuck(); return false }
                    val d = (e.y - pullStartY).coerceAtLeast(0f)
                    val p = (d / Zui.dp(context, PULL_DP)).coerceAtMost(1.4f)
                    puck.alpha = p.coerceAtMost(1f)
                    puck.translationY = puckBaseY() + Zui.dpf(context, -40f) + Zui.dpf(context, 96f) * (p.coerceAtMost(1f)) + Zui.dpf(context, 12f) * (p - 1f).coerceAtLeast(0f)
                    puckIcon.rotation = p * 300f
                    val ready = p >= 1f
                    puckIcon.setColorFilter(context.getColor(if (ready) R.color.zinc_accent else R.color.zinc_text_icon))
                    puck.scaleX = if (ready) 1.08f else 0.9f + 0.1f * p.coerceAtMost(1f); puck.scaleY = puck.scaleX
                }
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                if (dragging) lastDragAt = now
                if (pulling) {
                    val ready = (e.y - pullStartY) >= Zui.dp(context, PULL_DP) && e.actionMasked == MotionEvent.ACTION_UP
                    pulling = false
                    if (ready) {
                        w.performHapticFeedback(android.view.HapticFeedbackConstants.VIRTUAL_KEY)
                        puck.animate().translationY(puckBaseY() + Zui.dpf(context, 56f)).scaleX(1f).scaleY(1f).setDuration(160).start()
                        puckIcon.animate().rotationBy(720f).setDuration(900).setInterpolator(easeDecel)
                            .withEndAction { removePuck() }.start()
                        reload()
                    } else removePuck()
                }
            }
        }
        return false // observe only: the page still gets every event
    }

    private fun removePuck() {
        pulling = false
        if (puck.visibility != VISIBLE) return
        puckIcon.animate().cancel()
        puck.animate().cancel()
        puck.animate().alpha(0f).translationY(puckBaseY() + Zui.dpf(context, -40f)).setDuration(160).withEndAction { puck.visibility = GONE }.start()
    }

    /** Long-press on a link or image: Chrome-style actions. Plain text keeps WebView's own selection. */
    private fun onLongPress(w: WebView): Boolean {
        val r = w.hitTestResult
        val extra = r.extra ?: return false
        return when (r.type) {
            WebView.HitTestResult.SRC_ANCHOR_TYPE -> { showLinkMenu(extra, null, null); true }
            WebView.HitTestResult.SRC_IMAGE_ANCHOR_TYPE -> {
                // The hit result carries the image; ask the page for the link around it.
                val msg = Handler(Looper.getMainLooper()) { m ->
                    val href = m.data.getString("url")?.takeIf { Input.isValidHttpUrl(it) } ?: extra
                    showLinkMenu(href, m.data.getString("title"), extra); true
                }.obtainMessage()
                w.requestFocusNodeHref(msg)
                true
            }
            WebView.HitTestResult.IMAGE_TYPE -> { showLinkMenu(extra, null, extra); true }
            else -> false
        }
    }

    private fun showLinkMenu(url: String, title: String?, image: String?) {
        if (!Input.isValidHttpUrl(url)) return
        LinkSheet(context, title, url, image, Input.isMediaUrl(url),
            onOpenNewTab = { openInNewTab(it) },
            onOpenBackground = { openInNewTab(it, background = true) },
            onCopy = { u ->
                (context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager).setPrimaryClip(ClipData.newPlainText("Link", u))
                onMessage?.invoke("Link copied")
            },
            onShare = { u ->
                context.startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, u), "Share link"))
            },
            onCastMedia = { load(it) },
        ).show()
    }

    /** Leaves page fullscreen video (Back). Returns true if it was showing. */
    fun exitFullscreen(): Boolean {
        val cb = fullscreenCallback ?: return false
        fullscreenCallback = null
        fullscreenTab = null
        onFullscreen?.invoke(null)
        cb.onCustomViewHidden()
        onBackStateChanged?.invoke()
        return true
    }

    // ================================================================ video detection

    private fun isRestrictedPage(t: Tab) = RestrictedSites.isRestricted(t.web?.url)

    private fun resetDetection(t: Tab) {
        removeCallbacks(t.redetect)
        t.proxies.clear()
        t.reports.clear(); t.hits.clear(); t.texts.clear(); t.noticed.clear(); t.hitSeq = 0
        t.detection = NO_DETECTION
        if (t === tab) updateCastButton()
    }

    private fun scheduleDetection(t: Tab) { removeCallbacks(t.redetect); postDelayed(t.redetect, 300) }

    private fun runDetection(t: Tab) {
        removeCallbacks(t.redetect)
        val d = if (isRestrictedPage(t)) NO_DETECTION else VideoDetection.detect(FrameReports.ordered(t.reports), t.hits.values, t.texts.values)
        if (d == t.detection) return
        t.detection = d
        if (!isShowingPage(t)) return
        updateCastButton()
        val key = d.noticeKey
        if (d.active != null && key != null && t.noticed.add(key)) onVideoFound?.invoke(d)
    }

    /** A JSON report from the page reporter in one frame (untrusted page data). */
    private fun onFrameReport(t: Tab, json: String, isMainFrame: Boolean, sourceOrigin: String?) {
        if (json.length > 256 * 1024) return
        if (isRestrictedPage(t)) return
        val parsed = runCatching { parseReport(org.json.JSONObject(json), isMainFrame) }.getOrNull() ?: return
        // Bound to the sending frame's real origin, sizes capped (F-23).
        val r = FrameReports.accept(parsed, sourceOrigin) ?: return
        if (!Input.isValidHttpUrl(r.frameUrl)) return
        // Ignore stragglers from the previous page.
        if (isMainFrame && t.web?.url?.let { VideoDetection.origin(it) } != VideoDetection.origin(r.frameUrl)) return
        // Re-inserted, so eviction order is least recently reported first.
        val key = FrameReports.key(r, sourceOrigin)
        t.reports.remove(key)
        t.reports[key] = r
        if (t.reports.size > 64) FrameReports.evictable(t.reports.keys)?.let { t.reports.remove(it) }
        scheduleDetection(t)
    }

    private fun parseReport(o: org.json.JSONObject, isMainFrame: Boolean): FrameReport {
        fun str(j: org.json.JSONObject, k: String) = if (j.isNull(k)) null else j.optString(k).takeIf { it.isNotEmpty() }
        fun arr(j: org.json.JSONObject, k: String) = j.optJSONArray(k) ?: JSONArray()
        val media = arr(o, "media").let { a -> (0 until a.length()).map { i -> a.getJSONObject(i) }.map { m ->
            MediaElement(
                src = str(m, "src"),
                sources = arr(m, "sources").let { s -> (0 until s.length()).map { s.getString(it) } },
                width = m.optInt("w"),
                height = m.optInt("h"),
                visible = m.optBoolean("visible"),
                playing = m.optBoolean("playing"),
                drm = m.optBoolean("drm"),
                tracks = arr(m, "tracks").let { ts -> (0 until ts.length()).map { ts.getJSONObject(it) } }.mapNotNull { k ->
                    str(k, "src")?.let { TrackElement(it, str(k, "label"), str(k, "lang")) }
                },
            )
        } }
        val frames = arr(o, "frames").let { a -> (0 until a.length()).map { i -> a.getJSONObject(i) }.mapNotNull { f ->
            str(f, "src")?.let { FrameElement(it, f.optInt("w"), f.optInt("h"), f.optBoolean("visible"), f.optBoolean("fullscreen")) }
        } }
        val links = arr(o, "links").let { a -> (0 until a.length()).map { i -> a.getJSONObject(i) }.mapNotNull { l ->
            str(l, "href")?.let { MediaLink(it, l.optString("text")) }
        } }
        val page = o.optJSONObject("page")?.let { p ->
            PageMeta(str(p, "title"), str(p, "heading"), str(p, "videoName"),
                arr(p, "servers").let { a -> (0 until a.length()).map { i -> a.getJSONObject(i) }.map { s ->
                    ServerOption(s.optString("label"), s.optBoolean("selected"))
                } })
        }
        return FrameReport(
            frameUrl = o.optString("frameUrl"),
            isMainFrame = isMainFrame,
            media = media,
            frames = frames,
            links = if (isMainFrame) links else emptyList(),
            page = if (isMainFrame) page else null,
            drm = o.optBoolean("drm"),
        )
    }

    /** A media request from any frame; the Referer tells which frame asked for it. */
    private fun onMediaRequest(t: Tab, url: String, referer: String?, mainFrame: Boolean) {
        if (t.web == null || isRestrictedPage(t)) return
        if (t.hits.containsKey(url) || t.texts.containsKey(url)) return
        val hit = NetworkHit(url, referer?.let { VideoDetection.origin(it) }, mainFrame, ++t.hitSeq)
        if (VideoDetection.isSubtitleUrl(url)) t.texts[url] = hit else t.hits[url] = hit
        if (t.hits.size > 200) t.hits.remove(t.hits.keys.first())
        if (t.texts.size > 40) t.texts.remove(t.texts.keys.first())
        scheduleDetection(t)
    }

    /**
     * Installs the reporter in every frame (document start) and its message channel. Needs
     * WebView features that every current WebView has; without them only the main frame is
     * scanned after load.
     */
    private fun installReporter(t: Tab, w: WebView) {
        val script = reporterScript ?: return
        if (WebViewFeature.isFeatureSupported(WebViewFeature.WEB_MESSAGE_LISTENER) &&
            WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT)) {
            WebViewCompat.addWebMessageListener(w, "zincVideo", setOf("*")) { _, message, sourceOrigin, isMainFrame, replyProxy ->
                t.proxies.seen(replyProxy, sendNow = isMediaSuspended(t)) { it.postMessage(PAUSE_MESSAGE) }
                // Only string messages are reports; reading data of any other type throws.
                if (message.type == WebMessageCompat.TYPE_STRING) message.data?.takeIf { it != ALIVE_MESSAGE }?.let { onFrameReport(t, it, isMainFrame, sourceOrigin.toString()) }
            }
            WebViewCompat.addDocumentStartJavaScript(w, script, setOf("*"))
            t.reporterInstalled = true
        } else {
            fallbackScript = "window.zincVideo={postMessage:function(m){if(m!=='zinc:alive')window.__zincReport=m}};$script"
        }
    }

    /** Main frame only (old WebView): run the reporter after load and read its report. */
    private fun fallbackScan(t: Tab, view: WebView) {
        val s = fallbackScript ?: return
        view.evaluateJavascript(s, null)
        postDelayed({
            if (t.web !== view) return@postDelayed
            view.evaluateJavascript("window.__zincReport||null") { v ->
                runCatching { org.json.JSONTokener(v).nextValue() as? String }.getOrNull()?.let { onFrameReport(t, it, true, null) }
            }
        }, 1_200)
    }

    // ================================================================ WebView

    /** WebView that tells us when the page itself hits its top edge (arms pull-to-refresh). */
    private inner class PageView(ctx: Context) : WebView(ctx) {
        override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
            super.onSizeChanged(w, h, oldw, oldh)
            // F-10 diagnostics (temporary, debug builds only)
            if (this === tab.web) flickerLog(context) { "PageView.onSizeChanged ${oldw}x$oldh -> ${w}x$h" }
        }

        override fun onOverScrolled(scrollX: Int, scrollY: Int, clampedX: Boolean, clampedY: Boolean) {
            super.onOverScrolled(scrollX, scrollY, clampedX, clampedY)
            if (clampedY && scrollY <= 0) overscrolledTopAt = SystemClock.uptimeMillis()
        }
    }

    @SuppressLint("SetJavaScriptEnabled", "ClickableViewAccessibility")
    private fun ensureWeb(t: Tab): WebView = t.web ?: PageView(context).also { w ->
        w.setBackgroundColor(context.getColor(R.color.zinc_surface_0))
        w.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            mediaPlaybackRequiresUserGesture = true
            useWideViewPort = true
            loadWithOverviewMode = true
            // Pinch-zoom like any browser, without the old on-screen +/− buttons.
            setSupportZoom(true)
            builtInZoomControls = true
            displayZoomControls = false
            cacheMode = WebSettings.LOAD_DEFAULT
            allowFileAccess = false
            allowContentAccess = false
            setSupportMultipleWindows(true)
            javaScriptCanOpenWindowsAutomatically = false
        }
        applyUserAgent(w)
        installReporter(t, w)
        ads.install(w) { t.pageUrl }
        w.webChromeClient = object : WebChromeClient() {
            override fun onProgressChanged(view: WebView, p: Int) {
                // Going down means that a new load started. onPageStarted comes only once its page
                // arrives, which is too late for Stop and for Back while a server isn't answering.
                val before = t.progress
                t.progress = p
                if (p < before) { if (!t.stopped) loadBegan(t) }
                // The load ended and brought no page: a download, or an empty answer.
                else if (p >= 100 && t.loading && !t.committed) { t.loading = false; t.committed = true; t.pageUrl = t.lastVisitedUrl; if (isShowingPage(t)) { hideNotice(); updateChrome() } }
                if (!isShowingPage(t)) return
                progress.progress = p
                progress.visibility = if (p in 1..99 && !t.stopped) VISIBLE else GONE
            }

            override fun onShowCustomView(view: View, callback: CustomViewCallback) {
                if (!isShowingPage(t) || fullscreenCallback != null) { callback.onCustomViewHidden(); return }
                fullscreenCallback = callback
                fullscreenTab = t
                onFullscreen?.invoke(view)
                onBackStateChanged?.invoke()
            }

            override fun onHideCustomView() {
                if (fullscreenCallback == null) return
                fullscreenCallback = null
                fullscreenTab = null
                onFullscreen?.invoke(null)
                onBackStateChanged?.invoke()
            }

            override fun onCreateWindow(view: WebView, isDialog: Boolean, isUserGesture: Boolean, resultMsg: Message?): Boolean {
                if (clearing) return false
                if (popupDecision(isUserGesture, isDialog, tabs.size, MAX_TABS) == PopupDecision.BLOCK) {
                    if (t === tab) showInfoNotice(BrowserText.POPUP_BLOCKED)
                    return false
                }
                val transport = resultMsg?.obj as? WebView.WebViewTransport ?: return false
                val nt = addTab()
                nt.openedByPage = true
                nt.opener = t
                nt.popupOf = t.pageUrl
                val w = ensureWeb(nt)
                exitFullscreen()
                switchTo(nt)
                transport.webView = w
                resultMsg.sendToTarget()
                return true
            }

            override fun onCloseWindow(window: WebView) {
                tabs.firstOrNull { it.web === window && it.openedByPage }?.let { post { closeTab(it) } }
            }
        }
        w.webViewClient = object : WebViewClient() {
            override fun onPageStarted(view: WebView, url: String, favicon: Bitmap?) {
                if (url.startsWith("about:")) {
                    if (isShowingPage(t)) addressText(url, t.openedByPage)?.let { showBlankAddress(it) }
                    return
                }
                t.pageUrl = url
                ads.pageStarted()
                t.progress = 0 // what WebView reports from here on belongs to this page
                t.backAfterError = false
                t.stopped = false
                loadBegan(t)
                t.pageFailed = false
                t.error = null
                resetDetection(t)
                if (!isShowingPage(t)) return
                showAddress(url)
                errorView.visibility = GONE
                showChrome(true)
                updateChrome()
            }

            override fun doUpdateVisitedHistory(view: WebView, url: String, isReload: Boolean) {
                t.committed = true
                val changed = url != t.lastVisitedUrl
                if (!url.startsWith("about:")) { // a pop-up's blank first page is nothing to stay on
                    t.lastVisitedUrl = url
                    t.pageUrl = url
                    t.popupOf = null
                }
                if (isShowingPage(t)) {
                    if (changed) showChrome(true)
                    updateChrome()
                }
                if (t.backAfterError) {
                    t.backAfterError = false
                    if (view.canGoBack()) { t.error = null; view.goBack() }
                }
            }

            override fun onPageFinished(view: WebView, url: String) {
                if (url.startsWith("about:")) {
                    t.loading = false
                    t.committed = true
                    if (isShowingPage(t)) addressText(url, t.openedByPage)?.let { showBlankAddress(it) }
                    return
                }
                t.loading = false
                // A page that failed is "finished" before its error page is in the history, which
                // doUpdateVisitedHistory reports. Until then the page before it is the current one.
                if (!t.pageFailed) t.committed = true
                if (!t.pageFailed && !clearing) onVisited?.invoke(view.title ?: url, url) // never record error pages or while clearing
                if (!t.reporterInstalled) fallbackScan(t, view)
                scheduleDetection(t)
                if (!isShowingPage(t)) return
                progress.visibility = GONE
                hideNotice()
                showAddress(url)
                updateChrome()
            }

            override fun onReceivedError(view: WebView, request: WebResourceRequest, error: WebResourceError) {
                if (!request.isForMainFrame) return
                t.pageFailed = true
                t.loading = false
                t.committed = false // its error page is yet to enter the history (see errorOnItsWay)
                t.error = request.url.toString() to error.description?.toString()
                if (!isShowingPage(t)) return
                hideNotice()
                showError(request.url.toString(), error.description?.toString())
                updateChrome()
            }

            override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse? {
                val u = request.url.toString()
                // Before any blocking: what may be a video is always reported to detection.
                // HLS/DASH segments (.ts/.m4s) are parts of a stream, not videos to offer.
                if (Input.isMediaUrl(u) && !Input.isSegment(u) || VideoDetection.isSubtitleUrl(u)) {
                    val referer = request.requestHeaders?.entries?.firstOrNull { it.key.equals("Referer", true) }?.value
                    val main = request.isForMainFrame
                    post { onMediaRequest(t, u, referer, main) } // background thread → main
                }
                if (!request.isForMainFrame) return ads.refuse(request, t.pageUrl)
                val opener = t.popupOf
                if (opener != null && ads.isPopupAd(u, opener)) {
                    post { closeAdWindow(t) }
                    return ads.refused()
                }
                t.pageUrl = u // its own requests can come before onPageStarted
                return null
            }

            override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
                val scheme = request.url.scheme ?: return true
                if (request.isForMainFrame) t.stopped = false // a link was followed
                return scheme != "http" && scheme != "https" // no intent://, file:// or custom schemes
            }

            override fun onRenderProcessGone(view: WebView, detail: RenderProcessGoneDetail): Boolean {
                val found = tabs.firstOrNull { it.web === view }
                if (found == null) {
                    removeView(view)
                    view.destroy()
                    return true
                }
                if (fullscreenTab === found) exitFullscreen()
                val lastUrl = found.url
                val wasAtStart = found.atStart
                // The history lives in the app's process, so it outlives the renderer: keep it for
                // Reload and Back (Android also ends renderers just to free memory).
                if (!wasAtStart) {
                    found.lostCanGoBack = view.canGoBack()
                    found.lostHistory = historyOf(view)
                }
                found.atStart = false
                if (found === tab) removeCallbacks(slowCheck)
                removeCallbacks(found.redetect)
                found.proxies.clear()
                resetDetection(found)
                view.animate().cancel()
                removeView(view)
                view.destroy()
                found.web = null
                found.loading = false
                found.progress = 100
                found.reporterInstalled = false
                // Behind the start page there is nothing to report: it simply has no Forward any more.
                found.rendererGone = !wasAtStart
                found.crashedUrl = lastUrl
                found.error = if (wasAtStart) null else renderGoneText(detail.didCrash())
                if (found === tab) renderTab() else updateChrome()
                return true
            }
        }
        w.setOnScrollChangeListener { _, _, y, _, oldY -> onPageScrolled(t, y, oldY) }
        w.setOnTouchListener { v, e -> trackTouch(v as WebView, e) }
        w.setOnLongClickListener { onLongPress(w) }
        w.visibility = if (isShowingPage(t)) VISIBLE else GONE
        val top = if (chromeShown) capsuleInset() else 0
        addView(w, 1, LayoutParams(-1, -1).apply { topMargin = top; bottomMargin = contentBottom() })
        t.web = w
    }

    /** A page was asked for and hasn't arrived: the one before it, if any, is still on screen. */
    private fun loadBegan(t: Tab) {
        t.loading = true
        t.committed = false
        if (!isShowingPage(t)) return
        hideNotice()
        postDelayed(slowCheck, BrowserText.SLOW_MS)
        updateChrome()
    }

    /** Asks for [url]; from this moment on Back and Stop treat it as loading. */
    private fun load(t: Tab, w: WebView, url: String) {
        t.stoppedUrl = null
        t.stopped = false
        t.backAfterError = false // or that Back, still waiting for the error page, would take this page away
        w.loadUrl(url)
        loadBegan(t)
    }

    private fun applyUserAgent(w: WebView) {
        w.settings.userAgentString = if (desktopMode)
            WebSettings.getDefaultUserAgent(context).replace("Mobile", "").replace(Regex("Android [^;)]*;?"), "X11; Linux x86_64;")
        else null
    }

    private fun showAddress(url: String) {
        search.currentFull = url
        search.idleDisplay = BrowserText.displayHost(url)
        if (!search.edit.hasFocus()) search.setLeadIcon(if (url.startsWith("https")) R.drawable.ic_zinc_lock else R.drawable.ic_zinc_globe,
            if (url.startsWith("https")) R.color.zinc_text_icon else R.color.zinc_status_warning)
    }

    private fun showBlankAddress(addr: String) {
        search.currentFull = addr
        search.idleDisplay = addr
        if (!search.edit.hasFocus()) search.setLeadIcon(R.drawable.ic_zinc_globe, R.color.zinc_status_warning)
    }

    fun load(raw: String) {
        when (val i = Input.classify(raw)) {
            is InputIntent.OpenPage -> open(i.url)
            is InputIntent.Search -> open(i.url)
            is InputIntent.Media -> onSearch?.invoke(i)
            null -> Unit
        }
    }

    fun open(url: String) {
        if (clearing) {
            pendingOpen = url
            showInfoNotice(BrowserText.CLEARING)
            return
        }
        if (tab.atStart) dropPagesBehindStart(tab)
        tab.crashedUrl = null
        tab.rendererGone = false
        tab.error = null
        errorView.visibility = GONE
        val fresh = tab.web == null
        val w = ensureWeb(tab)
        // After a crash the new page follows the old ones, as it would have without the crash.
        if (fresh) restoreHistory(w, takeLostHistory(tab))
        newTab.visibility = GONE
        w.visibility = VISIBLE
        showAddress(url)
        load(tab, w, url)
    }

    /** A new page opened from the start page replaces what Forward would have returned to. */
    private fun dropPagesBehindStart(t: Tab) {
        t.atStart = false
        removeCallbacks(t.redetect)
        t.web?.let { w -> w.animate().cancel(); removeView(w); w.destroy() }
        t.web = null
        t.loading = false
        t.progress = 100
        t.openedByPage = false
        t.reporterInstalled = false
        t.lastVisitedUrl = null
        t.committed = true
        t.stopped = false
        t.backAfterError = false
        resetDetection(t)
    }

    /** A fresh tab on the start page (reuses the current tab if it is already a blank start page). */
    fun showNewTab() {
        if (clearing) return
        if (isOnPage(tab)) switchTo(addTab()) else renderTab()
    }

    private fun showError(url: String, detail: String?) {
        errorView.removeAllViews()
        if (tab.rendererGone) {
            val err = tab.error
            val title = err?.first ?: BrowserText.CRASHED_TITLE
            val body = err?.second ?: BrowserText.CRASHED_BODY
            errorView.addView(Zui.emptyState(
                context, R.drawable.ic_zinc_alert,
                title,
                body,
                "Reload", R.drawable.ic_zinc_refresh, R.color.zinc_status_warning,
            ) { errorView.visibility = GONE; reload() }, LayoutParams(-1, -2, Gravity.CENTER))
            errorView.setBackgroundColor(context.getColor(R.color.zinc_surface_0))
            errorView.visibility = VISIBLE
            errorView.announceForAccessibility(title)
            return
        }
        if (detail?.contains("CLEARTEXT") == true) {
            val secure = url.replaceFirst("http://", "https://")
            errorView.addView(Zui.emptyState(
                context, R.drawable.ic_zinc_lock, "This page isn't secure",
                "${Zui.displayHost(url)} uses http. Zinc Cast only opens secure (https) pages to keep your browsing private.",
                "Try the secure version", R.drawable.ic_zinc_lock, R.color.zinc_status_warning,
            ) { errorView.visibility = GONE; open(secure) }, LayoutParams(-1, -2, Gravity.CENTER))
            errorView.setBackgroundColor(context.getColor(R.color.zinc_surface_0))
            errorView.visibility = VISIBLE
            return
        }
        // DNS failure while online = the site doesn't exist / typo, not "offline".
        val noNetwork = !com.zinccast.app.core.Connectivity.isOnline(context)
        val offline = detail?.contains("INTERNET_DISCONNECTED") == true || (detail?.contains("NAME_NOT_RESOLVED") == true && noNetwork)
        val notFound = !offline && detail?.contains("NAME_NOT_RESOLVED") == true
        val host = Zui.displayHost(url)
        errorView.addView(Zui.emptyState(
            context, if (offline) R.drawable.ic_zinc_wifioff else R.drawable.ic_zinc_alert,
            when { offline -> "You're offline"; notFound -> "Couldn't find that site"; else -> "This page can't load" },
            when {
                offline -> "Zinc Cast can't reach $host. Check your Wi-Fi or mobile data, then try again."
                notFound -> "There's no site at $host. Check the address for typos."
                else -> "$host didn't respond${detail?.let { " (${it.removePrefix("net::")})" } ?: ""}. Check the address or try again in a moment."
            },
            "Try again", R.drawable.ic_zinc_refresh, R.color.zinc_status_warning,
        ) { errorView.visibility = GONE; reload() }, LayoutParams(-1, -2, Gravity.CENTER))
        errorView.setBackgroundColor(context.getColor(R.color.zinc_surface_0))
        errorView.visibility = VISIBLE
        errorView.announceForAccessibility(when { offline -> "You're offline"; notFound -> "Couldn't find that site"; else -> "This page can't load" })
    }

    /** [t] shows something other than its start page: a page, one still loading, or an error. */
    private fun isOnPage(t: Tab) = !t.atStart && (t.web != null || t.rendererGone || t.error != null)

    private fun backStep(): BrowserBackStep = BrowserBackPolicy.decide(
        editing = search.edit.hasFocus(),
        onPage = isOnPage(tab),
        hasOlderPage = if (tab.web != null) web?.canGoBack() == true || errorOnItsWay(tab) else tab.rendererGone && tab.lostHistory != null && tab.lostCanGoBack,
        nextPagePending = tab.web != null && tab.lastVisitedUrl != null && (tab.loading && !tab.committed || askedPagePending(tab)),
        openerOpen = tab.opener in tabs,
    )

    /**
     * A page failed over an older one, and WebView is about to add the error page to the history.
     * Until it has, its own goBack would count from the older page and go one too far.
     */
    private fun errorOnItsWay(t: Tab): Boolean {
        val failed = t.error?.first ?: return false
        return !t.loading && !t.committed && t.lastVisitedUrl != null && !t.backAfterError &&
            t.web?.copyBackForwardList()?.currentItem?.url != failed
    }

    /**
     * WebView itself says that an address the app asked for hasn't replaced the page in its history
     * yet. The callbacks alone can't tell: a late "finished" of the page before looks like this one's.
     */
    private fun askedPagePending(t: Tab): Boolean {
        val w = t.web ?: return false
        val asked = w.url ?: return false
        return asked != t.stoppedUrl && asked != w.copyBackForwardList().currentItem?.url
    }

    /** True while Back has something to do inside the Browser. */
    fun canGoBack() = backStep() != BrowserBackStep.LEAVE

    /**
     * One Back, from the system (gesture or button) or the toolbar. Read at the moment of the press,
     * never from an earlier state. Returns false when nothing is left here and the app should go Home.
     */
    fun handleBack(): Boolean {
        when (backStep()) {
            BrowserBackStep.END_EDITING -> search.dismissKeyboard()
            BrowserBackStep.PAGE_HISTORY -> when {
                tab.web == null -> goBackAfterCrash()
                errorOnItsWay(tab) -> tab.backAfterError = true // doUpdateVisitedHistory goes back
                else -> { tab.stopped = false; web?.goBack() }
            }
            BrowserBackStep.CANCEL_LOAD -> cancelLoad()
            BrowserBackStep.CLOSE_TO_OPENER -> tab.let { child -> switchTo(child.opener!!); closeTab(child) }
            BrowserBackStep.START_PAGE -> showStartPage()
            BrowserBackStep.LEAVE -> return false
        }
        return true
    }

    /** The next page never arrived: stay on the one that is showing, as if it had not been asked for. */
    private fun cancelLoad() {
        val t = tab
        stopLoading()
        (t.web?.copyBackForwardList()?.currentItem?.url ?: t.lastVisitedUrl)?.let { showAddress(it) }
        scheduleDetection(t)
    }

    /** Back past the oldest page: the start page, with the page kept for Forward. */
    private fun showStartPage() {
        val t = tab
        exitFullscreen()
        pauseTabMedia(t)
        t.web?.let { it.stopLoading(); it.onPause(); it.visibility = GONE }
        t.loading = false
        if (t.web == null || t.lastVisitedUrl == null) {
            // A crashed page, or a first load that never arrived: there is nothing to go forward to.
            dropPagesBehindStart(t)
            t.crashedUrl = null; t.rendererGone = false; t.error = null; t.lostHistory = null
        } else {
            t.atStart = true
        }
        renderTab()
    }

    private fun takeLostHistory(t: Tab): Bundle? = t.lostHistory.also { t.lostHistory = null; t.lostCanGoBack = false }

    /** The renderer of this tab is gone: a new WebView takes its history and goes to the page before. */
    private fun goBackAfterCrash() {
        reopenAfterCrash()
        web?.goBack()
    }

    private fun reopenAfterCrash() {
        val t = tab
        val url = t.crashedUrl
        val history = takeLostHistory(t)
        t.crashedUrl = null; t.rendererGone = false; t.error = null
        val w = ensureWeb(t)
        if (!restoreHistory(w, history) && url != null) load(t, w, url)
        renderTab()
    }

    fun canGoForward() = web != null && (tab.atStart || web?.canGoForward() == true)

    fun goForward() {
        if (tab.atStart) {
            tab.atStart = false
            showWeb(tab)
            renderTab()
        } else { tab.stopped = false; web?.goForward() }
    }

    fun reload() {
        if (clearing || tab.atStart) return
        if (tab.web == null) {
            if (tab.crashedUrl != null) { reopenAfterCrash(); return }
            tab.error = null
            tab.rendererGone = false
            tab.openedByPage = false
            renderTab()
        } else {
            tab.error = null
            tab.stopped = false
            web?.reload()
        }
    }
    fun stopLoading() { web?.stopLoading(); tab.stoppedUrl = web?.url; tab.stopped = true; tab.loading = false; tab.committed = true; progress.visibility = GONE; hideNotice(); updateChrome() }

    fun onHostPause() { hostPaused = true; pauseAllMedia(); web?.onPause() }
    fun onHostResume() { hostPaused = false; if (visibility == VISIBLE && !tab.atStart) web?.onResume() }
    override fun onVisibilityChanged(changedView: View, visibility: Int) {
        super.onVisibilityChanged(changedView, visibility)
        if (changedView === this) {
            // F-10 diagnostics (temporary, debug builds only)
            flickerLog(context) { "onVisibilityChanged vis=$visibility at=${SystemClock.uptimeMillis()}" }
            if (visibility == VISIBLE) { if (!tab.atStart) web?.onResume(); showChrome(true, animate = false) } else { exitFullscreen(); pauseAllMedia(); web?.onPause() }
        }
    }

    /**
     * Locks the browser against new loads, pop-ups and history visits and closes all open tabs
     * immediately, before any async store or WebView deletion work starts.
     */
    fun beginClearing() {
        if (clearing) return
        clearing = true
        closeAllTabs()
    }

    /**
     * Asynchronously clears all WebView browsing data in the step order documented by
     * [com.zinccast.app.core.clearDataSteps] and reports the outcome to [onDone] on the main
     * thread only after clearing and cookie flushing have completed.
     *
     * Step order:
     * 1. Always closes all open tabs first (exiting fullscreen and resetting tabs, saved tab list,
     *    detection, and crashed state).
     * 2. Full path ([WebViewFeature.DELETE_BROWSING_DATA] supported; `clearDataSteps(true)`):
     *    calls [WebStorageCompat.deleteBrowsingData] on the main executor, clears HTTP auth
     *    credentials, and flushes cookies on [diskExecutor], reporting [ClearOutcome.COMPLETE].
     * 3. Fallback path (`clearDataSteps(false)`): calls `clearCache(true)` on a temporary
     *    `WebView` and destroys it, calls `WebStorage.getInstance().deleteAllData()`, clears HTTP
     *    auth credentials, removes cookies, and flushes cookies on [diskExecutor], reporting
     *    [ClearOutcome.PARTIAL].
     *
     * Any exception on either path completes on the main thread with [ClearOutcome.PARTIAL].
     */
    fun clearBrowsingData(onDone: (ClearOutcome) -> Unit) {
        if (deletionStarted) return
        deletionStarted = true
        beginClearing()
        val main = ContextCompat.getMainExecutor(context)
        val disk = diskExecutor
        val mainHandler = Handler(Looper.getMainLooper())
        val finished = AtomicBoolean(false)
        lateinit var watchdog: Runnable
        fun finish(outcome: ClearOutcome) {
            if (!finished.compareAndSet(false, true)) return
            mainHandler.post {
                mainHandler.removeCallbacks(watchdog)
                clearing = false
                deletionStarted = false
                val queued = pendingOpen
                pendingOpen = null
                if (!destroyed) {
                    onDone(outcome)
                    if (queued != null) open(queued)
                }
            }
        }
        watchdog = Runnable { if (clearing) finish(ClearOutcome.PARTIAL) }
        if (WebViewFeature.isFeatureSupported(WebViewFeature.DELETE_BROWSING_DATA)) {
            try {
                WebStorageCompat.deleteBrowsingData(WebStorage.getInstance(), main) {
                    try {
                        WebViewDatabase.getInstance(context).apply {
                            clearHttpAuthUsernamePassword()
                            @Suppress("DEPRECATION")
                            clearFormData()
                        }
                        if (destroyed) {
                            finish(ClearOutcome.COMPLETE)
                        } else {
                            disk.execute {
                                try {
                                    CookieManager.getInstance().flush()
                                    finish(ClearOutcome.COMPLETE)
                                } catch (_: Exception) {
                                    finish(ClearOutcome.PARTIAL)
                                }
                            }
                        }
                    } catch (_: Exception) {
                        finish(ClearOutcome.PARTIAL)
                    }
                }
            } catch (_: Exception) {
                finish(ClearOutcome.PARTIAL)
            }
        } else {
            try {
                val tempWeb = WebView(context)
                try {
                    tempWeb.clearCache(true)
                } finally {
                    tempWeb.destroy()
                }
                WebStorage.getInstance().deleteAllData()
                WebViewDatabase.getInstance(context).apply {
                    clearHttpAuthUsernamePassword()
                    @Suppress("DEPRECATION")
                    clearFormData()
                }
                CookieManager.getInstance().removeAllCookies {
                    try {
                        if (destroyed) {
                            finish(ClearOutcome.PARTIAL)
                        } else {
                            disk.execute {
                                try {
                                    CookieManager.getInstance().flush()
                                } catch (_: Exception) {
                                }
                                finish(ClearOutcome.PARTIAL)
                            }
                        }
                    } catch (_: Exception) {
                        finish(ClearOutcome.PARTIAL)
                    }
                }
            } catch (_: Exception) {
                finish(ClearOutcome.PARTIAL)
            }
        }
        if (!finished.get()) mainHandler.postDelayed(watchdog, 15_000L)
    }

    /** WebViews must leave the view tree before destroy(), or the destroyed page can be retained. */
    fun destroy() {
        destroyed = true
        removeCallbacks(slowCheck)
        removeCallbacks(autoHideNotice)
        bar.animate().cancel()
        errorView.animate().cancel()
        ads.destroy()
        tabs.forEach { t -> removeCallbacks(t.redetect); t.proxies.clear(); t.web?.let { it.animate().cancel(); removeView(it); it.destroy() }; t.web = null }
        diskExecutor.shutdown()
    }

    private companion object {
        const val PAUSE_MESSAGE = "zinc:pause"
        /** Heartbeat a frame sends while its media plays; carries no data and is not a report. */
        const val ALIVE_MESSAGE = "zinc:alive"
        const val KEY_TABS = "tabs"
        const val KEY_ACTIVE = "active"
        const val KEY_URL = "url"
        const val KEY_OPENER = "opener"
        const val KEY_HISTORY = "history"
        val NO_DETECTION = Detection(null, null, emptyList(), 0, null)
        /** Oldest background tab closes beyond this (each tab is a live WebView). */
        const val MAX_TABS = 12
        /** Pull distance that triggers a reload. */
        const val PULL_DP = 96
    }
}
