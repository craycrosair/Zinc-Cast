package com.zinccast.app.ui.navigation

import android.os.SystemClock
import android.view.View
import android.view.ViewPropertyAnimator
import android.view.animation.PathInterpolator
import com.zinccast.app.core.ZincMotion
import com.zinccast.app.ui.screens.flickerLog

enum class Screen(val destination: Destination?) {
    HOME(Destination.HOME),
    BROWSER(Destination.BROWSER),
    VIDEOS(Destination.VIDEOS),
    LIVE(Destination.LIVE),
    MUSIC(Destination.MUSIC),
    PHOTOS(Destination.PHOTOS),
    SETTINGS(null);

    companion object {
        /**
         * The screen to reopen from a saved name; null for Home (the default), names no longer in
         * the app (e.g. "RADIO", cancelled) and garbage — those fall back to Home.
         */
        fun restorable(name: String?): Screen? =
            entries.firstOrNull { it.name == name }?.takeIf { it != HOME }
    }
}

object RailMetrics {
    /** The rail without the screen's edge (a camera cutout comes on top). */
    const val WIDTH_DP = 84
    const val MIN_ITEM_DP = 48
    const val MAX_ITEM_DP = 72
    const val GAP_DP = 4
    private const val NORMAL_PAD_DP = 8
    private const val ROOMY_PAD_DP = 24

    data class RailLayout(val padTopDp: Int, val padBottomDp: Int, val itemDp: Int, val gapDp: Int, val fits: Boolean)

    /**
     * Pure rail sizing across roomy (24 dp pad, 48–72 dp items), normal (8 dp pad, ≥48 dp items),
     * and scroll fallback when items at 48 dp exceed the available height. External top/bottom
     * insets override the tier padding when larger; items never shrink below 48 dp.
     */
    fun layout(totalDp: Int, count: Int, extTopDp: Int = 0, extBottomDp: Int = 0): RailLayout {
        if (count <= 0) {
            val tierPad = if (totalDp >= 2 * ROOMY_PAD_DP) ROOMY_PAD_DP else NORMAL_PAD_DP
            return RailLayout(
                padTopDp = maxOf(extTopDp, tierPad),
                padBottomDp = maxOf(extBottomDp, tierPad),
                itemDp = MAX_ITEM_DP,
                gapDp = 0,
                fits = true,
            )
        }
        val gaps = count - 1
        val roomyNeeded = count * MAX_ITEM_DP + GAP_DP * gaps
        val tierPad = if (totalDp - 2 * ROOMY_PAD_DP >= roomyNeeded) ROOMY_PAD_DP else NORMAL_PAD_DP
        val padTop = maxOf(extTopDp, tierPad)
        val padBottom = maxOf(extBottomDp, tierPad)
        val avail = totalDp - padTop - padBottom
        val gap = if (gaps > 0 && count * MIN_ITEM_DP + GAP_DP * gaps <= avail) GAP_DP else 0
        val item = ((avail - gap * gaps) / count).coerceIn(MIN_ITEM_DP, MAX_ITEM_DP)
        val fits = count * item + gap * gaps <= avail
        return RailLayout(padTopDp = padTop, padBottomDp = padBottom, itemDp = item, gapDp = gap, fits = fits)
    }

    /**
     * True when the window uses the leading navigation rail instead of the Quarter-Donut ring:
     * tablet-width windows (`widthDp >= 600`) or landscape phones (`heightDp < 600` and wider
     * than tall). A square or portrait window below 600 dp keeps the donut.
     */
    fun useRail(widthDp: Int, heightDp: Int): Boolean =
        widthDp >= 600 || (heightDp < 600 && widthDp > heightDp)
}

enum class BackAction { CLOSE_RING, BROWSER_HISTORY, LIVE_PAGE, GO_HOME, EXIT }

/**
 * Back order (ZC-UX-018, nav spec "Back order"): keyboard → sheet → navigation → screen history.
 * The keyboard and sheets consume Back before the activity sees it; this decides the rest.
 * Inside the Browser, BrowserBackPolicy picks the step (page, opener tab, start page).
 * Live's sub-pages (provider list, channel list, My playlist) step back one page before leaving Live.
 */
object BackPolicy {
    fun decide(ringOpen: Boolean, screen: Screen, browserCanGoBack: Boolean, liveCanGoBack: Boolean = false): BackAction = when {
        ringOpen -> BackAction.CLOSE_RING
        screen == Screen.BROWSER && browserCanGoBack -> BackAction.BROWSER_HISTORY
        screen == Screen.LIVE && liveCanGoBack -> BackAction.LIVE_PAGE
        screen != Screen.HOME -> BackAction.GO_HOME
        else -> BackAction.EXIT
    }

