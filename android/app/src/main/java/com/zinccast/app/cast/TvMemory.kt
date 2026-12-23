package com.zinccast.app.cast

import android.content.Context
import androidx.core.content.edit
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * The DLNA TV chosen last, so the app is connected to it again as soon as it is seen. Chosen means
 * chosen by the user: nothing is ever cast by remembering. Stays on this phone. (The Cast SDK
 * remembers a Chromecast by itself.)
 */
class TvMemory(context: Context) {
    private val sp = context.getSharedPreferences("zinc_tv", Context.MODE_PRIVATE)

    val id: String? get() = sp.getString(K_ID, null)
    /** Set for a TV that was added by its address, because a search may not find it. */
    val location: String? get() = sp.getString(K_LOCATION, null)

    fun remember(id: String) {
        if (id == this.id) return
        // A TV added by address a moment ago is the one that is chosen now.
        val location = sp.getString(K_ADDED, null)?.split('\n', limit = 2)?.takeIf { it.size == 2 && it[0] == id }?.get(1)
        sp.edit { putString(K_ID, id); putString(K_LOCATION, location); remove(K_ADDED) }
    }

    fun added(id: String, location: String) {
        if (id == this.id) sp.edit { putString(K_LOCATION, location) } else sp.edit { putString(K_ADDED, "$id\n$location") }
    }

    fun forget() = sp.edit { clear() }

    private companion object {
        const val K_ID = "id"; const val K_LOCATION = "location"; const val K_ADDED = "added"
    }
}

/**
 * Asks a TV that stopped answering again and again, less and less often, until it answers or
 * [GIVE_UP_MS] have passed. A Wi-Fi hiccup or a TV that restarts then needs no tap.
 */
class Reconnector(private val scope: CoroutineScope, private val ask: suspend () -> Boolean) {
    private var job: Job? = null
    val active: Boolean get() = job?.isActive == true
    /** Every pause was used up; only [restart] begins again. */
    private var gaveUp = false

    /** Begins, unless it is running or has given up on this drop. */
    fun start() { if (!active && !gaveUp) run() }

    /** The user asked, or the network is back: from the beginning. */
    fun restart() { stop(); run() }

    /** The TV answers, or there is none any more. */
    fun stop() { job?.cancel(); job = null; gaveUp = false }

    private fun run() {
        job = scope.launch {
            for (pause in pauses()) {
                delay(pause)
                if (ask()) return@launch
            }
            gaveUp = true
        }
    }

    companion object {
        const val GIVE_UP_MS = 10 * 60_000L

        /** 1, 2, 4, 8, 16, then every 30 seconds. */
        fun pauses(): Sequence<Long> = sequence {
            var pause = 1_000L
            var sum = 0L
            while (sum + pause <= GIVE_UP_MS) {
                yield(pause)
                sum += pause
                pause = (pause * 2).coerceAtMost(30_000L)
            }
        }
    }
}
