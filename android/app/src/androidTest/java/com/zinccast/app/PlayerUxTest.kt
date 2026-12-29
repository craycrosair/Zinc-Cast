package com.zinccast.app

import android.content.Context
import android.content.Intent
import android.os.SystemClock
import android.view.InputDevice
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup
import android.widget.ProgressBar
import android.widget.TextView
import androidx.lifecycle.Lifecycle
import androidx.media3.common.C
import androidx.media3.common.ForwardingPlayer
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.FileDataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.ProgressiveMediaSource
import androidx.media3.ui.PlayerView
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.zinccast.app.player.PlayerActivity
import com.zinccast.app.player.PlayerSettings
import com.zinccast.app.ui.screens.HomeScreen
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.io.InterruptedIOException
import java.io.OutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * Double-tap seeking and the buffering ring on the real [PlayerActivity], with real touches and the
 * real Media3 engine. The media is a silent ten-minute WAV made here; the stalled source is the same
 * file behind a gate, so nothing depends on the network.
 */
@RunWith(AndroidJUnit4::class)
class PlayerUxTest {
    private val instr = InstrumentationRegistry.getInstrumentation()
    private val ctx: Context = instr.targetContext
    private val settings = PlayerSettings(ctx)
    private val wav = File(ctx.cacheDir, "silence.wav")
    private lateinit var scenario: ActivityScenario<PlayerActivity>

    @Before fun setUp() {
        settings.doubleTapSeekSeconds = 10
        settings.backgroundAudio = false
        // Each test begins as if the video had never been watched, so nothing asks where to begin.
        com.zinccast.app.player.PlaybackMemory.shared(ctx).apply { load(); clear() }
        if (wav.length() != 44L + LENGTH_S * RATE) wav.outputStream().use { writeWav(it) }
    }

    @After fun tearDown() {
        if (::scenario.isInitialized) runCatching { scenario.close() }
        settings.doubleTapSeekSeconds = 10
        settings.backgroundAudio = false
    }

    // ------------------------------------------------------------------ double-tap seeking

    @Test fun rightSkipsForwardAndLeftSkipsBackTenSecondsByDefault() {
        play(wav.toURI().toString(), 100_000)
        hideControls()
        assertJump(+10_000, "+10s") { doubleTap(RIGHT) }
        settle()
        assertJump(-10_000, "\u221210s") { doubleTap(LEFT) }
        assertTrue("still playing", on { player(it).playWhenReady })
    }

    /**
     * The same through Android's input system. Only a try in which the emulator itself delivered the
     * second touch in time counts; the ones before it say nothing about the app.
     */
    @Test fun aDoubleTapThroughAndroidItself() {
        play(wav.toURI().toString(), 100_000, playing = false)
        val gaps = ArrayList<Long>(); val held = ArrayList<Long>()
        repeat(40) {
            hideControls(); settle()
            val from = on { player(it).currentPosition }
            val (x, y) = on { place(it, RIGHT) }
            val first = touch(x, y) // Android's own waiting leaves more than enough time between the two
            val second = touch(x, y)
            gaps += second.downDone - first.upSent
            held += listOf(first, second).maxOf { it.upSent - it.down }
            // The longest gap a double-tap may have, and the longest a finger may rest and still tap.
            if (gaps.last() < 300 && held.last() < ViewConfiguration.getLongPressTimeout()) {
                // Kept in the log: how slow the emulator was before it was fast enough.
                instr.addResults(android.os.Bundle().apply { putString("gaps between two touches, ms", "$gaps, held $held") })
                waitFor("feedback +10s after ${gaps.last()} ms, held ${held.last()} ms") { on { "+10s" in texts(it) } }
                assertEquals(from + 10_000, on { player(it).currentPosition })
                assertFalse("controls stay hidden", on { controlsShown(it) })
                assertFalse("still paused", on { player(it).playWhenReady })
                return
            }
            settle()
        }
        throw AssertionError("the emulator never delivered two touches in time: $gaps ms, held $held ms")
    }

    @Test fun everyIntervalAppliesAtOnceInBothDirections() {
        play(wav.toURI().toString(), 200_000)
        hideControls()
        for (s in listOf(5, 15, 30, 60, 10)) {
            settings.doubleTapSeekSeconds = s
            assertJump(s * 1_000L, "+${s}s") { doubleTap(RIGHT) }
            settle()
            assertJump(-s * 1_000L, "\u2212${s}s") { doubleTap(LEFT) }
            settle()
        }
    }

