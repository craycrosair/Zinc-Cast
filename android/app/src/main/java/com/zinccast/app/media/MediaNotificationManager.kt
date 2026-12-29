package com.zinccast.app.media

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.BitmapFactory
import android.os.Build
import android.os.SystemClock
import android.support.v4.media.MediaMetadataCompat
import android.support.v4.media.session.MediaSessionCompat
import android.support.v4.media.session.PlaybackStateCompat
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import androidx.media.VolumeProviderCompat
import com.zinccast.app.MainActivity
import com.zinccast.app.R
import com.zinccast.core.PlaybackState
import com.zinccast.core.PlaybackStatus

/**
 * Manages Android MediaSessionCompat and foreground casting notification controls (ZC-UX-016).
 *
 * Provides system-level integration:
 * - MediaSessionCompat for lockscreen controls and system audio routing.
 * - Persistent notification with Play/Pause and Stop actions.
 * - Updates reactively from ZincEngine status events.
 */
class MediaNotificationManager(
    private val context: Context,
    private val onPlayAction: () -> Unit,
    private val onPauseAction: () -> Unit,
    private val onStopAction: () -> Unit,
    private val onSeekAction: (Long) -> Unit,
    /** Relative skip in ms (negative = back); notification buttons, headset and car keys. */
    private val onSkipAction: (Long) -> Unit,
    /** A volume (0–100) from the phone's volume buttons or slider while they control the TV. */
    private val onVolumeAction: (Int) -> Unit,
    /** False when the notification that was tapped was made for an earlier TV or session. */
    private val acceptsEpoch: (Int) -> Boolean,
) {

    companion object {
        /** The channel must exist before a foreground service posts into it. */
        fun ensureChannel(context: Context) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
                if (nm.getNotificationChannel(CHANNEL_ID) == null) {
                    nm.createNotificationChannel(NotificationChannel(CHANNEL_ID, "Zinc Cast Playback", NotificationManager.IMPORTANCE_LOW).apply {
                        description = "Casting media transport controls"; setShowBadge(false)
                    })
                }
            }
        }

        const val CHANNEL_ID = "zinc_cast_playback_channel"
        const val NOTIFICATION_ID = 1001

        const val ACTION_PLAY = "com.zinccast.app.ACTION_PLAY"
        const val ACTION_PAUSE = "com.zinccast.app.ACTION_PAUSE"
        const val ACTION_STOP = "com.zinccast.app.ACTION_STOP"
        const val ACTION_BACK = "com.zinccast.app.ACTION_BACK10"
        const val ACTION_FORWARD = "com.zinccast.app.ACTION_FWD10"
        const val SKIP_MS = 10_000L
        /** One press of a volume button: about what one step on the phone itself is. */
        const val VOLUME_STEP = 4
        private const val EXTRA_EPOCH = "com.zinccast.app.TARGET_EPOCH"
        private const val REQUEST_CODES = 8
    }

    private val notificationManager =
        context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager

    val mediaSession: MediaSessionCompat = MediaSessionCompat(context, "ZincCastSession").apply {
        isActive = true
        setCallback(object : MediaSessionCompat.Callback() {
            override fun onPlay() { onPlayAction() }
            override fun onPause() { onPauseAction() }
            override fun onStop() {
                val from = if (Build.VERSION.SDK_INT < Build.VERSION_CODES.P) null
                else runCatching { (mediaSession.mediaSession as android.media.session.MediaSession).currentControllerInfo }.getOrNull()?.let { "${it.packageName} ${it.pid}" }
                Log.i("ZincMain", "a media controller asks to stop: $from")
                if (SystemClock.elapsedRealtime() < lateStopsUntil) Log.i("ZincMain", "a late stop for the video before was ignored")
                else onStopAction()
            }
            override fun onSeekTo(pos: Long) { onSeekAction(pos) }
            override fun onFastForward() { onSkipAction(SKIP_MS) }
            override fun onRewind() { onSkipAction(-SKIP_MS) }
            // One video, no queue: next/previous on headsets and cars mean "skip" here.
            override fun onSkipToNext() { onSkipAction(SKIP_MS) }
            override fun onSkipToPrevious() { onSkipAction(-SKIP_MS) }
        })
    }

    private val receiver = object : BroadcastReceiver() {
        override fun onReceive(ctx: Context?, intent: Intent?) {
            if (intent == null || !acceptsEpoch(intent.getIntExtra(EXTRA_EPOCH, -1))) return
            when (intent.action) {
                ACTION_PLAY -> onPlayAction()
                ACTION_PAUSE -> onPauseAction()
                ACTION_STOP -> onStopAction()
                ACTION_BACK -> onSkipAction(-SKIP_MS)
                ACTION_FORWARD -> onSkipAction(SKIP_MS)
            }
        }
    }

    private var tvVolume: VolumeProviderCompat? = null

    /**
     * The volume buttons change the TV's volume while [percent] is known, also with the screen off;
     * with null they are the phone's own again.
     */
    fun updateVolume(percent: Int?) {
        if (percent == null) {
            if (tvVolume != null) { tvVolume = null; mediaSession.setPlaybackToLocal(android.media.AudioManager.STREAM_MUSIC) }
            return
        }
        val provider = tvVolume ?: object : VolumeProviderCompat(VOLUME_CONTROL_ABSOLUTE, 100, percent) {
            override fun onSetVolumeTo(volume: Int) = change(volume)
            override fun onAdjustVolume(direction: Int) { if (direction != 0) change(currentVolume + direction * VOLUME_STEP) }
            private fun change(to: Int) {
                // Shown at once: the next press builds on it, not on the TV's late answer.
                currentVolume = to.coerceIn(0, 100)
                onVolumeAction(currentVolume)
            }
        }.also { tvVolume = it; mediaSession.setPlaybackToRemote(it) }
        if (provider.currentVolume != percent) provider.currentVolume = percent
    }

    private var isReceiverRegistered = false
    /** A notification or a non-stopped session state may be out there (true at start: unknown). */
    private var active = true
    private var shown = false
    private var dismissedAt = 0L
    /**
     * Android's own media controls send "stop" when their notification has gone, some seconds late. The
     * next video may play by then, on the same session: seen on Android 15, five to nine seconds after a
     * TV had refused a video and got the one before back. The notification's own button isn't affected.
     */
    private var lateStopsUntil = 0L
    private var lastMetadata: Triple<String, String, Long>? = null

    init {
        createNotificationChannel()
        registerReceiver()
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                "Zinc Cast Playback",
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = "Casting media transport controls"
                setShowBadge(false)
            }
            notificationManager.createNotificationChannel(channel)
        }
    }

    private fun registerReceiver() {
        if (!isReceiverRegistered) {
            val filter = IntentFilter().apply {
                addAction(ACTION_PLAY)
                addAction(ACTION_PAUSE)
                addAction(ACTION_STOP)
                addAction(ACTION_BACK)
                addAction(ACTION_FORWARD)
            }
            ContextCompat.registerReceiver(
                context,
                receiver,
                filter,
                ContextCompat.RECEIVER_NOT_EXPORTED
            )
            isReceiverRegistered = true
        }
    }

    /**
     * [tvName] is the active cast target's name (DLNA TV or Chromecast) and [epoch] its number
     * ([com.zinccast.app.cast.TargetEpoch]), which every button carries back.
     */
    fun updatePlayback(tvName: String?, status: PlaybackStatus, epoch: Int, changing: Boolean) {
        // A skip or a refill passes through LOADING, and while the TV gets a video ([changing]) it may
        // say anything: controls that are showing stay.
        val refilling = shown && (changing || status.state == PlaybackState.LOADING)
        val isCasting = refilling || status.state == PlaybackState.PLAYING || status.state == PlaybackState.PAUSED
        if (!isCasting) {
            // Called on every engine event (e.g. each TV found during discovery). Once dismissed,
            // repeating cancel() and the STOPPED state is two no-op IPCs per event: skip them.
            if (active) dismiss()
            return
        }

        if (!shown) {
            val now = SystemClock.elapsedRealtime()
            if (dismissedAt > 0 && now - dismissedAt < 60_000) lateStopsUntil = now + 15_000
        }
        shown = true
        val isPlaying = refilling || status.state == PlaybackState.PLAYING
        val title = status.mediaTitle ?: status.mediaUrl?.let { com.zinccast.app.core.Input.mediaTitle(it) } ?: "Casting"
        val tvLabel = tvName ?: "your TV"
        val positionMs = status.positionMs.toLong()
        val durationMs = status.durationMs?.toLong() ?: 0L
        val seekable = durationMs > 0 // same rule as the remote: no duration, no seeking

        // Update MediaSession State
        val transport = PlaybackStateCompat.ACTION_PLAY or PlaybackStateCompat.ACTION_PAUSE or
            PlaybackStateCompat.ACTION_PLAY_PAUSE or PlaybackStateCompat.ACTION_STOP
        val seeking = PlaybackStateCompat.ACTION_SEEK_TO or PlaybackStateCompat.ACTION_FAST_FORWARD or
            PlaybackStateCompat.ACTION_REWIND or PlaybackStateCompat.ACTION_SKIP_TO_NEXT or
            PlaybackStateCompat.ACTION_SKIP_TO_PREVIOUS
        val playbackState = PlaybackStateCompat.Builder()
            .setActions(if (seekable) transport or seeking else transport)
            .setState(
                when {
                    refilling -> PlaybackStateCompat.STATE_BUFFERING
                    isPlaying -> PlaybackStateCompat.STATE_PLAYING
                    else -> PlaybackStateCompat.STATE_PAUSED
                },
                positionMs,
                1.0f
            )
            .build()
        mediaSession.setPlaybackState(playbackState)
        active = true

        // Update MediaMetadata (only when it changed: the same metadata again is a no-op IPC)
        val meta = Triple(title, tvLabel, durationMs)
        if (meta != lastMetadata) {
            val metadata = MediaMetadataCompat.Builder()
                .putString(MediaMetadataCompat.METADATA_KEY_TITLE, title)
                .putString(MediaMetadataCompat.METADATA_KEY_ARTIST, "On $tvLabel")
                .putLong(MediaMetadataCompat.METADATA_KEY_DURATION, durationMs)
                .build()
            mediaSession.setMetadata(metadata)
            lastMetadata = meta
        }

        // Build System Notification
        val contentIntent = PendingIntent.getActivity(
            context,
            0,
            Intent(context, MainActivity::class.java).apply {
                // CLEAR_TOP: reuse the one MainActivity even when the player is on top (LDPlayer R1 F3).
                flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
            },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        // A request code per target: refreshing the intent of the new target must not hand the new
        // number to a button of the old notification.
        fun broadcast(code: Int, action: String) = PendingIntent.getBroadcast(
            context, epoch * REQUEST_CODES + code,
            Intent(action).setPackage(context.packageName).putExtra(EXTRA_EPOCH, epoch),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val playPauseIntent = broadcast(1, if (isPlaying) ACTION_PAUSE else ACTION_PLAY)
        val stopIntent = broadcast(2, ACTION_STOP)

        val playPauseIcon = if (isPlaying) R.drawable.ic_zinc_pause else R.drawable.ic_zinc_play
        val playPauseTitle = if (isPlaying) "Pause" else "Play"

        val builder = NotificationCompat.Builder(context, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_zinc_tv)
            .setSilent(true)
            .setContentTitle(title)
            .setContentText("On $tvLabel")
            .setSubText("Zinc Cast")
            .setContentIntent(contentIntent)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .setOngoing(isPlaying)
        // Compact view: [-10] [play/pause] [+10] when seekable, else [play/pause] [stop].
        val compact = if (seekable) {
            builder.addAction(R.drawable.ic_zinc_back10, "Back 10 seconds", broadcast(3, ACTION_BACK))
            builder.addAction(playPauseIcon, playPauseTitle, playPauseIntent)
            builder.addAction(R.drawable.ic_zinc_fwd10, "Forward 10 seconds", broadcast(4, ACTION_FORWARD))
            builder.addAction(R.drawable.ic_zinc_stop, "Stop", stopIntent)
            intArrayOf(0, 1, 2)
        } else {
            builder.addAction(playPauseIcon, playPauseTitle, playPauseIntent)
            builder.addAction(R.drawable.ic_zinc_stop, "Stop", stopIntent)
            intArrayOf(0, 1)
        }
        val notification = builder
            .setStyle(
                androidx.media.app.NotificationCompat.MediaStyle()
                    .setMediaSession(mediaSession.sessionToken)
                    .setShowActionsInCompactView(*compact)
            )
            .build()

        try {
            notificationManager.notify(NOTIFICATION_ID, notification)
        } catch (_: SecurityException) {
            // Android 13+ without POST_NOTIFICATIONS runtime permission granted
        }
    }

    fun dismiss() {
        if (shown) dismissedAt = SystemClock.elapsedRealtime()
        active = false
        shown = false
        notificationManager.cancel(NOTIFICATION_ID)
        mediaSession.setPlaybackState(
            PlaybackStateCompat.Builder()
                .setState(PlaybackStateCompat.STATE_STOPPED, 0, 0f)
                .build()
        )
    }

    fun release() {
        dismiss()
        if (isReceiverRegistered) {
            try {
                context.unregisterReceiver(receiver)
            } catch (_: Exception) {}
            isReceiverRegistered = false
        }
        mediaSession.release()
    }
}
