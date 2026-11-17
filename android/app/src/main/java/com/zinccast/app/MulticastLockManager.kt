package com.zinccast.app

import android.content.Context
import android.net.wifi.WifiManager
import android.util.Log

/**
 * MulticastLockManager manages the Wi-Fi MulticastLock required on Android for SSDP UDP multicast reception.
 *
 * Requirements:
 * - Acquire lock ONLY during active SSDP discovery.
 * - Release immediately on success, error, timeout, cancellation, or activity stop/destroy.
 * - Tagged cleanly for power management diagnostics.
 */
object MulticastLockManager {

    private const val TAG = "ZincMulticastLock"
    private const val LOCK_TAG = "zinc_cast_ssdp_lock"

    private var multicastLock: WifiManager.MulticastLock? = null
    private val lockSync = Any()

    /**
     * Acquires the Wi-Fi multicast lock for SSDP packet reception.
     */
    fun acquire(context: Context): Boolean {
        synchronized(lockSync) {
            try {
                if (multicastLock == null) {
                    val wifiManager = context.applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager
                    if (wifiManager == null) {
                        Log.w(TAG, "WifiManager unavailable; cannot create MulticastLock")
                        return false
                    }
                    multicastLock = wifiManager.createMulticastLock(LOCK_TAG).apply {
                        setReferenceCounted(false)
                    }
                }

                multicastLock?.let { lock ->
                    if (!lock.isHeld) {
                        lock.acquire()
                        Log.i(TAG, "Wi-Fi MulticastLock acquired for SSDP discovery")
                    }
                    return true
                }
            } catch (e: Exception) {
                Log.e(TAG, "Failed to acquire MulticastLock: ${e.message}", e)
            }
            return false
        }
    }

    /**
     * Releases the multicast lock immediately to prevent battery drain.
     */
    fun release() {
        synchronized(lockSync) {
            try {
                multicastLock?.let { lock ->
                    if (lock.isHeld) {
                        lock.release()
                        Log.i(TAG, "Wi-Fi MulticastLock released")
                    }
                }
            } catch (e: Exception) {
                Log.e(TAG, "Failed to release MulticastLock: ${e.message}", e)
            }
        }
    }

    /**
     * Checks if the multicast lock is currently held.
     */
    fun isHeld(): Boolean {
        synchronized(lockSync) {
            return multicastLock?.isHeld == true
        }
    }
}
