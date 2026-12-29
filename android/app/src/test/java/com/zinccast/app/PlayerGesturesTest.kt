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

    @Test
    fun everyIntervalSeeksBothWaysAndAddsUp() {
        for (sec in PlayerGestures.SeekInterval.CHOICES) {
            val step = sec * 1_000L
            for ((zone, sign) in listOf(Zone.RIGHT to 1L, Zone.LEFT to -1L)) {
                val t = TapSeeker(step)
                assertEquals(PlayerGestures.Tap.ToggleControls, t.resolve(zone, 1_000L, seekAllowed = true))
                assertEquals(PlayerGestures.Tap.Seek(sign * step, sign * step), t.resolve(zone, 1_200L, seekAllowed = true))
                assertEquals(PlayerGestures.Tap.Seek(sign * step, sign * 2 * step), t.resolve(zone, 1_400L, seekAllowed = true))
                assertEquals(PlayerGestures.Tap.Seek(sign * step, sign * 3 * step), t.resolve(zone, 1_600L, seekAllowed = true))
            }
        }
    }

    @Test
    fun seekFeedbackNamesTheRealAmount() {
        assertEquals("+10s", PlayerGestures.seekFeedback(10_000L))
        assertEquals("\u221210s", PlayerGestures.seekFeedback(-10_000L))
        assertEquals("+5s", PlayerGestures.seekFeedback(5_000L))
        assertEquals("\u2212120s", PlayerGestures.seekFeedback(-120_000L))
    }

    @Test
    fun seekIntervalOffersFiveChoicesAndFallsBackToTen() {
        assertEquals(listOf(5, 10, 15, 30, 60), PlayerGestures.SeekInterval.CHOICES)
        for (sec in PlayerGestures.SeekInterval.CHOICES) assertEquals(sec, PlayerGestures.SeekInterval.sanitize(sec))
        for (bad in listOf(-10, 0, 7, 3_600)) assertEquals(10, PlayerGestures.SeekInterval.sanitize(bad))
    }

    @Test
    fun doubleTapsNearTheEdgesStayInsideTheMedia() {
        for (sec in PlayerGestures.SeekInterval.CHOICES) {
            val step = sec * 1_000L
            assertEquals(0L, PlayerGestures.seekTarget(step - 1, -step, 600_000L))
            assertEquals(600_000L, PlayerGestures.seekTarget(600_000L - step + 1, step, 600_000L))
        }
    }

    @Test
    fun sideTapsNeverPlayOrPauseAndDoNothingSpecialWithoutSeeking() {
        for (allowed in listOf(true, false)) for (zone in listOf(Zone.LEFT, Zone.RIGHT)) {
            val t = TapSeeker()
            for (i in 0 until 12) {
                val tap = t.resolve(zone, 1_000L + i * 150L, allowed)
                assertFalse("$zone $allowed tap $i", tap is PlayerGestures.Tap.PlayPause)
                if (!allowed) assertEquals(PlayerGestures.Tap.ToggleControls, tap)
            }
        }
        val centre = TapSeeker()
        assertEquals(PlayerGestures.Tap.ToggleControls, centre.resolve(Zone.CENTER, 1_000L, seekAllowed = true))
        assertEquals(PlayerGestures.Tap.PlayPause, centre.resolve(Zone.CENTER, 1_200L, seekAllowed = true))
    }

    @Test
    fun theGapBetweenTapsRunsFromUpToDown() {
        val t = TapSeeker()
        assertEquals(PlayerGestures.Tap.ToggleControls, t.resolve(Zone.RIGHT, 1_000L, seekAllowed = true, downMs = 900L))
        // Down 280 ms after the first tap and held for another 200: still a double-tap.
        assertEquals(PlayerGestures.Tap.Seek(10_000L, 10_000L), t.resolve(Zone.RIGHT, 1_480L, seekAllowed = true, downMs = 1_280L))
        val slow = TapSeeker()
        slow.resolve(Zone.RIGHT, 1_000L, seekAllowed = true, downMs = 900L)
        assertEquals(PlayerGestures.Tap.ToggleControls, slow.resolve(Zone.RIGHT, 1_360L, seekAllowed = true, downMs = 1_301L))
    }

    @Test
    fun holdingPlaysFasterOnlyWhereThatMakesSense() {
        assertEquals(2f, PlayerGestures.holdSpeed(1f, live = false, playing = true))
        assertEquals(2f, PlayerGestures.holdSpeed(1.5f, live = false, playing = true))
        assertNull(PlayerGestures.holdSpeed(2f, live = false, playing = true))
        assertNull(PlayerGestures.holdSpeed(1f, live = true, playing = true))
        assertNull(PlayerGestures.holdSpeed(1f, live = false, playing = false))
    }
}
