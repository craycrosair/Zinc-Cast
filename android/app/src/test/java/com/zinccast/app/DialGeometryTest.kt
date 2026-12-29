package com.zinccast.app

import com.zinccast.app.ui.remote.DialGeometry
import com.zinccast.app.ui.remote.DialGeometry.Zone
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.cos
import kotlin.math.sin

class DialGeometryTest {
    private fun at(r: Float, deg: Float) = Math.toRadians(deg.toDouble()).let { DialGeometry.zoneAt((r * cos(it)).toFloat(), (r * sin(it)).toFloat()) }

    @Test fun everyKeyIsFoundAtItsMiddleAndItsEdges() {
        assertEquals(Zone.CORE, DialGeometry.zoneAt(0f, 0f))
        for (z in Zone.entries - Zone.CORE) {
            assertEquals(z, at((z.r1 + z.r2) / 2, z.start + z.sweep / 2))
            for (r in listOf(z.r1 + 1, z.r2 - 1)) for (a in listOf(z.start + 2, z.start + z.sweep - 2)) assertEquals("$z r=$r a=$a", z, at(r, a))
        }
        assertNull(at(210f, 30f))
        assertNull(DialGeometry.zoneAt(Float.NaN, 0f))
    }

    @Test fun keysAreLargeEnoughForAThumbOnASmallPhone() {
        // 300 dp is what a 336 dp wide sheet leaves the dial.
        val dp = 300f / DialGeometry.SIZE
        for (z in Zone.entries - Zone.CORE) {
            assertTrue("$z is ${(z.r2 - z.r1) * dp} dp deep", (z.r2 - z.r1) * dp >= 48f)
            assertTrue("$z is wide enough", Math.toRadians((z.sweep - z.gap).toDouble()) * (z.r1 + z.r2) / 2 * dp >= 48.0)
        }
        assertTrue(2 * DialGeometry.CORE_R * dp >= 48f)
    }

    @Test fun aTurnGoesTheShortWayOverTheSeam() {
        assertEquals(10f, DialGeometry.between(175f, -175f), 0.01f)
        assertEquals(-10f, DialGeometry.between(-175f, 175f), 0.01f)
        assertEquals(30f, DialGeometry.between(-10f, 20f), 0.01f)
    }

    @Test fun aFullTurnIsAMinuteOfAClipAndTenOfAFilm() {
        assertEquals(60_000L, DialGeometry.moved(360f, 90_000))
        assertEquals(600_000L, DialGeometry.moved(360f, 7_200_000))
        assertEquals(-300_000L, DialGeometry.moved(-180f, 7_200_000))
    }
}
