package com.zinccast.app.media

import android.content.Context
import android.os.Build
import androidx.core.content.ContextCompat
import com.zinccast.app.ZincApplication
import com.zinccast.app.core.LocalTrack
import com.zinccast.app.core.MusicLibrary
import com.zinccast.app.core.queue.MediaQueue
import com.zinccast.app.core.queue.QueueItem
import com.zinccast.app.core.queue.QueueKind
import com.zinccast.app.core.queue.QueueLimits
import com.zinccast.app.core.queue.QueueLoad
import com.zinccast.app.core.queue.QueueOps
import com.zinccast.app.core.queue.QueueResult
import com.zinccast.app.core.queue.QueueStore
import com.zinccast.app.core.queue.RepeatMode
import com.zinccast.app.player.QueuePlayback
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import java.util.Random
import java.util.concurrent.ConcurrentHashMap

enum class PreviousAction { RESTART, PREVIOUS }

data class TrackMeta(
    val artist: String,
    val album: String,
    val albumId: Long,
)

data class MusicUiState(
    val phase: Phase = Phase.IDLE,
    val item: QueueItem? = null,
    val positionMs: Long = 0L,
    val durationMs: Long = 0L,
    val repeat: RepeatMode = RepeatMode.OFF,
    val hasNext: Boolean = false,
    val hasPrevious: Boolean = false,
    val error: String? = null,
    val artist: String? = null,
    val album: String? = null,
    val albumId: Long = 0L,
) {
    enum class Phase { IDLE, RESTORED, PREPARING, PLAYING, PAUSED, ENDED, ERROR }
}

/** Pure playback helpers for the Music destination. */
object MusicLogic {
    const val PREVIOUS_RESTART_THRESHOLD_MS = 3_000L
    const val DEFAULT_PERSIST_INTERVAL_MS = 5_000L

    fun restoredState(q: MediaQueue): MusicUiState {
        val item = q.current
        if (q.isEmpty || item == null) {
            return MusicUiState(
                phase = MusicUiState.Phase.IDLE,
                repeat = q.repeat,
            )
        }
        val duration = item.durationMs.coerceAtLeast(0L)
        val rawPos = q.positionMs.coerceAtLeast(0L)
        val position = if (duration > 0L) rawPos.coerceAtMost(duration) else rawPos
        return MusicUiState(
            phase = MusicUiState.Phase.RESTORED,
            item = item,
            positionMs = position,
            durationMs = duration,
            repeat = q.repeat,
            hasNext = QueuePlayback.hasNext(q),
            hasPrevious = QueuePlayback.hasPrevious(q),
        )
    }

    fun previousAction(positionMs: Long): PreviousAction =
        if (positionMs > PREVIOUS_RESTART_THRESHOLD_MS) PreviousAction.RESTART else PreviousAction.PREVIOUS

    fun shouldPersist(
        lastSavedMs: Long,
        nowMs: Long,
        intervalMs: Long = DEFAULT_PERSIST_INTERVAL_MS,
    ): Boolean {
        if (intervalMs <= 0L || lastSavedMs < 0L) return true
        return nowMs - lastSavedMs >= intervalMs
    }

    /**
     * Deterministic Fisher-Yates shuffle using [java.util.Random].
     * When [startIndex] is in bounds, that element is placed first and the remaining items are shuffled.
     */
    fun <T> shuffled(list: List<T>, seed: Long, startIndex: Int? = null): List<T> {
        if (list.size <= 1) return list.toList()
        val rng = Random(seed)
        if (startIndex != null && startIndex in list.indices) {
            val rest = ArrayList<T>(list.size - 1)
            for (i in list.indices) {
                if (i != startIndex) rest.add(list[i])
            }
            fisherYates(rest, rng)
            val out = ArrayList<T>(list.size)
            out.add(list[startIndex])
            out.addAll(rest)
            return out
        }
        val copy = ArrayList(list)
        fisherYates(copy, rng)
        return copy
    }