    @Test fun repeatedTapsAddUp() {
        play(wav.toURI().toString(), 100_000)
        hideControls()
        assertJump(+30_000, "+30s") { taps(RIGHT, 4) }
        settle()
        assertJump(-20_000, "\u221220s") { taps(LEFT, 3) }
    }

    @Test fun stopsAtTheBeginningAndTheEnd() {
        play(wav.toURI().toString(), 3_000, playing = false)
        hideControls()
        doubleTap(LEFT)
        waitFor("the beginning") { on { player(it).currentPosition } == 0L }
        settle()
        on { player(it).seekTo(LENGTH_S * 1_000L - 4_000) }
        settle()
        doubleTap(RIGHT)
        waitFor("the end") { on { player(it).let { p -> p.currentPosition in p.duration - 50..p.duration } } }
    }

    @Test fun doubleTapKeepsControlsAndPlayStateAsTheyWere() {
        play(wav.toURI().toString(), 100_000)
        for (playing in listOf(true, false)) for (shown in listOf(false, true)) {
            on { player(it).playWhenReady = playing }
            for (side in listOf(RIGHT, LEFT)) {
                // Again for each side: shown controls hide by themselves after 3.5 s of play.
                if (shown) showControls() else hideControls()
                settle()
                val seen = watch(1_200, { doubleTap(side) }) { controlsShown(it) to player(it).playWhenReady }
                assertEquals("playing=$playing shown=$shown side=$side", setOf(shown to playing), seen)
            }
        }
    }

    @Test fun singleTapShowsAndHidesTheControls() {
        play(wav.toURI().toString(), 100_000, playing = false)
        hideControls()
        val at = on { player(it).currentPosition }
        for (side in listOf(RIGHT, LEFT)) {
            tap(side)
            waitFor("controls after a tap") { on { controlsShown(it) } }
            settle()
            tap(side)
            waitFor("controls gone after a tap") { !on { controlsShown(it) } }
            settle()
        }
        assertEquals("a single tap never seeks", at, on { player(it).currentPosition })
        assertFalse(on { player(it).playWhenReady })
    }

    /** Held: twice as fast, and the speed from before when the finger lifts. It is neither a tap nor a pause. */
    @Test fun holdingAFingerPlaysTwiceAsFastUntilItLifts() {
        play(wav.toURI().toString(), 100_000)
        hideControls()
        fun send(action: Int, down: Long) = on { a ->
            val (x, y) = place(a, RIGHT)
            val e = MotionEvent.obtain(down, SystemClock.uptimeMillis(), action, x, y, 0)
            e.source = InputDevice.SOURCE_TOUCHSCREEN
            a.dispatchTouchEvent(e)
            e.recycle()
        }
        val down = SystemClock.uptimeMillis()
        send(MotionEvent.ACTION_DOWN, down)
        waitFor("twice the speed") { on { player(it).playbackParameters.speed } == 2f }
        val at = on { player(it).currentPosition }; val t = SystemClock.elapsedRealtime()
        Thread.sleep(2_000)
        val moved = on { player(it).currentPosition } - at; val took = SystemClock.elapsedRealtime() - t
        send(MotionEvent.ACTION_UP, down)
        assertEquals("back to normal at once", 1f, on { player(it).playbackParameters.speed })
        assertTrue("$moved ms of film in $took ms", moved > took * 1.6)
        settle()
        assertFalse("no tap", on { controlsShown(it) })
        assertTrue(on { player(it).playWhenReady })
        doubleTap(RIGHT) // and taps work as before
        waitFor("a skip") { on { "+10s" in texts(it) } }
    }

    @Test fun playPauseButtonStillWorksWithAQuickSecondTap() {
        play(wav.toURI().toString(), 100_000)
        showControls()
        tapView(androidx.media3.ui.R.id.exo_play_pause)
        waitFor("paused") { !on { player(it).playWhenReady } }
        tapView(androidx.media3.ui.R.id.exo_play_pause)
        waitFor("playing") { on { player(it).playWhenReady } }
    }

