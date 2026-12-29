package com.zinccast.app

import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.os.SystemClock
import android.view.MotionEvent
import android.view.TextureView
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import androidx.media3.common.Player
import androidx.media3.ui.PlayerView
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.zinccast.app.player.PlayerActivity
import com.zinccast.app.player.SeekPreview
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.abs

/**
 * The picture shown while the time bar is dragged, in the real player with real decoders. The clip
 * is two minutes long and gets a step brighter every ten seconds, so a picture tells its time.
 */
@RunWith(AndroidJUnit4::class)
class SeekPreviewTest {
    private val instr = InstrumentationRegistry.getInstrumentation()
    private val ctx: Context = instr.targetContext
    private lateinit var scenario: ActivityScenario<PlayerActivity>

    @After fun tearDown() { if (::scenario.isInitialized) runCatching { scenario.close() } }

    @Test fun theCardShowsThePictureAtTheFinger() {
        val file = File(ctx.cacheDir, "steps.mp4")
        instr.context.assets.open("steps.mp4").use { i -> file.outputStream().use { i.copyTo(it) } }
        open(file)
        touch(MotionEvent.ACTION_DOWN, 0.21f)
        for (at in listOf(0.21f, 0.79f, 0.46f)) {
            touch(MotionEvent.ACTION_MOVE, at)
            val step = (at * 12).toInt()
            waitFor("the picture of step $step, ${on { grey(it) }} is there") { on { a -> card(a).hasPicture && abs(grey(a) - brightness(step)) <= 8 } }
            assertTrue("the card says the time", on { a -> texts(card(a)).any { it.startsWith("0:") || it.startsWith("1:") } })
            assertEquals("playback itself waits for the finger", 0L, on { player(it).currentPosition / 5_000 })
        }
        touch(MotionEvent.ACTION_UP, 0.46f)
        assertTrue("the card is gone", !on { inSight(it) })
        waitFor("the player is there") { on { player(it).currentPosition in 50_000..60_000 } }
    }

    /** With the controls in sight, pictures from all over the film are fetched before anybody drags. */
    @Test fun picturesOfAPhoneFilmAreThereBeforeTheFinger() {
        val file = File(ctx.cacheDir, "steps.mp4")
        instr.context.assets.open("steps.mp4").use { i -> file.outputStream().use { i.copyTo(it) } }
        open(file)
        waitFor("pictures", 30_000) { on { a -> playerView(a).showController(); card(a).kept >= 12 } }
        assertTrue("nobody sees the card", !on { inSight(it) })
        for (at in listOf(0.9f, 0.1f, 0.6f)) {
            touch(MotionEvent.ACTION_DOWN, at)
            // At once: in the same moment as the finger comes down.
            val step = (at * 12).toInt()
            assertTrue("a picture near step $step at once, not ${on { grey(it) }}", on { a -> card(a).hasPicture && abs(grey(a) - brightness(step)) <= 26 })
            touch(MotionEvent.ACTION_UP, at)
        }
    }

    @Test fun soundAloneSaysThatThereIsNoPreview() {
        val file = File(ctx.cacheDir, "preview.wav")
        file.outputStream().use { out ->
            val data = 60 * RATE
            out.write(ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN)
                .put("RIFF".toByteArray()).putInt(36 + data).put("WAVEfmt ".toByteArray()).putInt(16)
                .putShort(1).putShort(1).putInt(RATE).putInt(RATE).putShort(1).putShort(8)
                .put("data".toByteArray()).putInt(data).array())
            out.write(ByteArray(data) { 0x80.toByte() })
        }
        open(file)
        touch(MotionEvent.ACTION_DOWN, 0.5f)
        waitFor("the note") { on { a -> "No preview for this video" in texts(card(a)) } }
        touch(MotionEvent.ACTION_UP, 0.5f)
    }

    // ------------------------------------------------------------------ driving

    private fun open(file: File) {
        scenario = ActivityScenario.launch(Intent(ctx, PlayerActivity::class.java)
            .putExtra("com.zinccast.app.player.URL", file.toURI().toString()).putExtra("com.zinccast.app.player.TITLE", "Test"))
        waitFor("the clip") { on { a -> playerView(a).player.let { it != null && it.playbackState == Player.STATE_READY && it.duration > 0 } } }
        on { a -> player(a).playWhenReady = false; player(a).seekTo(0); playerView(a).showController() }
        waitFor("the time bar") { on { a -> bar(a).let { it.isShown && it.width > 0 } } }
    }

    private var downAt = 0L

    private fun touch(action: Int, fraction: Float) = on { a ->
        val now = SystemClock.uptimeMillis()
        if (action == MotionEvent.ACTION_DOWN) downAt = now
        val b = bar(a)
        val e = MotionEvent.obtain(downAt, now, action, b.width * fraction, b.height / 2f, 0)
        b.dispatchTouchEvent(e)
        e.recycle()
    }

    /** The clip's grey of a step, as the screen shows it (video range to full range). */
    private fun brightness(step: Int) = ((20 + 18 * step - 16) * 255 / 219)

    private fun inSight(a: PlayerActivity) = card(a).let { it.isShown && it.alpha > 0.1f }

    private fun grey(a: PlayerActivity): Int {
        (all(card(a)).first { it is android.widget.ImageView } as android.widget.ImageView).takeIf { it.isShown }?.let { kept ->
            val b = (kept.drawable as android.graphics.drawable.BitmapDrawable).bitmap
            return Color.green(b.getPixel(b.width / 2, b.height / 2))
        }
        val picture = all(card(a)).first { it is TextureView } as TextureView
        val b = picture.bitmap ?: return -1
        return Color.green(b.getPixel(b.width / 2, b.height / 2)).also { b.recycle() }
    }

    private fun card(a: PlayerActivity) = all(a.window.decorView).first { it is SeekPreview } as SeekPreview
    private fun bar(a: PlayerActivity): View = playerView(a).findViewById(androidx.media3.ui.R.id.exo_progress)
    private fun playerView(a: PlayerActivity) = all(a.window.decorView).first { it is PlayerView } as PlayerView
    private fun player(a: PlayerActivity): Player = playerView(a).player!!
    private fun texts(v: View) = all(v).filter { it is TextView && it.isShown }.map { (it as TextView).text.toString() }
    private fun all(v: View): List<View> = listOf(v) + if (v is ViewGroup) (0 until v.childCount).flatMap { all(v.getChildAt(it)) } else emptyList()

    private fun <T> on(f: (PlayerActivity) -> T): T {
        var r: Result<T>? = null
        scenario.onActivity { a -> r = runCatching { f(a) } }
        return r!!.getOrThrow()
    }

    private fun waitFor(what: String, ms: Long = 20_000, cond: () -> Boolean) {
        val end = SystemClock.elapsedRealtime() + ms
        while (SystemClock.elapsedRealtime() < end) { if (cond()) return; Thread.sleep(50) }
        throw AssertionError("timed out waiting for $what; ${runCatching { on { a -> "card=${card(a).isShown} picture=${card(a).hasPicture} grey=${grey(a)} texts=${texts(card(a))}" } }.getOrNull()}")
    }

    private companion object { const val RATE = 8_000 }
}
