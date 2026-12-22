package com.zinccast.app

import com.google.android.gms.cast.MediaStatus
import com.zinccast.app.cast.ChromecastMedia
import com.zinccast.app.cast.PendingCast
import com.zinccast.app.cast.PendingCasts
import com.zinccast.app.cast.PhotoCastRun
import com.zinccast.app.core.queue.QueueItem
import com.zinccast.app.core.queue.QueueKind
import com.zinccast.app.media.LatestStart
import com.zinccast.core.PlaybackState
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** What MainActivity used to decide inline while casting: DL-26, DL-32, DL-38. */
@OptIn(ExperimentalCoroutinesApi::class)
class CastWiringTest {
    private val photo = QueueItem(7, QueueKind.PHOTOS, "content://photo/7", "Photo", "image/jpeg", 0, 7)
    private val film = PendingCast.Media("https://one.example/a.mp4", "A film", 5_000, audio = false)

    // ------------------------------------------------------------------ asked before a TV was chosen

    @Test fun theChosenTvGetsTheAskOnce() {
        val p = PendingCasts()
        p.ask(film)
        assertEquals("the picker shows it without using it up", film, p.current)
        assertEquals(film, p.take())
        assertNull("a later connect casts nothing", p.take())
    }

    @Test fun closingThePickerDropsTheAsk() {
        val p = PendingCasts()
        p.ask(PendingCast.Photo(photo))
        p.clear()
        assertNull(p.take())
    }

    @Test fun theNewestAskReplacesOneOfAnyKind() {
        val asks = listOf(film, PendingCast.Photo(photo), PendingCast.Slideshow(7), film.copy(audio = true, onPhone = { }))
        for (old in asks) for (new in asks) {
            val p = PendingCasts()
            p.ask(old); p.ask(new)
            assertEquals(new, p.take())
            assertNull(p.take())
        }
    }

    // ------------------------------------------------------------------ one photo on its way to the TV

    @Test fun givingUpStopsTheCastItStarted() = runTest {
        val run = PhotoCastRun()
        val result = CompletableDeferred<Boolean>()
        val cast = launch { awaitCancellation() }
        run.started(result, cast)
        val stopped = mutableListOf<Job>()
        val caller = launch { run.await(result) { stopped += it } }
        runCurrent()
        caller.cancel()
        runCurrent()
        assertTrue(cast.isCancelled)
        assertEquals(listOf<Job>(cast), stopped)
    }

    @Test fun givingUpLeavesANewerCastAlone() = runTest {
        val run = PhotoCastRun()
        val first = CompletableDeferred<Boolean>()
        val old = launch { awaitCancellation() }
        run.started(first, old)
        val caller = launch { run.await(first) { throw AssertionError("not this call's cast") } }
        runCurrent()
        val second = CompletableDeferred<Boolean>()
        val newer = launch { awaitCancellation() }
        run.started(second, newer)
        val newCaller = async { run.await(second) { } }
        runCurrent()
        caller.cancel()
        runCurrent()
        assertFalse(newer.isCancelled)
        second.complete(true)
        assertTrue(newCaller.await())
        newer.cancel(); old.cancel()
    }

    @Test fun aFinishedPhotoIsNeverStoppedAfterwards() = runTest {
        val run = PhotoCastRun()
        for (ok in listOf(true, false)) {
            val result = CompletableDeferred<Boolean>()
            val cast = launch { awaitCancellation() }
            run.started(result, cast)
            result.complete(ok)
            assertEquals(ok, run.await(result) { throw AssertionError("nothing to stop") })
            assertTrue(cast.isActive)
            cast.cancel()
        }
    }

    // ------------------------------------------------------------------ a phone file served to a Chromecast

    private fun served(
        player: Int?, idle: Int = MediaStatus.IDLE_REASON_NONE, playing: String? = "http://phone/a", reconnecting: Boolean = false,
    ) = ChromecastMedia.servedState("http://phone/a", reconnecting, player, idle, playing)

    @Test fun servedFileFollowsTheReceiver() {
        assertEquals(PlaybackState.PLAYING, served(MediaStatus.PLAYER_STATE_PLAYING))
        assertEquals(PlaybackState.PAUSED, served(MediaStatus.PLAYER_STATE_PAUSED))
        assertEquals(PlaybackState.LOADING, served(MediaStatus.PLAYER_STATE_BUFFERING))
        assertEquals(PlaybackState.STOPPED, served(MediaStatus.PLAYER_STATE_IDLE, MediaStatus.IDLE_REASON_FINISHED))
        assertEquals(PlaybackState.STOPPED, served(MediaStatus.PLAYER_STATE_IDLE, MediaStatus.IDLE_REASON_ERROR))
    }

    @Test fun anotherVideoOnTheReceiverEndsTheShare() {
        assertEquals(PlaybackState.STOPPED, served(MediaStatus.PLAYER_STATE_PLAYING, playing = "https://else.example/b"))
        assertEquals(PlaybackState.STOPPED, served(MediaStatus.PLAYER_STATE_PLAYING, playing = null))
    }

    @Test fun noVerdictWhileReconnectingAndUnknownWithoutASession() {
        assertNull(served(null, reconnecting = true))
        assertNull(served(MediaStatus.PLAYER_STATE_PLAYING, playing = "https://else.example/b", reconnecting = true))
        assertEquals(PlaybackState.UNKNOWN, served(null))
    }

    // ------------------------------------------------------------------ stopping the share's service

    @Test fun stoppingNamesTheLatestStart() {
        val calls = mutableListOf<String>()
        val s = LatestStart({ calls += "always" }, { calls += "latest $it" })
        s.stop()
        s.onStart(1); s.onStart(2)
        s.stop()
        assertEquals(listOf("always", "latest 2"), calls)
    }
}
