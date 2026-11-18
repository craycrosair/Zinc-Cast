package com.zinccast.app.ui.screens

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.FrameLayout
import android.widget.TextView
import androidx.core.widget.NestedScrollView
import com.zinccast.app.R
import com.zinccast.app.core.Input
import com.zinccast.app.core.InputIntent
import com.zinccast.app.model.Shortcut
import com.zinccast.app.model.SniffedVideo
import com.zinccast.app.model.Visit
import com.zinccast.app.ui.components.ShortcutsView
import com.zinccast.app.ui.components.SmartSearchView
import com.zinccast.app.ui.kit.Zui
import com.zinccast.app.ui.kit.Zui.margins
import com.zinccast.app.ui.kit.ZType
import org.json.JSONArray

/**
 * Browser (N1–N9, B1–B5, B7). Bottom address row with the cast button inside the field and the
 * page menu next to it — the Cast Dock's slot in Browser (never three stacked rows). An empty
 * Browser shows New Tab: the shared shortcuts and Recently visited. The WebView is created on
 * first use, so it never costs startup time.
 */
class BrowserScreen(context: Context) : FrameLayout(context) {

    var onSearch: ((InputIntent) -> Unit)? = null
    var onCastButton: ((List<SniffedVideo>) -> Unit)? = null
    var onPageMenu: (() -> Unit)? = null
    var onAddShortcut: (() -> Unit)? = null
    var onVisited: ((String, String) -> Unit)? = null
    var onFocusChanged: ((Boolean) -> Unit)? = null

    private var web: WebView? = null
    private val newTab = NestedScrollView(context)
    private val newTabColumn = Zui.vbox(context)
    private val shortcuts = ShortcutsView(context, columns = 4)
    private val recent = Zui.vbox(context)
    private val recentHeader: View
    private val emptyNote: TextView
    private val errorView = FrameLayout(context)
    val bar = Zui.vbox(context)
    val search = SmartSearchView(context, clipAbove = true)
    private val castButton: FrameLayout
    private val castIcon = Zui.icon(context, R.drawable.ic_zinc_tv, 20, R.color.zinc_text_icon)
    private val castBadge = Zui.text(context, ZType.MICRO, R.color.zinc_text_on_accent, "")
    private val videos = mutableListOf<SniffedVideo>()
    private var loading = false
    private var clearOnBlank = false
    private var pageFailed = false
    private var casting = false
    var desktopMode = false
        set(v) { field = v; web?.let { applyUserAgent(it); if (it.url != null) it.reload() } }

    val hasPage: Boolean get() = web?.url != null && web?.visibility == VISIBLE
    val currentUrl: String? get() = web?.url?.takeIf { hasPage }
    val currentTitle: String? get() = web?.title?.takeIf { hasPage }
    val isLoading get() = loading

