package com.zinccast.app

import com.zinccast.app.cast.Capability
import com.zinccast.app.cast.ChromecastManager.SessionState
import com.zinccast.app.cast.ReceiverReading
import com.zinccast.app.cast.RemoteControl
import com.zinccast.app.cast.RemoteSession
import com.zinccast.app.cast.RemoteSession.Command
import com.zinccast.app.cast.RemoteSessionState
import com.zinccast.app.cast.Standby
import com.zinccast.app.cast.TargetEpoch
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The Chromecast remote's rules, with a fake receiver and clock. A real Chromecast is not involved. */
class RemoteSessionTest {
    private var clock = 1_000L
    private val sent = ArrayList<RemoteSession.Ticket>()
    private var refreshes = 0
    private var sendWorks = true
    private val published = ArrayList<RemoteSessionState>()
    private val remote = RemoteSession(
        object : RemoteSession.Port {
            override fun send(ticket: RemoteSession.Ticket): Boolean { if (sendWorks) sent += ticket; return sendWorks }
            override fun refresh() { refreshes++ }
            override fun schedule(delayMs: Long) = Unit
        },
        { clock },
        { published += it },
    )
    private val commands get() = sent.map { it.command }
    private val a = Any()
    private val b = Any()
    private val at30 = ReceiverReading(volumePercent = 30, muted = false, volumeControl = Capability.AVAILABLE, muteControl = Capability.AVAILABLE)

    private fun timeOut() { clock += RemoteSession.TIMEOUT_MS; remote.onDeadline() }

    @Test fun nothingIsClaimedBeforeTheReceiverSaysIt() {
        assertEquals(RemoteSessionState(), remote.state)
        assertFalse(remote.submit(Command.Volume(50)))
        remote.connecting("Living room")
        assertEquals(SessionState.CONNECTING, remote.state.connection)
        assertFalse(remote.submit(Command.Play))
        remote.attach(a, "Living room", ReceiverReading())
        with(remote.state) {
            assertEquals(SessionState.CONNECTED, connection)
            assertNull(volumePercent); assertNull(muted)
            assertEquals(Standby.UNKNOWN, standby)
            assertEquals(Capability.UNKNOWN, volumeControl)
            assertFalse(showsVolume); assertFalse(showsMute)
        }
        assertTrue(sent.isEmpty())
    }

    @Test fun attachingAsksForStatusAndReattachingKeepsTheSession() {
        remote.attach(a, "TV", at30)
        val key = remote.state.key
        assertEquals(1, refreshes)
        remote.suspended()
        assertEquals(SessionState.SUSPENDED, remote.state.connection)
        assertFalse(remote.submit(Command.Pause))
        remote.attach(a, "TV", at30)
        assertEquals(key, remote.state.key)
        assertEquals(2, refreshes)
        remote.attach(b, "Other", at30)
        assertNotEquals(key, remote.state.key)
        remote.detach()
        assertEquals(RemoteSessionState(), remote.state)
    }

    @Test fun sameReportTwiceIsPublishedOnce() {
        remote.attach(a, "TV", at30)
        val n = published.size
        remote.onReading(a, at30); remote.onReading(a, at30)
        assertEquals(n, published.size)
    }

    @Test fun volumeMuteAndStandbyFollowTheReceiver() {
        remote.attach(a, "TV", at30)
        remote.onReading(a, at30.copy(volumePercent = 55, muted = true))
        assertEquals(55, remote.state.volumePercent); assertEquals(true, remote.state.muted)
        assertEquals(Standby.UNKNOWN, remote.state.standby)
        remote.onReading(a, at30.copy(standby = Standby.STANDBY))
        assertEquals(Standby.STANDBY, remote.state.standby)
        assertEquals(30, remote.state.volumePercent)
        remote.onReading(b, at30.copy(volumePercent = 99))
        assertEquals("a session left behind changes nothing", 30, remote.state.volumePercent)
    }

    @Test fun unavailableControlsAreHiddenAndRefused() {
        remote.attach(a, "TV", at30.copy(volumeControl = Capability.UNAVAILABLE, muteControl = Capability.UNAVAILABLE, seekControl = Capability.UNAVAILABLE))
        assertFalse(remote.state.showsVolume); assertFalse(remote.state.showsMute)
        assertFalse(remote.submit(Command.Volume(10)))
        assertFalse(remote.submit(Command.Mute(true)))
        assertFalse(remote.submit(Command.Seek(5)))
        assertTrue(remote.submit(Command.Pause))
        assertEquals(listOf<Command>(Command.Pause), commands)
        // The receiver can change its mind.
        remote.onReading(a, at30)
        assertTrue(remote.state.showsVolume)
        assertTrue(remote.submit(Command.Volume(10)))
    }

    @Test fun echoesOfOlderVolumesDoNotMoveTheSlider() {
        remote.attach(a, "TV", at30)
        remote.submit(Command.Volume(80))
        assertEquals(80, remote.state.volumePercent)
        assertEquals(setOf(RemoteControl.VOLUME), remote.state.pending)
        remote.onReading(a, at30.copy(volumePercent = 45))
        assertEquals(80, remote.state.volumePercent)
        remote.onReading(a, at30.copy(volumePercent = 79)) // receivers round
        assertTrue(remote.state.pending.isEmpty())
        assertEquals(79, remote.state.volumePercent)
        assertNull(remote.state.failed)
    }