    /** Upright they stand over the time bar, on a phone on its side in the row of the time; nothing overlaps. */
    @Test fun theNamedButtonsHaveRoomBothWaysRound() {
        play(wav.toURI().toString(), 100_000)
        for (landscape in listOf(true, false)) {
            on { it.requestedOrientation = if (landscape) android.content.pm.ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE else android.content.pm.ActivityInfo.SCREEN_ORIENTATION_PORTRAIT }
            waitFor("the turn") { on { a -> playerView(a).let { (it.width > it.height) == landscape && !it.isLayoutRequested } } }
            showControls()
            Thread.sleep(500)
            on { a ->
                playerView(a).showController()
                fun box(v: View) = IntArray(2).let { at -> v.getLocationInWindow(at); android.graphics.Rect(at[0], at[1], at[0] + v.width, at[1] + v.height) }
                val named = listOf("Subtitles", "More options").associateWith { box(byLabel(a.window.decorView, it)) }
                val media = mapOf("time" to androidx.media3.ui.R.id.exo_time, "full screen" to androidx.media3.ui.R.id.exo_fullscreen, "play" to androidx.media3.ui.R.id.exo_play_pause)
                    .mapValues { box(playerView(a).findViewById(it.value)) }
                val bar = box(playerView(a).findViewById(androidx.media3.ui.R.id.exo_progress))
                for ((n, b) in named) {
                    assertTrue("$n is big enough: $b", b.height() >= 47 * a.resources.displayMetrics.density && b.width() >= 47 * a.resources.displayMetrics.density)
                    for ((m, o) in media) assertFalse("$n $b over $m $o, landscape=$landscape", android.graphics.Rect.intersects(b, o))
                    assertEquals("$n $b and the time bar $bar, landscape=$landscape", landscape, b.centerY() > bar.centerY())
                }
            }
        }
    }

    @Test fun choosingAnIntervalInThePlayerAppliesWithoutRestarting() {
        play(wav.toURI().toString(), 100_000)
        val before = on { player(it) to player(it).currentPosition }
        on { byLabel(it.window.decorView, "More options").performClick() }
        clickInSheet("Double-tap seek interval")
        clickInSheet("30 seconds")
        assertEquals(30, settings.doubleTapSeekSeconds)
        assertTrue("same player, still going", on { player(it) === before.first && player(it).currentPosition >= before.second })
        hideControls()
        settle()
        assertJump(+30_000, "+30s") { doubleTap(RIGHT) }
        // On disk, so the next start of the app reads it.
        val saved = File(ctx.dataDir, "shared_prefs/zinc_player_settings.xml")
        waitFor("the choice on disk") { saved.exists() && saved.readText().contains("name=\"double_tap_seek_seconds\" value=\"30\"") }
    }

    @Test fun settingsScreenShowsAndChangesTheInterval() {
        settings.doubleTapSeekSeconds = 15
        (ctx.applicationContext as ZincApplication).prefs.coachmarkDone = true
        ActivityScenario.launch(MainActivity::class.java).use { main ->
            fun root(): View { var v: View? = null; main.onActivity { v = it.window.decorView }; return v!! }
            val app = ctx.applicationContext as ZincApplication
            waitFor("Home", 60_000) { app.isEngineReady && sync { all(root()).any { it is HomeScreen && it.isShown } } }
            waitFor("Settings to open") {
                sync { all(root()).firstOrNull { it.isShown && it.contentDescription == "Settings" }?.performClick() }
                Thread.sleep(300)
                sync { all(root()).firstOrNull { it is TextView && it.isShown && it.text.toString() == "More settings" }?.let { clickable(it).performClick() } }
                sync { all(root()).any { it is TextView && it.isShown && it.text.toString() == "Double-tap seek interval" } }
            }
            assertTrue(sync { all(root()).any { it is TextView && it.isShown && it.text.toString() == "15 seconds" } })
            sync { clickable(all(root()).first { it is TextView && it.isShown && it.text.toString() == "Double-tap seek interval" }).performClick() }
            clickInSheet("60 seconds")
            waitFor("the new value in Settings") { sync { all(root()).any { it is TextView && it.isShown && it.text.toString() == "60 seconds" } } }
            assertEquals(60, settings.doubleTapSeekSeconds)
        }
    }

    // ------------------------------------------------------------------ buffering ring

