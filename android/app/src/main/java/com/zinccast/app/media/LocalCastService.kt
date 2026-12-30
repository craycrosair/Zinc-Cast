package com.zinccast.app.media

import android.app.Notification
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import com.zinccast.app.MainActivity
import com.zinccast.app.R
import com.zinccast.app.cast.ChromecastManager
import com.zinccast.app.cast.TvAlone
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
 * TV's range requests would stall. Keeps the processor and the Wi-Fi awake for the same reason
 * ([AwakeForTv]), and looks after the TV when the main screen is gone ([TvAlone]).
 *
 * Shares the playback notification id with [MediaNotificationManager], so the user sees one
 * notification. Ends itself (and revokes the share) when playback has ended for a short grace
 * period, the TV is lost, or the engine stops sharing.
 *
 * Two modes, set by each [start]: a DLNA TV reports through the engine's playback events; a
 * Chromecast (Batch C2) does not, so the service then ignores those events (a late event from
 * the previous DLNA TV must not end the Chromecast's share) and asks the Cast session directly,
 * which also works after the Activity is gone.
 *
 * Every [start] is a new cast generation: the idle timer starts over, and it ends only the
 * share that cast created ([ShareIdleWatch] + [PhoneShares], DL-31), never a newer one.
 */
class LocalCastService : Service() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val awake by lazy { AwakeForTv(applicationContext, scope) }
    private val alone by lazy { TvAlone(zinc, scope) }
    private val idle by lazy {
        ShareIdleWatch(scope, zinc.phoneShares, IDLE_GRACE_MS, RETRY_MS, LOST_GRACE_MS) {
            Log.i(TAG, "playback ended; stopped local media sharing")
            starts.stop()
        }
    }
    private val starts = LatestStart(
        stopAlways = { leave(); stopSelf() },
        stopIfLatest = { id -> stopSelfResult(id).also { if (it) leave() } },
    )
    /** True while the served file plays on a Chromecast (the service polls the Cast session). */
    private var chromecastMode = false
    private var castWatch: Job? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        val type = if (Build.VERSION.SDK_INT >= 29) ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK else 0
        ServiceCompat.startForeground(this, MediaNotificationManager.NOTIFICATION_ID, placeholder(), type)
        running = this
        coming = false
        if (unwanted) { unwanted = false; leave(); stopSelf(); return }
        awake.onState(PlaybackState.LOADING)
        val app = zinc
        if (!app.isEngineReady) { stopSelf(); return }
        scope.launch {
            app.engine.events().collect { e ->
                if (!chromecastMode) alone.onEvent(e)
                if (e is EngineEvent.PlaybackStateChanged && !chromecastMode) onState(e.status.state)
                if (!chromecastMode && (e is EngineEvent.PositionUpdated || e is EngineEvent.PlaybackStateChanged)) app.tvPlaces.fromService(app.engine.playbackStatus())
                if (e is EngineEvent.EngineShutDown) stopSelf()
            }
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        starts.onStart(startId)
        if (!zinc.isEngineReady) return START_NOT_STICKY
        val generation = intent?.getLongExtra(EXTRA_GENERATION, 0L) ?: 0L
        val served = intent?.getStringExtra(EXTRA_SERVED_URL)
        val chromecast = intent?.getBooleanExtra(EXTRA_CHROMECAST, false) == true && served != null
        val playing = intent?.getStringExtra(EXTRA_PLAYING_URL) ?: served
        if (idle.watch(generation, served)) {
            // A new cast (or a switch of protocol): start the idle tracking over.
            chromecastMode = chromecast
            castWatch?.cancel(); castWatch = null
            awake.onState(PlaybackState.LOADING)
            if (chromecast && playing != null) castWatch = scope.launch {
                while (true) {
                    delay(CAST_POLL_MS)
                    // Null = the session is reconnecting: keep serving (no idle verdict).
                    ChromecastManager.receiverState(playing)?.let { onState(it) }
                }
            }
        }
        return START_NOT_STICKY
    }

    private fun onState(state: PlaybackState) {
        // Nothing shared (revoked elsewhere), no cast about to share and no queue to go on with:
        // nothing to keep alive.
        if (!zinc.engine.isSharing() && !zinc.phoneShares.castInFlight && zinc.tvQueue.item == null) { starts.stop(); return }
        awake.onState(state)
        idle.onState(state)
    }

    private fun leave() { if (running === this) running = null }

    private fun placeholder(): Notification {
        val open = PendingIntent.getActivity(this, 0,
            Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP),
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
        leave()
        if (zinc.isEngineReady) alone.letGo()
        scope.cancel()
        awake.release()
        super.onDestroy()
    }

    companion object {
        private const val TAG = "LocalCastService"
        private const val IDLE_GRACE_MS = 60_000L
        /** A TV that doesn't answer may be playing all the same, or be back in a moment. The engine asks it for as long. */
        private const val LOST_GRACE_MS = 15 * 60_000L
        private const val CAST_POLL_MS = 5_000L
        private const val RETRY_MS = 2_000L
        private const val EXTRA_SERVED_URL = "com.zinccast.app.extra.SERVED_URL"
        private const val EXTRA_PLAYING_URL = "com.zinccast.app.extra.PLAYING_URL"
        private const val EXTRA_CHROMECAST = "com.zinccast.app.extra.CHROMECAST"
        private const val EXTRA_GENERATION = "com.zinccast.app.extra.GENERATION"
        private var generations = 0L
        private var running: LocalCastService? = null
        /** Asked for, but not there yet; [unwanted]: and given up again since. */
        private var coming = false
        private var unwanted = false

        /**
         * Starts the service for a new cast (each call is a new generation). [servedUrl] is the
         * phone file's served URL (null for a live relay through this phone); [chromecast] when a
         * Chromecast plays it (the service then polls the Cast session). [playingUrl]: what the
         * Chromecast plays when that is not [servedUrl] (a web video whose subtitles are served).
         */
        fun start(context: Context, servedUrl: String?, chromecast: Boolean = false, playingUrl: String? = null) {
            MediaNotificationManager.ensureChannel(context)
            val intent = Intent(context, LocalCastService::class.java)
                .putExtra(EXTRA_GENERATION, ++generations)
                .putExtra(EXTRA_CHROMECAST, chromecast)
            if (servedUrl != null) intent.putExtra(EXTRA_SERVED_URL, servedUrl)
            if (playingUrl != null) intent.putExtra(EXTRA_PLAYING_URL, playingUrl)
            try {
                // Android refuses a new foreground service from the background, but not a word to the one
                // that is there already.
                if (running != null) context.startService(intent)
                else { ContextCompat.startForegroundService(context, intent); coming = true }
                unwanted = false
            } catch (e: IllegalStateException) {
                // Android's refusal. The cast itself goes on for as long as Android leaves the app alone.
                Log.w(TAG, "Android didn't let the service start: ${e.javaClass.simpleName}")
            }
        }

        /**
         * A cast begins that may need the service: it starts now, while the app is on the screen. A
         * channel can take many seconds to open, and if the screen is off by then, Android no longer
         * lets it start (from Android 12 on). The cast says what it serves with [start], or ends it
         * with [stop].
         */
        fun expect(context: Context) {
            if (running == null && (!coming || unwanted)) start(context, servedUrl = null)
        }

        fun stop(context: Context) {
            // Android ends the whole app if a foreground service is stopped before it has begun (a cast
            // that a TV refuses at once): then it stops itself as soon as it is there.
            if (coming) { unwanted = true; return }
            running = null
            context.stopService(Intent(context, LocalCastService::class.java))
        }
    }
}
