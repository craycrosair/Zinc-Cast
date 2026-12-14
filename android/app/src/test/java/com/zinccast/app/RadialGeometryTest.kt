package com.zinccast.app

import com.zinccast.app.ui.navigation.RadialGeometry
import com.zinccast.app.ui.navigation.RadialGeometry.INVALID
import com.zinccast.app.ui.navigation.RadialGeometry.MIN_SCALE
import com.zinccast.app.ui.navigation.RadialGeometry.ORIGIN
import com.zinccast.app.ui.navigation.RadialGeometry.OUTSIDE
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.cos
import kotlin.math.sin

/** Gate GX of the V3 test plan, against the compact 2+4 two-tier geometry used by the ring. */
class RadialGeometryTest {
    private fun at(deg: Double, r: Double, mirrored: Boolean = false, unit: Float = 1f): Int {
        val a = Math.toRadians(deg)
        val dx = (r * cos(a)).toFloat() * unit
        val dy = (r * sin(a)).toFloat() * unit
        return RadialGeometry.sectorAt(if (mirrored) -dx else dx, dy, unit, mirrored)
    }

    @Test fun sectorCentresAndMidAnglesMapToDestinationsInBothHandednesses() {
        val expectedMids = doubleArrayOf(202.5, 247.5, 191.25, 213.75, 236.25, 258.75)
        for (k in 0 until RadialGeometry.COUNT) {
            assertEquals("midAngle k=$k", expectedMids[k], RadialGeometry.midAngle(k, false), 1e-6)
        }
        for (mirrored in listOf(false, true)) {
            for (k in 0 until RadialGeometry.COUNT) {
                val r = RadialGeometry.contentRDp(k).toDouble()
                val mid = Math.toRadians(RadialGeometry.midAngle(k, mirrored))
                val dx = (r * cos(mid)).toFloat()
                val dy = (r * sin(mid)).toFloat()
                assertEquals("k=$k mirrored=$mirrored", k, RadialGeometry.sectorAt(dx, dy, 1f, mirrored))
            }
        }
    }

    @Test fun sharedEdgesBelongToTheHigherSector() {
        // Inner tier (span 45°): shared edge at 225°
        val rIn = 95.0
        assertEquals(1, at(225.0, rIn))
        assertEquals(0, at(224.95, rIn))
        assertEquals(1, at(225.05, rIn))

        // Outer tier (span 22.5°): shared edges at 202.5°, 225°, 247.5°
        val rOut = 184.0
        assertEquals(3, at(202.5, rOut)); assertEquals(4, at(225.0, rOut)); assertEquals(5, at(247.5, rOut))
        assertEquals(2, at(202.45, rOut)); assertEquals(3, at(202.55, rOut))
        assertEquals(3, at(224.95, rOut)); assertEquals(4, at(225.05, rOut))
        assertEquals(4, at(247.45, rOut)); assertEquals(5, at(247.55, rOut))
    }

    @Test fun radialBandsGapSplitAndQuadrantEnds() {
        assertEquals(ORIGIN, at(202.5, 51.9))
        assertEquals(ORIGIN, at(202.5, 0.0))

        // Exact axial boundaries avoid float trig rounding
        assertEquals(0, RadialGeometry.sectorAt(-52f, 0f, 1f, false))
        assertEquals(0, RadialGeometry.sectorAt(-128f, 0f, 1f, false))
        assertEquals(1, RadialGeometry.sectorAt(0f, -128f, 1f, false))

        assertEquals(0, at(191.25, 132.0))
        assertEquals(2, at(191.25, 132.01))

        assertEquals(2, RadialGeometry.sectorAt(-136f, 0f, 1f, false))
        assertEquals(2, RadialGeometry.sectorAt(-220f, 0f, 1f, false))
        assertEquals(5, RadialGeometry.sectorAt(0f, -220f, 1f, false))
        assertEquals(OUTSIDE, at(191.25, 220.01))

        // Quadrant ends inclusive, outside quadrant rejected
        for ((r, lo, hi) in listOf(Triple(95.0, 0, 1), Triple(184.0, 2, 5))) {
            assertEquals(lo, at(180.0, r)); assertEquals(hi, at(270.0, r))
            assertEquals(OUTSIDE, at(179.9, r)); assertEquals(OUTSIDE, at(270.1, r)); assertEquals(OUTSIDE, at(45.0, r))
        }
        // -180 folds onto 180: a point on the left horizontal arm
        assertEquals(0, RadialGeometry.sectorAt(-95f, -0f, 1f, false))
        assertEquals(2, RadialGeometry.sectorAt(-184f, -0f, 1f, false))

        // Scaled unit
        assertEquals(2, RadialGeometry.sectorAt(-180f * 2f, -35f * 2f, 2f, false))
    }

