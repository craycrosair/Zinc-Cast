package com.zinccast.app.media

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.support.v4.media.MediaMetadataCompat
import android.support.v4.media.session.MediaSessionCompat
import android.support.v4.media.session.PlaybackStateCompat
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import androidx.media3.common.C
import androidx.media3.common.Player
import com.zinccast.app.R

/**
 * Background audio for the phone video player (Stage B, OD-3: MediaSessionCompat, no
 * media3-session). Runs only while the user has turned *Background audio* on **and** a video
 * keeps playing after its screen went away; it never starts on its own and stops as soon as the
 * player screen comes back, the user taps Stop, or the player is released.
 *
 * The player itself stays owned by [com.zinccast.app.player.PlayerActivity]; this service only
 * mirrors it into a media session (lock-screen / headset / notification controls) and keeps the
 * process in the foreground. Audio focus and "becoming noisy" are handled by the ExoPlayer
 * (`setHandleAudioBecomingNoisy(true)`, audio focus on), so unplugging headphones or a call
 * pauses playback.
 */
class VideoSessionService : Service() {

    private lateinit var session: MediaSessionCompat
    private lateinit var notifications: NotificationManager
    private var attached: Player? = null
    private var inForeground = false
    /** The latest start: stopping with it keeps the service when a newer start is already queued. */
    private var lastStartId = 0

    private val listener = object : Player.Listener {
        override fun onEvents(player: Player, events: Player.Events) {
            if (events.containsAny(
                    Player.EVENT_IS_PLAYING_CHANGED,
                    Player.EVENT_PLAYBACK_STATE_CHANGED,
                    Player.EVENT_PLAY_WHEN_READY_CHANGED,
                    Player.EVENT_POSITION_DISCONTINUITY,
                    Player.EVENT_PLAYBACK_PARAMETERS_CHANGED,
                    Player.EVENT_MEDIA_ITEM_TRANSITION,
                    Player.EVENT_TIMELINE_CHANGED,
                )
            ) {
                publish()
            }
        }
    }

