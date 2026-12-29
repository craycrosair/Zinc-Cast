package com.zinccast.app.ui.remote

import kotlin.math.atan2
import kotlin.math.hypot

/** Where the keys of the round remote are, in units of 1/400 of its size, from its middle. Pure. */
object DialGeometry {
    const val SIZE = 400f
    const val CORE_R = 47f
    const val PROGRESS_R = 53f

    private const val INNER_R1 = 58f
    private const val INNER_R2 = 124f
    private const val OUTER_R1 = 129f
    private const val OUTER_R2 = 199f

    /** [start] and [sweep] in degrees clockwise from the right, as Canvas has them. */
    enum class Zone(
        val r1: Float, val r2: Float, val start: Float, val sweep: Float, val gap: Float,
        val filletIn: Float, val filletOut: Float, val contentR: Float, val iconDp: Float,
        /** How wide a label can be. */
        val labelRoom: Float,
        val repeats: Boolean = false,
    ) {
        CORE(0f, CORE_R, 0f, 360f, 0f, 0f, 0f, 0f, 0f, 0f),
        UP(INNER_R1, INNER_R2, -135f, 90f, 3.4f, 9f, 14f, 92f, 25f, 90f, repeats = true),
        RIGHT(INNER_R1, INNER_R2, -45f, 90f, 3.4f, 9f, 14f, 92f, 27f, 60f),
        DOWN(INNER_R1, INNER_R2, 45f, 90f, 3.4f, 9f, 14f, 92f, 25f, 90f, repeats = true),
        LEFT(INNER_R1, INNER_R2, 135f, 90f, 3.4f, 9f, 14f, 92f, 27f, 60f),
        TOP_LEFT(OUTER_R1, OUTER_R2, 180f, 90f, 2f, 9f, 14f, 164f, 21f, 76f),
        TOP_RIGHT(OUTER_R1, OUTER_R2, 270f, 90f, 2f, 9f, 14f, 164f, 21f, 76f),
        BOTTOM_RIGHT(OUTER_R1, OUTER_R2, 0f, 90f, 2f, 9f, 14f, 164f, 21f, 76f),
        BOTTOM_LEFT(OUTER_R1, OUTER_R2, 90f, 90f, 2f, 9f, 14f, 164f, 21f, 76f),
    }

    /** The key at a point, or null outside the circle. The gaps belong to the nearest key. */
    fun zoneAt(x: Float, y: Float): Zone? {
        val r = hypot(x, y)
        if (!r.isFinite() || r > OUTER_R2 + 5f) return null
        if (r <= (PROGRESS_R + INNER_R1) / 2f) return Zone.CORE
        val a = angle(x, y)
        return if (r <= (INNER_R2 + OUTER_R1) / 2f) when {
            a > -135f && a <= -45f -> Zone.UP
            a > -45f && a <= 45f -> Zone.RIGHT
            a > 45f && a <= 135f -> Zone.DOWN
            else -> Zone.LEFT
        } else when {
            a <= -90f -> Zone.TOP_LEFT
            a <= 0f -> Zone.TOP_RIGHT
            a <= 90f -> Zone.BOTTOM_RIGHT
            else -> Zone.BOTTOM_LEFT
        }
    }

    /** -180 to 180 degrees, clockwise from the right. */
    fun angle(x: Float, y: Float): Float = Math.toDegrees(atan2(y.toDouble(), x.toDouble())).toFloat()

    /** The short way from one angle to another. */
    fun between(from: Float, to: Float): Float {
        var d = (to - from) % 360f
        if (d > 180f) d -= 360f
        if (d < -180f) d += 360f
        return d
    }

    /**
     * How far a turn by [degrees] moves in a video of [durationMs]: a full turn is a twelfth of it,
     * and at least a minute, so that a short clip isn't over at once and a film doesn't take for ever.
     */
    fun moved(degrees: Float, durationMs: Long): Long =
        (degrees / 360.0 * maxOf(60_000L, durationMs / 12)).toLong()
}
