package com.zinccast.app

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Rect
import android.os.Bundle
import android.os.Handler
import android.os.HandlerThread
import android.os.SystemClock
import android.view.MotionEvent
import android.view.PixelCopy
import android.view.TextureView
import android.view.View
import android.view.ViewGroup
import androidx.annotation.OptIn
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.analytics.AnalyticsListener
import androidx.media3.ui.PlayerView
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.zinccast.app.player.PlaybackController
import com.zinccast.app.player.PlayerActivity
import com.zinccast.app.player.SeekPreview
import org.junit.After
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.io.RandomAccessFile
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread
import kotlin.math.abs

/**
 * How fast the phone player is: first picture, skips, the picture above the finger. Measures, never
 * fails: `.github/perf/speed.py` puts the clips on the phone, runs this on two versions of the app in
 * turn and compares. It uses nothing that only one of them has. Every picture of the clips carries
 * its second as black and white bars. Skipped where the clips are missing.
 */
@OptIn(UnstableApi::class)
@RunWith(AndroidJUnit4::class)
class SpeedTest {
    private val instr = InstrumentationRegistry.getInstrumentation()
    private val ctx: Context = instr.targetContext
    private val clips = File(ctx.filesDir, "speed")
    private var scenario: ActivityScenario<PlayerActivity>? = null
    private var server: Server? = null
    private val copier = HandlerThread("copier").apply { start() }

    @After fun tearDown() { runCatching { scenario?.close() }; server?.close(); copier.quitSafely() }

    @Test fun phoneFile() = measure("phone file") { File(clips, "film.mp4").toURI().toString() }
    @Test fun webFile() = measure("web file") { "${serve()}/web.mp4" }
    @Test fun webStream() = measure("web stream") { "${serve()}/hls/master.m3u8" }

    private fun serve() = Server(delayMs = 120, bytesPerSecond = 1_000_000).also { server = it }.url

    private fun measure(name: String, url: () -> String) {
        assumeTrue("no clips", clips.isDirectory)
        scenario = ActivityScenario.launch(Intent(ctx, PlayerActivity::class.java)
            .putExtra("com.zinccast.app.player.URL", url()).putExtra("com.zinccast.app.player.TITLE", "Test"))
        waitFor(20_000) { on { controller(it)?.stats?.firstFrameMs ?: -1 } >= 0 }
        say(name, "first picture ms", on { controller(it)?.stats?.firstFrameMs ?: 99_999 })
        on { player(it).addAnalyticsListener(watch) }
        Thread.sleep(5_000)

        // The first drag, with nothing prepared: there and back, then the finger rests.
        drag(name, "first drag", listOf(0.2f to 0, 0.8f to 4_000, 0.3f to 3_000), rest = 1_500)
        Thread.sleep(4_000)
        drag(name, "next drag", listOf(0.3f to 0, 0.6f to 2_500, 0.45f to 1_500), rest = 1_500)
        for (at in listOf(0.7f, 0.15f, 0.55f)) {
            Thread.sleep(2_500)
            drag(null, "", listOf(at - 0.05f to 0, at to 400), rest = 0)
            say(name, "far skip: picture ms", pictureAfter); say(name, "far skip: playing ms", playingAfter)
        }
        Thread.sleep(6_000)
        repeat(4) {
            for ((way, x) in listOf("forward" to 0.85f, "back" to 0.15f)) {
                skipped { doubleTap(x) }
                say(name, "10 s $way: picture ms", pictureAfter); say(name, "10 s $way: playing ms", playingAfter)
                Thread.sleep(2_500)
            }
        }
        val used = Runtime.getRuntime().let { (it.totalMemory() - it.freeMemory()) / 1_048_576 }
        say(name, "java memory MB", used)
        say(name, "native memory MB", android.os.Debug.getNativeHeapAllocatedSize() / 1_048_576)
    }

    // ------------------------------------------------------------------ skips

    @Volatile private var pictureAt = 0L
    private var pictureAfter = 0L
    private var playingAfter = 0L
    private val watch = object : AnalyticsListener {
        override fun onRenderedFirstFrame(e: AnalyticsListener.EventTime, output: Any, renderTimeMs: Long) {
            if (pictureAt == 0L) pictureAt = SystemClock.elapsedRealtime()
        }
    }

