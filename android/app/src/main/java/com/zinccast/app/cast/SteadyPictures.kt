package com.zinccast.app.cast

import com.zinccast.app.player.MatroskaIndex.uint

/**
 * Even picture times for a film whose own ones waver.
 *
 * A phone's camera writes down when each picture was taken, up to a third of a millisecond early or late. On an
 * LG TV (43NANO79, 2026-12-30) such a film went black for half a second again and again if it also had
 * a mark to turn it upright. Of five test films only the one with the mark, wavering times and the colour
 * note below did; with even times and a matching note the same film stayed steady. Pure.
 */
object SteadyPictures {
    /** No picture is shown further from its real time than this, so that lips and voice stay together. */
    private const val FURTHEST_MS = 40
    /** A rate that really changes more often than this is left alone. */
    private const val SHORTEST_S = 5
    private const val MOST_PICTURES = 5_000_000L

    /**
     * The content of an MP4's "stts" box with as few different picture lengths as possible, in as many
     * bytes as [stts]. Null if there is nothing to gain or it makes no sense.
     */
    fun even(stts: ByteArray, timescale: Long): ByteArray? {
        if (stts.size < 8 || timescale !in 1..10_000_000) return null
        val n = uint(stts, 4, 8)!!
        if (n < 2 || 8 + n * 8 > stts.size) return null
        val furthest = maxOf(1, timescale * FURTHEST_MS / 1000)
        val parts = ArrayList<LongArray>() // how many pictures, how long each
        var real = 0L // where the picture at hand really ends
        var from = 0L // where this part begins as it will be shown
        var count = 0L
        var least = 1L
        var most = Long.MAX_VALUE
        var pictures = 0L
        fun close(end: Long) {
            val each = Math.floorDiv(2 * (end - from) + count, 2 * count).coerceIn(least, most)
            parts += longArrayOf(count, each)
            from += count * each
            count = 0; least = 1; most = Long.MAX_VALUE
        }
        /** Takes the picture that ends at [real] into this part, if one length can serve them all. */
        fun fits(): Boolean {
            val low = maxOf(least, -Math.floorDiv(-(real - furthest - from), count + 1))
            val high = minOf(most, Math.floorDiv(real + furthest - from, count + 1))
            if (low > high) return false
            least = low; most = high; count++
            return true
        }
        for (i in 0 until n.toInt()) {
            val many = uint(stts, 8 + i * 8, 12 + i * 8)!!
            val each = uint(stts, 12 + i * 8, 16 + i * 8)!!
            pictures += many
            if (many == 0L || pictures > MOST_PICTURES || each > 3600 * timescale) return null
            for (k in 0 until many) {
                val before = real
                real += each
                if (!fits()) {
                    if (count == 0L) return null
                    close(before)
                    if (!fits()) return null
                }
            }
        }
        close(real)
        if (parts.size >= n || parts.size > 1 && real / parts.size < SHORTEST_S * timescale) return null
        // As many entries as before: the ones too many hold a single picture each.
        var spare = n - parts.size
        val out = stts.copyOf()
        var at = 8
        fun put(v: Long) { for (b in 3 downTo 0) out[at++] = (v shr (b * 8)).toByte() }
        for ((many, each) in parts.map { it[0] to it[1] }) {
            val single = minOf(spare, many - 1)
            spare -= single
            for (k in 0 until single) { put(1); put(each) }
            put(many - single); put(each)
        }
        return out.takeIf { spare == 0L && !it.contentEquals(stts) }
    }

    /**
     * The colour note (content of a "colr" box) of these cameras names BT.601's numbers as 6 where the
     * pictures themselves say 5. Both mean the same; the bytes to put [COLOUR_AT] in it, or null.
     */
    fun colour(colr: ByteArray): ByteArray? = byteArrayOf(0, 5).takeIf {
        colr.size >= 10 && String(colr, 0, 4, Charsets.ISO_8859_1) == "nclx" && uint(colr, 4, 6) == 5L && uint(colr, COLOUR_AT, 10) == 6L
    }

    const val COLOUR_AT = 8
}
