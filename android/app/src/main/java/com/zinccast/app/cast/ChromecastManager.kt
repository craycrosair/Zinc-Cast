package com.zinccast.app.cast

import android.content.Context
import android.util.Log
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import androidx.core.content.ContextCompat
import androidx.mediarouter.media.MediaRouteSelector
import androidx.mediarouter.media.MediaRouter
import com.google.android.gms.cast.Cast
import com.google.android.gms.cast.CastMediaControlIntent
import com.google.android.gms.cast.MediaInfo
import com.google.android.gms.cast.MediaLoadRequestData
import com.google.android.gms.cast.MediaMetadata
import com.google.android.gms.cast.MediaSeekOptions
import com.google.android.gms.cast.MediaStatus
import com.google.android.gms.cast.MediaTrack
import com.google.android.gms.cast.framework.CastContext
import com.google.android.gms.cast.framework.CastSession
import com.google.android.gms.cast.framework.SessionManagerListener
import com.google.android.gms.cast.framework.media.RemoteMediaClient
import com.google.android.gms.common.api.PendingResult
import com.google.android.gms.common.api.Result
import com.zinccast.core.PlaybackState
import com.zinccast.core.PlaybackStatus
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlin.coroutines.resume

/**
 * Chromecast support through the official Google Cast Sender SDK (D-13), next to the Rust DLNA
 * engine. Main-thread only (Cast SDK and MediaRouter requirement).
 *
 * - Availability: [CastContext] is obtained asynchronously; without Google Play services (or with
 *   an outdated Cast module) it fails and Chromecast is simply not offered. DLNA is unaffected.
 * - Discovery: MediaRouter with the Default Media Receiver selector, active only while asked
 *   ([setDiscovery]); results are [devices].
 * - Sessions: one Cast session at a time, driven by the SessionManager (start, resume after the
 *   app restarts, suspend on network loss, end). [Listener] reports every change.
 * - Media: [load] / controls via RemoteMediaClient; [status] maps the receiver state to the same
 *   [PlaybackStatus] model the DLNA engine uses, so the Dock, Remote and notification work for both.
 * Nothing logged here contains titles or URLs.
 */
class ChromecastManager(context: Context) {

    data class Device(val routeId: String, val name: String, val description: String?)

    enum class SessionState { NONE, CONNECTING, CONNECTED, SUSPENDED }

    interface Listener {
        fun onDevicesChanged()
        /** [error] is a user-facing message when the change was a failure. */
        fun onSessionChanged(state: SessionState, deviceName: String?, error: String?)
        fun onStatus(status: PlaybackStatus)
        /** Volume, mute, standby, capabilities or a command's progress changed. */
        fun onRemoteChanged(state: RemoteSessionState)
    }

    /** A load that failed; [userMessage] is a fixed ChromecastMedia text, never receiver or error detail. */
    class LoadException(val userMessage: String) : Exception()

    private val appContext = context.applicationContext ?: context
    private var castContext: CastContext? = null
    private var router: MediaRouter? = null
    private var discovering = false
    private var attachedClient: RemoteMediaClient? = null
    private var attachedReports: DeviceReports? = null
    private var connectingName: String? = null
    private var released = false
    /** True from [connect] until that session starts or fails; a start nobody awaits is dropped. */
    private var awaitingStart = false
    /** Ignores late callbacks of sessions the app already ended or replaced (see [CastSessionGate]). */
    private val gate = CastSessionGate<CastSession>()

    private val main = Handler(Looper.getMainLooper())
    private val remotePort = object : RemoteSession.Port {
        private val deadline = Runnable { remote.onDeadline() }
        override fun send(ticket: RemoteSession.Ticket) = sendCommand(ticket)
        override fun refresh() { client()?.requestStatus() }
        override fun schedule(delayMs: Long) { main.removeCallbacks(deadline); main.postDelayed(deadline, delayMs) }
    }
    private val remote: RemoteSession = RemoteSession(remotePort, SystemClock::elapsedRealtime) { listener?.onRemoteChanged(it) }

    /** What the remote shows about the Chromecast itself (volume, mute, standby, capabilities, pending commands). */
    val remoteState: RemoteSessionState get() = remote.state

    var listener: Listener? = null

