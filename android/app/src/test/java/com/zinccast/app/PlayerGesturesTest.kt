package com.zinccast.app

import com.zinccast.app.player.PlayerGestures
import com.zinccast.app.player.PlayerGestures.Area
import com.zinccast.app.player.PlayerGestures.Drag
import com.zinccast.app.player.PlayerGestures.TapSeeker
import com.zinccast.app.player.PlayerGestures.Zone
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PlayerGesturesTest {

    @Test
    fun zoneOfSplitsWidthIntoThirds() {
        assertEquals(Zone.LEFT, PlayerGestures.zoneOf(0f, 900))
        assertEquals(Zone.LEFT, PlayerGestures.zoneOf(299f, 900))
        assertEquals(Zone.CENTER, PlayerGestures.zoneOf(300f, 900))
        assertEquals(Zone.CENTER, PlayerGestures.zoneOf(450f, 900))
        assertEquals(Zone.CENTER, PlayerGestures.zoneOf(600f, 900))
        assertEquals(Zone.RIGHT, PlayerGestures.zoneOf(601f, 900))
        assertEquals(Zone.RIGHT, PlayerGestures.zoneOf(900f, 900))
        assertEquals(Zone.CENTER, PlayerGestures.zoneOf(100f, 0))
    }

    @Test
    fun inGestureAreaChecksEdgesTopAndBottomStrictly() {
        val area = Area(width = 1000, height = 600, top = 96, bottom = 140, edge = 32)
        assertTrue(PlayerGestures.inGestureArea(500f, 300f, area))

        // Side edges
        assertFalse(PlayerGestures.inGestureArea(32f, 300f, area))
        assertFalse(PlayerGestures.inGestureArea(10f, 300f, area))
        assertTrue(PlayerGestures.inGestureArea(33f, 300f, area))
        assertFalse(PlayerGestures.inGestureArea(968f, 300f, area))
        assertFalse(PlayerGestures.inGestureArea(990f, 300f, area))
        assertTrue(PlayerGestures.inGestureArea(967f, 300f, area))

        // Top and bottom exclusion zones
        assertFalse(PlayerGestures.inGestureArea(500f, 96f, area))
        assertFalse(PlayerGestures.inGestureArea(500f, 50f, area))
        assertTrue(PlayerGestures.inGestureArea(500f, 97f, area))
        assertFalse(PlayerGestures.inGestureArea(500f, 460f, area))
        assertFalse(PlayerGestures.inGestureArea(500f, 500f, area))
        assertTrue(PlayerGestures.inGestureArea(500f, 459f, area))

        assertFalse(PlayerGestures.inGestureArea(100f, 100f, Area(0, 600, 0, 0, 0)))
    }

    @Test
    fun classifyHandlesVerticalHorizontalUnseekableDiagonalAndSmallDrags() {
        val slop = 10 // threshold = 20

        // Vertical left -> brightness
        assertEquals(Drag.BRIGHTNESS, PlayerGestures.classify(dx = 2f, dy = -40f, downX = 200f, width = 1000, slop = slop, seekAllowed = true))
        // Vertical right -> volume
        assertEquals(Drag.VOLUME, PlayerGestures.classify(dx = -5f, dy = 50f, downX = 800f, width = 1000, slop = slop, seekAllowed = true))

        // Horizontal seek when allowed
        assertEquals(Drag.SEEK, PlayerGestures.classify(dx = 45f, dy = 5f, downX = 400f, width = 1000, slop = slop, seekAllowed = true))
        assertEquals(Drag.SEEK, PlayerGestures.classify(dx = -45f, dy = 5f, downX = 400f, width = 1000, slop = slop, seekAllowed = true))

        // Horizontal when seek not allowed -> NONE
        assertEquals(Drag.NONE, PlayerGestures.classify(dx = 45f, dy = 5f, downX = 400f, width = 1000, slop = slop, seekAllowed = false))

        // Diagonal -> NONE
        assertEquals(Drag.NONE, PlayerGestures.classify(dx = 40f, dy = 40f, downX = 200f, width = 1000, slop = slop, seekAllowed = true))
        assertEquals(Drag.NONE, PlayerGestures.classify(dx = 40f, dy = 25f, downX = 200f, width = 1000, slop = slop, seekAllowed = true))

        // Below 2 * slop threshold -> NONE
        assertEquals(Drag.NONE, PlayerGestures.classify(dx = 20f, dy = 0f, downX = 200f, width = 1000, slop = slop, seekAllowed = true))
        assertEquals(Drag.NONE, PlayerGestures.classify(dx = 0f, dy = 20f, downX = 200f, width = 1000, slop = slop, seekAllowed = true))
    }

    @Test
    fun seekDeltaMsScalesLinearlyWithCappedRange() {
        // 60-min video: full width = 120 s
        assertEquals(120_000L, PlayerGestures.seekDeltaMs(1000f, 1000, 3_600_000L))
        // 60 s clip: full width = 60 s
        assertEquals(60_000L, PlayerGestures.seekDeltaMs(1000f, 1000, 60_000L))
        // Unknown duration: full width = 120 s
        assertEquals(120_000L, PlayerGestures.seekDeltaMs(1000f, 1000, -1L))
        // Negative dx
        assertEquals(-60_000L, PlayerGestures.seekDeltaMs(-500f, 1000, 3_600_000L))
        assertEquals(0L, PlayerGestures.seekDeltaMs(100f, 0, 60_000L))
    }

    @Test
    fun seekTargetClampsToBounds() {
        assertEquals(0L, PlayerGestures.seekTarget(5_000L, -10_000L, 60_000L))
        assertEquals(60_000L, PlayerGestures.seekTarget(50_000L, 20_000L, 60_000L))
        assertEquals(35_000L, PlayerGestures.seekTarget(20_000L, 15_000L, 60_000L))
        // Unknown duration clamps only at 0
        assertEquals(0L, PlayerGestures.seekTarget(5_000L, -10_000L, -1L))
        assertEquals(200_000L, PlayerGestures.seekTarget(150_000L, 50_000L, -1L))
    }

    @Test
    fun formatDeltaFormatsPositiveNegativeHoursAndZero() {
        assertEquals("+0:32", PlayerGestures.formatDelta(32_000L))
        assertEquals("\u22121:05", PlayerGestures.formatDelta(-65_000L))
        assertEquals("+1:02:03", PlayerGestures.formatDelta(3_723_000L))
        assertEquals("+0:00", PlayerGestures.formatDelta(0L))
    }

    @Test
    fun tapSeekerHandlesDoubleTapStackingSideSwitchAndCenterDoubleTap() {
        val seeker = TapSeeker()

        // Single tap -> null
        assertNull(seeker.onTap(Zone.RIGHT, 1_000L))
        assertFalse(seeker.stacking(1_000L))

        // Double tap right within 300 ms -> +10 000
        assertEquals(10_000L, seeker.onTap(Zone.RIGHT, 1_250L))
        assertTrue(seeker.stacking(1_250L))

        // Third tap within 700 ms -> +20 000
        assertEquals(20_000L, seeker.onTap(Zone.RIGHT, 1_800L))
        assertTrue(seeker.stacking(1_800L))

        // Tap after 800 ms -> null (stack ended)
        assertNull(seeker.onTap(Zone.RIGHT, 2_600L))
        assertFalse(seeker.stacking(2_600L))

        // Left side double tap -> negative, switching side ends stack
        assertNull(seeker.onTap(Zone.LEFT, 4_000L))
        assertEquals(-10_000L, seeker.onTap(Zone.LEFT, 4_200L))
        assertEquals(-20_000L, seeker.onTap(Zone.LEFT, 4_500L))
        assertNull(seeker.onTap(Zone.RIGHT, 4_700L))
        assertFalse(seeker.stacking(4_700L))

        // Centre double tap -> isCenterDoubleTap true and onTap null
        assertNull(seeker.onTap(Zone.CENTER, 6_000L))
        assertFalse(seeker.isCenterDoubleTap(Zone.CENTER, 6_000L))
        assertNull(seeker.onTap(Zone.CENTER, 6_200L))
        assertTrue(seeker.isCenterDoubleTap(Zone.CENTER, 6_200L))
        assertFalse(seeker.stacking(6_200L))
    }
}
