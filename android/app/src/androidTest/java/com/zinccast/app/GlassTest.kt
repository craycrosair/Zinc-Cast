package com.zinccast.app

import android.app.Activity
import android.content.Context
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.view.PixelCopy
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.zinccast.app.ui.kit.GlassBudget
import com.zinccast.app.ui.kit.GlassFrame
import com.zinccast.app.ui.kit.GlassMaterial
import com.zinccast.app.ui.kit.ZincGlass
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.math.pow

/** Text on glass can be read whatever is behind it, as drawn on this device. */
@RunWith(AndroidJUnit4::class)
class GlassTest {

    @After fun forget() = androidx.test.platform.app.InstrumentationRegistry.getInstrumentation().runOnMainSync { GlassBudget.reset() }

    private class Behind(ctx: Context, val paint: (Canvas, View) -> Unit) : View(ctx) {
        override fun onDraw(canvas: Canvas) = paint(canvas, this)
    }

    private val stripes = { c: Canvas, v: View ->
        val p = Paint()
        for (i in 0..v.width / 16) { p.color = if (i % 2 == 0) Color.WHITE else Color.RED; c.drawRect(i * 16f, 0f, i * 16f + 16f, v.height.toFloat(), p) }
    }

    @Test fun textOnGlassKeepsItsContrast() {
        assumeTrue(Build.VERSION.SDK_INT >= Build.VERSION_CODES.S)
        val backs: Map<String, (Canvas, View) -> Unit> = mapOf(
            "white" to { c, _ -> c.drawColor(Color.WHITE) },
            "black" to { c, _ -> c.drawColor(Color.BLACK) },
            "ember" to { c, _ -> c.drawColor(0xFFF18250.toInt()) },
            "stripes" to stripes,
        )
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            val worst = ArrayList<String>()
            for (level in listOf(ZincGlass.Level.LIQUID, ZincGlass.Level.FROSTED, ZincGlass.Level.SOLID)) for (night in listOf(true, false)) for ((name, paint) in backs) {
                val shot = draw(scenario, level, night, paint)
                for (text in listOf(R.color.zinc_text_primary, R.color.zinc_text_secondary_glass)) {
                    val color = colorOf(scenario, night, text)
                    // The middle, where the words are; the rim only bends.
                    val low = (shot.width / 5 until shot.width * 4 / 5 step 3).flatMap { x -> (shot.height / 4 until shot.height * 3 / 4 step 3).map { y -> contrast(color, shot.getPixel(x, y)) } }.min()
                    if (low < 4.5) worst += "$level ${if (night) "dark" else "light"} over $name: ${"%.2f".format(low)}"
                }
            }
            assertEquals(emptyList<String>(), worst)
        }
    }

    /** The rim bends: straight stripes behind aren't straight at the edge of liquid glass. */
    @Test fun liquidGlassBendsWhatIsBehindItsRim() {
        assumeTrue(Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU)
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            // Wide enough to be there after the blur.
            val bars = { c: Canvas, v: View ->
                val w = 48 * v.resources.displayMetrics.density; val p = Paint().apply { color = Color.WHITE }
                c.drawColor(Color.BLACK)
                for (i in 0..(v.width / w).toInt() step 2) c.drawRect(i * w, 0f, i * w + w, v.height.toFloat(), p)
            }
            val shot = draw(scenario, ZincGlass.Level.LIQUID, true, bars)
            fun row(y: Int) = (shot.width / 4 until shot.width * 3 / 4).map { Color.green(shot.getPixel(it, y)) }
            val side = (1 until shot.width / 6).map { Color.green(shot.getPixel(it, shot.height / 2)) }
            row(shot.height / 2).let { assertTrue("something shows through: ${it.min()} to ${it.max()}", it.max() - it.min() > 20) }
            assertTrue("the edge is lit or bent", side.max() - side.min() > 4)
        }
    }

    @Test fun slowGlassTakesAStepBack() {
        val instr = androidx.test.platform.app.InstrumentationRegistry.getInstrumentation()
        instr.runOnMainSync {
            val ctx = instr.targetContext
            GlassBudget.reset(ZincGlass.Level.LIQUID)
            var now = 1_000_000_000L
            repeat(100) { now += 16_000_000L; GlassBudget.drew(ctx, now) }
            assertEquals(ZincGlass.Level.LIQUID, GlassBudget.limit(ctx))
            repeat(50) { now += 60_000_000L; GlassBudget.drew(ctx, now) }
            assertEquals(ZincGlass.Level.FROSTED, GlassBudget.limit(ctx))
            repeat(100) { now += 60_000_000L; GlassBudget.drew(ctx, now) }
            assertEquals(ZincGlass.Level.SOLID, GlassBudget.limit(ctx))
        }
    }

    private fun themed(a: Activity, night: Boolean): Context = a.createConfigurationContext(Configuration(a.resources.configuration).apply {
        uiMode = (uiMode and Configuration.UI_MODE_NIGHT_MASK.inv()) or if (night) Configuration.UI_MODE_NIGHT_YES else Configuration.UI_MODE_NIGHT_NO
    })

    private fun colorOf(s: ActivityScenario<MainActivity>, night: Boolean, res: Int): Int {
        var c = 0
        s.onActivity { c = themed(it, night).getColor(res) }
        return c
    }

    private fun draw(s: ActivityScenario<MainActivity>, level: ZincGlass.Level, night: Boolean, paint: (Canvas, View) -> Unit): Bitmap {
        val drawn = CountDownLatch(1)
        lateinit var shot: Bitmap
        lateinit var host: FrameLayout
        s.onActivity { a ->
            GlassBudget.reset(level)
            val ctx = themed(a, night)
            host = FrameLayout(ctx)
            val behind = Behind(ctx, paint)
            host.addView(behind, FrameLayout.LayoutParams(-1, -1))
            val d = a.resources.displayMetrics.density
            val glass = GlassFrame(ctx, GlassMaterial.CHROME, 24f)
            glass.setBackdrop(behind)
            host.addView(glass, FrameLayout.LayoutParams((220 * d).toInt(), (56 * d).toInt()).apply { leftMargin = (40 * d).toInt(); topMargin = (200 * d).toInt() })
            (a.window.decorView as ViewGroup).addView(host, ViewGroup.LayoutParams(-1, -1))
            host.elevation = 100 * d
            host.postDelayed({
                val at = IntArray(2); glass.getLocationInWindow(at)
                shot = Bitmap.createBitmap(glass.width, glass.height, Bitmap.Config.ARGB_8888)
                PixelCopy.request(a.window, Rect(at[0], at[1], at[0] + glass.width, at[1] + glass.height), shot, { drawn.countDown() }, Handler(Looper.getMainLooper()))
            }, 400)
        }
        assertTrue(drawn.await(20, TimeUnit.SECONDS))
        s.onActivity { (it.window.decorView as ViewGroup).removeView(host) }
        return shot
    }

    private fun light(c: Int): Double {
        fun f(v: Int) = (v / 255.0).let { if (it <= 0.03928) it / 12.92 else ((it + 0.055) / 1.055).pow(2.4) }
        return 0.2126 * f(Color.red(c)) + 0.7152 * f(Color.green(c)) + 0.0722 * f(Color.blue(c))
    }

    private fun contrast(a: Int, b: Int): Double { val x = light(a); val y = light(b); return (maxOf(x, y) + 0.05) / (minOf(x, y) + 0.05) }
}