    /** Null until the Cast framework is ready; false when it can't be used on this phone. */
    var available: Boolean? = null
        private set

    var sessionState: SessionState = SessionState.NONE
        private set

    private val selector: MediaRouteSelector = MediaRouteSelector.Builder()
        .addControlCategory(CastMediaControlIntent.categoryForCast(CastMediaControlIntent.DEFAULT_MEDIA_RECEIVER_APPLICATION_ID))
        .build()

    /** Starts obtaining the Cast framework. Safe to call more than once. */
    fun init() {
        if (available != null || castContext != null) return
        try {
            CastContext.getSharedInstance(appContext, ContextCompat.getMainExecutor(appContext))
                .addOnSuccessListener { ctx -> onCastReady(ctx) }
                .addOnFailureListener { e ->
                    Log.w(TAG, "Chromecast unavailable: ${e.javaClass.simpleName}")
                    available = false
                    listener?.onDevicesChanged()
                }
        } catch (e: RuntimeException) {
            // No Google Play services / Cast module on this phone.
            Log.w(TAG, "Chromecast unavailable: ${e.javaClass.simpleName}")
            available = false
        }
    }

    private fun onCastReady(ctx: CastContext) {
        if (released) return // the Activity went away before the framework was ready
        castContext = ctx
        available = true
        router = MediaRouter.getInstance(appContext)
        ctx.sessionManager.addSessionManagerListener(sessionListener, CastSession::class.java)
        // A session resumed from before the app was restarted.
        ctx.sessionManager.currentCastSession?.takeIf { it.isConnected }?.let { s ->
            gate.follow(s)
            attach(s)
            setState(SessionState.CONNECTED, s.castDevice?.friendlyName, null)
        }
        if (discovering) addRouterCallback()
        listener?.onDevicesChanged()
    }

    /** Detaches this manager (Activity destroyed). The Cast session itself keeps running. */
    fun release() {
        released = true
        listener = null
        setDiscovery(false)
        detach()
        main.removeCallbacksAndMessages(null)
        castContext?.sessionManager?.removeSessionManagerListener(sessionListener, CastSession::class.java)
    }

    // ---- Discovery ------------------------------------------------------------------------------

    /** Turns active Chromecast discovery on while the device picker is open. */
    fun setDiscovery(on: Boolean) {
        if (on == discovering) return
        discovering = on
        if (on) addRouterCallback() else router?.removeCallback(routerCallback)
    }

    private fun addRouterCallback() {
        router?.addCallback(selector, routerCallback, MediaRouter.CALLBACK_FLAG_REQUEST_DISCOVERY)
    }

    private val routerCallback = object : MediaRouter.Callback() {
        override fun onRouteAdded(router: MediaRouter, route: MediaRouter.RouteInfo) { listener?.onDevicesChanged() }
        override fun onRouteRemoved(router: MediaRouter, route: MediaRouter.RouteInfo) { listener?.onDevicesChanged() }
        override fun onRouteChanged(router: MediaRouter, route: MediaRouter.RouteInfo) { listener?.onDevicesChanged() }
    }

    /** Chromecasts currently visible on the network (empty when unavailable). */
    fun devices(): List<Device> {
        val r = router ?: return emptyList()
        return r.routes
            .filter { !it.isDefault && !it.isBluetooth && it.isEnabled && it.matchesSelector(selector) }
            .map { Device(it.id, it.name, it.description) }
            .sortedBy { it.name.lowercase() }
    }

    /** Route id of the connected Chromecast, if any. */
    fun connectedRouteId(): String? {
        if (sessionState != SessionState.CONNECTED && sessionState != SessionState.SUSPENDED) return null
        return router?.selectedRoute?.takeIf { !it.isDefault && it.matchesSelector(selector) }?.id
    }

    // ---- Sessions -------------------------------------------------------------------------------

    /**
     * Connects to the Chromecast [routeId]; the outcome arrives through [Listener.onSessionChanged].
     * A session with another Chromecast is ended first (its late callbacks are ignored).
     */
    fun connect(routeId: String): Boolean {
        val r = router ?: return false
        val route = r.routes.firstOrNull { it.id == routeId && it.matchesSelector(selector) } ?: return false
        if (sessionState != SessionState.NONE) endSession(stopCasting = true)
        awaitingStart = true
        connectingName = route.name
        setState(SessionState.CONNECTING, route.name, null)
        r.selectRoute(route)
        return true
    }

