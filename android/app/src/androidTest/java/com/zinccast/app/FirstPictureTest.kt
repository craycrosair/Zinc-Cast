package com.zinccast.app

import android.content.Context
import android.content.Intent
import android.content.pm.ActivityInfo
import android.graphics.Color
import android.os.Bundle
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import android.view.View
import android.view.ViewGroup
import androidx.media3.common.C
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.PlayerView
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.zinccast.app.player.PlayerActivity
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/** TEMPORARY: how often a video that is paused at once stays black, and what the player says then. */
@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
@RunWith(AndroidJUnit4::class)
class FirstPictureTest {
    private val instr = InstrumentationRegistry.getInstrumentation()
    private val ctx: Context = instr.targetContext
    private lateinit var scenario: ActivityScenario<PlayerActivity>

    @Test fun manyTimes() {
        val end = SystemClock.elapsedRealtime() + 420_000
        var n = 0; var black = 0; var covered = 0
        while (SystemClock.elapsedRealtime() < end) {
            val clip = listOf("4x3", "16x9", "21x9", "9x16")[n % 4]
            val early = n % 2 == 1
            // A new name each time, so that nothing is resumed.
            val file = File(ctx.cacheDir, "first_${n}_$clip.mp4")
            instr.context.assets.open("solid_$clip.mp4").use { i -> file.outputStream().use { i.copyTo(it) } }
            events.clear()
            scenario = ActivityScenario.launch(Intent(ctx, PlayerActivity::class.java)
                .putExtra("com.zinccast.app.player.URL", file.toURI().toString()).putExtra("com.zinccast.app.player.TITLE", "Test"))
            on(::listen)
            waitFor { on { a -> view(a).player.let { it != null && it.playbackState == Player.STATE_READY && (early || it.duration != C.TIME_UNSET && it.videoSize.width > 0) } } }
            on { a -> view(a).player!!.playWhenReady = false; note("paused at ${view(a).player!!.currentPosition}") }
            on { it.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE; note("turn") }
            waitFor { on { a -> view(a).let { it.width > it.height && !it.isLayoutRequested } } }
            note("turned")
            Thread.sleep(1_500)
            n++
            val seen = look(4_000)
            report("open", "#$n $clip early=$early $seen ${on(::state)}")
            if (seen.startsWith("other")) covered++
            if (seen.startsWith("black")) {
                black++
                val before = events.joinToString("; ")
                on { a -> view(a).player!!.let { it.seekTo(it.currentPosition) } }
                val seeked = look(4_000)
                on { a -> view(a).player!!.playWhenReady = true }
                report("black", "#$n $clip early=$early; events: $before; after a seek to the same place: $seeked; after play: ${look(4_000)}")
            }
            scenario.close(); file.delete()
        }
        report("total", "$black of $n black, $covered covered by something else")
    }

    private val events = java.util.concurrent.CopyOnWriteArrayList<String>()
    private fun note(what: String) { events += "${SystemClock.elapsedRealtime() % 100_000} $what" }

    private fun listen(a: PlayerActivity) {
        val v = view(a)
        note("listening")
        (v.videoSurfaceView as? android.view.SurfaceView)?.holder?.addCallback(object : android.view.SurfaceHolder.Callback {
            override fun surfaceCreated(h: android.view.SurfaceHolder) = note("surface created")
            override fun surfaceChanged(h: android.view.SurfaceHolder, f: Int, w: Int, t: Int) = note("surface $w x $t")
            override fun surfaceDestroyed(h: android.view.SurfaceHolder) = note("surface destroyed")
        })
        ((v.player as? androidx.media3.common.ForwardingPlayer)?.wrappedPlayer as? ExoPlayer)?.addAnalyticsListener(object : androidx.media3.exoplayer.analytics.AnalyticsListener {
            override fun onRenderedFirstFrame(e: androidx.media3.exoplayer.analytics.AnalyticsListener.EventTime, output: Any, renderTimeMs: Long) = note("first picture")
            override fun onVideoDecoderInitialized(e: androidx.media3.exoplayer.analytics.AnalyticsListener.EventTime, name: String, at: Long, took: Long) = note("decoder $name")
            override fun onPlaybackStateChanged(e: androidx.media3.exoplayer.analytics.AnalyticsListener.EventTime, state: Int) = note("state $state")
        })
    }

    private fun state(a: PlayerActivity): String {
        val v = view(a); val p = v.player
        val c = ((p as? androidx.media3.common.ForwardingPlayer)?.wrappedPlayer as? ExoPlayer)?.videoDecoderCounters?.apply { ensureUpdated() }
        return "state ${p?.playbackState} position ${p?.currentPosition} of ${p?.duration} rendered ${c?.renderedOutputBufferCount} skipped ${c?.skippedOutputBufferCount} dropped ${c?.droppedBufferCount} inits ${c?.decoderInitCount} " +
            "releases ${c?.decoderReleaseCount} shutter ${v.findViewById<View>(androidx.media3.ui.R.id.exo_shutter)?.isShown} surface ${(v.videoSurfaceView as? android.view.SurfaceView)?.holder?.surface?.isValid}"
    }

    /** What the screen shows in the middle of the picture, once it is the video or the time is over. */
    private fun look(ms: Long): String {
        val end = SystemClock.elapsedRealtime() + ms
        var c = 0
        do {
            instr.uiAutomation.takeScreenshot()?.let { c = it.getPixel(it.width / 2, it.height * 3 / 10) }
            // The clips are #30D060, darker under the controls.
            if (Color.green(c) > 60 && Color.green(c) > Color.red(c) + 20 && Color.green(c) > Color.blue(c) + 10) return "picture"
            Thread.sleep(200)
        } while (SystemClock.elapsedRealtime() < end)
        return if (Color.red(c) + Color.green(c) + Color.blue(c) < 30) "black" else "other %08x".format(c)
    }

    private fun waitFor(cond: () -> Boolean) {
        val end = SystemClock.elapsedRealtime() + 20_000
        while (SystemClock.elapsedRealtime() < end) { if (cond()) return; Thread.sleep(50) }
        throw AssertionError("timed out: ${on(::state)}")
    }

    private fun <T> on(f: (PlayerActivity) -> T): T {
        var r: Result<T>? = null
        scenario.onActivity { a -> r = runCatching { f(a) } }
        return r!!.getOrThrow()
    }

    private fun shell(command: String): String =
        ParcelFileDescriptor.AutoCloseInputStream(instr.uiAutomation.executeShellCommand(command)).use { String(it.readBytes()) }

    private fun report(key: String, text: String) = instr.sendStatus(1, Bundle().apply { putString(key, text) })
    private fun all(v: View): List<View> = listOf(v) + if (v is ViewGroup) (0 until v.childCount).flatMap { all(v.getChildAt(it)) } else emptyList()
    private fun view(a: PlayerActivity) = all(a.window.decorView).first { it is PlayerView } as PlayerView
}
