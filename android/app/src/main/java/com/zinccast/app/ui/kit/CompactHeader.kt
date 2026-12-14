package com.zinccast.app.ui.kit

import android.content.Context
import android.transition.AutoTransition
import android.transition.TransitionManager
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup
import android.view.accessibility.AccessibilityManager
import androidx.recyclerview.widget.RecyclerView
import com.zinccast.app.core.ZincMotion

/** Lets a screen's fixed header slide out of the way while its list scrolls, on short windows only. */
class CompactHeader(private val header: View, private val list: RecyclerView) {
    var onChanged: (() -> Unit)? = null   // called after the header was shown or hidden

    var isCollapsed: Boolean = false
        private set

    private var attached = false

    // Set once a touch gesture (or the scroll it drives) has shown or hidden the header; cleared on the next touch.
    // Showing or hiding moves the list under the finger, which RecyclerView reads as a drag the other way.
    private var gestureDecided = false
    private var lastHeaderHeightPx = 0

    private val scrollListener = object : RecyclerView.OnScrollListener() {
        override fun onScrolled(recyclerView: RecyclerView, dx: Int, dy: Int) {
            // Only scrolling the person drives (drag or the fling after it). When collapsing lets a short list fit,
            // RecyclerView pulls its offset back to the top while idle; reacting to that would re-expand at once.
            if (recyclerView.scrollState == RecyclerView.SCROLL_STATE_IDLE) return
            // This gesture already showed or hid the header; the list moving under the finger is not a new scroll.
            if (gestureDecided) return
            // With TalkBack exploring, hidden header actions would be hard to reach again: keep the header.
            if (touchExploration()) {
                if (isCollapsed) applyCollapsed(collapsed = false, animate = false)
                return
            }
            if (header.height > 0) {
                lastHeaderHeightPx = header.height
            }
            val headerHeightPx = if (header.height > 0) header.height else lastHeaderHeightPx
            val compact = isCompact(list.resources.configuration.screenHeightDp)
            val scrollOffsetPx = list.computeVerticalScrollOffset()
            val canScrollUp = list.canScrollVertically(-1)
            val next = decide(
                compact = compact,
                collapsed = isCollapsed,
                dy = dy,
                scrollOffsetPx = scrollOffsetPx,
                headerHeightPx = headerHeightPx,
                canScrollUp = canScrollUp,
            )
            if (next == isCollapsed) return
            if (next && hasAnyFocus(header)) return
            if (recyclerView.scrollState == RecyclerView.SCROLL_STATE_DRAGGING) gestureDecided = true
            applyCollapsed(next, animate = true)
        }
    }

    /**
     * A list that fits (fully, or once the header is hidden) cannot scroll, so no scroll event fires. Drags decide
     * instead, on short windows only: a downward drag while the list is at its top shows the header; an upward drag
     * on a list that cannot scroll further down hides it. Never consumes the touch.
     */
    private val pullDown = object : RecyclerView.SimpleOnItemTouchListener() {
        // Screen coordinates: showing or hiding the header moves the list itself, which shifts list-relative y
        // mid-gesture and would read as a drag the other way. At most one change per gesture.
        private var downRawY = 0f
        override fun onInterceptTouchEvent(rv: RecyclerView, e: MotionEvent): Boolean {
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> { downRawY = e.rawY; gestureDecided = false }
                MotionEvent.ACTION_MOVE -> if (!gestureDecided) {
                    val slop = ViewConfiguration.get(rv.context).scaledTouchSlop
                    val dragY = e.rawY - downRawY
                    if (isCollapsed && dragY > slop && !rv.canScrollVertically(-1)) {
                        gestureDecided = true
                        applyCollapsed(collapsed = false, animate = true)
                    } else if (!isCollapsed && dragY < -slop && !rv.canScrollVertically(1) &&
                        isCompact(rv.resources.configuration.screenHeightDp) && !touchExploration() &&
                        !hasAnyFocus(header)
                    ) {
                        gestureDecided = true
                        applyCollapsed(collapsed = true, animate = true)
                    }
                }
            }
            return false
        }
    }

    private fun touchExploration(): Boolean =
        (list.context.getSystemService(Context.ACCESSIBILITY_SERVICE) as? AccessibilityManager)
            ?.isTouchExplorationEnabled == true

    /** Called (posted) when the list's height changes, so the screen can re-apply [bottomPaddingFor]. */
    var onListResized: (() -> Unit)? = null

    /**
     * Bottom padding for [list] that leaves at least [MIN_LAYOUT_DP] of layout space on short windows.
     * A RecyclerView lays out nothing (and cannot scroll, so the header could never collapse) when its bottom
     * padding fills its height, which happens in landscape under a tall header with the mini player and Dock.
     */
    fun bottomPaddingFor(desiredPx: Int): Int {
        if (!isCompact(list.resources.configuration.screenHeightDp) || list.height <= 0) return desiredPx
        val minLayout = (MIN_LAYOUT_DP * list.resources.displayMetrics.density).toInt()
        return desiredPx.coerceAtMost((list.height - list.paddingTop - minLayout).coerceAtLeast(0))
    }

    /** Adds the scroll, pull-down and resize listeners once. */
    fun attach() {
        if (attached) return
        attached = true
        list.addOnScrollListener(scrollListener)
        list.addOnItemTouchListener(pullDown)
        list.addOnLayoutChangeListener { _, _, top, _, bottom, _, oldTop, _, oldBottom ->
            if ((bottom - top) != (oldBottom - oldTop)) list.post { onListResized?.invoke() }
        }
    }

    /** Shows the header (no animation); call on tab/folder/content switches and config changes. */
    fun reset() {
        if (!isCollapsed && header.visibility == View.VISIBLE) return
        applyCollapsed(collapsed = false, animate = false)
    }

    private fun applyCollapsed(collapsed: Boolean, animate: Boolean) {
        isCollapsed = collapsed
        val parent = header.parent as? ViewGroup
        if (parent != null) {
            if (animate && !ZincMotion.reduced(header.context)) {
                TransitionManager.beginDelayedTransition(
                    parent,
                    AutoTransition().setDuration(TRANSITION_DURATION_MS),
                )
            } else {
                TransitionManager.endTransitions(parent)
            }
        }
        header.visibility = if (collapsed) View.GONE else View.VISIBLE
        onChanged?.invoke()
    }

    private fun hasAnyFocus(view: View): Boolean {
        if (view.hasFocus() || view.isAccessibilityFocused) return true
        if (view is ViewGroup) {
            for (i in 0 until view.childCount) {
                if (hasAnyFocus(view.getChildAt(i))) return true
            }
        }
        return false
    }

    companion object {
        const val COMPACT_MAX_HEIGHT_DP = 480
        const val MIN_LAYOUT_DP = 120
        private const val TRANSITION_DURATION_MS = 180L

        fun isCompact(screenHeightDp: Int): Boolean = screenHeightDp < COMPACT_MAX_HEIGHT_DP

        /** Pure decision with hysteresis. Returns the new collapsed state. */
        fun decide(
            compact: Boolean,
            collapsed: Boolean,
            dy: Int,
            scrollOffsetPx: Int,
            headerHeightPx: Int,
            canScrollUp: Boolean,
        ): Boolean {
            if (!compact) return false
            if (dy == 0 || headerHeightPx <= 0) return collapsed
            val halfHeader = headerHeightPx / 2
            return if (!collapsed) {
                dy > 0 && scrollOffsetPx > halfHeader
            } else {
                !(dy < 0 && (!canScrollUp || dy <= -halfHeader))
            }
        }
    }
}
