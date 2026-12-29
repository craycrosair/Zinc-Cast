package com.zinccast.app

import com.zinccast.app.media.PhoneShares
import com.zinccast.app.media.PhoneShares.Revoke
import com.zinccast.app.media.ShareIdleWatch
import com.zinccast.core.PlaybackState
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Share lifecycle rules (Batch D: DL-30, DL-31, DL-32). */
@OptIn(ExperimentalCoroutinesApi::class)
class PhoneSharesTest {

    /** Stands in for the engine's media server: one share at a time, stop ends everything. */
    private class FakeServer : PhoneShares.Backend {
        var sharing = false
        var stops = 0
        override fun stopSharing() { stops++; sharing = false }
        override fun isSharing() = sharing
    }

    private val a = "http://192.168.1.5:40000/media/" + "a".repeat(32) + "/a.mp4"
    private val b = "http://192.168.1.5:40000/media/" + "b".repeat(32) + "/b.mp4"
    private val uriA = "content://media/external/video/media/1"
    private val uriB = "content://media/external/video/media/2"

    private fun shared(server: FakeServer, shares: PhoneShares, url: String, uri: String) {
        server.sharing = true
        shares.record(url, uri)
    }

    @Test fun mapsServedUrlToPhoneUriEvenAfterTheShareEnds() {
        val server = FakeServer(); val shares = PhoneShares(server)
        shared(server, shares, a, uriA)
        assertTrue(shares.isLive(a))
        assertEquals(uriA, shares.stableUrl(a))
        assertEquals(Revoke.REVOKED, shares.revokeIfCurrent(a))
        // DL-30: replay / Undo / history still find the phone file, but it is no longer live.
        assertFalse(shares.isLive(a))
        assertTrue(shares.isServedPhoneFile(a))
        assertEquals(uriA, shares.stableUrl(a))
        assertEquals("https://example.com/v.m3u8", shares.stableUrl("https://example.com/v.m3u8"))
        assertNull(shares.stableUrl(null))
    }

    @Test fun neverEndsANewerShare() {
        val server = FakeServer(); val shares = PhoneShares(server)
        shared(server, shares, a, uriA)
        shared(server, shares, b, uriB) // the engine replaced A with B
        assertEquals(Revoke.NOT_CURRENT, shares.revokeIfCurrent(a))
        assertEquals(0, server.stops)
        assertTrue(shares.isLive(b))
    }

    @Test fun anotherCastInFlightDefersTheRevokeUntilItEnds() {
        val server = FakeServer(); val shares = PhoneShares(server)
        shared(server, shares, a, uriA)
        val newer = shares.beginCast()
        assertEquals(Revoke.DEFERRED, shares.revokeIfCurrent(a))
        assertEquals(0, server.stops)
        // The newer cast didn't share anything (e.g. a refused link): A is still due to end.
        assertTrue(shares.endCast(newer)) // the caller releases LocalCastService
        assertEquals(1, server.stops)
        assertNull(shares.current)
    }

    @Test fun aDeferredRevokeIsDroppedWhenTheNewerCastReplacedTheShare() {
        val server = FakeServer(); val shares = PhoneShares(server)
        shared(server, shares, a, uriA)
        val newer = shares.beginCast()
        assertEquals(Revoke.DEFERRED, shares.revokeIfCurrent(a))
        shared(server, shares, b, uriB)
        assertFalse(shares.endCast(newer))
        assertEquals(0, server.stops)
        assertTrue(shares.isLive(b))
    }

    @Test fun remembersSeveralEndedSharesButNotForever() {
        val server = FakeServer(); val shares = PhoneShares(server)
        val urls = (0 until 20).map { "http://192.168.1.5:40000/media/${"%032x".format(it)}/v.mp4" }
        urls.forEachIndexed { i, u -> shared(server, shares, u, "content://media/external/video/media/$i") }
        // Two or more shares back still maps to its phone file (status and Undo lag behind).
        assertEquals("content://media/external/video/media/17", shares.stableUrl(urls[17]))
        assertEquals("content://media/external/video/media/4", shares.stableUrl(urls[4]))
        assertTrue(shares.isServedPhoneFile(urls[4]))
        // Bounded: the oldest are forgotten.
        assertEquals(urls[3], shares.stableUrl(urls[3]))
        assertFalse(shares.isServedPhoneFile(urls[0]))
    }

    @Test fun aCastMayEndItsOwnShareWhileInFlight() {
        val server = FakeServer(); val shares = PhoneShares(server)
        val own = shares.beginCast()
        shared(server, shares, a, uriA)
        assertEquals(Revoke.REVOKED, shares.revokeIfCurrent(a, byCast = own))
        shares.endCast(own)
        shares.endCast(own) // idempotent
        assertEquals(1, server.stops)
    }

    @Test fun aRelayIsEndedOnlyWhileNoPhoneFileReplacedIt() {
        val server = FakeServer(); val shares = PhoneShares(server)
        server.sharing = true // a live relay: no phone file
        assertEquals(Revoke.REVOKED, shares.revokeIfCurrent(null))
        assertEquals(Revoke.NOT_CURRENT, shares.revokeIfCurrent(null)) // nothing shared any more
        shared(server, shares, a, uriA)
        assertEquals(Revoke.NOT_CURRENT, shares.revokeIfCurrent(null))
        assertEquals(1, server.stops)
    }

    @Test fun stopAllClearsPendingRevokes() {
        val server = FakeServer(); val shares = PhoneShares(server)
        shared(server, shares, a, uriA)
        val newer = shares.beginCast()
        shares.revokeIfCurrent(a)
        shares.stopAll()
        assertEquals(1, server.stops)
        shared(server, shares, a, uriA) // same URL can't recur (one-time tokens); proves the deferral is gone
        shares.endCast(newer)
        assertEquals(1, server.stops)
    }

