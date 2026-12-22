package com.zinccast.app

import com.zinccast.app.cast.Capability
import com.zinccast.app.cast.DlnaRemote
import com.zinccast.app.cast.RemoteControl
import com.zinccast.app.cast.RemoteSession
import com.zinccast.app.cast.RemoteSessionState
import com.zinccast.core.RendererVolume
import com.zinccast.core.ZincException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Volume and mute of a DLNA TV in the remote, with a fake TV and clock. No real TV is involved. */
@OptIn(ExperimentalCoroutinesApi::class)
class DlnaRemoteTest {
    private class FakeTv : DlnaRemote.Tv {
        var target = true
        var volume: Int? = 20
        var muted: Boolean? = false
        var muteError: ZincException? = null
        var volumeError: ZincException? = null
        /** A command waits for this when set. */
        var hold: CompletableDeferred<Unit>? = null
        val calls = ArrayList<String>()
        var subscriptions = 0
        var stopped = 0
        val reports = Channel<RendererVolume?>(Channel.UNLIMITED)

        override fun isTarget() = target
        override suspend fun volume() = volume ?: throw ZincException.InvalidState("no volume")
        override suspend fun muted() = muteError?.let { throw it } ?: muted ?: throw ZincException.InvalidState("no mute")
        override suspend fun setVolume(percent: Int) {
            calls += "volume $percent"; hold?.await(); volumeError?.let { throw it }; volume = percent
        }
        override suspend fun setMuted(on: Boolean) {
            calls += "mute $on"; hold?.await()
            muteError?.let { throw it }
            if (muted == null) throw ZincException.InvalidState("no mute")
            muted = on
        }
        override fun changes() = object : DlnaRemote.Changes {
            init { subscriptions++ }
            override suspend fun next() = reports.receive()
            override fun stop() { stopped++ }
        }
    }

    private val tv = FakeTv()
    private val shown = ArrayList<RemoteSessionState>()
    private val failures = ArrayList<Pair<RemoteControl, ZincException?>>()
    private fun TestScope.remote() = DlnaRemote(this, tv, { currentTime }, { shown += it }, { c, e -> failures += c to e })

    @Test fun showsNothingBeforeTheTvAnswersThenWhatItSays() = runTest {
        val r = remote()
        r.open("TV")
        assertFalse(r.state.showsVolume); assertFalse(r.state.showsMute)
        runCurrent()
        assertEquals(20, r.state.volumePercent); assertEquals(false, r.state.muted)
        assertTrue(r.state.showsVolume); assertTrue(r.state.showsMute)
        assertEquals(r.state, shown.last())
        r.close()
    }

    @Test fun followsTheTvsOwnRemoteControl() = runTest {
        val r = remote()
        r.open("TV"); runCurrent()
        tv.reports.send(RendererVolume(35u, true)); runCurrent()
        assertEquals(35, r.state.volumePercent); assertEquals(true, r.state.muted)
        tv.reports.send(RendererVolume(null, false)); runCurrent()
        assertEquals("a report without a volume keeps the last one", 35, r.state.volumePercent)
        assertEquals(false, r.state.muted)
        r.close()
    }

    @Test fun aTvWithoutMuteControlHasNoMuteButtonAndNoError() = runTest {
        tv.muted = null
        val r = remote()
        r.open("TV"); runCurrent()
        assertTrue(r.state.showsVolume); assertFalse(r.state.showsMute)
        assertEquals(Capability.UNAVAILABLE, r.state.muteControl)
        assertFalse(r.setMuted(true))
        assertTrue(tv.calls.isEmpty()); assertTrue(failures.isEmpty())
        r.close()
    }

    @Test fun aTvThatOnlyRefusesMuteWhenAskedLosesTheButtonWithoutAnError() = runTest {
        for (refusal in listOf(ZincException.InvalidState("no mute"), ZincException.SoapFault("SetMute", 401u, "Invalid Action"))) {
            tv.muteError = null
            val r = remote()
            r.open("TV"); runCurrent()
            assertTrue(r.state.showsMute)
            tv.muteError = refusal
            assertTrue(r.setMuted(true)); runCurrent()
            assertFalse(r.state.showsMute); assertTrue(r.state.showsVolume)
            assertTrue(r.state.pending.isEmpty()); assertTrue(failures.isEmpty())
            r.close()
        }
    }