    fun progressFraction(positionMs: Long, durationMs: Long): Float {
        if (durationMs <= 0L || positionMs <= 0L) return 0f
        if (positionMs >= durationMs) return 1f
        return (positionMs.toDouble() / durationMs.toDouble()).toFloat().coerceIn(0f, 1f)
    }

    /**
     * Foreground is required while playback is intended ([playWhenReady]) in an active or
     * buffering phase (including transient audio-focus loss), and never in IDLE/RESTORED/ENDED/ERROR.
     */
    fun shouldBeForeground(playWhenReady: Boolean, phase: MusicUiState.Phase): Boolean =
        when (phase) {
            MusicUiState.Phase.IDLE,
            MusicUiState.Phase.RESTORED,
            MusicUiState.Phase.ENDED,
            MusicUiState.Phase.ERROR -> false
            MusicUiState.Phase.PREPARING,
            MusicUiState.Phase.PLAYING,
            MusicUiState.Phase.PAUSED -> playWhenReady
        }

    /** Defence-in-depth check before passing an item URI to ExoPlayer. */
    fun isPlayableUri(uri: String?): Boolean =
        uri != null && uri.startsWith("content://")

    private fun <T> fisherYates(items: MutableList<T>, rng: Random) {
        for (i in items.lastIndex downTo 1) {
            val j = rng.nextInt(i + 1)
            val tmp = items[i]
            items[i] = items[j]
            items[j] = tmp
        }
    }
}

sealed class PendingMusicCommand {
    data class PlayQueue(val entryId: Long?) : PendingMusicCommand()
    object Toggle : PendingMusicCommand()
    object Next : PendingMusicCommand()
    object Previous : PendingMusicCommand()
    data class SeekTo(val ms: Long) : PendingMusicCommand()
    object Stop : PendingMusicCommand()
}

data class PendingCommandBatch(
    val commands: List<PendingMusicCommand>,
    val intendedPlay: Boolean?,
)

/**
 * Pure FIFO buffer for commands issued while [MusicService] startup is in flight.
 * Tracks [intendedPlay] so quick Play->Pause sequences end paused rather than racing.
 */
class PendingCommandBuffer {
    private val commands = ArrayList<PendingMusicCommand>()
    private var intendedPlay: Boolean? = null

    val isEmpty: Boolean get() = commands.isEmpty() && intendedPlay == null

    fun enqueuePlayQueue(entryId: Long?) {
        commands.add(PendingMusicCommand.PlayQueue(entryId))
        intendedPlay = true
    }

    fun enqueueToggle() {
        if (commands.none { it is PendingMusicCommand.PlayQueue || it is PendingMusicCommand.Toggle }) {
            commands.add(PendingMusicCommand.Toggle)
        }
        intendedPlay = !(intendedPlay ?: false)
    }

    fun enqueueNext() {
        commands.add(PendingMusicCommand.Next)
        intendedPlay = true
    }

    fun enqueuePrevious() {
        commands.add(PendingMusicCommand.Previous)
        intendedPlay = true
    }

    fun enqueueSeekTo(ms: Long) {
        commands.add(PendingMusicCommand.SeekTo(ms.coerceAtLeast(0L)))
    }

    fun enqueueStop() {
        commands.clear()
        commands.add(PendingMusicCommand.Stop)
        intendedPlay = false
    }

    fun drain(): PendingCommandBatch {
        val batch = PendingCommandBatch(commands.toList(), intendedPlay)
        commands.clear()
        intendedPlay = null
        return batch
    }

    fun clear() {
        commands.clear()
        intendedPlay = null
    }
}

/**
 * Process-scoped main-thread controller for background music playback.
 * Delegates all ExoPlayer work to the single [MusicService] instance.
 */
object MusicPlayback {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val _state = MutableStateFlow(MusicUiState())
    val state: StateFlow<MusicUiState> = _state.asStateFlow()

    private val trackMeta = ConcurrentHashMap<Long, TrackMeta>()
    private var appRef: ZincApplication? = null
    private var initialized = false
    private var storeObserverJob: Job? = null
    private var playTracksJob: Job? = null
    private var service: MusicService? = null
    private var startInFlight = false
    private val pendingBuffer = PendingCommandBuffer()

