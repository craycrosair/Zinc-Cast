package com.zinccast.app

import android.app.Application
import android.content.Context
import android.net.ConnectivityManager
import android.net.LinkProperties
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.util.Log
import com.zinccast.app.core.Stores
import com.zinccast.app.core.ZincPlatform
import com.zinccast.app.core.ZincPrefs
import com.zinccast.core.ZincEngine
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.net.Inet4Address

/**
 * Process-scoped owner of the Rust engine and the app's small persistent stores.
 *
 * Startup (docs/ZINC_CAST_STARTUP_AND_LOADING_FINAL_SPEC.md):
 * - [boot] runs the critical path off the main thread: native library load + TLS platform init,
 *   engine construction (Tokio runtime), and the first read of the local stores.
 * - Discovery is never part of boot; MainActivity starts it after the loader has finished.
 * - The result is cached for the process lifetime, so a warm start or activity recreation never
 *   shows the loader again. A failed boot can be retried.
 */
class ZincApplication : Application() {

    private val appScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    @Volatile
    private var engineRef: ZincEngine? = null
    private var bootDeferred: Deferred<ZincEngine>? = null

    /** The engine. Only valid after [boot] has completed ([isEngineReady]). */
    val engine: ZincEngine
        get() = engineRef ?: error("ZincEngine accessed before boot completed")

    val isEngineReady: Boolean get() = engineRef != null

    lateinit var prefs: ZincPrefs
        private set
    lateinit var stores: Stores
        private set

    override fun onCreate() {
        super.onCreate()
        prefs = ZincPrefs(this)
        stores = Stores(this)
    }

    /** Starts (or joins) the boot critical path. Safe to call repeatedly; a failed boot restarts. */
    fun boot(): Deferred<ZincEngine> {
        bootDeferred?.let { existing ->
            if (!existing.isCompleted || existing.getCompletionExceptionOrNull() == null) return existing
        }
        val result = CompletableDeferred<ZincEngine>()
        bootDeferred = result
        appScope.launch {
            try {
                val engine = withContext(Dispatchers.Default) {
                    ZincPlatform.init(this@ZincApplication)
                    val e = ZincEngine()
                    stores.warmUp()
                    e
                }
                engineRef = engine
                registerWifiCallback()
                result.complete(engine)
            } catch (t: Throwable) {
                Log.e(TAG, "Boot failed", t)
                result.completeExceptionally(t)
            }
        }
        return result
    }

    private fun registerWifiCallback() {
        val cm = getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return
        val request = NetworkRequest.Builder()
            .addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
            .build()
        cm.registerNetworkCallback(request, object : ConnectivityManager.NetworkCallback() {
            override fun onLinkPropertiesChanged(network: Network, lp: LinkProperties) {
                val ipv4 = lp.linkAddresses
                    .map { it.address }
                    .firstOrNull { it is Inet4Address && !it.isLoopbackAddress }
                    ?.hostAddress
                report(true, ipv4)
            }

            override fun onLost(network: Network) {
                report(false, null)
            }
        })
    }

    private fun report(available: Boolean, ipv4: String?) {
        try {
            engineRef?.notifyNetworkChanged(available, ipv4)
        } catch (e: Exception) {
            Log.w(TAG, "notifyNetworkChanged failed: ${e.message}")
        }
    }

    companion object {
        private const val TAG = "ZincApplication"
    }
}

val Context.zinc: ZincApplication get() = applicationContext as ZincApplication
