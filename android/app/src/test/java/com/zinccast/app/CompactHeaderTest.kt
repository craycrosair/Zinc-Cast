package com.zinccast.app

import com.zinccast.app.ui.kit.CompactHeader
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CompactHeaderTest {

    @Test
    fun isCompact_checksThresholdStrictlyBelow480Dp() {
        assertTrue(CompactHeader.isCompact(360))
        assertTrue(CompactHeader.isCompact(479))
        assertFalse(CompactHeader.isCompact(480))
        assertFalse(CompactHeader.isCompact(640))
    }

    @Test
    fun notCompact_neverCollapsesAndForcesExpand() {
        assertFalse(
            CompactHeader.decide(
                compact = false,
                collapsed = false,
                dy = 120,
                scrollOffsetPx = 600,
                headerHeightPx = 200,
                canScrollUp = true,
            ),
        )
        assertFalse(
            CompactHeader.decide(
                compact = false,
                collapsed = true,
                dy = 0,
                scrollOffsetPx = 600,
                headerHeightPx = 200,
                canScrollUp = true,
            ),
        )
        assertFalse(
            CompactHeader.decide(
                compact = false,
                collapsed = true,
                dy = 50,
                scrollOffsetPx = 600,
                headerHeightPx = 200,
                canScrollUp = true,
            ),
        )
    }

    @Test
    fun downwardScroll_collapsesOnlyPastHalfHeader() {
        assertFalse(
            CompactHeader.decide(
                compact = true,
                collapsed = false,
                dy = 20,
                scrollOffsetPx = 99,
                headerHeightPx = 200,
                canScrollUp = true,
            ),
        )
        assertFalse(
            CompactHeader.decide(
                compact = true,
                collapsed = false,
                dy = 20,
                scrollOffsetPx = 100,
                headerHeightPx = 200,
                canScrollUp = true,
            ),
        )
        assertTrue(
            CompactHeader.decide(
                compact = true,
                collapsed = false,
                dy = 20,
                scrollOffsetPx = 101,
                headerHeightPx = 200,
                canScrollUp = true,
            ),
        )
    }

    @Test
    fun dyZero_keepsCurrentState() {
        assertFalse(
            CompactHeader.decide(
                compact = true,
                collapsed = false,
                dy = 0,
                scrollOffsetPx = 500,
                headerHeightPx = 200,
                canScrollUp = true,
            ),
        )
        assertTrue(
            CompactHeader.decide(
                compact = true,
                collapsed = true,
                dy = 0,
                scrollOffsetPx = 0,
                headerHeightPx = 200,
                canScrollUp = false,
            ),
        )
    }

    @Test
    fun upwardScroll_expandsAtTop() {
        assertFalse(
            CompactHeader.decide(
                compact = true,
                collapsed = true,
                dy = -4,
                scrollOffsetPx = 0,
                headerHeightPx = 200,
                canScrollUp = false,
            ),
        )
    }

    @Test
    fun upwardScroll_smallMidList_staysCollapsed() {
        assertTrue(
            CompactHeader.decide(
                compact = true,
                collapsed = true,
                dy = -10,
                scrollOffsetPx = 300,
                headerHeightPx = 200,
                canScrollUp = true,
            ),
        )
        assertTrue(
            CompactHeader.decide(
                compact = true,
                collapsed = true,
                dy = -99,
                scrollOffsetPx = 300,
                headerHeightPx = 200,
                canScrollUp = true,
            ),
        )
    }

    @Test
    fun upwardFling_largeMidList_expands() {
        assertFalse(
            CompactHeader.decide(
                compact = true,
                collapsed = true,
                dy = -100,
                scrollOffsetPx = 300,
                headerHeightPx = 200,
                canScrollUp = true,
            ),
        )
        assertFalse(
            CompactHeader.decide(
                compact = true,
                collapsed = true,
                dy = -180,
                scrollOffsetPx = 300,
                headerHeightPx = 200,
                canScrollUp = true,
            ),
        )
    }

    @Test
    fun nonPositiveHeaderHeight_keepsStateWhenCompact() {
        assertFalse(
            CompactHeader.decide(
                compact = true,
                collapsed = false,
                dy = 40,
                scrollOffsetPx = 200,
                headerHeightPx = 0,
                canScrollUp = true,
            ),
        )
        assertTrue(
            CompactHeader.decide(
                compact = true,
                collapsed = true,
                dy = -10,
                scrollOffsetPx = 200,
                headerHeightPx = 0,
                canScrollUp = true,
            ),
        )
    }
}