    override fun onCreate() {
        super.onCreate()
        running = this
        notifications = getSystemService(NotificationManager::class.java)
        ensureChannel()
        session = MediaSessionCompat(this, "ZincVideoSession").apply {
            setCallback(object : MediaSessionCompat.Callback() {
                override fun onPlay() { attached?.let(::playOrRestart) }
                override fun onPause() { attached?.pause() }
                override fun onStop() { if (!UnaskedStop.ignored(this@VideoSessionService.session, attached?.playWhenReady == true)) requestStop() }
                override fun onSeekTo(pos: Long) { attached?.seekTo(pos.coerceAtLeast(0L)) }
                override fun onFastForward() { attached?.seekForward() }
                override fun onRewind() { attached?.seekBack() }
            })
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        lastStartId = startId
        val host = VideoBackground.host
        // Promote first, even when the screen is already back and there is nothing to play: Android
        // ends the app if a service begun with startForegroundService stops before startForeground.
        if (!inForeground && !promote(host?.let(::buildNotification) ?: placeholder())) return START_NOT_STICKY
        if (host == null) {
            stopNow()
            return START_NOT_STICKY
        }
        when (intent?.action) {
            ACTION_TOGGLE -> attached?.let { if (it.isPlaying) it.pause() else playOrRestart(it) }
            ACTION_FORWARD -> attached?.seekForward()
            ACTION_BACK -> attached?.seekBack()
            ACTION_STOP -> { requestStop(); return START_NOT_STICKY }
        }
        attach(host.player)
        publish()
        return START_NOT_STICKY
    }

    /** Play; from the start again when the video has ended (play alone does nothing there). */
    private fun playOrRestart(p: Player) {
        if (p.playbackState == Player.STATE_ENDED) p.seekTo(0L)
        p.play()
    }

    private fun attach(player: Player) {
        if (attached === player) return
        attached?.removeListener(listener)
        attached = player
        player.addListener(listener)
        session.isActive = true
    }

    private fun publish() {
        val host = VideoBackground.host
        val p = attached
        if (host == null || p == null) return
        val state = when {
            p.playbackState == Player.STATE_ENDED -> PlaybackStateCompat.STATE_STOPPED
            p.playbackState == Player.STATE_BUFFERING && p.playWhenReady -> PlaybackStateCompat.STATE_BUFFERING
            p.isPlaying -> PlaybackStateCompat.STATE_PLAYING
            else -> PlaybackStateCompat.STATE_PAUSED
        }
        val seekable = p.isCurrentMediaItemSeekable && !p.isCurrentMediaItemLive
        var actions = PlaybackStateCompat.ACTION_PLAY or PlaybackStateCompat.ACTION_PAUSE or
            PlaybackStateCompat.ACTION_PLAY_PAUSE or PlaybackStateCompat.ACTION_STOP
        if (seekable) {
            actions = actions or PlaybackStateCompat.ACTION_SEEK_TO or
                PlaybackStateCompat.ACTION_FAST_FORWARD or PlaybackStateCompat.ACTION_REWIND
        }
        session.setPlaybackState(
            PlaybackStateCompat.Builder()
                .setActions(actions)
                .setState(state, p.currentPosition.coerceAtLeast(0L), if (p.isPlaying) p.playbackParameters.speed else 0f)
                .build(),
        )
        val duration = p.duration.takeIf { it != C.TIME_UNSET && it > 0L && !p.isCurrentMediaItemLive } ?: -1L
        session.setMetadata(
            MediaMetadataCompat.Builder()
                .putString(MediaMetadataCompat.METADATA_KEY_TITLE, host.title.ifBlank { "Video" })
                .putString(MediaMetadataCompat.METADATA_KEY_ARTIST, "Zinc Cast")
                .putLong(MediaMetadataCompat.METADATA_KEY_DURATION, duration)
                .build(),
        )
        if (inForeground) {
            try {
                notifications.notify(NOTIFICATION_ID, buildNotification(host))
            } catch (_: SecurityException) {
                // Notifications denied: the session (lock screen, headset) still works.
            }
        }
    }

    private fun buildNotification(host: VideoBackground.Host): Notification {
        val p = attached ?: host.player
        val playing = p.isPlaying || (p.playWhenReady && p.playbackState == Player.STATE_BUFFERING)
        val seekable = p.isCurrentMediaItemSeekable && !p.isCurrentMediaItemLive
        val builder = NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_zinc_videos)
            .setContentTitle(host.title.ifBlank { "Video" })
            .setContentText(if (playing) "Playing sound only" else "Paused")
            .setContentIntent(contentIntent())
            .setDeleteIntent(serviceIntent(REQ_STOP, ACTION_STOP))
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .setOnlyAlertOnce(true)
            .setShowWhen(false)
            .setOngoing(playing)
            .setCategory(NotificationCompat.CATEGORY_TRANSPORT)
        val compact = ArrayList<Int>()
        if (seekable) {
            builder.addAction(
                R.drawable.ic_zinc_back10,
                "Back 10 seconds",
                serviceIntent(REQ_BACK, ACTION_BACK),
            )
            compact += 0
        }
        builder.addAction(
            if (playing) R.drawable.ic_zinc_pause else R.drawable.ic_zinc_play,
            if (playing) "Pause" else "Play",
            serviceIntent(REQ_TOGGLE, ACTION_TOGGLE),
        )
        compact += compact.size
        if (seekable) {
            builder.addAction(
                R.drawable.ic_zinc_fwd10,
                "Forward 10 seconds",
                serviceIntent(REQ_FORWARD, ACTION_FORWARD),
            )
            compact += compact.size
        }
        builder.addAction(R.drawable.ic_zinc_stop, "Stop", serviceIntent(REQ_STOP, ACTION_STOP))
        builder.setStyle(
            androidx.media.app.NotificationCompat.MediaStyle()
                .setMediaSession(session.sessionToken)
                .setShowActionsInCompactView(*compact.toIntArray()),
        )
        return builder.build()
    }

    /** Shown for a moment when the screen came back before this service could start. */
    private fun placeholder(): Notification = NotificationCompat.Builder(this, CHANNEL_ID)
        .setSmallIcon(R.drawable.ic_zinc_videos)
        .setContentTitle("Video")
        .setSilent(true)
        .build()

