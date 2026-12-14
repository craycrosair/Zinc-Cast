package com.zinccast.app

import com.zinccast.app.cast.CastSessionGate
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/** The session rules behind Chromecast ↔ DLNA and Chromecast ↔ Chromecast switching. */
class CastSessionGateTest {
    private class S(val name: String) { override fun toString() = name }

    @Test fun aFollowedSessionIsDelivered() {
        val g = CastSessionGate<S>()
        val a = S("A")
        g.follow(a)
        assertTrue(g.shouldDeliver(a))
        assertSame(a, g.followed())
    }

    @Test fun endingAChromecastForADlnaTvIgnoresItsLateCallbacks() {
        // User picks a DLNA TV: the app drops session A at once; A's ended/failed callbacks arrive later.
        val g = CastSessionGate<S>()
        val a = S("A")
        g.follow(a)
        g.dropCurrent(alsoDrop = a)
        assertNull(g.followed())
        assertFalse("late 'ended' of A must not reach the app", g.shouldDeliver(a))
        g.finished(a)
        assertNull(g.followed())
    }

    @Test fun switchingChromecastsDeliversOnlyTheNewSession() {
        // Connected to A, user picks B: A is dropped before B starts; A's NONE must not fail B's connect.
        val g = CastSessionGate<S>()
        val a = S("A"); val b = S("B")
        g.follow(a)
        g.dropCurrent(alsoDrop = a)
        g.follow(b)
        assertTrue(g.shouldDeliver(b))
        assertFalse(g.shouldDeliver(a))
        g.finished(a) // A's onSessionEnded arrives after B started
        assertSame(b, g.followed())
        assertTrue(g.shouldDeliver(b))
    }

    @Test fun cancellingWhileConnectingSuppressesTheStartFailure() {
        // Session S is starting (follow), user taps Cancel: the SDK reports onSessionStartFailed for S.
        val g = CastSessionGate<S>()
        val s = S("S")
        g.follow(s)
        g.dropCurrent()
        assertFalse(g.shouldDeliver(s))
        g.finished(s)
    }

    @Test fun aDroppedSessionCannotBeFollowedAgain() {
        val g = CastSessionGate<S>()
        val a = S("A")
        g.follow(a); g.dropCurrent()
        g.follow(a) // a stale 'resumed' of the dropped session
        assertNull(g.followed())
    }

    @Test fun aGenuineEndOfTheFollowedSessionIsDelivered() {
        // The TV was switched off: not dropped by the app, so the user is told.
        val g = CastSessionGate<S>()
        val a = S("A")
        g.follow(a)
        assertTrue(g.shouldDeliver(a))
        g.finished(a)
        assertNull(g.followed())
    }

    @Test fun droppedMemoryIsBounded() {
        val g = CastSessionGate<S>()
        val all = (1..10).map { S("S$it") }
        for (s in all) { g.follow(s); g.dropCurrent() }
        assertFalse(g.shouldDeliver(all.last()))
        assertTrue("old dropped sessions are eventually forgotten", g.shouldDeliver(all.first()))
    }
}
