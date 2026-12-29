package com.zinccast.app

import android.content.Context
import android.content.Intent
import android.content.pm.ActivityInfo
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Rect
import android.os.Build
import android.os.Bundle
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import android.util.Base64
import android.view.View
import android.view.ViewGroup
import android.view.WindowInsets
import android.widget.TextView
import androidx.media3.common.C
import androidx.media3.common.Player
import androidx.media3.ui.PlayerView
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.zinccast.app.player.PlayerActivity
import org.junit.After
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.ByteArrayOutputStream
import java.io.File
import kotlin.math.abs
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * The picture and the player's controls against the edges of the screen, measured on real screenshots
 * of one-colour videos in four shapes: portrait and landscape, full screen and not, controls shown and
 * hidden, with gesture and with three-button navigation, with and without a camera cutout. The black
 * beside a video of another shape than the screen (Fit) is expected and is not counted as a gap.
 */
@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
@RunWith(AndroidJUnit4::class)
class PlayerEdgeTest {
    private val instr = InstrumentationRegistry.getInstrumentation()
    private val ctx: Context = instr.targetContext
    private var scenario: ActivityScenario<PlayerActivity>? = null
    private val problems = ArrayList<String>()

    @After fun tearDown() {
        runCatching { scenario?.close() }
        cutout(false); navigation("gestural")
    }

    @Test fun gestureNavigation() = everyShape("gestural", cutout = false)
    @Test fun gestureNavigationWithCutout() = everyShape("gestural", cutout = true)
    @Test fun threeButtonNavigation() = everyShape("threebutton", cutout = false)
    @Test fun threeButtonNavigationWithCutout() = everyShape("threebutton", cutout = true)

    private fun everyShape(navigation: String, cutout: Boolean) {
        navigation(navigation); cutout(cutout)
        for ((clip, w, h) in listOf(Triple("16x9", 640, 360), Triple("4x3", 480, 360), Triple("21x9", 840, 360), Triple("9x16", 360, 640))) {
            open(clip)
            for (landscape in listOf(true, false)) {
                turn(landscape)
                for (fullscreen in listOf(true, false)) {
                    if (!fullscreen && clip != "16x9") continue
                    fullscreen(fullscreen)
                    // Leaving full screen hands the orientation back to the phone.
                    turn(landscape)
                    for (controls in listOf(false, true)) {
                        controls(controls)
                        check("$clip ${if (landscape) "landscape" else "portrait"} ${if (fullscreen) "full screen" else "window bars"} controls=$controls", w.toFloat() / h, fullscreen, controls)
                    }
                    if (!fullscreen) {
                        // Under the bars too: they may hold icons, not a strip of their own.
                        pictureSize("Stretch"); controls(false)
                        checkWhole("$clip ${if (landscape) "landscape" else "portrait"} Stretch with window bars", least = 24)
                        pictureSize("Fit")
                        fullscreen(true)
                    }
                }
                turn(landscape)
                for (size in listOf("Fill", "Stretch")) {
                    pictureSize(size); controls(false)
                    checkWhole("$clip ${if (landscape) "landscape" else "portrait"} $size")
                }
                // The fixed shapes: as large as they fit, centred.
                for ((size, ratio) in listOf("16:9" to 16f / 9, "4:3" to 4f / 3)) {
                    pictureSize(size); controls(false)
                    check("$clip ${if (landscape) "landscape" else "portrait"} $size", ratio, fullscreen = true, controls = false, scaled = true)
                }
                pictureSize("Fit")
            }
            scenario!!.close(); scenario = null
        }
        assertTrue(problems.joinToString("\n", "${problems.size} problems:\n"), problems.isEmpty())
    }

