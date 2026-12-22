package com.zinccast.app.core

/** What one Back does in the Browser. */
enum class BrowserBackStep {
    /** Leave the address field; the page is untouched. */
    END_EDITING,
    /** The previous page of this tab. */
    PAGE_HISTORY,
    /** A page is still on its way and the one on screen is the tab's oldest: stop, and stay on it. */
    CANCEL_LOAD,
    /** A tab a link opened has nothing older: close it and show the page that opened it. */
    CLOSE_TO_OPENER,
    /** The tab's oldest page: show the start page (Forward returns to the page). */
    START_PAGE,
    /** Nothing left in the Browser: the app goes Home. */
    LEAVE,
}

/**
 * The one Back order of the Browser, shared by the system Back gesture or button and the toolbar's
 * Back, so they can never disagree. The keyboard, sheets and fullscreen video take Back before this.
 */
object BrowserBackPolicy {
    /**
     * [onPage]: the tab shows anything but its start page (a page, one still loading, an error).
     * [hasOlderPage]: the tab's own history has a page to return to.
     * [nextPagePending]: a page is on screen and the one asked for after it hasn't replaced it yet.
     * [openerOpen]: a link opened this tab and the tab it came from still exists.
     */
    fun decide(editing: Boolean, onPage: Boolean, hasOlderPage: Boolean, nextPagePending: Boolean, openerOpen: Boolean): BrowserBackStep = when {
        editing -> BrowserBackStep.END_EDITING
        !onPage -> BrowserBackStep.LEAVE
        hasOlderPage -> BrowserBackStep.PAGE_HISTORY
        nextPagePending -> BrowserBackStep.CANCEL_LOAD
        openerOpen -> BrowserBackStep.CLOSE_TO_OPENER
        else -> BrowserBackStep.START_PAGE
    }
}

/**
 * Which tabs keep their full history in the saved instance state. That state crosses a binder
 * transaction shared by the whole process (about 1 MB), and going over it crashes the app, so the
 * histories get a fixed budget. A tab left out still comes back, with its current page only.
 */
object TabHistoryBudget {
    const val MAX_TOTAL_BYTES = 300 * 1024

    /** Indices of [sizes] that fit, taken in [priority] order (active tab first, then most recent). */
    fun keep(sizes: List<Int>, priority: List<Int>, budget: Int = MAX_TOTAL_BYTES): Set<Int> {
        var left = budget
        val kept = LinkedHashSet<Int>()
        for (i in priority) {
            val size = sizes.getOrNull(i) ?: continue
            if (size in 1..left && kept.add(i)) left -= size
        }
        return kept
    }
}
