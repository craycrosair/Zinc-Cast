package com.zinccast.app.ui.navigation

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class ScreenSlotTest {

    @Test
    fun `nothing is built until first use`() {
        var created = 0
        val slot = ScreenSlot({ created++; Any() })
        assertFalse(slot.isBuilt)
        assertNull(slot.value)
        var ran = false
        slot.ifBuilt { ran = true }
        assertFalse(ran)
        assertEquals(0, created)
    }

    @Test
    fun `get builds once and returns the same value`() {
        var created = 0
        val slot = ScreenSlot({ created++; Any() })
        val a = slot.get()
        val b = slot.get()
        assertSame(a, b)
        assertEquals(1, created)
        assertTrue(slot.isBuilt)
        var seen: Any? = null
        slot.ifBuilt { seen = it }
        assertSame(a, seen)
    }

    @Test
    fun `onBuilt runs once with the value already readable`() {
        val events = mutableListOf<String>()
        lateinit var slot: ScreenSlot<String>
        slot = ScreenSlot({ events += "create"; "screen" }) { v ->
            // Wiring and catch-up read the slot from inside onBuilt: it must not build again.
            events += "built:$v:${slot.value}:${slot.get()}"
        }
        slot.get(); slot.get()
        assertEquals(listOf("create", "built:screen:screen:screen"), events)
    }

    @Test(expected = IllegalStateException::class)
    fun `a re-entrant build during create fails loudly`() {
        lateinit var slot: ScreenSlot<Any>
        slot = ScreenSlot({ slot.get() })
        slot.get()
    }

    @Test
    fun `a failing onBuilt leaves the slot pending so a later get retries`() {
        var created = 0
        var fail = true
        val slot = ScreenSlot({ created++; "screen" }) { if (fail) error("wiring failed") }
        try { slot.get() } catch (_: IllegalStateException) {}
        assertFalse(slot.isBuilt)
        assertNull(slot.value)
        fail = false
        assertEquals("screen", slot.get())
        assertEquals(2, created)
        assertTrue(slot.isBuilt)
    }

    @Test
    fun `stackIndex keeps the declared stacking order for any build order`() {
        // Simulate a container: add each order at stackIndex, then the children must be sorted.
        val buildOrders = listOf(
            listOf(0, 1, 2, 3, 4, 5, 6),
            listOf(0, 2, 4, 5, 3, 1, 6), // the deferred build order (Home, Videos, Music, Photos, Live, Browser, Settings)
            listOf(2, 0, 6, 1, 5, 3, 4), // Videos first (e.g. a restored screen), then Home, Settings, Browser…
            listOf(6, 5, 4, 3, 2, 1, 0),
        )
        for (orders in buildOrders) {
            val children = mutableListOf<Int>()
            for (o in orders) children.add(ScreenSlot.stackIndex(children, o), o)
            assertEquals("build order $orders", orders.sorted(), children)
        }
        assertEquals(0, ScreenSlot.stackIndex(emptyList(), 3))
    }

    @Test
    fun `buildNextPending builds in order, one per call`() {
        val built = mutableListOf<String>()
        val a = ScreenSlot({ built += "a"; "a" })
        val b = ScreenSlot({ built += "b"; "b" })
        val c = ScreenSlot({ built += "c"; "c" })
        val order = listOf(a, b, c)
        b.get() // built early on demand (e.g. the user navigated there first)
        assertTrue(ScreenSlot.buildNextPending(order))
        assertEquals(listOf("b", "a"), built)
        assertFalse(ScreenSlot.buildNextPending(order))
        assertEquals(listOf("b", "a", "c"), built)
        assertFalse(ScreenSlot.buildNextPending(order))
        assertEquals(3, built.size)
    }
}
