package com.zinccast.app.player

import android.animation.ValueAnimator
import android.app.PendingIntent
import android.app.PictureInPictureParams
import android.app.RemoteAction
import android.content.BroadcastReceiver
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.graphics.Rect
import android.graphics.drawable.Icon
import android.os.Build
import android.os.SystemClock
import android.provider.OpenableColumns
import android.provider.DocumentsContract
import android.util.Rational
import android.view.ScaleGestureDetector
import android.annotation.SuppressLint
import android.app.Activity
import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.content.pm.ActivityInfo
import android.content.res.Configuration
import android.database.ContentObserver
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.media.AudioManager
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.util.Log
import android.util.TypedValue
import android.view.Gravity
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup
import android.view.WindowManager
import android.view.accessibility.AccessibilityManager
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.ImageButton
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.SeekBar
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.OptIn
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.core.view.children
import androidx.core.view.updatePadding
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.media3.common.C
import androidx.media3.common.ForwardingPlayer
import androidx.media3.common.Player
import androidx.media3.common.VideoSize
import androidx.media3.common.util.UnstableApi
import androidx.media3.ui.CaptionStyleCompat
import androidx.media3.ui.PlayerView
import androidx.media3.ui.SubtitleView
import com.zinccast.app.media.VideoBackground
import com.zinccast.app.media.VideoSessionService
import com.zinccast.app.MainActivity
import com.zinccast.app.R
import com.zinccast.app.core.LiveChannel
import com.zinccast.app.core.PhonePlayback
import com.zinccast.app.core.StreamRequestHeaders
import com.zinccast.app.core.queue.QueueItem
import com.zinccast.app.core.queue.QueueKind
import com.zinccast.app.core.queue.QueueLoad
import com.zinccast.app.core.queue.QueueOps
import com.zinccast.app.core.queue.QueueResult
import com.zinccast.app.core.queue.QueueStore
import com.zinccast.app.ui.sheets.ResumeSheet
import com.zinccast.app.ui.sheets.SubtitleSearchSheet
import com.zinccast.app.zinc
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToInt

/** Which links the built-in player takes. Pure; unit-tested. */
object PlayerLinks {
    /** Web links and phone files. `http` works in this player only ([StreamHttpDataSource]). */
    fun canPlay(url: String): Boolean {
        val scheme = url.trim().substringBefore(':', "").lowercase()
        return scheme == "https" || scheme == "http" || scheme == "content" || scheme == "file"
    }

    /** A file on this phone, or one that another app hands out. */
    fun isPhoneFile(url: String): Boolean = url.trim().substringBefore(':', "").lowercase().let { it == "content" || it == "file" }

    fun isHls(url: String): Boolean = StreamType.fromUrl(url) == androidx.media3.common.MimeTypes.APPLICATION_M3U8

    /** Links the TV can be handed (Cast action). Phone files go through Library's own flow; one that another app opened has none. */
    fun canCast(url: String): Boolean = url.trim().substringBefore(':', "").lowercase().let { it == "https" || it == "http" }
}

/**
 * Zinc Cast's own phone player ("Watch on this phone"): live TV, web videos and phone files.
 *
 * Playback logic lives in [PlaybackController]; this class only renders its [PlaybackController.state]
 * and owns the controls:
 * - Media3 controls: play/pause, ±10 s, timeline (only when the item is seekable), audio and
 *   subtitle tracks (settings), fullscreen. Previous/next mean **chapter** for files with
 *   chapters and **channel** when opened from a channel list; hidden otherwise.
 * - Brightness and volume: buttons in the top bar open a panel with −/slider/+ and the current
 *   level; vertical drags on the left (brightness) / right (volume) half do the same with an
 *   on-screen level. Brightness is a window override only (never the system setting) and ends
 *   with this screen. Volume is the media stream (same as the hardware keys); mute is the
 *   player's own volume, so the phone's volume is untouched.
 * - Status chip (opening, buffering N s, reconnecting n of 3, offline) and notices (sound only,
 *   slow source); errors with the actual cause and Try again / Next channel / Open in another app.
 */
@OptIn(UnstableApi::class)
class PlayerActivity : AppCompatActivity() {

    private var controller: PlaybackController? = null
    private var stateJob: Job? = null
    private var openJob: Job? = null
    private var memorySaveJob: Job? = null
    private var playerListener: Player.Listener? = null
    private lateinit var playerView: PlayerView
    private lateinit var topBar: LinearLayout
    private lateinit var titleView: TextView
    private lateinit var chaptersButton: ImageButton
    private lateinit var castButton: ImageButton
    private lateinit var statusChip: TextView
    private lateinit var bufferingRing: ProgressBar
    private lateinit var seekFeedback: TextView
    private lateinit var noticeView: TextView
    private lateinit var resumeChip: LinearLayout
    private lateinit var resumeText: TextView
    private lateinit var controlStrip: LinearLayout
    private lateinit var ccPill: TextView
    private lateinit var audioPill: TextView
    private lateinit var speedPill: TextView
    private lateinit var muteButton: TextView
    private lateinit var rotateButton: TextView
    private lateinit var abPill: TextView
    private lateinit var unlockPill: TextView
    private lateinit var gestureFrame: GestureFrame
    private lateinit var errorBox: LinearLayout
    private lateinit var errorText: TextView
    private lateinit var errorChooseFile: TextView
    private lateinit var errorNext: TextView
    private lateinit var hud: LinearLayout
    private lateinit var hudText: TextView
    private lateinit var hudBar: ProgressBar
    private lateinit var panel: LinearLayout
    private lateinit var panelTitle: TextView
    private lateinit var panelSlider: SeekBar
    private lateinit var panelValue: TextView
    private lateinit var panelAux: TextView

    private val memory by lazy { PlaybackMemory.shared(this) }
    private val settings by lazy { PlayerSettings(this) }

    // ---- Stage B state (docs/PLAYER_CAST_UX_UPGRADE_PLAN.md, Batch 3)
    private var aspectMode = AspectMode.FIT
    private var zoom = 1f
    private val abLoop = AbLoop()
    private val sleepTimer = SleepTimer()
    /** True while the window is in picture-in-picture. */
    private var inPip = false
    /** The app itself is opening another screen (picker, chooser): never enter PiP for that. */
    private var internalLaunch = false
    /** Sound keeps playing after the screen went away (VideoSessionService runs). */
    private var backgroundActive = false
    private var pipReceiver: BroadcastReceiver? = null
    private val abTick = object : Runnable {
        override fun run() {
            val p = controller?.player ?: return
            abLoop.check(p.currentPosition)?.let { p.seekExactly(it) }
            if (abLoop.active && p.isPlaying) main.postDelayed(this, AbLoop.tickMs(p.playbackParameters.speed))
        }
    }
    private val sleepRunnable = Runnable { onSleepTick() }
    private val backgroundHost = object : VideoBackground.Host {
        override val player: Player get() = controller?.player ?: error("no player")
        override val title: String get() = request?.title.orEmpty()
        override fun onStopRequested() = stopBackgroundPlayback(pause = true)
        override fun onBackgroundRefused() = stopBackgroundPlayback(pause = false)
    }
    private val subtitleLib by lazy { SubtitleLibrary(File(filesDir, "subtitles")) }
    private var currentKey: String? = null
    private var pendingImportKey: String? = null
    private var pendingSubtitle: SubtitleChoice? = null
    private var pendingAudioLanguage: String? = null
    private var lastTracksSession = -1
    private var lastTracksVersion = -1
    private var restoredSubOffsetMs: Long? = null
    private var playbackSpeed = 1f
    /** Set while a finger rests on the video to watch faster; [playbackSpeed] comes back when it lifts. */
    private var heldSpeed: Float? = null
    private var lastRenderedLive: Boolean? = null
    /** Start position requested by the open in progress (C.TIME_UNSET = default/resume). */
    private var openingStartMs = C.TIME_UNSET
    /** The sheet currently on screen; dismissed when the controller goes away (its buttons would do nothing). */
    private var openSheet: android.app.Dialog? = null
    private var topInsetPx = 0
    private var leftInsetPx = 0
    private var rightInsetPx = 0
    private var bottomInsetPx = 0
    private var gestureLeftInsetPx = 0
    private var gestureRightInsetPx = 0

    private var request: PlaybackRequest? = null
    /** Another app opened this video ([com.zinccast.app.OpenVideoActivity]): the screen is in that app's task. */
    private var fromOtherApp = false
    private var queue: ChannelQueue? = null
    private var queueKind: QueueKind? = null
    private var queueStartJob: Job? = null
    private enum class QueueError { NONE, EMPTY, LOAD_FAILED }
    private var queueError = QueueError.NONE
    private var playingEntryId: Long? = null
    private var handledEndedSession = -1
    private var handledMemoryEndedSession = -1
    private var resumeAtMs = C.TIME_UNSET
    /** Queue entry that [resumeAtMs] belongs to (queue mode); a position is never applied to another entry. */
    private var resumeEntryId: Long? = null
    private var playWhenReady = true
    /** Where to begin, if whoever opened this screen says so; then nothing is asked. */
    private var startExtraMs = C.TIME_UNSET
    /** "Resume or start over?" is on the screen; the video waits paused at that place. */
    private var question: ResumeQuestion? = null
    private var pendingAudioId: String? = null
    private var pendingTextId: String? = null
    private var controlsVisible = true
    private var locked = false
    private var videoPortrait: Boolean? = null
    private var orientationLock: Int? = null
    private var announcedFailure: PlaybackFailure.Failure? = null

    /** Window brightness override (0..1), or null = follow the system. */
    private var brightness: Float? = null
    private var muted = false
    /** Volume steps above the phone's own full volume; back to none with every new screen. */
    private var boost = 0
    private val soundBoost = SoundBoost()
    private var fullscreen = true
    private var panelMode: PanelMode? = null
    private enum class PanelMode { BRIGHTNESS, VOLUME }

    private val audio by lazy { getSystemService(AudioManager::class.java) }
    private val accessibilityManager by lazy { getSystemService(AccessibilityManager::class.java) }
    private val main = Handler(Looper.getMainLooper())
    private val hideHud = Runnable { hud.visibility = View.GONE }
    private val hideSeekFeedback = Runnable { seekFeedback.visibility = View.GONE }
    private val showBufferingRing = Runnable { bufferingRing.visibility = View.VISIBLE }
    private var bufferingWanted = false
    /** Lets Media3 show its controls by itself again once a double-tap seek has settled. */
    private val endQuietSeek = object : Runnable {
        override fun run() {
            val state = controller?.player?.playbackState
            if (state == Player.STATE_BUFFERING) { main.postDelayed(this, 250); return }
            playerView.controllerAutoShow = true
            if (state == Player.STATE_ENDED && playerView.useController) playerView.showController()
        }
    }
    private val hideResumeChipRunnable = Runnable {
        if (::resumeChip.isInitialized) resumeChip.visibility = View.GONE
    }
    private val hideUnlockPillRunnable = Runnable {
        if (::unlockPill.isInitialized) unlockPill.visibility = View.GONE
    }
    private val volumeObserver = object : ContentObserver(main) {
        override fun onChange(selfChange: Boolean) {
            if (boost > 0 && volumeIndex() < maxVolume()) { boost = 0; applyBoost() }
            if (panelMode == PanelMode.VOLUME) refreshPanel()
        }
    }

