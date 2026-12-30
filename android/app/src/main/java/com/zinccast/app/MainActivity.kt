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
import androidx.annotation.RequiresApi
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.isVisible
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.google.android.material.snackbar.Snackbar
import android.provider.OpenableColumns
import com.zinccast.app.core.AdRules
import com.zinccast.app.core.ContinueWatching
import com.zinccast.app.core.FavoriteHash
import com.zinccast.app.core.PhoneVideos
import com.zinccast.app.core.TvNames
import com.zinccast.app.core.VideoSeries
import com.zinccast.app.core.BrowserText
import com.zinccast.app.core.CacheMeta
import com.zinccast.app.core.CacheValidators
import com.zinccast.app.core.CastIntents
import com.zinccast.app.core.CommitResult
import com.zinccast.app.core.CreateResult
import com.zinccast.app.core.ErrorText
import com.zinccast.app.core.FavKey
import com.zinccast.app.core.FavoriteResult
import com.zinccast.app.core.FetchProgress
import com.zinccast.app.core.FetchResult
import com.zinccast.app.core.FetchStage
import com.zinccast.app.core.Fingerprint
import com.zinccast.app.core.Handoff
import com.zinccast.app.core.HistoryClear
import com.zinccast.app.core.Input
import com.zinccast.app.core.InputIntent
import com.zinccast.app.core.ChannelHandoff
import com.zinccast.app.core.ChannelHeaders
import com.zinccast.app.core.Connectivity
import com.zinccast.app.core.LEGACY_ID
import com.zinccast.app.core.LiveChannel
import com.zinccast.app.core.StreamRequestHeaders
import com.zinccast.app.core.MAX_PLAYLISTS
import com.zinccast.app.core.MigrationOutcome
import com.zinccast.app.core.OfficialApp
import com.zinccast.app.core.PlaylistCache
import com.zinccast.app.core.PlaylistFetcher
import com.zinccast.app.core.PlaylistKind
import com.zinccast.app.core.PlaylistLoader
import com.zinccast.app.core.PlaylistProblem
import com.zinccast.app.core.PlaylistRecord
import com.zinccast.app.core.PlaylistSnapshot
import com.zinccast.app.core.PlaylistSource
import com.zinccast.app.core.PlaylistText
import com.zinccast.app.core.PhonePlayback
import com.zinccast.app.core.RenameResult
import com.zinccast.app.core.RemoveResult
import com.zinccast.app.core.RestrictedSites
import com.zinccast.app.core.RunningFetch
import com.zinccast.app.core.StoredValidators
import com.zinccast.app.core.UnavailableFavourite
import com.zinccast.app.core.UrlRedaction
import com.zinccast.app.player.Beginning
import com.zinccast.app.player.ChannelQueue
import com.zinccast.app.player.PageSubtitles
import com.zinccast.app.player.PlaybackKeys
import com.zinccast.app.player.PlaybackMemory
import com.zinccast.app.player.PlayerActivity
import com.zinccast.app.player.PlayerLinks
import com.zinccast.app.player.SubtitleLibrary
import android.os.ParcelFileDescriptor
import android.provider.MediaStore
import androidx.activity.result.PickVisualMediaRequest
import com.zinccast.app.core.clearedMessage
import com.zinccast.app.core.events
import com.zinccast.app.core.MusicMedia
import com.zinccast.app.core.PhotoLibrary
import com.zinccast.app.core.PhotoMedia
import com.zinccast.app.media.LocalCastService
import com.zinccast.app.media.PhoneShares
import com.zinccast.app.media.MediaNotificationManager
import com.zinccast.app.media.MusicPlayback
import com.zinccast.app.media.MusicUiState
import com.zinccast.app.media.PhotoSlideshow
import com.zinccast.app.media.SlideTarget
import com.zinccast.app.model.CastRecord
import com.zinccast.app.ui.components.BootLoaderView
import com.zinccast.app.ui.components.CastDockView
import com.zinccast.app.ui.components.DockState
import com.zinccast.app.ui.components.Featured
import com.zinccast.app.ui.components.MiniPlayerView
import com.zinccast.app.ui.components.PhotoViewerView
import com.zinccast.app.ui.kit.SheetCoordinator
import com.zinccast.app.ui.kit.Zui
import com.zinccast.app.ui.kit.ZType
import com.zinccast.app.ui.navigation.BottomBandPolicy
import com.zinccast.app.ui.navigation.BackPolicy
import com.zinccast.app.ui.navigation.GoToSheet
import com.zinccast.app.ui.navigation.NavRailView
import com.zinccast.app.ui.navigation.NavigationManager
import com.zinccast.app.ui.navigation.QuarterDonutNavView
import com.zinccast.app.ui.navigation.RailMetrics
import com.zinccast.app.ui.navigation.Screen
import com.zinccast.app.ui.navigation.ScreenSlot
import com.zinccast.app.ui.screens.BrowserScreen
import com.zinccast.app.ui.screens.HomeScreen
import com.zinccast.app.ui.screens.LibraryScreen
import com.zinccast.app.ui.screens.LiveScreen
import com.zinccast.app.ui.screens.MusicScreen
import com.zinccast.app.ui.screens.PhotosScreen
import com.zinccast.app.ui.screens.SettingsScreen
import java.io.File
import com.zinccast.app.ui.sheets.AddShortcutSheet
import com.zinccast.app.ui.sheets.BrowserHistorySheet
import com.zinccast.app.ui.sheets.DeviceSheet
import com.zinccast.app.ui.sheets.EditShortcutsSheet
import com.zinccast.app.ui.sheets.LiveChannelSheet
import com.zinccast.app.ui.sheets.LocalVideoSheet
import com.zinccast.app.ui.sheets.MediaLinkSheet
import com.zinccast.app.ui.sheets.NowPlayingSheet
import com.zinccast.app.ui.sheets.PhotoCastOptionsSheet
import com.zinccast.app.ui.sheets.PageMenuSheet
import com.zinccast.app.ui.sheets.RemoteModel
import com.zinccast.app.ui.sheets.RemoteSheet
import com.zinccast.app.ui.sheets.PageVideoSheet
import com.zinccast.app.ui.sheets.QueueSheet
import com.zinccast.app.ui.sheets.SoundAnswer
import com.zinccast.app.ui.sheets.StreamChoiceSheet
import com.zinccast.app.ui.sheets.TvAudioSheet
import com.zinccast.app.ui.sheets.TvSoundSheet
import com.zinccast.app.ui.sheets.TvSubtitleSheet
import com.zinccast.app.ui.sheets.TvSubtitles
import com.zinccast.app.ui.sheets.TvTrackRow
import com.zinccast.app.core.queue.QueueItem
import com.zinccast.app.core.queue.QueueKind
import com.zinccast.app.core.queue.QueueLoad
import com.zinccast.app.core.queue.QueueOps
import com.zinccast.app.core.queue.QueueResult
import com.zinccast.app.core.Detection
import com.zinccast.app.core.Readiness
import com.zinccast.core.CastExtras
import com.zinccast.core.EngineEvent
import com.zinccast.core.MediaSupport
import com.zinccast.core.OwnedFile
import com.zinccast.core.Operation
import com.zinccast.core.PlaybackState
import com.zinccast.core.PlaylistChannel
import com.zinccast.core.PlaylistFetchOutcome
import com.zinccast.core.PlaylistProgress
import com.zinccast.core.PlaylistStage
import com.zinccast.core.PlaylistValidators
import com.zinccast.core.StreamHeaders
import com.zinccast.core.Renderer
import com.zinccast.core.ZincEngine
import com.zinccast.core.ZincEngineInterface
import com.zinccast.core.ZincException
import com.zinccast.core.errorCode
import com.zinccast.core.parsePlaylist
import com.zinccast.app.cast.CastSubtitleSource
import com.zinccast.app.cast.CastSubtitles
import com.zinccast.app.cast.ChromecastManager
import com.zinccast.app.cast.ChromecastMedia
import com.zinccast.app.cast.DlnaRemote
import com.zinccast.app.cast.PendingCast
import com.zinccast.app.cast.PendingCasts
import com.zinccast.app.cast.PhotoCastRun
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

/**
 * Zinc Cast's single activity. Owns layout, insets, the startup hand-off and the casting flows.
 * Every visible casting state is derived from the engine ([render]); nothing is simulated.
 */
class MainActivity : AppCompatActivity() {

    private val app get() = zinc
    private val engine: ZincEngine get() = app.engine

    /** Installed into [SheetCoordinator] in onCreate; kept so onDestroy can clear exactly these. */
    private val sheetOpening: () -> Unit = { nav.cancelGesture(); nav.close(announce = false) }
    /**
     * Web pages are never blurred: a sheet over a page uses its solid material. Asks what is on
     * screen, not which destination is current: the Browser is still fading out after leaving it.
     */
    private val blurAllowed: () -> Boolean = { browserSlot.value?.isWebViewShown != true }
    private var ready = false

    // ---------------------------------------------------------------- views
    private lateinit var root: FrameLayout
    private lateinit var content: FrameLayout

    // Destinations are built on first use (perf P1). The first frame builds only what it shows (the
    // boot loader on a cold start, Home on a warm one); the rest follow one per idle main-thread turn
    // after it ([deferredBuild]). Reading a screen property builds that screen if needed, so callers
    // stay correct; startup-path code reads the slot's value / ifBuilt instead, so it never forces a
    // build. A slot wires its screen, adds it, then catches it up (insets, cast state, data).
    private val homeSlot = ScreenSlot({ HomeScreen(this) }) { v ->
        wireHome(); addScreen(Screen.HOME, v)
        screenBuilt { render() } // Featured card and cast history
    }
    private val browserSlot = ScreenSlot({ BrowserScreen(this) }) { v ->
        wireBrowser(); addScreen(Screen.BROWSER, v)
        // Built while in the background (idle build, restore, an intent before onResume): it starts
        // paused, as onPause would have left it (reviews P1-n3 / security L1).
        if (!lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) v.onHostPause()
        v.setBottomInset(insetBottom)
        if (ready) v.bindNewTab(app.stores.shortcuts, app.stores.history)
        screenBuilt { castNow().let { c -> v.setCasting(c.casting, c.tvName) } }
    }
    private val librarySlot = ScreenSlot({ LibraryScreen(this) }) { v ->
        wireLibrary(); addScreen(Screen.VIDEOS, v)
        restoredState?.let { v.restoreState(it) }
        screenBuilt { castNow().let { c -> v.setCasting(c.castingUrl, c.tvName) } }
    }
    private val liveSlot = ScreenSlot({ LiveScreen(this) }) { v ->
        wireLive(); addScreen(Screen.LIVE, v); screenBuilt()
    }
    private val musicSlot = ScreenSlot({ MusicScreen(this) }) { v ->
        wireMusic(); addScreen(Screen.MUSIC, v)
        restoredState?.let { v.restoreState(it) }
        screenBuilt()
    }
    private val photosSlot = ScreenSlot({ PhotosScreen(this) }) { v ->
        wirePhotos(); addScreen(Screen.PHOTOS, v)
        restoredState?.let { v.restoreState(it) }
        screenBuilt { v.setTvAvailable(castNow().tvName) }
    }
    private val settingsSlot = ScreenSlot({ SettingsScreen(this) }) { v ->
        wireSettings(); addScreen(Screen.SETTINGS, v)
        if (ready) v.showEngineVersion(com.zinccast.core.coreVersion())
        screenBuilt()
    }
    /** The full-screen photo viewer: an overlay in [root], just above the Dock stack. */
    private val photoViewerSlot = ScreenSlot({ PhotoViewerView(this) }) { v ->
        wirePhotoViewer()
        root.addView(v, root.indexOfChild(stack) + 1, FrameLayout.LayoutParams(-1, -1))
        screenBuilt { v.setTvAvailable(castNow().tvName) }
    }
    /**
     * The state this instance was recreated with (theme change, process death), or null. Videos,
     * Music and Photos restore from it when they are built, however late; until then
     * onSaveInstanceState builds them to hand it on.
     */
    private var restoredState: Bundle? = null
    private val home: HomeScreen get() = homeSlot.get()
    private val browser: BrowserScreen get() = browserSlot.get()
    private val library: LibraryScreen get() = librarySlot.get()
    private val live: LiveScreen get() = liveSlot.get()
    private val music: MusicScreen get() = musicSlot.get()
    private val photos: PhotosScreen get() = photosSlot.get()
    private val photoViewer: PhotoViewerView get() = photoViewerSlot.get()
    private val settings: SettingsScreen get() = settingsSlot.get()

    /** Built after the first frame in this order: Home first (a cold start reveals it), then by likely use. */
    private val deferredOrder: List<ScreenSlot<*>> = listOf(
        homeSlot, librarySlot, musicSlot, photosSlot, liveSlot, browserSlot, settingsSlot, photoViewerSlot,
    )
    /** One pending destination per idle turn of the main thread, so frames and input go first. */
    private val deferredBuild = android.os.MessageQueue.IdleHandler {
        if (isFinishing || isDestroyed) false else ScreenSlot.buildNextPending(deferredOrder)
    }
    private var firstFrameDrawn = false
    private var loaderGone = false
    private var deferredBuildsStarted = false

    /**
     * Starts the idle builds once the first frame has been drawn and the boot loader has gone. A
     * build takes 20–60 ms of main thread in a debug build, which drops frames of the loader
     * animation if it runs during it (measured on LDPlayer, perf P3); on a warm start there is no
     * loader and the first frame alone decides.
     */
    private fun maybeStartDeferredBuilds() {
        if (deferredBuildsStarted || !firstFrameDrawn || !loaderGone || isFinishing || isDestroyed) return
        deferredBuildsStarted = true
        android.os.Looper.myQueue().addIdleHandler(deferredBuild)
    }
    private val screenOfView = java.util.IdentityHashMap<View, Screen>()
    private lateinit var rail: NavRailView
    private lateinit var stack: LinearLayout
    private lateinit var ground: View
    private lateinit var miniPlayer: MiniPlayerView
    private lateinit var dock: CastDockView
    private lateinit var banner: LinearLayout
    private lateinit var bannerText: android.widget.TextView
    private lateinit var nav: QuarterDonutNavView
    private lateinit var boot: BootLoaderView
    /** Invisible anchor so snackbars sit above the nav trigger and Dock, never on top of them. */
    private lateinit var snackAnchor: View
    private lateinit var navigation: NavigationManager
    private var notifications: MediaNotificationManager? = null

    // ---------------------------------------------------------------- state
    private var deviceSheet: DeviceSheet? = null
    private var remoteSheet: RemoteSheet? = null
    /** Volume and mute of a DLNA TV while its remote is open. */
    private var dlnaRemote: DlnaRemote? = null
    private var dlnaRemoteFor: String? = null
    private val tvMemory by lazy { com.zinccast.app.cast.TvMemory(this) }
    /** Asks a TV that stopped answering again until it is back. */
    private val reconnector by lazy { com.zinccast.app.cast.Reconnector(lifecycleScope) { askLostTv() } }
    private var scanJob: Job? = null
    private var castJob: Job? = null
    private val phoneFilms by lazy {
        com.zinccast.app.cast.PhoneFilms(applicationContext, PlaybackMemory.shared(this), SubtitleLibrary(File(filesDir, "subtitles")))
    }
    private val sender by lazy {
        com.zinccast.app.cast.PhoneSender(app, phoneFilms) { runOnUiThread { trackNote = it } }
    }
    private var connectingTv: String? = null
    private val pendingCasts = PendingCasts()
    private var lost = false
    private var stalled = false
    private var wifi = true
    private var imeVisible = false
    private var navOpen = false
    private var insetTop = 0
    private var insetBottom = 0
    private var insetStart = 0
    private var insetEnd = 0
    private var insetBarsBottom = 0
    private var lastSavedAt = 0L
    private val storesListener: () -> Unit = { bindData() }
    private var addJob: Job? = null
    private var addGeneration = 0L
    private var pendingImportFor: PlaylistRecord? = null
    private var pendingImportId: String? = null
    private val lastFailureTitles = mutableMapOf<String, String?>()
    private val loaderCollectors = mutableMapOf<String, Job>()
    private var repairJob: Job? = null
    private var lastAddUrl: String = ""
    private var selectJob: Job? = null
    private var userCancelledAt = 0L
    private var resumePending = false
    /** Last cast the engine reported as failed: shown by the Dock with Try again (cleared on the next cast). */
    private var castFailure: Pair<String, String>? = null
    private var lastCastRequest: Triple<String, String, Long>? = null
    private var lastCastIsAudio = false
    private var lastCastPhoto: QueueItem? = null
    private var photoCastJob: Job? = null
    private val castPhotoInFlight = AtomicInteger(0)
    @Volatile private var currentCastCopyFile: File? = null
    @Volatile private var lastAppCastAtMs: Long = 0L
    private val photoCastSeq = AtomicLong(0L)
    // Main-thread only. The executeCast job started for the castPhoto call that owns this result,
    // so cancelling castPhoto (slideshow stop/pause/TV end) also cancels the share + cast under way.
    private val photoCastRun = PhotoCastRun()
    // Serialises castPhoto and cast-copy cleanup: a copy is never deleted before the share opens it.
    private val castCopyMutex = Mutex()
    // Main-thread only. True once the TV reported PLAYING/PAUSED after the app's latest cast; a later
    // STOPPED/IDLE then counts as "ended on the TV" (a renderer that never reports PLAYING never ends it).
    private var sawPlayingSinceAppCast = false
    // Chromecast (Batch C, D-13): Google Cast Sender SDK next to the DLNA engine. Main-thread only.
    private val chromecast by lazy { ChromecastManager(this) }
    private var chromecastConnectRequested = false
    private var lastChromecastState: PlaybackState? = null
    private var lastRemoteFailure: com.zinccast.app.cast.RemoteControl? = null
    private var chromecastConnectingId: String? = null
    /** One failure message per Chromecast load (the catch and the receiver status may both report it). */
    private var chromecastFailureReported = false
    /** A cast destination: a DLNA renderer (engine) or a Chromecast (Cast session). */
    private data class CastTarget(val id: String, val name: String, val chromecast: Boolean)
    private var pendingPhotoPickMax = PhotoLibrary.maxPhotosFor(Build.VERSION.SDK_INT)
    private var lastMusicPermission: Boolean? = null
    private var askedMusicBeforePrompt = false
    /** Saved browser tabs (urls, active index) not yet restored: the restore waits for an IO read. */
    private var pendingTabRestore: Bundle? = null

    /** What the engine shares from this phone (app-scoped: survives recreation; DL-30/DL-31). */
    private val shares get() = app.phoneShares

    /** Engine URLs for phone files are revocable; history, Undo and resume use the content:// URI. */
    private fun stableUrl(url: String?): String? = shares.stableUrl(url)
    private var railStart = 0

