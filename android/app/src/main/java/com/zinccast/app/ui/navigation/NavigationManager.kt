package com.zinccast.app.ui.navigation

import android.view.View
import com.zinccast.app.core.ZincMotion

enum class Screen(val destination: Destination?) {
    HOME(Destination.HOME),
    BROWSER(Destination.BROWSER),
    LIBRARY(Destination.LIBRARY),
    LIVE(Destination.LIVE),
    SETTINGS(null),
}

enum class BackAction { CLOSE_RING, BROWSER_HISTORY, GO_HOME, EXIT }

/**
 * Back order (ZC-UX-018, nav spec "Back order"): keyboard → sheet → navigation → screen history.
 * The keyboard and sheets consume Back before the activity sees it; this decides the rest.
 */
object BackPolicy {
    fun decide(ringOpen: Boolean, screen: Screen, browserCanGoBack: Boolean): BackAction = when {
        ringOpen -> BackAction.CLOSE_RING
        screen == Screen.BROWSER && browserCanGoBack -> BackAction.BROWSER_HISTORY
        screen != Screen.HOME -> BackAction.GO_HOME
        else -> BackAction.EXIT
    }
}

/**
 * Switches screens without destroying them, so each destination keeps its state (scroll,
 * browser page) and casting is never interrupted. One navigation system: the Quarter-Donut ring
 * in portrait, the rail in landscape/tablet (same destinations, adaptive form).
 */
class NavigationManager(
    private val screens: Map<Screen, View>,
    private val nav: QuarterDonutNavView,
    private val rail: NavRailView,
    private val browserCanGoBack: () -> Boolean,
    private val browserGoBack: () -> Unit,
    private val onScreenChanged: (Screen) -> Unit,
) {
    var current = Screen.HOME
        private set

    init {
        nav.onNavigate = { navigateTo(screenOf(it)) }
        rail.onNavigate = { navigateTo(screenOf(it)) }
        screens.forEach { (s, v) -> v.visibility = if (s == current) View.VISIBLE else View.GONE }
    }

    private fun screenOf(d: Destination) = Screen.entries.first { it.destination == d }

    fun navigateTo(screen: Screen) {
        if (screen == current) return
        val out = screens.getValue(current)
        val incoming = screens.getValue(screen)
        current = screen
        val dur = if (ZincMotion.reduced(out.context)) 150L else 280L
        out.animate().cancel(); incoming.animate().cancel()
        out.animate().alpha(0f).setDuration(dur / 2).withEndAction { out.visibility = View.GONE; out.alpha = 1f }.start()
        incoming.alpha = 0f
        incoming.visibility = View.VISIBLE
        incoming.animate().alpha(1f).setDuration(dur).start()
        screen.destination?.let { nav.current = it; rail.setCurrent(it) }
        onScreenChanged(screen)
    }

    /** Returns true if Back was handled inside the app. */
    fun handleBack(): Boolean = when (BackPolicy.decide(nav.isOpen, current, browserCanGoBack())) {
        BackAction.CLOSE_RING -> nav.handleBack()
        BackAction.BROWSER_HISTORY -> { browserGoBack(); true }
        BackAction.GO_HOME -> { navigateTo(Screen.HOME); true }
        BackAction.EXIT -> false
    }
}
