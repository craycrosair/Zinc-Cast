package com.zinccast.app.media

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.Bitmap
import android.net.Uri
import android.os.Build
import android.os.IBinder
import android.os.SystemClock
import android.support.v4.media.MediaMetadataCompat
import android.support.v4.media.session.MediaSessionCompat
import android.support.v4.media.session.PlaybackStateCompat
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import com.zinccast.app.MainActivity
import com.zinccast.app.R
import com.zinccast.app.core.ArtworkLoader
import com.zinccast.app.core.queue.MediaQueue
import com.zinccast.app.core.queue.QueueItem
import com.zinccast.app.core.queue.QueueKind
import com.zinccast.app.core.queue.QueueLoad
import com.zinccast.app.core.queue.QueueOps
import com.zinccast.app.core.queue.QueueResult
import com.zinccast.app.core.queue.QueueStore
import com.zinccast.app.core.queue.RepeatMode
import com.zinccast.app.player.QueuePlayback
import com.zinccast.app.ui.kit.Zui
import com.zinccast.app.zinc
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/**
 * Single foreground mediaPlayback service owning background music playback on this phone.
 */
class MusicService : Service() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private lateinit var player: androidx.media3.exoplayer.ExoPlayer
    private lateinit var mediaSession: MediaSessionCompat
    private lateinit var notificationManager: NotificationManager
    private lateinit var artworkLoader: ArtworkLoader

    private val store: QueueStore get() = zinc.queues.store(QueueKind.MUSIC)

    private var startJob: Job? = null
    private var tickerJob: Job? = null
    private var idleStopJob: Job? = null
    private var errorSkipJob: Job? = null
    private var artJob: Job? = null
    private var storeObserverJob: Job? = null

    private var playingEntryId: Long? = null
    private var currentItem: QueueItem? = null
    private var currentPhase: MusicUiState.Phase = MusicUiState.Phase.IDLE
    private var currentError: String? = null
    private var currentArtEntryId: Long? = null
    private var currentArtAlbumId: Long = 0L
    private var currentArtBitmap: Bitmap? = null
    private var handledEndedEntryId: Long? = null
    private var consecutiveErrors = 0
    private var lastSavedElapsedMs = -1L
    private var inForeground = false
    private var destroyed = false
    private var stoppedForBgError = false
    private var pendingStartPlayWhenReady = true
    private var transitioning = false
    private var selfTransitionRevision = -1L
    private var suppressPlayerState = false
    private var lastNotifKey: NotifKey? = null
    private var lastMetadataKey: MetaKey? = null

    private val playerListener = object : androidx.media3.common.Player.Listener {
        override fun onPlaybackStateChanged(playbackState: Int) {
            handlePlayerStateChanged()
        }

        override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) {
            handlePlayerStateChanged()
        }

        override fun onIsPlayingChanged(isPlaying: Boolean) {
            handlePlayerStateChanged()
        }

        override fun onPlayerError(error: androidx.media3.common.PlaybackException) {
            handlePlayerError(error)
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        notificationManager = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        ensureChannel()
        artworkLoader = ArtworkLoader(this)

        player = androidx.media3.exoplayer.ExoPlayer.Builder(this)
            .setAudioAttributes(
                androidx.media3.common.AudioAttributes.Builder()
                    .setUsage(androidx.media3.common.C.USAGE_MEDIA)
                    .setContentType(androidx.media3.common.C.AUDIO_CONTENT_TYPE_MUSIC)
                    .build(),
                true,
            )
            .setHandleAudioBecomingNoisy(true)
            .setWakeMode(androidx.media3.common.C.WAKE_MODE_LOCAL)
            .build()
        player.addListener(playerListener)

        mediaSession = MediaSessionCompat(this, "ZincMusicSession").apply {
            setCallback(object : MediaSessionCompat.Callback() {
                override fun onPlay() { resumeOrPlayQueue() }
                override fun onPause() { pausePlayback() }
                override fun onStop() { if (!UnaskedStop.ignored(this@MusicService.mediaSession, player.playWhenReady)) stopPlayback() }
                override fun onSeekTo(pos: Long) { seekTo(pos) }
                override fun onSkipToNext() { next() }
                override fun onSkipToPrevious() { previous() }
            })
        }

        MusicPlayback.init(zinc)
        MusicPlayback.attach(this)

        storeObserverJob = scope.launch {
            store.state.collect { load ->
                if (load is QueueLoad.Ready) {
                    onQueueChanged(load.queue)
                }
            }
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (destroyed) return START_NOT_STICKY
        val action = intent?.action
        if (action == ACTION_STOP) {
            stopPlayback()
            return START_NOT_STICKY
        }

        val fromForegroundStart = intent?.getBooleanExtra(EXTRA_FG, false) == true
        if (fromForegroundStart && !inForeground) {
            if (!promoteToForeground(buildNotification())) {
                return START_NOT_STICKY
            }
        }

        if (intent?.getBooleanExtra(EXTRA_CONTROLLER_START, false) == true) {
            MusicPlayback.drainPendingTo(this)
            return START_NOT_STICKY
        }

        when (action) {
            ACTION_PLAY_QUEUE -> {
                val entryId = intent.getLongExtra(EXTRA_ENTRY_ID, -1L).takeIf { it > 0L }
                playQueue(entryId)
            }
            ACTION_TOGGLE -> togglePlayPause()
            ACTION_NEXT -> next()
            ACTION_PREVIOUS -> previous()
            else -> {
                if (currentItem == null && startJob == null) {
                    playQueue(null)
                }
            }
        }
        return START_NOT_STICKY
    }

    fun playQueue(entryId: Long? = null) {
        playQueue(entryId, playWhenReady = true)
    }

    internal fun playQueue(entryId: Long?, playWhenReady: Boolean) {
        consecutiveErrors = 0
        pendingStartPlayWhenReady = playWhenReady
        errorSkipJob?.cancel()
        idleStopJob?.cancel()
        startJob?.cancel()
        startJob = scope.launch {
            store.awaitLoaded()
            if (destroyed) return@launch
            if (store.state.value is QueueLoad.Failed) {
                currentPhase = MusicUiState.Phase.ERROR
                currentError = "Couldn't load your Music queue"
                publishAndSync(forceNotification = true)
                stopForegroundAndSelf()
                return@launch
            }
            val wantPlay = pendingStartPlayWhenReady
            runTransition {
                if (entryId != null) {
                    store.update { q -> QueueOps.select(q, entryId) }
                }
                val q = store.queue
                if (playingEntryId != null && QueuePlayback.isPlaying(q, playingEntryId)) {
                    when (currentPhase) {
                        MusicUiState.Phase.PLAYING, MusicUiState.Phase.PREPARING -> {
                            if (!wantPlay) {
                                pausePlayback()
                            } else if (!inForeground) {
                                promoteToForeground(buildNotification())
                            }
                            return@runTransition
                        }
                        MusicUiState.Phase.PAUSED -> {
                            if (wantPlay) {
                                resumeOrPlayQueue()
                            }
                            return@runTransition
                        }
                        else -> Unit
                    }
                }
                when (val step = QueuePlayback.start(q)) {
                    QueuePlayback.Step.Stop, QueuePlayback.Step.Nothing -> {
                        currentPhase = MusicUiState.Phase.IDLE
                        currentItem = null
                        playingEntryId = null
                        publishAndSync(forceNotification = true)
                        stopForegroundAndSelf()
                    }
                    is QueuePlayback.Step.Open -> {
                        openItem(step.item, step.startMs, playWhenReady = wantPlay, allowPromote = wantPlay)
                    }
                }
            }
        }
    }

    fun togglePlayPause() {
        if (startJob?.isActive == true && currentItem == null) {
            pendingStartPlayWhenReady = !pendingStartPlayWhenReady
            return
        }
        when (currentPhase) {
            MusicUiState.Phase.PLAYING, MusicUiState.Phase.PREPARING -> pausePlayback()
            // A transient audio-focus loss (e.g. a call) shows PAUSED while playWhenReady stays true: the user's
            // toggle must then pause for real instead of being a no-op that resumes after the call.
            MusicUiState.Phase.PAUSED -> if (player.playWhenReady) pausePlayback() else resumeOrPlayQueue()
            MusicUiState.Phase.ENDED, MusicUiState.Phase.ERROR, MusicUiState.Phase.IDLE, MusicUiState.Phase.RESTORED -> {
                playQueue(null)
            }
        }
    }

    fun seekTo(ms: Long) {
        val clamped = ms.coerceAtLeast(0L)
        if (currentItem == null) return
        val dur = currentDurationMs()
        val target = if (dur > 0L) clamped.coerceAtMost(dur) else clamped
        player.seekTo(target)
        persistPosition(target)
        lastSavedElapsedMs = SystemClock.elapsedRealtime()
        if (currentPhase == MusicUiState.Phase.ENDED) {
            currentPhase = MusicUiState.Phase.PAUSED
        }
        publishAndSync(forceNotification = false)
    }

    fun next() {
        next(fromUser = true)
    }

    internal fun next(fromUser: Boolean) {
        errorSkipJob?.cancel()
        idleStopJob?.cancel()
        val prevStart = startJob
        if (prevStart?.isActive == true) {
            startJob = scope.launch {
                prevStart.join()
                if (!destroyed) performNext(fromUser)
            }
        } else {
            performNext(fromUser)
        }
    }

    private fun performNext(fromUser: Boolean) {
        persistPositionNow()
        val entryId = playingEntryId
        var step: QueuePlayback.Step? = null
        var reason: QueueResult.Reason? = null
        runTransition {
            reason = store.update { q ->
                if (!QueuePlayback.isPlaying(q, entryId)) {
                    step = QueuePlayback.start(q)
                    QueueResult.Rejected(QueueResult.Reason.NO_CHANGE)
                } else {
                    val (nextQ, s) = QueuePlayback.skip(q, forward = true)
                    step = s
                    if (nextQ !== q) QueueResult.Ok(nextQ) else QueueResult.Rejected(QueueResult.Reason.NO_CHANGE)
                }
            }
            if (reason == QueueResult.Reason.PENDING || reason == QueueResult.Reason.LOAD_FAILED) return@runTransition
            when (val s = step) {
                is QueuePlayback.Step.Open ->
                    openItem(s.item, s.startMs, playWhenReady = true, allowPromote = fromUser)
                QueuePlayback.Step.Stop -> stopPlayback()
                QueuePlayback.Step.Nothing, null -> Unit
            }
        }
    }

    fun previous() {
        errorSkipJob?.cancel()
        idleStopJob?.cancel()
        val prevStart = startJob
        if (prevStart?.isActive == true) {
            startJob = scope.launch {
                prevStart.join()
                if (!destroyed) performPrevious()
            }
        } else {
            performPrevious()
        }
    }

    private fun performPrevious() {
        val pos = currentPositionMs()
        if (playingEntryId != null &&
            QueuePlayback.isPlaying(store.queue, playingEntryId) &&
            MusicLogic.previousAction(pos) == PreviousAction.RESTART
        ) {
            player.seekTo(0L)
            persistPosition(0L)
            lastSavedElapsedMs = SystemClock.elapsedRealtime()
            publishAndSync(forceNotification = false)
            return
        }

        persistPositionNow()
        val entryId = playingEntryId
        var step: QueuePlayback.Step? = null
        var reason: QueueResult.Reason? = null
        runTransition {
            reason = store.update { q ->
                if (!QueuePlayback.isPlaying(q, entryId)) {
                    step = QueuePlayback.start(q)
                    QueueResult.Rejected(QueueResult.Reason.NO_CHANGE)
                } else {
                    val (nextQ, s) = QueuePlayback.skip(q, forward = false)
                    step = s
                    if (nextQ !== q) QueueResult.Ok(nextQ) else QueueResult.Rejected(QueueResult.Reason.NO_CHANGE)
                }
            }
            if (reason == QueueResult.Reason.PENDING || reason == QueueResult.Reason.LOAD_FAILED) return@runTransition
            when (val s = step) {
                is QueuePlayback.Step.Open ->
                    openItem(s.item, s.startMs, playWhenReady = true, allowPromote = true)
                QueuePlayback.Step.Stop -> stopPlayback()
                QueuePlayback.Step.Nothing, null -> Unit
            }
        }
    }

    internal fun pauseAfterStart() {
        val prevStart = startJob
        if (prevStart?.isActive == true) {
            pendingStartPlayWhenReady = false
            startJob = scope.launch {
                prevStart.join()
                if (!destroyed) pausePlayback()
            }
        } else {
            pausePlayback()
        }
    }

    internal fun resetErrorCount() {
        consecutiveErrors = 0
    }

    fun setRepeat(mode: RepeatMode) {
        store.update { QueueOps.setRepeat(it, mode) }
    }

    fun stopPlayback() {
        startJob?.cancel()
        errorSkipJob?.cancel()
        idleStopJob?.cancel()
        tickerJob?.cancel()
        persistPositionNow()
        consecutiveErrors = 0
        stoppedForBgError = false
        playingEntryId = null
        currentItem = null
        currentError = null
        currentPhase = MusicUiState.Phase.IDLE
        player.playWhenReady = false
        player.stop()
        mediaSession.isActive = false
        stopForegroundAndSelf()
    }

    internal fun onTrackMetadataUpdated(mediaId: Long) {
        if (destroyed) return
        val item = currentItem ?: return
        if (item.mediaId == mediaId) {
            publishAndSync(forceNotification = true)
            loadArtworkIfNeeded(item)
        }
    }

    override fun onTaskRemoved(rootIntent: Intent?) {
        val activePlayback = MusicLogic.shouldBeForeground(player.playWhenReady, currentPhase) ||
            currentPhase == MusicUiState.Phase.PLAYING ||
            currentPhase == MusicUiState.Phase.PREPARING
        if (!activePlayback) {
            stopPlayback()
        }
        super.onTaskRemoved(rootIntent)
    }

    override fun onDestroy() {
        destroyed = true
        startJob?.cancel()
        tickerJob?.cancel()
        idleStopJob?.cancel()
        errorSkipJob?.cancel()
        artJob?.cancel()
        storeObserverJob?.cancel()
        persistPositionNow()
        scope.cancel()

        if (inForeground) {
            ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
            inForeground = false
        }
        if (!stoppedForBgError) {
            notificationManager.cancel(NOTIFICATION_ID)
        }
        player.removeListener(playerListener)
        player.release()
        mediaSession.isActive = false
        mediaSession.release()
        artworkLoader.clear()

        MusicPlayback.detach(this)
        if (!stoppedForBgError) {
            MusicPlayback.publish(MusicLogic.restoredState(store.queue))
        }
        super.onDestroy()
    }

    private fun resumeOrPlayQueue() {
        if (startJob?.isActive == true && currentItem == null) {
            pendingStartPlayWhenReady = true
            return
        }
        val entryId = playingEntryId
        if (entryId != null &&
            QueuePlayback.isPlaying(store.queue, entryId) &&
            currentItem != null &&
            player.currentMediaItem != null &&
            currentPhase == MusicUiState.Phase.PAUSED
        ) {
            idleStopJob?.cancel()
            errorSkipJob?.cancel()
            if (!inForeground && !promoteToForeground(buildNotification())) {
                return
            }
            player.playWhenReady = true
            player.play()
        } else {
            playQueue(null, playWhenReady = true)
        }
    }

    private fun pausePlayback() {
        if (startJob?.isActive == true && currentItem == null) {
            pendingStartPlayWhenReady = false
            return
        }
        if (currentItem == null) return
        player.playWhenReady = false
        player.pause()
        currentPhase = MusicUiState.Phase.PAUSED
        tickerJob?.cancel()
        persistPositionNow()
        lastSavedElapsedMs = SystemClock.elapsedRealtime()
        demoteForeground()
        scheduleIdleStop()
        publishAndSync(forceNotification = true)
    }

    private fun openItem(
        item: QueueItem,
        startMs: Long,
        playWhenReady: Boolean,
        allowPromote: Boolean,
    ) {
        if (destroyed) return
        errorSkipJob?.cancel()
        idleStopJob?.cancel()

        if (playingEntryId != null && playingEntryId != item.entryId) {
            persistPositionNow()
        }

        playingEntryId = item.entryId
        currentItem = item
        currentError = null
        handledEndedEntryId = null
        lastSavedElapsedMs = SystemClock.elapsedRealtime()

        if (!MusicLogic.isPlayableUri(item.uri)) {
            Log.w(TAG, "Refusing non-content URI for music item")
            handlePlaybackFailure(stopPlayer = true)
            return
        }

        currentPhase = if (playWhenReady) MusicUiState.Phase.PREPARING else MusicUiState.Phase.PAUSED

        if (MusicLogic.shouldBeForeground(playWhenReady, currentPhase)) {
            if (!inForeground && allowPromote) {
                if (!promoteToForeground(buildNotification())) {
                    return
                }
            }
        } else {
            demoteForeground()
            scheduleIdleStop()
        }

        val meta = MusicPlayback.metaFor(item.mediaId)
        val mediaItem = androidx.media3.common.MediaItem.Builder()
            .setUri(Uri.parse(item.uri))
            .setMimeType(item.mime)
            .setMediaId(item.entryId.toString())
            .setMediaMetadata(
                androidx.media3.common.MediaMetadata.Builder()
                    .setTitle(item.title)
                    .setArtist(meta?.artist)
                    .setAlbumTitle(meta?.album)
                    .build()
            )
            .build()

        player.setMediaItem(mediaItem, startMs.coerceAtLeast(0L))
        player.playWhenReady = playWhenReady
        player.prepare()

        loadArtworkIfNeeded(item)
        publishAndSync(forceNotification = true)
    }

    private fun handlePlayerStateChanged() {
        if (destroyed || suppressPlayerState) return
        if (currentItem == null) return
        if (currentPhase == MusicUiState.Phase.ENDED) return
        val pState = player.playbackState

        when (pState) {
            androidx.media3.common.Player.STATE_BUFFERING -> {
                if (currentPhase == MusicUiState.Phase.ERROR) return
                if (player.playWhenReady) {
                    currentPhase = MusicUiState.Phase.PREPARING
                    idleStopJob?.cancel()
                    tickerJob?.cancel()
                    publishAndSync(forceNotification = false)
                } else {
                    currentPhase = MusicUiState.Phase.PAUSED
                    tickerJob?.cancel()
                    demoteForeground()
                    scheduleIdleStop()
                    publishAndSync(forceNotification = true)
                }
            }
            androidx.media3.common.Player.STATE_READY -> {
                consecutiveErrors = 0
                currentError = null
                if (player.isPlaying) {
                    currentPhase = MusicUiState.Phase.PLAYING
                    idleStopJob?.cancel()
                    startTicker()
                    publishAndSync(forceNotification = false)
                } else if (player.playWhenReady) {
                    // Transient audio-focus loss (e.g. incoming call): remain foreground.
                    currentPhase = MusicUiState.Phase.PAUSED
                    tickerJob?.cancel()
                    idleStopJob?.cancel()
                    persistPositionNow()
                    lastSavedElapsedMs = SystemClock.elapsedRealtime()
                    publishAndSync(forceNotification = true)
                } else {
                    currentPhase = MusicUiState.Phase.PAUSED
                    tickerJob?.cancel()
                    persistPositionNow()
                    lastSavedElapsedMs = SystemClock.elapsedRealtime()
                    demoteForeground()
                    scheduleIdleStop()
                    publishAndSync(forceNotification = true)
                }
            }
            androidx.media3.common.Player.STATE_ENDED -> {
                tickerJob?.cancel()
                if (handledEndedEntryId == playingEntryId) return
                handledEndedEntryId = playingEntryId
                handleTrackEnded()
            }
            androidx.media3.common.Player.STATE_IDLE -> {
                tickerJob?.cancel()
            }
        }
    }

    private fun handleTrackEnded() {
        val entryId = playingEntryId
        var step: QueuePlayback.Step? = null
        var reason: QueueResult.Reason? = null
        runTransition {
            reason = store.update { q ->
                if (!QueuePlayback.isPlaying(q, entryId)) {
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
            if (reason == QueueResult.Reason.PENDING || reason == QueueResult.Reason.LOAD_FAILED) return@runTransition

            when (val s = step) {
                is QueuePlayback.Step.Open ->
                    openItem(s.item, s.startMs, playWhenReady = true, allowPromote = false)
                QueuePlayback.Step.Stop -> {
                    suppressPlayerState = true
                    try {
                        player.playWhenReady = false
                        player.pause()
                        player.seekTo(0L)
                    } finally {
                        suppressPlayerState = false
                    }
                    currentPhase = MusicUiState.Phase.ENDED
                    currentError = null
                    mediaSession.isActive = false
                    demoteForeground()
                    scheduleIdleStop()
                    publishAndSync(forceNotification = true)
                }
                QueuePlayback.Step.Nothing, null -> Unit
            }
        }
    }

    private fun handlePlayerError(error: androidx.media3.common.PlaybackException) {
        if (destroyed) return
        Log.w(TAG, "Playback error code=${error.errorCode}")
        handlePlaybackFailure(stopPlayer = false)
    }

    private fun handlePlaybackFailure(stopPlayer: Boolean) {
        if (destroyed) return
        tickerJob?.cancel()
        if (stopPlayer) {
            player.playWhenReady = false
            player.stop()
        }
        consecutiveErrors++
        currentPhase = MusicUiState.Phase.ERROR
        currentError = PLAYBACK_ERROR_MESSAGE

        val q = store.queue
        val canSkipNow = QueuePlayback.isPlaying(q, playingEntryId) &&
            QueuePlayback.hasNext(q) &&
            consecutiveErrors < q.size
        if (!canSkipNow) {
            demoteForeground()
        }
        publishAndSync(forceNotification = true)

        errorSkipJob?.cancel()
        errorSkipJob = scope.launch {
            delay(ERROR_SKIP_DELAY_MS)
            if (destroyed) return@launch
            val latestQ = store.queue
            val canSkip = QueuePlayback.isPlaying(latestQ, playingEntryId) &&
                QueuePlayback.hasNext(latestQ) &&
                consecutiveErrors < latestQ.size
            if (canSkip) {
                next(fromUser = false)
            } else {
                demoteForeground()
                stopPlayback()
            }
        }
    }

    private fun onQueueChanged(q: MediaQueue) {
        if (destroyed || transitioning) return
        if (q.revision == selfTransitionRevision) return
        if (q.isEmpty) {
            if (currentItem != null || playingEntryId != null) {
                stopPlayback()
            } else {
                publishAndSync(forceNotification = false)
            }
            return
        }

        val entryId = playingEntryId
        if (entryId != null && !QueuePlayback.isPlaying(q, entryId)) {
            val shouldContinuePlaying = currentPhase == MusicUiState.Phase.PLAYING ||
                currentPhase == MusicUiState.Phase.PREPARING
            if (shouldContinuePlaying) {
                when (val step = QueuePlayback.start(q)) {
                    is QueuePlayback.Step.Open ->
                        openItem(step.item, step.startMs, playWhenReady = true, allowPromote = false)
                    else -> stopPlayback()
                }
            } else {
                val nextItem = q.current
                playingEntryId = null
                currentItem = nextItem
                publishAndSync(forceNotification = true)
                if (nextItem != null) loadArtworkIfNeeded(nextItem)
            }
            return
        }

        // Metadata/order/repeat may have changed around the currently playing item.
        currentItem = q.current ?: currentItem
        publishAndSync(forceNotification = false)
    }

    private inline fun runTransition(block: () -> Unit) {
        transitioning = true
        try {
            block()
        } finally {
            selfTransitionRevision = store.queue.revision
            transitioning = false
        }
    }

    private fun startTicker() {
        if (tickerJob?.isActive == true) return
        tickerJob = scope.launch {
            while (isActive && !destroyed && currentPhase == MusicUiState.Phase.PLAYING) {
                val now = SystemClock.elapsedRealtime()
                if (MusicLogic.shouldPersist(lastSavedElapsedMs, now)) {
                    persistPositionNow()
                    lastSavedElapsedMs = now
                }
                publishUiAndSession()
                delay(TICK_INTERVAL_MS)
            }
        }
    }

    private fun scheduleIdleStop() {
        idleStopJob?.cancel()
        idleStopJob = scope.launch {
            delay(PAUSED_IDLE_TIMEOUT_MS)
            if (!destroyed &&
                currentPhase != MusicUiState.Phase.PLAYING &&
                currentPhase != MusicUiState.Phase.PREPARING &&
                !player.playWhenReady
            ) {
                stopPlayback()
            }
        }
    }

    private fun persistPositionNow() {
        val entryId = playingEntryId ?: return
        if (currentPhase == MusicUiState.Phase.ENDED ||
            currentPhase == MusicUiState.Phase.ERROR ||
            currentPhase == MusicUiState.Phase.IDLE
        ) {
            return
        }
        val pos = currentPositionMs()
        persistPosition(pos, entryId)
    }

    private fun persistPosition(posMs: Long, entryId: Long? = playingEntryId) {
        if (entryId == null) return
        val clamped = posMs.coerceAtLeast(0L)
        store.update { q ->
            if (!QueuePlayback.isPlaying(q, entryId)) {
                QueueResult.Rejected(QueueResult.Reason.NO_CHANGE)
            } else {
                QueueOps.setPosition(q, clamped)
            }
        }
    }

    private fun loadArtworkIfNeeded(item: QueueItem) {
        val albumId = MusicPlayback.metaFor(item.mediaId)?.albumId ?: 0L
        if (currentArtEntryId == item.entryId && currentArtAlbumId == albumId && currentArtBitmap != null) {
            return
        }
        if (currentArtAlbumId <= 0L || currentArtAlbumId != albumId) {
            currentArtBitmap = null
        }
        currentArtEntryId = item.entryId
        currentArtAlbumId = albumId
        artJob?.cancel()
        val sizePx = Zui.dp(this, ARTWORK_DP).coerceAtLeast(128)
        artJob = scope.launch {
            val bmp = try {
                artworkLoader.load(item.mediaId, albumId, sizePx)
            } catch (ce: CancellationException) {
                throw ce
            } catch (_: Throwable) {
                null
            }
            if (destroyed || currentItem?.entryId != item.entryId) return@launch
            currentArtBitmap = bmp
            publishAndSync(forceNotification = true)
        }
    }

    private fun publishAndSync(forceNotification: Boolean) {
        val uiState = publishUiAndSession()
        val key = NotifKey(
            entryId = uiState.item?.entryId,
            title = uiState.item?.title,
            artist = uiState.artist,
            phase = uiState.phase,
            hasNext = uiState.hasNext,
            hasPrevious = uiState.hasPrevious,
            hasArt = currentArtBitmap != null,
            ongoing = MusicLogic.shouldBeForeground(player.playWhenReady, uiState.phase),
        )
        if (forceNotification || key != lastNotifKey) {
            lastNotifKey = key
            updateNotification(uiState)
        }
    }

    private fun publishUiAndSession(): MusicUiState {
        val q = store.queue
        val item = currentItem ?: q.current
        val meta = item?.let { MusicPlayback.metaFor(it.mediaId) }
        val duration = currentDurationMs()
        val position = if (currentPhase == MusicUiState.Phase.ENDED) {
            0L
        } else {
            currentPositionMs().let { p -> if (duration > 0L) p.coerceAtMost(duration) else p }
        }
        val uiState = MusicUiState(
            phase = currentPhase,
            item = item,
            positionMs = position,
            durationMs = duration,
            repeat = q.repeat,
            hasNext = QueuePlayback.hasNext(q),
            hasPrevious = QueuePlayback.hasPrevious(q),
            error = currentError,
            artist = meta?.artist?.takeIf { it.isNotBlank() },
            album = meta?.album?.takeIf { it.isNotBlank() },
            albumId = meta?.albumId ?: 0L,
        )
        MusicPlayback.publish(uiState)
        updateMediaSession(uiState)
        return uiState
    }

    private fun updateMediaSession(uiState: MusicUiState) {
        val isActiveSession = uiState.phase == MusicUiState.Phase.PLAYING ||
            uiState.phase == MusicUiState.Phase.PREPARING ||
            uiState.phase == MusicUiState.Phase.PAUSED
        mediaSession.isActive = isActiveSession

        var actions = PlaybackStateCompat.ACTION_PLAY or
            PlaybackStateCompat.ACTION_PAUSE or
            PlaybackStateCompat.ACTION_PLAY_PAUSE or
            PlaybackStateCompat.ACTION_STOP or
            PlaybackStateCompat.ACTION_SEEK_TO
        if (uiState.hasNext) {
            actions = actions or PlaybackStateCompat.ACTION_SKIP_TO_NEXT
        }
        if (uiState.hasPrevious || uiState.positionMs > MusicLogic.PREVIOUS_RESTART_THRESHOLD_MS) {
            actions = actions or PlaybackStateCompat.ACTION_SKIP_TO_PREVIOUS
        }

        val pbState = when (uiState.phase) {
            MusicUiState.Phase.PLAYING -> PlaybackStateCompat.STATE_PLAYING
            MusicUiState.Phase.PREPARING -> PlaybackStateCompat.STATE_BUFFERING
            MusicUiState.Phase.PAUSED -> PlaybackStateCompat.STATE_PAUSED
            MusicUiState.Phase.ERROR -> PlaybackStateCompat.STATE_ERROR
            MusicUiState.Phase.ENDED, MusicUiState.Phase.IDLE, MusicUiState.Phase.RESTORED ->
                PlaybackStateCompat.STATE_STOPPED
        }
        val speed = if (uiState.phase == MusicUiState.Phase.PLAYING) 1.0f else 0f
        val stateBuilder = PlaybackStateCompat.Builder()
            .setActions(actions)
            .setState(pbState, uiState.positionMs, speed, SystemClock.elapsedRealtime())
        if (uiState.phase == MusicUiState.Phase.ERROR && uiState.error != null) {
            stateBuilder.setErrorMessage(PlaybackStateCompat.ERROR_CODE_APP_ERROR, uiState.error)
        }
        mediaSession.setPlaybackState(stateBuilder.build())

        val item = uiState.item
        val metaKey = MetaKey(
            entryId = item?.entryId,
            title = item?.title,
            artist = uiState.artist,
            album = uiState.album,
            durationMs = uiState.durationMs,
            artHash = currentArtBitmap?.let { System.identityHashCode(it) } ?: 0,
        )
        if (metaKey != lastMetadataKey && item != null) {
            lastMetadataKey = metaKey
            val metaBuilder = MediaMetadataCompat.Builder()
                .putString(MediaMetadataCompat.METADATA_KEY_TITLE, Zui.readableName(item.title))
                .putLong(MediaMetadataCompat.METADATA_KEY_DURATION, uiState.durationMs)
            uiState.artist?.let { metaBuilder.putString(MediaMetadataCompat.METADATA_KEY_ARTIST, it) }
            uiState.album?.let { metaBuilder.putString(MediaMetadataCompat.METADATA_KEY_ALBUM, it) }
            currentArtBitmap?.let { metaBuilder.putBitmap(MediaMetadataCompat.METADATA_KEY_ALBUM_ART, it) }
            mediaSession.setMetadata(metaBuilder.build())
        }
    }

    private fun updateNotification(uiState: MusicUiState = MusicPlayback.state.value) {
        if (uiState.phase == MusicUiState.Phase.IDLE) return
        notifySafe(buildNotification(uiState))
    }

    private fun buildNotification(uiState: MusicUiState = MusicPlayback.state.value): Notification {
        val isPlayingOrPreparing = uiState.phase == MusicUiState.Phase.PLAYING ||
            uiState.phase == MusicUiState.Phase.PREPARING
        val ongoing = MusicLogic.shouldBeForeground(player.playWhenReady, uiState.phase)
        val title = uiState.item?.title?.let { Zui.readableName(it) } ?: "Music"
        val artist = uiState.artist

        val contentIntent = PendingIntent.getActivity(
            this,
            REQ_OPEN,
            Intent(this, MainActivity::class.java)
                .putExtra(EXTRA_OPEN, DEST_MUSIC)
                .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )

        val playPauseIcon = if (isPlayingOrPreparing) R.drawable.ic_zinc_pause else R.drawable.ic_zinc_play
        val playPauseLabel = if (isPlayingOrPreparing) "Pause" else "Play"

        val builder = NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_zinc_music)
            .setSilent(true)
            .setContentTitle(title)
            .setContentIntent(contentIntent)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .setOngoing(ongoing)
            .addAction(
                android.R.drawable.ic_media_previous,
                "Previous",
                servicePendingIntent(REQ_PREV, ACTION_PREVIOUS),
            )
            .addAction(
                playPauseIcon,
                playPauseLabel,
                servicePendingIntent(REQ_TOGGLE, ACTION_TOGGLE),
            )
            .addAction(
                android.R.drawable.ic_media_next,
                "Next",
                servicePendingIntent(REQ_NEXT, ACTION_NEXT),
            )
            .setStyle(
                androidx.media.app.NotificationCompat.MediaStyle()
                    .setMediaSession(mediaSession.sessionToken)
                    .setShowActionsInCompactView(0, 1, 2)
            )

        if (!artist.isNullOrBlank()) {
            builder.setContentText(artist)
        }
        currentArtBitmap?.let { builder.setLargeIcon(it) }
        if (!ongoing && !stoppedForBgError) {
            builder.setDeleteIntent(servicePendingIntent(REQ_STOP, ACTION_STOP))
        }
        return builder.build()
    }

    private fun servicePendingIntent(requestCode: Int, action: String): PendingIntent =
        PendingIntent.getService(
            this,
            requestCode,
            Intent(this, MusicService::class.java).setAction(action),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )

    private fun promoteToForeground(notification: Notification): Boolean {
        if (destroyed) return false
        val type = if (Build.VERSION.SDK_INT >= 29) {
            ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK
        } else {
            0
        }
        return try {
            ServiceCompat.startForeground(this, NOTIFICATION_ID, notification, type)
            inForeground = true
            true
        } catch (e: Exception) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
                e is android.app.ForegroundServiceStartNotAllowedException
            ) {
                Log.w(TAG, "Foreground start not allowed in background")
            } else {
                Log.w(TAG, "Foreground start failed: ${e.javaClass.simpleName}")
            }
            if (inForeground) {
                notifySafe(notification)
                true
            } else {
                handleBackgroundStartBlocked()
                false
            }
        }
    }

    private fun handleBackgroundStartBlocked() {
        stoppedForBgError = true
        startJob?.cancel()
        tickerJob?.cancel()
        idleStopJob?.cancel()
        errorSkipJob?.cancel()
        artJob?.cancel()
        persistPositionNow()
        player.playWhenReady = false
        player.stop()
        mediaSession.isActive = false
        currentPhase = MusicUiState.Phase.ERROR
        currentError = BG_START_ERROR_MESSAGE
        val uiState = publishUiAndSession()
        notifySafe(buildNotification(uiState))
        stopSelf()
    }

    private fun demoteForeground() {
        if (inForeground) {
            ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_DETACH)
            inForeground = false
        }
    }

    private fun stopForegroundAndSelf() {
        if (inForeground) {
            ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
            inForeground = false
        }
        notificationManager.cancel(NOTIFICATION_ID)
        stopSelf()
    }

    private fun notifySafe(notification: Notification) {
        try {
            notificationManager.notify(NOTIFICATION_ID, notification)
        } catch (_: SecurityException) {
            // Android 13+ without POST_NOTIFICATIONS runtime permission granted.
        }
    }

    private fun ensureChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            if (notificationManager.getNotificationChannel(CHANNEL_ID) == null) {
                notificationManager.createNotificationChannel(
                    NotificationChannel(
                        CHANNEL_ID,
                        CHANNEL_NAME,
                        NotificationManager.IMPORTANCE_LOW,
                    ).apply {
                        description = "Background music playback controls"
                        setShowBadge(false)
                    }
                )
            }
        }
    }

    private fun currentPositionMs(): Long =
        if (player.currentMediaItem != null) player.currentPosition.coerceAtLeast(0L) else 0L

    private fun currentDurationMs(): Long {
        val playerDur = if (player.currentMediaItem != null) {
            player.duration.takeIf { it != androidx.media3.common.C.TIME_UNSET && it > 0L }
        } else {
            null
        }
        return playerDur ?: currentItem?.durationMs?.coerceAtLeast(0L) ?: 0L
    }

    private data class NotifKey(
        val entryId: Long?,
        val title: String?,
        val artist: String?,
        val phase: MusicUiState.Phase,
        val hasNext: Boolean,
        val hasPrevious: Boolean,
        val hasArt: Boolean,
        val ongoing: Boolean,
    )

    private data class MetaKey(
        val entryId: Long?,
        val title: String?,
        val artist: String?,
        val album: String?,
        val durationMs: Long,
        val artHash: Int,
    )

    companion object {
        private const val TAG = "ZincMusicService"
        const val CHANNEL_ID = "zinc_music_playback_channel"
        private const val CHANNEL_NAME = "Music playback"
        const val NOTIFICATION_ID = 1002

        const val ACTION_PLAY_QUEUE = "com.zinccast.app.music.ACTION_PLAY_QUEUE"
        const val ACTION_TOGGLE = "com.zinccast.app.music.ACTION_TOGGLE"
        const val ACTION_NEXT = "com.zinccast.app.music.ACTION_NEXT"
        const val ACTION_PREVIOUS = "com.zinccast.app.music.ACTION_PREVIOUS"
        const val ACTION_STOP = "com.zinccast.app.music.ACTION_STOP"
        const val EXTRA_ENTRY_ID = "com.zinccast.app.music.EXTRA_ENTRY_ID"
        const val EXTRA_FG = "com.zinccast.app.music.EXTRA_FG"
        private const val EXTRA_CONTROLLER_START = "com.zinccast.app.music.EXTRA_CONTROLLER_START"

        private const val EXTRA_OPEN = "zinc.open"
        private const val DEST_MUSIC = "MUSIC"

        private const val REQ_OPEN = 10
        private const val REQ_PREV = 11
        private const val REQ_TOGGLE = 12
        private const val REQ_NEXT = 13
        private const val REQ_STOP = 14

        private const val TICK_INTERVAL_MS = 1_000L
        private const val PAUSED_IDLE_TIMEOUT_MS = 10 * 60 * 1000L
        private const val ERROR_SKIP_DELAY_MS = 2_000L
        private const val ARTWORK_DP = 128
        private const val PLAYBACK_ERROR_MESSAGE = "This song can't be played."
        private const val BG_START_ERROR_MESSAGE = "Playback couldn't continue in the background."

        fun intent(
            context: Context,
            action: String,
            entryId: Long? = null,
            foreground: Boolean = false,
            controllerStart: Boolean = false,
        ): Intent =
            Intent(context, MusicService::class.java)
                .setAction(action)
                .apply {
                    if (entryId != null && entryId > 0L) {
                        putExtra(EXTRA_ENTRY_ID, entryId)
                    }
                    if (foreground) {
                        putExtra(EXTRA_FG, true)
                    }
                    if (controllerStart) {
                        putExtra(EXTRA_CONTROLLER_START, true)
                    }
                }
    }
}
