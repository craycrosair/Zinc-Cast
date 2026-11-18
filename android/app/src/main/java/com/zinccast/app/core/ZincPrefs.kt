package com.zinccast.app.core

import android.content.Context
import android.provider.Settings
import com.zinccast.app.zinc

/**
 * User preferences. Only settings a person can change in Settings live here, plus two one-time
 * flags (coachmark, dismissed clipboard). See docs/ZINC_CAST_SETTINGS_SIMPLIFICATION.md.
 */
class ZincPrefs(context: Context) {
    private val sp = context.getSharedPreferences("zinc_prefs", Context.MODE_PRIVATE)
    private val listeners = mutableListOf<() -> Unit>()

    /** Mirrors the corner trigger, ring and bottom stack to the left (spec: mirror x only). */
    var leftHanded: Boolean
        get() = sp.getBoolean(K_LEFT, false)
        set(v) = put(K_LEFT, v)

    /** In-app "Reduce motion"; combined with the system setting by [ZincMotion]. */
    var reduceMotion: Boolean
        get() = sp.getBoolean(K_MOTION, false)
        set(v) = put(K_MOTION, v)

    /** Opens the "Go to" list instead of the ring — the non-radial navigation alternative. */
    var listNavigation: Boolean
        get() = sp.getBoolean(K_LIST, false)
        set(v) = put(K_LIST, v)

    var coachmarkDone: Boolean
        get() = sp.getBoolean(K_COACH, false)
        set(v) = put(K_COACH, v)

    /** Desktop site for the browser (per app, not per page). */
    var desktopSite: Boolean
        get() = sp.getBoolean(K_DESKTOP, false)
        set(v) = put(K_DESKTOP, v)

    /** Text of the copied link the user dismissed; that clip never reappears (N3/N4). */
    var dismissedClip: String?
        get() = sp.getString(K_CLIP, null)
        set(v) { sp.edit().putString(K_CLIP, v).apply() }

    fun addListener(l: () -> Unit) { listeners += l }

    private fun put(key: String, v: Boolean) {
        sp.edit().putBoolean(key, v).apply()
        listeners.forEach { it() }
    }

    private companion object {
        const val K_LEFT = "left_handed"
        const val K_MOTION = "reduce_motion"
        const val K_LIST = "list_navigation"
        const val K_COACH = "coachmark_done"
        const val K_DESKTOP = "desktop_site"
        const val K_CLIP = "dismissed_clip"
    }
}

/** Reduced motion = Android "Remove animations" OR the in-app setting. Read live, never cached. */
object ZincMotion {
    fun reduced(context: Context): Boolean {
        val system = try {
            Settings.Global.getFloat(context.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f) == 0f
        } catch (_: Exception) {
            false
        }
        return system || context.zinc.prefs.reduceMotion
    }
}