    /** Runs [skip], then waits for the first new picture and for playback to go on. */
    private fun skipped(skip: () -> Unit) {
        pictureAt = 0
        val start = SystemClock.elapsedRealtime()
        skip()
        // A skip may land a little beside the place it was asked for, so going on is counted from where it landed.
        var landed = -1L
        var playing = 0L
        waitFor(15_000) {
            if (playing == 0L && pictureAt != 0L) {
                val at = on { player(it).let { p -> if (p.isPlaying) p.currentPosition else -1L } }
                if (at >= 0 && (landed < 0 || at < landed)) landed = at
                else if (at > landed + 60) playing = SystemClock.elapsedRealtime()
            }
            pictureAt != 0L && playing != 0L
        }
        pictureAfter = if (pictureAt == 0L) 99_999 else pictureAt - start
        playingAfter = if (playing == 0L) 99_999 else playing - start
    }

    private fun doubleTap(x: Float) {
        val v = on { it.window.decorView }
        fun tap() {
            val at = SystemClock.uptimeMillis()
            for (a in listOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP)) on {
                val e = MotionEvent.obtain(at, SystemClock.uptimeMillis(), a, v.width * x, v.height * 0.4f, 0)
                v.dispatchTouchEvent(e); e.recycle()
            }
        }
        on { playerView(it).hideController() }
        Thread.sleep(400)
        tap(); Thread.sleep(80); tap()
    }

    // ------------------------------------------------------------------ dragging

    /** Moves the finger along [way] (place, time to get there), and lifts it after [rest]. */
    private fun drag(name: String?, what: String, way: List<Pair<Float, Int>>, rest: Int) {
        on { playerView(it).showController() }
        waitFor(3_000) { on { bar(it).let { b -> b.isShown && b.width > 0 } } }
        Thread.sleep(300)
        val length = on { player(it).duration } / 1_000.0
        val seen = ArrayList<Triple<Long, Float, Int>>() // time, finger, second in the picture
        var finger = way.first().first
        val start = SystemClock.elapsedRealtime()
        touch(MotionEvent.ACTION_DOWN, finger)
        fun look() { if (name != null) picture().let { s -> seen += Triple(SystemClock.elapsedRealtime(), finger, s) } else Thread.sleep(16) }
        for ((to, time) in way.drop(1)) {
            val from = finger; val began = SystemClock.elapsedRealtime()
            do {
                val part = ((SystemClock.elapsedRealtime() - began).toFloat() / time).coerceAtMost(1f)
                finger = from + (to - from) * part
                touch(MotionEvent.ACTION_MOVE, finger)
                look()
            } while (part < 1f)
        }
        val rested = SystemClock.elapsedRealtime()
        while (SystemClock.elapsedRealtime() < rested + rest) look()
        skipped { touch(MotionEvent.ACTION_UP, finger) }
        if (name == null) return
        val moving = seen.filter { it.first <= rested }
        val off = moving.filter { it.third >= 0 }.map { abs(it.second * length - it.third) }.sorted()
        say(name, "$what: first preview ms", seen.firstOrNull { it.third >= 0 }?.let { it.first - start } ?: 99_999)
        say(name, "$what: without a preview %", 100L * moving.count { it.third < 0 } / moving.size.coerceAtLeast(1))
        say(name, "$what: preview is off by, tenths of s", if (off.isEmpty()) 99_999 else (off[off.size / 2] * 10).toLong())
        say(name, "$what: different previews", seen.map { it.third }.filter { it >= 0 }.distinct().size.toLong())
        say(name, "$what: looks", seen.size.toLong())
        // The clips have a full picture every four seconds: two seconds off is as near as it gets.
        say(name, "$what: right preview after resting ms",
            seen.firstOrNull { it.first >= rested && it.third >= 0 && abs(finger * length - it.third) <= 3 }?.let { it.first - rested } ?: 99_999)
    }

    private var downAt = 0L

    private fun touch(action: Int, fraction: Float) = on { a ->
        val now = SystemClock.uptimeMillis()
        if (action == MotionEvent.ACTION_DOWN) downAt = now
        val b = bar(a)
        val inner = b.width - b.paddingLeft - b.paddingRight
        val e = MotionEvent.obtain(downAt, now, action, b.paddingLeft + inner * fraction, b.height / 2f, 0)
        b.dispatchTouchEvent(e)
        e.recycle()
    }

    /** The second that the card above the finger shows, as it is on the screen; -1 for none. */
    private fun picture(): Int {
        val where = Rect()
        val window = on { a ->
            val v = all(a.window.decorView).firstOrNull { it is SeekPreview }?.takeIf { it.isShown }
                ?.let { c -> all(c).first { it is TextureView }.parent as View }
            if (v != null && v.isShown && v.width > 0) {
                val at = IntArray(2); v.getLocationInWindow(at)
                where.set(at[0], at[1] + v.height / 2, at[0] + v.width, at[1] + v.height / 2 + 1)
            }
            a.window
        }
        if (where.isEmpty) { Thread.sleep(10); return -1 }
        val b = Bitmap.createBitmap(where.width(), 1, Bitmap.Config.ARGB_8888)
        val done = CountDownLatch(1); var ok = false
        runCatching { PixelCopy.request(window, where, b, { ok = it == PixelCopy.SUCCESS; done.countDown() }, Handler(copier.looper)) }
            .onFailure { return -1 }
        done.await(1, TimeUnit.SECONDS)
        if (!ok) return -1
        val bars = (0 until 12).map { Color.green(b.getPixel((b.width * (it + 0.5f) / 12).toInt(), 0)) > 128 }
        b.recycle()
        if (!bars.first() || bars.last()) return -1
        return (1..10).sumOf { if (bars[it]) 1 shl (it - 1) else 0 }
    }

    // ------------------------------------------------------------------ the app

    private fun controller(a: PlayerActivity): PlaybackController? =
        PlayerActivity::class.java.getDeclaredField("controller").apply { isAccessible = true }.get(a) as PlaybackController?

    private fun player(a: PlayerActivity): ExoPlayer = controller(a)!!.player
    private fun playerView(a: PlayerActivity) = all(a.window.decorView).first { it is PlayerView } as PlayerView
    private fun bar(a: PlayerActivity): View = playerView(a).findViewById(androidx.media3.ui.R.id.exo_progress)
    private fun all(v: View): List<View> = listOf(v) + if (v is ViewGroup) (0 until v.childCount).flatMap { all(v.getChildAt(it)) } else emptyList()

    private fun <T> on(f: (PlayerActivity) -> T): T {
        var r: Result<T>? = null
        scenario!!.onActivity { a -> r = runCatching { f(a) } }
        return r!!.getOrThrow()
    }

    private fun waitFor(ms: Long, cond: () -> Boolean) {
        val end = SystemClock.elapsedRealtime() + ms
        while (SystemClock.elapsedRealtime() < end) { if (cond()) return; Thread.sleep(8) }
    }

    private fun say(name: String, what: String, value: Long) =
        instr.sendStatus(0, Bundle().apply { putString("speed", "$name|$what|$value") })

    /** The clips over http, with a site's delay before each answer and one speed limit for everything. */
    private inner class Server(private val delayMs: Long, private val bytesPerSecond: Int) : java.io.Closeable {
        private val socket = ServerSocket(0, 50, InetAddress.getByName("127.0.0.1"))
        val url = "http://127.0.0.1:${socket.localPort}"
        private var freeAt = System.nanoTime()

        init {
            thread(isDaemon = true) {
                while (!socket.isClosed) {
                    val s = runCatching { socket.accept() }.getOrNull() ?: break
                    thread(isDaemon = true) { runCatching { s.use(::answer) } }
                }
            }
        }

        private fun pace(bytes: Int) {
            val until = synchronized(this) {
                freeAt = maxOf(freeAt, System.nanoTime() - 50_000_000) + bytes * 1_000_000_000L / bytesPerSecond
                freeAt
            }
            val ms = (until - System.nanoTime()) / 1_000_000
            if (ms > 0) Thread.sleep(ms)
        }

        private fun answer(s: Socket) {
            s.sendBufferSize = 64 * 1024
            val lines = s.getInputStream().bufferedReader(Charsets.ISO_8859_1).let { r -> generateSequence { r.readLine()?.takeIf { it.isNotEmpty() } }.toList() }
            Thread.sleep(delayMs)
            val out = s.getOutputStream()
            val file = File(clips, lines.first().split(' ')[1].trimStart('/'))
            if (!file.isFile) { out.write("HTTP/1.1 404 Not Found\r\nContent-Length: 0\r\n\r\n".toByteArray()); return }
            val size = file.length()
            val range = lines.firstOrNull { it.startsWith("Range: ", true) }?.substringAfter("bytes=")
            val from = range?.substringBefore('-')?.toLongOrNull() ?: 0
            val to = range?.substringAfter('-')?.toLongOrNull()?.coerceAtMost(size - 1) ?: (size - 1)
            out.write(((if (range != null) "HTTP/1.1 206 Partial Content\r\nContent-Range: bytes $from-$to/$size\r\n" else "HTTP/1.1 200 OK\r\n") +
                "Content-Length: ${to - from + 1}\r\nAccept-Ranges: bytes\r\n\r\n").toByteArray())
            RandomAccessFile(file, "r").use { f ->
                f.seek(from)
                val b = ByteArray(16 * 1024); var left = to - from + 1
                while (left > 0) {
                    val n = f.read(b, 0, minOf(left, b.size.toLong()).toInt()); if (n <= 0) break
                    pace(n); out.write(b, 0, n); left -= n
                }
            }
            out.flush()
        }

        override fun close() = socket.close()
    }
}