    private fun check(name: String, aspect: Float, fullscreen: Boolean, controls: Boolean, scaled: Boolean = false) {
        val m = on(::measure)
        val shot = settledScreen()
        val found = ArrayList<String>()
        val w = shot.width; val h = shot.height
        if (m.player != Rect(0, 0, w, h)) found += "the player covers ${m.player} of ${w}x$h"
        // Where a video of this shape belongs: centred on the whole screen, as large as it fits.
        val vw = min(w.toFloat(), h * aspect); val vh = min(h.toFloat(), w / aspect)
        val video = Rect(((w - vw) / 2).roundToInt(), ((h - vh) / 2).roundToInt(), ((w + vw) / 2).roundToInt(), ((h + vh) / 2).roundToInt())
        val dp = ctx.resources.displayMetrics.density
        // Media3's frame keeps the video's own shape; the picture is scaled from there.
        if (!scaled && listOf(video.left - m.video.left, video.top - m.video.top, video.right - m.video.right, video.bottom - m.video.bottom).any { abs(it) > 3 }) {
            found += "the video covers ${m.video}, not $video"
        }
        fun row(y: Int) = (1..39).map { shot.getPixel(video.left + video.width() * it / 40, y) }
        fun column(x: Int) = (1..39).map { shot.getPixel(x, video.top + video.height() * it / 40) }
        if (!controls) {
            // Every edge of the picture is the picture; what Android draws on its own bars may cover a part of it.
            val edges = mapOf("bottom" to row(video.bottom - 5), "top" to row(video.top + 4), "left" to column(video.left + 4), "right" to column(video.right - 5))
            for ((side, line) in edges) {
                val seen = line.count(::isVideo)
                if (seen < if (fullscreen) 32 else 24) found += "no picture at its $side edge: $seen of ${line.size}, ${hex(line[19])}"
            }
        } else {
            // One even shade under the controls: a darker band would be a strip along the bottom.
            // Compared inside the picture: a wide one ends a little above the edge of the screen.
            fun shade(y: Int) = row(y).map(Color::green).sorted()[19]
            val above = shade(h - (190 * dp).toInt()); val below = shade(min(video.bottom, h) - (4 * dp).toInt())
            if (video.bottom > h - 40 * dp && abs(above - below) > 10) found += "a band along the bottom: brightness $below, $above above it"
            if (abs(m.play.centerX() - w / 2) > 3 || abs(m.play.centerY() - h / 2) > 3) found += "play/pause at ${m.play.centerX()},${m.play.centerY()}, not in the middle"
            for ((label, r) in m.controls) for ((bar, b) in m.bars) if (Rect.intersects(r, b)) found += "$label $r lies under the $bar $b"
        }
        val line = "$name: ${if (found.isEmpty()) "ok" else found.joinToString("; ")} | screen ${w}x$h $m"
        report("edge", line)
        if (found.isEmpty() && controls && (name.startsWith("16x9") || name.startsWith("21x9 landscape"))) report("shot $name", picture(shot)) // to look at
        if (found.isNotEmpty()) { problems += "$name: ${found.joinToString("; ")}"; if (problems.size <= 6) report("shot $name", picture(shot)) }
    }

    /** The screen once it stands still: on a slow emulator the last frame of a fade can come late. */
    private fun settledScreen(): Bitmap {
        fun shot() = instr.uiAutomation.takeScreenshot().copy(Bitmap.Config.ARGB_8888, false)
        var last = shot()
        repeat(20) {
            Thread.sleep(400)
            val next = shot()
            if (next.sameAs(last)) return next
            last = next
        }
        return last
    }

    /** Fill and Stretch leave nothing of the screen uncovered. */
    private fun checkWhole(name: String, least: Int = 32) {
        val shot = settledScreen()
        val w = shot.width; val h = shot.height
        val edges = mapOf(
            "bottom" to (1..39).map { shot.getPixel(w * it / 40, h - 3) }, "top" to (1..39).map { shot.getPixel(w * it / 40, 2) },
            "left" to (1..39).map { shot.getPixel(2, h * it / 40) }, "right" to (1..39).map { shot.getPixel(w - 3, h * it / 40) },
        )
        // Rounded screen corners and the cutout may take a few.
        val gaps = edges.filter { (_, line) -> line.count(::isVideo) < least }.map { (side, line) -> "no picture at the $side edge: ${line.count(::isVideo)} of ${line.size}, ${hex(line[19])}" }
        if (least < 32) report("bar", "$name: " + on { a ->
            val bar = a.window.decorView.findViewById<View>(android.R.id.navigationBarBackground)
            "own strip ${bar?.let { "${it.isShown} ${place(it)} ${(it.background as? android.graphics.drawable.ColorDrawable)?.color?.let(::hex)}" }}, contrast ${a.window.isNavigationBarContrastEnforced}, colour ${hex(a.window.navigationBarColor)}, bottom ${edges.getValue("bottom").distinct().take(4).map(::hex)}, right ${edges.getValue("right").distinct().take(4).map(::hex)}"
        })
        report("edge", "$name: ${if (gaps.isEmpty()) "ok" else gaps.joinToString("; ")}")
        if (gaps.isNotEmpty()) { problems += "$name: ${gaps.joinToString("; ")}"; if (problems.size <= 6) report("shot $name", picture(shot)) }
    }

