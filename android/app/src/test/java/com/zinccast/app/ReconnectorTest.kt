package com.zinccast.app

import com.zinccast.app.cast.Reconnector
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class ReconnectorTest {
    private val asked = ArrayList<Long>()

    private fun TestScope.reconnector(answersAt: Long = Long.MAX_VALUE) = Reconnector(backgroundScope) {
        asked += currentTime
        currentTime >= answersAt
    }

    private fun TestScope.pass(ms: Long) { advanceTimeBy(ms); runCurrent() }

    @Test fun asksLessAndLessOftenUntilTheTvAnswers() = runTest {
        val r = reconnector(answersAt = 60_000)
        r.start(); r.start() // each redraw of the screen says it again
        pass(200_000)
        assertEquals(listOf(1_000L, 3_000L, 7_000L, 15_000L, 31_000L, 61_000L), asked)
        assertFalse(r.active)
    }

    @Test fun givesUpAfterTenMinutesUntilAskedAgain() = runTest {
        val r = reconnector()
        r.start()
        pass(Reconnector.GIVE_UP_MS + 1_000)
        assertFalse(r.active)
        val n = asked.size
        r.start()
        pass(60_000)
        assertEquals("the same drop doesn't start it again", n, asked.size)
        r.restart()
        pass(1_000)
        assertEquals(n + 1, asked.size)
    }

    @Test fun theNextDropIsANewOne() = runTest {
        val r = reconnector()
        r.start()
        pass(3_000)
        r.stop()
        pass(60_000)
        assertEquals(2, asked.size)
        r.start()
        assertTrue(r.active)
        pass(1_000)
        assertEquals(3, asked.size)
    }
}
