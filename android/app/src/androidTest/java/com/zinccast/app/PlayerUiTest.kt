package com.zinccast.app

import android.app.Activity
import android.content.Intent
import android.content.pm.ActivityInfo
import android.graphics.Bitmap
import android.media.AudioManager
import android.os.SystemClock
import android.util.Log
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.TextView
import androidx.media3.common.Player
import androidx.media3.ui.PlayerView
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.zinccast.app.player.ChannelQueue
import com.zinccast.app.player.PlaybackRequest
import com.zinccast.app.player.PlayerActivity
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/**
 * The real [PlayerActivity] on the device, driven through its own views (by accessibility label,
 * as TalkBack would) and real key events. Uses the sample files pushed to `files/samples/`
 * (see docs/ZINC_CAST_PLAYBACK_RELIABILITY.md) and, for channel tests, live public streams.
 * Screenshots land in `Android/data/com.zinccast.app/files/ui/`.
 */
@RunWith(AndroidJUnit4::class)
class PlayerUiTest {
    private val instr = InstrumentationRegistry.getInstrumentation()
    private val ctx = instr.targetContext
    private val samples = File(ctx.filesDir, "samples")
    private val shots = File(ctx.getExternalFilesDir(null), "ui").apply { mkdirs() }
    private val audio = ctx.getSystemService(AudioManager::class.java)

    private fun intent(url: String, title: String) = Intent(ctx, PlayerActivity::class.java)
        .putExtra("com.zinccast.app.player.URL", url).putExtra("com.zinccast.app.player.TITLE", title)

    private fun <T> on(s: ActivityScenario<PlayerActivity>, f: (PlayerActivity) -> T): T {
        var r: Any? = null
        s.onActivity { r = f(it) }
        @Suppress("UNCHECKED_CAST") return r as T
    }

    private fun byLabel(a: Activity, label: String): View {
        val out = ArrayList<View>()
        a.window.decorView.findViewsWithText(out, label, View.FIND_VIEWS_WITH_CONTENT_DESCRIPTION)
        return out.firstOrNull { it.isShown } ?: out.firstOrNull() ?: error("no view labelled '$label'")
    }

    private fun texts(a: Activity): List<String> {
        val l = ArrayList<String>()
        fun walk(v: View) { if (v is TextView && v.isShown && v.text.isNotEmpty()) l += v.text.toString(); if (v is ViewGroup) for (i in 0 until v.childCount) walk(v.getChildAt(i)) }
        walk(a.window.decorView); return l
    }

    private fun player(a: Activity): Player {
        fun find(v: View): PlayerView? = v as? PlayerView ?: (v as? ViewGroup)?.let { g -> (0 until g.childCount).firstNotNullOfOrNull { find(g.getChildAt(it)) } }
        return find(a.window.decorView)!!.player!!
    }

    private fun waitUntil(ms: Long, cond: () -> Boolean): Boolean {
        val end = SystemClock.elapsedRealtime() + ms
        while (SystemClock.elapsedRealtime() < end) { if (cond()) return true; Thread.sleep(100) }
        return false
    }

    private fun shot(name: String) {
        Thread.sleep(400)
        val b: Bitmap = instr.uiAutomation.takeScreenshot() ?: return
        File(shots, "$name.png").outputStream().use { b.compress(Bitmap.CompressFormat.PNG, 90, it) }
    }

    private fun record(name: String, o: JSONObject) = Log.i("ZincUiTest", "$name ${o}")

    private fun click(s: ActivityScenario<PlayerActivity>, label: String) = on(s) { byLabel(it, label).performClick() }

