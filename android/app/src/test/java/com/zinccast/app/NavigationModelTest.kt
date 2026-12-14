package com.zinccast.app

import com.zinccast.app.ui.navigation.BackAction
import com.zinccast.app.ui.navigation.BackPolicy
import com.zinccast.app.ui.navigation.Destination
import com.zinccast.app.ui.navigation.RadialGeometry
import com.zinccast.app.ui.navigation.RailMetrics
import com.zinccast.app.ui.navigation.Screen
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class NavigationModelTest {

    @Test fun destinationOrderAndLabels() {
        val expected = listOf(
            Destination.HOME to "Home",
            Destination.BROWSER to "Browser",
            Destination.VIDEOS to "Videos",
            Destination.LIVE to "Live TV",
            Destination.MUSIC to "Music",
            Destination.PHOTOS to "Photos",
        )
        assertEquals(expected, Destination.entries.map { it to it.label })
        assertEquals(RadialGeometry.COUNT, Destination.entries.size)
    }

    @Test fun screensMapOneToOneWithDestinationsAndSettings() {
        assertEquals(7, Screen.entries.size)
        assertNull(Screen.SETTINGS.destination)
        for (d in Destination.entries) {
            assertEquals("Expected one Screen for $d", 1, Screen.entries.count { it.destination == d })
        }
        assertEquals(Destination.HOME, Screen.HOME.destination)
        assertEquals(Destination.BROWSER, Screen.BROWSER.destination)
        assertEquals(Destination.VIDEOS, Screen.VIDEOS.destination)
        assertEquals(Destination.LIVE, Screen.LIVE.destination)
        assertEquals(Destination.MUSIC, Screen.MUSIC.destination)
        assertEquals(Destination.PHOTOS, Screen.PHOTOS.destination)
    }

    @Test fun backPolicyForNewAndVideoDestinations() {
        for (s in listOf(Screen.MUSIC, Screen.PHOTOS, Screen.VIDEOS)) {
            assertEquals(BackAction.GO_HOME, BackPolicy.decide(ringOpen = false, screen = s, browserCanGoBack = false))
            assertEquals(BackAction.CLOSE_RING, BackPolicy.decide(ringOpen = true, screen = s, browserCanGoBack = false))
        }
    }

    @Test fun railLayoutTiersAndFitting() {
        for (height in 100..1000) {
            val l = RailMetrics.layout(height, 6)
            assertTrue("Expected itemDp >= 48 at height=$height, got ${l.itemDp}", l.itemDp >= RailMetrics.MIN_ITEM_DP)
            assertTrue("Expected itemDp <= 72 at height=$height, got ${l.itemDp}", l.itemDp <= RailMetrics.MAX_ITEM_DP)
            val avail = height - l.padTopDp - l.padBottomDp
            val used = 6 * l.itemDp + 5 * l.gapDp
            assertEquals("Expected fits == (used <= avail) at height=$height (used=$used, avail=$avail)", used <= avail, l.fits)
        }

        val at360 = RailMetrics.layout(360, 6)
        assertTrue(at360.fits)
        assertTrue(at360.itemDp >= RailMetrics.MIN_ITEM_DP)

        val at300 = RailMetrics.layout(300, 6)
        assertFalse(at300.fits)
        assertEquals(RailMetrics.MIN_ITEM_DP, at300.itemDp)

        val roomy800 = RailMetrics.layout(800, 6)
        assertTrue(roomy800.fits)
        assertEquals(24, roomy800.padTopDp)
        assertEquals(24, roomy800.padBottomDp)
        assertEquals(RailMetrics.GAP_DP, roomy800.gapDp)
        assertTrue(roomy800.itemDp <= RailMetrics.MAX_ITEM_DP)

        val inset576 = RailMetrics.layout(576, 6, 40, 48)
        assertEquals(40, inset576.padTopDp)
        assertEquals(48, inset576.padBottomDp)
        assertTrue(6 * inset576.itemDp + 5 * inset576.gapDp <= 488)
        assertTrue(inset576.fits)

        val inset400 = RailMetrics.layout(400, 6, 60, 0)
        assertEquals(60, inset400.padTopDp)

        val landscape360 = RailMetrics.layout(360, 6, 40, 0)
        assertEquals(40, landscape360.padTopDp)
        assertEquals(8, landscape360.padBottomDp)
        assertEquals(RailMetrics.MIN_ITEM_DP, landscape360.itemDp)
        assertTrue(6 * landscape360.itemDp + 5 * landscape360.gapDp <= 312)
        assertTrue(landscape360.fits)
    }

    /** DL-18: an old saved screen name (Radio was cancelled) or garbage falls back to Home. */
    @Test fun restoresOnlyKnownNonHomeScreens() {
        assertNull(Screen.restorable("RADIO"))
        assertNull(Screen.restorable("HOME"))
        assertNull(Screen.restorable(null))
        assertNull(Screen.restorable("photos")) // names are exact
        assertEquals(Screen.PHOTOS, Screen.restorable("PHOTOS"))
        assertEquals(Screen.SETTINGS, Screen.restorable("SETTINGS"))
    }

    /** D7: rail is for landscape phones (< 600 dp tall and wider than tall) or tablets (>= 600 dp wide). */
    @Test fun railModeFollowsLandscapePhoneAndTabletRules() {
        assertFalse(RailMetrics.useRail(320, 569))
        assertFalse(RailMetrics.useRail(360, 592))
        assertFalse(RailMetrics.useRail(411, 683))
        assertTrue(RailMetrics.useRail(640, 336))
        assertTrue(RailMetrics.useRail(780, 360))
        assertTrue(RailMetrics.useRail(600, 960))
        assertTrue(RailMetrics.useRail(1280, 800))
        assertFalse(RailMetrics.useRail(500, 500))
    }
}