    private val backups = com.zinccast.app.ui.BackupFlow(this) { snack(it) }
    private val askVideos = registerForActivityResult(ActivityResultContracts.RequestPermission()) { library.refresh(force = true) }
    private val askMusic = registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        val hasPerm = granted || MusicMedia.hasPermission(this)
        lastMusicPermission = hasPerm
        if (hasPerm) {
            music.setPermissionDeniedPermanently(false)
            music.refresh(force = true)
        } else {
            val permanentlyDenied = askedMusicBeforePrompt &&
                !shouldShowRequestPermissionRationale(MusicMedia.permission)
            music.setPermissionDeniedPermanently(permanentlyDenied)
            music.refresh(force = true)
        }
    }
    private val askNotifications = registerForActivityResult(ActivityResultContracts.RequestPermission()) { }
    private val pickPlaylist = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) handlePlaylistPicked(uri)
    }
    private val pickTvSubtitles = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        val url = tvSubtitlesFor ?: tvVideo()
        tvSubtitlesFor = null
        if (uri != null && url != null) addTvSubtitles(url) { library, key -> library.import(contentResolver, uri, key, System.currentTimeMillis()) }
    }
    private val pickPhotos = registerForActivityResult(
        ActivityResultContracts.PickMultipleVisualMedia(pickerMaxItems()),
    ) { uris ->
        val maxItems = pendingPhotoPickMax
        pendingPhotoPickMax = PhotoLibrary.maxPhotosFor(Build.VERSION.SDK_INT)
        if (uris.isEmpty()) return@registerForActivityResult
        val trimmed = uris.take(maxItems.coerceAtLeast(0)).map { it.toString() }
        if (trimmed.isNotEmpty()) {
            photos.addPicked(trimmed)
        }
    }

    private val backCallback = object : OnBackPressedCallback(true) {
        override fun handleOnBackPressed() {
            if (boot.visibility == View.VISIBLE) { finish(); return }
            if (browserSlot.value?.exitFullscreen() == true) { updateBackEnabled(); return }
            if (photoViewerSlot.value?.handleBack() == true) {
                updateBackEnabled()
                return
            }
            if (!nav.isOpen && navigation.current == Screen.HOME && homeSlot.value?.closeSearch() == true) {
                updateBackEnabled()
                return
            }
            if (!nav.isOpen && navigation.current == Screen.MUSIC && music.handleBack()) {
                updateBackEnabled()
                return
            }
            if (!nav.isOpen && navigation.current == Screen.PHOTOS && photos.handleBack()) {
                updateBackEnabled()
                return
            }
            if (!navigation.handleBack()) {
                // Defensive: the callback was still enabled although nothing in the app handles Back
                // (stale state). Hand this Back to the system exactly as before.
                isEnabled = false
                onBackPressedDispatcher.onBackPressed()
            }
            updateBackEnabled()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        setTheme(R.style.Theme_ZincCast) // Theme.ZincCast.Launch was for Android's start window only
        super.onCreate(savedInstanceState)
        if (isDuplicateInOwnTask(savedInstanceState)) {
            // An outside start while another of our screens (e.g. the player) is on top: show the
            // task the user left instead of stacking a second, stateless main screen (LDPlayer R1 F3).
            duplicateInstance = true
            finish()
            return
        }
        restoredState = savedInstanceState
        if (!app.isEngineReady) {
            // Both work in the background while the views below are built.
            app.boot()
            BootLoaderView.preload(this)
        }
        WindowCompat.setDecorFitsSystemWindows(window, false)
        // Android 15+ (API 35) draws edge-to-edge and ignores these; they still apply on API 26–34.
        if (android.os.Build.VERSION.SDK_INT < android.os.Build.VERSION_CODES.VANILLA_ICE_CREAM) {
            @Suppress("DEPRECATION")
            window.statusBarColor = 0
            @Suppress("DEPRECATION")
            window.navigationBarColor = getColor(R.color.zinc_surface_0)
        }
        buildLayout()
        setContentView(root)
        com.zinccast.app.ui.kit.GlassBudget.watch(this, window)
        applySystemBarAppearance()
        applyInsets()
        wireScreens()
        lastMusicPermission = MusicMedia.hasPermission(this)
        askedMusicBeforePrompt = savedInstanceState?.getBoolean(STATE_ASKED_MUSIC_BEFORE, false) ?: false
        onBackPressedDispatcher.addCallback(this, backCallback)
        SheetCoordinator.onSheetOpening = sheetOpening
        SheetCoordinator.windowBlurAllowed = blurAllowed

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) followStartWindow()
        if (app.isEngineReady) {
            boot.skip() // warm start: never mount the loader
            updateBackEnabled()
            onReady()
            afterLoader()
        } else {
            startBoot()
        }
        // Recreated (e.g. Settings › Appearance): return to the same destination and page.
        // Videos, Music and Photos restore from [restoredState] when they are built.
        pendingPhotoPickMax = savedInstanceState?.getInt(
            STATE_PENDING_PHOTO_PICK_MAX,
            PhotoLibrary.maxPhotosFor(Build.VERSION.SDK_INT),
        ) ?: PhotoLibrary.maxPhotosFor(Build.VERSION.SDK_INT)
        savedInstanceState?.getString(STATE_SCREEN)?.let { name ->
            Screen.restorable(name)?.let { navigation.navigateTo(it) }
        }
        handleOpenIntent(intent)
        // Restored after an IO read; until then onSaveInstanceState keeps them (a second rotation
        // in that window must not save the still-empty browser, DL-04).
        pendingTabRestore = savedInstanceState?.getBundle(STATE_TABS)
        lifecycleScope.launch {
            val pending = withContext(Dispatchers.IO) { app.stores.isClearPending }
            val tabs = pendingTabRestore
            pendingTabRestore = null
            if (pending) {
                runBrowsingDataClear(resumed = true)
            } else {
                tabs?.let { browser.restoreTabs(it) }
            }
        }
        pendingImportId = savedInstanceState?.getString("pending_import_id")
        updateBackEnabled()
        // A view's post made before it is attached runs right after the first traversal; one frame
        // later the first frame has been drawn on every API level (API 26–28 can postpone the first
        // draw to the second traversal). From then on, and once the loader has gone, the remaining
        // destinations are built while the main thread is idle (review P1-m1, perf P3).
        root.post {
            android.view.Choreographer.getInstance().postFrameCallback {
                firstFrameDrawn = true
                maybeStartDeferredBuilds()
            }
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        if (::navigation.isInitialized) outState.putString(STATE_SCREEN, navigation.current.name)
        // A screen still pending since a recreation is built here, so its restored state is handed on.
        val handOn = restoredState != null
        if (handOn || librarySlot.isBuilt) library.saveState(outState)
        if (handOn || musicSlot.isBuilt) music.saveState(outState)
        if (handOn || photosSlot.isBuilt) photos.saveState(outState)
        outState.putInt(STATE_PENDING_PHOTO_PICK_MAX, pendingPhotoPickMax)
        (pendingTabRestore ?: browserSlot.value?.saveTabs())?.let { outState.putBundle(STATE_TABS, it) }
        (pendingImportId ?: pendingImportFor?.id)?.let { outState.putString("pending_import_id", it) }
        outState.putBoolean(STATE_ASKED_MUSIC_BEFORE, askedMusicBeforePrompt)
    }

    // ================================================================ startup

    /**
     * Android 12+ shows the opening of the loading animation in its own start window
     * (drawable/splash_loader.xml). The boot loader takes over at the frame it has reached.
     */
    @RequiresApi(Build.VERSION_CODES.S)
    private fun followStartWindow() {
        splashScreen.setOnExitAnimationListener { startWindow ->
            // Its picture is a surface of its own that goes at once, while the app's next frame can take
            // a moment: removed directly, it leaves an empty dark screen (filmed). So the app is drawn
            // over it first, and it is taken away once that frame is on the screen.
            startWindow.translationZ = -1f
            if (boot.visibility == View.VISIBLE) {
                startWindow.iconAnimationStart?.let { started ->
                    boot.followStartWindow(java.time.Duration.between(started, java.time.Instant.now()).toMillis())
                }
                startWindow.viewTreeObserver.registerFrameCommitCallback { startWindow.post(startWindow::remove) }
                root.invalidate()
            } else {
                root.alpha = 0f
                root.animate().alpha(1f).setDuration(START_WINDOW_FADE_MS).withEndAction(startWindow::remove).start()
            }
        }
    }

    /** Settings › Reduce motion also holds for the start window, from the next start on. */
    private fun updateStartWindowMotion() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return
        val still = app.prefs.reduceMotion
        if (still == app.prefs.stillStartWindow) return
        splashScreen.setSplashScreenTheme(if (still) R.style.Theme_ZincCast_Launch_Still else android.content.res.Resources.ID_NULL)
        app.prefs.stillStartWindow = still
    }

    private fun startBoot() {
        boot.start(finished = { afterLoader() }, retry = { startBoot() })
        updateBackEnabled()
        lifecycleScope.launch {
            try {
                app.boot().await()
                onReady() // bind real data before the outro, so Home fades in complete
                boot.notifyBootSuccess()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                Log.e(TAG, "boot failed: ${e.javaClass.simpleName}: ${UrlRedaction.scrub(e.message)}")
                boot.notifyBootFailed("Zinc Cast couldn't start. Your library is safe.")
                updateBackEnabled()
            }
        }
    }

    /** After the loader has gone: one-time coachmark, and the accessibility hand-off. */
    private fun afterLoader() {
        loaderGone = true
        maybeStartDeferredBuilds()
        updateBackEnabled()
        applySystemBarAppearance(bootShowing = false)
        if (!ready) return
        // Startup metric (TTFD): Home is on screen with real data ("Fully drawn" in logcat).
        reportFullyDrawn()
        if (!app.prefs.coachmarkDone && !isRailMode()) nav.showCoachmark { app.prefs.coachmarkDone = true }
        root.announceForAccessibility("Zinc Cast, Home")
        pendingHandOver?.let { pendingHandOver = null; handOver(it) }
        updateBackEnabled()
    }

    /** Enables the Back callback only while the app itself handles Back (predictive back, API 33+/36). */
    private fun updateBackEnabled() {
        if (!::navigation.isInitialized) return
        val viewerOpen = photoViewerSlot.value?.isShowing == true
        backCallback.isEnabled = BackPolicy.appHandlesBack(
            bootVisible = boot.visibility == View.VISIBLE,
            pageFullscreen = browserSlot.value?.isFullscreen == true || viewerOpen,
            ringOpen = nav.isOpen,
            screen = navigation.current,
            browserCanGoBack = browserSlot.value?.canGoBack() == true,
            liveCanGoBack = liveSlot.value?.isShowingSubPage == true,
        ) || (navigation.current == Screen.HOME && homeSlot.value?.isSearching == true)
    }

    private fun onReady() {
        if (ready) return
        ready = true
        updateListening()
        chromecast.listener = chromecastListener
        // The Cast framework's synchronous set-up (~25 ms of main thread in a debug trace) is posted,
        // so it leaves the warm-start critical path: there onReady runs inside onCreate, before root
        // is attached, and the post waits for the first traversal (perf P2). A resumed session and
        // the routes still arrive through the listener; init() is idempotent and a released manager
        // ignores a late framework callback.
        root.post { if (!isDestroyed) chromecast.init() }
        notifications = MediaNotificationManager(
            this,
            onPlayAction = { press(true) },
            onPauseAction = { press(false) },
            onStopAction = { stopWithUndo("notification") },
            onSeekAction = { pos -> seekTv(pos) },
            onSkipAction = { delta -> skipBy(delta) },
            onVolumeAction = ::setTvVolume,
            acceptsEpoch = { epoch -> castTargets.of(castTargetKey()); castTargets.accepts(epoch) },
        )
        settingsSlot.ifBuilt { it.showEngineVersion(com.zinccast.core.coreVersion()) } // else when built
        nav.leftHanded = app.prefs.leftHanded
        nav.listMode = app.prefs.listNavigation
        app.stores.addListener(storesListener)
        app.tvPlaces.screen = this
        bindData()
        if (PhotoSlideshow.state.value.target != SlideTarget.TV && !engine.isSharing() && castPhotoInFlight.get() == 0) {
            launchClearCastCopies()
        }
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                render()
                launch { watchTvClosely() }
                followTvClock()
            }
        }
        // The engine asks the TV only while somebody listens. While something plays there this goes
        // on with the screen off, so the notification stays right and a queue goes on.
        lifecycleScope.launch {
            listening.collectLatest { on -> if (on) engine.events().collect { handle(it) } }
        }
        startDiscovery() // unawaited, after the critical path (boot-loader contract)
        refreshChannels(afterMs = 800) // playlists can be long: the first screen goes first
    }

    // ================================================================ layout

    /** Dark system-bar icons on the light palette, light icons on the dark one. */
    private fun applySystemBarAppearance(bootShowing: Boolean = ::boot.isInitialized && boot.visibility == View.VISIBLE && !app.isEngineReady) {
        val night = bootShowing || (resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES
        WindowCompat.getInsetsController(window, window.decorView).apply {
            isAppearanceLightStatusBars = !night
            isAppearanceLightNavigationBars = !night
        }
    }

    private fun isRailMode(): Boolean {
        val c = resources.configuration
        return RailMetrics.useRail(c.screenWidthDp, c.screenHeightDp)
    }

    private fun buildLayout() {
        root = FrameLayout(this).apply { setBackgroundColor(getColor(R.color.zinc_surface_0)) }
        content = FrameLayout(this) // destinations join it as they are built (addScreen)
        root.addView(content, FrameLayout.LayoutParams(-1, -1))

        rail = NavRailView(this)
        root.addView(rail, FrameLayout.LayoutParams(Zui.dp(this, RailMetrics.WIDTH_DP), -1, Gravity.START))

        stack = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            clipToPadding = false
            clipChildren = false
        }
        miniPlayer = MiniPlayerView(this)
        miniPlayer.setBackdrop(content)
        stack.addView(miniPlayer, LinearLayout.LayoutParams(-1, -2).apply {
            bottomMargin = Zui.dp(this@MainActivity, Zui.S2)
        })
        dock = CastDockView(this)
        dock.setBackdrop(content) // frosted over the screen content (never over a web page: Dock is hidden in Browser)
        stack.addView(dock, LinearLayout.LayoutParams(-1, -2))
        // The controls stand on their own ground: the list fades out before it reaches them.
        ground = View(this).apply {
            val bg = getColor(R.color.zinc_surface_0)
            background = android.graphics.drawable.GradientDrawable(android.graphics.drawable.GradientDrawable.Orientation.TOP_BOTTOM,
                intArrayOf(androidx.core.graphics.ColorUtils.setAlphaComponent(bg, 0), androidx.core.graphics.ColorUtils.setAlphaComponent(bg, 235), bg))
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }
        root.addView(ground, FrameLayout.LayoutParams(-1, 0, Gravity.BOTTOM))
        root.addView(stack, FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM))
        stack.addOnLayoutChangeListener { _, _, top, _, bottom, _, oldTop, _, oldBottom ->
            if ((bottom - top) != (oldBottom - oldTop)) {
                ground.post { ground.layoutParams = ground.layoutParams.apply { height = stack.height + Zui.dp(this@MainActivity, 36) } }
                stack.post { updateAnchor(); updateScreenInsets() }
            }
        }
        // The photo viewer joins root just above [stack] when it is built (photoViewerSlot).
        snackAnchor = View(this).apply { importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO }
        root.addView(snackAnchor, FrameLayout.LayoutParams(1, 1, Gravity.TOP))

        bannerText = Zui.text(this, ZType.BODY, R.color.zinc_text_primary)
        banner = Zui.hbox(this).apply {
            background = com.zinccast.app.ui.kit.ZincGlass.background(this@MainActivity, com.zinccast.app.ui.kit.GlassMaterial.CHROME, Zui.R_LG)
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
            val side = Zui.dp(this@MainActivity, 12)
            marginStart = side
            marginEnd = side
        })
        banner.addOnLayoutChangeListener { _, _, top, _, bottom, _, oldTop, _, oldBottom ->
            if ((bottom - top) != (oldBottom - oldTop)) {
                banner.post { applyTopInsets() }
            }
        }

        nav = QuarterDonutNavView(this)
        nav.backdrop = content
        nav.blurAllowed = blurAllowed // never record a web page into the ring's blur (R-01 / F-10)
        nav.beside = stack
        root.addView(nav, FrameLayout.LayoutParams(-1, -1))
        boot = BootLoaderView(this)
        root.addView(boot, FrameLayout.LayoutParams(-1, -1))

        navigation = NavigationManager(
            ::screenView,
            nav, rail, { browserSlot.value?.canGoBack() == true }, { browser.handleBack() }, ::onScreenChanged,
            liveCanGoBack = { liveSlot.value?.isShowingSubPage == true }, liveGoBack = { live.handleBack() },
        )
        content.background = homeGlow.takeIf { navigation.current == Screen.HOME }
        applyMode()
        root.viewTreeObserver.addOnGlobalLayoutListener { updateAnchor() }
    }

    private fun applyMode() {
        val railMode = isRailMode()
        val viewerOpen = photoViewerSlot.value?.isShowing == true
        rail.visibility = if (railMode && !viewerOpen) View.VISIBLE else View.GONE
        nav.visibility = if (railMode) View.GONE else View.VISIBLE
        if (railMode) { nav.cancelGesture(); nav.close(announce = false); nav.dismissCoach() }
        val start = railWidth()
        railStart = start
        (stack.layoutParams as FrameLayout.LayoutParams).marginStart = start
        ViewCompat.requestApplyInsets(root)
        val dockWidth = if (railMode) Zui.dp(this@MainActivity, 420).coerceAtMost(resources.displayMetrics.widthPixels - start) else -1
        // Portrait: START, never CENTER_HORIZONTAL. A centred vertical-LinearLayout child is offset by
        // (start margin − end margin), so the band-mode trigger reserve would shift it off-screen
        // instead of shortening it (seen on LDPlayer at 411 dp: mini player at −56 px).
        val dockGravity = if (railMode) Gravity.END else Gravity.START
        // Landscape: the chip moves to the bottom trailing corner.
        (dock.layoutParams as LinearLayout.LayoutParams).apply {
            width = dockWidth
            gravity = dockGravity
        }
        dock.setTrailing(railMode)
        dock.requestLayout()
        (miniPlayer.layoutParams as LinearLayout.LayoutParams).apply {
            width = dockWidth
            gravity = dockGravity
        }
        miniPlayer.requestLayout()
    }

    /** What the rail takes from the screen's start: its own width and a camera cutout beside it; 0 without a rail. */
    private fun railWidth() = if (isRailMode()) Zui.dp(this, RailMetrics.WIDTH_DP) + insetStart else 0

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        applyMode()
    }

    private fun applyInsets() {
        ViewCompat.setOnApplyWindowInsetsListener(root) { _, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout())
            val ime = insets.getInsets(WindowInsetsCompat.Type.ime())
            insetTop = bars.top; insetStart = bars.left; insetEnd = bars.right; insetBarsBottom = bars.bottom
            imeVisible = insets.isVisible(WindowInsetsCompat.Type.ime())
            insetBottom = if (imeVisible) ime.bottom else bars.bottom
            railWidth().let { w ->
                if (w > 0 && rail.layoutParams.width != w) rail.layoutParams = rail.layoutParams.apply { width = w }
                railStart = w
                (stack.layoutParams as FrameLayout.LayoutParams).marginStart = w
            }
            applyTopInsets()
            stack.setPadding(Zui.dp(this, Zui.S3), 0, Zui.dp(this, Zui.S3) + bars.right, bars.bottom + Zui.dp(this, Zui.S3))
            placeBanner()
            browserSlot.ifBuilt { it.setBottomInset(insetBottom) } // else when built
            updateChrome()
            insets
        }
    }

    private fun bannerSpace(): Int =
        if (::banner.isInitialized && banner.visibility == View.VISIBLE && banner.isLaidOut && banner.height > 0) {
            banner.height + Zui.dp(this, 16)
        } else {
            0
        }

    private fun applyTopInsets() {
        if (!::content.isInitialized || !::rail.isInitialized) return
        val bannerTop = bannerSpace()
        content.setPadding(railStart + (if (railStart > 0) 0 else insetStart), insetTop + bannerTop, insetEnd, 0)
        rail.setPadding(insetStart, insetTop + Zui.dp(this, 16) + bannerTop, 0, insetBarsBottom)
    }

    /** Places the Wi-Fi banner below the status bar and clear of the navigation rail. */
    private fun placeBanner() {
        if (!::banner.isInitialized || !::navigation.isInitialized) return
        val lp = banner.layoutParams as FrameLayout.LayoutParams
        val top = insetTop + Zui.dp(this, 8)
        val railW = if (::rail.isInitialized && rail.visibility == View.VISIBLE) {
            railWidth()
        } else {
            0
        }
        val start = Zui.dp(this, 12) + railW
        val end = Zui.dp(this, 12)
        if (lp.topMargin != top || lp.marginStart != start || lp.marginEnd != end) {
            // Assigned anew: start/end are turned into left/right only when layout params are set,
            // so changing them in place could leave the banner where it was.
            banner.layoutParams = FrameLayout.LayoutParams(lp).apply { topMargin = top; marginStart = start; marginEnd = end }
        }
    }

    /** Dock visibility per screen + keyboard (keyboard hides Dock and trigger, spec). */
    private fun updateChrome() {
        val s = navigation.current
        val railMode = isRailMode()
        val viewerOpen = photoViewerSlot.value?.isShowing == true
        val dockOn = !imeVisible && !viewerOpen && s != Screen.BROWSER && s != Screen.SETTINGS
        rail.visibility = if (railMode && !viewerOpen) View.VISIBLE else View.GONE
        stack.visibility = if (dockOn) View.VISIBLE else View.GONE
        // Beside the side menu the button stands in a corner and needs none.
        ground.isVisible = dockOn && !railMode
        nav.setTriggerVisible(!imeVisible && !viewerOpen && s != Screen.SETTINGS && !railMode && fullscreenHost == null)
        content.importantForAccessibility = if (viewerOpen || navOpen) {
            View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
        } else {
            View.IMPORTANT_FOR_ACCESSIBILITY_AUTO
        }
        val bgA11y = if (navOpen) {
            View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
        } else {
            View.IMPORTANT_FOR_ACCESSIBILITY_AUTO
        }
        stack.importantForAccessibility = bgA11y
        rail.importantForAccessibility = bgA11y
        // Reading a page with the bar slid away: the trigger tucks away with it.
        nav.setTriggerTucked(s == Screen.BROWSER && browserSlot.value?.chromeHidden == true)
        applyBottomPlan()
        // R-11: while the bar shows, pages end above the trigger's row so it never covers a site's own bottom bar.
        placeBanner()
        stack.post { updateAnchor(); updateScreenInsets() }
    }

    /** The corner trigger is shown (same rule as [updateChrome]'s setTriggerVisible). */
    private fun triggerOn(): Boolean {
        val viewerOpen = photoViewerSlot.value?.isShowing == true
        return !imeVisible && !viewerOpen && navigation.current != Screen.SETTINGS && !isRailMode() && fullscreenHost == null
    }

    private fun bottomInput(): BottomBandPolicy.Input {
        val d = dock.state
        return BottomBandPolicy.Input(
            widthDp = resources.configuration.screenWidthDp,
            railMode = isRailMode(),
            triggerOn = triggerOn(),
            stackOn = stack.isVisible,
            miniShown = miniPlayer.isVisible,
            dockIdle = d == DockState.NoTv || d == DockState.Looking || d is DockState.Connected,
        )
    }

    private var bandPlan: BottomBandPolicy.Plan? = null

    /**
     * R-02: one bottom band. An idle Dock folds into the mini player's TV button, and on wide-enough
     * portrait screens the trigger shares the topmost control's row (that control leaves room for it).
     * Cheap and idempotent: called on every Dock render.
     */
    private fun applyBottomPlan() {
        if (!::nav.isInitialized || !::navigation.isInitialized) return
        val plan = BottomBandPolicy.plan(bottomInput())
        val d = dock.state
        miniPlayer.setCastButton(plan.castInMini, (d as? DockState.Connected)?.tv)
        miniPlayer.setNextHidden(plan.hideNext)
        val dockVis = if (plan.showDock) View.VISIBLE else View.GONE
        if (dock.visibility != dockVis) dock.visibility = dockVis
        // Room for the trigger on its side of the topmost control (the stack's own side padding counts).
        val left = nav.leftHanded
        val sidePad = if (left) stack.paddingLeft else stack.paddingRight
        val reserve = (nav.triggerReservePx - sidePad).coerceAtLeast(0)
        val topIsMini = miniPlayer.isVisible
        fun reserveOn(v: View, on: Boolean) {
            val lp = v.layoutParams as LinearLayout.LayoutParams
            // The trigger side is physical (left/right); margins are relative, so mirror under RTL.
            val rtl = v.layoutDirection == View.LAYOUT_DIRECTION_RTL
            val start = if (on && left != rtl) reserve else 0
            val end = if (on && left == rtl) reserve else 0
            if (lp.marginStart != start || lp.marginEnd != end) {
                lp.marginStart = start; lp.marginEnd = end
                // Re-set, not requestLayout(): relative margins become the left/right margins that
                // LinearLayout measures with only when the params are resolved again (LDPlayer: the
                // reserve was ignored until the next configuration change).
                v.layoutParams = lp
            }
        }
        reserveOn(miniPlayer, plan.band && topIsMini)
        reserveOn(dock, plan.band && !topIsMini)
        bandPlan = plan
    }

    private fun updateScreenInsets() {
        // Content scrolls clear of the Dock and mini player, plus the trigger's row when it floats above them.
        val input = bottomInput()
        val plan = BottomBandPolicy.plan(input)
        val stackH = BottomBandPolicy.contentInset(
            plan, input,
            stackPx = if (stack.isVisible) stack.height else 0,
            systemPx = insetBottom,
            triggerBandPx = nav.triggerBandPx,
        )
        val miniMargin = (miniPlayer.layoutParams as? android.view.ViewGroup.MarginLayoutParams)?.bottomMargin ?: 0
        val miniH = if (stack.visibility == View.VISIBLE && miniPlayer.visibility == View.VISIBLE) {
            miniPlayer.height + miniMargin
        } else {
            0
        }
        // Pending destinations get these when they are built (screenBuilt).
        homeSlot.ifBuilt { it.setBottomInset(stackH) }
        librarySlot.ifBuilt { it.setBottomInset(stackH) }
        liveSlot.ifBuilt { it.setBottomInset(stackH) }
        musicSlot.ifBuilt {
            it.setBottomInset((stackH - miniH).coerceAtLeast(0))
            it.setMiniPlayerHeight(miniH)
        }
        photosSlot.ifBuilt {
            it.setBottomInset((stackH - miniH).coerceAtLeast(0))
            it.setMiniPlayerHeight(miniH)
        }
    }

    /** The view of a destination, built now if it is still pending (navigation needs it). */
    private fun screenView(s: Screen): View = when (s) {
        Screen.HOME -> home
        Screen.BROWSER -> browser
        Screen.VIDEOS -> library
        Screen.LIVE -> live
        Screen.MUSIC -> music
        Screen.PHOTOS -> photos
        Screen.SETTINGS -> settings
    }

    /** Adds a just-built destination to [content], keeping the stacking order of [Screen] whatever the build order. */
    private fun addScreen(s: Screen, v: View) {
        v.visibility = if (::navigation.isInitialized && navigation.current == s) View.VISIBLE else View.GONE
        val index = ScreenSlot.stackIndex((0 until content.childCount).map { screenOfView.getValue(content.getChildAt(it)).ordinal }, s.ordinal)
        screenOfView[v] = s
        content.addView(v, index, FrameLayout.LayoutParams(-1, -1))
    }

    /**
     * A destination was just built: catch it up on the insets, and (once the engine is ready) on
     * the cast state it missed while pending, for that screen only (review P1-n5).
     */
    private fun screenBuilt(castCatchUp: () -> Unit = {}) {
        updateScreenInsets()
        if (ready) castCatchUp()
    }

    /** The cast state the screens show, computed as [render] does. */
    private class CastNow(val tvName: String?, val casting: Boolean, val castingUrl: String?)

    private fun castNow(): CastNow {
        val sel = activeTarget()
        val st = castStatus()
        val casting = isCastingTo(sel, st)
        return CastNow(sel?.name, casting, if (casting) stableUrl(st.mediaUrl) else null)
    }

    /** True when the active target is playing, paused or loading media of its own session. */
    private fun isCastingTo(sel: CastTarget?, st: com.zinccast.core.PlaybackStatus): Boolean {
        val activeHere = sel != null && (st.rendererId == null || st.rendererId == sel.id)
        return activeHere && (st.state == PlaybackState.PLAYING || st.state == PlaybackState.PAUSED || st.state == PlaybackState.LOADING)
    }

    /**
     * Trigger centre = top of the topmost bottom control − 40 (12 gap + 28 radius),
     * or the bottom inset on screens without a Dock (including Browser, whose bar is at the top).
     */
    private fun updateAnchor() {
        if (!::nav.isInitialized) return
        val top: Float = when {
            stack.visibility == View.VISIBLE -> {
                val topInStack = if (miniPlayer.visibility == View.VISIBLE) {
                    miniPlayer.top.toFloat()
                } else {
                    dock.visibleTopInParent()
                }
                yInRoot(stack) + topInStack
            }
            // Browser's bar is at the top and Dock is hidden, so fall back to the bottom inset.
            else -> (root.height - insetBottom).toFloat()
        }
        val band = stack.isVisible && ::navigation.isInitialized &&
            BottomBandPolicy.plan(bottomInput()).band
        if (band) {
            // R-02: the trigger shares the topmost control's row; the scrim still dims the whole band
            // (the open ring takes every touch, so undimmed controls would look live).
            val bottomInStack = if (miniPlayer.isVisible) miniPlayer.bottom else dock.bottom
            val centerY = top + (yInRoot(stack) + bottomInStack - top) / 2f
            nav.setAnchorBand((root.height - insetBottom).toFloat(), centerY)
        } else {
            nav.setAnchorTop(top)
        }
        // Snackbars go above the trigger (portrait) or above the bottom controls (rail, band).
        val viewerOpen = photoViewerSlot.value?.isShowing == true
        val triggerOn = !imeVisible && !viewerOpen && navigation.current != Screen.SETTINGS && !isRailMode()
        snackAnchor.translationY = (if (triggerOn && !band) top - Zui.dp(this, 72) else top - Zui.dp(this, 4)).coerceAtLeast(insetTop.toFloat())
    }

    // ================================================================ wiring

    private val locA = IntArray(2)
    private val locB = IntArray(2)
    private fun yInRoot(v: View): Float {
        v.getLocationInWindow(locA); root.getLocationInWindow(locB)
        return (locA[1] - locB[1]).toFloat()
    }

    /** Page video fullscreen: the page's own view over everything, system bars hidden (swipe to peek). */
    private var fullscreenHost: FrameLayout? = null

    private fun setPageFullscreen(v: View?) {
        val ctl = WindowCompat.getInsetsController(window, window.decorView)
        fullscreenHost?.let { root.removeView(it); it.removeAllViews() }
        fullscreenHost = null
        if (v != null) {
            nav.cancelGesture(); nav.close(announce = false)
            fullscreenHost = FrameLayout(this).apply {
                setBackgroundColor(android.graphics.Color.BLACK)
                addView(v, FrameLayout.LayoutParams(-1, -1))
            }
            root.addView(fullscreenHost, FrameLayout.LayoutParams(-1, -1))
            ctl.systemBarsBehavior = androidx.core.view.WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            ctl.hide(WindowInsetsCompat.Type.systemBars())
            window.addFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        } else {
            ctl.show(WindowInsetsCompat.Type.systemBars())
            window.clearFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        }
        updateChrome()
        updateBackEnabled()
    }

    private fun wireScreens() {
        nav.onOpenList = { GoToSheet(this, nav.current) { d -> navigation.navigateTo(Screen.entries.first { it.destination == d }) }.show() }
        nav.onFirstUse = { app.prefs.coachmarkDone = true }
        nav.onOpenChanged = { open ->
            navOpen = open
            updateChrome()
            updateBackEnabled()
        }

        PhotoSlideshow.init(app)
        PhotoSlideshow.bindCaster(this) { castPhoto(it, fromSlideshow = true) }

        miniPlayer.onOpen = { openNowPlaying() }
        miniPlayer.onCast = { dock.onChipClick?.invoke() }
        // The mini player may already have shown itself (it applies its state on attach, before this
        // deferred wiring runs), so re-plan once now as well as on every later change (LDPlayer 411 dp:
        // the trigger sat on the mini player's buttons with no reserve until the next config change).
        val replanBottom = { stack.post { applyBottomPlan(); updateAnchor(); updateScreenInsets() } }
        miniPlayer.onShownChanged = { shown -> musicSlot.ifBuilt { it.setMusicBarShown(shown) }; replanBottom() }
        replanBottom()

        dock.onChipClick = { if (ready && (isCasting() || lost)) openRemote() else openDevices() }
        dock.onCancelConnecting = {
            // Stops waiting for the TV. A cast the TV already accepted is stopped too.
            val wasCasting = castJob?.isActive == true || photoCastJob?.isActive == true || PhotoSlideshow.state.value.target == SlideTarget.TV
            photoCastJob?.cancel()
            castJob?.cancel(); selectJob?.cancel()
            pendingCasts.clear()
            connectingTv = null; userCancelledAt = System.currentTimeMillis()
            if (chromecast.sessionState == ChromecastManager.SessionState.CONNECTING) {
                chromecastConnectRequested = false
                chromecastConnectingId = null
                chromecast.disconnect(stopCasting = false) // reported by nobody: the user chose it
                deviceSheet?.setConnecting(null)
            } else if (wasCasting) lifecycleScope.launch { runCatching { tvStop() } }
            endPhotoCastSession()
            render()
        }
        dock.onOpenRemote = { openRemote() }
        dock.onRetry = {
            castFailure = null
            lastCastRequest?.let { (u, t, at) -> castMedia(u, t, at, isAudio = lastCastIsAudio) }
                ?: lastCastPhoto?.let { item ->
                    photoCastJob?.cancel()
                    photoCastJob = lifecycleScope.launch { castPhoto(item, fromSlideshow = false) }
                }
                ?: render()
        }
        dock.onDismissError = { castFailure = null; render() }
        dock.onTogglePlay = { togglePlay() }
        dock.onStop = { stopWithUndo("bar") }
        dock.onChannel = { by -> stepChannel(if (by > 0) app.tvChannels.next() else app.tvChannels.previous()) }
    }

    /** Home's callbacks; runs when Home is built (homeSlot). */
    private fun wireHome() {
        home.onOpenSettings = { navigation.navigateTo(Screen.SETTINGS) }
        home.onSearch = ::handleInput
        home.onOpenUrl = { openInBrowser(it) }
        home.onAddShortcut = { AddShortcutSheet(this, null, null) { app.stores.addShortcut(it) }.show() }
        home.onEditShortcuts = { editShortcuts() }
        home.onResumeOnTv = ::resumeOnTv
        home.onFeaturedVisibilityChanged = { render() }
        home.onSearching = { updateBackEnabled() }
        home.onContinue = ::tapItem
        home.onContinueMore = ::moreOf
        home.onChannel = { c -> tapChannel(c, app.liveShelf.shown.favourites.map { it.channel }) }
        home.onAllChannels = { navigation.navigateTo(Screen.LIVE) }
        home.hits.source = object : com.zinccast.app.ui.components.SearchHits.Source {
            override suspend fun videos() = PhoneVideos.load(this@MainActivity)?.videos.orEmpty()
            override suspend fun songs() = searchableSongs()
            override suspend fun channels(): Sequence<List<LiveChannel>> { app.liveReady.await(); return app.liveShelf.lists() }
            override fun shortcuts() = app.stores.shortcuts
        }
        home.hits.onVideo = ::tapVideo
        home.hits.onSong = { t -> com.zinccast.app.media.MusicPlayback.playTracks(this, listOf(t), 0, false) }
        home.hits.onChannel = { c -> tapChannel(c, listOf(c)) }
        home.hits.onShortcut = { openInBrowser(it) }
        home.hits.onWeb = { words -> Input.classify(words)?.let(::handleInput) }
        home.featured.onResume = ::goOn
        home.featured.onAsk = ::tapItem
        home.featured.onOpenRemote = { openRemote() }
        home.featured.onTogglePlay = { togglePlay() }
        home.featured.onReconnect = { reconnect() }
        home.featured.onStop = { stopWithUndo("home") }
        home.featured.onResumeOnTv = ::resumeOnTv
        home.featured.onPlayOnPhone = { r -> withChannelHeaders(r) { h ->
            lifecycleScope.launch {
                val at = if (h != null) null else watched(r.url).of(r.url, r.durationMs ?: 0)?.positionMs ?: r.positionMs
                playOnPhone(r.url, r.title, headers = h, startAtMs = at)
            }
        } }
    }

    /** The Browser's callbacks; runs when it is built (browserSlot). */
    private fun wireBrowser() {
        browser.onSearch = ::handleInput
        browser.onAddShortcut = { AddShortcutSheet(this, null, null) { app.stores.addShortcut(it) }.show() }
        browser.onVisited = { title, url -> app.stores.recordVisit(title, url) }
        browser.desktopMode = app.prefs.desktopSite
        browser.onCastNow = { d ->
            val source = d.active
            when {
                source == null || !app.prefs.tapPlays -> openPageVideo(d)
                isCasting() && stableUrl(castStatus().mediaUrl) == source.url -> openRemote()
                else -> castMedia(source.url, d.pageTitle ?: browser.currentTitle ?: Input.mediaTitle(source.url), quick = true)
            }
        }
        browser.onCastButton = { d ->
            when {
                d.active != null -> openPageVideo(d) // a stream was identified: cast that, never the article URL
                ready && isCasting() -> openRemote()
                d.hasAnything -> openPageVideo(d)
                else -> snack("No video found on this page yet. Start the video, then tap Cast again.")
            }
        }
        // "Video found" is now the capsule's Cast pill (announced by BrowserScreen), not a snackbar
        // that covered the page and the navigation trigger.
        browser.onVideoFound = null
        browser.onChromeHidden = { updateChrome() }
        browser.onMessage = { snack(it) }
        browser.onFullscreen = { v -> setPageFullscreen(v) }
        browser.onBackStateChanged = { updateBackEnabled() }
        browser.onPageMenu = {
            val official = browser.currentUrl?.let { RestrictedSites.officialAppUrl(it) }
            val officialProvider = official?.let { RestrictedSites.match(it)?.provider }
            val site = browser.currentUrl?.let { AdRules.siteOf(it) }
            PageMenuSheet(
                context = this,
                title = browser.currentTitle ?: "New tab",
                url = browser.currentUrl,
                canForward = browser.canGoForward(),
                loading = browser.isLoading,
                desktop = app.prefs.desktopSite,
                onForward = { browser.goForward() },
                onReload = { if (browser.isLoading) browser.stopLoading() else browser.reload() },
                onAddShortcut = { AddShortcutSheet(this, browser.currentTitle, browser.currentUrl) { app.stores.addShortcut(it) }.show() },
                onShare = { browser.currentUrl?.let { u -> startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, u), "Share link")) } },
                onNewTab = { browser.showNewTab() },
                onHistory = { openBrowserHistory() },
                onDesktop = { on -> app.prefs.desktopSite = on; browser.desktopMode = on },
                onClearBrowsingData = { runBrowsingDataClear(resumed = false) },
                onSettings = { navigation.navigateTo(Screen.SETTINGS) },
                officialAppProvider = officialProvider,
                onOfficialApp = { official?.let { u -> openOfficialApp(u, officialProvider ?: "official") } },
                adsBlocked = site?.takeIf { app.prefs.blockAds }?.let { it !in app.prefs.sitesWithAds },
                onAdsBlocked = { on ->
                    site?.let { app.prefs.sitesWithAds = if (on) app.prefs.sitesWithAds - it else app.prefs.sitesWithAds + it }
                    browser.reload()
                },
            ).show()
        }
    }

    /** Videos' callbacks and queue count; runs when it is built (librarySlot). */
    private fun wireLibrary() {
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
        library.onPlay = ::tapVideo
        library.onPlayAll = { series, from ->
            playFolder(series.from(from).map { it.video }, onTv = activeTarget() != null) { reason ->
                snack(if (reason == QueueResult.Reason.QUEUE_FULL) "Queue is full (2,000 videos)" else "Couldn't load your Videos queue")
            }
        }
        library.nextUp = { series ->
            val memory = PlaybackMemory.shared(this)
            series.episodes.mapNotNull { e -> memory.get(PlaybackKeys.of(e.video.uri))?.takeIf { it.finished }?.let { e to it.updatedAt } }
                .maxByOrNull { it.second }?.let { series.next(it.first) }
        }
        library.onVideo = { v ->
            val store = (application as ZincApplication).queues.store(QueueKind.VIDEOS)
            val item = QueueItem(0, QueueKind.VIDEOS, v.uri, v.title, v.mime, v.durationMs, v.id)
            fun queueActionMessage(reason: QueueResult.Reason?, successMessage: String): String = when (reason) {
                null -> successMessage
                QueueResult.Reason.QUEUE_FULL -> "Queue is full (2,000 videos)"
                QueueResult.Reason.LOAD_FAILED -> "Couldn't load your Videos queue"
                else -> "This video can't be queued"
            }
            val folder = library.folderFrom(v)
            LocalVideoSheet(
                this,
                v,
                selectedName(),
                onCast = { castMedia(v.uri, v.title) },
                onPhone = { playOnPhone(v.uri, v.title, v.mime) },
                onAddToQueue = {
                    lifecycleScope.launch {
                        val reason = store.updateAwait { QueueOps.add(it, item) }
                        snack(queueActionMessage(reason, "Added to Videos queue"))
                    }
                },
                onPlayNext = {
                    lifecycleScope.launch {
                        val reason = store.updateAwait { QueueOps.playNext(it, item) }
                        snack(queueActionMessage(reason, "Plays next"))
                    }
                },
                fromHere = folder.size,
                onPlayFolder = { onTv ->
                    playFolder(folder, onTv) { reason -> snack(queueActionMessage(reason, "")) }
                },
            ).show()
        }
        library.onOpenQueue = { openVideoQueue() }
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                (application as ZincApplication).queues.store(QueueKind.VIDEOS).state.collect { load ->
                    val size = (load as? QueueLoad.Ready)?.queue?.size ?: 0
                    library.setQueueCount(size)
                }
            }
        }
    }

    /** Live TV's callbacks and first playlist load; runs when it is built (liveSlot). */
    private fun wireLive() {
        live.showLoadingPlaylists()
        lifecycleScope.launch {
            app.liveReady.await()
            refreshLive()
        }

        live.loaderFactory = { rec ->
            val loader = PlaylistLoader(
                source = sourceOf(rec),
                cache = metaCache(rec),
                downloader = { url ->
                    val p = engine.fetchPlaylist(url)
                    val list = p.channels.map {
                        it.toLiveChannel()
                    }
                    app.guides.setListed(rec.id, p.guideUrls)
                    list to p.skippedEntries.toInt()
                },
                scope = lifecycleScope,
                io = app.liveWriter,
                isOnline = { Connectivity.isOnline(this@MainActivity) },
                remote = rec.kind == PlaylistKind.URL,
                fetcher = if (rec.kind == PlaylistKind.URL) EnginePlaylistFetcher(engine) { app.guides.setListed(rec.id, it) } else null,
            )
            val collectorJob = lifecycleScope.launch {
                var prevSnap: PlaylistSnapshot? = null
                var prevCheck: Long? = null
                loader.state.collect { st ->
                    val failureTitle = st.failure?.let { PlaylistText.failure(it, st.snapshot != null).first }
                    val titleChanged = synchronized(lastFailureTitles) {
                        val old = lastFailureTitles[rec.id]
                        lastFailureTitles[rec.id] = failureTitle
                        old != failureTitle
                    }
                    val snapDownloaded = st.snapshot != null && st.snapshot !== prevSnap && !st.fromCache
                    prevSnap = st.snapshot
                    // "Not modified" brings no new copy, only a new time for the row (DL-02).
                    val rechecked = st.upToDate && st.checkedAt != prevCheck
                    prevCheck = st.checkedAt
                    if (snapDownloaded || titleChanged || rechecked) {
                        refreshLive()
                    }
                }
            }
            loaderCollectors[rec.id]?.cancel()
            loaderCollectors[rec.id] = collectorJob
            loader
        }

        live.onAddUrl = { url, title -> handleAddUrl(url, title) }
        live.onCancelAdd = {
            addJob?.cancel()
            addJob = null
            addGeneration++
            live.showAddPage(lastAddUrl)
        }
        live.onPickFile = {
            pendingImportFor = null
            pendingImportId = null
            pickPlaylist.launch(PLAYLIST_MIMES)
        }
        live.onImportAgain = { rec ->
            pendingImportFor = rec
            pendingImportId = rec.id
            pickPlaylist.launch(PLAYLIST_MIMES)
        }
        live.onRename = { rec, newTitle ->
            liveIo({ app.live.store.rename(rec.id, newTitle) }) { res ->
                when (res) {
                    is RenameResult.Committed -> {
                        if (res.degraded) scheduleRepair()
                        live.playlistRenamed(rec.id, newTitle)
                        refreshLive()
                    }
                    is RenameResult.Invalid, is RenameResult.NotCommitted -> {
                        snack("Couldn't save the name. Try again.")
                    }
                }
            }
        }
        live.onRemove = { rec ->
            liveIo({ app.live.store.remove(rec.id) }) { res ->
                when (res) {
                    is RemoveResult.Removed -> {
                        loaderCollectors.remove(rec.id)?.cancel()
                        synchronized(lastFailureTitles) { lastFailureTitles.remove(rec.id) }
                        live.playlistRemoved(rec.id)
                        app.stores.forgetChannelsOf(rec.id)
                        refreshLive()
                        snack("Playlist removed")
                    }
                    RemoveResult.Failed -> {
                        snack("Couldn't remove the playlist. Try again.")
                    }
                }
            }
        }
        live.onCopyLink = ::copyPlaylistLink
        live.onToggleFavorite = { rec, key, on, gen ->
            liveIo({
                val res = app.live.store.setFavorite(rec.id, key, on)
                val favs = app.live.store.favorites(rec.id)
                res to favs
            }) { (res, favs) ->
                when (res) {
                    is FavoriteResult.Committed -> {
                        if (res.degraded) scheduleRepair()
                        live.favoritesChanged(rec.id, key, gen, favs)
                        refreshLive()
                    }
                    is FavoriteResult.NotCommitted, is FavoriteResult.Invalid -> {
                        live.favoriteFailed(rec.id, key, gen, !on)
                    }
                    FavoriteResult.CapReached -> {
                        live.favoriteFailed(rec.id, key, gen, !on)
                        snack("You can star up to 50,000 channels in a playlist.")
                    }
                }
            }
        }
        live.unavailableProvider = { rec, cb ->
            if (rec.id == LEGACY_ID) {
                liveIo({ app.live.store.unavailable() }) { cb(it) }
            } else {
                cb(emptyList())
            }
        }
        live.onUnavailableAction = { entry, action ->
            when (action) {
                "open" -> {
                    if (refuseRestricted(entry.url)) {
                        // refused, snackbar shown
                    } else if (!com.zinccast.app.core.UnavailableLinks.canOpen(entry.url)) {
                        snack("This link can't be opened.")
                    } else if (!PhonePlayback.play(this, entry.url, entry.name, grantRead = false)) {
                        snack("No app on this phone can open this link.")
                    }
                }
                "copy" -> {
                    val cm = getSystemService(CLIPBOARD_SERVICE) as android.content.ClipboardManager
                    val clip = android.content.ClipData.newPlainText("Link", entry.url).apply {
                        val extras = description.extras ?: android.os.PersistableBundle()
                        if (Build.VERSION.SDK_INT >= 33) {
                            extras.putBoolean(android.content.ClipDescription.EXTRA_IS_SENSITIVE, true)
                        } else {
                            extras.putBoolean("android.content.extra.IS_SENSITIVE", true)
                        }
                        description.extras = extras
                    }
                    cm.setPrimaryClip(clip)
                    snack("Link copied")
                }
                "remove" -> {
                    liveIo({
                        val res = app.live.store.removeUnavailable(entry.hash)
                        val unav = app.live.store.unavailable()
                        res to unav
                    }) { (res, unav) ->
                        when (res) {
                            is CommitResult.Committed -> {
                                if (res.degraded) scheduleRepair()
                                live.unavailableChanged(LEGACY_ID, unav)
                                Snackbar.make(root, "Removed from favourites", 6000)
                                    .setAction("Undo") {
                                        liveIo({
                                            val restoreRes = app.live.store.restoreUnavailable(entry)
                                            val restoredUnav = app.live.store.unavailable()
                                            restoreRes to restoredUnav
                                        }) { (restoreRes, restoredUnav) ->
                                            if (restoreRes is CommitResult.Committed) {
                                                if (restoreRes.degraded) scheduleRepair()
                                                live.unavailableChanged(LEGACY_ID, restoredUnav)
                                            }
                                        }
                                    }
                                    .setAnchorView(anchorForSnack())
                                    .show()
                            }
                            is CommitResult.NotCommitted -> {
                                snack("Couldn't remove this favourite. Try again.")
                            }
                        }
                    }
                }
            }
        }
        live.onDismissNotice = { notice ->
            liveIo({
                app.live.store.noticeStore.dismiss(notice)
                app.live.store.noticeStore.pending()
            }) { notices ->
                live.bindNotices(notices)
            }
        }
        live.onLiveChannel = ::tapChannel
        live.onChannelMore = ::openLiveChannel
        live.searchChannels = { words -> app.liveShelf.search(words) }
        live.onBackStateChanged = { updateBackEnabled() }
    }

    /** Music's callbacks; runs when it is built (musicSlot). */
    private fun wireMusic() {
        music.onRequestPermission = {
            val perm = MusicMedia.permission
            val sp = getSharedPreferences("zinc_prefs", MODE_PRIVATE)
            askedMusicBeforePrompt = sp.getBoolean("asked_music", false)
            sp.edit().putBoolean("asked_music", true).apply()
            askMusic.launch(perm)
        }
        music.onOpenAppSettings = {
            startActivity(
                Intent(
                    android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                    android.net.Uri.fromParts("package", packageName, null),
                )
            )
        }
        music.onShowMessage = { snack(it) }
        music.onOpenNowPlaying = { openNowPlaying() }
        music.setMusicBarShown(miniPlayer.isVisible)
        music.onBackStateChanged = { updateBackEnabled() }
        music.selectedTvName = { selectedName() }
        music.onCastTrack = { t, playHere -> castMedia(t.uri, t.title, isAudio = true, phoneAction = playHere) }
    }

    /** Photos' callbacks; runs when it is built (photosSlot). */
    private fun wirePhotos() {
        photos.onPickPhotos = { maxItems ->
            if (maxItems > 0) {
                pendingPhotoPickMax = maxItems
                try {
                    pickPhotos.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
                } catch (_: IllegalArgumentException) {
                    pendingPhotoPickMax = PhotoLibrary.maxPhotosFor(Build.VERSION.SDK_INT)
                    snack("Couldn't open the photo picker")
                } catch (_: android.content.ActivityNotFoundException) {
                    pendingPhotoPickMax = PhotoLibrary.maxPhotosFor(Build.VERSION.SDK_INT)
                    snack("Couldn't open the photo picker")
                }
            }
        }
        photos.onOpenViewer = { startEntryId, slideshow ->
            nav.cancelGesture()
            nav.close(announce = false)
            photoViewer.show(startEntryId, slideshow)
            updateChrome()
            updateBackEnabled()
        }
        photos.onCastSlideshow = { showPhotoCastOptions(0L) }
        photos.onCastPhoto = { entryId ->
            val item = (app.queues.store(QueueKind.PHOTOS).state.value as? QueueLoad.Ready)
                ?.queue?.items?.firstOrNull { it.entryId == entryId }
            if (item != null) {
                castPhotoItem(item)
            } else {
                snack("Photos are still loading. Try again.")
            }
        }
        photos.onShowMessage = { snack(it) }
        photos.onBackStateChanged = { updateBackEnabled() }
    }

    /** The photo viewer's callbacks; runs when it is built (photoViewerSlot). */
    private fun wirePhotoViewer() {
        photoViewer.onClosed = {
            updateChrome()
            updateBackEnabled()
        }
        photoViewer.onCast = { item -> castPhotoItem(item) }
        photoViewer.onCastSlideshow = { startEntryId -> showPhotoCastOptions(startEntryId) }
    }

    /** Settings' callbacks; runs when it is built (settingsSlot). */
    private fun wireSettings() {
        settings.onClose = { navigation.navigateTo(Screen.HOME) }
        settings.onNavigationSettingsChanged = {
            nav.leftHanded = app.prefs.leftHanded; nav.listMode = app.prefs.listNavigation
        }
        settings.onTransparencyChanged = {
            dock.refreshGlass(); miniPlayer.refreshGlass()
            browserSlot.ifBuilt { it.refreshGlass() }; homeSlot.ifBuilt { it.refreshGlass() }
        }
        settings.onAppearanceChanged = { mode ->
            // AppCompat recreates the activity; the engine, casting session and stores live in the Application.
            androidx.appcompat.app.AppCompatDelegate.setDefaultNightMode(com.zinccast.app.core.ZincPrefs.nightModeFor(mode))
        }
        settings.onClearBrowsingData = { runBrowsingDataClear(resumed = false) }
        settings.onSaveBackup = backups::save
        settings.onRestoreBackup = backups::restore
    }

    private fun openBrowserHistory() {
        if (!ready) return
        BrowserHistorySheet(
            this,
            app.stores.history,
            System.currentTimeMillis(),
            onOpen = { url -> browser.load(url) },
            onClearHistory = { runHistoryClear() },
        ).show()
    }

    private fun runHistoryClear() {
        lifecycleScope.launch {
            val stores = app.stores
            val committed = HistoryClear.run(
                Dispatchers.IO, stores::clearHistory, stores::commitClearedHistory, stores::restoreHistory,
            ) { e -> Log.w(TAG, "history clear failed: ${e.javaClass.simpleName}") }
            if (!isActive) return@launch // the screen is gone
            snack(if (committed) "History cleared" else "Couldn't clear history. Try again.")
        }
    }

    private fun runBrowsingDataClear(resumed: Boolean) {
        if (browser.isClearing) return
        browser.beginClearing()
        snack(BrowserText.CLEARING)
        lifecycleScope.launch {
            // The browser is locked from beginClearing until clearBrowsingData finishes, so nothing
            // on the way there may hang or throw past it (DL-03). Zinc Cast's own history needs the
            // stores warmed up by boot; if boot stalls or anything fails, the pending marker stays
            // and the next start finishes the job. WebView data is cleared either way.
            var committed = false
            try {
                if (!resumed) {
                    withContext(Dispatchers.IO) { app.stores.setClearPending(true) }
                }
                val booted = withTimeoutOrNull(CLEAR_BOOT_WAIT_MS) {
                    runCatching { app.boot().await() }
                        .onFailure { if (it is CancellationException) throw it }
                        .isSuccess
                } == true
                if (booted) {
                    app.stores.clearBrowsingData()
                    committed = withContext(Dispatchers.IO) {
                        // Where videos were left is what was watched, so it goes too.
                        PlaybackMemory.shared(this@MainActivity).apply { load(); clear(); save() }
                        app.stores.commitClearedBrowsingData()
                    }
                } else {
                    Log.w(TAG, "browsing-data clear: startup not ready; history clears next start")
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "browsing-data clear: history step failed: ${e.javaClass.simpleName}")
            }
            browser.clearBrowsingData { outcome ->
                lifecycleScope.launch {
                    if (committed) {
                        runCatching { withContext(Dispatchers.IO) { app.stores.setClearPending(false) } }
                            .onFailure { if (it is CancellationException) throw it }
                    }
                    snack(clearedMessage(outcome, historyCleared = committed))
                }
            }
        }
    }

    private val homeGlow by lazy { com.zinccast.app.ui.screens.HomeGlow(this, around = content) }

    private fun onScreenChanged(s: Screen) {
        updateChrome()
        if (s == Screen.VIDEOS) { library.refresh(); showWatched() }
        if (s == Screen.MUSIC) {
            val hasPerm = MusicMedia.hasPermission(this)
            lastMusicPermission = hasPerm
            if (hasPerm) music.setPermissionDeniedPermanently(false)
            music.refresh()
        }
        if (s == Screen.PHOTOS) photos.refresh()
        content.background = homeGlow.takeIf { s == Screen.HOME }
        if (s == Screen.HOME) refreshContinue()
        if (ready) render()
        updateBackEnabled()
    }

    private fun bindData() {
        val st = app.stores
        home.bindShortcuts(st.shortcuts)
        refreshContinue()
        browserSlot.ifBuilt { it.bindNewTab(st.shortcuts, st.history) } // else when built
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
            is InputIntent.Media -> {
                if (refuseRestricted(i.url)) return
                MediaLinkSheet(this, i.url, selectedName(),
                    onCast = { castMedia(i.url, Input.mediaTitle(i.url)) },
                    onPhone = { playOnPhone(i.url, Input.mediaTitle(i.url)) },
                    onOpenInBrowser = { openInBrowser(i.url) }).show()
            }
        }
    }

    // ================================================================ state → UI

    private fun engineSelected(): Renderer? = if (ready) engine.selectedRenderer() else null

    /**
     * The device the app casts to. A Chromecast session (connected, connecting or suspended)
     * wins over the DLNA engine's selection; selecting either one ends the other (one active target).
     */
    private fun activeTarget(): CastTarget? = when {
        !ready -> null
        chromecast.isActive -> CastTarget(
            ChromecastManager.ID_PREFIX + (chromecast.connectedRouteId() ?: ""),
            chromecast.deviceName() ?: "Chromecast",
            chromecast = true,
        )
        dlnaSuppressed -> null
        else -> engineSelected()?.let { CastTarget(it.id, it.name, chromecast = false) }
    }

    /** Numbers the targets, so a button on a notification made for one TV never controls the next. */
    private val castTargets = com.zinccast.app.cast.TargetEpoch()

    private fun castTargetKey(): String? = when {
        chromecast.isActive -> "cast ${chromecast.remoteState.key} ${chromecast.connectedRouteId()}"
        else -> activeTarget()?.let { "dlna ${it.id}" }
    }

    /** DLNA engine playback events drive the UI only while the DLNA TV is the active target. */
    private fun dlnaIsTarget(): Boolean = !chromecast.isActive && !dlnaSuppressed

    /** Playback state of the active target, in the protocol-neutral model. */
    private fun castStatus(): com.zinccast.core.PlaybackStatus = when {
        chromecast.isActive -> chromecast.status()
        dlnaSuppressed -> IDLE_STATUS // the old DLNA TV is not a target: never show or control its playback
        else -> engine.playbackStatus()
    }

    private val IDLE_STATUS = com.zinccast.core.PlaybackStatus(
        rendererId = null, state = PlaybackState.IDLE, rawTransportState = "", mediaUrl = null, mediaTitle = null,
        positionMs = 0uL, durationMs = null, lastError = null,
    )

    // Controls for the active target (Dock, Remote, notification). DLNA calls go to the Rust engine.
    /** Play or pause: the buttons show it at once; if the TV says no, they go back and say so. */
    private fun press(play: Boolean) {
        tvPress.asked(play)
        render()
        lifecycleScope.launch {
            try { if (play) tvPlay() else tvPause() } catch (e: CancellationException) { throw e } catch (e: ZincException) {
                tvPress.refused()
                val why = ErrorText.describe(errorCode(e), ErrorText.Action.CONTROL, selectedName())
                if (remoteSheet?.isShowing == true) trackNote = why else snack(why)
                render()
            }
            // A TV that never follows: its own word counts again.
            delay(com.zinccast.app.cast.TvPress.FOLLOW_MS + 100)
            render()
        }
    }

    private suspend fun tvPlay() { if (chromecast.isActive) { chromecast.play() } else if (dlnaIsTarget()) engine.play() }
    private suspend fun tvPause() { if (chromecast.isActive) { chromecast.pause() } else if (dlnaIsTarget()) engine.pause() }
    private suspend fun tvStop() { if (chromecast.isActive) { chromecast.stop() } else if (dlnaIsTarget()) engine.stop() }
    private suspend fun tvSeek(positionMs: ULong) {
        if (chromecast.isActive) { chromecast.seek(positionMs.toLong()) } else if (dlnaIsTarget()) engine.seek(positionMs)
    }
    private suspend fun tvRefreshStatus() {
        if (!dlnaIsTarget()) render() else engine.refreshStatus()
    }
    private fun selectedName(): String? = activeTarget()?.name
    private fun isCasting(): Boolean {
        val st = castStatus()
        return st.state == PlaybackState.PLAYING || st.state == PlaybackState.PAUSED || st.state == PlaybackState.LOADING
    }

    private fun isLostStatus(st: com.zinccast.core.PlaybackStatus) =
        st.state == PlaybackState.UNKNOWN && st.lastError != null && st.mediaUrl != null

    /** The TV's place in the video between two of its answers, and right after a skip. */
    private val tvClock = com.zinccast.app.cast.TvClock(android.os.SystemClock::elapsedRealtime)

    /** The TV is playing something: only then its time has to be followed. */
    private val tvPlays = kotlinx.coroutines.flow.MutableStateFlow(false)

    private fun report(st: com.zinccast.core.PlaybackStatus) {
        tvPlays.value = st.state == PlaybackState.PLAYING
        tvClock.report(st.positionMs.toLong(), st.durationMs?.toLong(), st.state == PlaybackState.PLAYING, st.mediaUrl)
        if (st.state == PlaybackState.PLAYING || st.state == PlaybackState.PAUSED) {
            tvQueue.played(tvClock.position(), st.durationMs?.toLong())
            tvPress.report(st.state == PlaybackState.PLAYING, st.mediaUrl)
        }
    }

    // ---------------------------------------------------------------- queue and sleep timer on the TV

    private val listening = kotlinx.coroutines.flow.MutableStateFlow(false)
    private var started = false
    private val tvQueue get() = app.tvQueue
    private val tvPress get() = app.tvPress
    /** Asked to cast from a queue; it counts once the cast really begins (the user may still say no). */
    private var queueAsk: QueueItem? = null
    private val tvSleep get() = app.tvSleep
    private var tvSleepJob: Job? = null

    private fun updateListening() {
        listening.value = started || isCasting() || castJob?.isActive == true
    }

    /** Tells Videos how far each video was watched, on the phone and on TVs. */
    private fun showWatched() {
        lifecycleScope.launch { library.setProgress(watched()) }
    }

    /** Where every video was left, on this phone and on TVs. */
    private suspend fun watched(url: String? = null): com.zinccast.app.core.WatchProgress {
        val memory = PlaybackMemory.shared(this)
        withContext(Dispatchers.IO) { memory.load(); url?.let { com.zinccast.app.player.PhoneFileNames.learn(applicationContext, it) } }
        return com.zinccast.app.core.WatchProgress(memory::get, app.stores.casts)
    }

    /** "Continue watching" on Home goes on where the video was left last, also if that was on this phone. */
    private fun freshenResume() {
        val r = app.stores.resumeCandidate()?.takeIf { !it.needsHeaders } ?: return
        lifecycleScope.launch {
            watched(r.url)
            val m = PlaybackMemory.shared(this@MainActivity).get(PlaybackKeys.of(r.url)) ?: return@launch
            if (m.updatedAt > r.at && m.durationMs > 0 && !isCasting()) {
                app.stores.recordCast(r.copy(positionMs = m.positionMs, durationMs = m.durationMs, at = m.updatedAt))
            }
        }
    }

    private fun castFromQueue(item: QueueItem, startAtMs: Long? = null) {
        queueAsk = item
        castMedia(item.uri, item.title, startAtMs, isAudio = item.kind == QueueKind.MUSIC)
    }

    /**
     * Plays [videos] one after the other: they become the Videos queue, which goes on by itself on
     * the phone and on the TV. The first one asks whether to resume, if it was left in the middle.
     */
    private fun playFolder(videos: List<com.zinccast.app.model.LocalVideo>, onTv: Boolean, failed: (QueueResult.Reason) -> Unit) {
        val store = app.queues.store(QueueKind.VIDEOS)
        val items = videos.take(com.zinccast.app.core.queue.QueueLimits.MAX_ITEMS)
            .map { QueueItem(0, QueueKind.VIDEOS, it.uri, it.title, it.mime, it.durationMs, it.id) }
        fun play() {
            lifecycleScope.launch {
                val first = videos.first()
                val startMs = watched().of(first.uri, first.durationMs)?.positionMs ?: 0
                store.updateAwait { QueueOps.replaceAll(it, items, startMs) }?.let { failed(it); return@launch }
                if (onTv) (store.state.value as? QueueLoad.Ready)?.queue?.current?.let { castFromQueue(it) }
                else PlayerActivity.startQueue(this@MainActivity, QueueKind.VIDEOS)
            }
        }
        lifecycleScope.launch {
            val queued = store.awaitLoaded().items
            val inFolder = library.folderOf(videos.first()).mapTo(HashSet()) { it.uri }
            // Only a queue made of this folder's videos is given up without a question.
            if (queued.all { it.uri in inFolder }) play()
            else com.zinccast.app.ui.sheets.confirmReplaceQueue(this@MainActivity, queued.size, items.size, ::play)
        }
    }

    /** Called when a cast begins: from the queue it was asked from, or from none. */
    private fun noteQueue(url: String) {
        val item = queueAsk?.takeIf { it.uri == url }
        queueAsk = null
        if (item == null) { tvQueue.casting(url); return }
        tvQueue.began(item)
        app.queues.store(item.kind).update { QueueOps.select(it, item.entryId) }
    }

    /** The queue's next item, after one ended on the TV or on the remote's "Next". */
    private fun castNextInQueue() {
        val kind = tvQueue.kind ?: return
        val tv = activeTarget() ?: return
        lifecycleScope.launch {
            var next: QueueItem? = null
            app.queues.store(kind).updateAwait(tvQueue.advance { next = it })
            val item = next ?: return@launch
            // Nobody may be there to answer, so one that was left in the middle just goes on, and says so.
            val at = if (kind == QueueKind.MUSIC) null
                else watched(item.uri).of(item.uri, item.durationMs)?.let { Beginning.of(it.positionMs, it.durationMs, byHand = false) as? Beginning.GoOn }
            if (activeTarget()?.id != tv.id) return@launch
            queueAsk = item
            executeCast(item.uri, item.title, tv, at?.positionMs ?: 0, isAudio = kind == QueueKind.MUSIC, mayAsk = false)
            if (at != null) Snackbar.make(root, "“${Zui.readableName(item.title)}” goes on from ${Zui.formatTime(at.positionMs)}.", 8_000)
                .setAction("Start over") { queueAsk = item; castMedia(item.uri, item.title, 0) }
                .setAnchorView(anchorForSnack()).show()
        }
    }

    private fun upcomingOnTv(): QueueItem? {
        val kind = tvQueue.kind ?: return null
        return tvQueue.upcoming((app.queues.store(kind).state.value as? QueueLoad.Ready)?.queue)
    }

    private fun openTvSleepTimer() {
        val now = android.os.SystemClock.elapsedRealtime()
        com.zinccast.app.player.SleepTimerSheet(this, tvSleep.choice, tvSleep.status(now)) { setTvSleep(it) }.show()
    }

    /** Stops the TV after a time or when the video ends; what was seen can be resumed later. */
    private fun setTvSleep(choice: com.zinccast.app.player.SleepTimer.Choice) {
        val now = android.os.SystemClock::elapsedRealtime
        tvSleep.set(choice, now())
        tvSleepJob?.cancel()
        tvSleepJob = if (tvSleep.remainingMs(now()) == null) null else lifecycleScope.launch {
            while (!tvSleep.expired(now())) delay(tvSleep.remainingMs(now())?.coerceIn(1, 30_000) ?: return@launch)
            if (isCasting()) stopWithUndo("sleep timer") else tvSleep.cancel()
        }
        render()
    }

    private fun endTvSleep() { tvSleep.cancel(); tvSleepJob = null }

    private fun remoteModel(st: com.zinccast.core.PlaybackStatus) = RemoteModel(
        selectedName() ?: "TV", st.copy(positionMs = tvClock.position().toULong()), stalled, lost,
        isLocal(st.mediaUrl) || st.mediaUrl?.startsWith("content:") == true,
        stream = streamNow?.takeIf { dlnaIsTarget() && it.first == st.mediaUrl }?.second,
        sound = filmSound?.takeIf { it.convertible && it.url == stableUrl(st.mediaUrl) }
            ?.let { if (it.converted) "converted from ${it.name}" else "${it.name}, sent as it is" },
        audio = tvVideo()?.let(phoneFilms::shown)?.sound,
        subtitles = tvVideo()?.let(phoneFilms::shown)?.subtitles,
        changing = changingTracks, note = trackNote,
        next = upcomingOnTv()?.let { Zui.readableName(it.title) },
        channel = channelOnTv(st)?.let { c -> app.tvChannels.let { RemoteModel.OnTv(c.name, onNow(c), it.canStep, it.lastChannel?.name) } },
        picture = stableUrl(st.mediaUrl)?.takeIf { it.startsWith("content://media/") },
        waitingFor = tvPress.waitingFor,
        // Near the end some TVs report a pause before they stop.
        pausedByTv = tvPress.pausedByTv && dlnaIsTarget() && (st.durationMs?.toLong() ?: Long.MAX_VALUE) - tvClock.position() > 5_000,
        queue = tvQueue.kind?.takeIf { it != QueueKind.PHOTOS }?.let { "${it.label} queue" },
        sleep = tvSleep.takeIf { it.choice != com.zinccast.app.player.SleepTimer.Choice.Off }?.status(android.os.SystemClock.elapsedRealtime()))

    /**
     * While the app is in front, the TV is asked about once a second, so what its own remote does
     * shows here at once. The engine keeps that up for half a minute after each time it is told to.
     */
    private suspend fun watchTvClosely() {
        while (true) {
            if (dlnaIsTarget() && isCasting() && !lost) {
                try { engine.refreshStatus() } catch (_: ZincException) { /* the engine says so itself once it is lasting */ }
            }
            delay(20_000)
        }
    }

    /** Moves the time on the remote, the Dock and Home with the picture on the TV. */
    private suspend fun followTvClock() {
        tvPlays.collectLatest { plays ->
            var shown = -1L
            while (plays) {
                delay(250)
                if (lost || castStatus().state != PlaybackState.PLAYING) continue
                // Drawn once a second, when the second turns.
                val second = tvClock.position() / 1_000
                if (second == shown) continue
                shown = second
                showTvPosition(castStatus().durationMs?.toLong())
            }
        }
    }

    private fun showTvPosition(dur: Long?) {
        val pos = tvClock.position()
        dock.updateProgress(dur?.takeIf { it > 0 }?.let { pos.toFloat() / it })
        home.featured.updatePosition(pos, dur)
        remoteSheet?.takeIf { it.isShowing }?.showPosition(pos)
    }

    private fun render() {
        if (!ready) return
        val sel = activeTarget()
        val st = castStatus()
        report(st)
        if (isLostStatus(st) && sel != null) lost = true
        val casting = isCastingTo(sel, st)
        val title = st.mediaTitle ?: st.mediaUrl?.let { Input.mediaTitle(it) } ?: "Video"
        val dur = st.durationMs?.toLong()
        val position = tvClock.position()
        val progress = if (dur != null && dur > 0) position.toFloat() / dur else null
        val buffering = st.state == PlaybackState.LOADING
        val plays = tvPress.waitingFor ?: (st.state == PlaybackState.PLAYING)

        if (casting) castFailure = null
        val dockState = when {
            connectingTv != null -> DockState.Connecting(connectingTv!!)
            castFailure != null -> DockState.Failed(castFailure!!.first, castFailure!!.second, lastCastRequest != null || lastCastPhoto != null)
            lost && sel != null -> DockState.Lost(TvNames.short(sel.name))
            casting -> channelOnTv(st).let { channel ->
                DockState.Casting(channel?.name ?: title, TvNames.short(sel!!.name), plays, buffering, progress,
                    asChip = navigation.current == Screen.HOME && home.isFeaturedVisible,
                    picture = stableUrl(st.mediaUrl)?.takeIf { it.startsWith("content://media/") },
                    channel = channel != null && app.tvChannels.canStep)
            }
            sel != null -> DockState.Connected(TvNames.short(sel.name))
            scanJob?.isActive == true -> DockState.Looking
            else -> DockState.NoTv
        }
        dock.render(dockState)
        applyBottomPlan()
        home.featured.render(when {
            lost && sel != null && st.mediaUrl != null -> Featured.Lost(title, TvNames.short(sel.name))
            casting -> Featured.Casting(title, TvNames.short(sel!!.name), position, dur, plays, buffering, stableUrl(st.mediaUrl))
            else -> resumeItem()?.let { Featured.Resume(it) } ?: Featured.Welcome
        })
        val featuredUrl = (home.featured.state as? Featured.Resume)?.item?.uri ?: stableUrl(st.mediaUrl)
        // Pending destinations catch up when they are built (each slot's screenBuilt).
        librarySlot.ifBuilt { it.setCasting(if (casting) stableUrl(st.mediaUrl) else null, sel?.name) }
        home.bindContinue(continueItems ?: app.stores.casts.filter { it.isUnfinished }.map { Featured.itemOf(it) }, featuredUrl)
        liveSlot.ifBuilt { it.setCasting(if (casting) channelOnTv(st)?.streamUrl else null) }
        browserSlot.ifBuilt { it.setCasting(casting, sel?.name) }
        photosSlot.ifBuilt { it.setTvAvailable(sel?.name) }
        photoViewerSlot.ifBuilt { it.setTvAvailable(sel?.name) }
        remoteSheet?.takeIf { it.isShowing }?.bind(remoteModel(st))
        notifications?.updatePlayback(sel?.name, st, castTargets.of(castTargetKey()))
        updateListening()
        if (lost && dlnaIsTarget() && sel != null) reconnector.start() else reconnector.stop()
        followTvVolume()
        if (chromecast.isActive) giveVolumeButtons(chromecast.remoteState)
        stack.post { updateAnchor() }
    }

    /** Playback state change of the active target (DLNA engine event or Chromecast status). */
    private fun onTvPlaybackState(status: com.zinccast.core.PlaybackStatus) {
        // The engine publishes Unknown + last_error after repeated poll failures: that is "lost".
        when (status.state) {
            PlaybackState.UNKNOWN -> if (isLostStatus(status)) lost = true
            PlaybackState.PLAYING, PlaybackState.PAUSED, PlaybackState.LOADING, PlaybackState.STOPPED -> lost = false
            else -> Unit
        }
        if (status.state == PlaybackState.PLAYING) stalled = false
        if (status.state == PlaybackState.PLAYING || status.state == PlaybackState.PAUSED) {
            sawPlayingSinceAppCast = true
        }
        if (status.state == PlaybackState.STOPPED || status.state == PlaybackState.IDLE) {
            val recentAppCast = lastAppCastAtMs > 0L &&
                (android.os.SystemClock.elapsedRealtime() - lastAppCastAtMs) < 5_000L
            // Ended on the TV = it was showing our cast (PLAYING/PAUSED seen) and then stopped,
            // outside the grace window in which renderers report STOPPED while switching media.
            if (!recentAppCast && sawPlayingSinceAppCast) {
                sawPlayingSinceAppCast = false
                PhotoSlideshow.onRemoteEnded()
                val sleep = tvSleep.choice == com.zinccast.app.player.SleepTimer.Choice.EndOfItem
                if (sleep) endTvSleep()
                if (tvQueue.item != null && tvQueue.endedByItself() && !sleep) castNextInQueue()
            }
            if (PhotoSlideshow.state.value.target != SlideTarget.TV &&
                !engine.isSharing() &&
                castPhotoInFlight.get() == 0
            ) {
                currentCastCopyFile = null
                launchClearCastCopies()
            }
        }
        saveProgress(force = status.state != PlaybackState.PLAYING)
        render()
    }

    /** Position update of the active target. */
    private fun onTvPosition(durationMs: ULong?) {
        lost = false
        val st = castStatus()
        report(st)
        showTvPosition(durationMs?.toLong())
        remoteSheet?.takeIf { it.isShowing }?.bind(remoteModel(st))
        saveProgress(force = false)
    }

    private fun handle(e: EngineEvent) {
        when (e) {
            is EngineEvent.RendererDiscovered, is EngineEvent.RendererUpdated, is EngineEvent.RendererLost -> {
                if (e is EngineEvent.RendererLost && dlnaIsTarget()) {
                    val selId = engineSelected()?.id
                    if (selId != null && e.renderer.id == selId && isCasting()) lost = true
                    if (selId == null || e.renderer.id == selId) {
                        PhotoSlideshow.onRemoteEnded()
                    }
                }
                if (e !is EngineEvent.RendererLost) welcomeBack(if (e is EngineEvent.RendererDiscovered) e.renderer else (e as EngineEvent.RendererUpdated).renderer)
                updateDeviceSheet(); render()
            }
            is EngineEvent.RendererSelected -> {
                if (engineSelected() == null && dlnaIsTarget()) {
                    PhotoSlideshow.onRemoteEnded()
                }
                render()
            }
            is EngineEvent.PlaybackStateChanged -> {
                // A Chromecast session reports its own state (chromecastListener).
                if (dlnaIsTarget()) onTvPlaybackState(e.status)
            }
            is EngineEvent.PositionUpdated -> {
                if (dlnaIsTarget()) onTvPosition(e.durationMs)
            }
            is EngineEvent.PlaybackStalled -> {
                if (!dlnaIsTarget()) return
                stalled = true
                Snackbar.make(root, "${selectedName() ?: "The TV"} has been buffering for a while.", Snackbar.LENGTH_LONG)
                    .setAction("Options") { openRemote() }.setAnchorView(anchorForSnack()).show()
                render()
            }
            is EngineEvent.CastFailed -> {
                if (!dlnaIsTarget()) return
                Log.w(TAG, "CastFailed event: ${e.error.code}: ${UrlRedaction.scrub(e.error.message)}")
                val cancelledRecently = System.currentTimeMillis() - userCancelledAt < 30_000
                if (castJob?.isActive != true && !cancelledRecently) { // one message per failure; none after Cancel
                    connectingTv = null
                    reportCastFailure(describeCastError(e.error.code, selectedName(), UrlRedaction.scrub(e.error.message), lastCastIsAudio))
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
                placeBanner()
                applyTopInsets()
                if (e.available) {
                    startDiscovery()
                    if (lost && dlnaIsTarget()) reconnector.restart()
                }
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
                lifecycleScope.launch { findRememberedTv() }
            }
        }
    }

    private fun openDevices() {
        if (!ready) return
        val pending = pendingCasts.current
        val media = pending as? PendingCast.Media
        val sheet = deviceSheet?.takeIf { it.isShowing } ?: DeviceSheet(this, ::selectRenderer, { startDiscovery() }, ::addByAddress,
            media = when (pending) {
                is PendingCast.Media -> {
                    val u = pending.url
                    val kind = if (pending.audio && Input.mediaKind(u) == "Video") "Audio" else Input.mediaKind(u)
                    pending.title to "$kind · ${if (u.startsWith("content://")) "On this phone" else UrlRedaction.playlistLabel(u)}"
                }
                is PendingCast.Photo -> Zui.readableName(pending.item.title) to "Photo · On this phone"
                is PendingCast.Slideshow -> "Photo slideshow" to "Photos · On this phone"
                null -> null
            },
            onCancelConnect = { dock.onCancelConnecting?.invoke() },
            onPhone = media?.let { m ->
                {
                    pendingCasts.clear()
                    if (m.onPhone != null) m.onPhone.invoke() else playOnPhone(m.url, m.title)
                }
            },
            phoneSubtitle = if (media?.audio == true) "Listen here instead of on a TV" else "Watch here instead of on a TV",
            onSelectChromecast = ::selectChromecast,
        ).also {
            it.afterDismiss = {
                pendingCasts.clear() // X, Back or outside tap: a later connect must not cast
                chromecast.setDiscovery(false)
            }
            deviceSheet = it
        }
        sheet.show()
        chromecast.setDiscovery(true)
        updateDeviceSheet()
        startDiscovery()
    }

    private fun updateDeviceSheet() {
        if (!ready) return
        val selectedId = when {
            chromecast.isActive -> chromecast.connectedRouteId()?.let { ChromecastManager.ID_PREFIX + it }
            dlnaSuppressed -> null
            else -> engineSelected()?.id
        }
        deviceSheet?.takeIf { it.isShowing }?.update(engine.renderers(), selectedId, scanJob?.isActive == true, wifi,
            chromecast.devices(), castAvailable = chromecast.available != false)
    }

    /**
     * The TV chosen last is there: connected again without a tap, unless a TV is connected, being
     * chosen or the user is looking at the list. Nothing is cast by it. A lost TV that came back
     * with another address needs a new connection too.
     */
    private fun welcomeBack(r: Renderer) {
        if (r.id != tvMemory.id || chromecast.isActive || chromecastConnectRequested) return
        if (selectJob?.isActive == true || castJob?.isActive == true || deviceSheet?.isShowing == true) return
        val selected = engineSelected()
        val moved = lost && selected?.id == r.id && selected.address != r.address
        if (moved || (selected == null && !dlnaSuppressed)) selectRenderer(r)
    }

    /** A TV that was added by its address may be one that a search can't find. */
    private suspend fun findRememberedTv() {
        val location = tvMemory.location ?: return
        if (engineSelected() != null || engine.renderers().any { it.id == tvMemory.id }) return
        try {
            welcomeBack(engine.addRenderer(location))
        } catch (e: ZincException) {
            Log.i(TAG, "the remembered TV isn't there: ${errorCode(e)}")
        }
    }

    private suspend fun askLostTv(): Boolean = try {
        engine.refreshStatus()
        lost = false; render()
        true
    } catch (e: ZincException) {
        Log.i(TAG, "the TV is still not answering: ${errorCode(e)}")
        startDiscovery() // it may have a new address
        false
    }

    private fun selectRenderer(r: Renderer) {
        if (chromecast.isActive) {
            // One active target: choosing a DLNA TV ends the Chromecast session (and its cast) now;
            // the session's late callbacks are ignored by the manager.
            chromecastConnectRequested = false
            chromecastConnectingId = null
            lastChromecastState = null
            castJob?.cancel()
            lost = false
            endPhotoCastSession()
            chromecast.disconnect(stopCasting = true)
            stopAnyShare() // a phone file shared with the Chromecast (C2) is for it only
        }
        dlnaSuppressed = false
        val previousId = engineSelected()?.id
        deviceSheet?.setConnecting(r.id)
        connectingTv = r.name; render()
        selectJob?.cancel()
        selectJob = lifecycleScope.launch {
            try {
                val chosen = engine.selectRenderer(r.id)
                connectingTv = null; lost = false
                tvMemory.remember(chosen.id)
                if (previousId != null && previousId != chosen.id) {
                    endPhotoCastSession()
                }
                runPendingAfterConnect(chosen.name)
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

    /** After a TV (DLNA or Chromecast) is connected: send what the user was casting, if anything. */
    private fun runPendingAfterConnect(name: String) {
        val pending = pendingCasts.take() // before the sheet closes: closing it clears the ask
        deviceSheet?.setConnecting(null)
        deviceSheet?.dismiss()
        render()
        when (pending) {
            is PendingCast.Media -> castMedia(pending.url, pending.title, pending.startAtMs, isAudio = pending.audio)
            is PendingCast.Photo -> {
                photoCastJob?.cancel()
                photoCastJob = lifecycleScope.launch { castPhoto(pending.item, fromSlideshow = false) }
            }
            is PendingCast.Slideshow -> startTvSlideshow(pending.startEntryId)
            null -> snack("Connected to $name")
        }
    }

    /** Connects to a Chromecast; the session outcome arrives in [chromecastListener]. */
    private fun selectChromecast(d: ChromecastManager.Device) {
        val id = ChromecastManager.ID_PREFIX + d.routeId
        selectJob?.cancel()
        // One active target: stop what a DLNA TV is playing for us before switching.
        if (engineSelected() != null && (castJob?.isActive == true || isCasting())) {
            castJob?.cancel()
            lifecycleScope.launch { runCatching { engine.stop() } }
        }
        endPhotoCastSession()
        if (engine.isSharing()) { shares.stopAll(); LocalCastService.stop(this) }
        dlnaSuppressed = true
        chromecastConnectRequested = true
        chromecastConnectingId = id
        tvMemory.forget() // the Cast SDK remembers this one
        deviceSheet?.setConnecting(id)
        connectingTv = d.name; render()
        if (!chromecast.connect(d.routeId)) {
            chromecastConnectRequested = false
            connectingTv = null
            deviceSheet?.setFailed(id, ChromecastMedia.SESSION_FAILED)
            render()
        }
    }

    private val chromecastListener = object : ChromecastManager.Listener {
        override fun onDevicesChanged() = updateDeviceSheet()

        override fun onSessionChanged(state: ChromecastManager.SessionState, deviceName: String?, error: String?) {
            when (state) {
                ChromecastManager.SessionState.CONNECTING -> connectingTv = deviceName ?: "Chromecast"
                ChromecastManager.SessionState.CONNECTED -> {
                    connectingTv = null; lost = false; stalled = false
                    chromecastConnectingId = null
                    if (chromecastConnectRequested) {
                        chromecastConnectRequested = false
                        runPendingAfterConnect(deviceName ?: "Chromecast")
                    }
                }
                ChromecastManager.SessionState.SUSPENDED -> lost = true
                ChromecastManager.SessionState.NONE -> {
                    // Only ends the app didn't ask for arrive here (the manager drops callbacks of
                    // sessions the user ended): the TV slideshow can't continue.
                    connectingTv = null; lost = false; lastChromecastState = null
                    PhotoSlideshow.onRemoteEnded()
                    // Nothing can fetch a phone file shared with this Chromecast any more (C2).
                    // DLNA stays suppressed here, so no DLNA share is affected.
                    stopAnyShare()
                    val failedId = chromecastConnectingId
                    chromecastConnectingId = null
                    if (chromecastConnectRequested) {
                        chromecastConnectRequested = false
                        val msg = error ?: ChromecastMedia.SESSION_FAILED
                        val sheet = deviceSheet?.takeIf { it.isShowing }
                        if (sheet != null && failedId != null) sheet.setFailed(failedId, msg) else snack(msg)
                    } else if (error != null) {
                        snack(error)
                    }
                }
            }
            updateDeviceSheet()
            render()
        }

        override fun onRemoteChanged(state: com.zinccast.app.cast.RemoteSessionState) {
            if (chromecast.isActive) giveVolumeButtons(state)
            remoteSheet?.takeIf { it.isShowing }?.let { sheet ->
                if (chromecast.isActive) sheet.bindCast(state) else if (dlnaRemote == null) sheet.clearSession()
            }
            val failed = state.failed
            if (failed != null && failed != lastRemoteFailure) {
                snack(
                    if (failed == com.zinccast.app.cast.RemoteControl.VOLUME || failed == com.zinccast.app.cast.RemoteControl.MUTE) {
                        "The Chromecast's volume didn't change. Try again."
                    } else {
                        "The Chromecast didn't respond. Try again."
                    },
                )
            }
            lastRemoteFailure = failed
        }

        override fun onStatus(status: com.zinccast.core.PlaybackStatus) {
            if (!chromecast.isActive) return
            if (status.state != lastChromecastState) {
                lastChromecastState = status.state
                onTvPlaybackState(status)
                if (chromecast.lastLoadFailed() && castJob?.isActive != true && !chromecastFailureReported) {
                    chromecastFailureReported = true
                    connectingTv = null
                    if (!castAgainWithoutSubtitles()) reportCastFailure(ChromecastMedia.LOAD_FAILED)
                }
            } else {
                onTvPosition(status.durationMs)
            }
        }
    }

    private fun addByAddress(location: String) {
        lifecycleScope.launch {
            try {
                val r = engine.addRenderer(location)
                tvMemory.added(r.id, location)
                updateDeviceSheet(); selectRenderer(r)
            } catch (e: ZincException) {
                Log.i(TAG, "a TV by its address: ${errorCode(e)}")
                val why = ErrorText.describe(errorCode(e), ErrorText.Action.ADD, null)
                deviceSheet?.takeIf { it.isShowing }?.setAddressFailed(why) ?: snack(why)
            }
        }
    }

    // ================================================================ casting

    /** Restricted services (YouTube, DRM platforms): no cast, phone or external-player hand-off. True = refused. */
    private fun refuseRestricted(url: String): Boolean {
        return when (val h = RestrictedSites.handoff(url)) {
            is Handoff.Refused -> {
                Log.i(TAG, "restricted hand-off refused: ${UrlRedaction.playlistLabel(url)}")
                Snackbar.make(root, RestrictedSites.refusal(h.site), Snackbar.LENGTH_LONG).setAnchorView(anchorForSnack()).apply {
                    view.findViewById<android.widget.TextView>(com.google.android.material.R.id.snackbar_text)?.maxLines = 4
                    h.appUrl?.let { u -> setAction("Open app") { openOfficialApp(u, h.site.provider) } }
                }.show()
                true
            }
            Handoff.Malformed -> {
                Log.i(TAG, "malformed hand-off refused")
                snack("This link can't be opened.")
                true
            }
            Handoff.Allowed -> false
        }
    }
    private fun openOfficialApp(url: String, provider: String) {
        if (!OfficialApp.open(this, url)) snack("The $provider app isn't installed. You can keep watching here in the Browser.")
    }

    /** Without [startAtMs], a video that was left in the middle asks whether to resume. */
    private fun castMedia(
        url: String,
        title: String,
        startAtMs: Long? = null,
        isAudio: Boolean = false,
        isPhoto: Boolean = false,
        photoItem: QueueItem? = null,
        fromSlideshow: Boolean = false,
        castResult: CompletableDeferred<Boolean>? = null,
        phoneAction: (() -> Unit)? = null,
        /** One tap plays it: what the TV shows gives way without a question, and can be brought back. */
        quick: Boolean = false,
        /** Brings back what the TV shows now, if the caller had to note it before. */
        undo: (() -> Unit)? = null,
    ) {
        channelSwitcher.cancel(); steppedTo = null
        if (refuseRestricted(url)) {
            castResult?.complete(false)
            return
        }
        if (!ready) {
            castResult?.complete(false)
            return
        }
        val audio = !isPhoto && (isAudio || isAudioUrl(url))
        // Diagnostics without the full link (tokens stay out of logs).
        val loggedTitle = when {
            isPhoto -> "local photo"
            url.startsWith("content://", ignoreCase = true) || url.startsWith("file://", ignoreCase = true) ->
                if (audio) "local audio" else "local video"
            else -> UrlRedaction.safeTitle(title)
        }
        val kindLabel = when {
            isPhoto -> "Photo"
            audio && Input.mediaKind(url) == "Video" -> "Audio"
            else -> Input.mediaKind(url)
        }
        Log.i(TAG, "cast requested: ${UrlRedaction.playlistLabel(url)} $kindLabel \"$loggedTitle\"")
        val sel = activeTarget()
        if (sel == null) {
            if (fromSlideshow) {
                PhotoSlideshow.stop()
            } else if (isPhoto && photoItem != null) {
                pendingCasts.ask(PendingCast.Photo(photoItem))
                openDevices()
            } else {
                pendingCasts.ask(PendingCast.Media(url, title, startAtMs, audio, phoneAction))
                openDevices()
            }
            castResult?.complete(false)
            return
        }
        val beginAt = if (isPhoto || audio || url == liveChannelUrl) startAtMs ?: 0 else startAtMs
        fun cast() = askWhereToBegin(url, title, sel, beginAt) { at -> executeCast(url, title, sel, at, audio, isPhoto, photoItem, castResult) }
        val st = castStatus()
        if (quick && isCasting() && st.mediaUrl != null && stableUrl(st.mediaUrl) != url) {
            val back = undo ?: whatPlays(st)
            askWhereToBegin(url, title, sel, beginAt) { at ->
                executeCast(url, title, sel, at, audio, isPhoto, photoItem, castResult)
                if (back != null) Snackbar.make(root, "“${Zui.readableName(title)}” plays instead", 6000).setAction("Undo") { back() }
                    .setAnchorView(anchorForSnack()).show()
            }
            return
        }
        val skipReplacePrompt = fromSlideshow || (isPhoto && lastCastPhoto != null && isLocal(st.mediaUrl))
        if (!skipReplacePrompt && isCasting() && st.mediaUrl != null && stableUrl(st.mediaUrl) != url) {
            // ZC-UX-003: a second cast replaces the first only after an explicit confirmation.
            val current = st.mediaTitle ?: Input.mediaTitle(st.mediaUrl!!)
            Snackbar.make(root, "Replace “$current” on ${sel.name}?", 6000)
                .setAction("Cast") { cast() }
                .addCallback(object : Snackbar.Callback() {
                    override fun onDismissed(transientBottomBar: Snackbar?, event: Int) {
                        if (event != DISMISS_EVENT_ACTION) {
                            castResult?.complete(false)
                        }
                    }
                })
                .setAnchorView(anchorForSnack()).show()
            return
        }
        cast()
    }

    private var resumeQuestion: com.zinccast.app.ui.sheets.ResumeSheet? = null

    /** Calls [cast] with the place to begin at: [known], or what the person answers. Not at all if they close the question. */
    private fun askWhereToBegin(url: String, title: String, tv: CastTarget, known: Long?, cast: (Long) -> Unit) {
        resumeQuestion?.withdraw()
        resumeQuestion = null
        if (known != null) { cast(known); return }
        val asked = queueAsk
        lifecycleScope.launch {
            val place = watched(url).of(url, 0)
            if (isFinishing || isDestroyed) return@launch
            if (activeTarget()?.id != tv.id) return@launch // disconnected or changed meanwhile; the app says so itself
            when (val begin = place?.let { Beginning.of(it.positionMs, it.durationMs, byHand = true) }) {
                is Beginning.Ask -> {
                    val sheet = com.zinccast.app.ui.sheets.ResumeSheet(this@MainActivity, begin.question, Zui.readableName(title), url) { resume ->
                        resumeQuestion = null
                        if (resume == null || activeTarget()?.id != tv.id) return@ResumeSheet
                        queueAsk = asked
                        cast(if (resume) begin.question.positionMs else 0)
                    }
                    resumeQuestion = sheet
                    sheet.show()
                }
                is Beginning.GoOn -> cast(begin.positionMs)
                else -> cast(0)
            }
        }
    }

    /**
     * Engine-reported cast failure: the Dock shows it with Try again; elsewhere a snackbar. The Dock
     * has no room for it either while the TV goes on with what it had, as after a dead channel.
     */
    private fun reportCastFailure(message: String) {
        val tv = selectedName() ?: "the TV"
        castFailure = tv to message
        render() // takes the failure away again if something plays
        if (castFailure == null || stack.visibility != View.VISIBLE) snack(message)
        else root.announceForAccessibility("Couldn't play on $tv. $message")
    }

    /** The cast of [url] failed, but what the TV had goes on: the app shows that again, not the dead channel. */
    private fun backToWhatPlays(url: String) {
        val channel = app.tvChannels.failed(url)
        val st = castStatus()
        if (!isCasting() || stableUrl(st.mediaUrl) == url) return
        castGoesOn = url
        if (channel != null && channel.streamUrl == stableUrl(st.mediaUrl)) {
            val plan = ChannelHandoff.plan(channel)
            liveChannelUrl = plan.url; liveChannelHeaders = plan.headers
        }
    }
    /** The link of the newest cast, if that failed while something else went on playing. */
    private var castGoesOn: String? = null

    private fun executeCast(
        url: String,
        title: String,
        r: CastTarget,
        startAtMs: Long,
        isAudio: Boolean = false,
        isPhoto: Boolean = false,
        photoItem: QueueItem? = null,
        castResult: CompletableDeferred<Boolean>? = null,
        /** False when nobody asked for this right now (the queue goes on by itself). */
        mayAsk: Boolean = true,
        /** The same video once more, with another sound or other subtitles ([changeOnTv]). */
        partOfChange: Boolean = false,
    ) {
        if (!partOfChange) endTrackChange()
        if (refuseRestricted(url)) {
            castResult?.complete(false)
            return
        }
        noteQueue(url)
        tvPress.busy()
        castGoesOn = null
        app.tvChannels.casting(url)
        app.tvChannels.current?.let(::noteChannel)
        val plain = withoutSubtitles == url
        withoutSubtitles = null
        subtitlesSentFor = null
        val audio = !isPhoto && (isAudio || isAudioUrl(url))
        if (url != liveChannelUrl) { liveChannelUrl = null; liveChannelHeaders = null }
        // Only a Live TV channel's own URL carries its request headers (ADR-0002).
        val streamHeaders = liveChannelHeaders.takeIf { !isPhoto && url == liveChannelUrl }
        castJob?.cancel()
        if (!isPhoto) {
            photoCastJob?.cancel()
            endPhotoCastSession()
        }
        castFailure = null
        if (isPhoto) {
            lastCastRequest = null
            lastCastIsAudio = false
            lastCastPhoto = photoItem
        } else {
            lastCastRequest = Triple(url, title, startAtMs)
            lastCastIsAudio = audio
            lastCastPhoto = null
        }
        if (!(isPhoto && PhotoSlideshow.state.value.target == SlideTarget.TV && isCasting())) {
            connectingTv = r.name
        }
        stalled = false; lost = false
        render()
        askForNotificationsOnce()
        lastAppCastAtMs = android.os.SystemClock.elapsedRealtime()
        sawPlayingSinceAppCast = false
        // While this cast runs, no timer or older cast may end the share it is creating (DL-31).
        val castToken = shares.beginCast()
        // Not later, when the screen may be off already (LocalCastService.expect).
        if (!isPhoto && (!r.chromecast || url.startsWith("content://", ignoreCase = true) || isCastCopyUrl(url))) LocalCastService.expect(this)
        val job = lifecycleScope.launch {
            // Said once the video plays: why the chosen subtitle file isn't there.
            var subtitleNote: String? = null
            try {
                val phoneVideo = !isPhoto && !audio && url.startsWith("content://", ignoreCase = true)
                phoneFilms.chromecast = r.chromecast
                if (phoneVideo) phoneFilms.of(url)
                val sound = if (phoneVideo) planSound(url, title, r, mayAsk)
                    else { filmSound = null; SoundPlan.AS_IT_IS }
                if (sound == SoundPlan.STOP) {
                    castCalledOff = true
                    connectingTv = null; render()
                    castResult?.complete(false)
                    return@launch
                }
                if (r.chromecast) {
                    // Chromecast: the receiver fetches the media itself. Public http/https goes
                    // direct (no relay or proxy); phone files are served by the engine to this
                    // Chromecast's address only (Batch C2).
                    val phoneFile = url.startsWith("content://", ignoreCase = true) || isCastCopyUrl(url)
                    val (loadUrl, mimeHint) = if (phoneFile) {
                        val peer = chromecast.peerAddress() ?: throw ChromecastManager.LoadException(
                            // Connected but no IPv4 address: the phone's server can't reach it.
                            if (chromecast.isConnected) ChromecastMedia.PHONE_FILE_UNREACHABLE else ChromecastMedia.SESSION_LOST
                        )
                        try {
                            sender.share(url, title, audio, peerAddress = peer, patches = if (phoneVideo) phoneFilms.patches(url, sent = false) else emptyList())
                        } catch (e: ZincException.InvalidEndpoint) {
                            // The engine's LAN policy refused the Chromecast's address (not a private network).
                            Log.w(TAG, "Chromecast share refused: ${errorCode(e)}")
                            throw ChromecastManager.LoadException(ChromecastMedia.PHONE_FILE_UNREACHABLE)
                        }
                    } else {
                        url to if (isPhoto || url == liveChannelUrl) null else typeForChromecast(url)
                    }
                    val live = !phoneFile && url == liveChannelUrl
                    val needsHeaders = !phoneFile && streamHeaders != null
                    when (val d = ChromecastMedia.plan(loadUrl, title, isAudio = audio, isPhoto = isPhoto, live = live, mimeHint = mimeHint, needsHeaders = needsHeaders)) {
                        is ChromecastMedia.Decision.Refuse -> {
                            // A refused link leaves whatever the TV plays (and its share) alone.
                            if (phoneFile) revokeShare(loadUrl, castToken)
                            connectingTv = null; render()
                            snack(d.userMessage)
                            castResult?.complete(false)
                            return@launch
                        }
                        is ChromecastMedia.Decision.Load -> {
                            if (!phoneFile && engine.isSharing()) { shares.stopAll(); LocalCastService.stop(this@MainActivity) }
                            lastAppCastAtMs = android.os.SystemClock.elapsedRealtime()
                            sawPlayingSinceAppCast = false
                            lastChromecastState = null
                            chromecastFailureReported = false
                            var loaded = false
                            try {
                                val plan = if (d.plan.kind != ChromecastMedia.Kind.VIDEO) d.plan else {
                                    val subs = if (plain) CastSubtitleSource.Result(note = CastSubtitles.NOT_SENT)
                                        else subtitlesFor(url, chromecast = true, servedUrl = loadUrl.takeIf { phoneFile })
                                    subtitleNote = subs.note
                                    if (!phoneFile && subs.tracks.isNotEmpty()) subtitlesSentFor = url
                                    d.plan.copy(subtitles = subs.tracks)
                                }
                                chromecast.load(plan, if (isPhoto) 0L else startAtMs)
                                loaded = true
                            } finally {
                                // Failed or cancelled (Cancel, a newer cast): end this share unless a
                                // newer one replaced it.
                                if (phoneFile && !loaded) revokeShare(loadUrl, castToken)
                                if (!loaded && subtitlesSentFor == url) shares.current?.let { revokeShare(it.servedUrl, castToken) }
                            }
                            // The phone keeps serving the Chromecast with the screen off, until the
                            // receiver stops playing this file (the service watches the session).
                            if (phoneFile) LocalCastService.start(this@MainActivity, servedUrl = loadUrl, chromecast = true)
                            else if (subtitlesSentFor == url) shares.current?.let { LocalCastService.start(this@MainActivity, it.servedUrl, chromecast = true, playingUrl = loadUrl) }
                        }
                    }
                } else {
                    val subs = if (isPhoto || audio || plain) null else subtitlesFor(url, chromecast = false, servedUrl = null)
                    subs?.note?.let { subtitleNote = it }
                    var film = if (sound == SoundPlan.CONVERT) sender.openFilm(url) else null // nothing may wait between here and castFilm
                    if (sound == SoundPlan.CONVERT && film == null) {
                        filmSound = null
                        subtitleNote = "The sound couldn't be converted, so the film is sent as it is."
                    }
                    val phoneFile = film == null && (url.startsWith("content://") || isCastCopyUrl(url))
                    val target = if (phoneFile) {
                        val patches = if (phoneVideo) phoneFilms.patches(url, sent = subs?.file != null) else emptyList()
                        sender.share(url, title, audio, patches = patches).first
                    } else {
                        // The service stays: this cast may need it again in a moment. A channel that plays
                        // goes on until the new one is found to work; the engine then puts that in its place.
                        if (shares.current != null) shares.stopAll()
                        url
                    }
                    lastAppCastAtMs = android.os.SystemClock.elapsedRealtime()
                    sawPlayingSinceAppCast = false
                    var cast = false
                    try {
                        suspend fun send(file: CastSubtitleSource.ForTv?): Boolean {
                            film?.let { return sender.castFilm(it, url, title, startAtMs, file) }
                            // A channel's headers: the engine relays/proxies it with them, or refuses it.
                            // A video relayed by this phone begins right where it was left (#t=).
                            val from = if (!phoneFile && !isPhoto && startAtMs > 5_000 && '#' !in target) "$target#t=${startAtMs / 1000}" else target
                            val wish = if (phoneFile) com.zinccast.app.cast.StreamWish() else wishFor(url)
                            return engine.castWith(from, title, CastExtras(
                                headers = streamHeaders.takeIf { !phoneFile }?.toFfi(),
                                subtitles = file?.data, subtitleOffsetMs = file?.offsetMs ?: 0,
                                sound = wish.sound, maxBandwidth = wish.maxBandwidth,
                            ))
                        }
                        val file = subs?.file
                        val sent = try {
                            send(file)
                        } catch (e: ZincException.UnsupportedMedia) {
                            // Perhaps only the subtitle file is no good: the video goes without it.
                            if (file == null) throw e
                            film?.let { film = sender.openFilm(url) ?: throw e }
                            subtitleNote = CastSubtitles.UNREADABLE
                            send(null)
                        }
                        if (file != null && subtitleNote == null) {
                            subtitleNote = if (!sent) CastSubtitles.NOT_SENT else CastSubtitles.MAY_BE_IGNORED.takeIf { app.prefs.firstSubtitlesFor(r.id) }
                        }
                        cast = true
                        shares.replaced()
                    } finally {
                        // Failed or cancelled: the TV never got this file, so end its share.
                        if (phoneFile && !cast) revokeShare(target, castToken)
                    }
                    // Phone files and live channels (relayed through this phone) both need the phone
                    // to keep serving the TV with the screen off.
                    // So does a queue: its next item is cast from here.
                    if (phoneFile || engine.isSharing() || tvQueue.item != null) {
                        LocalCastService.start(this@MainActivity, servedUrl = target.takeIf { phoneFile })
                        adviseOnBatteryLimit()
                    }
                    if (!isPhoto && !phoneFile && film == null) lookForChoices(url, streamHeaders)
                }
                pausePhoneMusicIfPlaying()
                connectingTv = null
                if (!isPhoto) {
                    app.stores.recordCast(CastRecord(url, title, startAtMs, null, System.currentTimeMillis(), r.name, needsHeaders = streamHeaders != null))
                }
                if (!isPhoto && !audio) lifecycleScope.launch { phoneFilms.refresh(url); render() }
                render()
                subtitleNote?.let { if (partOfChange) trackNote = it else snack(it) }
                castResult?.complete(true)
                // DLNA seeks after the TV starts, unless the relay already began there; a Chromecast got the start position in the load request.
                val landed = castStatus().positionMs.toLong() >= startAtMs / 2
                if (!isPhoto && !r.chromecast && startAtMs > 5_000 && !landed) { resumePending = true; resumeAt(startAtMs) }
            } catch (e: CancellationException) {
                connectingTv = null; render()
                castResult?.complete(false)
                throw e
            } catch (e: java.io.IOException) {
                connectingTv = null; render()
                snack(
                    when {
                        isPhoto -> "This photo can't be opened. It may have been moved or deleted."
                        audio -> "This can't be opened. It may have been moved or deleted."
                        else -> "This video can't be opened. It may have been moved or deleted."
                    }
                )
                castResult?.complete(false)
            } catch (e: SecurityException) {
                connectingTv = null; render()
                snack(
                    when {
                        isPhoto -> "Zinc Cast no longer has access to this photo."
                        audio -> "Zinc Cast no longer has access to this file."
                        else -> "Zinc Cast no longer has access to this video."
                    }
                )
                castResult?.complete(false)
            } catch (e: ChromecastManager.LoadException) {
                connectingTv = null
                chromecastFailureReported = true
                if (!castAgainWithoutSubtitles()) reportCastFailure(e.userMessage)
                castResult?.complete(false)
            } catch (e: ZincException) {
                connectingTv = null
                Log.w(TAG, "cast failed: ${errorCode(e)}: ${UrlRedaction.scrub(e.message)}")
                backToWhatPlays(url)
                reportCastFailure(describeCastError(errorCode(e), r.name, UrlRedaction.scrub(e.message), audio))
                castResult?.complete(false)
            }
        }
        job.invokeOnCompletion {
            // A revoke deferred while this cast ran may end a share now: release the service too.
            val ended = shares.endCast(castToken)
            // Nothing for the service to do: the cast failed, or the TV fetches the video itself.
            val idle = !shares.castInFlight && shares.current == null && !engine.isSharing() && tvQueue.item == null
            if (ended || idle) LocalCastService.stop(this)
            castResult?.complete(false)
        }
        castJob = job
        if (isPhoto && castResult != null) photoCastRun.started(castResult, job)
    }

    // ---------------------------------------------------------------- sound a TV can't play

    private enum class SoundPlan { AS_IT_IS, CONVERT, STOP }
    private class FilmSoundNow(val url: String, val name: String, val convertible: Boolean, val converted: Boolean)

    /** The film on the TV, if its sound is one that TVs play as silence. */
    private var filmSound: FilmSoundNow? = null

    private var advisedOnBattery = false

    /** With "Restricted" battery use, Android stops the phone's part of a cast soon after the screen goes off. */
    private fun adviseOnBatteryLimit() {
        if (advisedOnBattery || android.os.Build.VERSION.SDK_INT < 28) return
        if (getSystemService(android.app.ActivityManager::class.java)?.isBackgroundRestricted != true) return
        advisedOnBattery = true
        Snackbar.make(root, "Battery use is restricted for Zinc Cast, so the TV may stop when the screen is off.", 10_000)
            .setAction("Change") {
                runCatching { startActivity(Intent(android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS, android.net.Uri.fromParts("package", packageName, null))) }
            }.setAnchorView(anchorForSnack()).show()
    }

    /** Finds out whether the TV will play the film at [url] with sound, and what to do if not. */
    private suspend fun planSound(url: String, title: String, r: CastTarget, mayAsk: Boolean): SoundPlan {
        filmSound = null
        val chosen = phoneFilms.sound(url)?.let { it.mime.orEmpty() }
        val look = withTimeoutOrNull(4_000) { com.zinccast.app.cast.FilmConverter.look(this@MainActivity, url, chosen) }
        val name = look?.silent ?: return SoundPlan.AS_IT_IS
        // A Chromecast wants a file with a length, and a film that is being converted has none yet.
        val convertible = look.convertible && !r.chromecast
        val kept = app.prefs.convertsSoundFor(r.id)?.takeIf { convertible || !it }
        val convert = when {
            kept != null -> kept
            !mayAsk || !started -> convertible
            else -> when (askAboutSound(name, r, convertible)) {
                SoundAnswer.CONVERT -> true
                SoundAnswer.AS_IT_IS -> false
                SoundAnswer.PHONE -> { playOnPhone(url, title); return SoundPlan.STOP }
                null -> return SoundPlan.STOP
            }
        }
        filmSound = FilmSoundNow(url, name, convertible, convert)
        return if (convert) SoundPlan.CONVERT else SoundPlan.AS_IT_IS
    }

    private suspend fun askAboutSound(name: String, r: CastTarget, convertible: Boolean): SoundAnswer? {
        val answer = CompletableDeferred<SoundAnswer?>()
        val sheet = TvSoundSheet(this, name, r.name, convertible, r.chromecast) { answer.complete(it) }
        sheet.show()
        return try {
            answer.await()
        } finally {
            if (sheet.isShowing) sheet.dismiss() // the cast was called off
        }.also { if (convertible && it != null && it != SoundAnswer.PHONE) app.prefs.setConvertsSoundFor(r.id, it == SoundAnswer.CONVERT) }
    }

    /** From the remote: another answer for the film that is on the TV. */
    private fun changeSound() {
        val now = filmSound ?: return
        val r = activeTarget() ?: return
        TvSoundSheet(this, now.name, r.name, now.convertible, r.chromecast) { answer ->
            val st = castStatus()
            val title = st.mediaTitle ?: Input.mediaTitle(now.url)
            when (answer) {
                null -> Unit
                SoundAnswer.PHONE -> { control { tvStop() }; playOnPhone(now.url, title) }
                else -> {
                    val convert = answer == SoundAnswer.CONVERT
                    app.prefs.setConvertsSoundFor(r.id, convert)
                    if (convert != now.converted) castAgain(now.url, title, r)
                }
            }
        }.show()
    }

    /** Casts what is on the TV once more, from the same place, after something about it was changed. */
    private fun castAgain(url: String, title: String, r: CastTarget) {
        val at = placeOnTv(url)
        if (tvQueue.item?.uri == url) queueAsk = tvQueue.item
        executeCast(url, title, r, at)
    }


    // ---------------------------------------------------------------- subtitles and sound from the remote

    /** The video before a change, to go back to if the TV refuses the new one. */
    private class TrackChange(val url: String, val title: String, val atMs: Long, val before: com.zinccast.app.cast.PhoneFilms.Choice)
    private var trackChange: TrackChange? = null
    private var trackChangeJob: Job? = null
    /** Shown on the remote while the TV loads the video again. */
    private var changingTracks: String? = null
    /** What came of the last change, if that needs saying. */
    private var trackNote: String? = null
    /** The person closed the question that a cast asked first; the TV was left alone. */
    private var castCalledOff = false
    private var tvSubtitlesFor: String? = null

    /** The video on the TV, if its sound and subtitles can be chosen here: no live channel, song or photo. */
    private fun tvVideo(): String? {
        val url = castStatus().mediaUrl?.let { stableUrl(it) ?: it } ?: return null
        return url.takeUnless { lastCastIsAudio || lastCastPhoto != null || it == liveChannelUrl || isAudioUrl(it) }
    }

    private fun placeOnTv(url: String): Long = when {
        url == liveChannelUrl -> 0L
        // The TV hasn't got there yet, so its own time would lead back to the start.
        resumePending && lastCastRequest?.first == url -> lastCastRequest?.third ?: 0L
        else -> tvClock.position()
    }

    /**
     * Has the TV play [url] once more after [choose], from the same place. A TV that refuses it gets
     * back what it played before. [what] is said on the remote meanwhile.
     */
    private fun changeOnTv(url: String, what: String, choose: suspend () -> Unit) {
        val r = activeTarget() ?: return
        // A second change before the first one played: what surely works is what was there before both.
        val change = trackChange?.takeIf { it.url == url }
            ?: TrackChange(url, castStatus().mediaTitle ?: Input.mediaTitle(url), placeOnTv(url), phoneFilms.choice(url))
        endTrackChange()
        trackChange = change
        changingTracks = what
        trackNote = null
        render()
        trackChangeJob = lifecycleScope.launch {
            choose()
            if (!castChange(change, r)) {
                phoneFilms.restore(url, change.before)
                if (castCalledOff) {
                    // Nothing was sent, so what plays is still what this app cast.
                    sawPlayingSinceAppCast = isCasting()
                } else {
                    changingTracks = "Going back to how it was"
                    render()
                    castChange(change, r)
                    trackNote = "${r.name} couldn't play that, so everything is as it was before."
                }
            }
            trackChange = null
            changingTracks = null
            render()
        }
    }

    private suspend fun castChange(c: TrackChange, r: CastTarget): Boolean {
        if (activeTarget()?.id != r.id) return true // another TV was chosen meanwhile
        if (tvQueue.item?.uri == c.url) queueAsk = tvQueue.item
        castCalledOff = false
        val sent = CompletableDeferred<Boolean>()
        executeCast(c.url, c.title, r, c.atMs, castResult = sent, partOfChange = true)
        return sent.await() && tvTookIt()
    }

    /** Whether the TV plays what it was just given. One that is only slow counts as playing. */
    private suspend fun tvTookIt(): Boolean {
        val now = android.os.SystemClock::elapsedRealtime
        val begun = now()
        var playingSince = 0L
        var stoppedSince = 0L
        while (now() - begun < 25_000) {
            delay(250)
            if (castFailure != null) return false
            when (castStatus().state) {
                PlaybackState.PLAYING, PlaybackState.PAUSED -> if (sawPlayingSinceAppCast || now() - begun > 2_000) {
                    stoppedSince = 0
                    if (playingSince == 0L) { playingSince = now(); changingTracks = null; render() }
                    if (now() - playingSince >= 3_000) return true
                }
                // TVs also say this for a moment while they change over.
                PlaybackState.STOPPED, PlaybackState.IDLE -> {
                    if (stoppedSince == 0L) stoppedSince = now()
                    if (now() - stoppedSince >= 6_000) return false
                }
                else -> stoppedSince = 0
            }
        }
        return true
    }

    private fun endTrackChange() {
        trackChangeJob?.cancel()
        trackChangeJob = null
        trackChange = null
        changingTracks = null
        trackNote = null
    }

    private fun chooseTvAudio() {
        val url = tvVideo() ?: return
        val r = activeTarget() ?: return
        lifecycleScope.launch {
            val film = phoneFilms.of(url) ?: return@launch
            val now = phoneFilms.sound(url)
            val converts = !r.chromecast && app.prefs.convertsSoundFor(r.id) != false
            val rows = film.sounds.map { t ->
                val silent = com.zinccast.app.cast.FilmSound.silentOnTvs(t.mime)
                val more = when {
                    silent == null -> null
                    converts && com.zinccast.app.player.SoftSound.supports(t.mime) -> "converted to stereo for the TV"
                    else -> "most TVs play it without sound"
                }
                TvTrackRow<com.zinccast.app.cast.FilmTracks.Track?>(t, t.title, listOfNotNull(t.detail.ifEmpty { null }, more).joinToString(" · ").ifEmpty { null },
                    t === now || film.sounds.size == 1)
            }
            val byTv = TvTrackRow<com.zinccast.app.cast.FilmTracks.Track?>(null, com.zinccast.app.cast.PhoneFilms.BY_TV, "The TV picks one by its own settings", now == null)
            TvAudioSheet(this@MainActivity, r.name, if (rows.size > 1) rows + byTv else rows,
                when (rows.size) { 0 -> "This video has no sound."; 1 -> "This video has only one sound."; else -> null }) { track ->
                changeOnTv(url, "Changing the audio") { phoneFilms.chooseSound(url, track) }
            }.show()
        }
    }

    private fun chooseTvSubtitles() {
        val url = tvVideo() ?: return
        val r = activeTarget() ?: return
        lifecycleScope.launch {
            val film = phoneFilms.of(url)
            val files = withContext(Dispatchers.IO) { phoneFilms.files(url) }
            val now = phoneFilms.subtitle(url)
            val file = phoneFilms.file(url)
            val off = now == null && files.none { it.id == file } && (r.chromecast || !phoneFilms.subtitlesByTv(url))
            val what = "Changing the subtitles"
            TvSubtitleSheet(this@MainActivity, r.name, TvSubtitles(
                // A Chromecast can't be given pictures.
                inside = film?.subtitles.orEmpty().filter { it.isText || !r.chromecast }.map { t ->
                    TvTrackRow(t, t.title, listOfNotNull(t.detail.ifEmpty { null }, "pictures, which some TVs can't show".takeIf { !t.isText }).joinToString(" · ").ifEmpty { null }, t === now)
                },
                files = files.map { TvTrackRow(it.id, it.label, listOfNotNull(it.format.label, it.language?.let(com.zinccast.app.player.TrackOptions::languageLabel)).joinToString(" · "), it.id == file) },
                off = off,
                offsetMs = phoneFilms.offsetMs(url).takeIf { now?.isText == true || files.any { f -> f.id == file } },
                note = when {
                    film != null && film.subtitles.isEmpty() -> "This video has no subtitles that can be switched. If you see some, they are part of the picture and can't be turned off."
                    phoneFilms.subtitlesByTv(url) && !r.chromecast -> "Nothing is chosen yet, so ${r.name} shows them or not by its own settings."
                    else -> null
                },
            ),
                onOff = { changeOnTv(url, what) { phoneFilms.subtitlesOff(url) } },
                onInside = { changeOnTv(url, what) { phoneFilms.chooseSubtitle(url, it) } },
                onFile = { changeOnTv(url, what) { phoneFilms.chooseFile(url, it) } },
                onImport = {
                    tvSubtitlesFor = url
                    pickTvSubtitles.launch(arrayOf("application/x-subrip", "text/*", "application/ttml+xml", "application/xml", "application/octet-stream"))
                },
                onSearch = { searchTvSubtitles(url) },
                onOffset = { ms -> changeOnTv(url, what) { phoneFilms.setOffset(url, ms) } },
            ).show()
        }
    }

    private fun searchTvSubtitles(url: String) {
        val phone = resources.configuration.locales.let { all -> (0 until all.size()).map { all[it].toLanguageTag() } }
        val languages = (listOfNotNull(PlaybackMemory.shared(this).preferredTextLanguage) + phone)
            .filter { com.zinccast.app.player.OpenSubtitles.code(it) != null }.distinctBy { com.zinccast.app.player.OpenSubtitles.code(it) }.take(3)
        val version = runCatching { packageManager.getPackageInfo(packageName, 0).versionName }.getOrNull() ?: "1"
        com.zinccast.app.ui.sheets.SubtitleSearchSheet(this, castStatus().mediaTitle.orEmpty(), com.zinccast.app.player.OpenSubtitles(version), app.prefs, languages) { file, found ->
            addTvSubtitles(url) { library, key -> library.add(file.data, found.name, found.language, key, System.currentTimeMillis()) }
        }.show()
    }

    /** Files a subtitle file with [add] (worker thread) and shows it on the TV, if [url] still plays there. */
    private fun addTvSubtitles(url: String, add: (SubtitleLibrary, String) -> SubtitleLibrary.ImportOutcome) {
        lifecycleScope.launch {
            val outcome = withContext(Dispatchers.IO) { add(SubtitleLibrary(File(filesDir, "subtitles")), PlaybackKeys.of(url)) }
            when (outcome) {
                is SubtitleLibrary.ImportOutcome.Added ->
                    if (tvVideo() == url) changeOnTv(url, "Adding the subtitles") { phoneFilms.chooseFile(url, outcome.sub.id) }
                is SubtitleLibrary.ImportOutcome.Rejected -> {
                    val refused = outcome.reason
                    val why = UrlRedaction.scrub(refused.message)
                    if (remoteSheet?.isShowing == true) { trackNote = why; render() } else snack(why)
                }
            }
        }
    }


    // ---------------------------------------------------------------- language and quality of a web video

    /** Chosen for a video, for as long as the app runs; the language also counts as preferred from then on. */
    private val wishes = android.util.LruCache<String, com.zinccast.app.cast.StreamWish>(32)
    private val streamChoices = android.util.LruCache<String, com.zinccast.core.StreamChoices>(32)

    /** What was chosen for [url], or else the language last chosen anywhere, if the video has it. */
    private suspend fun wishFor(url: String): com.zinccast.app.cast.StreamWish {
        wishes.get(url)?.let { return it }
        val memory = PlaybackMemory.shared(this)
        withContext(Dispatchers.IO) { memory.load() }
        return com.zinccast.app.cast.StreamWish(sound = memory.get(PlaybackKeys.of(url))?.audioLanguage ?: memory.preferredAudioLanguages().firstOrNull())
    }

    private suspend fun choicesOf(url: String, headers: StreamRequestHeaders?): com.zinccast.core.StreamChoices? {
        streamChoices.get(url)?.let { return it }
        return try {
            withTimeoutOrNull(15_000) { engine.streamChoices(url, headers?.toFfi()) }?.also { streamChoices.put(url, it) }
        } catch (e: ZincException) {
            Log.i(TAG, "no choices: ${errorCode(e)}")
            null
        }
    }

    /** What the remote shows: the choices for [url] and the one in use. */
    private var streamNow: Pair<String, String>? = null

    private fun lookForChoices(url: String, headers: StreamRequestHeaders?) {
        streamNow = null
        lifecycleScope.launch {
            val choices = choicesOf(url, headers)?.takeIf { com.zinccast.app.cast.StreamWish.offered(it) } ?: return@launch
            streamNow = url to com.zinccast.app.cast.StreamWish.summary(choices, wishFor(url))
            render()
        }
    }

    private fun chooseStream(url: String, headers: StreamRequestHeaders?, apply: String, then: () -> Unit) {
        lifecycleScope.launch {
            val choices = choicesOf(url, headers) ?: return@launch
            StreamChoiceSheet(this@MainActivity, choices, wishFor(url), apply) { wish ->
                val changed = wish.sound != wishes.get(url)?.sound
                wishes.put(url, wish)
                val language = choices.sounds.firstOrNull { com.zinccast.app.cast.StreamWish.matches(it, wish.sound) }?.language
                if (changed && language != null) lifecycleScope.launch(Dispatchers.IO) {
                    val memory = PlaybackMemory.shared(this@MainActivity).also { it.load() }
                    memory.notePreferredAudioLanguage(language)
                    val now = System.currentTimeMillis()
                    val item = memory.get(PlaybackKeys.of(url)) ?: com.zinccast.app.player.ItemMemory(0, 0, null, null, 0, now)
                    memory.put(PlaybackKeys.of(url), item.copy(audioLanguage = language, audioId = null, updatedAt = now))
                    memory.save()
                }
                then()
            }.show()
        }
    }

    /** The web video that a Chromecast last got together with a subtitle file. */
    private var subtitlesSentFor: String? = null
    private var withoutSubtitles: String? = null

    /**
     * With a subtitle file, a Chromecast plays only web videos whose site lets other players read
     * them. So a web video that fails with one is sent once more without it.
     */
    private fun castAgainWithoutSubtitles(): Boolean {
        val (url, title, startAtMs) = lastCastRequest ?: return false
        if (subtitlesSentFor != url || sawPlayingSinceAppCast) return false
        withoutSubtitles = url
        castMedia(url, title, startAtMs)
        return true
    }

    /** Serves [file] alone, for a video that the Chromecast loads from the web. */
    private suspend fun shareSubtitles(videoUrl: String, file: ByteArray): String {
        val peer = withContext(Dispatchers.Main) { chromecast.peerAddress() } ?: throw ZincException.InvalidState("no Chromecast address")
        val copy = File.createTempFile("subtitles", null, cacheDir)
        val opened = try {
            copy.writeBytes(file)
            ParcelFileDescriptor.open(copy, ParcelFileDescriptor.MODE_READ_ONLY)
        } finally {
            copy.delete() // the open file stays readable
        }
        val owned = OwnedFile.adopt(opened.detachFd())
        try {
            return engine.shareFileTo(owned, "text/plain", "subtitles", peer)
                .also { withContext(Dispatchers.Main) { shares.record(it, videoUrl) } }
        } finally {
            runCatching { owned.discard() }
            owned.destroy()
        }
    }

    /** The subtitle file last chosen for [url], served for the TV if it can use one. */
    private suspend fun subtitlesFor(url: String, chromecast: Boolean, servedUrl: String?) = withContext(Dispatchers.IO) {
        CastSubtitleSource(
            PlaybackMemory.shared(this@MainActivity).also { it.load() },
            CastSubtitleSource.Files.Of(SubtitleLibrary(File(filesDir, "subtitles"))),
            attach = { media, file, offsetMs -> engine.attachSubtitles(media ?: shareSubtitles(url, file), listOf(file), offsetMs) },
            inside = phoneFilms::inside,
        ).prepare(url, chromecast, servedUrl)
    }

    private fun isAudioUrl(url: String): Boolean {
        val lower = url.lowercase()
        if (lower.contains("/audio/")) return true
        val path = runCatching { java.net.URI(url).path }.getOrNull()?.lowercase() ?: return false
        return path.endsWith(".mp3") || path.endsWith(".aac") || path.endsWith(".m4a") ||
            path.endsWith(".flac") || path.endsWith(".ogg") || path.endsWith(".wav") ||
            path.endsWith(".opus")
    }

    private fun describeCastError(code: String, tv: String?, detail: String?, isAudio: Boolean): String {
        if (!isAudio) return ErrorText.describe(code, ErrorText.Action.CAST, tv, detail)
        val t = tv ?: "The TV"
        return when (code) {
            "source_unavailable" ->
                if (detail != null && Regex("HTTP (401|403|451)\\b").containsMatchIn(detail)) {
                    "This site only lets its own player load this media, so it can't be cast. You can keep playing it in the Browser."
                } else {
                    "This can't be played on the TV right now. It may be unavailable."
                }
            "unsupported_media" ->
                "This can't be played on the TV${detail?.let { " ($it)" } ?: ""}. Try playing it on this phone."
            "playback_failed", "soap_fault" -> {
                val upnp = ErrorText.upnpCode(detail)
                val ref = upnp?.let { " (UPnP $it)" } ?: ""
                when {
                    detail?.contains("before any video arrived") == true ->
                        "This can't be played on the TV before playback started. Try again, or play it on this phone."
                    upnp == 716 ->
                        ErrorText.describe(code, ErrorText.Action.CAST, tv, detail)
                    else ->
                        "This can't be played on the TV. $t may not support the format$ref."
                }
            }
            else -> ErrorText.describe(code, ErrorText.Action.CAST, tv, detail)
        }
    }

    private fun isLocal(url: String?) = shares.isLive(url)

    /**
     * Ends the phone's share if [servedUrl] is still the current one, from inside the cast [byCast]
     * that created it (a newer cast's share survives; another cast in flight defers it).
     */
    private fun revokeShare(servedUrl: String, byCast: Long) {
        if (shares.revokeIfCurrent(servedUrl, byCast) == PhoneShares.Revoke.REVOKED) LocalCastService.stop(this)
    }

    /** Ends whatever the phone is sharing (the target it was shared with is going away). */
    private fun stopAnyShare() {
        if (shares.current != null || engine.isSharing()) { shares.stopAll(); LocalCastService.stop(this) }
    }

    private fun isCastCopyUrl(url: String): Boolean =
        url.startsWith("file://", ignoreCase = true)


    private fun castPhotoItem(item: QueueItem) {
        if (PhotoSlideshow.state.value.target == SlideTarget.TV) {
            PhotoSlideshow.stop()
        }
        photoCastJob?.cancel()
        photoCastJob = lifecycleScope.launch {
            castPhoto(item, fromSlideshow = false)
        }
    }

    /** Photos → Cast: confirm or adjust the slideshow first (§9.2); nothing casts before Start. */
    private fun showPhotoCastOptions(startEntryId: Long) {
        if (!ready) return
        val count = app.queues.store(QueueKind.PHOTOS).queue.items.size
        if (count == 0) { snack("Add photos first."); return }
        PhotoSlideshow.init(app)
        PhotoCastOptionsSheet(this, count, activeTarget()?.name) { startTvSlideshow(startEntryId) }.show()
    }

    private fun startTvSlideshow(startEntryId: Long) {
        if (!ready) return
        val target = activeTarget()
        if (target == null) {
            pendingCasts.ask(PendingCast.Slideshow(startEntryId))
            openDevices()
            return
        }
        photoCastJob?.cancel()
        photoCastJob = null
        castJob?.cancel()
        castJob = null
        PhotoSlideshow.init(app)
        PhotoSlideshow.bindCaster(this) { castPhoto(it, fromSlideshow = true) }
        PhotoSlideshow.startTv(startEntryId)
    }

    private fun genericPhotoTitle(item: QueueItem): String {
        val idx = app.queues.store(QueueKind.PHOTOS).queue.indexOf(item.entryId)
        val n = if (idx >= 0) idx + 1 else photoCastSeq.incrementAndGet().toInt()
        return "Photo $n"
    }

    private suspend fun castPhoto(item: QueueItem, fromSlideshow: Boolean = false): Boolean {
        if (!ready) return false
        val sel = activeTarget()
        if (sel == null) {
            if (fromSlideshow) {
                PhotoSlideshow.stop()
            } else {
                pendingCasts.ask(PendingCast.Photo(item))
                openDevices()
            }
            return false
        }
        val uri = runCatching { android.net.Uri.parse(item.uri) }.getOrNull() ?: return false

        // One photo cast at a time, and no cast-copy cleanup while one runs: writeCastCopy deletes
        // other copies, and the cleanup must not delete this copy before the share opens it.
        return castCopyMutex.withLock {
            castPhotoInFlight.incrementAndGet()
            try {
                val castFile = PhotoMedia.writeCastCopy(this, uri)
                if (castFile == null) {
                    connectingTv = null
                    render()
                    snack("This photo can't be opened. It may have been moved or deleted.")
                    return@withLock false
                }
                currentCastCopyFile = castFile
                val castUrl = android.net.Uri.fromFile(castFile).toString()
                val title = genericPhotoTitle(item)
                val result = CompletableDeferred<Boolean>()
                castMedia(
                    url = castUrl,
                    title = title,
                    startAtMs = 0L,
                    isAudio = false,
                    isPhoto = true,
                    photoItem = item,
                    fromSlideshow = fromSlideshow,
                    castResult = result,
                )
                try {
                    photoCastRun.await(result) { job -> if (castJob === job) castJob = null }
                } finally {
                    // The engine now reads the copy through its own descriptor (or the cast never
                    // started): the file itself is no longer needed in cacheDir/cast (DL-24).
                    if (currentCastCopyFile == castFile) currentCastCopyFile = null
                    withContext(NonCancellable + Dispatchers.IO) { runCatching { castFile.delete() } }
                }
            } finally {
                castPhotoInFlight.decrementAndGet()
            }
        }
    }

    private fun endPhotoCastSession() {
        if (PhotoSlideshow.state.value.target == SlideTarget.TV) {
            PhotoSlideshow.stop()
        }
        currentCastCopyFile = null
        launchClearCastCopies()
    }

    /** Deletes cast copies except the current one, read under the lock (a newer cast's copy survives). */
    private fun launchClearCastCopies() {
        if (castPhotoInFlight.get() > 0) return
        val appCtx = applicationContext
        lifecycleScope.launch(Dispatchers.IO) {
            castCopyMutex.withLock {
                if (castPhotoInFlight.get() > 0) return@withLock
                PhotoMedia.clearCastCopies(appCtx, keep = currentCastCopyFile)
            }
        }
    }

    /** DLNA renderers reject Seek while TRANSITIONING; wait (≤ 10 s) for PLAYING, then seek. */
    private suspend fun resumeAt(ms: Long) {
        val playing = withTimeoutOrNull(15_000) {
            while (castStatus().state != PlaybackState.PLAYING) delay(50)
            true
        }
        try {
            if (playing == true) tvSeek(ms.toULong())
            else snack("${selectedName() ?: "The TV"} started from the beginning. It wasn't ready to jump to ${Zui.formatTime(ms)}.")
        } catch (e: ZincException) {
            snack("${selectedName() ?: "The TV"} couldn't jump to ${Zui.formatTime(ms)}. It's playing from the beginning.")
        } finally {
            resumePending = false
        }
    }

    private var lastPlaceAt = 0L

    /** The place on the TV goes into the same memory as the phone player's, so either one can go on there. */
    private fun rememberPlace(positionMs: Long, durationMs: Long, now: Long) {
        val video = tvVideo() ?: return
        // A TV that knows no length plays something live; and while it changes tracks its time means nothing.
        if (durationMs <= 0 || trackChange != null) return
        app.tvPlaces.remember(video, positionMs, durationMs, now)
    }

    private fun saveProgress(force: Boolean) {
        val now = System.currentTimeMillis()
        if (resumePending) return // don't overwrite the resume point before the seek lands
        if (!force && now - lastPlaceAt < 5_000) return
        val st = castStatus()
        if (lastCastPhoto != null && isLocal(st.mediaUrl)) return
        val url = stableUrl(st.mediaUrl) ?: return
        if (url.startsWith("file:")) return
        if (st.positionMs.toLong() <= 0) return
        lastPlaceAt = now
        rememberPlace(st.positionMs.toLong(), st.durationMs?.toLong() ?: 0, now)
        if (!force && now - lastSavedAt < 15_000) return
        lastSavedAt = now
        app.stores.recordCast(CastRecord(url, st.mediaTitle ?: Input.mediaTitle(url), st.positionMs.toLong(),
            st.durationMs?.toLong(), now, selectedName(),
            needsHeaders = app.stores.casts.any { it.url == url && it.needsHeaders }))
    }

    private fun togglePlay() {
        press(!(tvPress.waitingFor ?: (castStatus().state == PlaybackState.PLAYING)))
    }

    /**
     * Relative skip (remote ±10 s, notification, media buttons). It builds on what is shown, and a
     * skip shows its target at once: three quick taps of +10 s move 30 s, not 10.
     */
    private fun skipBy(deltaMs: Long) {
        val dur = castStatus().durationMs?.toLong()?.takeIf { it > 0 } ?: return
        seekTv((tvClock.position() + deltaMs).coerceIn(0, dur))
    }

    private fun seekTv(ms: Long) {
        tvClock.skip(ms); tvPress.busy()
        showTvPosition(castStatus().durationMs?.toLong())
        control { tvSeek(ms.toULong()) }
    }

    private fun stopWithUndo(from: String) {
        Log.i(TAG, "casting stopped from the $from")
        channelSwitcher.cancel(); steppedTo = null
        endTrackChange()
        tvQueue.clear()
        endTvSleep()
        val st = castStatus()
        val wasPhoto = lastCastPhoto != null && isLocal(st.mediaUrl)
        val url = stableUrl(st.mediaUrl); val title = st.mediaTitle ?: url?.let { Input.mediaTitle(it) }; val pos = st.positionMs.toLong()
        saveProgress(force = true)
        control {
            tvStop()
            if (shares.current != null) { shares.stopAll(); LocalCastService.stop(this) }
            // A live channel's relay ends with the cast (engine.stop); release the service too.
            else if (!engine.isSharing()) LocalCastService.stop(this)
        }
        endPhotoCastSession()
        if (!wasPhoto && url != null && title != null) {
            // ZC-UX-009: 5-second undo
            Snackbar.make(root, "Stopped casting", 5000).setAction("Undo") { castMedia(url, title, pos, isAudio = lastCastIsAudio) }
                .setAnchorView(anchorForSnack()).show()
        }
    }

    private fun reconnect() {
        if (chromecast.isActive) {
            // The Cast SDK resumes a suspended session by itself; never claim it is back before it is.
            if (chromecast.sessionState == ChromecastManager.SessionState.SUSPENDED) {
                snack("Reconnecting to ${chromecast.deviceName() ?: "the Chromecast"}…")
            } else {
                lost = false
            }
            render()
            return
        }
        val sel = activeTarget() ?: return openDevices()
        lifecycleScope.launch {
            try {
                tvRefreshStatus() // the session still exists; ask the TV again
                lost = false; render()
            } catch (e: CancellationException) {
                throw e
            } catch (e: ZincException) {
                // Not answering, or dropped from the network: search again so it can be chosen when back.
                snack(ErrorText.describe(errorCode(e), ErrorText.Action.CONNECT, sel.name))
                startDiscovery()
                reconnector.restart()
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
        val sel = activeTarget() ?: return openDevices()
        val sheet = RemoteSheet(this,
            onPlay = { press(true) }, onPause = { press(false) },
            onSeek = { ms -> seekTv(ms) },
            onSkip = { delta -> skipBy(delta) },
            onVolume = ::setTvVolume,
            onMute = { on -> if (chromecast.isActive) chromecast.setMuted(on) else dlnaRemote?.setMuted(on) },
            onStopCasting = { stopWithUndo("remote") }, onSwitchTv = { openDevices() }, onReconnect = { reconnect() },
            onPhone = { u, t ->
                val photoItem = lastCastPhoto?.takeIf { isLocal(u) }
                // From the TV to the phone it goes on without a question.
                val at = tvVideo()?.let(::placeOnTv)?.takeIf { (castStatus().durationMs?.toLong() ?: 0) > 0 }
                saveProgress(force = true)
                control { tvStop() }
                endPhotoCastSession()
                if (photoItem != null) {
                    nav.cancelGesture()
                    nav.close(announce = false)
                    photoViewer.show(photoItem.entryId, slideshow = false)
                    updateChrome()
                    updateBackEnabled()
                } else {
                    playOnPhone(stableUrl(u) ?: u, t, startAtMs = at)
                }
            },
            onReplay = {
                val st = castStatus()
                val photoItem = lastCastPhoto?.takeIf { isLocal(st.mediaUrl) }
                if (photoItem != null) {
                    photoCastJob?.cancel()
                    photoCastJob = lifecycleScope.launch { castPhoto(photoItem, fromSlideshow = false) }
                } else {
                    val now = activeTarget()
                    if (now == null) openDevices()
                    else st.mediaUrl?.let {
                        // Always the phone file itself (a fresh share): a served URL is not a phone
                        // file to executeCast, which would end its share and cast a 404 (DL-30).
                        val u = stableUrl(it) ?: it
                        executeCast(u, st.mediaTitle ?: Input.mediaTitle(u), now, 0, isAudio = lastCastIsAudio)
                    }
                }
            },
            onNext = { castNextInQueue() },
            onSleepTimer = { openTvSleepTimer() },
            onStream = {
                val url = streamNow?.first
                val r = activeTarget()
                if (url != null && r != null) chooseStream(url, liveChannelHeaders.takeIf { url == liveChannelUrl }, "Play on ${r.name}") {
                    castAgain(url, castStatus().mediaTitle ?: Input.mediaTitle(url), r)
                }
            },
            onSound = { changeSound() },
            onSubtitles = { chooseTvSubtitles() },
            onAudio = { chooseTvAudio() },
            onQueue = { if (tvQueue.kind == QueueKind.MUSIC) openMusicQueueSheet() else openVideoQueue() },
            onChannel = { by -> stepChannel(when (by) { 0 -> app.tvChannels.last(); 1 -> app.tvChannels.next(); else -> app.tvChannels.previous() }) },
            onChannels = {
                app.tvChannels.let { t ->
                    com.zinccast.app.ui.sheets.ChannelListSheet(this, t.list, t.current, ::onNow) { c -> t.picked(c, t.list, emptyList()); stepChannel(c) }.show()
                }
            },
            preview = com.zinccast.app.player.SeekPreview(this, lifecycleScope) { previewSource() },
            knowsTurning = app.prefs.dialTurned,
            onTurned = { app.prefs.dialTurned = true },
        )
        remoteSheet = sheet
        if (trackChange == null) trackNote = null
        tvVideo()?.let { url -> phoneFilms.chromecast = chromecast.isActive; lifecycleScope.launch { phoneFilms.refresh(url); render() } }
        sheet.show()
        sheet.bind(remoteModel(castStatus()))
        if (chromecast.isActive) { sheet.bindCast(chromecast.remoteState); return }
        followTvVolume()
    }

    private fun setTvVolume(percent: Int) {
        if (chromecast.isActive) chromecast.setVolume(percent) else dlnaRemote?.setVolume(percent)
    }

    /**
     * Gives the phone's volume buttons to the TV while something plays there and it tells its
     * volume. A change that is still on its way isn't replaced by the TV's older answer.
     */
    private fun giveVolumeButtons(state: com.zinccast.app.cast.RemoteSessionState?) {
        val shown = state?.takeIf { isCasting() && it.showsVolume }
        if (shown != null && com.zinccast.app.cast.RemoteControl.VOLUME in shown.pending) return
        notifications?.updateVolume(shown?.volumePercent)
        val session = notifications?.mediaSession?.takeIf { shown != null }
        val controller = android.support.v4.media.session.MediaControllerCompat.getMediaController(this)
        if (controller?.sessionToken != session?.sessionToken) {
            android.support.v4.media.session.MediaControllerCompat.setMediaController(this, session?.controller)
        }
    }

    /** What the TV plays, as this phone can open it; null for photos and sound. */
    private fun previewSource(): com.zinccast.app.player.PlaybackRequest? {
        val url = stableUrl(castStatus().mediaUrl) ?: return null
        if (lastCastIsAudio || lastCastPhoto != null) return null
        val headers = liveChannelHeaders.takeIf { url == liveChannelUrl }
        return com.zinccast.app.player.PlaybackRequest(url, null, null, headers?.toMap().orEmpty())
    }

    /** Volume and mute of the DLNA TV, while something plays there or the remote is open. */
    private fun followTvVolume() {
        val target = activeTarget()?.takeIf { dlnaIsTarget() && !lost && (isCasting() || remoteSheet?.isShowing == true) }
        if (target?.id == dlnaRemoteFor) {
            dlnaRemote?.let { r -> remoteSheet?.takeIf { it.isShowing }?.bindTv(r.state) }
            return
        }
        dlnaRemote?.close()
        dlnaRemote = null
        dlnaRemoteFor = target?.id
        if (target == null) { if (!chromecast.isActive) giveVolumeButtons(null); return }
        val remote = DlnaRemote(
            lifecycleScope, EngineTv(target.id), android.os.SystemClock::elapsedRealtime,
            onChange = { state -> remoteSheet?.takeIf { it.isShowing }?.bindTv(state); giveVolumeButtons(state) },
            onFailure = { control, e ->
                snack(when {
                    e != null -> ErrorText.describe(errorCode(e), ErrorText.Action.CONTROL, target.name)
                    control == com.zinccast.app.cast.RemoteControl.MUTE -> "${target.name} didn't answer, so the sound may not have changed."
                    else -> "${target.name} didn't answer, so the volume may not have changed."
                })
            },
        )
        dlnaRemote = remote
        remote.open(target.name)
    }

    /** The engine's selected DLNA TV, for as long as it stays [id]. */
    private inner class EngineTv(private val id: String) : DlnaRemote.Tv {
        override fun isTarget() = ready && dlnaIsTarget() && engineSelected()?.id == id
        override suspend fun volume(): Int = engine.volume().toInt()
        override suspend fun muted(): Boolean = engine.muted()
        override suspend fun setVolume(percent: Int) = engine.setVolume(percent.toUByte())
        override suspend fun setMuted(on: Boolean) = engine.setMuted(on)
        override fun changes(): DlnaRemote.Changes = object : DlnaRemote.Changes {
            private val stream = engine.volumeChanges()
            override suspend fun next() = stream.next()
            override fun stop() { stream.unsubscribe(); stream.destroy() }
        }
    }

    // ================================================================ Browser › video on this page

    /**
     * The page's selected player and other sources, each checked by the Rust core the way the TV
     * would load it before Cast is offered. Checks are cancelled when the sheet closes.
     */
    /** What links without a telling name turned out to be; a Chromecast has to be told the type. */
    private val checkedTypes = android.util.LruCache<String, String>(32)

    private suspend fun typeForChromecast(url: String): String? {
        checkedTypes.get(url)?.let { return it }
        if (Input.isMediaUrl(url)) return null // the name says it
        val c = try {
            withTimeoutOrNull(8_000) { engine.checkMedia(url) }
        } catch (_: ZincException) {
            null // the Chromecast may still be able to load it
        }
        return c?.mime?.also { checkedTypes.put(url, it) }
    }

    /** Works on the page's subtitle files off the main thread and keeps the choice on disk. */
    private suspend fun <T> pageSubtitles(work: (PageSubtitles) -> T): T = withContext(Dispatchers.IO) {
        val memory = PlaybackMemory.shared(this@MainActivity).also { it.load() }
        val result = work(PageSubtitles(SubtitleLibrary(File(filesDir, "subtitles")), memory))
        val (json, generation) = memory.snapshotWithGeneration()
        memory.write(json, generation)
        result
    }

    private suspend fun showStreamChoices(sheet: PageVideoSheet, url: String) {
        val choices = choicesOf(url, null)?.takeIf { com.zinccast.app.cast.StreamWish.offered(it) } ?: return
        sheet.showChoices(com.zinccast.app.cast.StreamWish.summary(choices, wishFor(url)))
    }

    private fun openPageVideo(d: Detection) {
        if (!ready) return
        val title = d.pageTitle ?: browser.currentTitle
        // A subtitle file still on its way is waited for, then the video goes.
        var fetching: Job? = null
        fun afterSubtitles(go: () -> Unit) {
            val job = fetching?.takeIf { it.isActive } ?: return go()
            lifecycleScope.launch { job.join(); go() }
        }
        lateinit var sheet: PageVideoSheet
        sheet = PageVideoSheet(this, d, selectedName(), chromecast.isActive,
            onCast = { s -> afterSubtitles { castMedia(s.url, title ?: Input.mediaTitle(s.url)) } },
            onPhone = { s -> afterSubtitles { playOnPhone(s.url, title ?: Input.mediaTitle(s.url)) } },
            onSubtitle = { chosen ->
                val before = fetching
                fetching = lifecycleScope.launch {
                    before?.join()
                    val videos = sheet.sources.map { it.url }
                    val failed = pageSubtitles { page ->
                        if (chosen == null) { page.off(videos, System.currentTimeMillis()); null }
                        else (page.use(chosen, videos, System.currentTimeMillis()) as? PageSubtitles.Result.Failed)?.userMessage
                    }
                    sheet.showSubtitle(chosen?.label.takeIf { failed == null }, failed)
                }
            },
            onChoices = {
                sheet.sources.firstOrNull()?.url?.let { url -> chooseStream(url, null, "Done") { lifecycleScope.launch { showStreamChoices(sheet, url) } } }
            })
        // A Chromecast picks language and quality by itself.
        if (d.player?.source != null && !chromecast.isActive) sheet.sources.firstOrNull()?.let { first ->
            lifecycleScope.launch { showStreamChoices(sheet, first.url) }
        }
        if (d.subtitles.isNotEmpty()) sheet.sources.firstOrNull()?.let { first ->
            lifecycleScope.launch {
                val label = pageSubtitles { it.chosen(first.url) }
                if (fetching == null) sheet.showSubtitle(label, null)
            }
        }
        val jobs = sheet.sources.map { s ->
            lifecycleScope.launch {
                val r = try {
                    Readiness.Known(engine.checkMedia(s.url).also { c -> c.mime?.let { checkedTypes.put(s.url, it) } })
                } catch (e: CancellationException) {
                    throw e
                } catch (e: ZincException) {
                    Readiness.Failed(ErrorText.describe(errorCode(e), ErrorText.Action.CAST, selectedName(), UrlRedaction.scrub(e.message)))
                }
                Log.i(TAG, "source check ${s.provider} ${s.kind}: ${(r as? Readiness.Known)?.check?.verdict ?: r}")
                sheet.bind(s.url, r)
            }
        }
        sheet.setOnDismissListener { jobs.forEach { it.cancel() } }
        sheet.show()
    }

    /**
     * Built-in player; links it doesn't read (rtsp and the like) go to another app.
     * [queue] (channel list + position) enables channel up/down inside the player.
     */
    private fun playOnPhone(
        url: String,
        title: String?,
        mime: String? = null,
        queue: ChannelQueue? = null,
        headers: StreamRequestHeaders? = null,
        startAtMs: Long? = null,
    ) {
        if (refuseRestricted(url)) return
        if (PlayerActivity.canPlay(url)) { PlayerActivity.start(this, url, title, mime, queue, headers, startAtMs); return }
        if (!PhonePlayback.play(this, url, title, mime)) snack("No video player on this phone can open this kind of link.")
    }

    // ================================================================ Live › user playlists

    private fun <T> liveIo(block: () -> T, done: (T) -> Unit) {
        lifecycleScope.launch {
            try {
                val result = withContext(app.liveWriter) { block() }
                done(result)
            } catch (e: CancellationException) {
                throw e
            } catch (t: Throwable) {
                Log.e(TAG, "Live operation failed: ${t.javaClass.simpleName}")
                snack("Something went wrong. Try again.")
            }
        }
    }

    private fun scheduleRepair() {
        repairJob?.cancel()
        repairJob = lifecycleScope.launch {
            delay(5_000)
            liveIo({ app.live.store.repairDegraded() }) { }
        }
    }

    private fun refreshLive() {
        val failureTitles = synchronized(lastFailureTitles) { lastFailureTitles.toMap() }
        liveIo(
            block = {
                val store = app.live.store
                val cache = app.live.cache
                val playlists = store.playlists()
                val rows = playlists.map { rec ->
                    val info = cache.info(sourceOf(rec))
                    LiveScreen.Row(
                        record = rec,
                        channelCount = info?.count,
                        updatedAt = info?.updatedAt,
                        lastFailureTitle = failureTitles[rec.id],
                        importAgain = rec.kind == PlaylistKind.FILE && info?.lacksHeaders == true,
                    )
                }
                val notices = store.noticeStore.pending()
                rows to notices
            },
            done = { (rows, notices) ->
                live.bindPlaylists(rows, canAdd = rows.size < MAX_PLAYLISTS)
                live.bindNotices(notices)
                refreshChannels()
            }
        )
    }

    private fun sourceOf(rec: PlaylistRecord) = PlaylistSource(rec.id, rec.title, rec.url ?: "file-import:${rec.id}")

    private fun metaCache(rec: PlaylistRecord): PlaylistCache = object : PlaylistCache {
        override fun read(source: PlaylistSource): PlaylistSnapshot? = app.live.cache.read(source)
        override fun write(source: PlaylistSource, snapshot: PlaylistSnapshot) {
            val current = app.live.store.playlist(source.id)
            if (current == null || app.live.fs.exists("${source.id}.removed")) {
                return
            }
            val kindInt = if (current.kind == PlaylistKind.URL) 0 else 1
            app.live.cache.write(source, snapshot, CacheMeta(kindInt, current.title, current.fileName, current.addedAt))
        }
        override fun delete(source: PlaylistSource) {
            app.live.cache.delete(source)
        }
        /** Without them the whole list comes again: needed once for a list saved before guides were read. */
        override fun readValidators(source: PlaylistSource): StoredValidators? =
            app.live.cache.readValidators(source).takeIf { app.guides.links(source.id).listed != null }
        override fun writeValidators(source: PlaylistSource, stored: StoredValidators?) {
            if (stored != null && (app.live.store.playlist(source.id) == null || app.live.fs.exists("${source.id}.removed"))) {
                return
            }
            app.live.cache.writeValidators(source, stored)
        }
        override fun fingerprintOf(snapshot: PlaylistSnapshot): Fingerprint =
            app.live.cache.fingerprintOf(snapshot)
    }

    private fun handleAddUrl(url: String, userTitle: String?) {
        lastAddUrl = url
        live.showAdding(UrlRedaction.playlistLabel(url))

        addJob?.cancel()
        val generation = ++addGeneration
        addJob = lifecycleScope.launch {
            try {
                app.liveReady.await()
                if (!isActive || generation != addGeneration) return@launch

                val precheckError = withContext(app.liveWriter) {
                    val store = app.live.store
                    val playlists = store.playlists()
                    when {
                        playlists.any { it.url == url } -> "duplicate"
                        playlists.size >= MAX_PLAYLISTS -> "limit"
                        else -> null
                    }
                }
                if (!isActive || generation != addGeneration) return@launch

                if (precheckError != null) {
                    when (precheckError) {
                        "duplicate" -> live.showAddError("Couldn't add the playlist", "This playlist is already in My playlists.")
                        "limit" -> live.showAddError("Couldn't add the playlist", "You can keep up to 20 playlists. Remove one to add another.")
                    }
                    return@launch
                }

                var guideUrls = emptyList<String>()
                val fetchResult = try {
                    val running = EnginePlaylistFetcher(engine) { guideUrls = it }.start(url, null)
                    var poller: Job? = null
                    try {
                        coroutineScope {
                            poller = launch {
                                while (isActive) {
                                    delay(250)
                                    live.updateAddingProgress(PlaylistText.stage(running.progress()))
                                }
                            }
                            try {
                                running.result()
                            } finally {
                                poller?.cancel()
                            }
                        }
                    } catch (e: CancellationException) {
                        running.cancel()
                        throw e
                    } finally {
                        poller?.cancel()
                        running.close()
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Throwable) {
                    if (!isActive || generation != addGeneration) return@launch
                    val failure = PlaylistLoader.classify(e, Connectivity.isOnline(this@MainActivity))
                    val (failTitle, failBody) = PlaylistText.importFailure(failure.problem, failure.httpStatus, isFile = false)
                    live.showAddError(failTitle, failBody)
                    return@launch
                }

                if (!isActive || generation != addGeneration) return@launch

                val (channels, skipped, validators) = when (fetchResult) {
                    is FetchResult.Fetched -> Triple(fetchResult.channels, fetchResult.skipped, fetchResult.validators)
                    is FetchResult.NotModified -> {
                        val (failTitle, failBody) = PlaylistText.importFailure(PlaylistProblem.UNKNOWN, null, isFile = false)
                        live.showAddError(failTitle, failBody)
                        return@launch
                    }
                }

                if (channels.isEmpty()) {
                    val (errTitle, errBody) = PlaylistText.noPlayableChannels(skipped)
                    live.showAddError(errTitle, errBody)
                    return@launch
                }

                val (res, counts) = withContext(app.liveWriter) {
                    val store = app.live.store
                    val cache = app.live.cache
                    val fs = app.live.fs
                    val id = store.reserveId()

                    if (fs.exists("$id.removed")) {
                        return@withContext CreateResult.NotCommitted(java.io.IOException("tombstone exists for reserved id $id")) to (0 to 0)
                    }

                    val now = System.currentTimeMillis()
                    val title = userTitle?.trim()?.take(60)?.takeUnless { it.isBlank() } ?: UrlRedaction.playlistLabel(url).take(60)
                    val source = PlaylistSource(id, title, url)
                    val snap = PlaylistSnapshot(channels, skipped, now)
                    val meta = CacheMeta(0, title, null, now)
                    cache.write(source, snap, meta)
                    val createRes = store.create(PlaylistKind.URL, url, null, title, now, id)
                    if (createRes !is CreateResult.Committed) {
                        cache.delete(source)
                    } else {
                        app.guides.setListed(id, guideUrls)
                        if (!validators.isEmpty) runCatching {
                            cache.writeValidators(source, StoredValidators(validators, now, cache.fingerprintOf(snap)))
                        }
                    }
                    createRes to (channels.size to skipped)
                }

                val (channelCount, skippedCount) = counts
                if (res is CreateResult.Committed && res.degraded) {
                    scheduleRepair()
                }

                if (!isActive || generation != addGeneration) {
                    if (res is CreateResult.Committed) {
                        refreshLive()
                    }
                    return@launch
                }

                when (res) {
                    is CreateResult.Committed -> {
                        refreshLive()
                        live.openPlaylist(res.id)
                        val skippedMsg = if (skippedCount > 0) " · $skippedCount entries skipped" else ""
                        snack("${PlaylistText.count(channelCount)} added$skippedMsg")
                    }
                    is CreateResult.Invalid -> {
                        val reasonText = if (res.reason == "duplicate URL") {
                            "This playlist is already in My playlists."
                        } else {
                            "You can keep up to 20 playlists. Remove one to add another."
                        }
                        live.showAddError("Couldn't add the playlist", reasonText)
                    }
                    is CreateResult.NotCommitted -> {
                        live.showAddError("Couldn't save the playlist", "Something went wrong while saving. Try again.")
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (t: Throwable) {
                Log.e(TAG, "Add URL failed: ${t.javaClass.simpleName}")
                if (isActive && generation == addGeneration) {
                    live.showAddError("Couldn't add the playlist", "Something went wrong. Try again.")
                }
            }
        }
    }

    private fun handlePlaylistPicked(uri: android.net.Uri) {
        val targetImportId = pendingImportId ?: pendingImportFor?.id
        pendingImportId = null
        pendingImportFor = null

        addJob?.cancel()
        val generation = ++addGeneration
        addJob = lifecycleScope.launch {
            fun reportFileError(errTitle: String, errBody: String) {
                if (targetImportId == null) {
                    live.showAddError(errTitle, errBody)
                } else {
                    snack("$errTitle. $errBody")
                }
            }

            try {
                app.liveReady.await()
                if (!isActive || generation != addGeneration) return@launch

                val forRecord = if (targetImportId != null) {
                    val resolved = withContext(app.liveWriter) {
                        app.live.store.playlist(targetImportId)
                    }
                    if (!isActive || generation != addGeneration) return@launch
                    if (resolved == null) {
                        snack("That playlist was removed.")
                        return@launch
                    }
                    resolved
                } else null

                if (forRecord == null) {
                    live.showAdding("playlist file")
                }

                val fileResult = try {
                    withContext(Dispatchers.IO) {
                        var displayName = "playlist.m3u"
                        var querySize: Long? = null
                        try {
                            contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE), null, null, null)?.use { cursor ->
                                if (cursor.moveToFirst()) {
                                    val nameIdx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                                    if (nameIdx >= 0) {
                                        cursor.getString(nameIdx)?.take(200)?.let { displayName = it }
                                    }
                                    val sizeIdx = cursor.getColumnIndex(OpenableColumns.SIZE)
                                    if (sizeIdx >= 0 && !cursor.isNull(sizeIdx)) {
                                        querySize = cursor.getLong(sizeIdx)
                                    }
                                }
                            }
                        } catch (_: Throwable) {
                        }

                        if ((querySize ?: -1L) > 8 * 1024 * 1024) {
                            throw ZincException.ResponseTooLarge(8uL)
                        }
                        val input = contentResolver.openInputStream(uri)
                            ?: throw java.io.FileNotFoundException("Could not open stream for uri")
                        val maxBytes = 8 * 1024 * 1024
                        val baos = java.io.ByteArrayOutputStream()
                        val buffer = ByteArray(16 * 1024)
                        var totalBytes = 0
                        input.use { s ->
                            while (true) {
                                val read = s.read(buffer)
                                if (read < 0) break
                                totalBytes += read
                                if (totalBytes > maxBytes) {
                                    throw ZincException.ResponseTooLarge(8uL)
                                }
                                baos.write(buffer, 0, read)
                            }
                        }
                        val text = String(baos.toByteArray(), Charsets.UTF_8).removePrefix("\uFEFF")
                        displayName to text
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: SecurityException) {
                    val (t, b) = PlaylistText.fileUnreadable()
                    if (isActive && generation == addGeneration) reportFileError(t, b)
                    return@launch
                } catch (e: java.io.FileNotFoundException) {
                    val (t, b) = PlaylistText.fileUnreadable()
                    if (isActive && generation == addGeneration) reportFileError(t, b)
                    return@launch
                } catch (e: java.io.IOException) {
                    val (t, b) = PlaylistText.fileUnreadable()
                    if (isActive && generation == addGeneration) reportFileError(t, b)
                    return@launch
                } catch (e: ZincException.ResponseTooLarge) {
                    val (t, b) = PlaylistText.importFailure(PlaylistProblem.TOO_LARGE, null, isFile = true)
                    if (isActive && generation == addGeneration) reportFileError(t, b)
                    return@launch
                } catch (e: Throwable) {
                    val (t, b) = PlaylistText.fileUnreadable()
                    if (isActive && generation == addGeneration) reportFileError(t, b)
                    return@launch
                }

                if (!isActive || generation != addGeneration) return@launch

                val (displayName, text) = fileResult
                if (forRecord == null) {
                    live.showAdding(displayName)
                }

                var guideUrls = emptyList<String>()
                val (channels, skipped) = try {
                    val parsed = withContext(Dispatchers.Default) {
                        parsePlaylist(text)
                    }
                    guideUrls = parsed.guideUrls
                    val list = parsed.channels.map {
                        it.toLiveChannel()
                    }
                    list to parsed.skippedEntries.toInt()
                } catch (e: CancellationException) {
                    throw e
                } catch (e: ZincException.InvalidPlaylist) {
                    val (t, b) = PlaylistText.importFailure(PlaylistProblem.INVALID, null, isFile = true)
                    if (isActive && generation == addGeneration) reportFileError(t, b)
                    return@launch
                } catch (e: Throwable) {
                    val (t, b) = PlaylistText.importFailure(PlaylistProblem.INVALID, null, isFile = true)
                    if (isActive && generation == addGeneration) reportFileError(t, b)
                    return@launch
                }

                if (!isActive || generation != addGeneration) return@launch

                if (channels.isEmpty()) {
                    val (t, b) = PlaylistText.noPlayableChannels(skipped)
                    reportFileError(t, b)
                    return@launch
                }

                if (forRecord == null) {
                    val (res, count) = withContext(app.liveWriter) {
                        val store = app.live.store
                        val cache = app.live.cache
                        val fs = app.live.fs
                        val id = store.reserveId()

                        if (fs.exists("$id.removed")) {
                            return@withContext CreateResult.NotCommitted(java.io.IOException("tombstone exists for reserved id $id")) to 0
                        }

                        val now = System.currentTimeMillis()
                        val baseTitle = displayName.substringBeforeLast('.').take(60)
                        val title = if (baseTitle.isBlank()) "Imported playlist" else baseTitle
                        val source = PlaylistSource(id, title, "file-import:$id")
                        val snap = PlaylistSnapshot(channels, skipped, now)
                        val meta = CacheMeta(1, title, displayName, now)
                        cache.write(source, snap, meta)
                        val createRes = store.create(PlaylistKind.FILE, null, displayName, title, now, id)
                        if (createRes is CreateResult.Committed) app.guides.setListed(id, guideUrls) else cache.delete(source)
                        createRes to channels.size
                    }

                    if (res is CreateResult.Committed && res.degraded) {
                        scheduleRepair()
                    }

                    if (!isActive || generation != addGeneration) {
                        if (res is CreateResult.Committed) {
                            refreshLive()
                        }
                        return@launch
                    }

                    when (res) {
                        is CreateResult.Committed -> {
                            refreshLive()
                            live.openPlaylist(res.id)
                            snack("${PlaylistText.count(count)} imported from $displayName")
                        }
                        is CreateResult.Invalid -> {
                            live.showAddError("Couldn't add the playlist", "You can keep up to 20 playlists. Remove one to add another.")
                        }
                        is CreateResult.NotCommitted -> {
                            live.showAddError("Couldn't save the playlist", "Something went wrong while saving. Try again.")
                        }
                    }
                } else {
                    val rec = forRecord
                    val count = withContext(app.liveWriter) {
                        val store = app.live.store
                        val cache = app.live.cache
                        val fs = app.live.fs
                        if (store.playlist(rec.id) == null || fs.exists("${rec.id}.removed")) {
                            return@withContext 0
                        }
                        val now = System.currentTimeMillis()
                        val snap = PlaylistSnapshot(channels, skipped, now)
                        val source = PlaylistSource(rec.id, rec.title, rec.url ?: "file-import:${rec.id}")
                        val meta = CacheMeta(1, rec.title, rec.fileName, rec.addedAt)
                        cache.write(source, snap, meta)
                        app.guides.setListed(rec.id, guideUrls)
                        channels.size
                    }

                    if (!isActive || generation != addGeneration) {
                        refreshLive()
                        return@launch
                    }

                    live.reloadPlaylist(rec.id)
                    refreshLive()
                    snack("${PlaylistText.count(count)} imported from ${rec.fileName ?: displayName}")
                }
            } catch (e: CancellationException) {
                throw e
            } catch (t: Throwable) {
                Log.e(TAG, "File import failed: ${t.javaClass.simpleName}")
                if (isActive && generation == addGeneration) {
                    reportFileError("Couldn't add the playlist", "Something went wrong. Try again.")
                }
            }
        }
    }

    private fun resumeOnTv(r: CastRecord) = withChannelHeaders(r) {
        // The button says "Resume", so nothing is asked; the place may be a newer one, from this phone.
        lifecycleScope.launch { castMedia(r.url, r.title, watched(r.url).of(r.url, r.durationMs ?: 0)?.positionMs ?: r.positionMs) }
    }

    /**
     * Runs [then] with the request headers of a Live TV channel from the cast history in place. Only
     * the running app remembers them; after a restart they come from the saved playlist, and without
     * that the channel can't play, so say so instead of sending it to fail (DL-33).
     */
    private fun withChannelHeaders(r: CastRecord, then: (StreamRequestHeaders?) -> Unit) {
        if (!r.needsHeaders) { then(null); return }
        liveChannelHeaders?.takeIf { r.url == liveChannelUrl }?.let { then(it); return }
        lifecycleScope.launch {
            app.liveReady.await()
            val headers = withContext(app.liveWriter) {
                ChannelHeaders.find(r.url, app.live.store.playlists().asSequence().map { app.live.cache.peek(sourceOf(it)) })
            }
            if (headers == null) {
                snack("This channel's playlist isn't saved any more. Add it again in Live TV, then play the channel from there.")
                return@launch
            }
            liveChannelUrl = r.url; liveChannelHeaders = headers
            then(headers)
        }
    }

    // ================================================================ one tap plays

    /** A tap plays on the TV that is connected, else on this phone. It asks where to begin if that isn't clear. */
    private fun playHere(uri: String, title: String, mime: String?, startAtMs: Long? = null) {
        when {
            isCasting() && stableUrl(castStatus().mediaUrl) == uri -> openRemote()
            activeTarget() != null -> castMedia(uri, title, startAtMs, quick = true)
            else -> playOnPhone(uri, title, mime, startAtMs = startAtMs)
        }
    }

    private fun tapVideo(v: com.zinccast.app.model.LocalVideo) {
        if (app.prefs.tapPlays) playHere(v.uri, v.title, v.mime) else library.onVideo?.invoke(v)
    }

    /** "Continue watching" was tapped. */
    private fun tapItem(item: ContinueWatching.Item) {
        val cast = item.cast
        when {
            !app.prefs.tapPlays -> moreOf(item)
            cast?.needsHeaders == true -> goOn(item, onTv = activeTarget() != null)
            else -> playHere(item.uri, item.title, item.video?.mime, if (item.isNext) 0 else null)
        }
    }

    /** It was held: everything that can be done with it. */
    private fun moreOf(item: ContinueWatching.Item) {
        val video = item.video
        if (video != null) library.onVideo?.invoke(video)
        else MediaLinkSheet(this, item.uri, selectedName(), onCast = { goOn(item, onTv = true) }, onPhone = { goOn(item, onTv = false) },
            onOpenInBrowser = { openInBrowser(item.uri) }).show()
    }

    /** A button said where, and that it goes on: nothing is asked. */
    private fun goOn(item: ContinueWatching.Item, onTv: Boolean) {
        val cast = item.cast
        when {
            cast?.needsHeaders == true && onTv -> resumeOnTv(cast)
            cast?.needsHeaders == true -> withChannelHeaders(cast) { h -> playOnPhone(cast.url, cast.title, headers = h, startAtMs = item.positionMs) }
            onTv -> castMedia(item.uri, item.title, item.positionMs, quick = true)
            else -> playOnPhone(item.uri, item.title, item.video?.mime, startAtMs = item.positionMs)
        }
    }

    /** Brings back what [st] shows, after something else was played over it; null for a photo. */
    private fun whatPlays(st: com.zinccast.core.PlaybackStatus): (() -> Unit)? {
        val url = stableUrl(st.mediaUrl) ?: return null
        if (lastCastPhoto != null) return null
        val title = st.mediaTitle ?: Input.mediaTitle(url)
        val at = tvClock.position(); val audio = lastCastIsAudio
        val channel = app.tvChannels.current?.takeIf { it.streamUrl == url }; val list = app.tvChannels.list
        val headers = liveChannelHeaders.takeIf { url == liveChannelUrl }
        saveProgress(force = true)
        return {
            if (channel != null) channelToTv(channel, list, quick = true)
            else {
                if (headers != null) { liveChannelUrl = url; liveChannelHeaders = headers }
                castMedia(url, title, at, isAudio = audio, quick = true)
            }
        }
    }

    private var continueItems: List<ContinueWatching.Item>? = null
    private var continueJob: Job? = null

    /** The newest of them, if it isn't older than two days: Home's featured card. */
    private fun resumeItem(): ContinueWatching.Item? {
        val items = continueItems ?: return app.stores.resumeCandidate()?.let { Featured.itemOf(it) }
        return items.firstOrNull()?.takeIf { System.currentTimeMillis() - it.at <= 48L * 3600_000L }
    }

    /** Reads again what was watched on this phone and on TVs. */
    private fun refreshContinue() {
        if (!ready) return
        continueJob?.cancel()
        continueJob = lifecycleScope.launch {
            val shelf = PhoneVideos.load(this@MainActivity)
            val memory = PlaybackMemory.shared(this@MainActivity)
            withContext(Dispatchers.IO) { memory.load() }
            val casts = app.stores.casts
            val channels = app.stores.recentChannels.mapTo(HashSet()) { it.key }
            val items = withContext(Dispatchers.Default) {
                fun isChannel(url: String) = channels.isNotEmpty() && FavoriteHash.of(url) in channels
                val found = ContinueWatching.of(shelf?.videos, shelf?.library ?: VideoSeries.Library(emptyList(), emptyList()), { uri ->
                    memory.get(PlaybackKeys.of(uri))?.let { m ->
                        ContinueWatching.Watched(m.positionMs, m.durationMs, m.updatedAt, m.finished)
                    }
                }, casts, ::isChannel)
                // A film from a playlist that needs its headers: only the app itself can go on with it.
                (found + casts.filter { it.needsHeaders && it.isUnfinished && !isChannel(it.url) }.map { Featured.itemOf(it) }).sortedByDescending { it.at }
            }
            if (items != continueItems) { continueItems = items; render() }
        }
    }

    private var songs: List<com.zinccast.app.core.LocalTrack> = emptyList()
    private var songsAt = 0L

    private suspend fun searchableSongs(): List<com.zinccast.app.core.LocalTrack> {
        if (!MusicMedia.hasPermission(this)) return emptyList()
        val now = android.os.SystemClock.elapsedRealtime()
        if (songsAt == 0L || now - songsAt > 60_000) {
            songs = withContext(Dispatchers.IO) { runCatching { MusicMedia.scan(applicationContext) }.getOrDefault(songs) }
            songsAt = now
        }
        return songs
    }

    // ================================================================ channels

    private var channelsJob: Job? = null

    /** Favourites and recent channels of all playlists, for Home and Live TV. */
    private fun refreshChannels(afterMs: Long = 0) {
        channelsJob?.cancel()
        channelsJob = lifecycleScope.launch {
            delay(afterMs)
            app.liveReady.await()
            val found = app.liveShelf.mine()
            homeSlot.ifBuilt { it.bindChannels(found.favourites.map { m -> m.channel }, ::onNow) }
            liveSlot.ifBuilt { it.bindMine(found, ::onNow) }
        }
    }

    /** What the guide says is on now. */
    private fun onNow(c: LiveChannel): String? = app.guides.state.value.guide?.at(c, System.currentTimeMillis())?.first?.title

    private fun noteChannel(c: LiveChannel) {
        lifecycleScope.launch {
            val playlist = app.liveShelf.playlistOf(c) ?: return@launch
            app.stores.recordChannel(com.zinccast.app.core.RecentChannel(playlist, FavoriteHash.of(c.streamUrl), System.currentTimeMillis()))
            refreshChannels()
        }
    }

    private fun tapChannel(c: LiveChannel, list: List<LiveChannel>) {
        when {
            !ready -> Unit
            !app.prefs.tapPlays -> openLiveChannel(c, list)
            isCasting() && channelOnTv(castStatus())?.streamUrl == c.streamUrl -> openRemote()
            activeTarget() != null -> channelToTv(c, list, quick = true)
            else -> channelToPhone(c, list)
        }
    }

    private fun channelToTv(c: LiveChannel, list: List<LiveChannel>, quick: Boolean) {
        // Next and Previous stay near: a list can hold a million.
        val at = list.indexOfFirst { it.streamUrl == c.streamUrl }
        val near = if (at < 0) listOf(c) else list.subList((at - CHANNELS_NEAR).coerceAtLeast(0), (at + CHANNELS_NEAR).coerceAtMost(list.size))
        val back = if (quick && isCasting()) whatPlays(castStatus()) else null
        app.tvChannels.picked(c, near, app.liveShelf.shown.favourites.map { it.channel })
        val plan = ChannelHandoff.plan(c)
        liveChannelUrl = plan.url; liveChannelHeaders = plan.headers
        castMedia(plan.url, plan.title, quick = quick, undo = back)
    }

    private fun channelToPhone(c: LiveChannel, list: List<LiveChannel>) {
        val plan = ChannelHandoff.plan(c)
        noteChannel(c)
        playOnPhone(plan.url, plan.title,
            queue = PlayerActivity.queueOf(list.filterNot { RestrictedSites.isRestricted(it.streamUrl) }, c), headers = plan.headers)
    }

    /** Gone to with the remote, not sent to the TV yet: more presses may follow. */
    private var steppedTo: LiveChannel? = null
    private val channelSwitcher by lazy {
        com.zinccast.app.cast.ChannelSwitcher(lifecycleScope) { c ->
            steppedTo = null
            val tv = activeTarget() ?: return@ChannelSwitcher
            val plan = ChannelHandoff.plan(c)
            liveChannelUrl = plan.url; liveChannelHeaders = plan.headers
            executeCast(plan.url, plan.title, tv, 0)
        }
    }

    private fun stepChannel(c: LiveChannel?) {
        if (c == null) return
        steppedTo = c
        channelSwitcher.to(c)
        render()
    }

    /** The channel on the TV, or about to go there. */
    private fun channelOnTv(st: com.zinccast.core.PlaybackStatus): LiveChannel? {
        val playing = stableUrl(st.mediaUrl)
        return app.tvChannels.current?.takeIf {
            it === steppedTo || it.streamUrl == playing || (it.streamUrl == lastCastRequest?.first && it.streamUrl != castGoesOn)
        } ?: app.tvChannels.onTvNow?.takeIf { it.streamUrl == playing }
    }

    /** Channel → the existing cast flow (TV) or the phone's player. The stream URL is passed unchanged. */
    private fun openLiveChannel(c: LiveChannel, list: List<LiveChannel> = listOf(c)) {
        if (!ready) return
        val plan = ChannelHandoff.plan(c)
        LiveChannelSheet(this, plan, c.group, selectedName(),
            onTv = { channelToTv(c, list, quick = false) },
            onPhone = { channelToPhone(c, list) },
            programmes = app.guides.state.value.guide?.at(c, System.currentTimeMillis())?.let { (onNow, next) ->
                val clock = android.text.format.DateFormat.getTimeFormat(this)
                listOfNotNull(onNow?.let { "Now: ${it.title}, until ${clock.format(it.endMs)}" }, next?.let { "${clock.format(it.startMs)}: ${it.title}" })
            }.orEmpty()).show()
    }

    private fun copyPlaylistLink(url: String) {
        val cm = getSystemService(CLIPBOARD_SERVICE) as android.content.ClipboardManager
        val clip = android.content.ClipData.newPlainText("Playlist link", url).apply {
            val extras = description.extras ?: android.os.PersistableBundle()
            if (Build.VERSION.SDK_INT >= 33) {
                extras.putBoolean(android.content.ClipDescription.EXTRA_IS_SENSITIVE, true)
            } else {
                extras.putBoolean("android.content.extra.IS_SENSITIVE", true)
            }
            description.extras = extras
        }
        cm.setPrimaryClip(clip)
        snack("Playlist link copied")
    }

    // ================================================================ Music

    private fun openNowPlaying() {
        NowPlayingSheet(
            this,
            object : NowPlayingSheet.Actions {
                override fun openQueue() {
                    openMusicQueueSheet()
                }

                override fun castCurrent() {
                    val item = MusicPlayback.state.value.item
                        ?: app.queues.store(QueueKind.MUSIC).queue.current
                        ?: return
                    castFromQueue(item)
                }

                override fun selectedTvName(): String? = selectedName()
            },
        ).show()
    }

    private fun openVideoQueue() {
        QueueSheet(
            this,
            app.queues.store(QueueKind.VIDEOS),
            object : QueueSheet.Actions {
                override fun playOnPhone() {
                    PlayerActivity.startQueue(this@MainActivity, QueueKind.VIDEOS)
                }

                override fun cast(item: QueueItem) {
                    castFromQueue(item)
                }

                override fun selectedTvName(): String? = selectedName()
            },
        ).show()
    }

    private fun openMusicQueueSheet() {
        val store = app.queues.store(QueueKind.MUSIC)
        QueueSheet(
            this,
            store,
            object : QueueSheet.Actions {
                override fun playOnPhone() {
                    MusicPlayback.playQueue(this@MainActivity)
                }

                override fun cast(item: QueueItem) {
                    castFromQueue(item)
                }

                override fun selectedTvName(): String? = selectedName()
            },
        ).show()
    }

    private fun pausePhoneMusicIfPlaying() {
        val phase = MusicPlayback.state.value.phase
        if (phase == MusicUiState.Phase.PLAYING || phase == MusicUiState.Phase.PREPARING) {
            MusicPlayback.togglePlayPause(this)
        }
    }

    private fun handleOpenIntent(intent: Intent?): Boolean {
        if (intent?.getStringExtra(EXTRA_OPEN) == OPEN_MUSIC) {
            intent.removeExtra(EXTRA_OPEN)
            if (::navigation.isInitialized) {
                navigation.navigateTo(Screen.MUSIC)
                updateBackEnabled()
            }
            return true
        }
        if (intent?.action == CastIntents.ACTION_SHARED || intent?.action == PlayerActivity.ACTION_CAST) {
            setIntent(Intent(this, MainActivity::class.java)) // once, not again after a rotation
            // Drawn under the boot loader otherwise, and the sheets name the connected TV. The player
            // of a video that another app opened can also start this screen for the first time.
            if (ready && loaderGone) handOver(intent) else pendingHandOver = intent
            return true
        }
        return false
    }

    /** What another part of the app handed over while this screen was still starting. */
    private var pendingHandOver: Intent? = null

    private fun handOver(intent: Intent) {
        if (intent.action == PlayerActivity.ACTION_CAST) castFromPlayer(intent) else openShared(intent)
    }

    /** A link or a video from another app's Share menu ([ShareActivity]): opens it, casts nothing. */
    private fun openShared(shared: Intent) {
        if (!CastIntents.accepts(shared.getStringExtra(CastIntents.EXTRA_NONCE))) return
        val file = shared.getStringExtra(CastIntents.EXTRA_SHARED_FILE)
        if (file == null) {
            val link = shared.getStringExtra(CastIntents.EXTRA_SHARED_LINK)?.let { Input.classify(it) }
            if (link == null) snack("There's no link in what you shared.") else handleInput(link)
            return
        }
        val mime = shared.getStringExtra(CastIntents.EXTRA_SHARED_MIME)?.takeIf { '*' !in it }
        lifecycleScope.launch {
            val name = withContext(Dispatchers.IO) { displayName(android.net.Uri.parse(file)) } ?: "Shared video"
            LocalVideoSheet(this@MainActivity, com.zinccast.app.model.LocalVideo(0, file, name, 0, 0, mime), selectedName(),
                onCast = { castMedia(file, name) },
                onPhone = { playOnPhone(file, name, mime) }).show()
        }
    }

    private fun displayName(uri: android.net.Uri): String? = runCatching {
        contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
            ?.use { if (it.moveToFirst()) it.getString(0) else null }
    }.getOrNull()?.takeIf { it.isNotBlank() }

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

    private fun anchorForSnack(): View? = if (::snackAnchor.isInitialized && snackAnchor.translationY > 0) snackAnchor else null

    private fun snack(msg: String) {
        Snackbar.make(root, msg, Snackbar.LENGTH_LONG).setAnchorView(anchorForSnack()).apply {
            view.findViewById<android.widget.TextView>(com.google.android.material.R.id.snackbar_text)?.maxLines = 4
        }.show()
    }

    /** "Cast" from the phone player: same flow as any other cast (renderer pick, replace confirmation). */
    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleOpenIntent(intent)
    }

    private fun castFromPlayer(intent: Intent) {
        // Only the in-app player may hand over a cast (MainActivity is exported, DL-20).
        val fromPlayer = CastIntents.accepts(intent.getStringExtra(CastIntents.EXTRA_NONCE))
        intent.removeExtra(CastIntents.EXTRA_NONCE)
        if (!fromPlayer) { Log.w(TAG, "cast intent without the in-app nonce ignored"); return }
        val url = intent.getStringExtra(PlayerActivity.EXTRA_CAST_URL) ?: return
        val title = intent.getStringExtra(PlayerActivity.EXTRA_CAST_TITLE)
            ?: if (PlayerLinks.isPhoneFile(url)) "Video" else Input.mediaTitle(url)
        val at = intent.getLongExtra(PlayerActivity.EXTRA_CAST_POSITION, 0)
        // A channel played on the phone keeps its request headers (and is cast as live).
        PlayerActivity.headersOf(intent)?.let { liveChannelUrl = url; liveChannelHeaders = it }
        castMedia(url, title, at)
    }

    override fun onResume() {
        super.onResume()
        browserSlot.ifBuilt { it.onHostResume() }
        if (ready) { freshenResume(); refreshContinue() }
        if (::navigation.isInitialized && navigation.current == Screen.VIDEOS) { library.refresh(); showWatched() } // returning from app settings or the player
        if (::navigation.isInitialized && navigation.current == Screen.MUSIC) {
            val hasPerm = MusicMedia.hasPermission(this)
            val changed = lastMusicPermission != null && lastMusicPermission != hasPerm
            lastMusicPermission = hasPerm
            if (hasPerm) {
                music.setPermissionDeniedPermanently(false)
            }
            if (changed) music.refresh(force = true) else music.refresh()
        }
        if (::navigation.isInitialized && navigation.current == Screen.PHOTOS) photos.refresh()
        updateBackEnabled()
    }

    override fun onPause() {
        super.onPause()
        nav.cancelGesture() // backgrounding cancels a scrub
        browserSlot.ifBuilt { it.onHostPause() }
        if (ready) saveProgress(force = true)
    }

    override fun onStart() {
        super.onStart()
        started = true
        if (ready) updateListening()
    }

    override fun onStop() {
        super.onStop()
        started = false
        updateStartWindowMotion()
        if (ready) updateListening()
        scanJob?.cancel()
        MulticastLockManager.release()
    }

    override fun onDestroy() {
        super.onDestroy()
        if (duplicateInstance) return // finished in onCreate before anything was set up
        app.stores.removeListener(storesListener)
        if (app.tvPlaces.screen === this) app.tvPlaces.screen = null
        // Both are process-wide and capture this activity: clearing them lets a finished activity
        // (and its views, WebViews and Dock) be collected instead of living until the next launch.
        // Only our own hooks are cleared, never ones a newer instance has already installed.
        if (SheetCoordinator.onSheetOpening === sheetOpening) SheetCoordinator.onSheetOpening = null
        if (SheetCoordinator.windowBlurAllowed === blurAllowed) SheetCoordinator.windowBlurAllowed = { true }
        notifications?.release()
        chromecast.release()
        android.os.Looper.myQueue().removeIdleHandler(deferredBuild)
        browserSlot.ifBuilt { it.destroy() } // a Browser that was never built has nothing to free
    }

    /** Set when this instance finished itself in onCreate as a duplicate (nothing else was initialised). */
    private var duplicateInstance = false

    /**
     * True for a fresh MainActivity that is not its task's root while that task (one of ours) is rooted
     * at a MainActivity: singleTop only reuses the instance when it is on top, so an outside start with
     * the player on top would otherwise stack a second main screen without saved state (LDPlayer R1 F3).
     * Starts into another app's task are not ours and are left alone.
     */
    private fun isDuplicateInOwnTask(savedInstanceState: Bundle?): Boolean {
        if (savedInstanceState != null || isTaskRoot) return false
        val am = getSystemService(android.app.ActivityManager::class.java) ?: return false
        return runCatching {
            am.appTasks.any { t ->
                val info = t.taskInfo
                @Suppress("DEPRECATION")
                val id = if (Build.VERSION.SDK_INT >= 29) info.taskId else info.persistentId
                id == taskId && info.baseActivity?.className == MainActivity::class.java.name
            }
        }.getOrDefault(false)
    }

    private fun pickerMaxItems(): Int {
        val cap = PhotoLibrary.maxPhotosFor(Build.VERSION.SDK_INT)
        val hasSystemLimit = Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU ||
            (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R &&
                android.os.ext.SdkExtensions.getExtensionVersion(Build.VERSION_CODES.R) >= 2)
        val platformMax = if (hasSystemLimit) {
            runCatching { MediaStore.getPickImagesMaxLimit() }.getOrDefault(cap)
        } else {
            cap
        }
        return platformMax.coerceIn(2, cap)
    }

    private companion object {
        /** How far from a channel Next and Previous reach in a long list, each way. */
        const val CHANNELS_NEAR = 300
        // Process-lifetime, like the engine and the Cast session (survive Activity recreation).
        /** Set when the user picks a Chromecast: the engine's DLNA selection (no deselect API) is ignored until a DLNA TV is picked again. */
        var dlnaSuppressed = false
        /** URL of the Live TV channel last sent to a TV: cast as a live stream (no seek bar). */
        var liveChannelUrl: String? = null
        /** Request headers of [liveChannelUrl] (ADR-0002); null when it needs none. */
        var liveChannelHeaders: StreamRequestHeaders? = null

        const val TAG = "ZincMain"
        const val SCAN_MS = 6_000
        const val STATE_SCREEN = "zinc.screen"
        /** Opening the app again while it still runs: Android's start window fades into Home. */
        private const val START_WINDOW_FADE_MS = 160L
        /** How long a browsing-data clear waits for startup before clearing WebView data alone. */
        private const val CLEAR_BOOT_WAIT_MS = 20_000L
        const val STATE_TABS = "zinc.browser_tabs"
        const val STATE_ASKED_MUSIC_BEFORE = "zinc.asked_music_before"
        const val STATE_PENDING_PHOTO_PICK_MAX = "zinc.pending_photo_pick_max"
        const val EXTRA_OPEN = "zinc.open"
        const val OPEN_MUSIC = "MUSIC"
        val PLAYLIST_MIMES = arrayOf(
            "audio/x-mpegurl",
            "audio/mpegurl",
            "application/x-mpegurl",
            "application/vnd.apple.mpegurl",
            "text/plain",
            "application/octet-stream",
        )
    }
}

internal fun PlaylistProgress.toFetchProgress(): FetchProgress = FetchProgress(
    stage = when (stage) {
        PlaylistStage.CONNECTING -> FetchStage.CONNECTING
        PlaylistStage.DOWNLOADING -> FetchStage.DOWNLOADING
        PlaylistStage.READING -> FetchStage.READING
        PlaylistStage.DONE -> FetchStage.DONE
    },
    bytesReceived = bytesReceived.toLong(),
    bytesTotal = bytesTotal?.toLong(),
    channels = if (channels > Int.MAX_VALUE.toUInt()) Int.MAX_VALUE else channels.toInt(),
)

/** Parser channel → UI channel; headers re-checked in Kotlin (ADR-0002). */
internal fun PlaylistChannel.toLiveChannel(): LiveChannel = LiveChannel(
    name, streamUrl, group, logoUrl, needsHeaders, tvgId,
    requestHeaders?.let { StreamRequestHeaders.of(it.userAgent, it.referer, it.origin) },
)

internal fun StreamRequestHeaders.toFfi(): StreamHeaders = StreamHeaders(userAgent, referer, origin)

internal fun PlaylistFetchOutcome.toFetchResult(): FetchResult = when (this) {
    is PlaylistFetchOutcome.NotModified ->
        FetchResult.NotModified(CacheValidators(validators.etag, validators.lastModified))
    is PlaylistFetchOutcome.Fetched ->
        FetchResult.Fetched(
            channels = playlist.channels.map {
                it.toLiveChannel()
            },
            skipped = playlist.skippedEntries.toInt(),
            validators = CacheValidators(validators.etag, validators.lastModified),
        )
}

internal class EnginePlaylistFetcher(
    private val engine: ZincEngineInterface,
    /** The TV guide links of a list that was downloaded. */
    private val onGuides: (List<String>) -> Unit = {},
) : PlaylistFetcher {
    override fun start(url: String, validators: CacheValidators?): RunningFetch {
        val fetch = engine.startPlaylistFetch(
            url,
            validators?.let { PlaylistValidators(it.etag, it.lastModified) },
        )
        return object : RunningFetch {
            private val closed = AtomicBoolean(false)

            override fun progress(): FetchProgress = fetch.progress().toFetchProgress()

            override suspend fun result(): FetchResult = withContext(Dispatchers.Default) {
                val r = fetch.result()
                if (r is PlaylistFetchOutcome.Fetched) onGuides(r.playlist.guideUrls)
                r.toFetchResult()
            }

            override fun cancel() {
                if (!closed.get()) {
                    fetch.cancel()
                }
            }

            override fun close() {
                if (closed.compareAndSet(false, true)) {
                    fetch.close()
                }
            }
        }
    }
}

