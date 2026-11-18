package com.zinccast.app

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.os.Build
import android.os.Bundle
import android.util.Log
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.LinearLayout
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.google.android.material.snackbar.Snackbar
import com.zinccast.app.core.ErrorText
import com.zinccast.app.core.Input
import com.zinccast.app.core.InputIntent
import com.zinccast.app.core.M3u
import com.zinccast.app.core.PhonePlayback
import com.zinccast.app.core.PlaylistFetcher
import com.zinccast.app.core.events
import com.zinccast.app.media.LocalCastService
import com.zinccast.app.media.MediaNotificationManager
import com.zinccast.app.model.CastRecord
import com.zinccast.app.model.Playlist
import com.zinccast.app.ui.components.BootLoaderView
import com.zinccast.app.ui.components.CastDockView
import com.zinccast.app.ui.components.DockState
import com.zinccast.app.ui.components.Featured
import com.zinccast.app.ui.kit.SheetCoordinator
import com.zinccast.app.ui.kit.Zui
import com.zinccast.app.ui.kit.ZType
import com.zinccast.app.ui.navigation.GoToSheet
import com.zinccast.app.ui.navigation.NavRailView
import com.zinccast.app.ui.navigation.NavigationManager
import com.zinccast.app.ui.navigation.QuarterDonutNavView
import com.zinccast.app.ui.navigation.Screen
import com.zinccast.app.ui.screens.BrowserScreen
import com.zinccast.app.ui.screens.HomeScreen
import com.zinccast.app.ui.screens.LibraryScreen
import com.zinccast.app.ui.screens.LiveScreen
import com.zinccast.app.ui.screens.SettingsScreen
import com.zinccast.app.ui.sheets.AddShortcutSheet
import com.zinccast.app.ui.sheets.ChannelSheet
import com.zinccast.app.ui.sheets.DeviceSheet
import com.zinccast.app.ui.sheets.EditShortcutsSheet
import com.zinccast.app.ui.sheets.LocalVideoSheet
import com.zinccast.app.ui.sheets.MediaLinkSheet
import com.zinccast.app.ui.sheets.PageMenuSheet
import com.zinccast.app.ui.sheets.PlaylistMenuSheet
import com.zinccast.app.ui.sheets.RemoteModel
import com.zinccast.app.ui.sheets.RemoteSheet
import com.zinccast.app.ui.sheets.VideosSheet
import com.zinccast.core.EngineEvent
import com.zinccast.core.MediaSupport
import com.zinccast.core.Operation
import com.zinccast.core.PlaybackState
import com.zinccast.core.Renderer
import com.zinccast.core.ZincEngine
import com.zinccast.core.ZincException
import com.zinccast.core.errorCode
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Zinc Cast's single activity. Owns layout, insets, the startup hand-off and the casting flows.
 * Every visible casting state is derived from the engine ([render]); nothing is simulated.
 */
class MainActivity : AppCompatActivity() {

    private val app get() = zinc
    private val engine: ZincEngine get() = app.engine
    private var ready = false

    // ---------------------------------------------------------------- views
    private lateinit var root: FrameLayout
    private lateinit var content: FrameLayout
    private lateinit var home: HomeScreen
    private lateinit var browser: BrowserScreen
    private lateinit var library: LibraryScreen
    private lateinit var live: LiveScreen
    private lateinit var settings: SettingsScreen
    private lateinit var rail: NavRailView
    private lateinit var stack: FrameLayout
    private lateinit var dock: CastDockView
    private lateinit var banner: LinearLayout
    private lateinit var bannerText: android.widget.TextView
    private lateinit var nav: QuarterDonutNavView
    private lateinit var boot: BootLoaderView
    private lateinit var navigation: NavigationManager
    private var notifications: MediaNotificationManager? = null

    // ---------------------------------------------------------------- state
    private var deviceSheet: DeviceSheet? = null
    private var remoteSheet: RemoteSheet? = null
    private var scanJob: Job? = null
    private var castJob: Job? = null
    private var connectingTv: String? = null
    private var pendingCast: Triple<String, String, Long>? = null
    private var lost = false
    private var stalled = false
    private var wifi = true
    private var imeVisible = false
    private var insetTop = 0
    private var insetBottom = 0
    private var insetStart = 0
    private var lastSavedAt = 0L
    private val storesListener: () -> Unit = { bindData() }
    private var lastPlaylist: Any? = Unit
    private var selectJob: Job? = null
    private var userCancelledAt = 0L
    private var resumePending = false
    /** The file currently shared from this phone: served URL (one-time token) → stable content:// URI. */
    private var localShare: Pair<String, String>? = null

    /** Engine URLs for phone files are revocable; history, Undo and resume use the content:// URI. */
    private fun stableUrl(url: String?): String? =
        if (url != null && localShare?.first == url) localShare!!.second else url
    private var railStart = 0

