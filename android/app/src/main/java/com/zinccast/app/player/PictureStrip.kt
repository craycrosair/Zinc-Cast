package com.zinccast.app.player

import kotlin.math.abs

/**
 * Small pictures of the video in hand, by the place they are from, so that a drag always has one near
 * the finger to show at once. At most [most]: the one farthest from where it is needed goes first.
 * Pure; [P] is a bitmap.
 */
class PictureStrip<P : Any>(private val most: Int, private val drop: (P) -> Unit = {}) {
    private val pictures = java.util.TreeMap<Long, P>()

    val size: Int get() = pictures.size

    fun put(atMs: Long, picture: P) {
        pictures.put(atMs, picture)?.let { if (it !== picture) drop(it) }
        if (pictures.size <= most) return
        val far = if (atMs - pictures.firstKey() > pictures.lastKey() - atMs) pictures.firstKey() else pictures.lastKey()
        pictures.remove(far)?.let(drop)
    }

    /** The picture nearest to [atMs], and where it is from. */
    fun near(atMs: Long): Pair<Long, P>? {
        val before = pictures.floorEntry(atMs)
        val after = pictures.ceilingEntry(atMs)
        val e = when {
            before == null -> after
            after == null || atMs - before.key <= after.key - atMs -> before
            else -> after
        } ?: return null
        return e.key to e.value
    }

    fun has(atMs: Long, withinMs: Long): Boolean = near(atMs)?.let { abs(it.first - atMs) <= withinMs } == true

    fun clear() { pictures.values.forEach(drop); pictures.clear() }

    companion object {
        /**
         * Places to fetch ahead for a video of [durationMs]: evenly spread over it, first far apart, then
         * between those, so that every part has a picture soon.
         */
        fun plan(durationMs: Long, count: Int, apartMs: Long): List<Long> {
            val n = minOf(count.toLong(), durationMs / apartMs).toInt()
            if (n <= 0) return emptyList()
            var step = Integer.highestOneBit(n)
            val order = LinkedHashSet<Int>()
            while (step > 0) { for (i in 0 until n step step) order += i; step /= 2 }
            return order.map { durationMs * (2L * it + 1) / (2L * n) }
        }
    }
}