    private data class Measured(val player: Rect, val video: Rect, val play: Rect, val controls: Map<String, Rect>, val bars: Map<String, Rect>, val dark: List<String>)

    private fun measure(a: PlayerActivity): Measured {
        val pv = playerView(a)
        val whole = a.windowManager.currentWindowMetrics.bounds
        val insets = a.window.decorView.rootWindowInsets
        val bars = LinkedHashMap<String, Rect>()
        fun edges(name: String, i: android.graphics.Insets) {
            if (i.top > 0) bars["$name top"] = Rect(0, 0, whole.width(), i.top)
            if (i.bottom > 0) bars["$name bottom"] = Rect(0, whole.height() - i.bottom, whole.width(), whole.height())
            if (i.left > 0) bars["$name left"] = Rect(0, 0, i.left, whole.height())
            if (i.right > 0) bars["$name right"] = Rect(whole.width() - i.right, 0, whole.width(), whole.height())
        }
        edges("system bar", insets.getInsets(WindowInsets.Type.systemBars()))
        edges("cutout", insets.getInsets(WindowInsets.Type.displayCutout()))
        val ids = mapOf(
            "the time" to androidx.media3.ui.R.id.exo_time, "the timeline" to androidx.media3.ui.R.id.exo_progress,
            "the full screen button" to androidx.media3.ui.R.id.exo_fullscreen,
        )
        val controls = ids.mapNotNull { (n, id) -> pv.findViewById<View>(id)?.takeIf { it.isShown }?.let { n to place(it) } }.toMap()
        val dark = all(pv).filter { it.isShown && it.background != null && it.width > whole.width() / 2 }
            .map { "${runCatching { it.resources.getResourceEntryName(it.id) }.getOrDefault(it.javaClass.simpleName)} ${place(it).toShortString()} ${(it.background as? android.graphics.drawable.ColorDrawable)?.let { c -> hex(c.color) } ?: it.background.javaClass.simpleName}" }
        return Measured(place(pv), place(pv.findViewById(androidx.media3.ui.R.id.exo_content_frame)), place(pv.findViewById(androidx.media3.ui.R.id.exo_play_pause)), controls, bars, dark)
    }

    private fun place(v: View): Rect { val at = IntArray(2); v.getLocationOnScreen(at); return Rect(at[0], at[1], at[0] + v.width, at[1] + v.height) }
    private fun hex(c: Int) = "#%08x".format(c)
    /** The clips are #30D060; the way there and back through the codec moves it a little. */
    private fun isVideo(c: Int) = Color.green(c) in 180..235 && Color.red(c) in 20..85 && Color.blue(c) in 65..130

    // ------------------------------------------------------------------ driving

    private fun open(clip: String) {
        val file = File(ctx.cacheDir, "solid_$clip.mp4")
        instr.context.assets.open("solid_$clip.mp4").use { i -> file.outputStream().use { i.copyTo(it) } }
        scenario = ActivityScenario.launch(Intent(ctx, PlayerActivity::class.java)
            .putExtra("com.zinccast.app.player.URL", file.toURI().toString()).putExtra("com.zinccast.app.player.TITLE", "Test"))
        waitFor("the clip") { on { a -> playerView(a).player.let { it != null && it.playbackState == Player.STATE_READY && it.duration != C.TIME_UNSET && it.videoSize.width > 0 } } }
        // Paused only once it really plays: a pause before the first picture, followed at once by a
        // turn, left the screen black in 2 of 26 runs (DL-40), which says nothing about the edges.
        waitFor("moving pictures") { on { a -> playerView(a).player!!.currentPosition >= 300 } }
        on { a -> playerView(a).player!!.playWhenReady = false }
    }

    private fun turn(landscape: Boolean) {
        on { it.requestedOrientation = if (landscape) ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE else ActivityInfo.SCREEN_ORIENTATION_PORTRAIT }
        waitFor("the turn") { on { a -> playerView(a).let { it.width > it.height == landscape && !it.isLayoutRequested } } }
        Thread.sleep(700)
    }

