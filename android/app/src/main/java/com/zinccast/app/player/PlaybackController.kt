package com.zinccast.app.player

import android.content.Context
import android.media.MediaCodecList
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.os.Build
import android.os.SystemClock
import android.util.Log
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.TrackSelectionOverride
import androidx.media3.common.Tracks
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.analytics.AnalyticsListener
import androidx.media3.exoplayer.source.LoadEventInfo
import androidx.media3.exoplayer.source.MediaLoadData
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Owns one ExoPlayer and everything around a playback session: opening an item, stage-accurate
 * failure handling, bounded recovery, stall detection, decoder fallback, unsupported-track
 * detection and diagnostics. The UI only renders [state].
 *
 * Sessions: every [open] starts a new session number. Pending work for an older session
 * (item preparation, a scheduled retry) is cancelled, and Media3 releases the previous media
 * source and its loads when the item is replaced, so a channel switch never overlaps two
 * streams on one player. Main thread only.
 */
@OptIn(UnstableApi::class)
class PlaybackController(
    private val context: Context,
    private val scope: CoroutineScope,
    options: ZincPlayers.Options = ZincPlayers.Options(),
    private val stallLimitMs: Long = 30_000,
) {
    enum class Phase { IDLE, OPENING, BUFFERING, PLAYING, PAUSED, RECONNECTING, WAITING_FOR_NETWORK, FAILED, ENDED }

    data class UiState(
        val session: Int = 0,
        val phase: Phase = Phase.IDLE,
        /** The one buffering signal the screen shows ([BufferingIndicator]); set by [publish] only. */
        val buffering: Boolean = false,
        /** Short status for the chip ("Reconnecting (1 of 3)…", "Offline…"), or null. Plain buffering has none. */
        val status: String? = null,
        /** A lasting, non-fatal notice (sound only). */
        val notice: String? = null,
        val failure: PlaybackFailure.Failure? = null,
        val isLive: Boolean = false,
        val seekable: Boolean = false,
        val chapters: List<MatroskaIndex.Chapter> = emptyList(),
        val tracksVersion: Int = 0,
    )

    data class MediaInfoSnapshot(
        val video: Format?,
        val audio: Format?,
        val containerMime: String?,
        val videoDecoder: String?,
        val audioDecoder: String?,
        /** Why playback keeps pausing to load, when the source is measurably too slow. */
        val slowSource: String? = null,
    )

    private val headers = ZincPlayers.HeaderHolder()
    private val decoders = ZincPlayers.DecoderExclusions()
    private val transfer = ZincPlayers.TransferClock()
    val subtitleOffset = SubtitleOffset()
    val player: ExoPlayer = ZincPlayers.build(
        context,
        options,
        headers,
        decoders,
        transfer,
        subtitleOffset = subtitleOffset,
    )

    private val _state = MutableStateFlow(UiState())
    val state: StateFlow<UiState> = _state.asStateFlow()

    var request: PlaybackRequest? = null; private set
    var stats: PlaybackStats? = null; private set
    /** Diagnostics of finished sessions (most recent last), for tests and the log. */
    val history = ArrayList<org.json.JSONObject>()

    private var session = 0
    private var prepareJob: Job? = null
    private var retryJob: Job? = null
    private val recovery = RecoveryPolicy()
    private val stall = StallDetector(stallLimitMs)
    private var released = false
    /** Start position and play state requested by the latest [open]; reused by [reopenWithSubtitles] while opening. */
    private var pendingStartMs = C.TIME_UNSET
    private var pendingPlayWhenReady = true
    private var trackNotice: String? = null
    /** Set when a track type was switched off after its decoder failed; lasts for the session. */
    private var fallbackNotice: String? = null
    /** Video switched off because its decoder failed in this session; [setVideoSuspended] must not undo it. */
    private var videoFailed = false
    /** Video switched off while only the sound plays (the screen is away). */
    private var videoSuspended = false
    /** Paused because Android refused or took the sound, not by the person. */
    private var refusedSound = false

    private val connectivity = context.getSystemService(ConnectivityManager::class.java)
    private val netCallback = object : ConnectivityManager.NetworkCallback() {
        override fun onAvailable(network: Network) {
            scope.launch { if (_state.value.phase == Phase.WAITING_FOR_NETWORK) reprepare("network back") }
        }
    }

    init {
        player.setSeekParameters(ZincPlayers.NEARBY)
        player.addListener(object : Player.Listener {
            override fun onPlaybackStateChanged(playbackState: Int) = onStateChanged()
            override fun onIsPlayingChanged(isPlaying: Boolean) = onStateChanged()
            override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) {
                refusedSound = !playWhenReady && reason == Player.PLAY_WHEN_READY_CHANGE_REASON_AUDIO_FOCUS_LOSS
                publish(_state.value)
            }
            override fun onPlayerError(error: PlaybackException) = handleError(error)
            override fun onTracksChanged(tracks: Tracks) {
                assessTracks(tracks)
                publish(_state.value.copy(tracksVersion = _state.value.tracksVersion + 1))
            }
        })
        player.addAnalyticsListener(object : AnalyticsListener {
            override fun onRenderedFirstFrame(eventTime: AnalyticsListener.EventTime, output: Any, renderTimeMs: Long) {
                val s = stats ?: return
                val first = s.firstFrameMs < 0
                s.onFirstFrame(SystemClock.elapsedRealtime())
                if (first) log("first_frame", s)
            }
            override fun onLoadCompleted(eventTime: AnalyticsListener.EventTime, load: LoadEventInfo, data: MediaLoadData) {
                val s = stats ?: return
                if (data.dataType == C.DATA_TYPE_MANIFEST && s.manifestMs < 0) s.manifestMs = load.loadDurationMs
                if (data.dataType == C.DATA_TYPE_MEDIA) {
                    val media = if (data.mediaStartTimeMs != C.TIME_UNSET && data.mediaEndTimeMs != C.TIME_UNSET) data.mediaEndTimeMs - data.mediaStartTimeMs else -1
                    s.onSegment(load.loadDurationMs, load.bytesLoaded, media)
                    data.trackFormat?.bitrate?.takeIf { it > 0 }?.let { s.bitrateBps = it.toLong() }
                }
            }
            override fun onVideoDecoderInitialized(e: AnalyticsListener.EventTime, name: String, ts: Long, d: Long) { stats?.videoDecoder = name }
            override fun onAudioDecoderInitialized(e: AnalyticsListener.EventTime, name: String, ts: Long, d: Long) { stats?.audioDecoder = name }
        })
        runCatching { connectivity?.registerDefaultNetworkCallback(netCallback) }
        scope.launch {
            while (isActive && !released) { tick(); delay(1_000) }
        }
    }

    /** Opens [req]. Replaces whatever was playing; nothing of the old session survives unless [keepSubtitleOffset] is true. */
    fun open(
        req: PlaybackRequest,
        startAtMs: Long = C.TIME_UNSET,
        playWhenReady: Boolean = true,
        keepSubtitleOffset: Boolean = false,
    ) {
        check(!released)
        endSession()
        session++
        val mySession = session
        request = req
        pendingStartMs = startAtMs
        pendingPlayWhenReady = playWhenReady
        recovery.reset()
        trackNotice = null
        fallbackNotice = null
        videoFailed = false
        if (!keepSubtitleOffset) subtitleOffset.reset()
        // Track types disabled or overridden for the previous item must not carry over to this one;
        // preferred audio/text languages remain intact.
        player.trackSelectionParameters = player.trackSelectionParameters.buildUpon()
            .setTrackTypeDisabled(C.TRACK_TYPE_AUDIO, false)
            .setTrackTypeDisabled(C.TRACK_TYPE_VIDEO, videoSuspended)
            .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, false)
            .clearOverridesOfType(C.TRACK_TYPE_AUDIO)
            .clearOverridesOfType(C.TRACK_TYPE_TEXT)
            .build()
        val now = SystemClock.elapsedRealtime()
        stats = PlaybackStats(mySession, sourceId(req.url), protocolOf(req.url, StreamType.fromUrl(req.url)), now)
        stall.onNotBuffering(); stall.onBuffering(now)
        transfer.lastBytesAtMs.set(now)
        headers.picked.set(req.url)
        publish(UiState(session = mySession, phase = Phase.OPENING))
        player.stop()
        prepareJob = scope.launch {
            val item = ZincPlayers.prepareItem(context, req)
            if (mySession != session || released) return@launch
            stats?.let { it.protocol = protocolOf(req.url, item.localConfiguration?.mimeType) }
            if (!ZincPlayers.canRead(item)) {
                // The item before must go: "Try again" would play it, and its place would be saved for this one.
                player.clearMediaItems()
                fail(PlaybackFailure.UNKNOWN_KIND)
                return@launch
            }
            headers.headers = req.headers
            player.setMediaItem(item, if (startAtMs != C.TIME_UNSET && startAtMs > 0) startAtMs else C.TIME_UNSET)
            player.playWhenReady = playWhenReady
            player.prepare()
            publish(_state.value.copy(chapters = ZincPlayers.chaptersOf(item)))
        }
    }

    /** "Try again" after a failure: fresh attempt budget, same item, same position. */
    fun retry() {
        val req = request ?: return
        if (_state.value.phase == Phase.FAILED && player.currentMediaItem == null) { open(req); return }
        recovery.reset()
        reprepare("user retry")
        player.playWhenReady = true
    }

    /**
     * Applies preferred audio and text languages to the player's track selection parameters
     * without clearing any disabled-type fallback state.
     */
    fun applyLanguagePreferences(audio: List<String>, text: String?) {
        if (released) return
        player.trackSelectionParameters = player.trackSelectionParameters.buildUpon()
            .setPreferredAudioLanguages(*audio.toTypedArray())
            .setPreferredTextLanguages(*listOfNotNull(text).toTypedArray())
            .build()
    }

    /**
     * Selects a specific track in place without re-preparing. Returns `false` if the indices,
     * track type, or device support check fail.
     */
    fun selectTrack(type: Int, groupIndex: Int, trackIndex: Int): Boolean {
        if (released) return false
        val groups = player.currentTracks.groups
        if (groupIndex !in groups.indices) return false
        val group = groups[groupIndex]
        if (group.type != type) return false
        if (trackIndex !in 0 until group.length) return false
        if (!group.isTrackSupported(trackIndex)) return false
        player.trackSelectionParameters = player.trackSelectionParameters.buildUpon()
            .setOverrideForType(TrackSelectionOverride(group.mediaTrackGroup, trackIndex))
            .setTrackTypeDisabled(type, false)
            .build()
        return true
    }

    /**
     * Stops ([suspended]) or resumes decoding the picture while the sound goes on. Kept across items;
     * a video track that is off because its decoder failed stays off.
     */
    fun setVideoSuspended(suspended: Boolean) {
        videoSuspended = suspended
        if (released) return
        player.trackSelectionParameters = player.trackSelectionParameters.buildUpon()
            .setTrackTypeDisabled(C.TRACK_TYPE_VIDEO, suspended || videoFailed)
            .build()
    }

    /** Disables subtitle/text rendering without re-preparing. */
    fun disableText() {
        if (released) return
        player.trackSelectionParameters = player.trackSelectionParameters.buildUpon()
            .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, true)
            .build()
    }

    fun isTextDisabled(): Boolean =
        C.TRACK_TYPE_TEXT in player.trackSelectionParameters.disabledTrackTypes

    /**
     * Re-opens the current non-live item with updated side-loaded [subtitles] at the current
     * position, preserving [subtitleOffset] and language preferences.
     */
    fun reopenWithSubtitles(subtitles: List<SideSubtitle>) {
        if (released) return
        val req = request ?: return
        if (player.isCurrentMediaItemLive) return
        // While the item is still being opened the player holds nothing useful (or the previous
        // item): reuse the start and play state that open asked for.
        val opening = player.currentMediaItem?.mediaId != req.url || player.playbackState == Player.STATE_IDLE
        open(
            req.copy(subtitles = subtitles),
            startAtMs = if (opening) pendingStartMs else player.currentPosition,
            playWhenReady = if (opening) pendingPlayWhenReady else player.playWhenReady,
            keepSubtitleOffset = true,
        )
    }

    /**
     * Stage B: manual video decoder. [name] must come from [installedVideoDecoders] (null =
     * automatic). The item is prepared again at the same position with the same subtitles.
     */
    fun preferVideoDecoder(mime: String, name: String?) {
        if (released) return
        decoders.prefer(mime, name)
        val req = request ?: return
        reopenWithSubtitles(req.subtitles)
    }

    fun preferredVideoDecoder(mime: String): String? = decoders.preferredFor(mime)

    /** Returns a snapshot of the active video/audio formats, container MIME, and decoders. Main thread only. */
    fun mediaInfo(): MediaInfoSnapshot = MediaInfoSnapshot(
        video = player.videoFormat,
        audio = player.audioFormat,
        containerMime = player.currentMediaItem?.localConfiguration?.mimeType
            ?: player.videoFormat?.containerMimeType,
        videoDecoder = stats?.videoDecoder,
        audioDecoder = stats?.audioDecoder,
        slowSource = slowSource(),
    )

    fun release() {
        if (released) return
        endSession()
        released = true
        runCatching { connectivity?.unregisterNetworkCallback(netCallback) }
        player.release()
    }

    // ------------------------------------------------------------------------------ events

    private fun onStateChanged() {
        val s = stats ?: return
        val now = SystemClock.elapsedRealtime()
        val cur = _state.value
        if (cur.phase == Phase.FAILED || cur.phase == Phase.RECONNECTING || cur.phase == Phase.WAITING_FOR_NETWORK) {
            if (player.playbackState != Player.STATE_READY) { publish(cur); return }
        }
        val phase = when (player.playbackState) {
            Player.STATE_READY -> { s.onReady(now); stall.onNotBuffering(); if (player.isPlaying) Phase.PLAYING else Phase.PAUSED }
            Player.STATE_BUFFERING -> { s.onBuffering(now); stall.onBuffering(now); if (cur.phase == Phase.OPENING) Phase.OPENING else Phase.BUFFERING }
            Player.STATE_ENDED -> { stall.onNotBuffering(); Phase.ENDED }
            else -> { publish(cur); return }
        }
        publish(cur.copy(
            phase = phase,
            status = if (phase == Phase.ENDED && player.isCurrentMediaItemLive) "The broadcast ended" else null,
            failure = null,
            isLive = player.isCurrentMediaItemLive,
            seekable = player.isCurrentMediaItemSeekable,
            notice = combinedNotice(),
        ))
    }

    private fun handleError(e: PlaybackException) {
        val s = stats
        val failure = PlaybackFailure.classify(e, offline = !isOnline(), phoneFile = request?.url?.let(PlayerLinks::isPhoneFile) == true)
        s?.errorCategory = failure.category.name; s?.errorDetail = failure.detail
        Log.w(TAG, "error session=$session ${failure.category} ${failure.detail}")

        // The phone's sound decoder failed: the app's own one takes over, if it knows the format.
        if (failure.category == PlaybackFailure.Category.DECODER_FAILED || failure.category == PlaybackFailure.Category.CODEC_UNSUPPORTED) {
            val mime = (e as? androidx.media3.exoplayer.ExoPlaybackException)?.rendererFormat?.sampleMimeType
            if (decoders.useOwnSoundDecoder(mime)) {
                s?.recoveries = (s?.recoveries ?: 0) + 1
                Log.i(TAG, "own sound decoder session=$session ($mime)")
                publish(_state.value.copy(phase = Phase.RECONNECTING, status = null, failure = null))
                reprepare("own sound decoder")
                return
            }
        }
        // One track type can't be decoded but the other can: keep playing what works and say so
        // (measured: 4TV News, MP2 audio decoder fails to start → whole channel used to fail).
        if (failure.category == PlaybackFailure.Category.DECODER_FAILED || failure.category == PlaybackFailure.Category.CODEC_UNSUPPORTED) {
            val mime = (e as? androidx.media3.exoplayer.ExoPlaybackException)?.rendererFormat?.sampleMimeType
            val type = androidx.media3.common.MimeTypes.getTrackType(mime)
            val other = if (type == C.TRACK_TYPE_AUDIO) C.TRACK_TYPE_VIDEO else C.TRACK_TYPE_AUDIO
            val params = player.trackSelectionParameters
            if ((type == C.TRACK_TYPE_AUDIO || type == C.TRACK_TYPE_VIDEO) && type !in params.disabledTrackTypes &&
                other !in params.disabledTrackTypes && player.currentTracks.containsType(other)) {
                if (type == C.TRACK_TYPE_VIDEO) videoFailed = true
                val name = PlaybackFailure.codecName(mime!!)
                fallbackNotice = if (type == C.TRACK_TYPE_AUDIO) "No sound: this phone's decoder for $name couldn't start."
                    else "Sound only: this phone's decoder for $name couldn't start."
                s?.recoveries = (s?.recoveries ?: 0) + 1
                Log.i(TAG, "track fallback session=$session disabled=${if (type == C.TRACK_TYPE_AUDIO) "audio" else "video"} ($mime)")
                player.trackSelectionParameters = params.buildUpon().setTrackTypeDisabled(type, true).build()
                publish(_state.value.copy(phase = Phase.RECONNECTING, status = null, failure = null, notice = combinedNotice()))
                reprepare("track fallback")
                return
            }
        }
        // A decoder that failed while another one exists for the format: use the other one.
        if (failure.category == PlaybackFailure.Category.DECODER_FAILED || failure.category == PlaybackFailure.Category.CODEC_UNSUPPORTED) {
            val name = decoders.excludeFailed(e)
            if (name != null) {
                s?.recoveries = (s?.recoveries ?: 0) + 1
                Log.i(TAG, "decoder fallback session=$session excluded=$name")
                publish(_state.value.copy(phase = Phase.RECONNECTING, status = "Trying another decoder…", failure = null))
                reprepare("decoder fallback")
                return
            }
        }
        val played = (s?.firstFrameMs ?: -1) >= 0 || player.currentPosition > 0
        when (val d = recovery.decide(failure, hasPlayed = played, live = player.isCurrentMediaItemLive)) {
            is RecoveryPolicy.Decision.RetryIn -> {
                s?.recoveries = (s?.recoveries ?: 0) + 1
                if (failure.category == PlaybackFailure.Category.PHONE_BUSY) {
                    // At once: a player that stands still is given up when the screen goes (DL-41).
                    val wanted = player.playWhenReady
                    publish(_state.value.copy(phase = Phase.RECONNECTING, status = null, failure = null))
                    reprepare("the phone was busy")
                    if (wanted) goOnOnceAllowed()
                    return
                }
                val text = if (failure.category == PlaybackFailure.Category.BEHIND_LIVE) "Rejoining live…"
                    else "Reconnecting (${d.attempt} of ${d.of})…"
                publish(_state.value.copy(phase = Phase.RECONNECTING, status = text, failure = null))
                val my = session
                retryJob?.cancel()
                retryJob = scope.launch {
                    delay(d.delayMs)
                    if (my != session || released) return@launch
                    if (failure.category == PlaybackFailure.Category.BEHIND_LIVE) player.seekToDefaultPosition()
                    reprepare("auto ${d.attempt}")
                }
            }
            RecoveryPolicy.Decision.WaitForNetwork ->
                publish(_state.value.copy(phase = Phase.WAITING_FOR_NETWORK, status = "Offline. Waiting for a connection…", failure = null))
            RecoveryPolicy.Decision.GiveUp -> fail(failure)
        }
    }

    /**
     * Android 15 gives the sound only to an app in front or one with a service in the foreground. Right
     * after Home there is neither for a moment, and the player that begins again is refused. What the
     * person paused in the meantime stays paused.
     */
    private fun goOnOnceAllowed() {
        val my = session
        retryJob?.cancel()
        retryJob = scope.launch {
            repeat(20) { n ->
                delay(250)
                if (my != session || released) return@launch
                if (player.playWhenReady) { if (n >= 8) return@launch } // the refusal may come a moment later
                else if (refusedSound) { Log.i(TAG, "asks for the sound again session=$session"); player.play() }
                else return@launch
            }
        }
    }

    private fun fail(f: PlaybackFailure.Failure) {
        stats?.let { it.errorCategory = f.category.name; it.errorDetail = f.detail; log("failed", it) }
        retryJob?.cancel()
        publish(_state.value.copy(phase = Phase.FAILED, status = null, failure = f))
    }

    private fun assessTracks(tracks: Tracks) {
        if (tracks.groups.isEmpty()) return
        val infos = ArrayList<PlaybackFailure.TrackInfo>()
        for (g in tracks.groups) for (i in 0 until g.length) {
            val f = g.getTrackFormat(i)
            infos += PlaybackFailure.TrackInfo(g.type, f.sampleMimeType, g.isTrackSupported(i, /* allowExceedsCapabilities = */ true),
                protected = f.drmInitData != null)
            when (g.type) {
                C.TRACK_TYPE_VIDEO -> if (g.isTrackSelected(i) || stats?.videoCodec == null) stats?.videoCodec = f.codecs ?: f.sampleMimeType
                C.TRACK_TYPE_AUDIO -> if (g.isTrackSelected(i) || stats?.audioCodec == null) stats?.audioCodec = f.codecs ?: f.sampleMimeType
            }
            if (f.containerMimeType != null) stats?.container = f.containerMimeType
        }
        when (val v = PlaybackFailure.assessTracks(infos)) {
            is PlaybackFailure.TrackVerdict.Unplayable -> { player.stop(); fail(v.failure) }
            is PlaybackFailure.TrackVerdict.Partial -> { trackNotice = v.message; publish(_state.value.copy(notice = combinedNotice())) }
            PlaybackFailure.TrackVerdict.Ok -> { trackNotice = null; publish(_state.value.copy(notice = combinedNotice())) }
        }
    }

    private fun combinedNotice(): String? =
        listOfNotNull(fallbackNotice, trackNotice).joinToString("\n").ifEmpty { null }

    /** Shown in Media info, never over the picture. */
    private fun slowSource(): String? {
        val s = stats
        return when {
            s == null || s.rebuffers < 1 || !s.sourceSlowerThanStream -> null
            s.medianRealTimePercent >= 80 ->
                "The channel's server is slow: each part of the stream takes ${s.medianRealTimePercent}% of its playing time to download, so playback pauses to buffer."
            else -> "The channel's server is sending ${mbps(s.medianThroughputKbps * 1000)} for a ${mbps(s.bitrateBps)} stream, so it keeps buffering."
        }
    }

    private fun mbps(bps: Long) = "%.1f Mbit/s".format(bps / 1_000_000.0)

    private fun tick() {
        val s = stats ?: return
        val now = SystemClock.elapsedRealtime()
        val st = _state.value
        if (player.playbackState == Player.STATE_READY && player.isPlaying) {
            recovery.onHealthy(now)
            if (player.isCurrentMediaItemLive) s.liveOffsetMs = player.currentLiveOffset.takeIf { it != C.TIME_UNSET } ?: -1
        }
        if (st.phase == Phase.BUFFERING || st.phase == Phase.OPENING) {
            // Network bytes are the progress signal (covers HLS segments and progressive loads).
            val local = request?.url?.let { it.startsWith("content:") || it.startsWith("file:") } == true
            if (!local) {
                if (transfer.lastBytesAtMs.get() > now - 1_500) stall.onProgress(now)
                if (stall.stalled(now)) {
                    stall.onNotBuffering()
                    handleError(PlaybackException("stalled", null, PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT)
                        .also { s.errorDetail = "no media data for ${stallLimitMs / 1000} s" })
                }
            }
        }
    }

    private fun reprepare(reason: String) {
        if (released) return
        Log.i(TAG, "reprepare session=$session reason=$reason")
        val now = SystemClock.elapsedRealtime()
        stall.onNotBuffering(); stall.onBuffering(now)
        transfer.lastBytesAtMs.set(now)
        publish(_state.value.copy(phase = if (_state.value.phase == Phase.FAILED) Phase.OPENING else _state.value.phase,
            failure = null))
        if (player.playbackState != Player.STATE_IDLE) player.stop()
        // Play or pause stays as the person (or a lost audio focus) left it: a recovery never starts sound.
        player.prepare()
    }

    private fun endSession() {
        prepareJob?.cancel(); retryJob?.cancel()
        stats?.let { log("session_end", it) }
    }

    private fun isOnline(): Boolean {
        val cm = connectivity ?: return true
        val caps = cm.getNetworkCapabilities(cm.activeNetwork) ?: return false
        return caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
    }

    private fun publish(s: UiState) {
        val opening = s.phase == Phase.OPENING && player.playbackState == Player.STATE_IDLE
        _state.value = s.copy(buffering = BufferingIndicator.visible(
            engineBuffering = player.playbackState == Player.STATE_BUFFERING,
            opening = opening,
            playWhenReady = if (opening) pendingPlayWhenReady else player.playWhenReady,
            failed = s.phase == Phase.FAILED,
        ))
    }

    private fun log(event: String, s: PlaybackStats) {
        val j = s.toJson().put("event", event)
        if (event == "session_end" || event == "failed") { history += j; if (history.size > 50) history.removeAt(0) }
        Log.i(TAG, j.toString())
    }

    /** A decoder the phone reports for a video format (manual decoder choice, PR-20). */
    data class DecoderOption(val name: String, val hardware: Boolean, val softwareOnly: Boolean)

    companion object {
        const val TAG = "ZincPlayback"

        /**
         * Decoders installed for [mime], in Media3's preference order. Only what MediaCodecList
         * reports is ever offered, so a choice can never name a decoder the phone doesn't have.
         */
        @androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
        suspend fun installedVideoDecoders(mime: String): List<DecoderOption> = withContext(Dispatchers.Default) {
            try {
                androidx.media3.exoplayer.mediacodec.MediaCodecSelector.DEFAULT
                    .getDecoderInfos(mime, false, false)
                    .map { DecoderOption(it.name, it.hardwareAccelerated, it.softwareOnly) }
                    .distinctBy { it.name }
            } catch (_: Exception) {
                emptyList()
            }
        }

        /**
         * Returns whether the MediaCodec decoder with exact [name] is hardware-accelerated, or
         * `null` for null/blank names, API < 29, unknown codecs, or query errors.
         */
        suspend fun isHardwareDecoder(name: String?): Boolean? {
            if (name.isNullOrBlank() || Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return null
            return withContext(Dispatchers.Default) {
                try {
                    MediaCodecList(MediaCodecList.ALL_CODECS).codecInfos
                        .firstOrNull { it.name == name }
                        ?.isHardwareAccelerated
                } catch (_: Exception) {
                    null
                }
            }
        }
    }
}