    @Test fun oneRingWhileTheEngineBuffersAndNoneAfter() {
        play(wav.toURI().toString(), 0)
        hideControls()
        val source = holdBack()
        waitFor("the ring") { on { rings(it).size } == 1 }
        assertEquals("the engine itself reports buffering", Player.STATE_BUFFERING, on { player(it).playbackState })
        val seen = watch(4_000, {}) { rings(it).size to loadingWords(it) }
        assertEquals("exactly one ring, steadily, and no words", setOf(1 to emptyList<String>()), seen)
        source.gate.countDown()
        waitFor("playing") { on { player(it).isPlaying } }
        // Once the engine plays, the ring is gone in the same or the next frame.
        assertEquals(setOf(0), watch(1_000, { Thread.sleep(50) }) { rings(it).size })

        // A stall in the middle: jump to a part the source holds back.
        source.gate = CountDownLatch(1)
        on { player(it).seekTo(400_000) }
        waitFor("the ring again") { on { rings(it).size } == 1 }
        source.gate.countDown()
        waitFor("playing again") { on { player(it).isPlaying } }
        waitFor("the ring to go again") { on { rings(it).isEmpty() } }
    }

    @Test fun ordinarySeekShowsNoRing() {
        play(wav.toURI().toString(), 100_000)
        hideControls()
        val seen = watch(1_500, { doubleTap(RIGHT) }) { rings(it).size }
        assertEquals(setOf(0), seen)
    }

    @Test fun pausingHidesTheRing() {
        play(wav.toURI().toString(), 0)
        val source = holdBack()
        waitFor("the ring") { on { rings(it).size } == 1 }
        on { player(it).pause() }
        waitFor("no ring while paused") { on { rings(it).isEmpty() } }
        source.gate.countDown()
    }

    @Test fun aFailureShowsItsMessageAndNoRing() {
        launch(File(ctx.cacheDir, "missing.wav").toURI().toString())
        waitFor("the error message", 30_000) { on { a -> texts(a).any { it == "Try again" } } }
        assertEquals(setOf(0), watch(800, {}) { rings(it).size })
    }

    // ------------------------------------------------------------------ background sound

    @Test fun leavingAndComingStraightBackKeepsPlaying() {
        settings.backgroundAudio = true
        play(wav.toURI().toString(), 100_000)
        repeat(5) {
            scenario.moveToState(Lifecycle.State.CREATED)
            scenario.moveToState(Lifecycle.State.RESUMED)
        }
        waitFor("playing") { on { player(it).isPlaying } }
        Thread.sleep(6_000) // past Android's five-second limit for a service that never showed itself
        assertTrue(on { player(it).isPlaying })
        assertTrue("position moved on", on { player(it).currentPosition } > 100_000)
    }

    // ------------------------------------------------------------------ driving the player

    private fun launch(url: String) {
        scenario = ActivityScenario.launch(Intent(ctx, PlayerActivity::class.java)
            .putExtra("com.zinccast.app.player.URL", url).putExtra("com.zinccast.app.player.TITLE", "Test"))
    }

    private fun play(url: String, fromMs: Long, playing: Boolean = true) {
        launch(url)
        waitFor("the media to be ready") { on { player(it).playbackState == Player.STATE_READY && player(it).duration != C.TIME_UNSET } }
        on { player(it).playWhenReady = playing; player(it).seekTo(fromMs) }
        settle()
    }

    /** Past the stacking window, with the engine ready again. */
    private fun settle() {
        Thread.sleep(900)
        waitFor("ready") { on { player(it).playbackState } != Player.STATE_BUFFERING }
    }

    private fun assertJump(deltaMs: Long, feedback: String, taps: () -> Unit) {
        val playing = on { player(it).isPlaying }
        val from = on { player(it).currentPosition }
        val t0 = SystemClock.elapsedRealtime()
        taps()
        waitFor("feedback $feedback") { on { feedback in texts(it) } }
        val moved = on { player(it).currentPosition } - from
        val elapsed = if (playing) SystemClock.elapsedRealtime() - t0 else 0L
        assertTrue("moved $moved ms for $feedback in $elapsed ms", moved - deltaMs in -300L..elapsed + 300L)
        waitFor("feedback to go") { on { a -> texts(a).none { it == feedback } } }
    }

