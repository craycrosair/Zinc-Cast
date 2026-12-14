package com.zinccast.app.ui.navigation

import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.hypot
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * The one geometry for the two-tier Quarter-Donut ring. Drawing, tap hit-testing,
 * Gesture Scrubbing and accessibility bounds all call these functions.
 *
 * All radii are in dp; functions taking [unit] receive pixels per dp (`density * ringScale`).
 *
 * Screen space, y down. Right-handed:
 * - Inner tier (sectors 0..1, radii 52–128 dp): two 45° sectors from 180° (Home, horizontal arm)
 *   to 270° (Browser, vertical arm).
 * - Outer tier (sectors 2..5, radii 136–220 dp): four 22.5° sectors from 180° (Videos, horizontal arm)
 *   to 270° (Photos, vertical arm).
 * Left-handed mirrors x only, keeping Home / Videos nearest the horizontal arm.
 */
object RadialGeometry {
    const val COUNT = 6
    const val INNER_COUNT = 2
    const val OUTER_COUNT = 4
    const val START_DEG = 180.0

    const val INNER_R1_DP = 52f
    const val INNER_R2_DP = 128f
    const val INNER_SPAN_DEG = 45.0

    const val OUTER_R1_DP = 136f
    const val OUTER_R2_DP = 220f
    const val OUTER_SPAN_DEG = 22.5

    const val TIER_SPLIT_DP = 132f
    const val CONTENT_FRACTION = 0.57f
    const val ACTIVATE_DP = 8f
    const val MIN_SCALE = 0.85f
    const val RIM_SPAN_DEG = 90.0 / 6

    const val ORIGIN = -1
    const val OUTSIDE = -2
    const val INVALID = -3

    /** Tier index for sector [k]: 0 = inner (0..1), 1 = outer (2..5). */
    fun tierOf(k: Int): Int = if (k < INNER_COUNT) 0 else 1

    /** Inner radius in dp of the tier containing sector [k]. */
    fun r1Dp(k: Int): Float = if (tierOf(k) == 0) INNER_R1_DP else OUTER_R1_DP

    /** Outer radius in dp of the tier containing sector [k]. */
    fun r2Dp(k: Int): Float = if (tierOf(k) == 0) INNER_R2_DP else OUTER_R2_DP

    /** Angular span in degrees of sector [k]. */
    fun spanDeg(k: Int): Double = if (tierOf(k) == 0) INNER_SPAN_DEG else OUTER_SPAN_DEG

    /** 0-based index of sector [k] within its tier. */
    fun indexInTier(k: Int): Int = if (tierOf(k) == 0) k else k - INNER_COUNT

    /** Radius in dp of the centre of sector [k]'s upright icon-over-label stack. */
    fun contentRDp(k: Int): Float = r1Dp(k) + CONTENT_FRACTION * (r2Dp(k) - r1Dp(k))

    /**
     * Minimum slack in dp between an upright (axis-aligned, screen space) box of [boxWDp] × [boxHDp]
     * (already in dp at [scale]) centred at ([contentRDp] * [scale], [midAngle]) in right-handed space
     * and the inset sector boundaries. A value >= 0 means the box is fully inside the inset sector.
     */
    fun contentSlackDp(
        k: Int,
        boxWDp: Float,
        boxHDp: Float,
        scale: Float,
        gapDeg: Double = 2.4,
        insetDp: Float = 2.5f,
    ): Double {
        val midRad = Math.toRadians(midAngle(k, mirrored = false))
        val rc = contentRDp(k).toDouble() * scale
        val cx = rc * cos(midRad)
        val cy = rc * sin(midRad)
        val hw = boxWDp.toDouble() / 2.0
        val hh = boxHDp.toDouble() / 2.0

        val inR = r1Dp(k).toDouble() * scale + insetDp.toDouble()
        val outR = r2Dp(k).toDouble() * scale - insetDp.toDouble()
        val startDeg = startAngle(k, mirrored = false).toDouble()
        val aMin = startDeg + gapDeg / 2.0
        val aMax = startDeg + spanDeg(k) - gapDeg / 2.0

        var minSlack = Double.POSITIVE_INFINITY
        for (sx in -1..1 step 2) {
            for (sy in -1..1 step 2) {
                val x = cx + sx * hw
                val y = cy + sy * hh
                val r = hypot(x, y)
                var a = Math.toDegrees(atan2(y, x))
                if (a < 0) a += 360.0

                minSlack = minOf(
                    minSlack,
                    r - inR,
                    outR - r,
                    Math.toRadians(a - aMin) * r,
                    Math.toRadians(aMax - a) * r,
                )
            }
        }
        return minSlack
    }

