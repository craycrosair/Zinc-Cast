package com.zinccast.app.core

import android.content.Context

/**
 * One-time native platform initialisation.
 *
 * Loads `libzinc_ffi.so` through `System.loadLibrary`, which makes the JNI entry point
 * resolvable (UniFFI itself loads the same library through JNA). Then it hands the
 * application [Context] to `rustls-platform-verifier`, so TLS performed by the Rust core
 * verifies certificates against the Android system trust store.
 *
 * This is the only hand-written JNI call left. Everything else goes through the generated
 * UniFFI bindings in `com.zinccast.core`.
 */
object ZincPlatform {
    @Volatile
    private var initialized = false

    @Synchronized
    fun init(context: Context) {
        if (initialized) return
        System.loadLibrary("zinc_ffi")
        nativeInit(context.applicationContext)
        initialized = true
    }

    @JvmStatic
    private external fun nativeInit(context: Context)
}
