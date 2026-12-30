package com.zinccast.app

import android.content.Intent
import android.os.SystemClock
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import androidx.media3.common.Player
import androidx.media3.ui.PlayerView
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.zinccast.app.player.ChannelQueue
import com.zinccast.app.player.PlaybackRequest
import com.zinccast.app.player.PlayerActivity
import org.junit.After
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/**
 * Channels that can't play, in the real player: it says so, stays open, and the next one plays. A fault
 * that closes the app ends this whole test run, which is what happened before 2026-12-30.
 */
@RunWith(AndroidJUnit4::class)
class DeadChannelTest {
    private val instr = InstrumentationRegistry.getInstrumentation()
    private val ctx = instr.targetContext
    private lateinit var scenario: ActivityScenario<PlayerActivity>

    @After fun tearDown() { if (::scenario.isInitialized) runCatching { scenario.close() } }

    /** A Smooth Streaming address: Media3 knows the kind, the app has no part that reads it. */
    @Test fun aKindOfStreamThatNobodyReadsIsSaidAndTheNextChannelPlays() {
        val good = File(ctx.cacheDir, "good.ts").apply { writeBytes(instr.context.assets.open("formats/mp2_900.ts").use { it.readBytes() }) }
        open("http://127.0.0.1:9/live.isml/manifest", "http://127.0.0.1:9/live.ism/Manifest", good.toURI().toString())
        waitFor("the message") { says("kind of stream") }
        press("Try again")
        Thread.sleep(500)
        waitFor("the message once more") { says("kind of stream") }
        press("Next channel")
        Thread.sleep(500)
        waitFor("the second one's message") { says("kind of stream") }
        press("Next channel")
        waitFor("the working channel") { on { player(it).isPlaying || player(it).playbackState == Player.STATE_ENDED } }
        assertTrue("no message over it", !says("kind of stream"))
        // From a channel that plays to one that can't, and again: the old one doesn't go on behind the message.
        on { player(it).seekToNext() }
        waitFor("the message after a working channel") { says("kind of stream") }
        assertTrue(on { player(it).currentMediaItem == null })
        press("Try again")
        Thread.sleep(500)
        assertTrue(says("kind of stream"))
    }

    private fun open(vararg urls: String) {
        ChannelQueue.pending = ChannelQueue(urls.mapIndexed { i, u -> PlaybackRequest(u, "Channel $i", null) }, 0)
        scenario = ActivityScenario.launch(Intent(ctx, PlayerActivity::class.java)
            .putExtra("com.zinccast.app.player.URL", urls[0]).putExtra("com.zinccast.app.player.TITLE", "Channel 0")
            .putExtra("com.zinccast.app.player.QUEUE", true))
    }

    private fun press(label: String) = on { a -> all(a.window.decorView).first { it is TextView && it.isShown && it.text.toString() == label }.performClick() }
    private fun says(words: String) = on { a -> all(a.window.decorView).any { it is TextView && it.isShown && words in it.text } }

    private fun <T> on(f: (PlayerActivity) -> T): T {
        var r: Result<T>? = null
        scenario.onActivity { a -> r = runCatching { f(a) } }
        return r!!.getOrThrow()
    }

    private fun waitFor(what: String, ms: Long = 15_000, cond: () -> Boolean) {
        val end = SystemClock.elapsedRealtime() + ms
        while (SystemClock.elapsedRealtime() < end) { if (cond()) return; Thread.sleep(50) }
        throw AssertionError("timed out waiting for $what; on the screen: " + on { a -> all(a.window.decorView).filter { it is TextView && it.isShown }.map { (it as TextView).text } })
    }

    private fun all(v: View): List<View> = listOf(v) + if (v is ViewGroup) (0 until v.childCount).flatMap { all(v.getChildAt(it)) } else emptyList()
    private fun player(a: PlayerActivity): Player = (all(a.window.decorView).first { it is PlayerView } as PlayerView).player!!
}
