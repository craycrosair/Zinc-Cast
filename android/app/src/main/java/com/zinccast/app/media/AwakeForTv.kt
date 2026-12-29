package com.zinccast.app.media

import android.content.Context
import android.net.wifi.WifiManager
import android.os.Build
import android.os.PowerManager
import com.zinccast.core.PlaybackState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * Keeps the processor and the Wi-Fi awake while a TV takes its video from this phone, so that it
 * goes on with the screen off. After a long pause both may sleep; they are woken again when the TV
 * plays on. Main thread.
 */
class AwakeForTv(context: Context, private val scope: CoroutineScope) {
    private val processor = context.getSystemService(PowerManager::class.java)
        .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "zinccast:tv").apply { setReferenceCounted(false) }

    /** Two, because Android changed its mind: the first counts with the screen off, the second with the app in front. */
    private val wifi = (context.getSystemService(Context.WIFI_SERVICE) as WifiManager).let { m ->
        @Suppress("DEPRECATION")
        listOfNotNull(
            m.createWifiLock(WifiManager.WIFI_MODE_FULL_HIGH_PERF, "zinccast:tv"),
            if (Build.VERSION.SDK_INT >= 29) m.createWifiLock(WifiManager.WIFI_MODE_FULL_LOW_LATENCY, "zinccast:tv-fast") else null,
        ).onEach { it.setReferenceCounted(false) }
    }
    private var rest: Job? = null

    fun onState(state: PlaybackState) {
        if (state != PlaybackState.PAUSED) {
            rest?.cancel(); rest = null
            if (!processor.isHeld) hold()
        } else if (rest == null) rest = scope.launch { delay(PAUSE_MS); letSleep() }
    }

    fun release() { rest?.cancel(); rest = null; letSleep() }

    private fun hold() {
        processor.acquire(LONGEST_MS)
        wifi.forEach { it.acquire() }
    }

    private fun letSleep() {
        if (processor.isHeld) processor.release()
        wifi.forEach { if (it.isHeld) it.release() }
    }

    private companion object {
        const val PAUSE_MS = 15 * 60_000L
        /** As long as the phone shares anything. */
        const val LONGEST_MS = 12 * 3_600_000L
    }
}
