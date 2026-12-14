package com.zinccast.app.core

import java.util.WeakHashMap

/**
 * Process-wide memory-pressure fan-out (Batch D2, DL-12).
 *
 * In-memory caches (artwork, photos, video thumbnails) register here; [ZincApplication] forwards
 * Android's `onTrimMemory`/`onLowMemory`. Registration is weak, so a screen's cache never outlives
 * the screen because of this registry. Pure Kotlin (Android levels are passed as plain ints).
 */
object MemoryTrim {

    /** How much a cache should give back. */
    enum class Level {
        /** The UI went to the background, or memory is getting low: keep about half. */
        REDUCE,
        /** Memory is critically low, or the process is a likely kill candidate: drop everything. */
        CLEAR,
    }

    fun interface Trimmable {
        fun trim(level: Level)
    }

    // ComponentCallbacks2 levels (Android SDK constants, copied so this stays JVM-testable).
    const val TRIM_MEMORY_RUNNING_MODERATE = 5
    const val TRIM_MEMORY_RUNNING_LOW = 10
    const val TRIM_MEMORY_RUNNING_CRITICAL = 15
    const val TRIM_MEMORY_UI_HIDDEN = 20
    const val TRIM_MEMORY_BACKGROUND = 40

    private val members = WeakHashMap<Trimmable, Unit>()

    /** What to do for an Android trim level; null = nothing (moderate pressure while visible). */
    fun levelFor(androidLevel: Int): Level? = when {
        androidLevel >= TRIM_MEMORY_BACKGROUND -> Level.CLEAR
        androidLevel >= TRIM_MEMORY_UI_HIDDEN -> Level.REDUCE
        androidLevel >= TRIM_MEMORY_RUNNING_CRITICAL -> Level.CLEAR
        androidLevel >= TRIM_MEMORY_RUNNING_LOW -> Level.REDUCE
        else -> null
    }

    /** Registers [t] until it is garbage-collected. The caller must keep a strong reference. */
    fun register(t: Trimmable) {
        synchronized(members) { members[t] = Unit }
    }

    /** Trims every live member; one member failing never stops the others. Returns how many ran. */
    fun dispatch(level: Level): Int {
        val live = synchronized(members) { members.keys.toList() }
        var ran = 0
        for (m in live) {
            if (runCatching { m.trim(level) }.isSuccess) ran++
        }
        return ran
    }

    /** Android entry point: maps the level, then trims. */
    fun onTrimMemory(androidLevel: Int): Int = levelFor(androidLevel)?.let(::dispatch) ?: 0

    internal fun size(): Int = synchronized(members) { members.size }
}
