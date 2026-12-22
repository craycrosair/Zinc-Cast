package com.zinccast.app

import com.zinccast.app.core.BrowserBackPolicy
import com.zinccast.app.core.BrowserBackStep
import com.zinccast.app.core.TabHistoryBudget
import org.junit.Assert.assertEquals
import org.junit.Test

/** The Browser's Back order and the size limit on saved tab histories. Real gestures: BrowserBackTest (androidTest). */
class BrowserBackPolicyTest {

    private fun step(editing: Boolean = false, onPage: Boolean = true, older: Boolean = false, pending: Boolean = false, opener: Boolean = false) =
        BrowserBackPolicy.decide(editing, onPage, older, pending, opener)

    @Test fun editingEndsBeforeAnyNavigation() {
        for (onPage in listOf(true, false)) for (older in listOf(true, false)) for (opener in listOf(true, false)) {
            assertEquals(BrowserBackStep.END_EDITING, step(editing = true, onPage = onPage, older = older, opener = opener))
        }
    }

    @Test fun ownHistoryComesBeforeTheOpener() {
        assertEquals(BrowserBackStep.PAGE_HISTORY, step(older = true, opener = true))
        assertEquals(BrowserBackStep.PAGE_HISTORY, step(older = true))
    }

    @Test fun aLinkTabWithoutHistoryReturnsToItsOpener() =
        assertEquals(BrowserBackStep.CLOSE_TO_OPENER, step(opener = true))

    @Test fun aLoadOnItsWayIsCancelledOnlyWhenNothingIsOlder() {
        assertEquals(BrowserBackStep.PAGE_HISTORY, step(older = true, pending = true))
        assertEquals(BrowserBackStep.CANCEL_LOAD, step(pending = true))
        assertEquals(BrowserBackStep.CANCEL_LOAD, step(pending = true, opener = true))
        assertEquals(BrowserBackStep.LEAVE, step(onPage = false, pending = true))
    }

    @Test fun theOldestPageGoesToTheStartPageNotHome() =
        assertEquals(BrowserBackStep.START_PAGE, step())

    @Test fun onlyTheStartPageLeavesTheBrowser() {
        assertEquals(BrowserBackStep.LEAVE, step(onPage = false))
        // Pages waiting behind the start page (Forward) are not somewhere Back can go.
        assertEquals(BrowserBackStep.LEAVE, step(onPage = false, older = true))
        for (older in listOf(true, false)) for (opener in listOf(true, false)) {
            assert(step(older = older, opener = opener) != BrowserBackStep.LEAVE)
        }
    }

    @Test fun historiesThatFitAreAllKept() =
        assertEquals(setOf(0, 1, 2), TabHistoryBudget.keep(listOf(10, 20, 30), listOf(2, 0, 1), budget = 60))

    @Test fun theActiveTabIsKeptFirstAndTheTotalStaysInBudget() {
        val sizes = listOf(50, 40, 30, 20)
        val kept = TabHistoryBudget.keep(sizes, priority = listOf(1, 0, 2, 3), budget = 100)
        assertEquals(setOf(1, 0), kept)
        assertEquals(setOf(1, 3), TabHistoryBudget.keep(sizes, priority = listOf(1, 0, 2, 3), budget = 65))
    }

    @Test fun emptyOversizedAndUnknownEntriesAreSkipped() {
        assertEquals(setOf(2), TabHistoryBudget.keep(listOf(0, 500, 5), listOf(0, 1, 2, 9, 2), budget = 100))
        assertEquals(emptySet<Int>(), TabHistoryBudget.keep(emptyList(), listOf(0)))
    }
}