    private val askVideos = registerForActivityResult(ActivityResultContracts.RequestPermission()) { library.refresh(force = true) }
    private val askNotifications = registerForActivityResult(ActivityResultContracts.RequestPermission()) { }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        WindowCompat.setDecorFitsSystemWindows(window, false)
        window.statusBarColor = 0
        window.navigationBarColor = getColor(R.color.zinc_surface_0)
        buildLayout()
        setContentView(root)
        applyInsets()
        wireScreens()
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                if (boot.visibility == View.VISIBLE) { finish(); return }
                if (!navigation.handleBack()) { isEnabled = false; onBackPressedDispatcher.onBackPressed(); isEnabled = true }
            }
        })
        SheetCoordinator.onSheetOpening = { nav.cancelGesture(); nav.close(announce = false) }

        if (app.isEngineReady) {
            boot.skip() // warm start: never mount the loader
            onReady()
            afterLoader()
        } else {
            startBoot()
        }
    }

    // ================================================================ startup

    private fun startBoot() {
        boot.start(finished = { afterLoader() }, retry = { startBoot() })
        lifecycleScope.launch {
            try {
                app.boot().await()
                onReady() // bind real data before the outro, so Home fades in complete
                boot.notifyBootSuccess()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                Log.e(TAG, "boot failed", e)
                boot.notifyBootFailed("Zinc Cast couldn't start. Your library is safe.")
            }
        }
    }

    /** After the loader has gone: one-time coachmark, and the accessibility hand-off. */
    private fun afterLoader() {
        if (!ready) return
        if (!app.prefs.coachmarkDone && !isRailMode()) nav.showCoachmark { app.prefs.coachmarkDone = true }
        root.announceForAccessibility("Zinc Cast, Home")
    }

    private fun onReady() {
        if (ready) return
        ready = true
        notifications = MediaNotificationManager(
            this,
            onPlayAction = { control { engine.play() } },
            onPauseAction = { control { engine.pause() } },
            onStopAction = { stopWithUndo() },
            onSeekAction = { pos -> control { engine.seek(pos.toULong()) } },
        )
        settings.showEngineVersion(com.zinccast.core.coreVersion())
        nav.leftHanded = app.prefs.leftHanded
        nav.listMode = app.prefs.listNavigation
        app.stores.addListener(storesListener)
        bindData()
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                render()
                engine.events().collect { handle(it) }
            }
        }
        startDiscovery() // unawaited, after the critical path (boot-loader contract)
    }

    // ================================================================ layout

    private fun isRailMode(): Boolean {
        val c = resources.configuration
        return c.screenHeightDp < 600 || c.screenWidthDp >= 600
    }

    private fun buildLayout() {
        root = FrameLayout(this).apply { setBackgroundColor(getColor(R.color.zinc_surface_0)) }
        content = FrameLayout(this)
        home = HomeScreen(this); browser = BrowserScreen(this); library = LibraryScreen(this)
        live = LiveScreen(this); settings = SettingsScreen(this)
        listOf(home, browser, library, live, settings).forEach { content.addView(it, FrameLayout.LayoutParams(-1, -1)) }
        root.addView(content, FrameLayout.LayoutParams(-1, -1))

        rail = NavRailView(this)
        root.addView(rail, FrameLayout.LayoutParams(Zui.dp(this, 96), -1, Gravity.START))

        stack = FrameLayout(this).apply { clipToPadding = false; clipChildren = false }
        dock = CastDockView(this)
        stack.addView(dock, FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM))
        root.addView(stack, FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM))

        bannerText = Zui.text(this, ZType.BODY, R.color.zinc_text_primary)
        banner = Zui.hbox(this).apply {
            background = Zui.surface(this@MainActivity, R.color.zinc_surface_raised, Zui.R_LG, R.color.zinc_line_field)
            setPadding(Zui.dp(context, 14), Zui.dp(context, 10), Zui.dp(context, 14), Zui.dp(context, 10))
            addView(Zui.icon(context, R.drawable.ic_zinc_wifioff, 18, R.color.zinc_status_warning).apply {
                (layoutParams as LinearLayout.LayoutParams).marginEnd = Zui.dp(context, 10)
            })
            addView(bannerText, Zui.lp(0, -2, 1f))
            accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
            visibility = View.GONE
            elevation = Zui.dpf(context, 6f)
        }
        root.addView(banner, FrameLayout.LayoutParams(-1, -2, Gravity.TOP).apply {
            setMargins(Zui.dp(this@MainActivity, 12), 0, Zui.dp(this@MainActivity, 12), 0)
        })

        nav = QuarterDonutNavView(this)
        root.addView(nav, FrameLayout.LayoutParams(-1, -1))
        boot = BootLoaderView(this)
        root.addView(boot, FrameLayout.LayoutParams(-1, -1))

        navigation = NavigationManager(
            mapOf(Screen.HOME to home, Screen.BROWSER to browser, Screen.LIBRARY to library, Screen.LIVE to live, Screen.SETTINGS to settings),
            nav, rail, { browser.canGoBack() }, { browser.goBack() }, ::onScreenChanged,
        )
        applyMode()
        root.viewTreeObserver.addOnGlobalLayoutListener { updateAnchor() }
    }

    private fun applyMode() {
        val railMode = isRailMode()
        rail.visibility = if (railMode) View.VISIBLE else View.GONE
        nav.visibility = if (railMode) View.GONE else View.VISIBLE
        if (railMode) { nav.cancelGesture(); nav.close(announce = false); nav.dismissCoach() }
        val start = if (railMode) Zui.dp(this, 96) else 0
        railStart = start
        (stack.layoutParams as FrameLayout.LayoutParams).marginStart = start
        ViewCompat.requestApplyInsets(root)
        // Landscape: the chip moves to the bottom trailing corner.
        (dock.layoutParams as FrameLayout.LayoutParams).apply {
            width = if (railMode) Zui.dp(this@MainActivity, 420).coerceAtMost(resources.displayMetrics.widthPixels - start) else -1
            gravity = if (railMode) Gravity.BOTTOM or Gravity.END else Gravity.BOTTOM
        }
        dock.setTrailing(railMode)
        dock.requestLayout()
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        applyMode()
    }

    private fun applyInsets() {
        ViewCompat.setOnApplyWindowInsetsListener(root) { _, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout())
            val ime = insets.getInsets(WindowInsetsCompat.Type.ime())
            insetTop = bars.top; insetStart = bars.left
            imeVisible = insets.isVisible(WindowInsetsCompat.Type.ime())
            insetBottom = if (imeVisible) ime.bottom else bars.bottom
            content.setPadding(railStart + (if (railStart > 0) 0 else bars.left), insetTop, bars.right, 0)
            rail.setPadding(bars.left, insetTop + Zui.dp(this, 16), 0, bars.bottom)
            stack.setPadding(Zui.dp(this, Zui.S3), 0, Zui.dp(this, Zui.S3) + bars.right, bars.bottom + Zui.dp(this, Zui.S3))
            (banner.layoutParams as FrameLayout.LayoutParams).topMargin = insetTop + Zui.dp(this, 8)
            browser.setBottomInset(insetBottom)
            updateChrome()
            insets
        }
    }

    /** Dock visibility per screen + keyboard (keyboard hides Dock and trigger, spec). */
    private fun updateChrome() {
        val s = navigation.current
        val dockOn = !imeVisible && s != Screen.BROWSER && s != Screen.SETTINGS
        stack.visibility = if (dockOn) View.VISIBLE else View.GONE
        nav.setTriggerVisible(!imeVisible && s != Screen.SETTINGS && !isRailMode())
        stack.post { updateAnchor(); updateScreenInsets() }
    }

    private fun updateScreenInsets() {
        // Content scrolls clear of the Dock and of the corner trigger above it (12 gap + trigger + 12).
        val triggerZone = if (isRailMode()) 0 else Zui.dp(this, 80)
        val stackH = (if (stack.visibility == View.VISIBLE) stack.height else insetBottom) + triggerZone
        home.setBottomInset(stackH)
        library.setBottomInset(stackH)
        live.setBottomInset(stackH)
    }

    /** Trigger centre = top of the topmost bottom control − 40 (12 gap + 28 radius). */
    private fun updateAnchor() {
        if (!::nav.isInitialized) return
        val top: Float = when {
            navigation.current == Screen.BROWSER -> yInRoot(browser.bar)
            stack.visibility == View.VISIBLE -> yInRoot(stack) + dock.visibleTopInParent()
            else -> (root.height - insetBottom).toFloat()
        }
        nav.setAnchorTop(top)
    }

    // ================================================================ wiring

    private val locA = IntArray(2)
    private val locB = IntArray(2)
    private fun yInRoot(v: View): Float {
        v.getLocationInWindow(locA); root.getLocationInWindow(locB)
        return (locA[1] - locB[1]).toFloat()
    }

    private fun wireScreens() {
        nav.onOpenList = { GoToSheet(this, nav.current) { d -> navigation.navigateTo(Screen.entries.first { it.destination == d }) }.show() }
        nav.onFirstUse = { app.prefs.coachmarkDone = true }

        home.onOpenSettings = { navigation.navigateTo(Screen.SETTINGS) }
        home.onSearch = ::handleInput
        home.onOpenUrl = { openInBrowser(it) }
        home.onAddShortcut = { AddShortcutSheet(this, null, null) { app.stores.addShortcut(it) }.show() }
        home.onEditShortcuts = { editShortcuts() }
        home.onResumeOnTv = { r -> castMedia(r.url, r.title, r.positionMs) }
        home.onFeaturedVisibilityChanged = { render() }
        home.featured.onOpenRemote = { openRemote() }
        home.featured.onTogglePlay = { togglePlay() }
        home.featured.onReconnect = { reconnect() }
        home.featured.onStop = { stopWithUndo() }
        home.featured.onResumeOnTv = { r -> castMedia(r.url, r.title, r.positionMs) }
        home.featured.onPlayOnPhone = { r -> playOnPhone(r.url, r.title) }

        browser.onSearch = ::handleInput
        browser.onAddShortcut = { AddShortcutSheet(this, null, null) { app.stores.addShortcut(it) }.show() }
        browser.onVisited = { title, url -> app.stores.recordVisit(title, url) }
        browser.desktopMode = app.prefs.desktopSite
        browser.onCastButton = { videos ->
            when {
                ready && isCasting() -> openRemote()
                videos.isNotEmpty() -> VideosSheet(this, videos, selectedName(), { castMedia(it.url, it.label) }, { playOnPhone(it.url, it.label) }).show()
                browser.hasPage -> snack("No video found on this page yet. Start the video, then tap Cast again.")
                else -> openDevices()
            }
        }
        browser.onPageMenu = {
            PageMenuSheet(this, browser.currentTitle ?: "New tab", browser.currentUrl, browser.canGoBack(), browser.canGoForward(),
                browser.isLoading, app.prefs.desktopSite,
                onBack = { browser.goBack() }, onForward = { browser.goForward() },
                onReload = { if (browser.isLoading) browser.stopLoading() else browser.reload() },
                onNewTab = { browser.showNewTab() },
                onAddShortcut = { AddShortcutSheet(this, browser.currentTitle, browser.currentUrl) { app.stores.addShortcut(it) }.show() },
                onShare = { browser.currentUrl?.let { u -> startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, u), "Share link")) } },
                onDesktop = { on -> app.prefs.desktopSite = on; browser.desktopMode = on },
            ).show()
        }

        library.onRequestPermission = {
            val perm = com.zinccast.app.core.LocalMedia.permission
            val sp = getSharedPreferences("zinc_prefs", MODE_PRIVATE)
            if (sp.getBoolean("asked_videos", false) && !shouldShowRequestPermissionRationale(perm)) {
                // The system won't ask again after a denial; the only path left is app settings.
                startActivity(Intent(android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                    android.net.Uri.fromParts("package", packageName, null)))
                snack("Turn on Photos and videos access for Zinc Cast, then come back.")
            } else {
                sp.edit().putBoolean("asked_videos", true).apply()
                askVideos.launch(perm)
            }
        }
        library.onVideo = { v ->
            LocalVideoSheet(this, v, selectedName(), onCast = { castMedia(v.uri, v.title) },
                onPhone = { playOnPhone(v.uri, v.title, v.mime) }).show()
        }

        live.onImport = ::importPlaylist
        live.onToggleFavorite = { app.stores.toggleFavorite(it) }
        live.onChannel = { c ->
            ChannelSheet(this, c, selectedName(), { castMedia(c.url, c.name) }, { playOnPhone(c.url, c.name) }, { app.stores.toggleFavorite(c) }).show()
        }
        live.onMenu = {
            app.stores.playlist?.let { p ->
                PlaylistMenuSheet(this, p.sourceUrl, p.channels.size, { importPlaylist(p.sourceUrl) },
                    { live.showOnboarding(p.sourceUrl) }, { app.stores.savePlaylist(null); snack("Playlist removed") }).show()
            }
        }

        settings.onClose = { navigation.navigateTo(Screen.HOME) }
        settings.onNavigationSettingsChanged = {
            nav.leftHanded = app.prefs.leftHanded; nav.listMode = app.prefs.listNavigation
        }
        settings.onClearBrowsingData = {
            app.stores.clearBrowsingData(); browser.clearBrowsingData(); snack("Browsing data cleared")
        }

        dock.onChipClick = { if (ready && (isCasting() || lost)) openRemote() else openDevices() }
        dock.onCancelConnecting = {
            // Stops waiting for the TV. A cast the TV already accepted is stopped too.
            val wasCasting = castJob?.isActive == true
            castJob?.cancel(); selectJob?.cancel(); pendingCast = null
            connectingTv = null; userCancelledAt = System.currentTimeMillis()
            if (wasCasting) lifecycleScope.launch { runCatching { engine.stop() } }
            render()
        }
        dock.onOpenRemote = { openRemote() }
        dock.onTogglePlay = { togglePlay() }
        dock.onStop = { stopWithUndo() }
    }

    private fun onScreenChanged(s: Screen) {
        updateChrome()
        if (s == Screen.LIBRARY) library.refresh()
        if (ready) render()
    }

    private fun bindData() {
        val st = app.stores
        home.bindShortcuts(st.shortcuts)
        browser.bindNewTab(st.shortcuts, st.history)
        if (st.playlist !== lastPlaylist) { lastPlaylist = st.playlist; live.bind(st.playlist) }
        if (ready) render()
    }

    private fun editShortcuts() = EditShortcutsSheet(this, app.stores.shortcuts, { app.stores.removeShortcut(it) }) {
        AddShortcutSheet(this, null, null) { app.stores.addShortcut(it) }.show()
    }.show()

    private fun openInBrowser(url: String) {
        navigation.navigateTo(Screen.BROWSER)
        browser.open(url)
    }

    private fun handleInput(i: InputIntent) {
        when (i) {
            is InputIntent.OpenPage -> openInBrowser(i.url)
            is InputIntent.Search -> openInBrowser(i.url)
            is InputIntent.Media -> MediaLinkSheet(this, i.url, selectedName(),
                onCast = { castMedia(i.url, Input.mediaTitle(i.url)) },
                onPhone = { playOnPhone(i.url, Input.mediaTitle(i.url)) },
                onOpenInBrowser = { openInBrowser(i.url) }).show()
        }
    }

    // ================================================================ state → UI

    private fun engineSelected(): Renderer? = if (ready) engine.selectedRenderer() else null
    private fun selectedName(): String? = engineSelected()?.name
    private fun isCasting(): Boolean {
        val st = engine.playbackStatus()
        return st.state == PlaybackState.PLAYING || st.state == PlaybackState.PAUSED || st.state == PlaybackState.LOADING
    }

    private fun isLostStatus(st: com.zinccast.core.PlaybackStatus) =
        st.state == PlaybackState.UNKNOWN && st.lastError != null && st.mediaUrl != null

    private fun render() {
        if (!ready) return
        val sel = engine.selectedRenderer()
        val st = engine.playbackStatus()
        if (isLostStatus(st) && sel != null) lost = true
        val activeHere = sel != null && (st.rendererId == null || st.rendererId == sel.id)
        val casting = activeHere && (st.state == PlaybackState.PLAYING || st.state == PlaybackState.PAUSED || st.state == PlaybackState.LOADING)
        val title = st.mediaTitle ?: st.mediaUrl?.let { Input.mediaTitle(it) } ?: "Video"
        val dur = st.durationMs?.toLong()
        val progress = if (dur != null && dur > 0) st.positionMs.toFloat() / dur else null
        val buffering = st.state == PlaybackState.LOADING

        val dockState = when {
            connectingTv != null -> DockState.Connecting(connectingTv!!)
            lost && sel != null -> DockState.Lost(sel.name)
            casting -> DockState.Casting(title, sel!!.name, st.state == PlaybackState.PLAYING, buffering, progress,
                asChip = navigation.current == Screen.HOME && home.isFeaturedVisible)
            sel != null -> DockState.Connected(sel.name)
            scanJob?.isActive == true -> DockState.Looking
            else -> DockState.NoTv
        }
        dock.render(dockState)
        home.featured.render(when {
            lost && sel != null && st.mediaUrl != null -> Featured.Lost(title, sel.name)
            casting -> Featured.Casting(title, sel!!.name, st.positionMs.toLong(), dur, st.state == PlaybackState.PLAYING, buffering)
            else -> app.stores.resumeCandidate()?.let { Featured.Resume(it) } ?: Featured.Welcome
        })
        val featuredUrl = (home.featured.state as? Featured.Resume)?.record?.url ?: stableUrl(st.mediaUrl)
        library.setCasting(if (casting) stableUrl(st.mediaUrl) else null, sel?.name)
        home.bindHistory(app.stores.casts.filter { it.isUnfinished }, featuredUrl)
        browser.setCasting(casting, sel?.name)
        remoteSheet?.takeIf { it.isShowing }?.bind(RemoteModel(sel?.name ?: "TV", st, stalled, lost, isLocal(st.mediaUrl)))
        notifications?.updatePlayback(sel, st)
        stack.post { updateAnchor() }
    }

    private fun handle(e: EngineEvent) {
        when (e) {
            is EngineEvent.RendererDiscovered, is EngineEvent.RendererUpdated, is EngineEvent.RendererLost -> {
                if (e is EngineEvent.RendererLost && e.renderer.id == engineSelected()?.id && isCasting()) lost = true
                updateDeviceSheet(); render()
            }
            is EngineEvent.RendererSelected -> render()
            is EngineEvent.PlaybackStateChanged -> {
                // The engine publishes Unknown + last_error after repeated poll failures: that is "lost".
                when (e.status.state) {
                    PlaybackState.UNKNOWN -> if (isLostStatus(e.status)) lost = true
                    PlaybackState.PLAYING, PlaybackState.PAUSED, PlaybackState.LOADING, PlaybackState.STOPPED -> lost = false
                    else -> Unit
                }
                if (e.status.state == PlaybackState.PLAYING) stalled = false
                saveProgress(force = e.status.state != PlaybackState.PLAYING)
                render()
            }
            is EngineEvent.PositionUpdated -> {
                lost = false
                val dur = e.durationMs?.toLong()
                dock.updateProgress(dur?.takeIf { it > 0 }?.let { e.positionMs.toFloat() / it })
                home.featured.updatePosition(e.positionMs.toLong(), dur)
                remoteSheet?.takeIf { it.isShowing }?.bind(engine.playbackStatus().let { RemoteModel(selectedName() ?: "TV", it, stalled, lost, isLocal(it.mediaUrl)) })
                saveProgress(force = false)
            }
            is EngineEvent.PlaybackStalled -> {
                stalled = true
                Snackbar.make(root, "${selectedName() ?: "The TV"} has been buffering for a while.", Snackbar.LENGTH_LONG)
                    .setAction("Options") { openRemote() }.setAnchorView(anchorForSnack()).show()
                render()
            }
            is EngineEvent.CastFailed -> {
                Log.w(TAG, "CastFailed event: ${e.error.code}: ${e.error.message}")
                val cancelledRecently = System.currentTimeMillis() - userCancelledAt < 30_000
                if (castJob?.isActive != true && !cancelledRecently) { // one message per failure; none after Cancel
                    connectingTv = null
                    snack(ErrorText.describe(e.error.code, ErrorText.Action.CAST, selectedName(), e.error.message))
                }
                render()
            }
            is EngineEvent.MediaSupportAdvisory -> if (e.support == MediaSupport.NOT_ADVERTISED) {
                snack("${selectedName() ?: "The TV"} doesn't list this format (${e.mime}). It may not play.")
            }
            is EngineEvent.NetworkChanged -> {
                wifi = e.available
                banner.visibility = if (e.available) View.GONE else View.VISIBLE
                bannerText.text = "Not connected to Wi-Fi. Casting is unavailable until you reconnect."
                if (e.available) startDiscovery()
                updateDeviceSheet()
            }
            is EngineEvent.OperationCompleted -> if (e.operation == Operation.REFRESH_STATUS && e.error != null && isCasting()) {
                val c = e.error!!.code
                if (c == "timeout" || c == "renderer_unavailable" || c == "network_unavailable") { lost = true; render() }
            }
            is EngineEvent.EventsDropped -> render()
            else -> Unit
        }
    }

    // ================================================================ discovery & selection

    private fun startDiscovery() {
        if (!ready || scanJob?.isActive == true) return
        scanJob = lifecycleScope.launch {
            MulticastLockManager.acquire(this@MainActivity)
            render(); updateDeviceSheet()
            try {
                engine.scan(SCAN_MS.toUInt())
            } catch (e: ZincException) {
                if (errorCode(e) == "network_unavailable") wifi = false
                Log.w(TAG, "scan: ${errorCode(e)}")
            } finally {
                MulticastLockManager.release()
                scanJob = null
                render(); updateDeviceSheet()
            }
        }
    }

    private fun openDevices() {
        if (!ready) return
        val sheet = deviceSheet?.takeIf { it.isShowing } ?: DeviceSheet(this, ::selectRenderer, { startDiscovery() }, ::addByAddress).also {
            it.afterDismiss = { pendingCast = null } // X, Back or outside tap: a later connect must not cast
            deviceSheet = it
        }
        sheet.show()
        updateDeviceSheet()
        startDiscovery()
    }

    private fun updateDeviceSheet() {
        if (!ready) return
        deviceSheet?.takeIf { it.isShowing }?.update(engine.renderers(), engineSelected()?.id, scanJob?.isActive == true, wifi)
    }

    private fun selectRenderer(r: Renderer) {
        deviceSheet?.setConnecting(r.id)
        connectingTv = r.name; render()
        selectJob?.cancel()
        selectJob = lifecycleScope.launch {
            try {
                val chosen = engine.selectRenderer(r.id)
                connectingTv = null; lost = false
                val pending = pendingCast
                pendingCast = null
                deviceSheet?.setConnecting(null)
                deviceSheet?.dismiss()
                render()
                pending?.let { (u, t, at) -> castMedia(u, t, at) } ?: snack("Connected to ${chosen.name}")
            } catch (e: CancellationException) {
                deviceSheet?.setConnecting(null)
                throw e
            } catch (e: ZincException) {
                connectingTv = null
                deviceSheet?.setFailed(r.id, ErrorText.describe(errorCode(e), ErrorText.Action.CONNECT, r.name))
                render()
            }
        }
    }

    private fun addByAddress(location: String) {
        lifecycleScope.launch {
            try {
                val r = engine.addRenderer(location)
                updateDeviceSheet(); selectRenderer(r)
            } catch (e: ZincException) {
                snack(ErrorText.describe(errorCode(e), ErrorText.Action.ADD, null))
            }
        }
    }

    // ================================================================ casting

    private fun castMedia(url: String, title: String, startAtMs: Long = 0) {
        if (!ready) return
        val sel = engine.selectedRenderer()
        if (sel == null) { pendingCast = Triple(url, title, startAtMs); openDevices(); return }
        val st = engine.playbackStatus()
        if (isCasting() && st.mediaUrl != null && stableUrl(st.mediaUrl) != url) {
            // ZC-UX-003: a second cast replaces the first only after an explicit confirmation.
            val current = st.mediaTitle ?: Input.mediaTitle(st.mediaUrl!!)
            Snackbar.make(root, "Replace “$current” on ${sel.name}?", 6000)
                .setAction("Cast") { executeCast(url, title, sel, startAtMs) }
                .setAnchorView(anchorForSnack()).show()
            return
        }
        executeCast(url, title, sel, startAtMs)
    }

    private fun executeCast(url: String, title: String, r: Renderer, startAtMs: Long) {
        castJob?.cancel()
        connectingTv = r.name; stalled = false; lost = false
        render()
        askForNotificationsOnce()
        castJob = lifecycleScope.launch {
            try {
                val target = if (url.startsWith("content://")) shareFromPhone(url, title) else {
                    if (engine.isSharing()) { engine.stopSharing(); localShare = null; LocalCastService.stop(this@MainActivity) }
                    url
                }
                engine.cast(target, title)
                if (url.startsWith("content://")) LocalCastService.start(this@MainActivity)
                connectingTv = null
                app.stores.recordCast(CastRecord(url, title, startAtMs, null, System.currentTimeMillis(), r.name))
                render()
                if (startAtMs > 5_000) { resumePending = true; resumeAt(startAtMs) }
            } catch (e: CancellationException) {
                connectingTv = null; render()
                throw e
            } catch (e: java.io.IOException) {
                connectingTv = null; render()
                snack("This video can't be opened. It may have been moved or deleted.")
            } catch (e: SecurityException) {
                connectingTv = null; render()
                snack("Zinc Cast no longer has access to this video.")
            } catch (e: ZincException) {
                connectingTv = null
                Log.w(TAG, "cast failed: ${errorCode(e)}: ${e.message}")
                snack(ErrorText.describe(errorCode(e), ErrorText.Action.CAST, r.name, e.message))
                render()
            }
        }
    }

    private fun isLocal(url: String?) = url != null && localShare?.first == url

    /**
     * Opens a phone file and shares it with the selected TV through the engine's local media
     * server. The descriptor's ownership moves to the engine (it closes it when the share ends).
     */
    private suspend fun shareFromPhone(contentUri: String, title: String): String {
        val uri = android.net.Uri.parse(contentUri)
        val (fd, mime) = withContext(Dispatchers.IO) {
            val pfd = contentResolver.openFileDescriptor(uri, "r")
                ?: throw ZincException.UnsupportedMedia("This video can't be opened.")
            pfd.detachFd() to contentResolver.getType(uri)
        }
        val served = engine.shareLocalMedia(fd, mime, title)
        localShare = served to contentUri
        return served
    }

    /** DLNA renderers reject Seek while TRANSITIONING; wait (≤ 10 s) for PLAYING, then seek. */
    private suspend fun resumeAt(ms: Long) {
        val playing = withTimeoutOrNull(10_000) {
            while (engine.playbackStatus().state != PlaybackState.PLAYING) delay(300)
            true
        }
        try {
            if (playing == true) engine.seek(ms.toULong())
            else snack("${selectedName() ?: "The TV"} started from the beginning. It wasn't ready to jump to ${Zui.formatTime(ms)}.")
        } catch (e: ZincException) {
            snack("${selectedName() ?: "The TV"} couldn't jump to ${Zui.formatTime(ms)}. It's playing from the beginning.")
        } finally {
            resumePending = false
        }
    }

    private fun saveProgress(force: Boolean) {
        val now = System.currentTimeMillis()
        if (resumePending) return // don't overwrite the resume point before the seek lands
        if (!force && now - lastSavedAt < 15_000) return
        val st = engine.playbackStatus()
        val url = stableUrl(st.mediaUrl) ?: return
        if (st.positionMs.toLong() <= 0) return
        lastSavedAt = now
        app.stores.recordCast(CastRecord(url, st.mediaTitle ?: Input.mediaTitle(url), st.positionMs.toLong(),
            st.durationMs?.toLong(), now, selectedName()))
    }

    private fun togglePlay() {
        if (engine.playbackStatus().state == PlaybackState.PLAYING) control { engine.pause() } else control { engine.play() }
    }

    private fun stopWithUndo() {
        val st = engine.playbackStatus()
        val url = stableUrl(st.mediaUrl); val title = st.mediaTitle ?: url?.let { Input.mediaTitle(it) }; val pos = st.positionMs.toLong()
        saveProgress(force = true)
        control {
            engine.stop()
            if (localShare != null) { engine.stopSharing(); localShare = null; LocalCastService.stop(this) }
        }
        if (url != null && title != null) {
            // ZC-UX-009: 5-second undo
            Snackbar.make(root, "Stopped casting", 5000).setAction("Undo") { castMedia(url, title, pos) }
                .setAnchorView(anchorForSnack()).show()
        }
    }

    private fun reconnect() {
        val sel = engineSelected() ?: return openDevices()
        lifecycleScope.launch {
            try {
                engine.refreshStatus() // the session still exists; ask the TV again
                lost = false; render()
            } catch (e: CancellationException) {
                throw e
            } catch (e: ZincException) {
                // Not answering, or dropped from the network: search again so it can be chosen when back.
                snack(ErrorText.describe(errorCode(e), ErrorText.Action.CONNECT, sel.name))
                startDiscovery()
            }
        }
    }

    private fun control(block: suspend () -> Unit) {
        lifecycleScope.launch {
            try { block() } catch (e: CancellationException) { throw e } catch (e: ZincException) {
                snack(ErrorText.describe(errorCode(e), ErrorText.Action.CONTROL, selectedName()))
            }
        }
    }

    private fun openRemote() {
        if (!ready) return
        val sel = engine.selectedRenderer() ?: return openDevices()
        val sheet = RemoteSheet(this,
            onPlay = { control { engine.play() } }, onPause = { control { engine.pause() } },
            onSeek = { ms -> control { engine.seek(ms.toULong()) } },
            onVolume = { v -> control { engine.setVolume(v.toUByte()) } },
            onStopCasting = { stopWithUndo() }, onSwitchTv = { openDevices() }, onReconnect = { reconnect() },
            onPhone = { u, t -> control { engine.stop() }; playOnPhone(stableUrl(u) ?: u, t) },
            onReplay = {
                val st = engine.playbackStatus()
                st.mediaUrl?.let { executeCast(it, st.mediaTitle ?: Input.mediaTitle(it), sel, 0) }
            },
        )
        remoteSheet = sheet
        sheet.show()
        sheet.bind(engine.playbackStatus().let { RemoteModel(sel.name, it, stalled, lost, isLocal(it.mediaUrl)) })
        lifecycleScope.launch {
            val v = try { engine.volume().toInt() } catch (e: CancellationException) { throw e } catch (_: ZincException) { null }
            if (sheet.isShowing) sheet.setVolume(v)
        }
    }

    private fun playOnPhone(url: String, title: String?, mime: String? = null) {
        if (!PhonePlayback.play(this, url, title, mime)) snack("No video player on this phone can open this link.")
    }

    // ================================================================ Live import

    private fun importPlaylist(link: String) {
        live.showImporting(link)
        lifecycleScope.launch {
            try {
                val text = PlaylistFetcher.fetch(link)
                val parsed = withContext(Dispatchers.Default) { M3u.parse(text) }
                val favs = app.stores.playlist?.channels?.filter { it.favorite }?.map { it.url }?.toSet() ?: emptySet()
                val channels = parsed.channels.map { if (it.url in favs) it.copy(favorite = true) else it }
                withContext(Dispatchers.IO) { app.stores.savePlaylist(Playlist(link, channels, System.currentTimeMillis())) }
                lastPlaylist = app.stores.playlist; live.bind(app.stores.playlist)
                snack("${channels.size} channels added" + if (parsed.skipped > 0) " · ${parsed.skipped} entries skipped" else "")
            } catch (e: CancellationException) {
                throw e
            } catch (e: M3u.NotAPlaylist) {
                live.showOnboarding(link, e.message)
            } catch (e: Exception) {
                val why = when (e) {
                    is java.net.UnknownHostException -> "Couldn't find ${Zui.displayHost(link)}. Check the link and your connection."
                    is java.net.SocketTimeoutException -> "${Zui.displayHost(link)} took too long to answer. Try again."
                    is javax.net.ssl.SSLException -> "The secure connection to ${Zui.displayHost(link)} failed."
                    is java.io.IOException -> e.message ?: "Couldn't download the playlist. Try again."
                    else -> { Log.e(TAG, "playlist import", e); "Couldn't import the playlist. Try again." }
                }
                live.showOnboarding(link, why)
            }
        }
    }

    // ================================================================ misc

    private fun askForNotificationsOnce() {
        if (Build.VERSION.SDK_INT >= 33 &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED &&
            !getSharedPreferences("zinc_prefs", MODE_PRIVATE).getBoolean("asked_notifications", false)
        ) {
            getSharedPreferences("zinc_prefs", MODE_PRIVATE).edit().putBoolean("asked_notifications", true).apply()
            askNotifications.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
    }

    private fun anchorForSnack(): View? = when {
        navigation.current == Screen.BROWSER -> browser.bar
        stack.visibility == View.VISIBLE -> dock
        else -> null
    }

    private fun snack(msg: String) {
        Snackbar.make(root, msg, Snackbar.LENGTH_LONG).setAnchorView(anchorForSnack()).apply {
            view.findViewById<android.widget.TextView>(com.google.android.material.R.id.snackbar_text)?.maxLines = 4
        }.show()
    }

    override fun onResume() {
        super.onResume()
        browser.onHostResume()
        if (::navigation.isInitialized && navigation.current == Screen.LIBRARY) library.refresh() // returning from app settings
    }

    override fun onPause() {
        super.onPause()
        nav.cancelGesture() // backgrounding cancels a scrub
        browser.onHostPause()
        if (ready) saveProgress(force = true)
    }

    override fun onStop() {
        super.onStop()
        scanJob?.cancel()
        MulticastLockManager.release()
    }

    override fun onDestroy() {
        super.onDestroy()
        app.stores.removeListener(storesListener)
        if (SheetCoordinator.onSheetOpening != null) SheetCoordinator.onSheetOpening = null
        notifications?.release()
        browser.destroy()
    }

    private companion object {
        const val TAG = "ZincMain"
        const val SCAN_MS = 6_000
    }
}