    private fun fullscreen(on: Boolean) {
        val shown = on { a -> a.window.decorView.rootWindowInsets.isVisible(WindowInsets.Type.navigationBars()) }
        if (shown == !on) return
        controls(true)
        on { a -> playerView(a).findViewById<View>(androidx.media3.ui.R.id.exo_fullscreen).performClick() }
        waitFor("the bars") { on { a -> a.window.decorView.rootWindowInsets.isVisible(WindowInsets.Type.navigationBars()) } == !on }
        Thread.sleep(500)
    }

    private fun controls(shown: Boolean) {
        on { a -> playerView(a).let { if (shown) it.showController() else it.hideController() } }
        Thread.sleep(900) // the fade
        waitFor("controls=$shown") { on { a -> playerView(a).let { if (shown) it.isControllerFullyVisible else !it.findViewById<View>(androidx.media3.ui.R.id.exo_controller).isShown } } }
        Thread.sleep(200)
    }

    private fun pictureSize(label: String) {
        controls(true)
        on { a -> all(a.window.decorView).first { it.contentDescription == "More options" }.performClick() }
        for (name in listOf("Picture size", label)) waitFor("'$name' in the sheet") {
            var done = false
            instr.runOnMainSync {
                val v = android.view.inspector.WindowInspector.getGlobalWindowViews().reversed()
                    .firstOrNull { w -> all(w).none { it is PlayerView } && all(w).any { it is TextView && it.isShown && it.text.toString() == name } }
                    ?.let { w -> all(w).first { it is TextView && it.isShown && it.text.toString() == name } }
                if (v != null) done = generateSequence(v) { it.parent as? View }.first { it.isClickable }.performClick()
            }
            done
        }
        Thread.sleep(600)
        waitFor("the sheet to close") { on { it.hasWindowFocus() } }
    }

    private fun navigation(kind: String) {
        shell("cmd overlay enable-exclusive --category com.android.internal.systemui.navbar.$kind")
        val mode = if (kind == "gestural") "2" else "0"
        waitFor("$kind navigation") { shell("settings get secure navigation_mode").trim() == mode }
        Thread.sleep(3_000) // SystemUI builds its bars again
    }

    private fun cutout(on: Boolean) {
        shell("cmd overlay ${if (on) "enable" else "disable"} com.android.internal.display.cutout.emulation.tall")
        Thread.sleep(2_000)
    }

    private fun shell(command: String): String =
        ParcelFileDescriptor.AutoCloseInputStream(instr.uiAutomation.executeShellCommand(command)).use { String(it.readBytes()) }

    private fun <T> on(f: (PlayerActivity) -> T): T {
        var r: Result<T>? = null
        scenario!!.onActivity { a -> r = runCatching { f(a) } }
        return r!!.getOrThrow()
    }

    private fun waitFor(what: String, ms: Long = 20_000, cond: () -> Boolean) {
        val end = SystemClock.elapsedRealtime() + ms
        while (SystemClock.elapsedRealtime() < end) { if (cond()) return; Thread.sleep(50) }
        throw AssertionError("timed out waiting for $what on Android ${Build.VERSION.RELEASE}; so far ${problems.size} problems: $problems")
    }

    /** In the log at once, whether the test passes or not (code 1: nothing finished). */
    private fun report(key: String, text: String) = instr.sendStatus(1, Bundle().apply { putString(key, text) })

    /** Small enough for the log, large enough to see a strip. */
    private fun picture(b: Bitmap): String {
        val scale = 360f / maxOf(b.width, b.height)
        val small = Bitmap.createScaledBitmap(b, (b.width * scale).toInt(), (b.height * scale).toInt(), true)
        return Base64.encodeToString(ByteArrayOutputStream().also { small.compress(Bitmap.CompressFormat.JPEG, 60, it) }.toByteArray(), Base64.NO_WRAP)
    }

    private fun all(v: View): List<View> = listOf(v) + if (v is ViewGroup) (0 until v.childCount).flatMap { all(v.getChildAt(it)) } else emptyList()
    private fun playerView(a: PlayerActivity) = all(a.window.decorView).first { it is PlayerView } as PlayerView
}