    /**
     * Ends the Cast session now, as far as the app is concerned: [isActive] is false on return and
     * the session's later ending/failure callbacks are ignored (no error is reported for an end the
     * user chose). [stopCasting] also stops playback on the Chromecast. The caller updates its UI.
     */
    fun disconnect(stopCasting: Boolean = true) {
        endSession(stopCasting)
        router?.let { it.selectRoute(it.defaultRoute) }
    }

    private fun endSession(stopCasting: Boolean) {
        awaitingStart = false
        gate.dropCurrent(alsoDrop = castContext?.sessionManager?.currentCastSession)
        detach()
        sessionState = SessionState.NONE
        connectingName = null
        castContext?.sessionManager?.endCurrentSession(stopCasting)
    }

    val isConnected: Boolean
        get() = sessionState == SessionState.CONNECTED && client() != null

    /** True while a Chromecast is the cast target (connected, connecting or briefly suspended). */
    val isActive: Boolean
        get() = sessionState != SessionState.NONE

    fun deviceName(): String? =
        castContext?.sessionManager?.currentCastSession?.castDevice?.friendlyName ?: connectingName

    /**
     * IPv4 address of the connected Chromecast, for the phone's media server to serve only it
     * (Batch C2). Null unless a session is connected or the receiver has no IPv4 address; the
     * engine applies its own LAN-peer policy on top.
     */
    fun peerAddress(): String? {
        if (sessionState != SessionState.CONNECTED) return null
        val session = castContext?.sessionManager?.currentCastSession?.takeIf { it.isConnected } ?: return null
        return (session.castDevice?.inetAddress as? java.net.Inet4Address)?.hostAddress
    }

    private val sessionListener = object : SessionManagerListener<CastSession> {
        override fun onSessionStarting(session: CastSession) {
            if (!gate.shouldDeliver(session)) return
            if (dropUnawaited(session)) return
            gate.follow(session)
            setState(SessionState.CONNECTING, deviceName(), null)
        }
        override fun onSessionStarted(session: CastSession, sessionId: String) {
            if (!gate.shouldDeliver(session)) return
            if (dropUnawaited(session)) return
            awaitingStart = false
            gate.follow(session)
            attach(session)
            setState(SessionState.CONNECTED, session.castDevice?.friendlyName, null)
        }
        override fun onSessionStartFailed(session: CastSession, error: Int) {
            if (!gate.shouldDeliver(session)) { gate.finished(session); return }
            gate.finished(session)
            awaitingStart = false
            Log.w(TAG, "Chromecast session start failed: $error")
            detach()
            setState(SessionState.NONE, null, ChromecastMedia.SESSION_FAILED)
        }
        override fun onSessionEnding(session: CastSession) = Unit
        override fun onSessionEnded(session: CastSession, error: Int) {
            if (!gate.shouldDeliver(session)) { gate.finished(session); return }
            gate.finished(session)
            detach()
            setState(SessionState.NONE, null, if (error != 0) ChromecastMedia.SESSION_LOST else null)
        }
        override fun onSessionResuming(session: CastSession, sessionId: String) {
            if (!gate.shouldDeliver(session)) return
            gate.follow(session)
            setState(SessionState.CONNECTING, deviceName(), null)
        }
        override fun onSessionResumed(session: CastSession, wasSuspended: Boolean) {
            if (!gate.shouldDeliver(session)) return
            gate.follow(session)
            attach(session)
            setState(SessionState.CONNECTED, session.castDevice?.friendlyName, null)
        }
        override fun onSessionResumeFailed(session: CastSession, error: Int) {
            if (!gate.shouldDeliver(session)) { gate.finished(session); return }
            gate.finished(session)
            detach()
            setState(SessionState.NONE, null, null)
        }
        override fun onSessionSuspended(session: CastSession, reason: Int) {
            if (!gate.shouldDeliver(session)) return
            remote.suspended()
            setState(SessionState.SUSPENDED, deviceName(), null)
        }
    }