    /** Outermost ring radius in dp. */
    fun outerRadiusDp(): Float = OUTER_R2_DP

    /**
     * Global sector index 0..5 for a point relative to the trigger centre, or [ORIGIN] (inside inner r1),
     * [OUTSIDE] (beyond outer r2 or outside the quadrant), [INVALID] (non-finite input or non-positive [unit]).
     * The 128–136 dp radial gap splits at 132 dp (<= 132 is inner, > 132 is outer); outer/inner bounds are inclusive.
     * Shared interior angular edges belong to the higher index.
     */
    fun sectorAt(dx: Float, dy: Float, unit: Float, mirrored: Boolean): Int {
        if (!dx.isFinite() || !dy.isFinite() || !unit.isFinite() || unit <= 0f) return INVALID
        val x = if (mirrored) -dx.toDouble() else dx.toDouble()
        val y = dy.toDouble()
        val r = hypot(x, y) / unit.toDouble()
        if (r < INNER_R1_DP) return ORIGIN
        if (r > OUTER_R2_DP) return OUTSIDE

        val inner = r <= TIER_SPLIT_DP
        val span = if (inner) INNER_SPAN_DEG else OUTER_SPAN_DEG
        val tierCount = if (inner) INNER_COUNT else OUTER_COUNT
        val base = if (inner) 0 else INNER_COUNT

        var a = Math.toDegrees(atan2(y, x))
        if (a < 0) a += 360.0
        var t = (a - START_DEG) / span
        if (t < 0.0 || t > tierCount.toDouble()) return OUTSIDE
        val nearest = t.roundToInt()
        // Float pointer input: snap within 1e-6 sector units so exact edges are deterministic.
        if (nearest in 1 until tierCount && abs(t - nearest) < 1e-6) t = nearest.toDouble()
        return base + minOf(tierCount - 1, floor(t).toInt())
    }

    /** Start angle (degrees, screen space, for Canvas.arcTo) of sector [k]; sweep is +[spanDeg]. */
    fun startAngle(k: Int, mirrored: Boolean): Float {
        val span = spanDeg(k)
        val i = indexInTier(k)
        return if (!mirrored) (START_DEG + span * i).toFloat()
        else (360.0 - span * (i + 1)).toFloat()
    }

    /** Centre angle of sector [k] in screen space. */
    fun midAngle(k: Int, mirrored: Boolean): Double = startAngle(k, mirrored) + spanDeg(k) / 2.0

    /** Start angle (degrees, screen space) of trigger rim segment [k] (6 equal segments over 90°). */
    fun rimStart(k: Int, mirrored: Boolean): Float =
        if (!mirrored) (START_DEG + RIM_SPAN_DEG * k).toFloat()
        else (360.0 - RIM_SPAN_DEG * (k + 1)).toFloat()

    /** Keyboard order: Up/Left move toward Photos (+1), Down/Right toward Home (−1); clamped. */
    fun step(k: Int, towardLive: Boolean): Int = (if (towardLive) k + 1 else k - 1).coerceIn(0, COUNT - 1)

    /** Ring scale factor in [MIN_SCALE]..1f so a 220 dp ring fits inside [availablePx]. */
    fun scaleFor(availablePx: Float, density: Float): Float {
        if (availablePx.isNaN() || availablePx <= 0f || !density.isFinite() || density <= 0f) return 1f
        return (availablePx / (OUTER_R2_DP * density)).coerceIn(MIN_SCALE, 1f)
    }

    /** Arc width in dp along the content radius of sector [k] at [scale]. */
    fun minArcWidthDp(k: Int, scale: Float): Double = contentRDp(k) * scale * Math.toRadians(spanDeg(k))

    /** Radial depth in dp of sector [k] at [scale]. */
    fun depthDp(k: Int, scale: Float): Float = (r2Dp(k) - r1Dp(k)) * scale
}