    @Test fun nonFiniteInputAndNonPositiveUnitAreInvalid() {
        assertEquals(INVALID, RadialGeometry.sectorAt(Float.NaN, 0f, 1f, false))
        assertEquals(INVALID, RadialGeometry.sectorAt(0f, Float.POSITIVE_INFINITY, 1f, false))
        assertEquals(INVALID, RadialGeometry.sectorAt(-100f, -100f, Float.NaN, false))
        assertEquals(INVALID, RadialGeometry.sectorAt(-100f, -100f, 0f, false))
        assertEquals(INVALID, RadialGeometry.sectorAt(-100f, -100f, -1.5f, false))
    }

    @Test fun leftHandedMirrorsXKeepingHomeAndVideosHorizontal() {
        // Home (0): up-right of a bottom-left trigger, nearest the horizontal (right) arm
        val dxHome = (95 * cos(Math.toRadians(15.0))).toFloat()
        val dyHome = (-95 * sin(Math.toRadians(15.0))).toFloat()
        assertEquals(0, RadialGeometry.sectorAt(dxHome, dyHome, 1f, true))

        // Videos (2): nearest the horizontal (right) arm in outer tier
        val dxVideos = (184 * cos(Math.toRadians(10.0))).toFloat()
        val dyVideos = (-184 * sin(Math.toRadians(10.0))).toFloat()
        assertEquals(2, RadialGeometry.sectorAt(dxVideos, dyVideos, 1f, true))

        // Browser (1) and Photos (5): nearest the vertical (top) arm
        assertEquals(1, RadialGeometry.sectorAt(5f, -95f, 1f, true))
        assertEquals(5, RadialGeometry.sectorAt(5f, -184f, 1f, true))

        // Left of trigger is outside when mirrored
        assertEquals(OUTSIDE, RadialGeometry.sectorAt(-95f, -5f, 1f, true))
        assertEquals(OUTSIDE, RadialGeometry.sectorAt(-184f, -5f, 1f, true))
    }

    @Test fun scaleForBoundsAndFallbackWith220DpRadius() {
        assertEquals(1f, RadialGeometry.scaleFor(1000f, 2f), 1e-6f)
        assertEquals(1f, RadialGeometry.scaleFor(440f, 2f), 1e-6f)
        assertEquals(0.9f, RadialGeometry.scaleFor(396f, 2f), 1e-6f)
        assertEquals(MIN_SCALE, RadialGeometry.scaleFor(100f, 2f), 1e-6f)
        assertEquals(1f, RadialGeometry.scaleFor(Float.NaN, 2f), 1e-6f)
        assertEquals(1f, RadialGeometry.scaleFor(0f, 2f), 1e-6f)
        assertEquals(1f, RadialGeometry.scaleFor(400f, 0f), 1e-6f)
        assertEquals(1f, RadialGeometry.scaleFor(400f, Float.NaN), 1e-6f)
    }

    @Test fun touchTargetsMeetMinimumAtFullAndMinScale() {
        for (s in listOf(1f, MIN_SCALE)) {
            for (k in 0 until RadialGeometry.COUNT) {
                assertTrue("arcWidth k=$k s=$s", RadialGeometry.minArcWidthDp(k, s) >= 48.0)
                assertTrue("depth k=$k s=$s", RadialGeometry.depthDp(k, s) >= 48f)
            }
        }
    }

    @Test fun stackBoxContainmentAndTooLargeRejection() {
        for (s in listOf(1f, MIN_SCALE)) {
            for (k in 0 until RadialGeometry.COUNT) {
                // Inner 42x44 (at CONTENT_FRACTION = 0.57, 46x44 outer corner slightly exceeds 125.5 dp inset radius)
                val w = if (RadialGeometry.tierOf(k) == 0) 42f else 44f
                val h = 44f
                val slack = RadialGeometry.contentSlackDp(k, w * s, h * s, s)
                assertTrue("slack k=$k s=$s was $slack", slack >= 0.5)

                val oversized = RadialGeometry.contentSlackDp(k, 80f * s, 80f * s, s)
                assertTrue("oversized k=$k s=$s was $oversized", oversized < 0.0)
            }
        }
    }

    @Test fun sixSectorsSplitTwoInnerFourOuter() {
        assertEquals(6, RadialGeometry.COUNT)
        assertEquals(2, RadialGeometry.INNER_COUNT)
        assertEquals(4, RadialGeometry.OUTER_COUNT)
        for (k in 0..1) {
            assertEquals(0, RadialGeometry.tierOf(k))
            assertEquals(k, RadialGeometry.indexInTier(k))
            assertEquals(45.0, RadialGeometry.spanDeg(k), 1e-9)
        }
        for (k in 2..5) {
            assertEquals(1, RadialGeometry.tierOf(k))
            assertEquals(k - 2, RadialGeometry.indexInTier(k))
            assertEquals(22.5, RadialGeometry.spanDeg(k), 1e-9)
        }
    }

    @Test fun keyboardStepsClamp() {
        assertEquals(0, RadialGeometry.step(0, false))
        assertEquals(1, RadialGeometry.step(0, true))
        assertEquals(2, RadialGeometry.step(1, true))
        assertEquals(1, RadialGeometry.step(2, false))
        assertEquals(5, RadialGeometry.step(5, true))
        assertEquals(4, RadialGeometry.step(5, false))
    }
}
