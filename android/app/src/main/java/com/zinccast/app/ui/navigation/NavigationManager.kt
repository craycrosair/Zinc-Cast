package com.zinccast.app.ui.navigation

import android.view.View
import com.zinccast.app.ui.components.BottomTabBarView
import com.zinccast.app.ui.components.NavDestination
import com.zinccast.app.ui.components.QuarterDonutNavView
import com.zinccast.app.ui.screens.BrowserScreen
import com.zinccast.app.ui.screens.HomeScreen
import com.zinccast.app.ui.screens.LibraryScreen
import com.zinccast.app.ui.screens.LiveScreen
import com.zinccast.app.ui.screens.SettingsScreen

enum class ScreenType {
    HOME,
    BROWSER,
    LIBRARY,
    LIVE,
    SETTINGS
}

/**
 * Coordinates screen navigation, tab bar synchronization, Quarter-Donut V3 mode,
 * and predictable back-stack behavior (remediating ZC-UX-018).
 */
class NavigationManager(
    private val homeScreen: HomeScreen,
    private val browserScreen: BrowserScreen,
    private val libraryScreen: LibraryScreen,
    private val liveScreen: LiveScreen,
    private val settingsScreen: SettingsScreen,
    private val bottomTabBar: BottomTabBarView,
    private val quarterDonutNav: QuarterDonutNavView
) {
    var currentScreen = ScreenType.HOME
        private set

    private var isQuarterDonutMode = false

    init {
        bottomTabBar.onTabSelected = { dest ->
            when (dest) {
                NavDestination.HOME -> navigateTo(ScreenType.HOME)
                NavDestination.BROWSER -> navigateTo(ScreenType.BROWSER)
                NavDestination.LIBRARY -> navigateTo(ScreenType.LIBRARY)
                NavDestination.LIVE -> navigateTo(ScreenType.LIVE)
            }
        }

        quarterDonutNav.onDestinationSelected = { sector ->
            when (sector) {
                0 -> navigateTo(ScreenType.HOME)
                1 -> navigateTo(ScreenType.BROWSER)
                2 -> navigateTo(ScreenType.LIBRARY)
                3 -> navigateTo(ScreenType.LIVE)
            }
        }
    }

    fun navigateTo(screen: ScreenType) {
        currentScreen = screen

        homeScreen.visibility = if (screen == ScreenType.HOME) View.VISIBLE else View.GONE
        browserScreen.visibility = if (screen == ScreenType.BROWSER) View.VISIBLE else View.GONE
        libraryScreen.visibility = if (screen == ScreenType.LIBRARY) View.VISIBLE else View.GONE
        liveScreen.visibility = if (screen == ScreenType.LIVE) View.VISIBLE else View.GONE
        settingsScreen.visibility = if (screen == ScreenType.SETTINGS) View.VISIBLE else View.GONE

        // Update TabBar selected state if it's one of the 4 main tabs
        when (screen) {
            ScreenType.HOME -> bottomTabBar.setSelected(NavDestination.HOME, notify = false)
            ScreenType.BROWSER -> bottomTabBar.setSelected(NavDestination.BROWSER, notify = false)
            ScreenType.LIBRARY -> bottomTabBar.setSelected(NavDestination.LIBRARY, notify = false)
            ScreenType.LIVE -> bottomTabBar.setSelected(NavDestination.LIVE, notify = false)
            ScreenType.SETTINGS -> Unit
        }
    }

    fun setQuarterDonutEnabled(enabled: Boolean) {
        isQuarterDonutMode = enabled
        if (enabled) {
            bottomTabBar.visibility = View.GONE
            quarterDonutNav.visibility = View.VISIBLE
        } else {
            bottomTabBar.visibility = View.VISIBLE
            quarterDonutNav.visibility = View.GONE
            quarterDonutNav.closeRing()
        }
    }

    /**
     * Remediates ZC-UX-018: Strict 4-tier Back Navigation Priority.
     * Returns true if the back event was handled internally.
     */
    fun handleBackPressed(): Boolean {
        // Priority 1: Quarter Donut ring open -> close it
        if (quarterDonutNav.isOpen) {
            quarterDonutNav.closeRing()
            return true
        }

        // Priority 2: In Settings -> return to Home
        if (currentScreen == ScreenType.SETTINGS) {
            navigateTo(ScreenType.HOME)
            return true
        }

        // Priority 3: In Browser and can go back in web history -> go back
        if (currentScreen == ScreenType.BROWSER && browserScreen.canGoBack()) {
            browserScreen.goBack()
            return true
        }

        // Priority 4: On non-Home tab -> return to Home
        if (currentScreen != ScreenType.HOME) {
            navigateTo(ScreenType.HOME)
            return true
        }

        // Home screen -> let Activity finish
        return false
    }
}
