package com.zinccast.app.media

import android.app.Notification
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.wifi.WifiManager
import android.os.Build
import android.os.IBinder
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import com.zinccast.app.MainActivity
import com.zinccast.app.R
import com.zinccast.app.core.events
import com.zinccast.app.zinc
import com.zinccast.core.EngineEvent
import com.zinccast.core.PlaybackState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * Keeps Zinc Cast able to serve a file from this phone while the TV plays it — with the screen
 * off or the app in the background, where Android would otherwise freeze the process and the
 * TV's range requests would stall. Holds a Wi-Fi lock for the same reason.
 *
 * Shares the playback notification id with [MediaNotificationManager], so the user sees one
 * notification. Ends itself (and revokes the share) when playback has ended for a short grace
 * period, the TV is lost, or the engine stops sharing.
 */
class LocalCastService : Service() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var wifiLock: WifiManager.WifiLock? = null
    private var idleJob: Job? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        val type = if (Build.VERSION.SDK_INT >= 29) ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK else 0
        ServiceCompat.startForeground(this, MediaNotificationManager.NOTIFICATION_ID, placeholder(), type)
        @Suppress("DEPRECATION")
        wifiLock = (applicationContext.getSystemService(Context.WIFI_SERVICE) as WifiManager)
            .createWifiLock(WifiManager.WIFI_MODE_FULL_HIGH_PERF, "zinc_cast_local_media")
            .apply { setReferenceCounted(false); acquire() }
        val app = zinc
        if (!app.isEngineReady) { stopSelf(); return }
        scope.launch {
            app.engine.events().collect { e ->
                if (e is EngineEvent.PlaybackStateChanged) onState(e.status.state)
                if (e is EngineEvent.EngineShutDown) stopSelf()
            }
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int = START_NOT_STICKY

    private fun onState(state: PlaybackState) {
        val engine = zinc.engine
        if (!engine.isSharing()) { stopSelf(); return }
        when (state) {
            PlaybackState.PLAYING, PlaybackState.PAUSED, PlaybackState.LOADING -> { idleJob?.cancel(); idleJob = null }
            else -> if (idleJob == null) idleJob = scope.launch {
                // Grace period: Undo and "Play again" still work right after the end.
                delay(IDLE_GRACE_MS)
                Log.i(TAG, "playback ended; stopping local media sharing")
                engine.stopSharing()
                stopSelf()
            }
        }
    }

    private fun placeholder(): Notification {
        val open = PendingIntent.getActivity(this, 0,
            Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        return NotificationCompat.Builder(this, MediaNotificationManager.CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_zinc_tv)
            .setContentTitle("Casting from this phone")
            .setContentText("Zinc Cast is sending the video to your TV")
            .setContentIntent(open)
            .setSilent(true)
            .setOngoing(true)
            .build()
    }

    override fun onDestroy() {
        scope.cancel()
        wifiLock?.let { if (it.isHeld) it.release() }
        super.onDestroy()
    }

    companion object {
        private const val TAG = "LocalCastService"
        private const val IDLE_GRACE_MS = 60_000L

        fun start(context: Context) {
            MediaNotificationManager.ensureChannel(context)
            ContextCompat.startForegroundService(context, Intent(context, LocalCastService::class.java))
        }

        fun stop(context: Context) {
            context.stopService(Intent(context, LocalCastService::class.java))
        }
    }
}
