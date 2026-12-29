package com.zinccast.app.media

import android.support.v4.media.session.MediaSessionCompat
import android.util.Log

/**
 * Android's own media controls have no stop button. They let a person put away media that is paused, which
 * reaches the app as a stop, but they also send one by themselves, seen on Android 15 while a video played.
 * So a stop from them counts only while nothing plays. Headsets, cars and this app's own buttons always count.
 */
object UnaskedStop {
    private const val SYSTEM_UI = "com.android.systemui"

    /** Pure: whether a stop sent by [from] is to be ignored. */
    fun ignores(from: String?, playing: Boolean): Boolean = playing && from == SYSTEM_UI

    /** For the stop that [session]'s callback is handling now. */
    fun ignored(session: MediaSessionCompat, playing: Boolean): Boolean {
        val from = runCatching { session.currentControllerInfo.packageName }.getOrNull()
        return ignores(from, playing).also { if (it) Log.i("ZincMain", "a stop from Android's media controls was ignored") }
    }
}