    /** True when the app consumes Back (boot, fullscreen video, ring, history, Live sub-page, or non-Home screen). */
    fun appHandlesBack(bootVisible: Boolean, pageFullscreen: Boolean, ringOpen: Boolean, screen: Screen,
                       browserCanGoBack: Boolean, liveCanGoBack: Boolean): Boolean =
        bootVisible || pageFullscreen || decide(ringOpen, screen, browserCanGoBack, liveCanGoBack) != BackAction.EXIT
}

/**
 * Switches screens without destroying them, so each destination keeps its state (scroll,
 * browser page) and casting is never interrupted. One navigation system: the Quarter-Donut ring
 * in portrait, the rail in landscape/tablet (same destinations, adaptive form).
 */
private const val RISE_DP = 14f

class NavigationManager(
    /** The view of a destination, built on first use (perf P1); a new screen arrives GONE unless current. */
    private val screens: (Screen) -> View,
    private val nav: QuarterDonutNavView,
    private val rail: NavRailView,
    private val browserCanGoBack: () -> Boolean,
    private val browserGoBack: () -> Unit,
    private val onScreenChanged: (Screen) -> Unit,
    private val liveCanGoBack: () -> Boolean = { false },
    private val liveGoBack: () -> Unit = {},
) {
    var current = Screen.HOME
        private set

    init {
        nav.onNavigate = { navigateTo(screenOf(it)) }
        rail.onNavigate = { navigateTo(screenOf(it)) }
    }

    private val easeIn = PathInterpolator(0.2f, 0f, 0f, 1f)
    private val easeOut = PathInterpolator(0.4f, 0f, 1f, 1f)

    private fun ViewPropertyAnimator.withLayerUnless(skip: Boolean): ViewPropertyAnimator = if (skip) this else withLayer()

    private fun screenOf(d: Destination) = Screen.entries.first { it.destination == d }

    fun navigateTo(screen: Screen) {
        if (screen == current) return
        val out = screens(current)
        val incoming = screens(screen)
        // F-10 diagnostics (temporary, debug builds only)
        flickerLog(out.context) { "navigateTo ${current.name} -> ${screen.name} at=${SystemClock.uptimeMillis()}" }
        val reduced = ZincMotion.reduced(out.context)
        out.animate().cancel(); incoming.animate().cancel()
        // Both screens animate on a GPU layer: fading a full screen of views without one re-renders
        // every child into an offscreen buffer on every frame. Never layer the Browser (WebView).
        out.animate().alpha(0f).setDuration(if (reduced) 75L else 120L).setStartDelay(0).setInterpolator(easeOut)
            .withLayerUnless(current == Screen.BROWSER)
            .withEndAction { out.visibility = View.GONE; out.alpha = 1f; out.translationY = 0f; out.scaleX = 1f; out.scaleY = 1f }
            .start()
        current = screen
        incoming.alpha = 0f
        incoming.visibility = View.VISIBLE
        if (reduced) {
            incoming.translationY = 0f; incoming.scaleX = 1f; incoming.scaleY = 1f
        } else {
            // The new screen rises a few dp into place as it fades in.
            incoming.translationY = RISE_DP * incoming.resources.displayMetrics.density
            incoming.scaleX = 0.985f; incoming.scaleY = 0.985f
        }
        incoming.animate().alpha(1f).translationY(0f).scaleX(1f).scaleY(1f)
            .setDuration(if (reduced) 150L else 300L).setStartDelay(if (reduced) 0L else 40L).setInterpolator(easeIn)
            .withLayerUnless(screen == Screen.BROWSER)
            .start()
        screen.destination?.let { nav.current = it; rail.setCurrent(it) }
        onScreenChanged(screen)
    }

    /** True when Back is handled inside the app (ring, browser history, Live page, or a non-Home screen). */
    fun wantsBack(): Boolean = BackPolicy.decide(nav.isOpen, current, browserCanGoBack(), liveCanGoBack()) != BackAction.EXIT

    /** Returns true if Back was handled inside the app. */
    fun handleBack(): Boolean = when (BackPolicy.decide(nav.isOpen, current, browserCanGoBack(), liveCanGoBack())) {
        BackAction.CLOSE_RING -> nav.handleBack()
        BackAction.BROWSER_HISTORY -> { browserGoBack(); true }
        BackAction.LIVE_PAGE -> { liveGoBack(); true }
        BackAction.GO_HOME -> { navigateTo(Screen.HOME); true }
        BackAction.EXIT -> false
    }
}