    fun init(app: ZincApplication) {
        appRef = app
        if (initialized) return
        initialized = true
        val store = app.queues.store(QueueKind.MUSIC)
        storeObserverJob = scope.launch {
            store.state.collect { load ->
                if (service != null) return@collect
                when (load) {
                    is QueueLoad.Ready -> publish(MusicLogic.restoredState(load.queue))
                    is QueueLoad.Loading -> Unit
                    is QueueLoad.Failed -> _state.value = MusicUiState(phase = MusicUiState.Phase.IDLE)
                }
            }
        }
    }

    fun remember(tracks: List<LocalTrack>) {
        if (tracks.isEmpty()) return
        for (track in tracks) {
            trackMeta[track.id] = TrackMeta(
                artist = track.artist,
                album = track.album,
                albumId = track.albumId,
            )
        }
        val current = _state.value
        val item = current.item ?: return
        val enriched = enrich(current)
        if (enriched != current) {
            _state.value = enriched
            service?.onTrackMetadataUpdated(item.mediaId)
        }
    }

    fun playTracks(ctx: Context, tracks: List<LocalTrack>, startIndex: Int, shuffle: Boolean) {
        if (tracks.isEmpty()) return
        val app = resolveApp(ctx) ?: return
        init(app)
        remember(tracks)

        val validStart = startIndex in tracks.indices
        val ordered = if (shuffle) {
            MusicLogic.shuffled(tracks, System.nanoTime(), if (validStart) startIndex else null)
        } else {
            tracks
        }
        val desiredIndex = when {
            shuffle -> 0
            validStart -> startIndex
            else -> 0
        }
        val bounded = if (ordered.size <= QueueLimits.MAX_ITEMS) {
            ordered to desiredIndex
        } else if (!shuffle && desiredIndex >= QueueLimits.MAX_ITEMS) {
            ordered.drop(desiredIndex).take(QueueLimits.MAX_ITEMS) to 0
        } else {
            ordered.take(QueueLimits.MAX_ITEMS) to desiredIndex
        }
        val queueItems = bounded.first.map { MusicLibrary.toQueueItem(it) }
        val targetIndex = bounded.second.coerceIn(0, queueItems.lastIndex)

        val store = app.queues.store(QueueKind.MUSIC)
        playTracksJob?.cancel()
        playTracksJob = scope.launch {
            var targetEntryId: Long? = null
            val reason = store.updateAwait { q ->
                val cleared = when (val clearRes = QueueOps.clear(q)) {
                    is QueueResult.Ok -> clearRes.queue
                    is QueueResult.Rejected -> if (q.isEmpty) q else return@updateAwait clearRes
                }
                val added = when (val addRes = QueueOps.addAll(cleared, queueItems)) {
                    is QueueResult.Ok -> addRes.queue
                    is QueueResult.Rejected -> return@updateAwait addRes
                }
                val entryId = added.items.getOrNull(targetIndex)?.entryId
                targetEntryId = entryId
                if (entryId != null && added.current?.entryId != entryId) {
                    QueueOps.select(added, entryId)
                } else {
                    QueueResult.Ok(added)
                }
            }
            if (reason == null) {
                service?.resetErrorCount()
                playQueue(app, targetEntryId)
            } else {
                publish(
                    MusicUiState(
                        phase = MusicUiState.Phase.ERROR,
                        error = "Couldn't load your Music queue",
                        repeat = store.queue.repeat,
                    )
                )
            }
        }
    }

    fun playQueue(ctx: Context, entryId: Long? = null) {
        val attached = service
        if (attached != null && pendingBuffer.isEmpty) {
            attached.playQueue(entryId)
            return
        }
        val appCtx = ctx.applicationContext ?: ctx
        resolveApp(appCtx)
        pendingBuffer.enqueuePlayQueue(entryId)
        if (!startInFlight) {
            startServiceForPending(appCtx, MusicService.ACTION_PLAY_QUEUE, entryId)
        }
    }