    /**
     * A session starting while the app awaits none (the user cancelled or switched before the SDK
     * created it): drop it and end it instead of reviving "Connecting".
     */
    private fun dropUnawaited(session: CastSession): Boolean {
        if (awaitingStart || gate.followed() === session) return false
        gate.dropCurrent(alsoDrop = session)
        castContext?.sessionManager?.endCurrentSession(true)
        return true
    }

    private fun setState(state: SessionState, name: String?, error: String?) {
        sessionState = state
        if (state == SessionState.CONNECTING) remote.connecting(name)
        if (state == SessionState.NONE || state == SessionState.CONNECTED) connectingName = null
        listener?.onSessionChanged(state, name, error)
    }

    private fun client(): RemoteMediaClient? {
        if (sessionState == SessionState.NONE) return null
        return castContext?.sessionManager?.currentCastSession?.takeIf { it.isConnected && gate.shouldDeliver(it) }?.remoteMediaClient
    }

    private val clientCallback = object : RemoteMediaClient.Callback() {
        override fun onStatusUpdated() {
            attachedReports?.report()
            listener?.onStatus(status())
        }
        override fun onMetadataUpdated() { listener?.onStatus(status()) }
    }
    private val progressListener = RemoteMediaClient.ProgressListener { _, _ -> listener?.onStatus(status()) }

    /**
     * The device's own reports for one session. The callbacks carry no value (volume) or only their
     * own, so each one reads the session afresh; a report of a session left behind changes nothing.
     */
    private inner class DeviceReports(val session: CastSession) : Cast.Listener() {
        override fun onVolumeChanged() = report()
        override fun onStandbyStateChanged(standbyState: Int) = report()
        fun report() = remote.onReading(session, reading(session))
    }

    private fun attach(session: CastSession) {
        if (attachedReports?.session !== session) {
            detachReports()
            attachedReports = DeviceReports(session).also { session.addCastListener(it) }
        }
        val c = session.remoteMediaClient
        if (c != null && attachedClient !== c) {
            detachClient()
            c.registerCallback(clientCallback)
            c.addProgressListener(progressListener, PROGRESS_INTERVAL_MS)
            attachedClient = c
        }
        remote.attach(session, session.castDevice?.friendlyName, reading(session))
        // The session counts as connected only after this call, so refresh() above may find no client yet.
        c?.requestStatus()
    }

    private fun detach() {
        detachReports()
        detachClient()
        remote.detach()
    }

    private fun detachReports() {
        attachedReports?.let { it.session.removeCastListener(it) }
        attachedReports = null
    }

    /** What [s] says now. Nothing is assumed: what the receiver doesn't report stays unknown. */
    private fun reading(s: CastSession): ReceiverReading {
        if (!s.isConnected) return ReceiverReading()
        val volume = when (router?.selectedRoute?.takeIf { !it.isDefault && it.matchesSelector(selector) }?.volumeHandling) {
            MediaRouter.RouteInfo.PLAYBACK_VOLUME_FIXED -> Capability.UNAVAILABLE
            MediaRouter.RouteInfo.PLAYBACK_VOLUME_VARIABLE -> Capability.AVAILABLE
            else -> Capability.UNKNOWN
        }
        return ReceiverReading(
            volumePercent = ChromecastMedia.toPercent(s.volume),
            muted = s.isMute,
            standby = when (s.standbyState) {
                Cast.STANDBY_STATE_YES -> Standby.STANDBY
                Cast.STANDBY_STATE_NO -> Standby.ACTIVE
                else -> Standby.UNKNOWN
            },
            volumeControl = volume,
            muteControl = volume, // the SDK reports no separate mute capability
            seekControl = s.remoteMediaClient?.mediaStatus?.let {
                if (it.isMediaCommandSupported(MediaStatus.COMMAND_SEEK)) Capability.AVAILABLE else Capability.UNAVAILABLE
            } ?: Capability.UNKNOWN,
        )
    }

    private fun detachClient() {
        attachedClient?.let {
            it.unregisterCallback(clientCallback)
            it.removeProgressListener(progressListener)
        }
        attachedClient = null
    }

    // ---- Media ----------------------------------------------------------------------------------