    private fun hideControls() { on { playerView(it).hideController() }; waitFor("hidden controls") { !on { controlsShown(it) } } }
    /**
     * Shows the controls and waits until they rest. Fully visible once isn't enough: if they were just
     * about to fade out by themselves, they still are for a moment, then go and come back, and the
     * player ignores a touch on a button that can't be seen. A fade takes 250 ms.
     */
    private fun showControls() {
        on { playerView(it).showController() }
        var since = 0L
        waitFor("shown controls") {
            val now = SystemClock.elapsedRealtime()
            val visible = on { controlsShown(it) && fullyVisible(playerView(it).findViewById(androidx.media3.ui.R.id.exo_play_pause)) }
            if (!visible) since = 0L else if (since == 0L) since = now
            visible && now - since >= 400
        }
    }
    /** Shown and faded in: the player ignores a button that can't be seen yet, and so would a person. */
    private fun fullyVisible(v: View) = v.isShown && generateSequence(v) { it.parent as? View }.all { it.alpha == 1f }
    private fun controlsShown(a: PlayerActivity) = byLabel(a.window.decorView, "More options").isShown

    /** Every distinct [read] on the main thread for [ms], starting with [during]. */
    private fun <T> watch(ms: Long, during: () -> Unit, read: (PlayerActivity) -> T): Set<T> {
        val seen = LinkedHashSet<T>()
        val end = SystemClock.elapsedRealtime() + ms
        during()
        while (SystemClock.elapsedRealtime() < end) { seen += on(read); Thread.sleep(20) }
        return seen
    }

    private fun doubleTap(side: Float) = taps(side, 2)
    private fun tap(side: Float) = taps(side, 1)

    /**
     * Touches at [xPart] of the width, a little under the middle (beside the centre buttons): 40 ms
     * down, 80 ms apart. They go to the player's window at exact times. Android's own way in for
     * tests waits for animations around every touch, on a slow emulator for longer than a
     * double-tap may take; [aDoubleTapThroughAndroidItself] covers that way.
     */
    private fun taps(xPart: Float, count: Int) {
        val done = CountDownLatch(1)
        on { a ->
            val (x, y) = place(a, xPart)
            val main = android.os.Handler(android.os.Looper.getMainLooper())
            val start = SystemClock.uptimeMillis() + 30
            for (i in 0 until count) {
                val down = start + i * 120L
                for ((action, at) in listOf(MotionEvent.ACTION_DOWN to down, MotionEvent.ACTION_UP to down + 40)) {
                    main.postAtTime({
                        val e = MotionEvent.obtain(down, at, action, x, y, 0)
                        e.source = InputDevice.SOURCE_TOUCHSCREEN
                        a.dispatchTouchEvent(e)
                        e.recycle()
                        if (i == count - 1 && action == MotionEvent.ACTION_UP) done.countDown()
                    }, at)
                }
            }
        }
        assertTrue("touches delivered", done.await(20, TimeUnit.SECONDS))
    }

    private fun place(a: PlayerActivity, xPart: Float) = playerView(a).let { it.width * xPart to it.height * 0.62f }

    private fun tapView(id: Int) {
        val at = IntArray(2)
        val size = on { a -> playerView(a).findViewById<View>(id).let { it.getLocationOnScreen(at); it.width to it.height } }
        touch(at[0] + size.first / 2f, at[1] + size.second / 2f)
    }

    private class Touch(val down: Long, val downDone: Long, val upSent: Long)

    /** Sent by Android itself. */
    private fun touch(x: Float, y: Float): Touch {
        val t = SystemClock.uptimeMillis()
        send(MotionEvent.ACTION_DOWN, t, t, x, y)
        val downDone = SystemClock.uptimeMillis()
        val up = maxOf(downDone, t + 40)
        send(MotionEvent.ACTION_UP, t, up, x, y)
        return Touch(t, downDone, up)
    }

    private fun send(action: Int, down: Long, at: Long, x: Float, y: Float) {
        val e = MotionEvent.obtain(down, at, action, x, y, 0)
        e.source = InputDevice.SOURCE_TOUCHSCREEN
        assertTrue("touch sent", instr.uiAutomation.injectInputEvent(e, false))
        e.recycle()
    }