    init {
        setBackgroundColor(context.getColor(R.color.zinc_surface_0))

        // ------------------------------------------------------------ New Tab
        newTabColumn.setPadding(Zui.dp(context, Zui.S5), Zui.dp(context, Zui.S5), Zui.dp(context, Zui.S5), Zui.dp(context, 24))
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
        addView(newTab, LayoutParams(-1, -1))

        // ------------------------------------------------------------ error (B5)
        errorView.visibility = GONE
        addView(errorView, LayoutParams(-1, -1))

        // ------------------------------------------------------------ bottom address row
        castButton = FrameLayout(context).apply {
            layoutParams = Zui.lp(Zui.dp(context, 44), Zui.dp(context, 44))
            addView(castIcon.apply { layoutParams = LayoutParams(Zui.dp(context, 20), Zui.dp(context, 20), Gravity.CENTER) })
            addView(castBadge.apply {
                background = Zui.rounded(context, context.getColor(R.color.zinc_brand_flame), 8f)
                gravity = Gravity.CENTER
                minWidth = Zui.dp(context, 16); minHeight = Zui.dp(context, 16)
                setPadding(Zui.dp(context, 4), 0, Zui.dp(context, 4), 0)
                layoutParams = LayoutParams(-2, -2, Gravity.TOP or Gravity.END).apply { topMargin = Zui.dp(context, 4); marginEnd = Zui.dp(context, 2) }
                visibility = GONE
            })
            Zui.pressable(this, 22f)
            setOnClickListener { onCastButton?.invoke(videos.toList()) }
        }
        search.trailing.addView(castButton)
        search.onSubmit = { onSearch?.invoke(it) }
        search.onFocusChanged = { onFocusChanged?.invoke(it) }
        bar.apply {
            setBackgroundColor(context.getColor(R.color.zinc_surface_nav))
            setPadding(Zui.dp(context, Zui.S3), Zui.dp(context, 8), Zui.dp(context, Zui.S3), Zui.dp(context, 8))
            val row = Zui.hbox(context)
            row.addView(search, Zui.lp(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            row.addView(Zui.iconButton(context, R.drawable.ic_zinc_more, "Page menu") { onPageMenu?.invoke() })
            addView(row)
        }
        addView(bar, LayoutParams(-1, -2, Gravity.BOTTOM))
        updateCastButton()
    }

    fun setBottomInset(px: Int) {
        // the bar sits above the system inset; content ends above the bar
        (bar.layoutParams as LayoutParams).bottomMargin = px
        bar.requestLayout()
        bar.post {
            val h = bar.height + px
            newTabColumn.setPadding(newTabColumn.paddingLeft, newTabColumn.paddingTop, newTabColumn.paddingRight, h + Zui.dp(context, 96))
            web?.let { (it.layoutParams as LayoutParams).bottomMargin = h; it.requestLayout() }
            (errorView.layoutParams as LayoutParams).bottomMargin = h
        }
    }

    fun bindNewTab(items: List<Shortcut>, history: List<Visit>) {
        shortcuts.bind(items)
        emptyNote.visibility = if (items.isEmpty()) VISIBLE else GONE
        recent.removeAllViews()
        recentHeader.visibility = if (history.isEmpty()) GONE else VISIBLE
        history.take(12).forEach { v ->
            recent.addView(Zui.listRow(context, null, v.title, Zui.displayHost(v.url)) { load(v.url) }.apply {
                background = null; setPadding(0, paddingTop, 0, paddingBottom)
            })
        }
    }

    private var tvName: String? = null
    fun setCasting(active: Boolean, tv: String?) { casting = active; tvName = tv; updateCastButton() }

    private fun updateCastButton() {
        val n = videos.size
        castBadge.text = n.toString()
        castBadge.visibility = if (n > 0) VISIBLE else GONE
        castIcon.setColorFilter(context.getColor(if (casting || n > 0 || tvName != null) R.color.zinc_accent else R.color.zinc_text_icon))
        castButton.contentDescription = when {
            casting -> "Cast. ${tvName ?: "TV"}, playing. Open cast controls"
            n > 0 -> "Cast. $n video${if (n > 1) "s" else ""} on this page"
            tvName != null -> "Cast. $tvName, connected"
            else -> "Cast. Choose a TV"
        }
    }

    // ================================================================ WebView

    @SuppressLint("SetJavaScriptEnabled")
    private fun ensureWeb(): WebView = web ?: WebView(context).also { w ->
        w.setBackgroundColor(context.getColor(R.color.zinc_surface_0))
        w.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            mediaPlaybackRequiresUserGesture = true
            useWideViewPort = true
            loadWithOverviewMode = true
            cacheMode = WebSettings.LOAD_DEFAULT
            allowFileAccess = false
            allowContentAccess = false
            setSupportMultipleWindows(false)
        }
        applyUserAgent(w)
        w.webChromeClient = object : WebChromeClient() {
            override fun onProgressChanged(view: WebView, p: Int) {
                search.loadLine.progress = p
                search.loadLine.visibility = if (p in 1..99) VISIBLE else GONE
            }
        }
        w.webViewClient = object : WebViewClient() {
            override fun onPageStarted(view: WebView, url: String, favicon: Bitmap?) {
                if (url.startsWith("about:")) return
                loading = true
                pageFailed = false
                if (videos.isNotEmpty()) { videos.clear(); updateCastButton() }
                showAddress(url)
                errorView.visibility = GONE
            }

            override fun onPageFinished(view: WebView, url: String) {
                if (url.startsWith("about:")) {
                    if (clearOnBlank) { view.clearHistory(); clearOnBlank = false } // New tab: no way back to the old page
                    return
                }
                loading = false
                search.loadLine.visibility = GONE
                showAddress(url)
                if (!pageFailed) onVisited?.invoke(view.title ?: url, url) // never record error pages
                collectPageVideos(view)
            }

            override fun onReceivedError(view: WebView, request: WebResourceRequest, error: WebResourceError) {
                if (!request.isForMainFrame) return
                pageFailed = true
                loading = false
                showError(request.url.toString(), error.description?.toString())
            }

            override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse? {
                val u = request.url.toString()
                // HLS/DASH segments (.ts/.m4s) are parts of a stream, not videos to offer.
                if (Input.isMediaUrl(u) && !Input.isSegment(u)) post { addVideo(u) } // background thread → main
                return null
            }

            override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
                val scheme = request.url.scheme ?: return true
                return scheme != "http" && scheme != "https" // no intent://, file:// or custom schemes
            }
        }
        val h = bar.height + (bar.layoutParams as LayoutParams).bottomMargin
        addView(w, 1, LayoutParams(-1, -1).apply { bottomMargin = h })
        web = w
    }