    suspend fun addToQueue(tracks: List<LocalTrack>): String? {
        if (tracks.isEmpty()) return null
        remember(tracks)
        val store = musicStore() ?: return LOAD_FAILED_MESSAGE
        val items = tracks.map { MusicLibrary.toQueueItem(it) }
        return queueErrorMessage(store.updateAwait { QueueOps.addAll(it, items) })
    }

    suspend fun playNext(tracks: List<LocalTrack>): String? {
        if (tracks.isEmpty()) return null
        remember(tracks)
        val store = musicStore() ?: return LOAD_FAILED_MESSAGE
        val items = tracks.map { MusicLibrary.toQueueItem(it) }
        val reason = store.updateAwait { q ->
            if (q.items.size + items.size > QueueLimits.MAX_ITEMS) {
                return@updateAwait QueueResult.Rejected(QueueResult.Reason.QUEUE_FULL)
            }
            if (q.isEmpty) {
                return@updateAwait QueueOps.addAll(q, items)
            }
            var cur = q
            for (item in items.asReversed()) {
                when (val res = QueueOps.playNext(cur, item)) {
                    is QueueResult.Ok -> cur = res.queue
                    is QueueResult.Rejected -> return@updateAwait res
                }
            }
            QueueResult.Ok(cur)
        }
        return queueErrorMessage(reason)
    }

    fun togglePlayPause(ctx: Context) {
        val attached = service
        if (attached != null && pendingBuffer.isEmpty) {
            attached.togglePlayPause()
            return
        }
        val appCtx = ctx.applicationContext ?: ctx
        resolveApp(appCtx)
        pendingBuffer.enqueueToggle()
        if (!startInFlight) {
            startServiceForPending(appCtx, MusicService.ACTION_TOGGLE)
        }
    }

    fun seekTo(ms: Long) {
        val clamped = ms.coerceAtLeast(0L)
        val attached = service
        if (attached != null && pendingBuffer.isEmpty) {
            attached.seekTo(clamped)
            return
        }
        if (startInFlight || attached != null) {
            pendingBuffer.enqueueSeekTo(clamped)
            return
        }
        val store = musicStore() ?: return
        if (_state.value.phase == MusicUiState.Phase.RESTORED) {
            store.update { QueueOps.setPosition(it, clamped) }
        }
    }

    fun next() {
        val attached = service
        if (attached != null && pendingBuffer.isEmpty) {
            attached.next()
            return
        }
        if (startInFlight || attached != null) {
            pendingBuffer.enqueueNext()
            return
        }
        val app = appRef ?: return
        pendingBuffer.enqueueNext()
        startServiceForPending(app, MusicService.ACTION_NEXT)
    }

    fun previous() {
        val attached = service
        if (attached != null && pendingBuffer.isEmpty) {
            attached.previous()
            return
        }
        if (startInFlight || attached != null) {
            pendingBuffer.enqueuePrevious()
            return
        }
        val app = appRef ?: return
        pendingBuffer.enqueuePrevious()
        startServiceForPending(app, MusicService.ACTION_PREVIOUS)
    }

    fun setRepeat(mode: RepeatMode) {
        val attached = service
        if (attached != null) {
            attached.setRepeat(mode)
            return
        }
        musicStore()?.update { QueueOps.setRepeat(it, mode) }
    }

    fun stop() {
        val attached = service
        if (attached != null && pendingBuffer.isEmpty) {
            attached.stopPlayback()
            return
        }
        if (startInFlight || attached != null) {
            pendingBuffer.enqueueStop()
        }
    }

    internal fun attach(s: MusicService) {
        service = s
        startInFlight = false
    }

    internal fun detach(s: MusicService) {
        if (service === s) {
            service = null
            startInFlight = false
            pendingBuffer.clear()
        }
    }

