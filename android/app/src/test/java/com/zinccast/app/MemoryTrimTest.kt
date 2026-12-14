package com.zinccast.app

import com.zinccast.app.core.MemoryTrim
import com.zinccast.app.core.MemoryTrim.Level
import com.zinccast.app.core.clearedMessage
import com.zinccast.app.core.BrowserText
import com.zinccast.app.core.ClearOutcome
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** DL-12 memory pressure fan-out; DL-03 clear message when history can't be cleared yet. */
class MemoryTrimTest {

    @Test fun mapsAndroidTrimLevels() {
        assertNull(MemoryTrim.levelFor(0))
        assertNull(MemoryTrim.levelFor(MemoryTrim.TRIM_MEMORY_RUNNING_MODERATE))
        assertEquals(Level.REDUCE, MemoryTrim.levelFor(MemoryTrim.TRIM_MEMORY_RUNNING_LOW))
        assertEquals(Level.CLEAR, MemoryTrim.levelFor(MemoryTrim.TRIM_MEMORY_RUNNING_CRITICAL))
        assertEquals(Level.REDUCE, MemoryTrim.levelFor(MemoryTrim.TRIM_MEMORY_UI_HIDDEN))
        assertEquals(Level.CLEAR, MemoryTrim.levelFor(MemoryTrim.TRIM_MEMORY_BACKGROUND))
        assertEquals(Level.CLEAR, MemoryTrim.levelFor(60)) // TRIM_MEMORY_MODERATE
        assertEquals(Level.CLEAR, MemoryTrim.levelFor(80)) // TRIM_MEMORY_COMPLETE (= onLowMemory)
    }

    @Test fun trimsEveryLiveMemberEvenWhenOneFails() {
        val seen = ArrayList<Level>()
        val good = MemoryTrim.Trimmable { seen += it }
        val bad = MemoryTrim.Trimmable { throw IllegalStateException("boom") }
        MemoryTrim.register(good)
        MemoryTrim.register(bad)
        val ran = MemoryTrim.onTrimMemory(MemoryTrim.TRIM_MEMORY_BACKGROUND)
        assertTrue(ran >= 1)
        assertEquals(listOf(Level.CLEAR), seen)
        assertEquals(0, MemoryTrim.onTrimMemory(MemoryTrim.TRIM_MEMORY_RUNNING_MODERATE))
        assertEquals(listOf(Level.CLEAR), seen) // moderate pressure while visible: nothing
        // Registration is weak: keep both reachable until here.
        java.lang.ref.Reference.reachabilityFence(good)
        java.lang.ref.Reference.reachabilityFence(bad)
    }

    @Test fun registrationIsWeak() {
        // Capturing lambdas: each is a distinct instance (a non-capturing one would be a cached singleton).
        fun registerGarbage(n: Int) { repeat(n) { i -> MemoryTrim.register(MemoryTrim.Trimmable { check(i >= 0) }) } }
        registerGarbage(50)
        val before = MemoryTrim.size()
        var tries = 0
        while (MemoryTrim.size() > before - 50 && tries++ < 100) {
            System.gc()
            Thread.sleep(10)
        }
        assertTrue("unreferenced members were not released (${MemoryTrim.size()} of $before)", MemoryTrim.size() <= before - 50)
    }

    @Test fun clearMessageSaysWhenHistoryFinishesLater() {
        assertEquals(BrowserText.CLEARED_COMPLETE, clearedMessage(ClearOutcome.COMPLETE, historyCleared = true))
        assertEquals(BrowserText.CLEARED_PARTIAL, clearedMessage(ClearOutcome.PARTIAL, historyCleared = true))
        assertEquals(BrowserText.CLEAR_UNFINISHED, clearedMessage(ClearOutcome.COMPLETE, historyCleared = false))
        // A partial WebView clear never claims that site storage was cleared.
        val partialUnfinished = clearedMessage(ClearOutcome.PARTIAL, historyCleared = false)
        assertEquals(BrowserText.CLEAR_UNFINISHED_PARTIAL, partialUnfinished)
        assertFalse(partialUnfinished.contains("site storage cleared"))
        assertTrue(partialUnfinished.contains("may remain"))
    }
}