    /** Loads [plan] on the connected Chromecast. Throws [LoadException] with a user message. */
    suspend fun load(plan: ChromecastMedia.LoadPlan, startAtMs: Long = 0L) {
        val c = client() ?: throw LoadException(ChromecastMedia.SESSION_LOST)
        val result = await(c.load(loadRequest(plan, startAtMs)))
        if (result?.status?.isSuccess != true) {
            Log.w(TAG, "Chromecast load failed: ${result?.status?.statusCode}")
            throw LoadException(ChromecastMedia.LOAD_FAILED)
        }
    }

    // Each returns at once; the outcome arrives through [Listener.onRemoteChanged] and [Listener.onStatus].
    fun play() = remote.submit(RemoteSession.Command.Play)
    fun pause() = remote.submit(RemoteSession.Command.Pause)
    fun stop() = remote.submit(RemoteSession.Command.Stop)
    fun seek(positionMs: Long) = remote.submit(RemoteSession.Command.Seek(positionMs.coerceAtLeast(0L)))
    /** The Chromecast's own volume; the phone's is never touched. */
    fun setVolume(percent: Int) = remote.submit(RemoteSession.Command.Volume(percent.coerceIn(0, 100)))
    fun setMuted(on: Boolean) = remote.submit(RemoteSession.Command.Mute(on))

    /** Sends to the attached session only: a session that was replaced or dropped gets nothing. */
    private fun sendCommand(ticket: RemoteSession.Ticket): Boolean {
        val s = attachedReports?.session?.takeIf { it.isConnected && gate.shouldDeliver(it) } ?: return false
        fun media(send: (RemoteMediaClient) -> PendingResult<RemoteMediaClient.MediaChannelResult>): Boolean {
            val c = s.remoteMediaClient ?: return false
            send(c).setResultCallback { r ->
                val code = r.status.statusCode
                if (!r.status.isSuccess) Log.w(TAG, "Chromecast command failed: ${ticket.command.control} $code")
                remote.onResult(ticket, r.status.isSuccess || code == RemoteMediaClient.STATUS_REPLACED)
            }
            return true
        }
        return try {
            when (val c = ticket.command) {
                RemoteSession.Command.Play -> media { it.play() }
                RemoteSession.Command.Pause -> media { it.pause() }
                RemoteSession.Command.Stop -> media { it.stop() }
                is RemoteSession.Command.Seek -> media { it.seek(MediaSeekOptions.Builder().setPosition(c.positionMs).build()) }
                is RemoteSession.Command.Volume -> { s.volume = ChromecastMedia.fromPercent(c.percent); true }
                is RemoteSession.Command.Mute -> { s.isMute = c.on; true }
            }
        } catch (e: java.io.IOException) {
            Log.w(TAG, "Chromecast command not sent: ${ticket.command.control} ${e.javaClass.simpleName}")
            false
        } catch (e: IllegalStateException) {
            Log.w(TAG, "Chromecast command not sent: ${ticket.command.control} ${e.javaClass.simpleName}")
            false
        }
    }

    /** Current receiver state in the protocol-neutral model. */
    fun status(): PlaybackStatus {
        val c = client()
        val ms = c?.mediaStatus
        val state = when {
            // Connecting is not casting: the Dock shows "Connecting" from the session state.
            sessionState == SessionState.CONNECTING -> PlaybackState.IDLE
            c == null || ms == null -> if (sessionState == SessionState.SUSPENDED) PlaybackState.UNKNOWN else PlaybackState.IDLE
            else -> ChromecastMedia.playbackState(ms.playerState, ms.idleReason)
        }
        val info = c?.mediaInfo
        val duration = c?.streamDuration?.takeIf { it > 0 && info?.streamType != MediaInfo.STREAM_TYPE_LIVE }
        return PlaybackStatus(
            rendererId = connectedRouteId()?.let { ID_PREFIX + it },
            state = state,
            rawTransportState = "CAST_${ms?.playerState ?: 0}",
            mediaUrl = info?.contentUrl ?: info?.contentId,
            mediaTitle = info?.metadata?.getString(MediaMetadata.KEY_TITLE),
            positionMs = (c?.approximateStreamPosition ?: 0L).coerceAtLeast(0L).toULong(),
            durationMs = duration?.toULong(),
            lastError = null,
        )
    }

