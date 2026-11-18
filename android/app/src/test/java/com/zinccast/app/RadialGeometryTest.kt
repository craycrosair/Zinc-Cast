package com.zinccast.app

import com.zinccast.app.ui.navigation.RadialGeometry
import com.zinccast.app.ui.navigation.RadialGeometry.INVALID
import com.zinccast.app.ui.navigation.RadialGeometry.ORIGIN
import com.zinccast.app.ui.navigation.RadialGeometry.OUTSIDE
import org.junit.Assert.assertEquals
import org.junit.Test
import kotlin.math.cos
import kotlin.math.sin

/** Gate GX of the V3 test plan, against the production geometry used by the ring. */
class RadialGeometryTest {
    private val r1 = 72f; private val r2 = 200f

    private fun at(deg: Double, r: Double = 136.0, mirrored: Boolean = false): Int {
        val a = Math.toRadians(deg)
        val dx = (r * cos(a)).toFloat(); val dy = (r * sin(a)).toFloat()
        return RadialGeometry.sectorAt(if (mirrored) -dx else dx, dy, r1, r2, mirrored)
    }

    @Test fun sectorCentresMapToDestinations() {
        assertEquals(0, at(191.25)); assertEquals(1, at(213.75)); assertEquals(2, at(236.25)); assertEquals(3, at(258.75))
    }

    @Test fun sharedEdgesBelongToTheHigherSector() {
        assertEquals(1, at(202.5)); assertEquals(2, at(225.0)); assertEquals(3, at(247.5))
        assertEquals(0, at(202.45)); assertEquals(1, at(202.55))
    }

    @Test fun quadrantEndsAreInclusiveAndOutsideIsRejected() {
        assertEquals(0, at(180.0)); assertEquals(3, at(270.0))
        assertEquals(OUTSIDE, at(179.9)); assertEquals(OUTSIDE, at(270.1)); assertEquals(OUTSIDE, at(45.0))
        // -180 folds onto 180 (Home): a point exactly on the left horizontal arm
        assertEquals(0, RadialGeometry.sectorAt(-136f, -0f, r1, r2, false))
    }

    @Test fun radialBandIsInclusive() {
        assertEquals(0, at(190.0, 72.0)); assertEquals(0, at(190.0, 200.0))
        assertEquals(ORIGIN, at(190.0, 71.0)); assertEquals(OUTSIDE, at(190.0, 201.0)); assertEquals(ORIGIN, at(190.0, 0.0))
    }

    @Test fun nonFiniteInputIsRejected() {
        assertEquals(INVALID, RadialGeometry.sectorAt(Float.NaN, 0f, r1, r2, false))
        assertEquals(INVALID, RadialGeometry.sectorAt(0f, Float.POSITIVE_INFINITY, r1, r2, false))
    }

    @Test fun leftHandedMirrorsXKeepingHomeOnTheHorizontalArm() {
        // mirrored: Home is up-right of a bottom-left trigger, nearest the horizontal (right) arm
        val dyHome = (136 * sin(Math.toRadians(191.25))).toFloat()
        val dxRight = (-136 * cos(Math.toRadians(191.25))).toFloat() // positive x
        assertEquals(0, RadialGeometry.sectorAt(dxRight, dyHome, r1, r2, true))
        assertEquals(3, RadialGeometry.sectorAt(5f, -136f, r1, r2, true))
        assertEquals(OUTSIDE, RadialGeometry.sectorAt(-136f, -5f, r1, r2, true))
    }

    @Test fun drawingAnglesMatchHitTesting() {
        for (mirrored in listOf(false, true)) for (k in 0 until 4) {
            val mid = Math.toRadians(RadialGeometry.midAngle(k, mirrored))
            val dx = (136 * cos(mid)).toFloat(); val dy = (136 * sin(mid)).toFloat()
            assertEquals("k=$k mirrored=$mirrored", k, RadialGeometry.sectorAt(dx, dy, r1, r2, mirrored))
        }
    }

    @Test fun keyboardStepsClamp() {
        assertEquals(1, RadialGeometry.step(0, true)); assertEquals(3, RadialGeometry.step(3, true))
        assertEquals(0, RadialGeometry.step(0, false)); assertEquals(2, RadialGeometry.step(3, false))
    }
}