    internal fun drainPendingTo(svc: MusicService) {
        val batch = pendingBuffer.drain()
        if (batch.commands.isEmpty()) return
        val lastPlayIndex = batch.commands.indexOfLast {
            it is PendingMusicCommand.PlayQueue ||
                it is PendingMusicCommand.Toggle ||
                it is PendingMusicCommand.Next ||
                it is PendingMusicCommand.Previous
        }
        val finalPlayWhenReady = batch.intendedPlay ?: true
        val hasSkips = batch.commands.any {
            it is PendingMusicCommand.Next || it is PendingMusicCommand.Previous
        }
        batch.commands.forEachIndexed { idx, cmd ->
            val isOnlyStart = idx == lastPlayIndex &&
                (cmd is PendingMusicCommand.PlayQueue || cmd is PendingMusicCommand.Toggle) &&
                !hasSkips
            when (cmd) {
                is PendingMusicCommand.PlayQueue ->
                    svc.playQueue(cmd.entryId, playWhenReady = if (isOnlyStart) finalPlayWhenReady else true)
                PendingMusicCommand.Toggle ->
                    if (isOnlyStart) {
                        svc.playQueue(null, playWhenReady = finalPlayWhenReady)
                    } else {
                        svc.togglePlayPause()
                    }
                PendingMusicCommand.Next -> svc.next()
                PendingMusicCommand.Previous -> svc.previous()
                is PendingMusicCommand.SeekTo -> svc.seekTo(cmd.ms)
                PendingMusicCommand.Stop -> svc.stopPlayback()
            }
        }
        if (batch.intendedPlay == false &&
            batch.commands.lastOrNull() !is PendingMusicCommand.Stop &&
            hasSkips
        ) {
            svc.pauseAfterStart()
        }
    }

    internal fun publish(state: MusicUiState) {
        _state.value = enrich(state)
    }

    internal fun metaFor(mediaId: Long): TrackMeta? = trackMeta[mediaId]

    private fun enrich(state: MusicUiState): MusicUiState {
        val item = state.item ?: return state
        val meta = trackMeta[item.mediaId] ?: return state
        val artist = state.artist ?: meta.artist.takeIf { it.isNotBlank() }
        val album = state.album ?: meta.album.takeIf { it.isNotBlank() }
        val albumId = if (state.albumId > 0L) state.albumId else meta.albumId
        return if (artist == state.artist && album == state.album && albumId == state.albumId) {
            state
        } else {
            state.copy(artist = artist, album = album, albumId = albumId)
        }
    }

    private fun resolveApp(ctx: Context): ZincApplication? {
        appRef?.let { return it }
        val app = ctx.applicationContext as? ZincApplication ?: return null
        appRef = app
        return app
    }

    private fun startServiceForPending(appCtx: Context, action: String, entryId: Long? = null) {
        startInFlight = true
        val intent = MusicService.intent(
            context = appCtx,
            action = action,
            entryId = entryId,
            foreground = true,
            controllerStart = true,
        )
        try {
            ContextCompat.startForegroundService(appCtx, intent)
        } catch (_: Exception) {
            startInFlight = false
            pendingBuffer.clear()
            publishBackgroundStartError()
        }
    }

    private fun publishBackgroundStartError() {
        val cur = _state.value
        val repeat = musicStore()?.queue?.repeat ?: cur.repeat
        publish(
            cur.copy(
                phase = MusicUiState.Phase.ERROR,
                error = BG_START_ERROR_MESSAGE,
                repeat = repeat,
            )
        )
    }

    private fun musicStore(): QueueStore? = appRef?.queues?.store(QueueKind.MUSIC)

    private fun queueErrorMessage(reason: QueueResult.Reason?): String? = when (reason) {
        null, QueueResult.Reason.NO_CHANGE -> null
        QueueResult.Reason.QUEUE_FULL -> QUEUE_FULL_MESSAGE
        QueueResult.Reason.LOAD_FAILED -> LOAD_FAILED_MESSAGE
        else -> "This song can't be queued"
    }

    private const val QUEUE_FULL_MESSAGE = "Queue is full (2,000 songs)"
    private const val LOAD_FAILED_MESSAGE = "Couldn't load your Music queue"
    private const val BG_START_ERROR_MESSAGE = "Playback couldn't continue in the background."
}