    /** Brings the existing player screen back (it is singleTop and still in its task). */
    private fun contentIntent(): PendingIntent = PendingIntent.getActivity(
        this,
        REQ_CONTENT,
        Intent(this, com.zinccast.app.player.PlayerActivity::class.java)
            .setAction(ACTION_RETURN)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP),
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
    )

    private fun serviceIntent(request: Int, action: String): PendingIntent = PendingIntent.getService(
        this,
        request,
        Intent(this, VideoSessionService::class.java).setAction(action),
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
    )

    private fun promote(n: Notification): Boolean {
        val type = if (Build.VERSION.SDK_INT >= 29) ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK else 0
        return try {
            ServiceCompat.startForeground(this, NOTIFICATION_ID, n, type)
            inForeground = true
            true
        } catch (e: Exception) {
            Log.w(TAG, "Foreground start refused: ${e.javaClass.simpleName}")
            VideoBackground.host?.onBackgroundRefused()
            stopNow()
            false
        }
    }

    private fun requestStop() {
        val host = VideoBackground.host
        stopNow()
        host?.onStopRequested()
    }

    private fun stopNow() {
        attached?.removeListener(listener)
        attached = null
        if (::session.isInitialized) session.isActive = false
        if (inForeground) {
            ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
            inForeground = false
        }
        notifications.cancel(NOTIFICATION_ID)
        if (lastStartId == 0) stopSelf() else stopSelfResult(lastStartId)
    }

    override fun onTaskRemoved(rootIntent: Intent?) {
        // Swiping the app away from Recents ends background sound too.
        requestStop()
        super.onTaskRemoved(rootIntent)
    }

    override fun onDestroy() {
        if (running === this) running = null
        attached?.removeListener(listener)
        attached = null
        session.isActive = false
        session.release()
        notifications.cancel(NOTIFICATION_ID)
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    private fun ensureChannel() {
        if (notifications.getNotificationChannel(CHANNEL_ID) == null) {
            notifications.createNotificationChannel(
                NotificationChannel(CHANNEL_ID, "Video sound in background", NotificationManager.IMPORTANCE_LOW).apply {
                    setShowBadge(false)
                    lockscreenVisibility = Notification.VISIBILITY_PUBLIC
                },
            )
        }
    }

    companion object {
        private const val TAG = "ZincVideoSession"
        /** Main thread only; cleared in onDestroy. */
        @android.annotation.SuppressLint("StaticFieldLeak")
        private var running: VideoSessionService? = null

        /**
         * Ends the service from outside. One that hasn't reached the foreground yet is left to stop
         * itself in onStartCommand: stopping it earlier is what Android answers with a crash.
         */
        internal fun endIfRunning() {
            running?.takeIf { it.inForeground }?.stopNow()
        }
        const val CHANNEL_ID = "zinc_video_background_channel"
        private const val NOTIFICATION_ID = 0x5A1D
        private const val REQ_TOGGLE = 1
        private const val REQ_FORWARD = 2
        private const val REQ_BACK = 3
        private const val REQ_STOP = 4
        private const val REQ_CONTENT = 5
        const val ACTION_TOGGLE = "com.zinccast.app.video.ACTION_TOGGLE"
        const val ACTION_FORWARD = "com.zinccast.app.video.ACTION_FORWARD"
        const val ACTION_BACK = "com.zinccast.app.video.ACTION_BACK"
        const val ACTION_STOP = "com.zinccast.app.video.ACTION_STOP"
        /** Content intent action: PlayerActivity treats it as "bring me back", never as a new item. */
        const val ACTION_RETURN = "com.zinccast.app.video.ACTION_RETURN"
    }
}

/**
 * Main-thread bridge between the stopped player screen and [VideoSessionService]. The activity
 * sets [host] only while background audio runs and clears it when it comes back or is destroyed,
 * so the service never outlives or leaks it.
 */
object VideoBackground {
    interface Host {
        val player: Player
        val title: String
        /** Stop from the notification / session / Recents: the screen releases its player. */
        fun onStopRequested()
        /** The system refused the foreground start (Android 12+ background start rules). */
        fun onBackgroundRefused()
    }

    var host: Host? = null; private set

    /** Starts background audio for [h]. Returns false if the service could not be started. */
    fun start(context: Context, h: Host): Boolean {
        host = h
        return try {
            ContextCompat.startForegroundService(context, Intent(context, VideoSessionService::class.java))
            true
        } catch (e: Exception) {
            Log.w("ZincVideoSession", "Service start refused: ${e.javaClass.simpleName}")
            host = null
            false
        }
    }

    /** Ends background audio started by [h] (no-op for another host). */
    fun stop(h: Host) {
        if (host !== h) return
        host = null
        VideoSessionService.endIfRunning()
    }
}
