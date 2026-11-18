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
import android.support.v4.media.MediaMetadataCompat
import android.support.v4.media.session.MediaSessionCompat
import android.support.v4.media.session.PlaybackStateCompat
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.zinccast.app.MainActivity
import com.zinccast.app.R
import com.zinccast.core.PlaybackState
import com.zinccast.core.PlaybackStatus
import com.zinccast.core.Renderer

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
    private val onSeekAction: (Long) -> Unit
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
    }

    private val notificationManager =
        context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager

    val mediaSession: MediaSessionCompat = MediaSessionCompat(context, "ZincCastSession").apply {
        isActive = true
        setCallback(object : MediaSessionCompat.Callback() {
            override fun onPlay() { onPlayAction() }
            override fun onPause() { onPauseAction() }
            override fun onStop() { onStopAction() }
            override fun onSeekTo(pos: Long) { onSeekAction(pos) }
        })
    }

    private val receiver = object : BroadcastReceiver() {
        override fun onReceive(ctx: Context?, intent: Intent?) {
            when (intent?.action) {
                ACTION_PLAY -> onPlayAction()
                ACTION_PAUSE -> onPauseAction()
                ACTION_STOP -> onStopAction()
            }
        }
    }

    private var isReceiverRegistered = false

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

    fun updatePlayback(renderer: Renderer?, status: PlaybackStatus) {
        val isCasting = status.state == PlaybackState.PLAYING || status.state == PlaybackState.PAUSED
        if (!isCasting) {
            dismiss()
            return
        }

        val isPlaying = status.state == PlaybackState.PLAYING
        val title = status.mediaTitle ?: status.mediaUrl?.let { com.zinccast.app.core.Input.mediaTitle(it) } ?: "Casting"
        val tvName = renderer?.name ?: "your TV"
        val positionMs = status.positionMs.toLong()
        val durationMs = status.durationMs?.toLong() ?: 0L

        // Update MediaSession State
        val playbackState = PlaybackStateCompat.Builder()
            .setActions(
                PlaybackStateCompat.ACTION_PLAY or
                PlaybackStateCompat.ACTION_PAUSE or
                PlaybackStateCompat.ACTION_STOP or
                PlaybackStateCompat.ACTION_SEEK_TO
            )
            .setState(
                if (isPlaying) PlaybackStateCompat.STATE_PLAYING else PlaybackStateCompat.STATE_PAUSED,
                positionMs,
                1.0f
            )
            .build()
        mediaSession.setPlaybackState(playbackState)

        // Update MediaMetadata
        val metadata = MediaMetadataCompat.Builder()
            .putString(MediaMetadataCompat.METADATA_KEY_TITLE, title)
            .putString(MediaMetadataCompat.METADATA_KEY_ARTIST, "On $tvName")
            .putLong(MediaMetadataCompat.METADATA_KEY_DURATION, durationMs)
            .build()
        mediaSession.setMetadata(metadata)

        // Build System Notification
        val contentIntent = PendingIntent.getActivity(
            context,
            0,
            Intent(context, MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_SINGLE_TOP
            },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val playPauseIntent = PendingIntent.getBroadcast(
            context,
            1,
            Intent(if (isPlaying) ACTION_PAUSE else ACTION_PLAY).setPackage(context.packageName),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val stopIntent = PendingIntent.getBroadcast(
            context,
            2,
            Intent(ACTION_STOP).setPackage(context.packageName),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val playPauseIcon = if (isPlaying) R.drawable.ic_zinc_pause else R.drawable.ic_zinc_play
        val playPauseTitle = if (isPlaying) "Pause" else "Play"

        val notification = NotificationCompat.Builder(context, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_zinc_tv)
            .setSilent(true)
            .setContentTitle(title)
            .setContentText("On $tvName")
            .setSubText("Zinc Cast")
            .setContentIntent(contentIntent)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .setOngoing(isPlaying)
            .addAction(playPauseIcon, playPauseTitle, playPauseIntent)
            .addAction(R.drawable.ic_zinc_stop, "Stop", stopIntent)
            .setStyle(
                androidx.media.app.NotificationCompat.MediaStyle()
                    .setMediaSession(mediaSession.sessionToken)
                    .setShowActionsInCompactView(0, 1)
            )
            .build()

        try {
            notificationManager.notify(NOTIFICATION_ID, notification)
        } catch (_: SecurityException) {
            // Android 13+ without POST_NOTIFICATIONS runtime permission granted
        }
    }

    fun dismiss() {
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