    private fun clickInSheet(label: String) {
        waitFor("'$label' in a sheet") {
            sync {
                val v = windows().flatMap(::all).firstOrNull { it.isShown && (it.contentDescription == label || (it is TextView && it.text.toString() == label)) }
                v != null && clickable(v).performClick()
            }
        }
        instr.waitForIdleSync()
        Thread.sleep(400)
    }

    private fun clickable(v: View): View = generateSequence(v) { it.parent as? View }.first { it.isClickable }

    /** Window roots of this process, newest first: a sheet is a window of its own. */
    private fun windows(): List<View> = android.view.inspector.WindowInspector.getGlobalWindowViews().reversed()

    private fun <T> on(f: (PlayerActivity) -> T): T {
        var r: Result<T>? = null
        scenario.onActivity { a -> r = runCatching { f(a) } }
        return r!!.getOrThrow()
    }

    private fun <T> sync(f: () -> T): T {
        var r: Result<T>? = null
        instr.runOnMainSync { r = runCatching(f) }
        return r!!.getOrThrow()
    }

    private fun waitFor(what: String, ms: Long = 15_000, cond: () -> Boolean) {
        val end = SystemClock.elapsedRealtime() + ms
        while (SystemClock.elapsedRealtime() < end) { if (cond()) return; Thread.sleep(30) }
        val state = runCatching { on { a -> "state=${player(a).playbackState} play=${player(a).playWhenReady} pos=${player(a).currentPosition} rings=${rings(a).size} texts=${texts(a)}" } }
        throw AssertionError("timed out waiting for $what; ${state.getOrNull()}")
    }

    private fun all(v: View): List<View> = listOf(v) + if (v is ViewGroup) (0 until v.childCount).flatMap { all(v.getChildAt(it)) } else emptyList()
    private fun playerView(a: PlayerActivity) = all(a.window.decorView).first { it is PlayerView } as PlayerView
    private fun player(a: PlayerActivity): Player = playerView(a).player!!
    private fun byLabel(root: View, label: String) = all(root).first { it.contentDescription == label }
    private fun texts(a: PlayerActivity) = all(a.window.decorView).filter { it is TextView && it.isShown }.map { (it as TextView).text.toString() }
    private fun loadingWords(a: PlayerActivity) = texts(a).filter { t -> listOf("Buffering", "Opening", "Connecting").any { it in t } }
    /** Everything that spins, whoever put it there (Media3's own indicator included). */
    private fun rings(a: PlayerActivity) = all(a.window.decorView).filter { it is ProgressBar && it.isIndeterminate && it.isShown }

    // ------------------------------------------------------------------ media

    private fun writeWav(out: OutputStream) {
        val data = LENGTH_S * RATE
        val h = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN)
        h.put("RIFF".toByteArray()).putInt(36 + data).put("WAVEfmt ".toByteArray()).putInt(16)
        h.putShort(1).putShort(1).putInt(RATE).putInt(RATE).putShort(1).putShort(8)
        h.put("data".toByteArray()).putInt(data)
        out.write(h.array())
        val second = ByteArray(RATE) { 0x80.toByte() }
        repeat(LENGTH_S) { out.write(second) }
    }

    /** Opens the same media again from a source that gives no bytes until its gate opens (a stalled server). */
    @OptIn(androidx.media3.common.util.UnstableApi::class)
    private fun holdBack(): GatedSource.Factory {
        val factory = GatedSource.Factory()
        on { a ->
            val engine = (player(a) as ForwardingPlayer).wrappedPlayer as ExoPlayer
            engine.setMediaSource(ProgressiveMediaSource.Factory(factory).createMediaSource(MediaItem.fromUri(wav.toURI().toString())))
            engine.prepare()
        }
        return factory
    }

    @OptIn(androidx.media3.common.util.UnstableApi::class)
    private class GatedSource(private val factory: Factory, private val file: FileDataSource = FileDataSource()) : DataSource by file {
        class Factory : DataSource.Factory {
            @Volatile var gate = CountDownLatch(1)
            override fun createDataSource() = GatedSource(this)
        }

        override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
            try { factory.gate.await(60, TimeUnit.SECONDS) } catch (e: InterruptedException) { throw InterruptedIOException() }
            return file.read(buffer, offset, length)
        }
    }

    private companion object {
        const val LEFT = 0.12f
        const val RIGHT = 0.88f
        const val RATE = 8_000
        const val LENGTH_S = 600
    }
}
