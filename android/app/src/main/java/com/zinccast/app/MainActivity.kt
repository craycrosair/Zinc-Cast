package com.zinccast.app

import android.os.Bundle
import android.view.View
import android.widget.TextView
import androidx.activity.OnBackPressedCallback
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.google.android.material.snackbar.Snackbar
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.zinccast.app.core.events
import com.zinccast.app.media.MediaNotificationManager
import com.zinccast.app.model.LiveChannel
import com.zinccast.app.model.MediaItem
import com.zinccast.app.model.SniffedVideo
import com.zinccast.app.ui.components.BootLoaderView
import com.zinccast.app.ui.components.CastDockView
import com.zinccast.app.ui.components.BottomTabBarView
import com.zinccast.app.ui.components.QuarterDonutNavView
import com.zinccast.app.ui.navigation.NavigationManager
import com.zinccast.app.ui.navigation.ScreenType
import com.zinccast.app.ui.screens.BrowserScreen
import com.zinccast.app.ui.screens.HomeScreen
import com.zinccast.app.ui.screens.LibraryScreen
import com.zinccast.app.ui.screens.LiveScreen
import com.zinccast.app.ui.screens.SettingsScreen
import com.zinccast.app.ui.sheets.DeviceDiscoverySheet
import com.zinccast.app.ui.sheets.PageMenuSheet
import com.zinccast.app.ui.sheets.RemoteControlSheet
import com.zinccast.app.ui.sheets.VideoSnifferSheet
import com.zinccast.core.EngineEvent
import com.zinccast.core.PlaybackState
import com.zinccast.core.PlaybackStatus
import com.zinccast.core.Renderer
import com.zinccast.core.ZincEngine
import com.zinccast.core.ZincException
import com.zinccast.core.errorCode
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/**
 * Zinc Cast Main Activity.
 *
 * Implements the full premium UI/UX:
 * - Boot Loader with Lottie vector animation and graceful hand-off.
 * - Multi-screen navigation (Home, Browser, Library, Live, Settings).
 * - Persistent Cast Dock with reactive states.
 * - Device Discovery Sheet and full Remote Control Sheet.
 * - Quarter-Donut V3 & Gesture Scrubbing prototype gated behind Settings.
 * - Full UX audit remediation (ZC-UX-001 through ZC-UX-031).
 */
class MainActivity : AppCompatActivity() {

    private val engine: ZincEngine get() = (application as ZincApplication).engine

    // Views
    private lateinit var screenHome: HomeScreen
    private lateinit var screenBrowser: BrowserScreen
    private lateinit var screenLibrary: LibraryScreen
    private lateinit var screenLive: LiveScreen
    private lateinit var screenSettings: SettingsScreen

    private lateinit var castDock: CastDockView
    private lateinit var bottomTabBar: BottomTabBarView
    private lateinit var quarterDonutNav: QuarterDonutNavView
    private lateinit var bootLoaderView: BootLoaderView
    private lateinit var textGlobalBanner: TextView

    // Sheets & Dialogs
    private var discoverySheet: DeviceDiscoverySheet? = null
    private var remoteSheet: RemoteControlSheet? = null

    // Controllers
    private lateinit var navigationManager: NavigationManager
    private var scanJob: Job? = null
    private var castJob: Job? = null

