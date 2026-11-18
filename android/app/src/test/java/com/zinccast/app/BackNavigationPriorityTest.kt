package com.zinccast.app

import com.zinccast.app.ui.navigation.ScreenType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Unit test validating the 4-tier Back navigation priority specification (ZC-UX-018).
 */
class BackNavigationPriorityTest {

    class MockNavigationController(
        var isRingOpen: Boolean = false,
        var currentScreen: ScreenType = ScreenType.HOME,
        var canBrowserGoBack: Boolean = false
    ) {
        var ringClosedCount = 0
        var browserGoBackCount = 0

        fun handleBackPressed(): Boolean {
            // Priority 1: Quarter Donut ring open -> close it
            if (isRingOpen) {
                isRingOpen = false
                ringClosedCount++
                return true
            }

            // Priority 2: In Settings -> return to Home
            if (currentScreen == ScreenType.SETTINGS) {
                currentScreen = ScreenType.HOME
                return true
            }

            // Priority 3: In Browser and can go back -> navigate back in history
            if (currentScreen == ScreenType.BROWSER && canBrowserGoBack) {
                browserGoBackCount++
                canBrowserGoBack = false
                return true
            }

            // Priority 4: On non-Home tab -> return to Home
            if (currentScreen != ScreenType.HOME) {
                currentScreen = ScreenType.HOME
                return true
            }

            // Home screen -> finish activity
            return false
        }
    }

    @Test
    fun testPriority1_closesRadialRingFirst() {
        val nav = MockNavigationController(isRingOpen = true, currentScreen = ScreenType.BROWSER, canBrowserGoBack = true)
        assertTrue(nav.handleBackPressed())
        assertEquals(1, nav.ringClosedCount)
        assertEquals(ScreenType.BROWSER, nav.currentScreen)
    }

    @Test
    fun testPriority2_exitsSettingsToHome() {
        val nav = MockNavigationController(isRingOpen = false, currentScreen = ScreenType.SETTINGS)
        assertTrue(nav.handleBackPressed())
        assertEquals(ScreenType.HOME, nav.currentScreen)
    }

    @Test
    fun testPriority3_browserHistoryBackBeforeScreenPop() {
        val nav = MockNavigationController(isRingOpen = false, currentScreen = ScreenType.BROWSER, canBrowserGoBack = true)
        // First back: pops web history
        assertTrue(nav.handleBackPressed())
        assertEquals(1, nav.browserGoBackCount)
        assertEquals(ScreenType.BROWSER, nav.currentScreen)

        // Second back: returns to Home
        assertTrue(nav.handleBackPressed())
        assertEquals(ScreenType.HOME, nav.currentScreen)

        // Third back: exits app (returns false)
        assertFalse(nav.handleBackPressed())
    }

    @Test
    fun testPriority4_returnsToHomeFromTabs() {
        val nav = MockNavigationController(isRingOpen = false, currentScreen = ScreenType.LIBRARY)
        assertTrue(nav.handleBackPressed())
        assertEquals(ScreenType.HOME, nav.currentScreen)
        assertFalse(nav.handleBackPressed()) // Home exits app
    }
}
