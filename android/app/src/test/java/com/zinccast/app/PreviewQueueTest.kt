package com.zinccast.app

import com.zinccast.app.player.PreviewQueue
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PreviewQueueTest {
    private var t = 1_000L
    private val q = PreviewQueue({ t }, limitMs = 2_000)

    @Test fun onlyTheNewestPlaceIsLookedUpNext() {
        assertEquals(10_000L, q.want(10_400))
        assertNull(q.want(20_000)); assertNull(q.want(30_000))
        assertEquals(30_000L, q.shown())
        assertNull("nothing more to do", q.shown())
    }

    @Test fun thePlaceThatIsShownIsNotLookedUpAgain() {
        q.want(10_000); q.shown()
        assertNull(q.want(10_900))
        assertEquals(11_000L, q.want(11_000))
    }

    @Test fun aSlowPictureDoesNotHoldUpTheNextForLong() {
        q.want(10_000)
        t += 1_999; assertNull(q.want(20_000))
        t += 1; assertEquals(21_000L, q.want(21_000))
    }

    @Test fun aNewDragBeginsAnew() {
        q.want(10_000); q.reset()
        assertEquals(10_000L, q.want(10_000))
    }

    @Test fun nobodyWaitsForAPictureThatIsFetchedAhead() {
        assertTrue(q.ahead(50_000))
        assertFalse("one at a time", q.ahead(60_000))
        assertEquals("the finger goes first", 10_000L, q.want(10_000))
        assertFalse(q.ahead(60_000))
        assertNull(q.shown())
        assertTrue(q.ahead(60_000))
        assertNull(q.shown())
        assertEquals("a place fetched ahead can be asked for", 60_000L, q.want(60_000))
    }
}
