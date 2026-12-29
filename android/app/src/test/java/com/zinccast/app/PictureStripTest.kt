package com.zinccast.app

import com.zinccast.app.player.PictureStrip
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PictureStripTest {
    @Test fun theNearestPictureIsShown() {
        val s = PictureStrip<String>(10)
        assertNull(s.near(5))
        s.put(10_000, "a"); s.put(20_000, "b")
        assertEquals(10_000L to "a", s.near(0))
        assertEquals(10_000L to "a", s.near(14_000))
        assertEquals(20_000L to "b", s.near(16_000))
        assertEquals(20_000L to "b", s.near(99_000))
        assertTrue(s.has(11_000, 1_000)); assertFalse(s.has(12_000, 1_000))
    }

    @Test fun aFullStripGivesUpTheFarthestOne() {
        val gone = ArrayList<String>()
        val s = PictureStrip(3, gone::add)
        for (t in 1L..3L) s.put(t * 1_000, "p$t")
        s.put(4_000, "p4")
        assertEquals(listOf("p1"), gone)
        s.put(1_500, "p1.5")
        assertEquals(listOf("p1", "p4"), gone)
        s.put(2_000, "again")
        assertEquals(listOf("p1", "p4", "p2"), gone)
        assertEquals(3, s.size)
        s.clear()
        assertEquals(6, gone.size)
    }

    @Test fun fetchedAheadCoarselyFirst() {
        assertEquals(listOf(50L, 450L, 250L, 650L, 150L, 350L, 550L, 750L), PictureStrip.plan(800, 8, 1))
        // A short clip gets no more than one every [apartMs].
        assertEquals(3, PictureStrip.plan(13_000, 48, 4_000).size)
        assertTrue(PictureStrip.plan(0, 48, 4_000).isEmpty())
        val film = PictureStrip.plan(2 * 3_600_000L, 48, 4_000)
        assertEquals(48, film.toSet().size)
        assertTrue(film.all { it in 0..7_200_000 })
    }
}
