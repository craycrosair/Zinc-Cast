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
        val end = SystemClock.elapsedRealtime() + 300_000
        var n = 0; var black = 0
        report("decoders", android.media.MediaCodecList(android.media.MediaCodecList.ALL_CODECS).codecInfos.filter { !it.isEncoder && "video/avc" in it.supportedTypes }.joinToString { it.name })
        while (SystemClock.elapsedRealtime() < end) {
            val clip = listOf("4x3", "16x9", "21x9", "9x16")[n % 4]
            shell("logcat -c")
            val file = File(ctx.cacheDir, "solid_$clip.mp4")
            instr.context.assets.open("solid_$clip.mp4").use { i -> file.outputStream().use { i.copyTo(it) } }
            scenario = ActivityScenario.launch(Intent(ctx, PlayerActivity::class.java)
                .putExtra("com.zinccast.app.player.URL", file.toURI().toString()).putExtra("com.zinccast.app.player.TITLE", "Test"))
            waitFor { on { a -> view(a).player.let { it != null && it.playbackState == Player.STATE_READY && it.duration != C.TIME_UNSET && it.videoSize.width > 0 } } }
            val readyAt = on { a -> view(a).player!!.let { it.playWhenReady = false; it.currentPosition } }
            on { it.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE }
            waitFor { on { a -> view(a).let { it.width > it.height && !it.isLayoutRequested } } }
            Thread.sleep(700)
            n++
            val ok = seen(3_000)
            val shot = instr.uiAutomation.takeScreenshot()
            report("open", "#$n $clip from $readyAt picture=$ok pixel=${shot?.let { "%08x".format(it.getPixel(it.width / 2, it.height * 2 / 5)) }} ${on(::state)}")
            if (!ok) {
                black++
                val state = on(::state)
                val log = shell("logcat -d -v time").lines().filter { l -> listOf("zinc", "Zinc", "Codec", "codec", "Exo", "Surface", "BufferQueue", "BLAST", "goldfish").any { it in l } }.takeLast(if (black == 1) 90 else 0)
                on { it.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_PORTRAIT }; Thread.sleep(1_500)
                val turned = seen(2_000)
                on { a -> view(a).player!!.playWhenReady = true }; Thread.sleep(1_000)
                report("black", "#$n $clip paused at $readyAt: $state; after turning back: $turned; after play: ${seen(3_000)} ${on(::state)}\n${log.joinToString("\n") { it.take(190) }}")
            }
            scenario.close()
        }
        report("total", "$black of $n stayed black")
    }

    private fun state(a: PlayerActivity): String {
        val v = view(a); val p = v.player
        val c = ((p as? androidx.media3.common.ForwardingPlayer)?.wrappedPlayer as? ExoPlayer)?.videoDecoderCounters?.apply { ensureUpdated() }
        return "state ${p?.playbackState} position ${p?.currentPosition} of ${p?.duration} rendered ${c?.renderedOutputBufferCount} skipped ${c?.skippedOutputBufferCount} dropped ${c?.droppedBufferCount} inits ${c?.decoderInitCount} " +
            "releases ${c?.decoderReleaseCount} shutter ${v.findViewById<View>(androidx.media3.ui.R.id.exo_shutter)?.isShown} surface ${(v.videoSurfaceView as? android.view.SurfaceView)?.holder?.surface?.isValid}"
    }

    private fun seen(ms: Long): Boolean {
        val end = SystemClock.elapsedRealtime() + ms
        do {
            val s = instr.uiAutomation.takeScreenshot()
            if (s != null) {
                val c = s.getPixel(s.width / 2, s.height * 2 / 5)
                if (Color.green(c) > 60 && Color.green(c) > Color.red(c) + 20) return true
            }
            Thread.sleep(200)
        } while (SystemClock.elapsedRealtime() < end)
        return false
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