    @Test fun brightnessIsWindowOnlyAndEndsWithThePlayer() {
        val systemBefore = android.provider.Settings.System.getInt(ctx.contentResolver, android.provider.Settings.System.SCREEN_BRIGHTNESS)
        val s = ActivityScenario.launch<PlayerActivity>(intent("file://${samples}/test2.mkv", "Brightness test"))
        waitUntil(10_000) { on(s) { player(it).playbackState == Player.STATE_READY } }
        assertEquals(WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE, on(s) { it.window.attributes.screenBrightness }, 0f)
        click(s, "Brightness")
        repeat(3) { click(s, "Decrease") }
        val lowered = on(s) { it.window.attributes.screenBrightness }
        assertTrue("override set: $lowered", lowered in 0f..1f)
        shot("brightness-panel")
        // Survives rotation.
        on(s) { it.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_PORTRAIT }
        Thread.sleep(1500)
        assertEquals(lowered, on(s) { it.window.attributes.screenBrightness }, 0.001f)
        // "Use system" returns to the system behaviour.
        click(s, "Return brightness to the system setting")
        assertEquals(WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE, on(s) { it.window.attributes.screenBrightness }, 0f)
        click(s, "Increase")
        s.close()
        val systemAfter = android.provider.Settings.System.getInt(ctx.contentResolver, android.provider.Settings.System.SCREEN_BRIGHTNESS)
        assertEquals("system brightness setting is never written", systemBefore, systemAfter)
        record("brightness", JSONObject().put("lowered", lowered).put("systemBefore", systemBefore).put("systemAfter", systemAfter))
    }