    @Test fun rapidInputSendsOneAtATimeAndOnlyTheNewestNext() {
        remote.attach(a, "TV", at30)
        for (v in 31..60) remote.submit(Command.Volume(v))
        assertEquals(listOf<Command>(Command.Volume(31)), commands)
        assertEquals(60, remote.state.volumePercent)
        remote.onReading(a, at30.copy(volumePercent = 31))
        assertEquals(listOf<Command>(Command.Volume(31), Command.Volume(60)), commands)
        assertEquals("still what the person asked for", 60, remote.state.volumePercent)
        remote.onReading(a, at30.copy(volumePercent = 60))
        assertEquals(2, sent.size)
        assertTrue(remote.state.pending.isEmpty())
    }

    @Test fun controlsDoNotBlockEachOther() {
        remote.attach(a, "TV", at30)
        remote.submit(Command.Volume(50)); remote.submit(Command.Mute(true)); remote.submit(Command.Pause); remote.submit(Command.Seek(9_000))
        assertEquals(4, sent.size)
        assertEquals(setOf(RemoteControl.VOLUME, RemoteControl.MUTE, RemoteControl.PLAY_PAUSE, RemoteControl.SEEK), remote.state.pending)
        remote.onResult(sent[2], ok = true)
        assertEquals(setOf(RemoteControl.VOLUME, RemoteControl.MUTE, RemoteControl.SEEK), remote.state.pending)
    }

    @Test fun refusedCommandClearsAndIsNamedUntilTheNextTry() {
        remote.attach(a, "TV", at30)
        remote.submit(Command.Pause)
        remote.onResult(sent[0], ok = false)
        assertTrue(remote.state.pending.isEmpty())
        assertEquals(RemoteControl.PLAY_PAUSE, remote.state.failed)
        remote.submit(Command.Pause)
        assertNull(remote.state.failed)
        assertEquals(2, sent.size)
    }

    @Test fun unansweredVolumeGoesBackToTheRealValue() {
        remote.attach(a, "TV", at30)
        remote.submit(Command.Volume(80))
        clock += RemoteSession.TIMEOUT_MS - 1; remote.onDeadline()
        assertEquals(80, remote.state.volumePercent)
        clock += 1; remote.onDeadline()
        assertEquals(30, remote.state.volumePercent)
        assertTrue(remote.state.pending.isEmpty())
        assertEquals(RemoteControl.VOLUME, remote.state.failed)
        assertEquals("asks what is true now", 2, refreshes)
    }

    @Test fun timeoutLetsTheWaitingCommandThrough() {
        remote.attach(a, "TV", at30)
        remote.submit(Command.Seek(1_000)); remote.submit(Command.Seek(2_000))
        timeOut()
        assertEquals(listOf<Command>(Command.Seek(1_000), Command.Seek(2_000)), commands)
        assertNull("a newer command is on its way", remote.state.failed)
        remote.onResult(sent[0], ok = false) // the late answer to the first
        assertEquals(setOf(RemoteControl.SEEK), remote.state.pending)
        remote.onResult(sent[1], ok = true)
        assertTrue(remote.state.pending.isEmpty())
    }

    @Test fun commandThatCannotBeSentFailsAtOnce() {
        remote.attach(a, "TV", at30)
        sendWorks = false
        remote.submit(Command.Mute(true))
        assertTrue(remote.state.pending.isEmpty())
        assertEquals(false, remote.state.muted)
        assertEquals(RemoteControl.MUTE, remote.state.failed)
    }

    @Test fun replacedSessionNeverGetsOrAnswersOldCommands() {
        remote.attach(a, "Old", at30)
        remote.submit(Command.Volume(90)); remote.submit(Command.Volume(95)); remote.submit(Command.Pause)
        val old = sent.toList()
        remote.attach(b, "New", at30.copy(volumePercent = 10))
        assertTrue(remote.state.pending.isEmpty())
        assertEquals(10, remote.state.volumePercent)
        remote.submit(Command.Play)
        for (t in old) remote.onResult(t, ok = false)
        remote.onReading(a, at30.copy(volumePercent = 90))
        assertEquals(setOf(RemoteControl.PLAY_PAUSE), remote.state.pending)
        assertNull(remote.state.failed)
        assertEquals("nothing left over from the old session was sent", old.size + 1, sent.size)
        assertEquals(remote.state.key, sent.last().key)
        assertNotEquals(old[0].key, sent.last().key)
    }

    @Test fun endingWithCommandsOnTheirWayLeavesNoSpinner() {
        remote.attach(a, "TV", at30)
        remote.submit(Command.Pause); remote.submit(Command.Volume(1))
        remote.detach()
        timeOut()
        assertEquals(RemoteSessionState(), remote.state)
        remote.attach(a, "TV", at30)
        remote.submit(Command.Pause)
        remote.suspended()
        assertTrue(remote.state.pending.isEmpty())
    }

    @Test fun stopDropsWhatWasWaiting() {
        remote.attach(a, "TV", at30)
        remote.submit(Command.Seek(1)); remote.submit(Command.Seek(2)); remote.submit(Command.Stop)
        remote.onResult(sent[0], ok = true)
        assertEquals(listOf<Command>(Command.Seek(1), Command.Stop), commands)
    }

    @Test fun buttonsOfAnOlderNotificationAreRefused() {
        val targets = TargetEpoch()
        assertFalse(targets.accepts(0))
        val first = targets.of("cast 1 living-room")
        assertEquals(first, targets.of("cast 1 living-room"))
        assertTrue(targets.accepts(first))
        val second = targets.of("dlna uuid")
        assertFalse(targets.accepts(first)); assertTrue(targets.accepts(second))
        // Back on the first TV: a new session, so the oldest notification stays dead.
        val third = targets.of("cast 2 living-room")
        assertFalse(targets.accepts(first)); assertTrue(targets.accepts(third))
        targets.of(null)
        assertFalse(targets.accepts(third)); assertFalse(targets.accepts(-1))
    }
}