    // ------------------------------------------------------------------ LocalCastService idle rule

    private class Watch(scope: TestScope, val shares: PhoneShares) {
        var done = 0
        val watch = ShareIdleWatch(scope, shares, graceMs = 60_000, retryMs = 2_000) { done++ }
    }

    @Test fun endsTheWatchedShareAfterTheGracePeriod() = runTest {
        val server = FakeServer(); val shares = PhoneShares(server)
        shared(server, shares, a, uriA)
        val w = Watch(this, shares)
        assertTrue(w.watch.watch(1, a))
        w.watch.onState(PlaybackState.STOPPED)
        advanceTimeBy(59_999); runCurrent()
        assertEquals(0, server.stops)
        advanceTimeBy(2); runCurrent()
        assertEquals(1, server.stops)
        assertEquals(1, w.done)
    }

    @Test fun playingAgainCancelsTheTimer() = runTest {
        val server = FakeServer(); val shares = PhoneShares(server)
        shared(server, shares, a, uriA)
        val w = Watch(this, shares)
        w.watch.watch(1, a)
        w.watch.onState(PlaybackState.STOPPED)
        advanceTimeBy(30_000)
        w.watch.onState(PlaybackState.PLAYING)
        advanceTimeBy(120_000); runCurrent()
        assertEquals(0, server.stops)
        assertEquals(0, w.done)
    }

    @Test fun aTvThatStoppedAnsweringGetsMoreTime() = runTest {
        val server = FakeServer(); val shares = PhoneShares(server)
        shared(server, shares, a, uriA)
        var done = 0
        val watch = ShareIdleWatch(this, shares, graceMs = 60_000, retryMs = 2_000, lostGraceMs = 900_000) { done++ }
        watch.watch(1, a)
        watch.onState(PlaybackState.UNKNOWN)
        advanceTimeBy(600_000); runCurrent()
        assertEquals("still there after ten minutes", 0, server.stops)
        // It answers again, and has stopped: from now on the usual minute.
        watch.onState(PlaybackState.STOPPED)
        advanceTimeBy(59_000); runCurrent()
        assertEquals(0, server.stops)
        watch.onState(PlaybackState.UNKNOWN) // lost once more: that doesn't give it more time
        advanceTimeBy(2_000); runCurrent()
        assertEquals(1, server.stops)
        assertEquals(1, done)
    }

    @Test fun aNewCastGenerationRestartsTheTimerButTheSameOneDoesNot() = runTest {
        val server = FakeServer(); val shares = PhoneShares(server)
        shared(server, shares, a, uriA)
        val w = Watch(this, shares)
        w.watch.watch(1, a)
        w.watch.onState(PlaybackState.STOPPED)
        advanceTimeBy(50_000)
        assertFalse(w.watch.watch(1, a))
        shared(server, shares, b, uriB)
        assertTrue(w.watch.watch(2, b))
        assertEquals(b, w.watch.watchedUrl)
        advanceTimeBy(20_000); runCurrent()
        assertEquals(0, server.stops) // the old timer is gone; the new cast has not idled
    }

    /** DL-31: the old timer fires while the next cast is creating its share. */
    @Test fun theOldTimerNeverEndsTheShareOfTheNextCast() = runTest {
        val server = FakeServer(); val shares = PhoneShares(server)
        shared(server, shares, a, uriA)
        val w = Watch(this, shares)
        w.watch.watch(1, a)
        w.watch.onState(PlaybackState.STOPPED)
        advanceTimeBy(55_000)
        val next = shares.beginCast()          // user casts another file
        advanceTimeBy(3_000)
        shared(server, shares, b, uriB)        // engine replaced A with B, before the service restart
        advanceTimeBy(5_000); runCurrent()     // old timer fired at 60 s: waits for the cast
        assertEquals(0, server.stops)
        assertEquals(0, w.done)
        w.watch.watch(2, b)                    // LocalCastService.start for the new cast
        shares.endCast(next)
        advanceTimeBy(30_000); runCurrent()
        assertEquals(0, server.stops)
        assertTrue(shares.isLive(b))
    }

    @Test fun retriesWhileACastIsInFlightThenEndsTheStillCurrentShare() = runTest {
        val server = FakeServer(); val shares = PhoneShares(server)
        shared(server, shares, a, uriA)
        val w = Watch(this, shares)
        w.watch.watch(1, a)
        w.watch.onState(PlaybackState.STOPPED)
        val other = shares.beginCast()           // e.g. a link the Chromecast then refuses
        advanceTimeBy(65_000); runCurrent()
        assertEquals(0, server.stops)            // deferred, retrying every 2 s
        assertEquals(0, w.done)
        assertTrue(shares.endCast(other))        // the deferred revoke ends A
        assertEquals(1, server.stops)
        advanceTimeBy(2_001); runCurrent()
        assertEquals(1, w.done)                  // the watch sees A gone and finishes
        assertEquals(1, server.stops)
    }

    @Test fun finishesWithoutRevokingWhenTheShareIsAlreadyGone() = runTest {
        val server = FakeServer(); val shares = PhoneShares(server)
        shared(server, shares, a, uriA)
        val w = Watch(this, shares)
        w.watch.watch(1, a)
        w.watch.onState(PlaybackState.STOPPED)
        shares.stopAll() // the user stopped casting
        advanceTimeBy(61_000); runCurrent()
        assertEquals(1, server.stops)
        assertEquals(1, w.done)
    }
}
