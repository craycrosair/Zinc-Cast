package com.zinccast.app

import com.zinccast.app.cast.TvPress
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TvPressTest {
    private var t = 100_000L
    private val press = TvPress { t }
    private fun says(playing: Boolean, media: String = "film") = press.report(playing, media)

    @Test fun aPressShowsAtOnceUntilTheTvFollows() {
        says(true)
        press.asked(false)
        assertEquals(false, press.waitingFor)
        t += 800; says(true)
        assertEquals("an old answer doesn't turn the button back", false, press.waitingFor)
        t += 400; says(false)
        assertNull(press.waitingFor)
        assertFalse(press.pausedByTv)
    }

    @Test fun aTvThatNeverFollowsOrRefusesIsShownAsItIs() {
        says(true)
        press.asked(false)
        t += TvPress.FOLLOW_MS
        assertNull(press.waitingFor)
        press.asked(false); press.refused()
        assertNull(press.waitingFor)
    }

    @Test fun aPauseNobodyPressedHereCameFromTheTv() {
        says(true); t += 10_000; says(false)
        assertTrue(press.pausedByTv)
        t += 2_000; says(true)
        assertFalse(press.pausedByTv)
        // Playing on from the phone, and then the TV's own remote once more.
        press.asked(false); says(false); assertFalse(press.pausedByTv)
        press.asked(true); says(true); t += 60_000; says(false)
        assertTrue(press.pausedByTv)
    }

    @Test fun aPlayThatIsTakenBackIsNoPauseOfTheTv() {
        says(true); press.asked(false); says(false); t += 30_000
        press.asked(true); says(true); t += 700; says(false)
        assertFalse(press.pausedByTv)
    }

    @Test fun skippingAndAnotherVideoAreNoPause() {
        says(true); press.busy(); t += 1_000; says(false)
        assertFalse(press.pausedByTv)
        says(true); t += 60_000; says(false, "other")
        assertFalse(press.pausedByTv)
    }
}
