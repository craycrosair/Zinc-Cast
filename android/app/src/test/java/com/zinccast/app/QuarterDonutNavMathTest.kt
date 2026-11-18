package com.zinccast.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import kotlin.math.atan2
import kotlin.math.hypot

/**
 * Unit tests validating the mathematical sector tracking and cancellation geometry
 * of Quarter-Donut V3 & Gesture Scrubbing.
 */
class QuarterDonutNavMathTest {

    private val r1 = 72f
    private val r2 = 200f

    private fun calculateSector(x: Float, y: Float, cx: Float, cy: Float, isLeftHanded: Boolean): Int? {
        val dx = x - cx
        val dy = y - cy
        val r = hypot(dx, dy)
        if (r < r1 || r > r2) return null

        var angle = Math.toDegrees(atan2(dy.toDouble(), dx.toDouble())).toFloat()
        if (angle < 0) angle += 360f

        return if (!isLeftHanded) {
            if (angle in 180f..270f) {
                val t = (angle - 180f) / 22.5f
                t.toInt().coerceIn(0, 3)
            } else null
        } else {
            if (angle in 270f..360f) {
                val t = (angle - 270f) / 22.5f
                t.toInt().coerceIn(0, 3)
            } else null
        }
    }

    @Test
    fun testRightHandedSectorCalculations() {
        val cx = 300f
        val cy = 500f

        // Center / Origin (< R1 72dp) -> Cancel (null)
        assertNull(calculateSector(cx - 30f, cy, cx, cy, isLeftHanded = false))

        // Outside outer ring (> R2 200dp) -> Cancel (null)
        assertNull(calculateSector(cx - 250f, cy, cx, cy, isLeftHanded = false))

        // Angle outside quadrant (e.g. 90 deg down, dy > 0) -> Cancel (null)
        assertNull(calculateSector(cx, cy + 100f, cx, cy, isLeftHanded = false))

        // Sector 0 (Home): 180° to 202.5° (dx = -120, dy = -20 => angle ~ 189°)
        assertEquals(0, calculateSector(cx - 120f, cy - 20f, cx, cy, isLeftHanded = false))

        // Sector 1 (Browser): 202.5° to 225° (dx = -100, dy = -60 => angle ~ 210°)
        assertEquals(1, calculateSector(cx - 100f, cy - 60f, cx, cy, isLeftHanded = false))

        // Sector 2 (Library): 225° to 247.5° (dx = -60, dy = -100 => angle ~ 239°)
        assertEquals(2, calculateSector(cx - 60f, cy - 100f, cx, cy, isLeftHanded = false))

        // Sector 3 (Live): 247.5° to 270° (dx = -20, dy = -120 => angle ~ 260°)
        assertEquals(3, calculateSector(cx - 20f, cy - 120f, cx, cy, isLeftHanded = false))
    }

    @Test
    fun testLeftHandedSectorCalculations() {
        val cx = 36f
        val cy = 500f

        // Sector in 270° to 360° quadrant (dx > 0, dy < 0)
        // Midpoint of sector 0 (270° to 292.5°): dx = 20, dy = -120 => angle ~ 279°
        assertEquals(0, calculateSector(cx + 20f, cy - 120f, cx, cy, isLeftHanded = true))

        // Midpoint of sector 3 (337.5° to 360°): dx = 120, dy = -20 => angle ~ 350°
        assertEquals(3, calculateSector(cx + 120f, cy - 20f, cx, cy, isLeftHanded = true))
    }
}
