package com.zinccast.app

import android.app.Application
import android.content.Context
import android.net.ConnectivityManager
import android.net.LinkProperties
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.util.Log
import com.zinccast.app.core.ZincPlatform
import com.zinccast.core.ZincEngine
import java.net.Inet4Address

/**
 * Process-scoped owner of the Rust engine.
 *
 * The engine lives as long as the process, not an Activity, so discovery results and the
 * cast session survive configuration changes. The Wi-Fi network callback tells the engine
 * which local IPv4 address to send SSDP from (so M-SEARCH leaves on Wi-Fi, not mobile data
 * or a VPN), and when to rediscover.
 */
class ZincApplication : Application() {

    lateinit var engine: ZincEngine
        private set

    override fun onCreate() {
        super.onCreate()
        androidx.appcompat.app.AppCompatDelegate.setDefaultNightMode(
            androidx.appcompat.app.AppCompatDelegate.MODE_NIGHT_YES
        )
        ZincPlatform.init(this)
        engine = ZincEngine()
        registerWifiCallback()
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
            engine.notifyNetworkChanged(available, ipv4)
        } catch (e: Exception) {
            Log.w(TAG, "notifyNetworkChanged failed: ${e.message}")
        }
    }

    companion object {
        private const val TAG = "ZincApplication"
    }
}