    private val subtitlePicker = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        val key = pendingImportKey
        pendingImportKey = null
        if (uri == null || key == null) return@registerForActivityResult
        importSubtitle(key, uri)
    }

    private val relocatePicker = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri == null) return@registerForActivityResult
        val newReq = PlaybackRequest(uri.toString(), request?.title, null)
        request = newReq
        resumeAtMs = C.TIME_UNSET
        playWhenReady = true
        if (controller != null) {
            openRequest(newReq, C.TIME_UNSET, byHand = true)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        // Video is always presented on dark chrome, whatever the app theme.
        delegate.localNightMode = androidx.appcompat.app.AppCompatDelegate.MODE_NIGHT_YES
        super.onCreate(savedInstanceState)
        if (intent.action == VideoSessionService.ACTION_RETURN) returnToPlaying()
        if (!readIntent(intent)) { finish(); return }
        screens += this
        if (fromOtherApp) endOtherPlayers()
        resumeAtMs = startExtraMs
        savedInstanceState?.let {
            resumeAtMs = it.getLong(STATE_POSITION, C.TIME_UNSET)
            resumeEntryId = it.getLong(STATE_RESUME_ENTRY, -1L).takeIf { id -> id > 0 }
            playWhenReady = it.getBoolean(STATE_PLAY, true)
            brightness = it.getFloat(STATE_BRIGHTNESS, -1f).takeIf { b -> b >= 0f }
            muted = it.getBoolean(STATE_MUTED, false)
            fullscreen = it.getBoolean(STATE_FULLSCREEN, true)
            locked = it.getBoolean(STATE_LOCKED, false)
            if (it.containsKey(STATE_ORIENTATION_LOCK)) {
                orientationLock = it.getInt(STATE_ORIENTATION_LOCK)
            }
            if (it.containsKey(STATE_VIDEO_PORTRAIT)) {
                videoPortrait = it.getBoolean(STATE_VIDEO_PORTRAIT)
            }
            playbackSpeed = it.getFloat(STATE_SPEED, 1f).coerceIn(0.25f, 4f)
            if (it.containsKey(STATE_SUB_OFFSET)) {
                restoredSubOffsetMs = it.getLong(STATE_SUB_OFFSET, 0L)
            }
            pendingImportKey = it.getString(STATE_IMPORT_KEY)
            aspectMode = AspectMode.fromName(it.getString(STATE_ASPECT))
            zoom = VideoFrameMath.clampZoom(it.getFloat(STATE_ZOOM, 1f))
        }
        // Hardware volume keys control media volume here even while paused.
        volumeControlStream = AudioManager.STREAM_MUSIC
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        drawEdgeToEdge()
        setContentView(buildUi())
        applyBrightness()
        applyFullscreen()
        applyOrientation()
        if (locked) setLocked(true)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        // The background-sound notification only brings this screen back.
        if (intent.action == VideoSessionService.ACTION_RETURN) return
        saveMemory()
        if (!readIntent(intent)) return
        resumeAtMs = startExtraMs; playWhenReady = true
        openCurrent()
    }

    override fun onStart() {
        super.onStart()
        contentResolver.registerContentObserver(Settings.System.CONTENT_URI, true, volumeObserver)
        endBackgroundPlayback()
        initController()
    }

    override fun onResume() {
        super.onResume()
        internalLaunch = false
        updatePipParams()
    }

    override fun onStop() {
        dismissSheet()
        contentResolver.unregisterContentObserver(volumeObserver)
        if (::gestureFrame.isInitialized) gestureFrame.cancelPending()
        saveQueuePositionToStore()
        saveMemory()
        main.removeCallbacks(preparePreviews)
        seekPreview.release()
        // Background sound (opt-in): keep the player, drop the picture. Never from PiP: closing the
        // PiP window means "stop", and a screen turned off while in PiP pauses as before.
        if (!(shouldKeepPlayingInBackground() && startBackgroundPlayback())) {
            releaseController(save = true)
        }
        super.onStop()
    }

    override fun onDestroy() {
        screens -= this
        if (backgroundActive) endBackgroundPlayback()
        // A screen destroyed while its sound played in the background still owns the player.
        if (controller != null) releaseController(save = true)
        unregisterPipReceiver()
        main.removeCallbacks(abTick)
        main.removeCallbacks(sleepRunnable)
        main.removeCallbacks(hideHud)
        main.removeCallbacks(hideSeekFeedback)
        main.removeCallbacks(showBufferingRing)
        main.removeCallbacks(endQuietSeek)
        main.removeCallbacks(hideResumeChipRunnable)
        main.removeCallbacks(hideUnlockPillRunnable)
        if (::gestureFrame.isInitialized) gestureFrame.cancelPending()
        super.onDestroy()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        controller?.let { savePosition(it) }
        saveMemory()
        outState.putLong(STATE_POSITION, resumeAtMs)
        outState.putLong(STATE_RESUME_ENTRY, resumeEntryId ?: -1L)
        outState.putBoolean(STATE_PLAY, playWhenReady)
        outState.putFloat(STATE_BRIGHTNESS, brightness ?: -1f)
        outState.putBoolean(STATE_MUTED, muted)
        outState.putBoolean(STATE_FULLSCREEN, fullscreen)
        outState.putBoolean(STATE_LOCKED, locked)
        orientationLock?.let { outState.putInt(STATE_ORIENTATION_LOCK, it) }
        videoPortrait?.let { outState.putBoolean(STATE_VIDEO_PORTRAIT, it) }
        outState.putFloat(STATE_SPEED, controller?.player?.playbackParameters?.speed?.takeIf { heldSpeed == null } ?: playbackSpeed)
        outState.putLong(STATE_SUB_OFFSET, controller?.subtitleOffset?.ms ?: restoredSubOffsetMs ?: 0L)
        outState.putString(STATE_IMPORT_KEY, pendingImportKey)
        outState.putString(STATE_ASPECT, aspectMode.name)
        outState.putFloat(STATE_ZOOM, zoom)
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        updateRotateButton()
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) applyFullscreen()
    }

    /** A video opened from another app replaces one that still plays (its sound, or in the small window). */
    private fun endOtherPlayers() {
        for (other in screens.toList()) if (other !== this && (other.fromOtherApp || other.controller != null)) other.finish()
    }

    /**
     * The background-sound notification looks for the player in Zinc Cast's own task. A video that
     * another app opened plays in that app's task: its own screen can bring that task back.
     */
    private fun returnToPlaying() {
        screens.lastOrNull { it.backgroundActive }?.let {
            it.startActivity(Intent(it, PlayerActivity::class.java).setAction(VideoSessionService.ACTION_RETURN)
                .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP))
        }
    }

    private fun readIntent(i: Intent): Boolean {
        fromOtherApp = i.getBooleanExtra(EXTRA_FROM_OTHER_APP, false)
        startExtraMs = i.getLongExtra(EXTRA_START_MS, C.TIME_UNSET)
        val kindName = i.getStringExtra(EXTRA_QUEUE_KIND)
        if (kindName != null) {
            val kind = QueueKind.entries.firstOrNull { it.name == kindName }
            if (kind != null) {
                queueKind = kind
                queue = null
                request = null
                playingEntryId = null
                queueError = QueueError.NONE
                ChannelQueue.pending = null
                return true
            }
        }
        val u = i.getStringExtra(EXTRA_URL)?.takeIf { it.isNotBlank() } ?: return false
        queueKind = null
        playingEntryId = null
        queueError = QueueError.NONE
        // Re-checked here (ADR-0002): only the three known names, valid values only.
        val headers = headersOf(i)?.toMap().orEmpty()
        request = PlaybackRequest(u, i.getStringExtra(EXTRA_TITLE), i.getStringExtra(EXTRA_MIME), headers)
        queue = if (i.getBooleanExtra(EXTRA_QUEUE, false)) ChannelQueue.pending?.takeIf { it.current?.url == u } else null
        ChannelQueue.pending = null
        return true
    }

    // ------------------------------------------------------------------------------ playback

    private fun initController() {
        if (controller != null) return
        val c = PlaybackController(this, lifecycleScope, ZincPlayers.Options.forPlaying(request?.url))
        controller = c
        c.player.volume = if (muted) 0f else 1f
        c.player.setPlaybackSpeed(playbackSpeed)
        updateSpeedPill(playbackSpeed)
        val listener = object : Player.Listener {
            override fun onAudioSessionIdChanged(audioSessionId: Int) { applyBoost() }

            override fun onIsPlayingChanged(isPlaying: Boolean) {
                if (!isPlaying) saveMemory()
                else if (question != null) withdrawQuestion() // "Play" on a headset or in the notification
                updateAbTicker()
                updatePipParams()
            }

            override fun onEvents(player: Player, events: Player.Events) {
                updateTimeRow(player)
                if (inPip && events.containsAny(Player.EVENT_IS_PLAYING_CHANGED, Player.EVENT_PLAY_WHEN_READY_CHANGED)) {
                    updatePipParams()
                }
            }

            override fun onVideoSizeChanged(videoSize: VideoSize) {
                if (videoSize.width <= 0 || videoSize.height <= 0) return
                val rawW = videoSize.width
                val rawH = videoSize.height
                val ratio = videoSize.pixelWidthHeightRatio.takeIf { it > 0f && !it.isNaN() } ?: 1f
                val w = rawW * ratio
                val h = rawH.toFloat()
                videoPortrait = h > w
                applyOrientation()
                updatePipParams()
                playerView.post { applyVideoFrame() }
            }
        }
        playerListener = listener
        c.player.addListener(listener)
        applySubtitleStyle()
        playerView.player = ZincForwardingPlayer(c.player)
        stateJob = lifecycleScope.launch { c.state.collect { render(it) } }
        memorySaveJob = lifecycleScope.launch {
            while (isActive) {
                delay(SAVE_EVERY_MS)
                if (controller?.player?.isPlaying == true) {
                    saveMemory()
                }
            }
        }
        openCurrent()
        if (locked) {
            playerView.hideController()
            playerView.useController = false
        } else {
            playerView.showController()
        }
    }

    private fun queueStore(): QueueStore? = queueKind?.let { zinc.queues.store(it) }

    /** [byHand]: someone chose this video; false when it came by going through a list. */
    private fun openCurrent(byHand: Boolean = true) {
        val c = controller ?: return
        queueStartJob?.cancel()
        queueStartJob = null
        val kind = queueKind
        if (kind != null) {
            val store = zinc.queues.store(kind)
            if (store.state.value is QueueLoad.Failed) {
                showQueueError(QueueError.LOAD_FAILED, "Couldn't load your ${kind.label} queue.")
                return
            }
            queueStartJob = lifecycleScope.launch {
                val q = store.awaitLoaded()
                if (controller !== c || queueKind != kind) return@launch
                if (store.state.value is QueueLoad.Failed) {
                    showQueueError(QueueError.LOAD_FAILED, "Couldn't load your ${kind.label} queue.")
                    return@launch
                }
                when (val step = QueuePlayback.start(q)) {
                    QueuePlayback.Step.Stop, QueuePlayback.Step.Nothing ->
                        showQueueError(QueueError.EMPTY, "Your ${kind.label} queue is empty.")
                    is QueuePlayback.Step.Open -> {
                        val here = resumeAtMs.takeIf { it != C.TIME_UNSET && resumeEntryId == step.item.entryId }
                        openQueueItem(step.item, here ?: C.TIME_UNSET, byHand, step.startMs)
                    }
                }
            }
            return
        }
        val r = queue?.current ?: request ?: return
        queueError = QueueError.NONE
        openRequest(r, resumeAtMs, byHand)
    }

    /** [queueMs]: the place the queue has for it, for a video that is not remembered by itself. */
    private fun openQueueItem(item: QueueItem, startAtMs: Long, byHand: Boolean, queueMs: Long) {
        queueError = QueueError.NONE
        playingEntryId = item.entryId
        openRequest(QueuePlayback.toRequest(item), startAtMs, byHand, queueMs, item.durationMs)
    }

    /**
     * Begins [r] at [startAtMs]. Without one it goes by what is remembered: a video that was left in
     * the middle asks whether to resume, or just goes on there if it wasn't opened [byHand].
     */
    private fun openRequest(r: PlaybackRequest, startAtMs: Long, byHand: Boolean, queueMs: Long = 0, queueLengthMs: Long = 0) {
        val c = controller ?: return
        openJob?.cancel()
        withdrawQuestion()
        hideResumeChip()
        videoPortrait = null
        pendingSubtitle = null
        pendingAudioLanguage = null
        pendingAudioId = null
        pendingTextId = null
        currentKey = PlaybackKeys.of(r.url)
        request = r
        if (abLoop.active || abLoop.a != null) { abLoop.clear(); updateAbPill(); updateAbTicker() }
        titleView.text = r.title.orEmpty()
        if (r.title == null && PlayerLinks.isPhoneFile(r.url)) findName(r)
        castButton.visibility = if (PlayerLinks.canCast(r.url) || PlayerLinks.isPhoneFile(r.url) || fromOtherApp) View.VISIBLE else View.GONE
        if (::audioPill.isInitialized) audioPill.visibility = View.GONE
        val explicitStart = startAtMs
        openingStartMs = startAtMs
        resumeAtMs = C.TIME_UNSET
        updateQueueButtons()
        openJob = lifecycleScope.launch {
            withContext(Dispatchers.IO) { memory.load(); PhoneFileNames.learn(this@PlayerActivity, r.url) }
            if (!isActive || controller !== c) return@launch
            val key = PlaybackKeys.of(r.url) // a file from another app goes by its name from here on
            currentKey = key
            val subs = withContext(Dispatchers.IO) { loadSideSubtitles(key) }
            if (!isActive || controller !== c || currentKey != key) return@launch
            c.applyLanguagePreferences(memory.preferredAudioLanguages(), memory.preferredTextLanguage)
            val mem = memory.get(key)
            val beginning = when {
                explicitStart != C.TIME_UNSET -> null
                mem != null -> Beginning.of(mem.positionMs, mem.durationMs, byHand)
                else -> Beginning.of(queueMs, queueLengthMs, byHand)
            }
            val start = when (beginning) {
                null -> explicitStart
                Beginning.Start -> C.TIME_UNSET
                is Beginning.GoOn -> beginning.positionMs
                is Beginning.Ask -> beginning.question.positionMs
            }
            openingStartMs = start
            // Behind the question the picture of that place is already loading, so the answer plays at once.
            c.open(r.copy(subtitles = subs), start, playWhenReady && beginning !is Beginning.Ask)
            lastTracksSession = c.state.value.session
            lastTracksVersion = c.state.value.tracksVersion
            c.subtitleOffset.ms = restoredSubOffsetMs?.also { restoredSubOffsetMs = null }
                ?: mem?.subtitleOffsetMs
                ?: 0L
            pendingSubtitle = mem?.subtitle
            pendingAudioLanguage = mem?.audioLanguage
            pendingAudioId = mem?.audioId
            pendingTextId = mem?.textId
            when (beginning) {
                is Beginning.GoOn -> showResumeChip(beginning.positionMs)
                is Beginning.Ask -> ask(beginning.question)
                else -> Unit
            }
        }
    }

    private fun ask(q: ResumeQuestion) {
        if (isFinishing || isDestroyed) return
        question = q
        val sheet = ResumeSheet(this, q, titleView.text?.toString(), request?.url) { resume ->
            question = null
            val c = controller
            val r = request
            if (resume == null || c == null || r == null) { finish(); return@ResumeSheet } // closed: not now
            playWhenReady = true
            if (itemInTransition(c)) {
                // Answered before the file was open: it opens anew, at the right place.
                openRequest(r, if (resume) q.positionMs else 0L, byHand = true)
            } else {
                if (!resume) c.player.seekTo(0L)
                c.player.play()
            }
        }
        dismissSheet()
        openSheet = sheet
        sheet.afterDismiss = { if (openSheet === sheet) openSheet = null }
        sheet.show()
    }

    /** Takes the question away without an answer. */
    private fun withdrawQuestion() {
        question = null
        (openSheet as? ResumeSheet)?.let { openSheet = null; it.withdraw() }
    }

    /** Asks the file's app for its name, beside the opening: a slow answer must not hold up the picture. */
    private fun findName(r: PlaybackRequest) {
        lifecycleScope.launch {
            val name = withContext(Dispatchers.IO) { displayNameOf(Uri.parse(r.url)) } ?: return@launch
            if (request?.url != r.url) return@launch
            request = request?.copy(title = name.take(MAX_TITLE))
            titleView.text = name.take(MAX_TITLE)
        }
    }

    /**
     * R-12: Media3 shows "0:00" as the length while an item prepares ("06:40 · 00:00"). The separator
     * and duration stay hidden until the player knows the length (live streams never show one).
     */
    private var timeRowKnown: Boolean? = null
    private fun updateTimeRow(player: Player) {
        val known = player.duration != C.TIME_UNSET && player.duration > 0L && !player.isCurrentMediaItemLive
        if (timeRowKnown == known || !::playerView.isInitialized) return
        val row = playerView.findViewById<LinearLayout>(androidx.media3.ui.R.id.exo_time) ?: return
        timeRowKnown = known
        for (i in 1 until row.childCount) row.getChildAt(i).visibility = if (known) View.VISIBLE else View.GONE
    }

    private fun saveMemory() {
        val c = controller ?: return
        val key = currentKey ?: return
        val p = c.player
        if (p.currentMediaItem == null || p.isCurrentMediaItemLive || itemInTransition(c)) return
        val pos = p.currentPosition.coerceAtLeast(0L)
        val dur = p.duration.takeIf { it != C.TIME_UNSET } ?: -1L
        val old = memory.get(key)
        // Nothing has been read of it yet: what was chosen before still holds.
        val opened = !p.currentTracks.isEmpty && pendingAudioLanguage == null && pendingAudioId == null && pendingSubtitle == null
        val sound = if (opened) TrackOptions.audio(p.currentTracks).firstOrNull { it.selected } else null
        val text = if (opened) TrackOptions.text(p.currentTracks).firstOrNull { it.selected } else null
        val finished = c.state.value.phase == PlaybackController.Phase.ENDED || ResumePolicy.isFinished(pos, dur)
        memory.put(
            key,
            ItemMemory(
                positionMs = if (finished) 0 else pos,
                durationMs = dur,
                audioLanguage = if (sound != null) sound.language else old?.audioLanguage,
                subtitle = if (opened) currentSubtitleChoice() else old?.subtitle,
                subtitleOffsetMs = c.subtitleOffset.ms,
                updatedAt = System.currentTimeMillis(),
                audioId = if (sound != null) sound.id else old?.audioId,
                textId = if (opened) text?.id else old?.textId,
                // Opened again but not begun: still one that was watched to the end.
                finished = finished || pos == 0L && old?.finished == true,
            ),
        )
        persistMemory()
    }

    private fun persistMemory() {
        io.launch {
            try {
                memory.save()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, e.javaClass.simpleName)
            }
        }
    }

    private fun currentSubtitleChoice(): SubtitleChoice? {
        val c = controller ?: return null
        if (c.isTextDisabled()) return SubtitleChoice.Off
        val selected = TrackOptions.text(c.player.currentTracks).firstOrNull { it.selected } ?: return null
        return if (selected.importedId != null) {
            SubtitleChoice.Imported(selected.importedId)
        } else {
            SubtitleChoice.Embedded(selected.language, selected.title)
        }
    }

    private fun showResumeChip(positionMs: Long) {
        if (locked || !::resumeChip.isInitialized) return
        val msg = "Resumed at ${formatTime(positionMs)}"
        resumeText.text = msg
        resumeChip.visibility = View.VISIBLE
        resumeChip.announceForAccessibility(msg)
        main.removeCallbacks(hideResumeChipRunnable)
        main.postDelayed(hideResumeChipRunnable, 6_000)
    }

    private fun hideResumeChip() {
        main.removeCallbacks(hideResumeChipRunnable)
        if (::resumeChip.isInitialized) resumeChip.visibility = View.GONE
    }

    /**
     * True while the player still holds the previous item (a new one is being opened): its
     * position, tracks and ended state belong to that previous item, never to [request].
     */
    private fun itemInTransition(c: PlaybackController): Boolean {
        val held = c.player.currentMediaItem?.mediaId ?: return true
        return held != request?.url
    }

    private fun shouldSkipQueuePositionSave(): Boolean {
        val store = queueStore() ?: return false
        val c = controller ?: return true
        return itemInTransition(c) ||
            c.state.value.phase == PlaybackController.Phase.ENDED ||
            !QueuePlayback.isPlaying(store.queue, playingEntryId)
    }

    private fun savePosition(c: PlaybackController) {
        if (queueKind != null && shouldSkipQueuePositionSave()) return
        val p = c.player
        if (question != null) {
            // Not answered yet: it is asked again when this screen comes back.
            resumeAtMs = C.TIME_UNSET
            resumeEntryId = null
            playWhenReady = true
            return
        }
        if (itemInTransition(c)) {
            // Still opening: keep the start the open asked for, not the previous item's position.
            resumeAtMs = openingStartMs
            resumeEntryId = playingEntryId
            return
        }
        // A live stream resumes at the live edge, not at an old position.
        resumeAtMs = if (p.isCurrentMediaItemLive || p.currentMediaItem == null) C.TIME_UNSET else p.currentPosition
        resumeEntryId = playingEntryId
        playWhenReady = p.playWhenReady
    }

    private fun saveQueuePositionToStore() {
        val store = queueStore() ?: return
        val c = controller ?: return
        if (shouldSkipQueuePositionSave()) return
        val p = c.player
        if (p.isCurrentMediaItemLive || p.currentMediaItem == null) return
        val pos = p.currentPosition.coerceAtLeast(0L)
        val entryId = playingEntryId
        store.update { q ->
            if (!QueuePlayback.isPlaying(q, entryId)) {
                QueueResult.Rejected(QueueResult.Reason.NO_CHANGE)
            } else {
                QueueOps.setPosition(q, pos)
            }
        }
    }

    private fun releaseController(save: Boolean) {
        openJob?.cancel(); openJob = null
        memorySaveJob?.cancel(); memorySaveJob = null
        queueStartJob?.cancel(); queueStartJob = null
        val c = controller ?: return
        if (save) savePosition(c)
        playerListener?.let { c.player.removeListener(it) }
        playerListener = null
        playingEntryId = null
        pendingSubtitle = null
        pendingAudioLanguage = null
        withdrawQuestion()
        stateJob?.cancel(); stateJob = null
        main.removeCallbacks(abTick)
        playerView.player = null
        soundBoost.release()
        c.release()
        controller = null
    }

    private fun showQueueError(error: QueueError, message: String) {
        if (locked) setLocked(false, showControls = false)
        queueError = error
        playingEntryId = null
        request = null
        titleView.text = ""
        castButton.visibility = View.GONE
        hideResumeChip()
        errorText.text = message
        errorChooseFile.visibility = View.GONE
        errorNext.visibility = View.GONE
        errorBox.visibility = View.VISIBLE
        topBar.visibility = View.VISIBLE
        playerView.hideController()
        playerView.useController = false
        updateControlStripVisibility()
        errorBox.announceForAccessibility(message)
        updateQueueButtons()
    }

    private fun handleQueueItemEnded() {
        val store = queueStore() ?: return
        val kind = queueKind ?: return
        saveMemory()
        val entryId = playingEntryId
        var step: QueuePlayback.Step? = null
        var isCurrentItem = false
        val reason = store.update { q ->
            isCurrentItem = QueuePlayback.isPlaying(q, entryId)
            if (!isCurrentItem) {
                step = QueuePlayback.start(q)
                QueueResult.Rejected(QueueResult.Reason.NO_CHANGE)
            } else {
                val (nextQ, s) = QueuePlayback.ended(q)
                step = s
                when {
                    nextQ !== q -> QueueResult.Ok(nextQ)
                    s == QueuePlayback.Step.Stop -> QueueOps.setPosition(q, 0L)
                    else -> QueueResult.Rejected(QueueResult.Reason.NO_CHANGE)
                }
            }
        }
        if (reason == QueueResult.Reason.PENDING || reason == QueueResult.Reason.LOAD_FAILED) return
        when (val s = step) {
            is QueuePlayback.Step.Open -> {
                playWhenReady = true
                openQueueItem(s.item, C.TIME_UNSET, byHand = false, queueMs = s.startMs)
            }
            QueuePlayback.Step.Stop -> {
                resumeAtMs = C.TIME_UNSET
                if (!isCurrentItem) {
                    showQueueError(QueueError.EMPTY, "Your ${kind.label} queue is empty.")
                }
            }
            QueuePlayback.Step.Nothing, null -> Unit
        }
    }

    private fun skipQueue(forward: Boolean) {
        val store = queueStore() ?: return
        val kind = queueKind ?: return
        saveQueuePositionToStore()
        saveMemory()
        val entryId = playingEntryId
        var step: QueuePlayback.Step? = null
        var isCurrentItem = false
        val reason = store.update { q ->
            isCurrentItem = QueuePlayback.isPlaying(q, entryId)
            if (!isCurrentItem) {
                step = QueuePlayback.start(q)
                QueueResult.Rejected(QueueResult.Reason.NO_CHANGE)
            } else {
                val (nextQ, s) = QueuePlayback.skip(q, forward)
                step = s
                if (nextQ !== q) QueueResult.Ok(nextQ) else QueueResult.Rejected(QueueResult.Reason.NO_CHANGE)
            }
        }
        if (reason == QueueResult.Reason.PENDING || reason == QueueResult.Reason.LOAD_FAILED) return
        when (val s = step) {
            is QueuePlayback.Step.Open -> {
                playWhenReady = true
                openQueueItem(s.item, C.TIME_UNSET, byHand = false, queueMs = s.startMs)
                val name = s.item.title
                showHud(name, -1)
                playerView.announceForAccessibility("Video: $name")
            }
            QueuePlayback.Step.Stop -> {
                if (!isCurrentItem) {
                    resumeAtMs = C.TIME_UNSET
                    showQueueError(QueueError.EMPTY, "Your ${kind.label} queue is empty.")
                }
            }
            QueuePlayback.Step.Nothing, null -> Unit
        }
    }

    private fun switchChannel(next: Boolean) {
        val q = queue ?: return
        (if (next) q.next() else q.previous()) ?: return
        saveMemory()
        resumeAtMs = C.TIME_UNSET; playWhenReady = true
        openCurrent(byHand = false)
        val name = q.current?.title.orEmpty()
        showHud(name, -1)
        playerView.announceForAccessibility("Channel: $name")
    }

    private fun chapters() = controller?.state?.value?.chapters.orEmpty()

    private fun seekChapter(next: Boolean) {
        val p = controller?.player ?: return
        val list = chapters(); if (list.isEmpty()) return
        val pos = p.currentPosition
        val target = if (next) list.firstOrNull { it.startUs / 1000 > pos + 500 }
            else list.lastOrNull { it.startUs / 1000 < pos - 3_000 } ?: list.first()
        target?.let { p.seekTo(it.startUs / 1000); showHud(chapterLabel(list.indexOf(it), it), -1) }
    }

    private fun chapterLabel(i: Int, c: MatroskaIndex.Chapter) = c.title.ifBlank { "Chapter ${i + 1}" }

    /**
     * Gives Media3's previous/next buttons a meaning: chapters for a file with chapters,
     * channels when opened from a list, or queue items in queue mode. Otherwise they are not offered at all.
     */
    private inner class ZincForwardingPlayer(p: Player) : ForwardingPlayer(p) {
        private fun hasQueueNext() = queueStore()?.let { QueuePlayback.hasNext(it.queue) } == true
        private fun hasQueuePrev() = queueStore()?.let { QueuePlayback.hasPrevious(it.queue) } == true
        private fun nav() = if (queueKind != null) {
            hasQueueNext() || hasQueuePrev()
        } else {
            queue?.hasNext == true || chapters().isNotEmpty()
        }
        override fun isCommandAvailable(command: Int): Boolean = when (command) {
            Player.COMMAND_SEEK_TO_NEXT -> if (queueKind != null) hasQueueNext() else nav()
            Player.COMMAND_SEEK_TO_PREVIOUS -> if (queueKind != null) hasQueuePrev() else nav()
            else -> super.isCommandAvailable(command)
        }
        override fun getAvailableCommands(): Player.Commands {
            val b = super.getAvailableCommands().buildUpon()
            if (queueKind != null) {
                if (hasQueueNext()) b.add(Player.COMMAND_SEEK_TO_NEXT) else b.remove(Player.COMMAND_SEEK_TO_NEXT)
                if (hasQueuePrev()) b.add(Player.COMMAND_SEEK_TO_PREVIOUS) else b.remove(Player.COMMAND_SEEK_TO_PREVIOUS)
            } else {
                if (nav()) b.addAll(Player.COMMAND_SEEK_TO_NEXT, Player.COMMAND_SEEK_TO_PREVIOUS)
                else b.removeAll(Player.COMMAND_SEEK_TO_NEXT, Player.COMMAND_SEEK_TO_PREVIOUS)
            }
            return b.build()
        }
        override fun seekToNext() {
            when {
                queueKind != null -> skipQueue(true)
                queue != null -> switchChannel(true)
                else -> seekChapter(true)
            }
        }
        override fun seekToPrevious() {
            when {
                queueKind != null -> skipQueue(false)
                queue != null -> switchChannel(false)
                else -> seekChapter(false)
            }
        }
    }

    /** The orange ring follows [PlaybackController.UiState.buffering] alone: a short wait to appear, none to go. */
    private fun setBuffering(on: Boolean) {
        if (on == bufferingWanted) return
        bufferingWanted = on
        main.removeCallbacks(showBufferingRing)
        if (on) main.postDelayed(showBufferingRing, BufferingIndicator.SHOW_DELAY_MS) else bufferingRing.visibility = View.GONE
    }

    private fun render(s: PlaybackController.UiState) {
        hideMedia3Buttons()
        setBuffering(s.buffering && queueError == QueueError.NONE)
        if (queueError != QueueError.NONE) {
            if (locked) setLocked(false, showControls = false)
            hideResumeChip()
            errorChooseFile.visibility = View.GONE
            errorNext.visibility = View.GONE
            errorBox.visibility = View.VISIBLE
            topBar.visibility = View.VISIBLE
            playerView.hideController()
            playerView.useController = false
            updateControlStripVisibility()
            updateQueueButtons()
            return
        }
        if (s.phase != PlaybackController.Phase.ENDED) {
            handledEndedSession = -1
            handledMemoryEndedSession = -1
        }
        statusChip.text = s.status.orEmpty()
        statusChip.visibility = if (s.status != null && s.phase != PlaybackController.Phase.FAILED) View.VISIBLE else View.GONE
        noticeView.text = s.notice.orEmpty()
        noticeView.visibility = if (s.notice != null && s.phase != PlaybackController.Phase.FAILED) View.VISIBLE else View.GONE
        chaptersButton.visibility = if (s.chapters.isNotEmpty()) View.VISIBLE else View.GONE
        if (question != null && (s.phase == PlaybackController.Phase.FAILED || s.isLive)) {
            withdrawQuestion() // there is no place to resume
            if (s.isLive) controller?.player?.play()
        }
        if (s.phase == PlaybackController.Phase.FAILED && s.failure != null) {
            if (locked) setLocked(false, showControls = false)
            hideResumeChip()
            errorText.text = s.failure.message
            val scheme = request?.url?.let { Uri.parse(it.trim()).scheme?.lowercase() }
            val showChooseFile = queueKind == null &&
                (s.failure.category == PlaybackFailure.Category.NO_ACCESS ||
                    s.failure.category == PlaybackFailure.Category.HTTP_NOT_FOUND) &&
                (scheme == "content" || scheme == "file")
            errorChooseFile.visibility = if (showChooseFile) View.VISIBLE else View.GONE
            val showNext = if (queueKind != null) {
                queueStore()?.let { QueuePlayback.hasNext(it.queue) } == true
            } else {
                queue?.hasNext == true
            }
            errorNext.text = if (queueKind != null) "Next video" else "Next channel"
            errorNext.visibility = if (showNext) View.VISIBLE else View.GONE
            errorBox.visibility = View.VISIBLE
            topBar.visibility = View.VISIBLE
            playerView.hideController()
            playerView.useController = false
            if (announcedFailure != s.failure) { announcedFailure = s.failure; errorBox.announceForAccessibility(s.failure.message) }
        } else {
            if (errorBox.visibility == View.VISIBLE) {
                if (!locked) {
                    playerView.useController = true
                    playerView.showController()
                }
            }
            errorBox.visibility = View.GONE
            announcedFailure = null
        }
        updateControlStripVisibility()
        if (s.session != lastTracksSession || s.tracksVersion != lastTracksVersion) {
            lastTracksSession = s.session
            lastTracksVersion = s.tracksVersion
            applyPendingTrackChoices()
            updateAudioButton()
        }
        if (s.isLive != lastRenderedLive) {
            lastRenderedLive = s.isLive
            updateAudioButton()
        }
        updateQueueButtons()
        if (s.phase == PlaybackController.Phase.ENDED && !s.isLive && sleepTimer.choice != SleepTimer.Choice.EndOfItem &&
            controller?.let { itemInTransition(it) } == false
        ) {
            // A-B repeat with B at the very end: the item ended before the tick saw B.
            abLoop.restartAtEnd()?.let { controller?.player?.seekExactly(it); return }
        }
        if (s.phase == PlaybackController.Phase.ENDED && !s.isLive && handledMemoryEndedSession != s.session &&
            controller?.let { itemInTransition(it) } == false
        ) {
            handledMemoryEndedSession = s.session
            saveMemory()
        }
        if (s.phase == PlaybackController.Phase.ENDED && !s.isLive && handledEndedSession != s.session) {
            handledEndedSession = s.session
            if (sleepTimer.choice == SleepTimer.Choice.EndOfItem) {
                // Sleep timer "End of video": stop here; a queue does not move on.
                sleepTimer.cancel()
                showHud("Stopped by the sleep timer", -1)
            } else if (queueKind != null) {
                handleQueueItemEnded()
            }
        }
    }

    private fun applyPendingTrackChoices() {
        val c = controller ?: return
        val tracks = c.player.currentTracks
        if (tracks.groups.isEmpty()) return

        if (pendingAudioLanguage != null || pendingAudioId != null) {
            // One that is gone from the file changes nothing: the player's own pick stays.
            val again = TrackOptions.again(TrackOptions.audio(tracks), pendingAudioId, pendingAudioLanguage)
            if (again != null && !again.selected) c.selectTrack(C.TRACK_TYPE_AUDIO, again.groupIndex, again.trackIndex)
            pendingAudioLanguage = null
            pendingAudioId = null
        }

        pendingSubtitle?.let { choice ->
            when (choice) {
                SubtitleChoice.Off -> c.disableText()
                is SubtitleChoice.Imported -> {
                    val match = TrackOptions.text(tracks)
                        .firstOrNull { it.supported && it.importedId == choice.id }
                    if (match != null) {
                        c.selectTrack(C.TRACK_TYPE_TEXT, match.groupIndex, match.trackIndex)
                    }
                }
                is SubtitleChoice.Embedded -> {
                    val textOpts = TrackOptions.text(tracks)
                    val exact = textOpts.firstOrNull {
                        it.supported && it.id != null && it.id == pendingTextId &&
                            (choice.language == null || TrackOptions.sameLanguage(it.language, choice.language))
                    } ?: textOpts.firstOrNull {
                        it.supported && it.importedId == null &&
                            it.title == choice.label && it.language == choice.language
                    }
                    val byLang = if (exact == null && choice.language != null) {
                        textOpts.firstOrNull {
                            it.supported && it.importedId == null &&
                                TrackOptions.sameLanguage(it.language, choice.language)
                        }
                    } else null
                    val match = exact ?: byLang
                    if (match != null) {
                        c.selectTrack(C.TRACK_TYPE_TEXT, match.groupIndex, match.trackIndex)
                    }
                }
            }
            pendingSubtitle = null
            pendingTextId = null
        }
    }

    /** Shows only the track controls that do something for the current item. */
    private fun updateAudioButton() {
        if (!::audioPill.isInitialized) return
        val c = controller
        val tracks = c?.player?.currentTracks
        val count = if (tracks != null) TrackOptions.audio(tracks).size else 0
        audioPill.visibility = if (count >= 2) View.VISIBLE else View.GONE
        val live = c?.state?.value?.isLive == true
        val hasText = tracks != null && TrackOptions.text(tracks).isNotEmpty()
        ccPill.visibility = if (!live || hasText) View.VISIBLE else View.GONE
        // Live streams play at real time (Media3 also tunes live speed itself); the chosen speed returns for files.
        speedPill.visibility = if (live || SpeedSteps.same(playbackSpeed, 1f)) View.GONE else View.VISIBLE
        inkStrip(ccPill, on = tracks != null && c?.isTextDisabled() == false && TrackOptions.text(tracks).any { it.selected })
        val wanted = if (live) 1f else heldSpeed ?: playbackSpeed
        if (c != null && c.player.playbackParameters.speed != wanted) c.player.setPlaybackSpeed(wanted)
    }

    private fun updateControlStripVisibility() {
        if (!::controlStrip.isInitialized) return
        val show = !locked && !inPip && controlsVisible && errorBox.visibility != View.VISIBLE && queueError == QueueError.NONE
        controlStrip.visibility = if (show) View.VISIBLE else View.GONE
    }

    private fun hideMedia3Buttons() {
        if (!::playerView.isInitialized) return
        playerView.setShowSubtitleButton(false)
        playerView.findViewById<View>(androidx.media3.ui.R.id.exo_settings)?.visibility = View.GONE
        playerView.findViewById<View>(androidx.media3.ui.R.id.exo_subtitle)?.visibility = View.GONE
    }

    private fun updateQueueButtons() {
        // Media3 labels these just "Rewind" / "Fast forward"; say what they do.
        playerView.findViewById<View>(androidx.media3.ui.R.id.exo_rew_with_amount)?.contentDescription = "Back 10 seconds"
        playerView.findViewById<View>(androidx.media3.ui.R.id.exo_ffwd_with_amount)?.contentDescription = "Forward 10 seconds"
        playerView.findViewById<View>(androidx.media3.ui.R.id.exo_rew)?.contentDescription = "Back 10 seconds"
        playerView.findViewById<View>(androidx.media3.ui.R.id.exo_ffwd)?.contentDescription = "Forward 10 seconds"
        val label = when {
            queueKind != null -> "video"
            queue != null -> "channel"
            chapters().isNotEmpty() -> "chapter"
            else -> null
        } ?: return
        playerView.findViewById<View>(androidx.media3.ui.R.id.exo_prev)?.contentDescription = "Previous $label"
        playerView.findViewById<View>(androidx.media3.ui.R.id.exo_next)?.contentDescription = "Next $label"
    }

    // ------------------------------------------------------------------------------ brightness & volume

    private fun currentBrightness(): Float = brightness ?: Levels.fromSystemBrightness(
        runCatching { Settings.System.getInt(contentResolver, Settings.System.SCREEN_BRIGHTNESS) }.getOrDefault(128))

    private fun setBrightness(v: Float?) {
        brightness = v?.let { Levels.clampBrightness(it) }
        applyBrightness()
        if (panelMode == PanelMode.BRIGHTNESS) refreshPanel()
    }

    /** Only this window; the system setting and auto-brightness are never written. */
    private fun applyBrightness() {
        val lp = window.attributes
        lp.screenBrightness = brightness ?: WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE
        window.attributes = lp
    }

    private fun maxVolume() = audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC)
    private fun volumeIndex() = audio.getStreamVolume(AudioManager.STREAM_MUSIC)
    /** The volume with what is added to it. */
    private fun volumeLevel() = volumeIndex() + boost

    /** Media stream volume, as the hardware keys set it; our own panel/HUD shows the level. */
    private fun setVolumeLevel(i: Int) {
        val target = i.coerceIn(0, maxVolume())
        runCatching { audio.setStreamVolume(AudioManager.STREAM_MUSIC, target, 0) }
        val more = (i - target).coerceIn(0, Levels.loudest(maxVolume()) - maxVolume())
        if (more != boost) {
            boost = more
            if (!applyBoost()) boost = 0 // this phone can't
        }
        if (target > 0 && muted) setMuted(false)
        if (panelMode == PanelMode.VOLUME) refreshPanel()
    }

    private fun applyBoost(): Boolean {
        val session = controller?.player?.audioSessionId ?: return true
        return soundBoost.apply(session, Levels.gainMb(maxVolume() + boost, maxVolume()))
    }

    /** The phone's own key first takes back what was added on top of full volume. */
    override fun onKeyDown(keyCode: Int, event: KeyEvent?): Boolean {
        if (keyCode != KeyEvent.KEYCODE_VOLUME_DOWN || boost == 0) return super.onKeyDown(keyCode, event)
        setVolumeLevel(volumeLevel() - 1)
        showVolumeHud()
        return true
    }

    private fun showVolumeHud() {
        val pct = Levels.volumePercent(volumeLevel(), maxVolume())
        showHud(if (muted) "Muted" else "Volume $pct%", pct.coerceAtMost(100))
    }

    private fun setMuted(m: Boolean) {
        muted = m
        controller?.player?.volume = if (m) 0f else 1f
        updateMuteButton()
        if (panelMode == PanelMode.VOLUME) refreshPanel()
    }

    private fun updateMuteButton() {
        if (!::muteButton.isInitialized) return
        muteButton.visibility = if (muted) View.VISIBLE else View.GONE
    }

    private fun togglePanel(mode: PanelMode) {
        if (locked) return
        panelMode = if (panelMode == mode) null else mode
        panel.visibility = if (panelMode == null) View.GONE else View.VISIBLE
        if (panelMode != null) { refreshPanel(); playerView.showController() }
    }

    private fun refreshPanel() {
        when (panelMode) {
            PanelMode.BRIGHTNESS -> {
                val v = currentBrightness()
                panelTitle.text = "Brightness"
                panelSlider.max = 100
                panelSlider.progress = Levels.percent(v)
                panelValue.text = "${Levels.percent(v)}%"
                panelSlider.contentDescription = "Brightness"
                panelSlider.stateDescriptionCompat("${Levels.percent(v)} percent")
                panelAux.text = if (brightness == null) "Auto (system)" else "Use system"
                panelAux.contentDescription = if (brightness == null) "Brightness follows the system" else "Return brightness to the system setting"
                panelAux.isEnabled = brightness != null
            }
            PanelMode.VOLUME -> {
                val max = maxVolume(); val i = volumeLevel()
                panelTitle.text = "Volume"
                panelSlider.max = Levels.loudest(max)
                panelSlider.progress = i
                val pct = Levels.volumePercent(i, max)
                panelValue.text = if (muted) "Muted" else "$pct%"
                panelSlider.contentDescription = "Volume"
                panelSlider.stateDescriptionCompat(if (muted) "Muted" else "$pct percent")
                panelAux.text = if (muted) "Unmute" else "Mute"
                panelAux.contentDescription = if (muted) "Unmute video" else "Mute video"
                panelAux.isEnabled = true
            }
            null -> {}
        }
    }

    private fun SeekBar.stateDescriptionCompat(s: String) {
        if (android.os.Build.VERSION.SDK_INT >= 30) stateDescription = s
    }

    private fun showHud(text: String, percent: Int) {
        hudText.text = text
        hudBar.visibility = if (percent >= 0) View.VISIBLE else View.GONE
        if (percent >= 0) hudBar.progress = percent
        hud.visibility = View.VISIBLE
        main.removeCallbacks(hideHud)
        main.postDelayed(hideHud, 1_200)
    }

    /** "+10s" / "−10s" on the side that was tapped, clear of the centre controls. */
    @SuppressLint("RtlHardcoded") // the side of the glass that was tapped, whatever the language
    private fun showSeekFeedback(totalMs: Long) {
        val back = totalMs < 0L
        seekFeedback.text = PlayerGestures.seekFeedback(totalMs)
        (seekFeedback.layoutParams as FrameLayout.LayoutParams).apply {
            gravity = Gravity.CENTER_VERTICAL or if (back) Gravity.LEFT else Gravity.RIGHT
            val side = playerView.width / 10
            leftMargin = if (back) side else 0
            rightMargin = if (back) 0 else side
            seekFeedback.layoutParams = this
        }
        seekFeedback.visibility = View.VISIBLE
        main.removeCallbacks(hideSeekFeedback)
        main.postDelayed(hideSeekFeedback, 800)
    }

    // ------------------------------------------------------------------------------ fullscreen

    /**
     * The picture has the whole screen, under the bars and beside a camera cutout; the controls keep
     * clear of both (insets listener in [buildUi]). Before Android 15 a window stops at the cutout and
     * the bars are painted in the theme's colour unless it asks for this.
     */
    @Suppress("DEPRECATION") // bar colours: without effect from Android 15 on, needed before
    private fun drawEdgeToEdge() {
        // Building the decor reads the theme, which turns the bars' contrast strip back on, so it goes first.
        window.decorView
        window.statusBarColor = Color.TRANSPARENT
        window.navigationBarColor = Color.TRANSPARENT
        if (Build.VERSION.SDK_INT >= 29) {
            window.isStatusBarContrastEnforced = false
            window.isNavigationBarContrastEnforced = false
        }
        if (Build.VERSION.SDK_INT >= 28) {
            window.attributes = window.attributes.apply {
                layoutInDisplayCutoutMode = if (Build.VERSION.SDK_INT >= 30) WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
                else WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
            }
        }
    }

    private fun applyFullscreen() {
        WindowCompat.setDecorFitsSystemWindows(window, false)
        WindowInsetsControllerCompat(window, window.decorView).apply {
            if (fullscreen) {
                hide(WindowInsetsCompat.Type.systemBars())
                systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            } else show(WindowInsetsCompat.Type.systemBars())
        }
        // setFullscreenButtonState notifies the click listener again when the state changes;
        // the guard keeps that echo from re-entering setFullscreen (it used to recurse until a
        // StackOverflowError, caught by PlayerUiTest.fullscreenToggle).
        if (::playerView.isInitialized && !applyingFullscreen) {
            applyingFullscreen = true
            try { playerView.setFullscreenButtonState(fullscreen) } finally { applyingFullscreen = false }
        }
    }

    private var applyingFullscreen = false

    private fun setFullscreen(on: Boolean) {
        if (applyingFullscreen || on == fullscreen) return
        fullscreen = on
        // The fullscreen button hands orientation back to automatic (clears a Rotate choice).
        orientationLock = null
        applyOrientation(fromFullscreenToggle = true)
        updateRotateButton()
        applyFullscreen()
    }

    private fun applyOrientation(fromFullscreenToggle: Boolean = false) {
        if (!fromFullscreenToggle && videoPortrait == null && orientationLock == null) return
        requestedOrientation = orientationLock ?: when {
            !fullscreen -> ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
            videoPortrait == true -> ActivityInfo.SCREEN_ORIENTATION_SENSOR_PORTRAIT
            else -> ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
        }
    }

    private fun isLandscapeConfig(): Boolean =
        resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE

    private fun updateRotateButton() {
        if (!::rotateButton.isInitialized) return
        val desc = if (isLandscapeConfig()) "Rotate to portrait" else "Rotate to landscape"
        rotateButton.contentDescription = desc
        rotateButton.tooltipText = desc
    }

    private fun toggleOrientationLock() {
        orientationLock = if (isLandscapeConfig()) {
            ActivityInfo.SCREEN_ORIENTATION_SENSOR_PORTRAIT
        } else {
            ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
        }
        applyOrientation()
        updateRotateButton()
    }

    /**
     * Toggles screen lock. While locked, player controls, top bar, control strip, panels and
     * gestures are disabled; only the temporary Unlock pill is shown on tap. Back still leaves
     * the player and hardware volume keys continue to control STREAM_MUSIC.
     */
    private fun setLocked(lock: Boolean, showControls: Boolean = !lock) {
        locked = lock
        if (::gestureFrame.isInitialized) gestureFrame.cancelPending()
        hideUnlockPill()
        if (lock) {
            panelMode = null
            if (::panel.isInitialized) panel.visibility = View.GONE
            hideResumeChip()
            if (::playerView.isInitialized) {
                playerView.hideController()
                playerView.useController = false
            }
            if (::topBar.isInitialized) topBar.visibility = View.GONE
            updateControlStripVisibility()
            if (touchExplorationEnabled()) showUnlockPill()
        } else {
            if (::playerView.isInitialized && errorBox.visibility != View.VISIBLE && queueError == QueueError.NONE) {
                playerView.useController = true
                if (showControls) playerView.showController()
            }
            updateControlStripVisibility()
        }
    }

    private fun showUnlockPill() {
        if (!locked || !::unlockPill.isInitialized) return
        unlockPill.visibility = View.VISIBLE
        main.removeCallbacks(hideUnlockPillRunnable)
        // With TalkBack the pill stays: explore-by-touch users must always be able to reach it.
        if (!touchExplorationEnabled()) main.postDelayed(hideUnlockPillRunnable, 2_500L)
    }

    private fun hideUnlockPill() {
        main.removeCallbacks(hideUnlockPillRunnable)
        if (::unlockPill.isInitialized) unlockPill.visibility = View.GONE
    }

    private fun touchExplorationEnabled(): Boolean = accessibilityManager?.isTouchExplorationEnabled == true

    // ------------------------------------------------------------------------------ UI

    private fun buildUi(): View {
        val root = FrameLayout(this).apply { setBackgroundColor(Color.BLACK) }
        val reducedMotion = !ValueAnimator.areAnimatorsEnabled()
        val touchExploration = touchExplorationEnabled()

        playerView = PlayerView(this).apply {
            // One loading indicator only: the orange ring below.
            setShowBuffering(PlayerView.SHOW_BUFFERING_NEVER)
            setKeepContentOnPlayerReset(true)
            // TalkBack users need the controls to stay until they leave them.
            controllerShowTimeoutMs = if (touchExploration) 0 else 3_500
            setControllerAnimationEnabled(!reducedMotion)
            setShowSubtitleButton(false)
            setShowPreviousButton(true)
            setShowNextButton(true)
            setFullscreenButtonClickListener { isFullscreen -> setFullscreen(isFullscreen) }
            // Zinc styling for Media3's own controls: ember timeline, Inter tabular numerals.
            val accent = ContextCompat.getColor(context, R.color.zinc_accent)
            findViewById<androidx.media3.ui.DefaultTimeBar>(androidx.media3.ui.R.id.exo_progress)?.apply {
                setPlayedColor(accent); setScrubberColor(accent); setBufferedColor(0x66FFFFFF); setUnplayedColor(0x33FFFFFF)
                addListener(object : androidx.media3.ui.TimeBar.OnScrubListener {
                    override fun onScrubStart(timeBar: androidx.media3.ui.TimeBar, position: Long) = previewAt(position)
                    override fun onScrubMove(timeBar: androidx.media3.ui.TimeBar, position: Long) = previewAt(position)
                    override fun onScrubStop(timeBar: androidx.media3.ui.TimeBar, position: Long, canceled: Boolean) = seekPreview.hide()
                })
            }
            listOf(androidx.media3.ui.R.id.exo_position, androidx.media3.ui.R.id.exo_duration).forEach { id ->
                findViewById<TextView>(id)?.apply { com.zinccast.app.ui.kit.Zui.style(this, com.zinccast.app.ui.kit.ZType.META); fontFeatureSettings = "tnum" }
            }
            findViewById<View>(androidx.media3.ui.R.id.exo_settings)?.visibility = View.GONE
            setControllerVisibilityListener(PlayerView.ControllerVisibilityListener { v ->
                controlsVisible = v == View.VISIBLE
                controlsShade?.visibility = v
                if (controlsVisible && ::gestureFrame.isInitialized) gestureFrame.cancelPending()
                val showTop = !locked && (controlsVisible || errorBox.visibility == View.VISIBLE)
                topBar.visibility = if (showTop) View.VISIBLE else View.GONE
                if (!controlsVisible) { panelMode = null; panel.visibility = View.GONE }
                main.removeCallbacks(preparePreviews)
                if (controlsVisible && !locked) prepareSoon()
                hideMedia3Buttons()
                updateControlStripVisibility()
                if (controlsVisible && !locked) root.post { updateControlStripPosition(root) }
            })
        }
        // Fill, Stretch, 16:9, 4:3 and the zoom scale the video surface beyond its frame, which has the
        // video's own shape. Clipping to that frame would leave the rest of the screen black.
        playerView.clipChildren = false
        prepareControlsShade()
        playerView.findViewById<View>(androidx.media3.ui.R.id.exo_content_frame)
            ?.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> applyVideoFrame() }
        gestureFrame = GestureFrame(this).apply { addView(playerView, FrameLayout.LayoutParams(MATCH, MATCH)) }
        root.addView(gestureFrame, FrameLayout.LayoutParams(MATCH, MATCH))

        bufferingRing = com.zinccast.app.ui.kit.Zui.spinner(this, 56).apply {
            visibility = View.GONE
            contentDescription = "Buffering"
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_YES
            ViewCompat.setAccessibilityLiveRegion(this, ViewCompat.ACCESSIBILITY_LIVE_REGION_POLITE)
        }
        root.addView(bufferingRing, FrameLayout.LayoutParams(dp(56), dp(56), Gravity.CENTER))
        seekFeedback = chip().apply {
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 18f)
            fontFeatureSettings = "tnum"
            visibility = View.GONE
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }
        root.addView(seekFeedback, FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        seekPreview.attachTo(root)

        // Top bar: back, title, chapters, cast. Brightness and volume are a swipe, or behind More.
        topBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM, intArrayOf(0xCC000000.toInt(), 0x00000000))
            setPadding(dp(8), dp(4), dp(8), dp(16))
        }
        topBar.addView(iconButton(R.drawable.ic_zinc_back, "Back") { finish() })
        titleView = TextView(this).apply {
            text = request?.title.orEmpty()
            com.zinccast.app.ui.kit.Zui.style(this, com.zinccast.app.ui.kit.ZType.BODY_STRONG)
            setTextColor(ContextCompat.getColor(context, R.color.zinc_on_media))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 17f)
            maxLines = 1
            ellipsize = android.text.TextUtils.TruncateAt.END
            setPadding(dp(4), 0, dp(4), 0)
            ViewCompat.setAccessibilityHeading(this, true)
        }
        topBar.addView(titleView, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        chaptersButton = iconButton(R.drawable.ic_zinc_list, "Chapters") { showChapters() }.apply { visibility = View.GONE }
        topBar.addView(chaptersButton)
        castButton = iconButton(R.drawable.ic_zinc_cast, "Cast to TV") { castToTv() }
        topBar.addView(castButton)
        root.addView(topBar, FrameLayout.LayoutParams(MATCH, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.TOP))

        // Status chip + notice + resume chip, under the top bar.
        val statusColumn = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER_HORIZONTAL }
        statusChip = chip().apply {
            ViewCompat.setAccessibilityLiveRegion(this, ViewCompat.ACCESSIBILITY_LIVE_REGION_POLITE)
            visibility = View.GONE
        }
        noticeView = chip().apply {
            ViewCompat.setAccessibilityLiveRegion(this, ViewCompat.ACCESSIBILITY_LIVE_REGION_POLITE)
            visibility = View.GONE
        }
        resumeChip = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            visibility = View.GONE
            background = com.zinccast.app.ui.kit.GlassDrawable(
                context,
                ContextCompat.getColor(context, R.color.zinc_media_scrim),
                18f,
                rim = false,
            )
            setPadding(dp(14), dp(2), dp(6), dp(2))
        }
        resumeText = TextView(this).apply {
            com.zinccast.app.ui.kit.Zui.style(this, com.zinccast.app.ui.kit.ZType.LABEL)
            setTextColor(ContextCompat.getColor(context, R.color.zinc_on_media))
            fontFeatureSettings = "tnum"
        }
        val startOverPill = TextView(this).apply {
            text = "Start over"
            contentDescription = "Start over from the beginning"
            com.zinccast.app.ui.kit.Zui.style(this, com.zinccast.app.ui.kit.ZType.LABEL)
            setTextColor(ContextCompat.getColor(context, R.color.zinc_text_primary))
            gravity = Gravity.CENTER
            minHeight = dp(48)
            minimumHeight = dp(48)
            background = android.graphics.drawable.InsetDrawable(
                com.zinccast.app.ui.kit.Zui.surface(context, R.color.zinc_surface_control, 18f),
                0, dp(4), 0, dp(4),
            )
            setPadding(dp(12), 0, dp(12), 0)
            com.zinccast.app.ui.kit.Zui.pressable(this, 18f)
            setOnClickListener {
                controller?.player?.seekTo(0L)
                hideResumeChip()
            }
        }
        resumeChip.addView(
            resumeText,
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                marginEnd = dp(10)
            },
        )
        resumeChip.addView(startOverPill)
        statusColumn.addView(statusChip)
        statusColumn.addView(noticeView, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(6) })
        statusColumn.addView(resumeChip, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(6) })
        root.addView(statusColumn, FrameLayout.LayoutParams(MATCH, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.TOP).apply { topMargin = dp(72) })

        // Brightness / volume panel: title, level and reset/mute on top; −, slider, + below,
        // so the slider keeps a usable width in portrait and with large text.
        panel = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            visibility = View.GONE
            background = com.zinccast.app.ui.kit.GlassDrawable(context, ContextCompat.getColor(context, R.color.zinc_glass_sheet), 20f)
            setPadding(dp(12), dp(8), dp(12), dp(8))
        }
        val panelTop = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        panelTitle = label(15f).apply { setPadding(dp(4), 0, dp(8), 0) }
        panelTop.addView(panelTitle)
        panelValue = label(15f).apply { setTextColor(ContextCompat.getColor(context, R.color.zinc_text_secondary)) }
        panelTop.addView(panelValue, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        panelAux = pill("Mute", accent = false) {
            when (panelMode) {
                PanelMode.BRIGHTNESS -> setBrightness(null)
                PanelMode.VOLUME -> setMuted(!muted)
                null -> {}
            }
        }
        panelTop.addView(panelAux)
        panel.addView(panelTop)
        val panelRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        panelRow.addView(iconButton(R.drawable.ic_zinc_minus, "Decrease") { stepPanel(false) })
        panelSlider = SeekBar(this).apply {
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(sb: SeekBar, progress: Int, fromUser: Boolean) {
                    if (!fromUser) return
                    when (panelMode) {
                        PanelMode.BRIGHTNESS -> setBrightness(progress / 100f)
                        PanelMode.VOLUME -> setVolumeLevel(progress)
                        null -> {}
                    }
                }
                override fun onStartTrackingTouch(sb: SeekBar) {}
                override fun onStopTrackingTouch(sb: SeekBar) {}
            })
            minimumHeight = dp(48)
        }
        panelRow.addView(panelSlider, LinearLayout.LayoutParams(0, dp(48), 1f))
        panelRow.addView(iconButton(R.drawable.ic_zinc_plus, "Increase") { stepPanel(true) })
        panel.addView(panelRow, LinearLayout.LayoutParams(MATCH, ViewGroup.LayoutParams.WRAP_CONTENT))
        root.addView(panel, FrameLayout.LayoutParams(MATCH, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.TOP).apply {
            topMargin = dp(64); leftMargin = dp(12); rightMargin = dp(12)
        })

        // HUD for gestures and channel changes.
        hud = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            visibility = View.GONE
            background = com.zinccast.app.ui.kit.GlassDrawable(context, ContextCompat.getColor(context, R.color.zinc_media_scrim), 16f, rim = false)
            setPadding(dp(20), dp(12), dp(20), dp(12))
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }
        hudText = label(16f).apply { gravity = Gravity.CENTER }
        hudBar = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply {
            max = 100
            progressTintList = android.content.res.ColorStateList.valueOf(ContextCompat.getColor(context, R.color.zinc_accent))
            progressBackgroundTintList = android.content.res.ColorStateList.valueOf(0x40FFFFFF)
        }
        hud.addView(hudText)
        hud.addView(hudBar, LinearLayout.LayoutParams(dp(160), dp(6)).apply { topMargin = dp(8) })
        // Above the centre controls, so it never covers play/pause.
        root.addView(hud, FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT,
            Gravity.TOP or Gravity.CENTER_HORIZONTAL).apply { topMargin = dp(150) })

        // Tier 2 control strip directly above Media3's time bar.
        controlStrip = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            visibility = if (controlsVisible) View.VISIBLE else View.GONE
        }
        val pillsRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        // Four things to reach for, each with its name; the rest is behind More.
        ccPill = stripButton(R.drawable.ic_zinc_subtitles, "Subtitles", "Subtitles") { showSubtitleSheet() }
        audioPill = stripButton(R.drawable.ic_zinc_music, "Audio", "Audio tracks") { showAudioSheet() }.apply { visibility = View.GONE }
        rotateButton = stripButton(R.drawable.ic_zinc_rotate, "Turn", "Rotate to landscape") { toggleOrientationLock() }
        updateRotateButton()
        // These three only while they change what is seen or heard.
        speedPill = stripButton(R.drawable.ic_zinc_clock, "1\u00D7", "Playback speed, 1 times") { showSpeedSheet() }.apply { visibility = View.GONE }
        abPill = stripButton(R.drawable.ic_zinc_refresh, "A\u2013B", "A-B repeat on. Tap to stop") {
            abLoop.clear(); updateAbPill(); updateAbTicker(); showHud("A-B repeat off", -1)
        }.apply { visibility = View.GONE }
        muteButton = stripButton(R.drawable.ic_zinc_mute, "Muted", "Unmute") { setMuted(false) }.apply { visibility = View.GONE }
        updateMuteButton()
        updateSpeedPill(playbackSpeed)
        val more = stripButton(R.drawable.ic_zinc_more, "More", "More options") { showMoreSheet() }
        listOf(ccPill, audioPill, speedPill, abPill, muteButton, rotateButton, more).forEach {
            controlStrip.addView(it, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        }
        root.addView(
            controlStrip,
            FrameLayout.LayoutParams(MATCH, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM).apply {
                bottomMargin = dp(112)
                leftMargin = dp(12)
                rightMargin = dp(12)
            },
        )

        unlockPill = TextView(this).apply {
            text = "Unlock"
            contentDescription = "Unlock screen"
            com.zinccast.app.ui.kit.Zui.style(this, com.zinccast.app.ui.kit.ZType.LABEL)
            setTextColor(ContextCompat.getColor(context, R.color.zinc_on_media))
            gravity = Gravity.CENTER
            minHeight = dp(48)
            minimumHeight = dp(48)
            setPadding(dp(20), 0, dp(20), 0)
            // B3-F1: a dark scrim keeps "Unlock" readable over bright video.
            background = com.zinccast.app.ui.kit.GlassDrawable(
                context,
                ContextCompat.getColor(context, R.color.zinc_media_scrim),
                24f,
                rim = true,
            )
            com.zinccast.app.ui.kit.Zui.pressable(this, 24f)
            visibility = View.GONE
            setOnClickListener { setLocked(false, showControls = true) }
        }
        root.addView(
            unlockPill,
            FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                dp(48),
                Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL,
            ).apply {
                bottomMargin = dp(24) + bottomInsetPx
            },
        )

        // Error box: full-screen scrim (the video controls are switched off while it shows),
        // message, then the actions stacked so none is cut off at any width or text size.
        errorBox = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            visibility = View.GONE
            setBackgroundColor(0xE6000000.toInt())
            setPadding(dp(24), dp(96), dp(24), dp(24))
            isClickable = true // swallow taps meant for the hidden controls
        }
        errorText = label(17f).apply { gravity = Gravity.CENTER; maxWidth = dp(520) }
        errorBox.addView(errorText, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        fun stacked(v: View) = v.also {
            it.layoutParams = LinearLayout.LayoutParams(dp(260), ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(12) }
        }
        errorBox.addView(stacked(pill("Try again", accent = true) {
            when (queueError) {
                QueueError.LOAD_FAILED -> {
                    queueStore()?.load()
                    openCurrent()
                }
                QueueError.EMPTY -> openCurrent()
                QueueError.NONE -> controller?.retry()
            }
        }).also {
            (it.layoutParams as LinearLayout.LayoutParams).topMargin = dp(24)
        })
        errorChooseFile = pill("Choose the file again", accent = false) {
            beforeInternalLaunch()
            relocatePicker.launch(arrayOf("video/*"))
        }.apply {
            visibility = View.GONE
        }
        errorBox.addView(stacked(errorChooseFile))
        errorNext = pill("Next channel", accent = false) {
            if (queueKind != null) skipQueue(true) else switchChannel(true)
        }
        errorBox.addView(stacked(errorNext))
        errorBox.addView(stacked(pill("Open in another app", accent = false) { openElsewhere() }))
        root.addView(errorBox, FrameLayout.LayoutParams(MATCH, MATCH))
        // The top bar (Back, title, more) stays usable above the scrim.
        topBar.bringToFront()

        // Keep overlays clear of the status bar and display cutout, even while bars are hidden.
        ViewCompat.setOnApplyWindowInsetsListener(root) { _, insets ->
            val bars = insets.getInsetsIgnoringVisibility(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout())
            val sysGestures = insets.getInsets(WindowInsetsCompat.Type.systemGestures())
            topInsetPx = bars.top
            leftInsetPx = bars.left
            rightInsetPx = bars.right
            bottomInsetPx = bars.bottom
            gestureLeftInsetPx = sysGestures.left
            gestureRightInsetPx = sysGestures.right
            topBar.updatePadding(left = dp(8) + bars.left, top = dp(4) + bars.top, right = dp(8) + bars.right)
            (panel.layoutParams as FrameLayout.LayoutParams).apply { topMargin = dp(64) + bars.top; leftMargin = dp(12) + bars.left; rightMargin = dp(12) + bars.right }
            (statusColumn.layoutParams as FrameLayout.LayoutParams).topMargin = dp(72) + bars.top
            (unlockPill.layoutParams as FrameLayout.LayoutParams).bottomMargin = dp(24) + bars.bottom
            // Media3's own controls share the boundaries of the overlays above.
            playerView.findViewById<View>(androidx.media3.ui.R.id.exo_controller)?.setPadding(bars.left, 0, bars.right, bars.bottom)
            // Play and pause stay in the middle of the picture, which has the whole screen.
            playerView.findViewById<View>(androidx.media3.ui.R.id.exo_center_controls)?.apply {
                translationX = (bars.right - bars.left) / 2f
                translationY = bars.bottom / 2f
            }
            panel.requestLayout(); statusColumn.requestLayout(); unlockPill.requestLayout()
            updateControlStripPosition(root)
            insets
        }
        root.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ ->
            updateControlStripPosition(root)
        }
        return root
    }

    /** The one shade behind the controls (Media3's own view; Media3 still fades it). */
    private var controlsShade: View? = null

    /**
     * Media3 shades the whole picture behind its controls and its bottom row once more, which shows as a
     * black strip along the bottom edge. The row's own shade goes. The shade for the whole picture moves
     * behind the controls' container, so it reaches every edge while the container keeps clear of bars.
     */
    /** The picture above the finger while the time bar is dragged, or a finger is drawn across the video. */
    private val seekPreview by lazy {
        SeekPreview(this, lifecycleScope) { request?.takeUnless { controller?.state?.value?.isLive == true } }
    }

    private var readyRequest: PlaybackRequest? = null
    private var readyAt = 0L

    /** The controls are looked at, so the time bar may be dragged next. */
    private val preparePreviews: Runnable = Runnable {
        val p = controller?.player ?: return@Runnable
        if (!controlsVisible || request == null) return@Runnable
        // The controls are there from the first moment, the video a little later.
        if (p.playbackState == Player.STATE_BUFFERING) prepareSoon()
        if (p.playbackState != Player.STATE_READY) return@Runnable
        // Not in the first seconds of a video: its own start needs the decoders, and nobody drags yet.
        val now = SystemClock.elapsedRealtime()
        if (readyRequest !== request) { readyRequest = request; readyAt = now }
        if (now - readyAt < CALM_AFTER_START_MS) { prepareSoon(); return@Runnable }
        // A second 4K decoder beside the one that plays is too much for many phones.
        if (!p.isPlaying || maxOf(p.videoSize.width, p.videoSize.height) <= 1_920) seekPreview.prepare()
    }

    private fun prepareSoon() {
        main.removeCallbacks(preparePreviews)
        main.postDelayed(preparePreviews, 700)
    }

    private fun previewAt(positionMs: Long) {
        val duration = controller?.player?.duration?.takeIf { it > 0 } ?: return
        val bar = playerView.findViewById<View>(androidx.media3.ui.R.id.exo_progress) ?: return
        val above = controlStrip.takeIf { it.isShown && stripInRow != true } ?: bar
        seekPreview.show(positionMs, bar, positionMs.toFloat() / duration, above)
    }

    private fun prepareControlsShade() {
        playerView.findViewById<View>(androidx.media3.ui.R.id.exo_bottom_bar)?.background = null
        val container = playerView.findViewById<ViewGroup>(androidx.media3.ui.R.id.exo_controller) ?: return
        val shade = container.findViewById<View>(androidx.media3.ui.R.id.exo_controls_background) ?: return
        val owner = shade.parent as? ViewGroup ?: return
        owner.removeView(shade)
        playerView.addView(shade, playerView.indexOfChild(container), FrameLayout.LayoutParams(MATCH, MATCH))
        shade.visibility = container.visibility
        controlsShade = shade
    }

    /** The strip's buttons stand beside the time, not above the time bar; null before the first layout. */
    private var stripInRow: Boolean? = null

    /** Beside the time: the icon in front of its name, each as wide as it needs. Else icon over name, sharing the width. */
    private fun arrangeStrip(inRow: Boolean) = controlStrip.children.forEach { v ->
        val b = v as TextView
        val icon = b.compoundDrawablesRelative.let { it[0] ?: it[1] }
        b.setCompoundDrawablesRelative(icon.takeIf { inRow }, icon.takeUnless { inRow }, null, null)
        b.compoundDrawablePadding = dp(if (inRow) 6 else 4)
        b.minHeight = dp(if (inRow) 48 else 56)
        b.setPadding(dp(if (inRow) 12 else 2), dp(if (inRow) 0 else 6), dp(if (inRow) 12 else 2), dp(if (inRow) 0 else 6))
        b.layoutParams = if (inRow) LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT)
            else LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
    }

    private fun updateControlStripPosition(root: View) {
        if (!::controlStrip.isInitialized) return
        val lp = controlStrip.layoutParams as FrameLayout.LayoutParams
        val row = playerView.findViewById<View>(androidx.media3.ui.R.id.exo_bottom_bar)
        // A phone on its side has little height: there the buttons stand in the row of the time, if they fit.
        val used = controlStrip.children.count { it.visibility == View.VISIBLE }
        val inRow = row != null && row.height > 0 && root.width > root.height && root.height < dp(500) &&
            root.width - leftInsetPx - rightInsetPx >= dp(150 + 64 + 104 * used)
        if (inRow != stripInRow) { stripInRow = inRow; controlStrip.post { arrangeStrip(stripInRow == true) } }
        if (inRow) {
            val rootLoc = IntArray(2); val rowLoc = IntArray(2)
            root.getLocationInWindow(rootLoc); row!!.getLocationInWindow(rowLoc)
            val bottom = (root.height - (rowLoc[1] - rootLoc[1]) - row.height / 2 - dp(24)).coerceAtLeast(0)
            val right = dp(64) + rightInsetPx
            if (lp.width != ViewGroup.LayoutParams.WRAP_CONTENT || lp.bottomMargin != bottom || lp.rightMargin != right) {
                lp.width = ViewGroup.LayoutParams.WRAP_CONTENT; lp.gravity = Gravity.BOTTOM or Gravity.RIGHT
                lp.bottomMargin = bottom; lp.leftMargin = 0; lp.rightMargin = right
                controlStrip.post { controlStrip.layoutParams = lp }
            }
            return
        }
        val progress = playerView.findViewById<View>(androidx.media3.ui.R.id.exo_progress)
        val bottomMargin = if (progress != null && progress.isShown && progress.height > 0 && root.height > 0) {
            val rootLoc = IntArray(2)
            val progLoc = IntArray(2)
            root.getLocationInWindow(rootLoc)
            progress.getLocationInWindow(progLoc)
            val progressTopInRoot = progLoc[1] - rootLoc[1]
            (root.height - progressTopInRoot + dp(4)).coerceAtLeast(dp(4))
        } else {
            dp(112) + bottomInsetPx
        }
        val left = dp(12) + leftInsetPx
        val right = dp(12) + rightInsetPx
        if (lp.width != MATCH || lp.bottomMargin != bottomMargin || lp.leftMargin != left || lp.rightMargin != right) {
            lp.width = MATCH; lp.gravity = Gravity.BOTTOM
            lp.bottomMargin = bottomMargin
            lp.leftMargin = left
            lp.rightMargin = right
            controlStrip.post { controlStrip.layoutParams = lp }
        }
    }

    private fun stripButton(icon: Int, label: String, desc: String, onClick: () -> Unit) = TextView(this).apply {
        text = label
        contentDescription = desc
        com.zinccast.app.ui.kit.Zui.style(this, com.zinccast.app.ui.kit.ZType.META)
        letterSpacing = 0f // closer letters would cost the last one its edge
        gravity = Gravity.CENTER
        maxLines = 1
        minHeight = dp(56)
        compoundDrawablePadding = dp(4)
        setPadding(dp(2), dp(6), dp(2), dp(6))
        setCompoundDrawablesRelativeWithIntrinsicBounds(0, icon, 0, 0)
        inkStrip(this, on = false)
        com.zinccast.app.ui.kit.Zui.pressable(this, 16f)
        setOnClickListener { onClick() }
    }

    private fun inkStrip(b: TextView, on: Boolean) {
        val color = ContextCompat.getColor(this, if (on) R.color.zinc_brand_ember else R.color.zinc_on_media)
        b.setTextColor(color)
        b.compoundDrawableTintList = android.content.res.ColorStateList.valueOf(color)
    }

    private fun formatSpeedNumber(speed: Float): String {
        val roundedInt = speed.roundToInt()
        if (abs(speed - roundedInt) < 0.01f) return roundedInt.toString()
        val tenths = (speed * 10f).roundToInt()
        if (abs(speed - tenths / 10f) < 0.01f) return String.format(Locale.US, "%.1f", speed)
        return String.format(Locale.US, "%.2f", speed)
    }

    private fun updateSpeedPill(speed: Float) {
        if (!::speedPill.isInitialized) return
        val num = formatSpeedNumber(speed)
        speedPill.text = "$num\u00D7"
        speedPill.contentDescription = "Playback speed, $num times"
        updateAudioButton()
    }

    private fun <T : android.app.Dialog> T.tracked(): T {
        dismissSheet()
        openSheet = this
        setOnDismissListener { if (openSheet === this) openSheet = null }
        return this
    }

    private fun dismissSheet() {
        (openSheet as? ResumeSheet)?.let { openSheet = null; it.withdraw(); return }
        openSheet?.let { if (it.isShowing) it.dismiss() }
        openSheet = null
    }

    private fun showSpeedSheet() {
        val c = controller ?: return
        SpeedSheet(this, c.player.playbackParameters.speed) { speed ->
            if (controller !== c) return@SpeedSheet playbackSpeed
            c.player.setPlaybackSpeed(SpeedSteps.clamp(speed))
            // Media3 may correct an unsupported speed: show what is actually in effect.
            playbackSpeed = c.player.playbackParameters.speed
            updateSpeedPill(playbackSpeed)
            playbackSpeed
        }.tracked().show()
    }

    private fun showAudioSheet() {
        val c = controller ?: return
        AudioSheet(this, TrackOptions.audio(c.player.currentTracks)) { opt ->
            if (controller !== c) return@AudioSheet
            if (c.selectTrack(C.TRACK_TYPE_AUDIO, opt.groupIndex, opt.trackIndex)) {
                opt.language?.let { memory.notePreferredAudioLanguage(it) }
                saveMemory()
            }
        }.tracked().show()
    }

    private fun showSubtitleSheet() {
        val c = controller ?: return
        val key = currentKey ?: return
        lifecycleScope.launch {
            val imported = withContext(Dispatchers.IO) { subtitleLib.list(key) }
            if (!isActive || controller !== c || currentKey != key || isFinishing || isDestroyed) return@launch
            val allText = TrackOptions.text(c.player.currentTracks)
            val embedded = allText.filter { it.importedId == null }
            val byImportedId = allText.mapNotNull { opt -> opt.importedId?.let { it to opt } }.toMap()
            val pairedImported = imported.map { sub -> sub to byImportedId[sub.id] }
            val canImport = !c.state.value.isLive && !c.player.isCurrentMediaItemLive && request != null
            SubtitleSheet(
                context = this@PlayerActivity,
                embedded = embedded,
                imported = pairedImported,
                textOff = c.isTextDisabled(),
                offsetMs = c.subtitleOffset.ms,
                canImport = canImport,
                onOff = {
                    if (controller !== c) return@SubtitleSheet
                    c.disableText()
                    memory.preferredTextLanguage = null
                    saveMemory()
                },
                onSelect = { opt ->
                    if (controller !== c) return@SubtitleSheet
                    if (c.selectTrack(C.TRACK_TYPE_TEXT, opt.groupIndex, opt.trackIndex)) {
                        opt.language?.let { memory.preferredTextLanguage = it }
                        saveMemory()
                    }
                },
                onRemoveImported = { sub ->
                    removeImportedSubtitle(key, sub.id)
                },
                onImport = {
                    pendingImportKey = key
                    beforeInternalLaunch()
                    subtitlePicker.launch(
                        arrayOf(
                            "application/x-subrip",
                            "text/*",
                            "application/ttml+xml",
                            "application/xml",
                            "application/octet-stream",
                        ),
                    )
                },
                onOffset = { delta ->
                    if (controller !== c) return@SubtitleSheet 0L
                    if (delta == Long.MIN_VALUE) c.subtitleOffset.ms = 0L else c.subtitleOffset.ms += delta
                    saveMemory()
                    c.subtitleOffset.ms
                },
                onStyle = { showSubtitleStyleSheet() },
                onSearchOnline = { searchSubtitles(key) },
                onFindSidecar = if (canImport && isPhoneFile(request?.url)) {
                    { findSidecarSubtitles(key) }
                } else {
                    null
                },
            ).tracked().show()
        }
    }

    /** Worker thread only: lists side-loaded subtitles for [key] as [SideSubtitle] entries. */
    private fun loadSideSubtitles(key: String): List<SideSubtitle> =
        subtitleLib.list(key).map {
            SideSubtitle(
                id = it.id,
                fileUri = Uri.fromFile(subtitleLib.fileOf(key, it)).toString(),
                mime = it.format.mime,
                language = it.language,
                label = it.label,
            )
        }

    private fun removeImportedSubtitle(key: String, id: String) {
        lifecycleScope.launch {
            val remaining = withContext(Dispatchers.IO) {
                subtitleLib.remove(key, id)
                loadSideSubtitles(key)
            }
            openJob?.join()
            val c = controller ?: return@launch
            if (!isActive || currentKey != key) return@launch
            if (c.request?.url?.let { PlaybackKeys.of(it) } != key) return@launch
            // Re-preparing clears track overrides: carry the current audio and subtitle choice over.
            pendingAudioLanguage = c.player.audioFormat?.language
            pendingSubtitle = currentSubtitleChoice()?.takeUnless { it is SubtitleChoice.Imported && it.id == id }
            c.reopenWithSubtitles(remaining)
            request = c.request ?: request
            lastTracksSession = c.state.value.session
            lastTracksVersion = c.state.value.tracksVersion
        }
    }

    private fun searchSubtitles(key: String) {
        val phone = resources.configuration.locales.let { all -> (0 until all.size()).map { all[it].toLanguageTag() } }
        val languages = (listOfNotNull(memory.preferredTextLanguage) + phone).filter { OpenSubtitles.code(it) != null }
            .distinctBy { OpenSubtitles.code(it) }.take(3)
        val version = runCatching { packageManager.getPackageInfo(packageName, 0).versionName }.getOrNull() ?: "1"
        SubtitleSearchSheet(this, request?.title.orEmpty(), OpenSubtitles(version), zinc.prefs, languages) { file, found ->
            addSubtitle(key) { subtitleLib.add(file.data, found.name, found.language, key, System.currentTimeMillis()) }
            if (file.remaining != null && file.remaining <= 3) showHud("${file.remaining} more downloads today", -1)
        }.tracked().show()
    }

    private fun importSubtitle(key: String, uri: Uri) =
        addSubtitle(key) { subtitleLib.import(contentResolver, uri, key, System.currentTimeMillis()) }

    /** Files a subtitle file with [add] (worker thread) and shows it on the video that plays. */
    private fun addSubtitle(key: String, add: () -> SubtitleLibrary.ImportOutcome) {
        lifecycleScope.launch {
            val outcome = withContext(Dispatchers.IO) { add() }
            if (!isActive || currentKey != key) return@launch
            when (outcome) {
                is SubtitleLibrary.ImportOutcome.Added -> {
                    openJob?.join()
                    val c = controller ?: return@launch
                    if (!isActive || currentKey != key) return@launch
                    if (!isActive || controller !== c || currentKey != key) return@launch
                    if (c.request?.url?.let { PlaybackKeys.of(it) } != key) return@launch
                    val allSubs = withContext(Dispatchers.IO) { loadSideSubtitles(key) }
                    if (!isActive || controller !== c || currentKey != key) return@launch
                    pendingSubtitle = SubtitleChoice.Imported(outcome.sub.id)
                    pendingAudioLanguage = c.player.audioFormat?.language
                    c.reopenWithSubtitles(allSubs)
                    request = c.request ?: request
                    lastTracksSession = c.state.value.session
                    lastTracksVersion = c.state.value.tracksVersion
                    showHud("Subtitles added", -1)
                }
                is SubtitleLibrary.ImportOutcome.Rejected -> {
                    if (isFinishing || isDestroyed) return@launch
                    AlertDialog.Builder(this@PlayerActivity)
                        .setMessage(outcome.reason.message)
                        .setPositiveButton("OK", null)
                        .show()
                }
            }
        }
    }

    private fun showMoreSheet() {
        val p = controller?.player
        val seekable = p != null && p.isCurrentMediaItemSeekable && !p.isCurrentMediaItemLive
        val abMeta = when {
            abLoop.active -> "${formatTime(abLoop.a ?: 0L)}\u2013${formatTime(abLoop.b ?: 0L)} \u00B7 tap to stop"
            abLoop.a != null -> "A at ${formatTime(abLoop.a ?: 0L)} \u00B7 tap to set B"
            else -> "Tap at A, then at B"
        }
        val items = buildList {
            if (seekable) add(MoreItem(R.drawable.ic_zinc_fwd10, "Playback speed", "${formatSpeedNumber(playbackSpeed)}\u00D7") { showSpeedSheet() })
            add(MoreItem(R.drawable.ic_zinc_videos, "Picture size", VideoFrameMath.label(aspectMode, zoom)) { showAspectSheet() })
            add(MoreItem(R.drawable.ic_zinc_brightness, "Brightness", "Or swipe up and down on the left") { togglePanel(PanelMode.BRIGHTNESS) })
            add(MoreItem(R.drawable.ic_zinc_volume, "Volume", "Or swipe up and down on the right") { togglePanel(PanelMode.VOLUME) })
            add(MoreItem(R.drawable.ic_zinc_lock, "Lock the screen", "So that no touch counts") { setLocked(true) })
            add(MoreItem(R.drawable.ic_zinc_clock, "Sleep timer", sleepTimer.status(SystemClock.elapsedRealtime())) { showSleepSheet() })
            if (seekable) add(MoreItem(R.drawable.ic_zinc_refresh, "A-B repeat", abMeta) { markAb() })
            add(MoreItem(R.drawable.ic_zinc_fwd10, "Double-tap seek interval",
                PlayerGestures.SeekInterval.label(settings.doubleTapSeekSeconds)) { showSeekIntervalSheet() })
            if (pipSupported()) {
                add(MoreItem(R.drawable.ic_zinc_tv, "Picture-in-picture on Home", if (settings.pipOnHome) "On" else "Off") {
                    settings.pipOnHome = !settings.pipOnHome
                    updatePipParams()
                    showHud(if (settings.pipOnHome) "Picture-in-picture on" else "Picture-in-picture off", -1)
                })
            }
            add(MoreItem(R.drawable.ic_zinc_music, "Background sound", if (settings.backgroundAudio) "On \u00B7 keeps playing with the screen off" else "Off") {
                settings.backgroundAudio = !settings.backgroundAudio
                showHud(if (settings.backgroundAudio) "Background sound on" else "Background sound off", -1)
            })
            if (p?.videoFormat?.sampleMimeType != null) {
                add(MoreItem(R.drawable.ic_zinc_gear, "Video decoder", decoderMeta()) { showDecoderSheet() })
            }
            add(MoreItem(R.drawable.ic_zinc_info, "Media info") { showMediaInfo() })
            add(MoreItem(R.drawable.ic_zinc_share, "Open in another app") { openElsewhere() })
        }
        PlayerMoreSheet(this, items).tracked().show()
    }

    private fun showSeekIntervalSheet() {
        SeekIntervalSheet(this, settings.doubleTapSeekSeconds) {
            settings.doubleTapSeekSeconds = it
            showHud("Double-tap skips ${PlayerGestures.SeekInterval.label(it)}", -1)
        }.tracked().show()
    }

    private fun showMediaInfo() {
        val c = controller ?: return
        val snap = c.mediaInfo()
        lifecycleScope.launch {
            val hw = PlaybackController.isHardwareDecoder(snap.videoDecoder)
            if (!isActive || isFinishing || isDestroyed) return@launch
            val rows = TrackOptions.mediaInfoRows(
                snap.video,
                snap.audio,
                snap.containerMime,
                snap.videoDecoder,
                snap.audioDecoder,
                hw,
            ) + listOfNotNull(
                snap.slowSource?.let { "Slow source" to it },
                c.request?.takeIf { StreamHttpDataSource.isPlain(it.url) }?.let { "Connection" to "Not encrypted (http)" },
            )
            if (controller !== c) return@launch
            MediaInfoSheet(this@PlayerActivity, rows).tracked().show()
        }
    }

    private fun stepPanel(up: Boolean) {
        when (panelMode) {
            PanelMode.BRIGHTNESS -> setBrightness(Levels.stepBrightness(currentBrightness(), up))
            PanelMode.VOLUME -> setVolumeLevel(volumeLevel() + if (up) 1 else -1)
            null -> {}
        }
    }

    private fun showChapters() {
        val list = chapters(); if (list.isEmpty()) return
        val names = list.mapIndexed { i, c -> "${formatTime(c.startUs / 1000)}  ${chapterLabel(i, c)}" }.toTypedArray()
        AlertDialog.Builder(this).setTitle("Chapters")
            .setItems(names) { _, i -> controller?.player?.seekTo(list[i].startUs / 1000) }
            .setNegativeButton("Close", null).show()
    }

    private fun formatTime(ms: Long): String {
        val s = ms / 1000
        return if (s >= 3600) "%d:%02d:%02d".format(s / 3600, s / 60 % 60, s % 60) else "%d:%02d".format(s / 60, s % 60)
    }

    private fun castToTv() {
        val r = request ?: return
        val p = controller?.player
        val pos = if (p != null && !p.isCurrentMediaItemLive) p.currentPosition else 0L
        p?.pause()
        saveMemory() // the cast reads the chosen subtitle file and its offset from there
        beforeInternalLaunch()
        val cast = Intent(this, MainActivity::class.java).setAction(ACTION_CAST)
            .putExtra(EXTRA_CAST_URL, r.url).putExtra(EXTRA_CAST_TITLE, r.title).putExtra(EXTRA_CAST_POSITION, pos)
            // A channel's request headers go with it: the phone's relay/proxy sends them for the TV.
            .putHeaders(StreamRequestHeaders.fromMap(r.headers))
            .putExtra(com.zinccast.app.core.CastIntents.EXTRA_NONCE, com.zinccast.app.core.CastIntents.nonce())
            .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        if (fromOtherApp) {
            // To the one main screen in Zinc Cast's own task, with the permission to read the file.
            cast.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            cast.passOn(r.url)
        }
        try {
            startActivity(cast)
        } catch (e: SecurityException) {
            // The other app took the permission back.
            Toast.makeText(this, "Zinc Cast no longer has access to this video.", Toast.LENGTH_LONG).show()
            return
        }
        finish()
    }

    /**
     * Gesture surface wrapping [PlayerView] using [PlayerGestures] for brightness/volume/seek drags,
     * double-tap seeking on both sides and center play/pause, and screen-lock touch consumption. A tap
     * on a control (button, time bar) always goes to that control.
     */
    private inner class GestureFrame(ctx: Context) : FrameLayout(ctx) {
        /** Two-finger pinch zooms the picture 100–200 % (Stage B, PR-14). */
        private var pinching = false
        private val scaleDetector = ScaleGestureDetector(ctx, object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
            override fun onScale(detector: ScaleGestureDetector): Boolean {
                setZoom(zoom * detector.scaleFactor, announce = true)
                return true
            }
        })

        override fun dispatchTouchEvent(ev: MotionEvent): Boolean {
            val pinchAllowed = !locked && !inPip && controller != null && errorBox.visibility != View.VISIBLE &&
                !touchExplorationEnabled()
            if (pinchAllowed && !pinching && ev.actionMasked == MotionEvent.ACTION_POINTER_DOWN && ev.pointerCount == 2 &&
                active == PlayerGestures.Drag.NONE
            ) {
                pinching = true
                cancelPending()
                tapCancelled = true
                // Children (Media3 controls) lose the gesture.
                val cancel = MotionEvent.obtain(ev).apply { action = MotionEvent.ACTION_CANCEL }
                super.dispatchTouchEvent(cancel)
                cancel.recycle()
            }
            if (pinching) {
                scaleDetector.onTouchEvent(ev)
                if (ev.actionMasked == MotionEvent.ACTION_UP || ev.actionMasked == MotionEvent.ACTION_CANCEL) {
                    pinching = false
                    active = PlayerGestures.Drag.NONE
                }
                return true
            }
            return super.dispatchTouchEvent(ev)
        }

        private val slop = ViewConfiguration.get(ctx).scaledTouchSlop
        private val tapTimeoutMs = ViewConfiguration.getLongPressTimeout().toLong()
        private val tapSeeker = PlayerGestures.TapSeeker()
        /** What the pending single tap does; decided when it happened, in case the controls time out meanwhile. */
        private var toggleShows = true
        private val toggleControlsRunnable = Runnable {
            if (locked || errorBox.visibility == View.VISIBLE || touchExplorationEnabled()) return@Runnable
            if (toggleShows) playerView.showController() else playerView.hideController()
        }

        private var downX = 0f
        private var downY = 0f
        private var downTimeMs = 0L
        private var downInArea = false
        /** This touch began on the picture, not on a control: a tap here is ours. */
        private var ownsTouch = false
        private var active = PlayerGestures.Drag.NONE
        private var tapMoved = false
        private var tapCancelled = false
        private var startBrightness = 0f
        private var startVolume = 0
        private var seekStartPosMs = 0L
        private var seekDurationMs = 0L

        private fun currentArea() = PlayerGestures.Area(
            width = width,
            height = height,
            top = dp(96) + topInsetPx,
            bottom = dp(140) + bottomInsetPx,
            edge = maxOf(dp(32), gestureLeftInsetPx, gestureRightInsetPx),
        )

        private fun seekAllowed(): Boolean {
            val p = controller?.player ?: return false
            return p.currentMediaItem != null && p.isCurrentMediaItemSeekable && !p.isCurrentMediaItemLive
        }

        /** A finger that rests on the picture: watch faster until it lifts. */
        private val holdRunnable = Runnable {
            if (locked || tapMoved || tapCancelled || active != PlayerGestures.Drag.NONE) return@Runnable
            val p = controller?.player ?: return@Runnable
            val fast = PlayerGestures.holdSpeed(p.playbackParameters.speed, !seekAllowed(), p.isPlaying) ?: return@Runnable
            heldSpeed = fast
            p.setPlaybackSpeed(fast)
            main.removeCallbacks(toggleControlsRunnable)
            parent?.requestDisallowInterceptTouchEvent(true)
            performHapticFeedback(android.view.HapticFeedbackConstants.LONG_PRESS)
            showHud("2\u00D7 speed", -1)
            main.removeCallbacks(hideHud) // as long as the finger rests
        }

        private fun endHold() {
            main.removeCallbacks(holdRunnable)
            if (heldSpeed == null) return
            heldSpeed = null
            controller?.player?.setPlaybackSpeed(playbackSpeed)
            hideHud.run()
        }

        fun cancelPending() {
            endHold()
            main.removeCallbacks(toggleControlsRunnable)
            tapSeeker.reset()
            active = PlayerGestures.Drag.NONE
        }

        private fun initDown(ev: MotionEvent, inArea: Boolean) {
            downX = ev.x
            downY = ev.y
            downTimeMs = ev.eventTime
            downInArea = inArea
            ownsTouch = !locked && ownsTouchAt(ev.x, ev.y, inArea)
            // This may be the second tap of two: don't flip the controls under the finger.
            if (ownsTouch) main.removeCallbacks(toggleControlsRunnable)
            active = PlayerGestures.Drag.NONE
            tapMoved = false
            tapCancelled = false
            endHold()
            if (ownsTouch && inArea) main.postDelayed(holdRunnable, tapTimeoutMs)
        }

        /** With the controls hidden the whole picture takes taps; with them shown, the part between the bars. */
        private fun ownsTouchAt(x: Float, y: Float, inArea: Boolean): Boolean = when {
            !controlsVisible -> y > topInsetPx && y < height - bottomInsetPx
            panelMode != null -> false
            else -> inArea && !controlAt(playerView, x, y)
        }

        /** True when a visible Media3 control lies under ([x], [y]), given in [parent]'s coordinates. */
        private fun controlAt(parent: ViewGroup, x: Float, y: Float): Boolean {
            for (i in parent.childCount - 1 downTo 0) {
                val v = parent.getChildAt(i)
                if (v.visibility != View.VISIBLE || v.alpha == 0f) continue
                val cx = x - v.x
                val cy = y - v.y
                if (cx < 0f || cy < 0f || cx >= v.width || cy >= v.height) continue
                val control = v.isClickable && v !is androidx.media3.ui.PlayerControlView
                if (control || v is androidx.media3.ui.TimeBar || (v is ViewGroup && controlAt(v, cx, cy))) return true
            }
            return false
        }

        private fun beginDrag(drag: PlayerGestures.Drag) {
            active = drag
            main.removeCallbacks(toggleControlsRunnable)
            tapSeeker.reset()
            when (drag) {
                PlayerGestures.Drag.BRIGHTNESS -> startBrightness = currentBrightness()
                PlayerGestures.Drag.VOLUME -> startVolume = volumeLevel()
                PlayerGestures.Drag.SEEK -> {
                    val p = controller?.player
                    seekStartPosMs = p?.currentPosition?.coerceAtLeast(0L) ?: 0L
                    seekDurationMs = p?.duration?.takeIf { it != C.TIME_UNSET && it > 0L } ?: -1L
                }
                PlayerGestures.Drag.NONE -> Unit
            }
        }

        private fun updateDrag(ev: MotionEvent) {
            when (active) {
                PlayerGestures.Drag.BRIGHTNESS -> {
                    val fraction = (downY - ev.y) / (height * 0.7f)
                    setBrightness(startBrightness + fraction)
                    val pct = Levels.percent(currentBrightness())
                    showHud("Brightness $pct%", pct)
                }
                PlayerGestures.Drag.VOLUME -> {
                    val fraction = (downY - ev.y) / (height * 0.7f)
                    val max = maxVolume()
                    setVolumeLevel(Levels.volumeAfterDrag(startVolume, max, fraction))
                    showVolumeHud()
                }
                PlayerGestures.Drag.SEEK -> {
                    val delta = PlayerGestures.seekDeltaMs(ev.x - downX, width, seekDurationMs)
                    val target = PlayerGestures.seekTarget(seekStartPosMs, delta, seekDurationMs)
                    val deltaStr = PlayerGestures.formatDelta(target - seekStartPosMs)
                    val text = if (seekDurationMs > 0L) {
                        "$deltaStr \u00B7 ${formatTime(target)}/${formatTime(seekDurationMs)}"
                    } else {
                        "$deltaStr \u00B7 ${formatTime(target)}"
                    }
                    showHud(text, -1)
                    previewAt(target)
                }
                PlayerGestures.Drag.NONE -> Unit
            }
        }

        private fun finishDrag(ev: MotionEvent) {
            seekPreview.hide()
            if (active == PlayerGestures.Drag.SEEK) {
                val p = controller?.player
                if (p != null && seekAllowed()) {
                    val delta = PlayerGestures.seekDeltaMs(ev.x - downX, width, seekDurationMs)
                    val target = PlayerGestures.seekTarget(seekStartPosMs, delta, seekDurationMs)
                    p.seekTo(target)
                }
            }
        }

        private fun handleTap(downMs: Long, nowMs: Long) {
            main.removeCallbacks(toggleControlsRunnable)
            tapSeeker.stepMs = settings.doubleTapSeekSeconds * 1_000L
            when (val tap = tapSeeker.resolve(PlayerGestures.zoneOf(downX, width), nowMs, seekAllowed(), downMs)) {
                is PlayerGestures.Tap.Seek -> {
                    val p = controller?.player ?: return
                    val pos = p.currentPosition.coerceAtLeast(0L)
                    val dur = p.duration.takeIf { it != C.TIME_UNSET && it > 0L } ?: -1L
                    // Media3 shows its controls when a paused video buffers: not for a double-tap.
                    playerView.controllerAutoShow = false
                    p.seekTo(PlayerGestures.seekTarget(pos, tap.stepMs, dur))
                    main.removeCallbacks(endQuietSeek)
                    main.postDelayed(endQuietSeek, 250)
                    showSeekFeedback(tap.totalMs)
                }
                PlayerGestures.Tap.PlayPause -> {
                    val p = controller?.player ?: return
                    if (p.isPlaying || (p.playWhenReady && p.playbackState == Player.STATE_BUFFERING)) {
                        p.pause()
                        showHud("Paused", -1)
                    } else {
                        if (p.playbackState == Player.STATE_ENDED) p.seekTo(0L)
                        p.play()
                        showHud("Playing", -1)
                    }
                }
                PlayerGestures.Tap.ToggleControls -> {
                    toggleShows = !controlsVisible
                    main.postDelayed(toggleControlsRunnable, 300L)
                }
            }
        }

        override fun onInterceptTouchEvent(ev: MotionEvent): Boolean {
            if (errorBox.visibility == View.VISIBLE) {
                active = PlayerGestures.Drag.NONE
                return false
            }
            if (locked) {
                if (ev.actionMasked == MotionEvent.ACTION_DOWN) {
                    initDown(ev, inArea = false)
                }
                return true
            }
            if (touchExplorationEnabled() || controller == null) {
                active = PlayerGestures.Drag.NONE
                return false
            }
            return when (ev.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    val inArea = PlayerGestures.inGestureArea(ev.x, ev.y, currentArea())
                    initDown(ev, inArea = inArea)
                    // Controls hidden: every touch on the picture is ours (drags still start in the
                    // gesture area only).
                    // Controls shown: the same on the picture between the buttons.
                    ownsTouch
                }
                MotionEvent.ACTION_POINTER_DOWN -> {
                    tapCancelled = true
                    false
                }
                MotionEvent.ACTION_MOVE -> {
                    if (active == PlayerGestures.Drag.NONE && downInArea && !tapCancelled) {
                        val drag = PlayerGestures.classify(
                            dx = ev.x - downX,
                            dy = ev.y - downY,
                            downX = downX,
                            width = width,
                            slop = slop,
                            seekAllowed = seekAllowed(),
                        )
                        if (drag != PlayerGestures.Drag.NONE) {
                            beginDrag(drag)
                            parent?.requestDisallowInterceptTouchEvent(true)
                            return true
                        }
                    }
                    false
                }
                else -> false
            }
        }

        @SuppressLint("ClickableViewAccessibility")
        override fun onTouchEvent(ev: MotionEvent): Boolean {
            if (errorBox.visibility == View.VISIBLE) {
                endHold()
                active = PlayerGestures.Drag.NONE
                return false
            }
            if (locked) {
                when (ev.actionMasked) {
                    MotionEvent.ACTION_POINTER_DOWN -> tapCancelled = true
                    MotionEvent.ACTION_MOVE -> {
                        if (abs(ev.x - downX) >= slop || abs(ev.y - downY) >= slop) tapMoved = true
                    }
                    MotionEvent.ACTION_UP -> {
                        if (!tapMoved && !tapCancelled && (ev.eventTime - downTimeMs) <= tapTimeoutMs) {
                            showUnlockPill()
                        }
                    }
                }
                return true
            }
            if (touchExplorationEnabled() || controller == null) {
                active = PlayerGestures.Drag.NONE
                return false
            }
            if (heldSpeed != null) { // nothing else until the finger lifts
                if (ev.actionMasked == MotionEvent.ACTION_UP || ev.actionMasked == MotionEvent.ACTION_CANCEL) endHold()
                return true
            }
            when (ev.actionMasked) {
                MotionEvent.ACTION_DOWN -> return ownsTouch
                MotionEvent.ACTION_POINTER_DOWN -> {
                    if (active == PlayerGestures.Drag.NONE) tapCancelled = true
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = ev.x - downX
                    val dy = ev.y - downY
                    if (active == PlayerGestures.Drag.NONE) {
                        if (abs(dx) >= slop || abs(dy) >= slop) tapMoved = true
                        if (!downInArea) return ownsTouch
                        if (!tapCancelled) {
                            val drag = PlayerGestures.classify(
                                dx = dx,
                                dy = dy,
                                downX = downX,
                                width = width,
                                slop = slop,
                                seekAllowed = seekAllowed(),
                            )
                            if (drag != PlayerGestures.Drag.NONE) {
                                beginDrag(drag)
                                parent?.requestDisallowInterceptTouchEvent(true)
                                updateDrag(ev)
                            }
                        }
                    } else {
                        updateDrag(ev)
                    }
                }
                MotionEvent.ACTION_UP -> {
                    main.removeCallbacks(holdRunnable)
                    if (active != PlayerGestures.Drag.NONE) {
                        finishDrag(ev)
                    } else if (ownsTouch) {
                        if (!tapMoved && !tapCancelled && (ev.eventTime - downTimeMs) <= tapTimeoutMs) {
                            handleTap(ev.downTime, ev.eventTime)
                        }
                    }
                    active = PlayerGestures.Drag.NONE
                }
                MotionEvent.ACTION_CANCEL -> {
                    main.removeCallbacks(holdRunnable)
                    if (active == PlayerGestures.Drag.SEEK) seekPreview.hide()
                    active = PlayerGestures.Drag.NONE
                }
            }
            return active != PlayerGestures.Drag.NONE || ownsTouch
        }
    }

    private fun chip() = TextView(this).apply {
        com.zinccast.app.ui.kit.Zui.style(this, com.zinccast.app.ui.kit.ZType.LABEL)
        setTextColor(ContextCompat.getColor(context, R.color.zinc_on_media))
        gravity = Gravity.CENTER
        maxWidth = dp(520)
        setPadding(dp(14), dp(8), dp(14), dp(8))
        background = com.zinccast.app.ui.kit.GlassDrawable(context, ContextCompat.getColor(context, R.color.zinc_media_scrim), 18f, rim = false)
    }

    private fun label(sp: Float) = TextView(this).apply {
        com.zinccast.app.ui.kit.Zui.style(this, com.zinccast.app.ui.kit.ZType.BODY_STRONG)
        setTextColor(ContextCompat.getColor(context, R.color.zinc_on_media))
        setTextSize(TypedValue.COMPLEX_UNIT_SP, sp)
        fontFeatureSettings = "tnum"
    }

    /** 48 dp target with a Glass Clear disc (legible over any video frame). */
    private fun iconButton(icon: Int, label: String, onClick: () -> Unit) = ImageButton(this).apply {
        setImageResource(icon)
        setColorFilter(ContextCompat.getColor(context, R.color.zinc_on_media))
        background = android.graphics.drawable.InsetDrawable(
            com.zinccast.app.ui.kit.ZincGlass.background(context, com.zinccast.app.ui.kit.GlassMaterial.CLEAR, 20f, translucent = true), dp(4))
        contentDescription = label
        tooltipText = label
        val p = dp(12)
        setPadding(p, p, p, p)
        minimumWidth = dp(48); minimumHeight = dp(48)
        com.zinccast.app.ui.kit.Zui.pressable(this, 24f)
        setOnClickListener { onClick() }
        layoutParams = LinearLayout.LayoutParams(dp(48), dp(48)).apply { marginStart = dp(2); marginEnd = dp(2) }
    }

    private fun pill(label: String, accent: Boolean, onClick: () -> Unit) = TextView(this).apply {
        text = label
        com.zinccast.app.ui.kit.Zui.style(this, com.zinccast.app.ui.kit.ZType.LABEL)
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
        setTextColor(ContextCompat.getColor(context, if (accent) R.color.zinc_text_on_accent else R.color.zinc_text_primary))
        gravity = Gravity.CENTER
        minHeight = dp(48)
        setPadding(dp(20), 0, dp(20), 0)
        // White on the CTA flame (≈ 4.9:1); white on the ember accent was ≈ 2.6:1.
        background = if (accent) com.zinccast.app.ui.kit.Zui.cta(context, 24f) else GradientDrawable().apply {
            cornerRadius = dp(24).toFloat()
            setColor(ContextCompat.getColor(context, R.color.zinc_surface_control))
        }
        com.zinccast.app.ui.kit.Zui.pressable(this, 24f)
        setOnClickListener { onClick() }
        layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            marginStart = dp(6); marginEnd = dp(6)
        }
    }

    private fun openElsewhere() {
        val r = request ?: return
        controller?.player?.pause()
        beforeInternalLaunch()
        if (!PhonePlayback.play(this, r.url, r.title, r.mime)) {
            Toast.makeText(this, "No other video player on this phone can open this link.", Toast.LENGTH_LONG).show()
        }
    }

    // ------------------------------------------------------------------------------ Stage B

    /** The app is about to open one of its own screens (picker, chooser, cast): no PiP for that. */
    private fun beforeInternalLaunch() {
        internalLaunch = true
        updatePipParams()
    }

    // ---- background sound

    private fun shouldKeepPlayingInBackground(): Boolean {
        if (!settings.backgroundAudio || isChangingConfigurations || isFinishing || inPip) return false
        if (isInPictureInPictureMode) return false
        if (!::errorBox.isInitialized || errorBox.visibility == View.VISIBLE || queueError != QueueError.NONE) return false
        val p = controller?.player ?: return false
        return p.playWhenReady && p.playbackState != Player.STATE_ENDED && p.playbackState != Player.STATE_IDLE
    }

    /** Keeps the player for sound only; false if the system would not allow it (then onStop releases as before). */
    private fun startBackgroundPlayback(): Boolean {
        val c = controller ?: return false
        c.setVideoSuspended(true)
        c.player.setWakeMode(C.WAKE_MODE_NETWORK)
        if (!VideoBackground.start(this, backgroundHost)) {
            c.setVideoSuspended(false)
            c.player.setWakeMode(C.WAKE_MODE_NONE)
            return false
        }
        backgroundActive = true
        return true
    }

    /** The screen is back (or going away): picture on again, service off. */
    private fun endBackgroundPlayback() {
        if (!backgroundActive) return
        backgroundActive = false
        VideoBackground.stop(backgroundHost)
        controller?.let {
            it.setVideoSuspended(false)
            it.player.setWakeMode(C.WAKE_MODE_NONE)
        }
    }

    /** Stop from the notification/session, or the system refused the service. */
    private fun stopBackgroundPlayback(pause: Boolean) {
        if (!backgroundActive) return
        if (pause) controller?.player?.pause()
        endBackgroundPlayback()
        saveQueuePositionToStore()
        saveMemory()
        // Still stopped: give the player up exactly as onStop does without background sound.
        if (!lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) releaseController(save = true)
    }

    // ---- picture-in-picture

    private fun pipSupported(): Boolean =
        packageManager.hasSystemFeature(PackageManager.FEATURE_PICTURE_IN_PICTURE)

    private fun pipAllowed(): Boolean {
        if (!pipSupported() || !settings.pipOnHome || internalLaunch || isFinishing) return false
        if (!::errorBox.isInitialized || errorBox.visibility == View.VISIBLE || queueError != QueueError.NONE) return false
        val p = controller?.player ?: return false
        return p.isPlaying && p.videoSize.width > 0 && p.videoSize.height > 0
    }

    private fun buildPipParams(): PictureInPictureParams {
        val p = controller?.player
        val b = PictureInPictureParams.Builder()
        p?.videoSize?.let { vs ->
            PipPolicy.aspect(vs.width, vs.height, vs.pixelWidthHeightRatio)?.let { (n, d) -> b.setAspectRatio(Rational(n, d)) }
        }
        b.setActions(pipActions(p))
        surfaceRect()?.let { b.setSourceRectHint(it) }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            b.setAutoEnterEnabled(pipAllowed())
            b.setSeamlessResizeEnabled(true)
        }
        return b.build()
    }

    private fun pipActions(p: Player?): List<RemoteAction> {
        val playing = p != null && (p.isPlaying || (p.playWhenReady && p.playbackState == Player.STATE_BUFFERING))
        val list = mutableListOf(
            remoteAction(
                if (playing) R.drawable.ic_zinc_pause else R.drawable.ic_zinc_play,
                if (playing) "Pause" else "Play",
                PIP_TOGGLE,
            ),
        )
        if (p != null && p.isCurrentMediaItemSeekable && !p.isCurrentMediaItemLive) {
            list += remoteAction(R.drawable.ic_zinc_fwd10, "Forward 10 seconds", PIP_FORWARD)
        }
        return list
    }

    private fun remoteAction(icon: Int, title: String, code: Int) = RemoteAction(
        Icon.createWithResource(this, icon),
        title,
        title,
        PendingIntent.getBroadcast(
            this,
            code,
            // Explicit package + a receiver registered NOT_EXPORTED: only this app can send it.
            Intent(ACTION_PIP_CONTROL).setPackage(packageName).putExtra(EXTRA_PIP_CONTROL, code),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        ),
    )

    private fun surfaceRect(): Rect? {
        if (!::playerView.isInitialized) return null
        val v = playerView.videoSurfaceView ?: return null
        val r = Rect()
        return if (v.getGlobalVisibleRect(r) && !r.isEmpty) r else null
    }

    private fun updatePipParams() {
        if (!pipSupported() || !::playerView.isInitialized) return
        try {
            setPictureInPictureParams(buildPipParams())
        } catch (e: IllegalArgumentException) {
            Log.w(TAG_STAGE_B, "PiP params rejected: ${e.javaClass.simpleName}")
        } catch (e: IllegalStateException) {
            Log.w(TAG_STAGE_B, "PiP params rejected: ${e.javaClass.simpleName}")
        }
    }

    private fun enterPip() {
        if (!pipAllowed()) return
        try {
            enterPictureInPictureMode(buildPipParams())
        } catch (e: IllegalStateException) {
            // PiP switched off for this app in system settings.
            Log.w(TAG_STAGE_B, "PiP refused: ${e.javaClass.simpleName}")
        } catch (e: IllegalArgumentException) {
            Log.w(TAG_STAGE_B, "PiP refused: ${e.javaClass.simpleName}")
        }
    }

    override fun onUserLeaveHint() {
        super.onUserLeaveHint()
        // Android 12+ enters PiP by itself (setAutoEnterEnabled); older versions need the call.
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) enterPip()
    }

    override fun onPictureInPictureModeChanged(isInPictureInPictureMode: Boolean, newConfig: Configuration) {
        super.onPictureInPictureModeChanged(isInPictureInPictureMode, newConfig)
        inPip = isInPictureInPictureMode
        if (inPip) {
            dismissSheet()
            setPipOverlaysHidden(true)
            registerPipReceiver()
            applyVideoFrame()
            return
        }
        unregisterPipReceiver()
        if (lifecycle.currentState == Lifecycle.State.CREATED) {
            // The PiP window was closed (onStop already released the player): end this screen.
            finish()
            return
        }
        setPipOverlaysHidden(false)
        applyVideoFrame()
        applyFullscreen()
    }

    private fun setPipOverlaysHidden(hidden: Boolean) {
        if (!::playerView.isInitialized) return
        if (hidden) {
            playerView.useController = false
            playerView.hideController()
            panelMode = null
            listOf(topBar, hud, seekFeedback, panel, resumeChip, statusChip, noticeView, unlockPill).forEach { it.visibility = View.GONE }
            updateControlStripVisibility()
            return
        }
        val error = errorBox.visibility == View.VISIBLE || queueError != QueueError.NONE
        if (!locked && !error) {
            playerView.useController = true
            playerView.showController()
        }
        topBar.visibility = if (!locked && (controlsVisible || error)) View.VISIBLE else View.GONE
        controller?.state?.value?.let { render(it) }
        updateControlStripVisibility()
    }

    private fun registerPipReceiver() {
        if (pipReceiver != null) return
        val r = object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) {
                val p = controller?.player ?: return
                when (intent.getIntExtra(EXTRA_PIP_CONTROL, 0)) {
                    PIP_TOGGLE -> if (p.isPlaying) {
                        p.pause()
                    } else {
                        if (p.playbackState == Player.STATE_ENDED) p.seekTo(0L)
                        p.play()
                    }
                    PIP_FORWARD -> if (p.isCurrentMediaItemSeekable && !p.isCurrentMediaItemLive) {
                        p.seekTo(PipPolicy.forwardTarget(p.currentPosition, p.duration.takeIf { it != C.TIME_UNSET } ?: -1L))
                    }
                }
                updatePipParams()
            }
        }
        ContextCompat.registerReceiver(this, r, IntentFilter(ACTION_PIP_CONTROL), ContextCompat.RECEIVER_NOT_EXPORTED)
        pipReceiver = r
    }

    private fun unregisterPipReceiver() {
        pipReceiver?.let { runCatching { unregisterReceiver(it) } }
        pipReceiver = null
    }

    // ---- picture size and zoom

    /** Fit is Media3's own layout; every other mode and the zoom scale the video surface about its centre. */
    private fun applyVideoFrame() {
        if (!::playerView.isInitialized) return
        val surface = playerView.videoSurfaceView ?: return
        val frame = playerView.findViewById<View>(androidx.media3.ui.R.id.exo_content_frame) ?: return
        val s = if (inPip) {
            VideoFrameMath.Scale(1f, 1f)
        } else {
            VideoFrameMath.scale(aspectMode, frame.width, frame.height, playerView.width, playerView.height, zoom)
        }
        if (surface.scaleX != s.x) surface.scaleX = s.x
        if (surface.scaleY != s.y) surface.scaleY = s.y
    }

    private fun setZoom(z: Float, announce: Boolean): Float {
        val clamped = VideoFrameMath.clampZoom((z * 100f).roundToInt() / 100f)
        if (clamped != zoom) {
            zoom = clamped
            applyVideoFrame()
        }
        if (announce) showHud("Zoom ${(zoom * 100f).roundToInt()} %", -1)
        return zoom
    }

    private fun setAspect(mode: AspectMode) {
        aspectMode = mode
        applyVideoFrame()
        showHud(VideoFrameMath.label(aspectMode, zoom), -1)
    }

    private fun showAspectSheet() {
        AspectSheet(
            this,
            aspectMode,
            zoom,
            onMode = { setAspect(it) },
            onZoom = { delta -> if (delta.isNaN()) setZoom(1f, announce = false) else setZoom(zoom + delta, announce = false) },
        ).tracked().show()
    }

    // ---- A-B repeat

    private fun markAb() {
        val p = controller?.player ?: return
        if (!p.isCurrentMediaItemSeekable || p.isCurrentMediaItemLive) {
            showHud("A-B repeat needs a video you can seek in", -1)
            return
        }
        when (abLoop.mark(p.currentPosition)) {
            AbLoop.Mark.A_SET -> showHud("A at ${formatTime(abLoop.a ?: 0L)} · choose A-B repeat again at B", -1)
            AbLoop.Mark.LOOPING -> showHud("Repeating ${formatTime(abLoop.a ?: 0L)}–${formatTime(abLoop.b ?: 0L)}", -1)
            AbLoop.Mark.CLEARED -> showHud("A-B repeat off", -1)
            AbLoop.Mark.TOO_SHORT -> showHud("B must be at least 1 s after A", -1)
        }
        updateAbPill()
        updateAbTicker()
    }

    private fun updateAbPill() {
        if (!::abPill.isInitialized) return
        abPill.visibility = if (abLoop.active) View.VISIBLE else View.GONE
        if (abLoop.active) {
            abPill.contentDescription =
                "A-B repeat from ${formatTime(abLoop.a ?: 0L)} to ${formatTime(abLoop.b ?: 0L)}. Tap to stop"
        }
    }

    private fun updateAbTicker() {
        main.removeCallbacks(abTick)
        if (abLoop.active && controller?.player?.isPlaying == true) main.post(abTick)
    }

    // ---- sleep timer

    private fun showSleepSheet() {
        val now = SystemClock.elapsedRealtime()
        SleepTimerSheet(this, sleepTimer.choice, sleepTimer.status(now)) { setSleep(it) }.tracked().show()
    }

    private fun setSleep(choice: SleepTimer.Choice) {
        main.removeCallbacks(sleepRunnable)
        val now = SystemClock.elapsedRealtime()
        sleepTimer.set(choice, now)
        sleepTimer.remainingMs(now)?.let { main.postDelayed(sleepRunnable, it.coerceAtMost(SLEEP_TICK_MS)) }
        showHud(if (choice == SleepTimer.Choice.Off) "Sleep timer off" else "Sleep timer: ${sleepTimer.status(now)}", -1)
    }

    /** Re-checked against the elapsed-time clock in short steps, so device sleep can't stretch it. */
    private fun onSleepTick() {
        val now = SystemClock.elapsedRealtime()
        if (sleepTimer.expired(now)) {
            sleepTimer.cancel()
            controller?.player?.pause()
            saveMemory()
            showHud("Paused by the sleep timer", -1)
            return
        }
        sleepTimer.remainingMs(now)?.let { main.postDelayed(sleepRunnable, it.coerceIn(250L, SLEEP_TICK_MS)) }
    }

    // ---- subtitle style

    @OptIn(UnstableApi::class)
    private fun applySubtitleStyle() {
        if (!::playerView.isInitialized) return
        val sv = playerView.subtitleView ?: return
        if (!settings.hasSubtitleStyle) {
            sv.setApplyEmbeddedFontSizes(true)
            sv.setUserDefaultStyle()
            sv.setUserDefaultTextSize()
            return
        }
        val st = settings.subtitleStyle
        sv.setApplyEmbeddedFontSizes(false)
        sv.setStyle(
            CaptionStyleCompat(
                st.color.argb,
                st.background.argb,
                Color.TRANSPARENT,
                if (st.background.outline) CaptionStyleCompat.EDGE_TYPE_OUTLINE else CaptionStyleCompat.EDGE_TYPE_NONE,
                Color.BLACK,
                null,
            ),
        )
        sv.setFractionalTextSize(SubtitleView.DEFAULT_TEXT_SIZE_FRACTION * st.size.scale)
    }

    private fun showSubtitleStyleSheet() {
        SubtitleStyleSheet(this, settings.subtitleStyle) { style ->
            settings.subtitleStyle = style
            applySubtitleStyle()
        }.tracked().show()
    }

    // ---- manual decoder

    private fun decoderMeta(): String {
        val c = controller ?: return "Automatic"
        val mime = c.player.videoFormat?.sampleMimeType ?: return "Automatic"
        return c.preferredVideoDecoder(mime) ?: "Automatic"
    }

    private fun codecLabel(mime: String): String = when (mime) {
        androidx.media3.common.MimeTypes.VIDEO_H264 -> "H.264"
        androidx.media3.common.MimeTypes.VIDEO_H265 -> "HEVC"
        androidx.media3.common.MimeTypes.VIDEO_VP8 -> "VP8"
        androidx.media3.common.MimeTypes.VIDEO_VP9 -> "VP9"
        androidx.media3.common.MimeTypes.VIDEO_AV1 -> "AV1"
        androidx.media3.common.MimeTypes.VIDEO_MPEG2 -> "MPEG-2"
        else -> mime.substringAfter('/').uppercase(Locale.ROOT)
    }

    private fun showDecoderSheet() {
        val c = controller ?: return
        val mime = c.player.videoFormat?.sampleMimeType ?: return
        lifecycleScope.launch {
            val options = PlaybackController.installedVideoDecoders(mime)
            if (!isActive || controller !== c || isFinishing || isDestroyed) return@launch
            DecoderSheet(
                this@PlayerActivity,
                codecLabel(mime),
                options,
                c.preferredVideoDecoder(mime),
                c.stats?.videoDecoder,
            ) { name ->
                if (controller !== c || name == c.preferredVideoDecoder(mime)) return@DecoderSheet
                // Re-preparing clears track overrides: carry the audio and subtitle choice over.
                pendingAudioLanguage = c.player.audioFormat?.language
                pendingSubtitle = currentSubtitleChoice()
                c.preferVideoDecoder(mime, name)
                request = c.request ?: request
                lastTracksSession = c.state.value.session
                lastTracksVersion = c.state.value.tracksVersion
                showHud(if (name == null) "Decoder: automatic" else "Decoder: $name", -1)
            }.tracked().show()
        }
    }

    // ---- sidecar subtitles in a user-granted folder

    private data class SidecarFile(val name: String, val uri: Uri)

    private var pendingTreeKey: String? = null

    private val treePicker = registerForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        val key = pendingTreeKey
        pendingTreeKey = null
        if (uri == null || key == null) return@registerForActivityResult
        try {
            contentResolver.takePersistableUriPermission(uri, PlayerSettings.TREE_FLAGS)
        } catch (e: SecurityException) {
            showHud("Zinc Cast couldn't keep access to that folder", -1)
            return@registerForActivityResult
        }
        for (old in settings.addSidecarTree(uri)) {
            runCatching { contentResolver.releasePersistableUriPermission(old, PlayerSettings.TREE_FLAGS) }
        }
        if (currentKey == key) findSidecarSubtitles(key)
    }

    private fun isPhoneFile(url: String?): Boolean =
        url?.let { Uri.parse(it.trim()).scheme?.lowercase() } == "content"

    private fun pickSidecarFolder(key: String) {
        pendingTreeKey = key
        beforeInternalLaunch()
        treePicker.launch(null)
    }

    private fun findSidecarSubtitles(key: String) {
        val url = request?.url ?: return
        val trees = settings.sidecarTrees
        if (trees.isEmpty()) { pickSidecarFolder(key); return }
        lifecycleScope.launch {
            val found = withContext(Dispatchers.IO) {
                val videoName = displayNameOf(Uri.parse(url)) ?: return@withContext null
                trees.flatMap { listSidecars(it, videoName) }.distinctBy { it.name }.take(SidecarMatch.MAX_RESULTS)
            }
            if (!isActive || currentKey != key || isFinishing || isDestroyed) return@launch
            if (found == null) {
                showHud("Couldn't read this video's file name", -1)
                return@launch
            }
            SidecarSheet(
                this@PlayerActivity,
                found.map { it.name },
                onPick = { name -> found.firstOrNull { it.name == name }?.let { importSubtitle(key, it.uri) } },
                onOtherFolder = { pickSidecarFolder(key) },
            ).tracked().show()
        }
    }

    /** Worker thread. The video's own file name (never a path). */
    private fun displayNameOf(uri: Uri): String? = try {
        contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
            if (c.moveToFirst()) c.getString(0)?.takeIf { it.isNotBlank() } else null
        }
    } catch (_: Exception) {
        null
    }

    /**
     * Worker thread. Matching subtitle files directly inside a granted folder: only document IDs
     * of that tree are turned into URIs, so nothing outside the folder the user chose is read.
     */
    private fun listSidecars(tree: Uri, videoName: String): List<SidecarFile> = try {
        val children = DocumentsContract.buildChildDocumentsUriUsingTree(tree, DocumentsContract.getTreeDocumentId(tree))
        val files = ArrayList<Pair<String, String>>()
        contentResolver.query(
            children,
            arrayOf(
                DocumentsContract.Document.COLUMN_DOCUMENT_ID,
                DocumentsContract.Document.COLUMN_DISPLAY_NAME,
                DocumentsContract.Document.COLUMN_MIME_TYPE,
            ),
            null, null, null,
        )?.use { c ->
            while (c.moveToNext() && files.size < SidecarMatch.MAX_CHILDREN) {
                if (c.getString(2) == DocumentsContract.Document.MIME_TYPE_DIR) continue
                val id = c.getString(0) ?: continue
                val name = c.getString(1) ?: continue
                files += id to name
            }
        }
        SidecarMatch.match(videoName, files.map { it.second }).mapNotNull { n ->
            files.firstOrNull { it.second == n }?.let { SidecarFile(n, DocumentsContract.buildDocumentUriUsingTree(tree, it.first)) }
        }
    } catch (e: SecurityException) {
        // The grant was revoked (folder moved, app data cleared): forget the folder.
        settings.removeSidecarTree(tree)
        emptyList()
    } catch (e: Exception) {
        emptyList()
    }

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    companion object {
        private const val CALM_AFTER_START_MS = 3_000L
        private const val EXTRA_URL = "com.zinccast.app.player.URL"
        private const val EXTRA_TITLE = "com.zinccast.app.player.TITLE"
        private const val EXTRA_MIME = "com.zinccast.app.player.MIME"
        private const val EXTRA_QUEUE = "com.zinccast.app.player.QUEUE"
        private const val EXTRA_FROM_OTHER_APP = "com.zinccast.app.player.FROM_OTHER_APP"
        private const val MAX_TITLE = 200
        /** The player screens that exist, oldest first (main thread). Usually one; two while another app opens a video. */
        private val screens = LinkedHashSet<PlayerActivity>()
        private const val EXTRA_UA = "com.zinccast.app.player.HEADER_UA"
        private const val EXTRA_REFERER = "com.zinccast.app.player.HEADER_REFERER"
        private const val EXTRA_ORIGIN = "com.zinccast.app.player.HEADER_ORIGIN"

        /** Request headers carried by a player or cast intent, re-checked (ADR-0002). */
        fun headersOf(i: Intent): StreamRequestHeaders? = StreamRequestHeaders.of(
            i.getStringExtra(EXTRA_UA), i.getStringExtra(EXTRA_REFERER), i.getStringExtra(EXTRA_ORIGIN),
        )

        private fun Intent.putHeaders(h: StreamRequestHeaders?): Intent = this
            .putExtra(EXTRA_UA, h?.userAgent)
            .putExtra(EXTRA_REFERER, h?.referer)
            .putExtra(EXTRA_ORIGIN, h?.origin)
        const val EXTRA_QUEUE_KIND = "com.zinccast.app.player.QUEUE_KIND"
        const val ACTION_CAST = "com.zinccast.app.action.CAST_FROM_PLAYER"
        const val EXTRA_CAST_URL = "com.zinccast.app.cast.URL"
        const val EXTRA_CAST_TITLE = "com.zinccast.app.cast.TITLE"
        const val EXTRA_CAST_POSITION = "com.zinccast.app.cast.POSITION"
        private const val EXTRA_START_MS = "start_ms"
        /** So much is lost at most when the app is killed. */
        private const val SAVE_EVERY_MS = 5_000L
        private const val STATE_POSITION = "position"
        private const val STATE_RESUME_ENTRY = "resume_entry"
        private const val STATE_PLAY = "play"
        private const val STATE_BRIGHTNESS = "brightness"
        private const val STATE_MUTED = "muted"
        private const val STATE_FULLSCREEN = "fullscreen"
        private const val STATE_LOCKED = "locked"
        private const val STATE_ORIENTATION_LOCK = "orientation_lock"
        private const val STATE_VIDEO_PORTRAIT = "video_portrait"
        private const val STATE_SPEED = "speed"
        private const val STATE_SUB_OFFSET = "sub_offset"
        private const val STATE_IMPORT_KEY = "import_key"
        private const val STATE_ASPECT = "aspect_mode"
        private const val STATE_ZOOM = "zoom"
        private const val ACTION_PIP_CONTROL = "com.zinccast.app.player.PIP_CONTROL"
        private const val EXTRA_PIP_CONTROL = "control"
        private const val PIP_TOGGLE = 1
        private const val PIP_FORWARD = 2
        private const val SLEEP_TICK_MS = 30_000L
        private const val TAG_STAGE_B = "ZincPlayerB"
        private const val TAG = "PlayerActivity"
        private const val MATCH = ViewGroup.LayoutParams.MATCH_PARENT
        private val io = CoroutineScope(SupervisorJob() + Dispatchers.IO)

        fun canPlay(url: String) = PlayerLinks.canPlay(url)

        /** Channel list → queue of the channels the built-in player can open. */
        fun queueOf(list: List<LiveChannel>, chosen: LiveChannel): ChannelQueue? {
            val playable = list.filter { PlayerLinks.canPlay(it.streamUrl) }
            val i = playable.indexOfFirst { it.streamUrl == chosen.streamUrl && it.name == chosen.name }
            if (i < 0 || playable.size < 2) return null
            return ChannelQueue(playable.map { PlaybackRequest(it.streamUrl, it.name, null, it.requestHeaders?.toMap().orEmpty()) }, i)
        }

        fun start(
            context: Context,
            url: String,
            title: String?,
            mime: String?,
            queue: ChannelQueue? = null,
            headers: StreamRequestHeaders? = null,
            /** Goes on right there, without a question; null = as it is remembered. */
            startAtMs: Long? = null,
        ) {
            ChannelQueue.pending = queue
            context.startActivity(Intent(context, PlayerActivity::class.java)
                .putExtra(EXTRA_URL, url)
                .putExtra(EXTRA_TITLE, title)
                .putExtra(EXTRA_MIME, mime)
                .putExtra(EXTRA_QUEUE, queue != null)
                .putHeaders(headers)
                .apply { startAtMs?.let { putExtra(EXTRA_START_MS, it) } }
                .apply { if (url.startsWith("content://")) addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION) })
        }

        /**
         * Plays what another app opened, inside that app's task ([from] is there), so that Back returns
         * to it. The permission to read a file lasts as long as this screen.
         */
        fun startFromOtherApp(from: Activity, url: String, title: String?, mime: String?) {
            ChannelQueue.pending = null
            val player = Intent(from, PlayerActivity::class.java)
                .putExtra(EXTRA_URL, url)
                .putExtra(EXTRA_TITLE, title)
                .putExtra(EXTRA_MIME, mime)
                .putExtra(EXTRA_FROM_OTHER_APP, true)
            try {
                from.startActivity(Intent(player).passOn(url))
            } catch (e: SecurityException) {
                // Sent without a permission to read it: the player says so if it can't be read.
                from.startActivity(player)
            }
        }

        /** Hands on the permission to read [url], if it is another app's file. */
        private fun Intent.passOn(url: String): Intent = apply {
            if (!url.startsWith("content:", ignoreCase = true)) return@apply
            clipData = ClipData.newRawUri(null, Uri.parse(url))
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }

        fun startQueue(context: Context, kind: QueueKind) {
            context.startActivity(
                Intent(context, PlayerActivity::class.java)
                    .putExtra(EXTRA_QUEUE_KIND, kind.name)
            )
        }
    }
}
