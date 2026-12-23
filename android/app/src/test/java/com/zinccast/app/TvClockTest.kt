package com.zinccast.app

import com.zinccast.app.cast.TvClock
import org.junit.Assert.assertEquals
import org.junit.Test

class TvClockTest {
    private var t = 100_000L
    private val clock = TvClock { t }
    private fun says(position: Long, playing: Boolean = true, media: String = "film") =
        clock.report(position, 600_000, playing, media)

    @Test fun runsOnBetweenAnswersAndStopsWhenPaused() {
        says(10_000)
        t += 1_500
        assertEquals(11_500, clock.position())
        says(12_000, playing = false)
        t += 3_000
        assertEquals(12_000, clock.position())
    }

    @Test fun theSameAnswerAgainDoesNotHoldItBack() {
        says(10_000)
        t += 1_000
        says(10_000) // the cached status, read once more
        assertEquals(11_000, clock.position())
    }

    @Test fun aSilentTvStopsTheClock() {
        says(10_000)
        t += 60_000
        assertEquals(10_000 + TvClock.MAX_RUN_MS, clock.position())
    }

    @Test fun roundingNeverStepsBack() {
        says(10_000)
        t += 2_000
        says(11_000)
        assertEquals(12_000, clock.position())
        t += 2_000
        says(20_000) // someone used the TV's own remote
        assertEquals(20_000, clock.position())
        t += 100
        says(5_000)
        assertEquals(5_000, clock.position())
    }

    @Test fun aSkipShowsAtOnceAndOldAnswersArePassedOver() {
        says(10_000)
        clock.skip(300_000)
        t += 500
        assertEquals(300_500, clock.position())
        says(10_500)
        assertEquals(300_500, clock.position())
        t += 2_000
        says(294_000) // the key frame before the target
        assertEquals(294_000, clock.position())
    }

    @Test fun aShortSkipIsNotUndoneByAnOldAnswer() {
        says(10_000)
        clock.skip(20_000)
        t += 500
        says(11_000)
        assertEquals(20_500, clock.position())
        t += 1_000
        says(20_000)
        assertEquals(21_500, clock.position())
    }

    @Test fun quickSkipsAddUp() {
        says(10_000, playing = false)
        repeat(3) { clock.skip(clock.position() + 10_000); t += 200; says(10_000L + it, playing = false) }
        assertEquals(40_000, clock.position())
    }

    @Test fun aSkipTheTvNeverFollowsIsGivenUp() {
        says(10_000)
        clock.skip(300_000)
        t += TvClock.FOLLOW_MS
        says(15_000)
        assertEquals(15_000, clock.position())
    }

    @Test fun anotherVideoStartsAnew() {
        says(10_000)
        clock.skip(300_000)
        t += 100
        says(0, media = "next")
        assertEquals(0, clock.position())
    }

    @Test fun neverPastTheEnd() {
        says(599_000)
        t += 3_000
        assertEquals(600_000, clock.position())
    }
}
