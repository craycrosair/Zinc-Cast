package com.zinccast.app.player

import android.media.audiofx.LoudnessEnhancer
import android.util.Log

/**
 * Makes a quiet film louder than the phone's full volume, with Android's own effect. It holds back
 * loud passages instead of cutting them off. Works on this app's sound only, and ends with it.
 */
class SoundBoost {
    private var effect: LoudnessEnhancer? = null
    private var session = 0

    /** Sets the gain (thousandths of a bel, 0 = none) for the player's audio [session]. False: this phone can't. */
    fun apply(session: Int, gainMb: Int): Boolean {
        if (session != this.session) release()
        if (gainMb <= 0 && effect == null) return true
        return try {
            val e = effect ?: LoudnessEnhancer(session).also { effect = it; this.session = session }
            e.setTargetGain(gainMb.coerceAtLeast(0))
            e.setEnabled(gainMb > 0)
            true
        } catch (e: RuntimeException) { // some phones come without the effect
            Log.w("ZincPlayer", "no louder sound: ${e.javaClass.simpleName}")
            release()
            false
        }
    }

    fun release() {
        runCatching { effect?.release() }
        effect = null
        session = 0
    }
}
