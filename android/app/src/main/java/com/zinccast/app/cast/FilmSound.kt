package com.zinccast.app.cast

import java.nio.ByteBuffer
import java.nio.ByteOrder

/** Which film sound a TV can't play, and the arithmetic of turning it into stereo. Pure. */
object FilmSound {
    /**
     * What to call a sound format that most TVs and every Chromecast play as silence, or null for the
     * ones that usually work. Names as on the box of the film.
     */
    fun silentOnTvs(mime: String?): String? = when (mime) {
        "audio/vnd.dts" -> "DTS"
        "audio/vnd.dts.hd", "audio/vnd.dts.hd;profile=lbr", "audio/vnd.dts.uhd;profile=p2" -> "DTS-HD"
        "audio/true-hd" -> "Dolby TrueHD"
        "audio/alac" -> "Apple Lossless"
        else -> null
    }

    /** Sampling rate to convert to and how many samples become one, or null for a rate that doesn't fit. */
    fun rate(source: Int): Pair<Int, Int>? = listOf(48_000, 44_100, 32_000)
        .firstOrNull { source % it == 0 && source / it in 1..4 }
        ?.let { it to source / it }

    /** How much of each channel goes to the left and the right, in the order Android gives them. */
    private val MIX: Map<Int, List<Pair<Float, Float>>> = run {
        val left = 1f to 0f
        val right = 0f to 1f
        val centre = 0.7f to 0.7f
        val none = 0f to 0f // the bass effect channel; stereo speakers aren't made for it
        val backLeft = 0.5f to 0f
        val backRight = 0f to 0.5f
        val back = 0.4f to 0.4f
        mapOf(
            1 to listOf(1f to 1f),
            2 to listOf(left, right),
            3 to listOf(left, right, centre),
            4 to listOf(left, right, backLeft, backRight),
            5 to listOf(left, right, centre, backLeft, backRight),
            6 to listOf(left, right, centre, none, backLeft, backRight),
            7 to listOf(left, right, centre, none, back, backLeft, backRight),
            8 to listOf(left, right, centre, none, backLeft, backRight, backLeft, backRight),
        )
    }

    /** Speech sits in the centre channel: mixed down by the book it gets too quiet, so only this much is taken off. */
    private const val SURROUND_LEVEL = 0.8f

    /**
     * 16-bit samples of [channels] channels as stereo, every [every] samples averaged into one.
     * Samples left over at the end are dropped; decoders deliver whole blocks.
     */
    fun toStereo(pcm: ByteBuffer, channels: Int, every: Int): ShortArray {
        val mix = MIX[channels] ?: MIX.getValue(2)
        val level = if (channels > 2) SURROUND_LEVEL else 1f
        val source = pcm.order(ByteOrder.nativeOrder()).asShortBuffer()
        val frames = source.remaining() / channels / every
        val out = ShortArray(frames * 2)
        var at = 0
        for (f in 0 until frames) {
            var l = 0f
            var r = 0f
            repeat(every) {
                for (c in 0 until channels) {
                    val s = source.get(at++)
                    val (toLeft, toRight) = mix.getOrElse(c) { 0f to 0f }
                    l += s * toLeft
                    r += s * toRight
                }
            }
            out[2 * f] = sample(l * level / every)
            out[2 * f + 1] = sample(r * level / every)
        }
        return out
    }

    private fun sample(v: Float): Short = Math.round(v).coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt()).toShort()
}

/**
 * Decoding times for pictures that come in decoding order with only the time they are shown. A
 * picture is decoded when the earliest one still waiting is shown, [depth] pictures ahead. Pure.
 */
class DecodeTimes(private val depth: Int) {
    private val waiting = java.util.PriorityQueue<Long>()

    fun reset() = waiting.clear()

    /** The decoding time of the next picture, shown at [shownUs]. */
    fun next(shownUs: Long): Long {
        if (waiting.isEmpty()) for (k in 1..depth) waiting += shownUs - k * FIRST_STEP_US
        waiting += shownUs
        return minOf(waiting.remove(), shownUs)
    }

    companion object {
        /** Before the first picture there is nothing to go by; closer together than real pictures. */
        private const val FIRST_STEP_US = 15_000L
        const val DEEPEST = 16

        /** How many pictures at most are decoded before one that is shown earlier. */
        fun depthOf(shownUs: List<Long>): Int {
            var deepest = 0
            for (i in shownUs.indices) {
                var before = 0
                for (j in maxOf(0, i - DEEPEST) until i) if (shownUs[j] > shownUs[i]) before++
                deepest = maxOf(deepest, before)
            }
            return deepest
        }
    }
}

/**
 * Keeps sound in step with the film while it goes through an encoder that only counts samples:
 * tells how much silence to put in or how much to leave out before each decoded block. Pure.
 */
class SoundClock(private val sampleRate: Int) {
    private var beganUs = UNSET
    private var samples = 0L

    val running: Boolean get() = beganUs != UNSET

    fun reset() { beganUs = UNSET; samples = 0 }

    /** When the sample with the number [n] since the start is heard. */
    fun timeOf(n: Long): Long = beganUs + n * 1_000_000 / sampleRate

    /**
     * A block of [count] samples belongs at [atUs]. Returns the samples of silence to add before it
     * (positive) or to drop from its beginning (negative). Small differences are rounding.
     */
    fun place(atUs: Long, count: Int): Int {
        if (!running) beganUs = atUs
        val offUs = atUs - timeOf(samples)
        val shift = if (kotlin.math.abs(offUs) < SLACK_US) 0
            else (offUs.coerceIn(-LONGEST_US, LONGEST_US) * sampleRate / 1_000_000).toInt().coerceAtLeast(-count)
        samples += count + shift
        return shift
    }

    private companion object {
        const val UNSET = Long.MIN_VALUE
        const val SLACK_US = 60_000L
        /** A longer hole is filled block by block. */
        const val LONGEST_US = 2_000_000L
    }
}