    @Test fun volumeButtonsHardwareKeysAndMute() {
        val s = ActivityScenario.launch<PlayerActivity>(intent("file://${samples}/test2.mkv", "Volume test"))
        waitUntil(10_000) { on(s) { player(it).isPlaying } }
        val max = audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC)
        audio.setStreamVolume(AudioManager.STREAM_MUSIC, max / 2, 0)
        click(s, "Volume")
        click(s, "Increase")
        assertEquals(max / 2 + 1, audio.getStreamVolume(AudioManager.STREAM_MUSIC))
        shot("volume-panel")
        // Hardware key: media stream, also while paused.
        on(s) { player(it).pause() }
        instr.sendKeyDownUpSync(KeyEvent.KEYCODE_VOLUME_DOWN)
        Thread.sleep(500)
        assertEquals(max / 2, audio.getStreamVolume(AudioManager.STREAM_MUSIC))
        on(s) { player(it).play() }
        // Mute is the player's own volume; the phone's volume is untouched.
        click(s, "Mute video")
        assertEquals(0f, on(s) { player(it).volume }, 0f)
        assertEquals(max / 2, audio.getStreamVolume(AudioManager.STREAM_MUSIC))
        // Mute survives rotation (activity keeps it; a new player gets it).
        on(s) { it.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE }
        Thread.sleep(1500)
        assertEquals(0f, on(s) { player(it).volume }, 0f)
        click(s, "Unmute video")
        assertEquals(1f, on(s) { player(it).volume }, 0f)
        s.close()
        record("volume", JSONObject().put("max", max).put("after", audio.getStreamVolume(AudioManager.STREAM_MUSIC)))
    }

    /** The audit's headline MKV defect: a cue-less file had no skip controls and a dead timeline. */
    @Test fun cuelessMkvSeeksSkipsAndHasChapters() {
        val s = ActivityScenario.launch<PlayerActivity>(intent("file://${samples}/test6_chapters.mkv", "Cue-less MKV"))
        assertTrue("ready", waitUntil(15_000) { on(s) { player(it).playbackState == Player.STATE_READY } })
        val seekable = on(s) { player(it).isCurrentMediaItemSeekable }
        val dur = on(s) { player(it).duration }
        assertTrue("seekable now", seekable)
        // Visible ±10 s controls do something.
        on(s) { player(it).seekTo(30_000) }
        waitUntil(5_000) { on(s) { player(it).playbackState == Player.STATE_READY } }
        click(s, "Back 10 seconds")
        waitUntil(5_000) { on(s) { player(it).playbackState == Player.STATE_READY } }
        val afterBack = on(s) { player(it).currentPosition }
        assertTrue("back 10 s from 30 s: $afterBack", afterBack in 18_000..23_000)
        // Pause, seek, resume.
        on(s) { player(it).pause(); player(it).seekTo(60_000) }
        waitUntil(5_000) { on(s) { player(it).playbackState == Player.STATE_READY } }
        on(s) { player(it).play() }
        Thread.sleep(1500)
        val resumed = on(s) { player(it).currentPosition }
        assertTrue("resumed after paused seek: $resumed", resumed in 60_500..64_000)
        // Chapters: next/previous buttons and the list.
        on(s) { player(it).seekTo(5_000) }
        waitUntil(5_000) { on(s) { player(it).playbackState == Player.STATE_READY } }
        on(s) { it.window.decorView.findViewById<View>(androidx.media3.ui.R.id.exo_next).performClick() }
        waitUntil(5_000) { on(s) { player(it).playbackState == Player.STATE_READY } }
        val chapter2 = on(s) { player(it).currentPosition }
        assertTrue("next chapter → 20 s: $chapter2", chapter2 in 19_500..22_000)
        assertEquals("Next chapter", on(s) { it.window.decorView.findViewById<View>(androidx.media3.ui.R.id.exo_next).contentDescription })
        on(s) { byLabel(it, "Chapters").visibility }.let { assertEquals(View.VISIBLE, it) }
        shot("mkv-cueless-controls")
        // Rotation keeps the position (no restart).
        val beforeRotate = on(s) { player(it).currentPosition }
        on(s) { it.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE }
        Thread.sleep(2000)
        val afterRotate = on(s) { player(it).currentPosition }
        assertTrue("rotation kept position $beforeRotate → $afterRotate", afterRotate >= beforeRotate)
        shot("mkv-landscape")
        s.close()
        record("mkv", JSONObject().put("seekable", seekable).put("durationMs", dur).put("afterBack", afterBack)
            .put("resumed", resumed).put("chapter2", chapter2).put("rotate", "$beforeRotate->$afterRotate"))
    }

    @Test fun fullscreenToggle() {
        val s = ActivityScenario.launch<PlayerActivity>(intent("file://${samples}/test2.mkv", "Fullscreen test"))
        waitUntil(10_000) { on(s) { player(it).playbackState == Player.STATE_READY } }
        on(s) { it.window.decorView.findViewById<View>(androidx.media3.ui.R.id.exo_fullscreen).performClick() }
        Thread.sleep(1500)
        val o1 = on(s) { it.requestedOrientation }
        shot("not-fullscreen")
        on(s) { it.window.decorView.findViewById<View>(androidx.media3.ui.R.id.exo_fullscreen).performClick() }
        Thread.sleep(1500)
        val o2 = on(s) { it.requestedOrientation }
        assertNotEquals(o1, o2)
        assertEquals(ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE, o2)
        assertTrue(on(s) { player(it).playbackState } != Player.STATE_IDLE)
        s.close()
    }

    /** A dead channel explains itself; Next channel works from the error; no stale session. */
    @Test fun failingChannelThenNextChannel() {
        // Harvest TV (1080p) answered HTTP 404 on 2026-11-19; Asianet News played.
        val dead = PlaybackRequest(HARVEST_TV, "Harvest TV (dead link)", null)
        val alive = PlaybackRequest(ASIANET_NEWS, "Asianet News", null)
        ChannelQueue.pending = ChannelQueue(listOf(dead, alive), 0)
        val s = ActivityScenario.launch<PlayerActivity>(intent(dead.url, dead.title!!).putExtra("com.zinccast.app.player.QUEUE", true))
        val shown = waitUntil(30_000) { on(s) { texts(it).any { t -> t.contains("HTTP 404") || t.contains("couldn't be found") || t.contains("Couldn't connect") } } }
        val msg = on(s) { texts(it).joinToString(" | ") }
        shot("channel-error")
        assertTrue("error text: $msg", shown)
        on(s) { a -> ArrayList<View>().also { a.window.decorView.findViewsWithText(it, "Next channel", View.FIND_VIEWS_WITH_TEXT) }.first().performClick() }
        val played = waitUntil(30_000) { on(s) { player(it).isPlaying } }
        shot("channel-next-playing")
        val title = on(s) { texts(it).firstOrNull { t -> t == "Asianet News" } }
        s.close()
        record("channel", JSONObject().put("errorText", msg).put("nextPlayed", played).put("title", title))
        assertTrue("next channel plays after a failed one", played)
    }

    companion object {
        // From iptv-org mal.m3u on 2026-11-19 (public playlist entries).
        const val ASIANET_NEWS = "https://amg13737-amg13737c1-amgplt0016.playout.now3.amagi.tv/playlist/amg13737-amg13737c1-amgplt0016/playlist.m3u8"
        const val HARVEST_TV = "https://mumbai-edge.smartplaytv.in/HarvestTV/index.m3u8"
    }
}