    /** True when the receiver's last media ended in an error (not finished or replaced). */
    fun lastLoadFailed(): Boolean {
        val ms = client()?.mediaStatus ?: return false
        return ChromecastMedia.isLoadError(ms.playerState, ms.idleReason)
    }

    private suspend fun <R : Result> await(pending: PendingResult<R>): R? =
        suspendCancellableCoroutine { cont ->
            pending.setResultCallback { r -> if (cont.isActive) cont.resume(r) }
            cont.invokeOnCancellation { runCatching { pending.cancel() } }
        }

    companion object {
        private const val TAG = "ZincCast"
        private const val PROGRESS_INTERVAL_MS = 1000L
        /** Prefix that marks a Chromecast in the device list and in [PlaybackStatus.rendererId]. */
        const val ID_PREFIX = "cast:"
        private const val FIRST_TRACK_ID = 1L

        /** The Cast SDK's request for [plan]; its first subtitle file, if any, is switched on. */
        internal fun loadRequest(plan: ChromecastMedia.LoadPlan, startAtMs: Long): MediaLoadRequestData {
            val metadata = MediaMetadata(
                when (plan.kind) {
                    ChromecastMedia.Kind.PHOTO -> MediaMetadata.MEDIA_TYPE_PHOTO
                    ChromecastMedia.Kind.AUDIO -> MediaMetadata.MEDIA_TYPE_MUSIC_TRACK
                    ChromecastMedia.Kind.VIDEO -> MediaMetadata.MEDIA_TYPE_MOVIE
                }
            ).apply { putString(MediaMetadata.KEY_TITLE, plan.title) }
            val tracks = plan.subtitles.mapIndexed { i, s ->
                MediaTrack.Builder(FIRST_TRACK_ID + i, MediaTrack.TYPE_TEXT)
                    .setSubtype(MediaTrack.SUBTYPE_SUBTITLES)
                    .setContentId(s.url)
                    .setContentType(ChromecastMedia.SubtitleTrack.CONTENT_TYPE)
                    .setName(s.name)
                    .setLanguage(s.language)
                    .build()
            }
            val info = MediaInfo.Builder(plan.url)
                .setContentUrl(plan.url)
                .setContentType(plan.contentType)
                .setStreamType(if (plan.live) MediaInfo.STREAM_TYPE_LIVE else MediaInfo.STREAM_TYPE_BUFFERED)
                .setMetadata(metadata)
                .apply { if (tracks.isNotEmpty()) setMediaTracks(tracks) }
                .build()
            return MediaLoadRequestData.Builder()
                .setMediaInfo(info)
                .apply { if (tracks.isNotEmpty()) setActiveTrackIds(longArrayOf(FIRST_TRACK_ID)) }
                .setAutoplay(true)
                .setCurrentTime(if (plan.live) 0L else startAtMs.coerceAtLeast(0L))
                .build()
        }

        /**
         * What the current Cast session's receiver is doing with [url] (a file this phone serves),
         * without any Activity: [PlaybackState.PLAYING]/[PlaybackState.PAUSED]/[PlaybackState.LOADING]
         * while it plays it; [PlaybackState.STOPPED] once it plays something else, finished or
         * failed; [PlaybackState.UNKNOWN] with no session or no status (framework not ready). Null
         * while the session is suspended or reconnecting (a Wi-Fi drop the Cast framework resumes
         * on its own): no verdict yet; the framework ends such a session if it can't reconnect.
         * Never initialises the Cast framework. Main thread only.
         */
        fun receiverState(url: String): PlaybackState? {
            val current = runCatching { CastContext.getSharedInstance() }.getOrNull()
                ?.sessionManager?.currentCastSession
            val client = current?.takeIf { it.isConnected }?.remoteMediaClient
            val ms = client?.mediaStatus
            val info = client?.mediaInfo
            return ChromecastMedia.servedState(
                url,
                reconnecting = current != null && (current.isSuspended || current.isResuming || current.isConnecting),
                playerState = ms?.playerState,
                idleReason = ms?.idleReason ?: MediaStatus.IDLE_REASON_NONE,
                playingUrl = info?.contentUrl ?: info?.contentId,
            )
        }
    }
}
