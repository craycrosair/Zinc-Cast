package com.zinccast.app

import android.app.ActivityManager
import android.os.SystemClock
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.zinccast.app.media.LocalCastService
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/** The service that keeps casting alive, begun and ended as fast as casts can be. */
@RunWith(AndroidJUnit4::class)
class LocalCastServiceTest {
    private val instr = InstrumentationRegistry.getInstrumentation()
    private val ctx = instr.targetContext

    /** Android ends the app when a foreground service is stopped before it has begun; this test would end with it. */
    @Test fun aCastThatIsOverAtOnceEndsNothingElse() {
        ActivityScenario.launch(MainActivity::class.java).use {
            waitFor("the app") { (ctx.applicationContext as ZincApplication).isEngineReady }
            instr.runOnMainSync { LocalCastService.start(ctx, null); LocalCastService.stop(ctx) }
            waitFor("it to stop itself") { !running() }
            Thread.sleep(2_000)

            // Begun, given up and begun again in one go: it is there.
            instr.runOnMainSync { LocalCastService.start(ctx, null); LocalCastService.stop(ctx); LocalCastService.start(ctx, null) }
            waitFor("the second one") { running() }
            // Ended and begun again.
            instr.runOnMainSync { LocalCastService.stop(ctx); LocalCastService.start(ctx, null) }
            Thread.sleep(2_000)
            waitFor("the third one") { running() }
            instr.runOnMainSync { LocalCastService.stop(ctx) }
            waitFor("the end") { !running() }
            Thread.sleep(2_000)
        }
        assertTrue(!running())
    }

    @Suppress("DEPRECATION") // one's own services are still told
    private fun running() = ctx.getSystemService(ActivityManager::class.java).getRunningServices(50).any { it.service.className == LocalCastService::class.java.name }

    private fun waitFor(what: String, ms: Long = 20_000, cond: () -> Boolean) {
        val end = SystemClock.elapsedRealtime() + ms
        while (SystemClock.elapsedRealtime() < end) { if (cond()) return; Thread.sleep(50) }
        throw AssertionError("timed out waiting for $what")
    }
}
