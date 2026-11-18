package com.zinccast.app.ui.navigation

import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.floor
import kotlin.math.hypot
import kotlin.math.roundToInt

/**
 * The one geometry for the Quarter-Donut ring (spec rev 4, "Live radial tracking"). Drawing,
 * tap hit-testing, Gesture Scrubbing and accessibility bounds all call these functions.
 *
 * Screen space, y down. Right-handed: four 22.5° sectors from 180° (Home, the horizontal arm)
 * to 270° (Live, the vertical arm). Left-handed mirrors x only, so Home stays nearest the
 * horizontal arm.
 */
object RadialGeometry {
    const val COUNT = 4
    const val SPAN_DEG = 22.5
    const val START_DEG = 180.0
    const val R1_DP = 72f
    const val R2_DP = 200f
    const val LABEL_R_DP = 136f
    const val ACTIVATE_DP = 8f

    const val ORIGIN = -1
    const val OUTSIDE = -2
    const val INVALID = -3

    /**
     * Sector index 0..3 for a point relative to the trigger centre, or [ORIGIN] (inside r1),
     * [OUTSIDE] (beyond r2 or outside the quadrant), [INVALID] (non-finite input).
     * r1 and r2 are inclusive. Shared interior edges belong to the higher index.
     */
    fun sectorAt(dx: Float, dy: Float, r1: Float, r2: Float, mirrored: Boolean): Int {
        if (!dx.isFinite() || !dy.isFinite()) return INVALID
        val x = if (mirrored) -dx.toDouble() else dx.toDouble()
        val y = dy.toDouble()
        val r = hypot(x, y)
        if (r < r1) return ORIGIN
        if (r > r2) return OUTSIDE
        var a = Math.toDegrees(atan2(y, x))
        if (a < 0) a += 360.0
        var t = (a - START_DEG) / SPAN_DEG
        if (t < 0.0 || t > COUNT.toDouble()) return OUTSIDE
        val nearest = t.roundToInt()
        // Float pointer input: snap within 1e-6 sector units (~0.00002°) so exact edges are deterministic.
        if (nearest in 1 until COUNT && abs(t - nearest) < 1e-6) t = nearest.toDouble()
        return minOf(COUNT - 1, floor(t).toInt())
    }

    /** Start angle (degrees, screen space, for Canvas.arcTo) of sector [k]; sweep is +[SPAN_DEG]. */
    fun startAngle(k: Int, mirrored: Boolean): Float =
        if (!mirrored) (START_DEG + SPAN_DEG * k).toFloat()
        else (360.0 - SPAN_DEG * (k + 1)).toFloat()

    /** Centre angle of sector [k] in screen space. */
    fun midAngle(k: Int, mirrored: Boolean): Double = startAngle(k, mirrored) + SPAN_DEG / 2

    /** Keyboard order: Up/Left move toward Live (+1), Down/Right toward Home (−1); clamped. */
    fun step(k: Int, towardLive: Boolean): Int = (if (towardLive) k + 1 else k - 1).coerceIn(0, COUNT - 1)
}