    private fun applyUserAgent(w: WebView) {
        w.settings.userAgentString = if (desktopMode)
            WebSettings.getDefaultUserAgent(context).replace("Mobile", "").replace(Regex("Android [^;)]*;?"), "X11; Linux x86_64;")
        else null
    }

    private fun showAddress(url: String) {
        search.currentFull = url
        search.idleDisplay = Zui.displayHost(url)
        search.setLeadIcon(if (url.startsWith("https")) R.drawable.ic_zinc_lock else R.drawable.ic_zinc_globe,
            if (url.startsWith("https")) R.color.zinc_text_icon else R.color.zinc_status_warning)
    }

    /** <video>/<source> elements after load. JSON round trip: no hand-rolled unescaping. */
    private fun collectPageVideos(view: WebView) {
        val js = "(function(){var o=[];document.querySelectorAll('video,video source,audio,audio source').forEach(function(v){" +
            "var s=v.currentSrc||v.src;if(s&&s.indexOf('blob:')!==0&&s.indexOf('data:')!==0)o.push(s)});return o;})()"
        view.evaluateJavascript(js) { result ->
            runCatching { JSONArray(result) }.getOrNull()?.let { a -> for (i in 0 until a.length()) addVideo(a.getString(i)) }
        }
    }

    private fun addVideo(url: String) {
        if (!Input.isValidHttpUrl(url) || videos.any { it.url == url }) return
        videos += SniffedVideo(url, Input.mediaTitle(url), Input.mediaKind(url))
        updateCastButton()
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
        val w = ensureWeb()
        newTab.visibility = GONE
        w.visibility = VISIBLE
        showAddress(url)
        w.loadUrl(url)
    }

    fun showNewTab() {
        web?.let { clearOnBlank = true; it.stopLoading(); it.loadUrl("about:blank"); it.visibility = GONE }
        videos.clear(); updateCastButton()
        errorView.visibility = GONE
        newTab.visibility = VISIBLE
        search.currentFull = null
        search.idleDisplay = null
        search.edit.setText("")
        search.setLeadIcon(R.drawable.ic_zinc_search)
    }

    private fun showError(url: String, detail: String?) {
        errorView.removeAllViews()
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
        val offline = detail?.contains("INTERNET_DISCONNECTED") == true || detail?.contains("NAME_NOT_RESOLVED") == true
        errorView.addView(Zui.emptyState(
            context, if (offline) R.drawable.ic_zinc_wifioff else R.drawable.ic_zinc_alert,
            if (offline) "You're offline" else "This page can't load",
            if (offline) "Zinc Cast can't reach ${Zui.displayHost(url)}. Check your Wi-Fi or mobile data."
            else "${Zui.displayHost(url)} didn't respond${detail?.let { " ($it)" } ?: ""}.",
            "Try again", R.drawable.ic_zinc_refresh, R.color.zinc_status_warning,
        ) { errorView.visibility = GONE; web?.reload() }, LayoutParams(-1, -2, Gravity.CENTER))
        errorView.setBackgroundColor(context.getColor(R.color.zinc_surface_0))
        errorView.visibility = VISIBLE
    }

    fun canGoBack() = web?.canGoBack() == true && hasPage
    fun canGoForward() = web?.canGoForward() == true
    fun goBack() = web?.goBack()
    fun goForward() = web?.goForward()
    fun reload() = web?.reload()
    fun stopLoading() { web?.stopLoading(); loading = false; search.loadLine.visibility = GONE }

    fun onHostPause() { web?.onPause() }
    fun onHostResume() { if (visibility == VISIBLE) web?.onResume() }
    override fun onVisibilityChanged(changedView: View, visibility: Int) {
        super.onVisibilityChanged(changedView, visibility)
        if (changedView === this) { if (visibility == VISIBLE) web?.onResume() else web?.onPause() }
    }

    fun clearBrowsingData() {
        web?.clearHistory(); web?.clearCache(true); web?.clearFormData()
        android.webkit.CookieManager.getInstance().removeAllCookies(null)
        android.webkit.WebStorage.getInstance().deleteAllData()
    }

    fun destroy() { web?.destroy(); web = null }
}
