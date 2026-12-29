package com.zinccast.app

import com.zinccast.app.media.MusicBarRule
import com.zinccast.app.media.MusicUiState.Phase
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MusicBarRuleTest {
    private var t = 100_000L
    private val rule = MusicBarRule({ t })

    @Test fun aSongFromAnEarlierTimeDoesNotBringUpTheBar() {
        for (phase in listOf(Phase.IDLE, Phase.RESTORED, Phase.PAUSED, Phase.ENDED, Phase.ERROR)) assertFalse("$phase", rule.shows(phase))
        assertNull(rule.leavesAt)
    }

    @Test fun itShowsWhileASongLoadsOrPlays() {
        assertTrue(rule.shows(Phase.PREPARING))
        assertTrue(rule.shows(Phase.PLAYING))
        t += 3_600_000
        assertTrue(rule.shows(Phase.PLAYING))
        assertNull(rule.leavesAt)
        assertFalse(rule.shows(Phase.IDLE))
    }

    @Test fun afterAPauseItStaysForAMoment() {
        rule.shows(Phase.PLAYING)
        assertTrue(rule.shows(Phase.PAUSED))
        assertEquals(t + 8_000, rule.leavesAt)
        t += 7_999
        assertTrue(rule.shows(Phase.PAUSED)) // more news of the same pause doesn't make it longer
        t += 1
        assertFalse(rule.shows(Phase.PAUSED))
        assertFalse("gone until it plays again", rule.shows(Phase.PAUSED))
        assertTrue(rule.shows(Phase.PLAYING))
    }

    @Test fun aShortInterruptionDoesNotMakeItComeAndGo() {
        rule.shows(Phase.PLAYING)
        repeat(3) {
            assertTrue(rule.shows(Phase.PAUSED)); t += 5_000
            assertTrue(rule.shows(Phase.PLAYING)); t += 60_000
        }
    }

    @Test fun itSaysWhyASongFailedAndThenGoes() {
        rule.shows(Phase.PREPARING)
        assertTrue(rule.shows(Phase.ERROR))
        t += 8_000
        assertFalse(rule.shows(Phase.ERROR))
        rule.shows(Phase.PLAYING)
        assertTrue(rule.shows(Phase.ENDED))
        t += 3_000
        assertFalse(rule.shows(Phase.ENDED))
    }
}