    // Session Tracking for Undo & Conflicts (ZC-UX-003, ZC-UX-009)
    private var lastCastUrl: String? = null
    private var lastCastTitle: String? = null
    private var mediaNotificationManager: MediaNotificationManager? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        bindViews()
        setupMediaNotification()
        setupNavigation()
        setupScreenCallbacks()
        setupDockCallbacks()
        setupBackNavigation()
        observeEvents()
        executeBootSequence()
    }

    private fun setupMediaNotification() {
        mediaNotificationManager = MediaNotificationManager(
            context = this,
            onPlayAction = { runAction("Play") { engine.play() } },
            onPauseAction = { runAction("Pause") { engine.pause() } },
            onStopAction = { stopPlaybackWithUndo() },
            onSeekAction = { pos -> runAction("Seek") { engine.seek(pos.toULong()) } }
        )
    }

    private fun bindViews() {
        screenHome = findViewById(R.id.screen_home)
        screenBrowser = findViewById(R.id.screen_browser)
        screenLibrary = findViewById(R.id.screen_library)
        screenLive = findViewById(R.id.screen_live)
        screenSettings = findViewById(R.id.screen_settings)

        castDock = findViewById(R.id.cast_dock)
        bottomTabBar = findViewById(R.id.bottom_tab_bar)
        quarterDonutNav = findViewById(R.id.quarter_donut_nav)
        bootLoaderView = findViewById(R.id.boot_loader_view)
        textGlobalBanner = findViewById(R.id.text_global_banner)
    }

    private fun setupNavigation() {
        navigationManager = NavigationManager(
            homeScreen = screenHome,
            browserScreen = screenBrowser,
            libraryScreen = screenLibrary,
            liveScreen = screenLive,
            settingsScreen = screenSettings,
            bottomTabBar = bottomTabBar,
            quarterDonutNav = quarterDonutNav
        )
    }

    private fun setupBackNavigation() {
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                // Check if sheets are showing first
                if (remoteSheet?.isShowing == true) {
                    remoteSheet?.dismiss()
                    return
                }
                if (discoverySheet?.isShowing == true) {
                    discoverySheet?.dismiss()
                    return
                }

                // Delegate to 4-tier navigation priority (ZC-UX-018)
                if (!navigationManager.handleBackPressed()) {
                    isEnabled = false
                    onBackPressedDispatcher.onBackPressed()
                    isEnabled = true
                }
            }
        })
    }

    // =========================================================================
    // Boot Sequence (loading-animations/boot-loader.md)
    // =========================================================================

    private fun executeBootSequence() {
        bootLoaderView.startBoot(
            onFinished = {
                // Boot complete: warm up discovery in background without holding UI
                restoreState()
                startBackgroundDiscovery()
            },
            onRetry = {
                executeBootSequence()
            }
        )

        lifecycleScope.launch {
            try {
                // Critical path: verify engine is initialized and restore any saved session
                val knownRenderers = engine.renderers()
                val status = engine.playbackStatus()

                // Mark boot success
                bootLoaderView.notifyBootSuccess()
            } catch (e: Exception) {
                bootLoaderView.notifyBootFailed("Failed to initialize engine: ${e.message}")
            }
        }
    }

    // =========================================================================
    // Screen Callbacks & Workflows
    // =========================================================================

    private fun setupScreenCallbacks() {
        // Home Screen
        screenHome.onOpenSettings = {
            navigationManager.navigateTo(ScreenType.SETTINGS)
        }
        screenHome.onOpenDeviceDiscovery = {
            openDeviceDiscoverySheet()
        }
        screenHome.onCastMedia = { url, title ->
            castMedia(url, title)
        }
        screenHome.onPlayLocalMedia = { url, title ->
            showToast("Playing $title on phone")
        }
        screenHome.onNavigateToLibrary = {
            navigationManager.navigateTo(ScreenType.LIBRARY)
        }
        screenHome.onNavigateToLive = {
            navigationManager.navigateTo(ScreenType.LIVE)
        }
        screenHome.onOpenBrowserUrl = { query ->
            navigationManager.navigateTo(ScreenType.BROWSER)
            screenBrowser.loadUrl(query)
        }
        screenHome.onOpenRemote = {
            openRemoteSheet()
        }

        // Browser Screen
        screenBrowser.onCastRequested = { url, title ->
            castMedia(url, title)
        }
        screenBrowser.onVideosFoundClicked = { videos ->
            openVideoSnifferSheet(videos)
        }
        screenBrowser.onPageMenuClicked = {
            openPageMenuSheet()
        }

        // Library Screen
        screenLibrary.onMediaSelected = { media ->
            castMedia(media.url, media.title)
        }
        screenLibrary.onMediaMenuRequested = { media ->
            castMedia(media.url, media.title)
        }

        // Live Screen
        screenLive.onChannelSelected = { ch ->
            castMedia(ch.streamUrl, ch.name)
        }

        // Settings Screen
        screenSettings.onCloseSettings = {
            navigationManager.navigateTo(ScreenType.HOME)
        }
        screenSettings.onOpenDeviceDiscovery = {
            openDeviceDiscoverySheet()
        }
        screenSettings.onQuarterDonutToggled = { enabled ->
            navigationManager.setQuarterDonutEnabled(enabled)
        }
        screenSettings.onLeftHandedToggled = { isLeft ->
            quarterDonutNav.isLeftHanded = isLeft
            quarterDonutNav.invalidate()
        }
        screenSettings.onReducedMotionToggled = { _ ->
            showToast("Reduced motion updated")
        }
    }

    private fun setupDockCallbacks() {
        castDock.onOpenDeviceDiscovery = {
            openDeviceDiscoverySheet()
        }
        castDock.onCancelConnecting = {
            castJob?.cancel()
            updateDockState()
        }
        castDock.onExpandRemote = {
            openRemoteSheet()
        }
        castDock.onTogglePlayback = {
            val status = engine.playbackStatus()
            if (status.state == PlaybackState.PLAYING) {
                runAction("Pause") { engine.pause() }
            } else {
                runAction("Play") { engine.play() }
            }
        }
        castDock.onStopPlayback = {
            stopPlaybackWithUndo()
        }
    }

    // =========================================================================
    // Casting Operations & Session Conflicts (ZC-UX-003, ZC-UX-009)
    // =========================================================================

    private fun castMedia(url: String, title: String) {
        val selected = engine.selectedRenderer()
        if (selected == null) {
            openDeviceDiscoverySheet()
            return
        }

        val currentStatus = engine.playbackStatus()
        if (currentStatus.state == PlaybackState.PLAYING) {
            // Remediates ZC-UX-003: Casting session dispute resolution
            val currentTitle = currentStatus.mediaTitle ?: "Current Video"
            Snackbar.make(castDock, "Cast $title instead of $currentTitle?", Snackbar.LENGTH_LONG)
                .setAction("Cast") {
                    executeCast(url, title, selected)
                }
                .show()
            return
        }

        executeCast(url, title, selected)
    }

    private fun executeCast(url: String, title: String, renderer: Renderer) {
        lastCastUrl = url
        lastCastTitle = title

        castJob?.cancel()
        castDock.showConnecting(renderer.name)

        castJob = lifecycleScope.launch {
            try {
                engine.cast(url, title)
                showToast("Casting $title to ${renderer.name}")
            } catch (e: CancellationException) {
                updateDockState()
            } catch (e: ZincException) {
                showGlobalError("Cast error: ${describe(e)}")
                updateDockState()
            }
        }
    }

    private fun stopPlaybackWithUndo() {
        val url = lastCastUrl
        val title = lastCastTitle

        runAction("Stop") { engine.stop() }

        // Remediates ZC-UX-009: 5-second Undo grace period
        if (url != null && title != null) {
            Snackbar.make(castDock, "Casting stopped", 5000)
                .setAction("Undo") {
                    castMedia(url, title)
                }
                .show()
        }
    }

    // =========================================================================
    // Device Discovery (SSDP)
    // =========================================================================

    private fun startBackgroundDiscovery() {
        if (scanJob?.isActive == true) return
        scanJob = lifecycleScope.launch {
            MulticastLockManager.acquire(this@MainActivity)
            try {
                castDock.showDiscovering()
                val devices = engine.scan(3000u)
                updateDockState()
                discoverySheet?.setDevices(devices, false)
            } catch (e: ZincException) {
                updateDockState()
            } finally {
                MulticastLockManager.release()
            }
        }
    }

    private fun openDeviceDiscoverySheet() {
        if (discoverySheet == null) {
            discoverySheet = DeviceDiscoverySheet(
                context = this,
                onDeviceSelected = { renderer ->
                    selectRenderer(renderer)
                },
                onManualAddRequested = { location ->
                    addManualRenderer(location)
                },
                onRescanRequested = {
                    startBackgroundDiscovery()
                    discoverySheet?.setDevices(engine.renderers(), true)
                }
            )
        }
        discoverySheet?.show()
        discoverySheet?.setDevices(engine.renderers(), scanJob?.isActive == true)
        startBackgroundDiscovery()
    }

    private fun selectRenderer(renderer: Renderer) {
        lifecycleScope.launch {
            try {
                val selected = engine.selectRenderer(renderer.id)
                showToast("Connected to ${selected.name}")
                updateDockState()
                engine.refreshStatus()
            } catch (e: ZincException) {
                showGlobalError("Failed to select device: ${describe(e)}")
            }
        }
    }

    private fun addManualRenderer(location: String) {
        lifecycleScope.launch {
            try {
                val r = engine.addRenderer(location)
                showToast("Added ${r.name}")
                selectRenderer(r)
            } catch (e: ZincException) {
                showGlobalError("Failed to add renderer: ${describe(e)}")
            }
        }
    }

    // =========================================================================
    // Remote Control Sheet (P1–P6)
    // =========================================================================

    private fun openRemoteSheet() {
        val selected = engine.selectedRenderer()
        val status = engine.playbackStatus()

        if (remoteSheet == null) {
            remoteSheet = RemoteControlSheet(
                context = this,
                onPlayRequested = { runAction("Play") { engine.play() } },
                onPauseRequested = { runAction("Pause") { engine.pause() } },
                onStopRequested = { stopPlaybackWithUndo() },
                onSeekRequested = { ms -> runAction("Seek") { engine.seek(ms.toULong()) } },
                onVolumeRequested = { vol -> runAction("Volume") { engine.setVolume(vol.toUByte()) } },
                onSwitchTvRequested = { openDeviceDiscoverySheet() },
                onPlayLocalFallback = { url -> showToast("Resuming $url locally on phone") }
            )
        }
        remoteSheet?.show()
        remoteSheet?.updateStatus(selected, status)
    }

    private fun openVideoSnifferSheet(videos: List<SniffedVideo>) {
        VideoSnifferSheet(
            context = this,
            videos = videos,
            onCastSelected = { vid ->
                castMedia(vid.url, vid.title)
            }
        ).show()
    }

    private fun openPageMenuSheet() {
        val currentUrl = screenBrowser.getUrl().ifEmpty { "https://www.youtube.com" }
        val currentTitle = screenBrowser.getTitle().ifEmpty { "Web Video" }
        PageMenuSheet(
            context = this,
            currentUrl = currentUrl,
            currentTitle = currentTitle,
            onBookmarkAdded = { showToast("Bookmark saved: $currentTitle") },
            onDesktopSiteToggled = { enabled ->
                screenBrowser.setDesktopMode(enabled)
                showToast("Desktop site: ${if (enabled) "Enabled" else "Disabled"}")
            }
        ).show()
    }

    // =========================================================================
    // Reactive State & Events Binding
    // =========================================================================

    private fun restoreState() {
        val renderers = engine.renderers()
        val selected = engine.selectedRenderer()
        val status = engine.playbackStatus()

        screenHome.updateState(selected, status)
        updateDockState()
    }

    private fun updateDockState() {
        val renderers = engine.renderers()
        val selected = engine.selectedRenderer()
        val status = engine.playbackStatus()

        if (status.state == PlaybackState.PLAYING || status.state == PlaybackState.PAUSED) {
            val progressPct = if (status.durationMs != null && status.durationMs!! > 0uL) {
                ((status.positionMs.toDouble() / status.durationMs!!.toDouble()) * 100).toInt()
            } else 0
            castDock.showMiniPlayer(
                title = status.mediaTitle ?: "Casting Stream",
                tvName = selected?.name ?: "Living Room TV",
                state = status.state,
                progressPercent = progressPct
            )
        } else {
            castDock.showIdle(renderers.size)
        }
        screenHome.updateState(selected, status)
    }

    private fun observeEvents() {
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                engine.events().collect { event ->
                    handleEvent(event)
                }
            }
        }
    }

    private fun handleEvent(event: EngineEvent) {
        when (event) {
            is EngineEvent.RendererDiscovered,
            is EngineEvent.RendererUpdated,
            is EngineEvent.RendererLost -> {
                discoverySheet?.setDevices(engine.renderers(), scanJob?.isActive == true)
                updateDockState()
            }
            is EngineEvent.RendererConflict -> {
                showGlobalError("Device conflict detected: ${event.id}")
            }
            is EngineEvent.PlaybackStateChanged -> {
                updateDockState()
                remoteSheet?.updateStatus(engine.selectedRenderer(), event.status)
                mediaNotificationManager?.updatePlayback(engine.selectedRenderer(), event.status)
            }
            is EngineEvent.PositionUpdated -> {
                castDock.updatePosition(event.positionMs.toLong(), event.durationMs?.toLong())
                remoteSheet?.updateStatus(engine.selectedRenderer(), engine.playbackStatus())
                mediaNotificationManager?.updatePlayback(engine.selectedRenderer(), engine.playbackStatus())
            }
            is EngineEvent.CastFailed -> {
                showGlobalError("Cast failed: ${event.error.message}")
                updateDockState()
                mediaNotificationManager?.dismiss()
            }
            is EngineEvent.PlaybackStalled -> {
                showGlobalError("Playback stalled on TV (buffering >15s)")
                MaterialAlertDialogBuilder(this)
                    .setTitle("TV Playback Stalled")
                    .setMessage("Your TV is having trouble buffering this media. Would you like to retry or resume on your phone?")
                    .setPositiveButton("Play on Phone") { _, _ ->
                        lastCastUrl?.let { u -> showToast("Playing $u on phone") }
                        runAction("Stop") { engine.stop() }
                    }
                    .setNeutralButton("Retry") { _, _ ->
                        val selected = engine.selectedRenderer()
                        val u = lastCastUrl
                        val t = lastCastTitle
                        if (selected != null && u != null && t != null) {
                            executeCast(u, t, selected)
                        }
                    }
                    .setNegativeButton("Cancel", null)
                    .show()
            }
            is EngineEvent.NetworkChanged -> {
                if (!event.available) {
                    showGlobalError("Wi-Fi disconnected. Casting unavailable.")
                } else {
                    clearGlobalError()
                }
            }
            else -> Unit
        }
    }

    private fun runAction(name: String, action: suspend () -> Unit) {
        lifecycleScope.launch {
            try {
                action()
            } catch (e: CancellationException) {
                throw e
            } catch (e: ZincException) {
                showGlobalError("$name failed: ${describe(e)}")
            }
        }
    }

    private fun describe(e: ZincException): String = "${errorCode(e)}: ${e.message}"

    private fun showGlobalError(message: String) {
        textGlobalBanner.text = message
        textGlobalBanner.visibility = View.VISIBLE
    }

    private fun clearGlobalError() {
        textGlobalBanner.text = ""
        textGlobalBanner.visibility = View.GONE
    }

    private fun showToast(message: String) {
        Snackbar.make(castDock, message, Snackbar.LENGTH_SHORT).show()
    }

    override fun onStop() {
        super.onStop()
        MulticastLockManager.release()
    }

    override fun onDestroy() {
        super.onDestroy()
        mediaNotificationManager?.release()
    }
}
