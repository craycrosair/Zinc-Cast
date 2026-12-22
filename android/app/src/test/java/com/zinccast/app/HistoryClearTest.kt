package com.zinccast.app

import com.zinccast.app.core.HistoryClear
import com.zinccast.app.model.Visit
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException
import kotlin.coroutines.CoroutineContext

/** Clear history when the disk doesn't play along (DL-39). */
@OptIn(ExperimentalCoroutinesApi::class)
class HistoryClearTest {
    private val a = Visit("A", "https://a.example", 1)
    private val b = Visit("B", "https://b.example", 2)

    /** As [com.zinccast.app.core.Stores] keeps it, with a disk that can fail. */
    private inner class Store(val commits: () -> Boolean) {
        var shown = listOf(b, a)
        fun clear() = shown.also { shown = emptyList() }
        fun restore(previous: List<Visit>) { shown = HistoryClear.merge(shown, previous, 50) }
    }

    @Test fun clearedForGood() = runTest {
        val s = Store { true }
        assertTrue(HistoryClear.run(StandardTestDispatcher(testScheduler), s::clear, s.commits, s::restore))
        assertEquals(emptyList<Visit>(), s.shown)
    }

    @Test fun aFailedOrThrowingDiskBringsEverythingBack() = runTest {
        var errors = 0
        for (commit in listOf<() -> Boolean>({ false }, { throw IOException("full") })) {
            val s = Store(commit)
            assertFalse(HistoryClear.run(StandardTestDispatcher(testScheduler), s::clear, s.commits, s::restore) { errors++ })
            assertEquals(listOf(b, a), s.shown)
        }
        assertEquals(1, errors)
    }

    @Test fun pagesVisitedMeanwhileStayInFront() = runTest {
        val c = Visit("C", "https://c.example", 3)
        val again = Visit("A again", "https://a.example", 4)
        lateinit var s: Store
        s = Store { s.shown = listOf(again, c); false }
        assertFalse(HistoryClear.run(StandardTestDispatcher(testScheduler), s::clear, s.commits, s::restore))
        assertEquals(listOf(again, c, b), s.shown)
    }

    @Test fun leavingTheScreenMidwayStillBringsItBack() = runTest {
        val s = Store { false }
        val waiting = ArrayDeque<Runnable>()
        val disk = object : CoroutineDispatcher() {
            override fun dispatch(context: CoroutineContext, block: Runnable) { waiting += block }
        }
        val screen = launch { HistoryClear.run(disk, s::clear, s.commits, s::restore) }
        runCurrent()
        assertEquals("gone from the screen at once", emptyList<Visit>(), s.shown)
        screen.cancel()
        waiting.removeFirst().run()
        advanceUntilIdle()
        assertEquals(listOf(b, a), s.shown)
    }

    @Test fun mergeKeepsEachPageOnceAndTheLimit() {
        assertEquals(listOf(b, a), HistoryClear.merge(listOf(b), listOf(b.copy(title = "old"), a), 50))
        assertEquals(listOf(b), HistoryClear.merge(listOf(b), listOf(a), 1))
    }
}