    @Test fun anUnknownMuteStateAppearsWithTheFirstReportThatHasIt() = runTest {
        tv.muteError = ZincException.Timeout("SetVolume", 3_000uL)
        val r = remote()
        r.open("TV"); runCurrent()
        assertFalse(r.state.showsMute)
        tv.reports.send(RendererVolume(20u, true)); runCurrent()
        assertTrue(r.state.showsMute); assertEquals(true, r.state.muted)
        r.close()
    }

    @Test fun aDragSendsOnlyTheNewestVolumeAndShowsItAtOnce() = runTest {
        val r = remote()
        r.open("TV"); runCurrent()
        tv.hold = CompletableDeferred()
        r.setVolume(30); r.setVolume(40); r.setVolume(50); runCurrent()
        assertEquals(listOf("volume 30"), tv.calls)
        assertEquals(50, r.state.volumePercent)
        tv.reports.send(RendererVolume(20u, false)); runCurrent()
        assertEquals("an old report doesn't pull the slider back", 50, r.state.volumePercent)
        tv.hold!!.complete(Unit); runCurrent()
        assertEquals(listOf("volume 30", "volume 50"), tv.calls)
        assertEquals(50, r.state.volumePercent); assertTrue(r.state.pending.isEmpty())
        r.close()
    }

    @Test fun mutingAndUnmutingEndsWithWhatTheTvDid() = runTest {
        val r = remote()
        r.open("TV"); runCurrent()
        r.setMuted(true); runCurrent()
        assertEquals(true, r.state.muted); assertEquals(true, tv.muted)
        r.setMuted(false); runCurrent()
        assertEquals(false, r.state.muted); assertEquals(false, tv.muted)
        r.close()
    }

    @Test fun aRefusedVolumeGoesBackAndIsReportedOnce() = runTest {
        val r = remote()
        r.open("TV"); runCurrent()
        val error = ZincException.Timeout("SetVolume", 3_000uL)
        tv.volumeError = error
        r.setVolume(90); runCurrent()
        assertEquals(20, r.state.volumePercent)
        assertEquals(listOf<Pair<RemoteControl, ZincException?>>(RemoteControl.VOLUME to error), failures)
        tv.reports.send(RendererVolume(20u, true)); runCurrent()
        assertEquals("no second message for the same failure", 1, failures.size)
        r.setVolume(80); runCurrent()
        assertEquals("a new try that fails is reported again", 2, failures.size)
        r.close()
    }

    @Test fun aSilentTvIsGivenUpAfterTheTimeout() = runTest {
        val r = remote()
        r.open("TV"); runCurrent()
        tv.hold = CompletableDeferred()
        r.setMuted(true); runCurrent()
        assertEquals(setOf(RemoteControl.MUTE), r.state.pending)
        advanceTimeBy(RemoteSession.TIMEOUT_MS + 1)
        assertTrue(r.state.pending.isEmpty()); assertEquals(false, r.state.muted)
        assertEquals(listOf<Pair<RemoteControl, ZincException?>>(RemoteControl.MUTE to null), failures)
        r.close()
    }

    @Test fun closingEndsTheSubscriptionAndEverythingWaiting() = runTest {
        val r = remote()
        r.open("TV"); runCurrent()
        tv.hold = CompletableDeferred()
        r.setVolume(60); runCurrent()
        val before = shown.size
        r.close(); runCurrent()
        assertEquals(1, tv.subscriptions); assertEquals(1, tv.stopped)
        tv.reports.trySend(RendererVolume(99u, true))
        advanceTimeBy(60_000)
        assertEquals("a closed remote shows nothing more", before, shown.size)
        assertTrue(failures.isEmpty())
        assertFalse(r.setVolume(10))
        r.close()
        assertEquals(1, tv.stopped)
    }

    @Test fun engineShutdownEndsTheSubscription() = runTest {
        val r = remote()
        r.open("TV"); runCurrent()
        tv.reports.send(null); runCurrent()
        assertEquals(1, tv.stopped)
        r.close(); runCurrent()
        assertEquals(1, tv.stopped)
    }

    @Test fun nothingIsSentOnceAnotherTvIsTheTarget() = runTest {
        val r = remote()
        r.open("TV"); runCurrent()
        tv.target = false
        r.setVolume(70); runCurrent()
        assertTrue(tv.calls.isEmpty())
        assertEquals(20, r.state.volumePercent)
        assertNull(failures.single().second)
        r.close()
    }
}
