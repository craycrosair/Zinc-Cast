package com.zinccast.app

import android.Manifest
import android.content.ContentValues
import android.graphics.Bitmap
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import android.provider.MediaStore
import android.util.Base64
import android.view.View
import android.view.ViewGroup
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.zinccast.app.core.LocalTrack
import com.zinccast.app.core.queue.QueueKind
import com.zinccast.app.core.queue.QueueOps
import com.zinccast.app.media.MusicPlayback
import com.zinccast.app.media.MusicUiState.Phase
import com.zinccast.app.ui.components.MiniPlayerView
import com.zinccast.app.ui.navigation.NavigationManager
import com.zinccast.app.ui.navigation.Screen
import com.zinccast.app.ui.screens.MusicScreen
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** The music bar at the bottom of the real app: there while a song plays, gone otherwise. */
@RunWith(AndroidJUnit4::class)
class MusicBarTest {
    private val instr = InstrumentationRegistry.getInstrumentation()
    private val ctx = instr.targetContext
    private val app = ctx.applicationContext as ZincApplication
    private lateinit var scenario: ActivityScenario<MainActivity>
    private lateinit var song: Uri

    @Before fun start() {
        app.prefs.coachmarkDone = true
        if (Build.VERSION.SDK_INT >= 33) for (p in listOf(Manifest.permission.POST_NOTIFICATIONS, Manifest.permission.READ_MEDIA_AUDIO))
            instr.uiAutomation.grantRuntimePermission(ctx.packageName, p)
        ParcelFileDescriptor.AutoCloseInputStream(instr.uiAutomation.executeShellCommand("input keyevent KEYCODE_WAKEUP")).use { it.readBytes() }
        song = ctx.contentResolver.insert(MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, ContentValues().apply {
            put(MediaStore.Audio.Media.DISPLAY_NAME, "Aeroplane_${SystemClock.elapsedRealtime()}.wav")
            put(MediaStore.Audio.Media.MIME_TYPE, "audio/x-wav")
            put(MediaStore.Audio.Media.RELATIVE_PATH, "Music")
        })!!
        ctx.contentResolver.openOutputStream(song)!!.use { out ->
            val data = SECONDS * RATE
            out.write(ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN)
                .put("RIFF".toByteArray()).putInt(36 + data).put("WAVEfmt ".toByteArray()).putInt(16)
                .putShort(1).putShort(1).putInt(RATE).putInt(RATE).putShort(1).putShort(8)
                .put("data".toByteArray()).putInt(data).array())
            out.write(ByteArray(data) { 0x80.toByte() })
        }
        open()
    }

    @After fun stop() {
        runCatching { instr.runOnMainSync { if (MusicPlayback.state.value.phase == Phase.PLAYING) MusicPlayback.togglePlayPause(ctx) } }
        runCatching { runBlocking { app.queues.store(QueueKind.MUSIC).updateAwait { QueueOps.clear(it) } } }
        runCatching { scenario.close() }
        runCatching { ctx.contentResolver.delete(song, null, null) }
    }

    @Test fun theBarIsThereOnlyWhileMusicPlays() {
        assertFalse("no music, no bar", bar())
        val empty = triggerRow()

        play()
        waitFor("the bar with the song") { phase() == Phase.PLAYING && bar() }
        picture("playing")

        // Paused: a moment to play on, then the space goes back to the screen.
        toggle()
        waitFor("the pause") { phase() == Phase.PAUSED }
        assertTrue("still there right after the press", bar())
        waitFor("the bar to go", 15_000) { !bar() }
        waitFor("the TV pill and the round button to close the gap") { triggerRow() == empty }
        picture("paused")

        // The song waits on the Music screen.
        main { a -> (field(a, "navigation") as NavigationManager).navigateTo(Screen.MUSIC) }
        waitFor("the song on the Music screen") { shown("Resume music") }
        picture("music-screen")
        main { a -> all(a.window.decorView).first { it.isShown && it.contentDescription == "Resume music" }.performClick() }
        waitFor("it to play on, in the bar") { phase() == Phase.PLAYING && bar() && !shown("Resume music") }

        // Paused, and the screen made anew: a song from before doesn't bring the bar back.
        toggle()
        waitFor("the second pause") { phase() == Phase.PAUSED }
        scenario.close()
        open()
        assertFalse("an earlier song", bar())
        main { a -> (field(a, "navigation") as NavigationManager).navigateTo(Screen.MUSIC) }
        waitFor("the earlier song on the Music screen") { shown("Resume music") }
    }

    @Test fun aShortInterruptionLeavesTheBarAlone() {
        play()
        waitFor("the bar") { phase() == Phase.PLAYING && bar() }
        toggle()
        waitFor("the pause") { phase() == Phase.PAUSED }
        val until = SystemClock.elapsedRealtime() + 3_000
        while (SystemClock.elapsedRealtime() < until) { assertTrue(bar()); Thread.sleep(50) }
        toggle()
        waitFor("it to play on") { phase() == Phase.PLAYING }
        Thread.sleep(9_000) // longer than a paused bar stays
        assertTrue(bar())
    }

    // ------------------------------------------------------------------ driving

    private fun open() {
        scenario = ActivityScenario.launch(MainActivity::class.java)
        waitFor("the app") { app.isEngineReady && main { a -> field(a, "ready") == true && a.hasWindowFocus() } }
        Thread.sleep(1_500)
    }

    private fun play() = instr.runOnMainSync {
        MusicPlayback.playTracks(ctx, listOf(LocalTrack(android.content.ContentUris.parseId(song), song.toString(), "Aeroplane", "Think Indie", 1, "Album", 1,
            SECONDS * 1_000L, 1, 2026, 0, 1, "audio/x-wav")), 0, false)
    }

    private fun toggle() = instr.runOnMainSync { MusicPlayback.togglePlayPause(ctx) }
    private fun phase() = MusicPlayback.state.value.phase
    private fun bar() = main { a -> all(a.window.decorView).first { it is MiniPlayerView }.isShown }
    private fun shown(name: String) = main { a -> all(a.window.decorView).any { it.isShown && it.contentDescription == name && inMusic(it) } }
    private fun inMusic(v: View): Boolean = generateSequence(v) { it.parent as? View }.any { it is MusicScreen }

    /** Where the bottom controls begin. */
    private fun triggerRow() = main { a -> (field(a, "stack") as View).height }

    /** A small copy in the log, so that a person can look at it. */
    private fun picture(name: String) {
        Thread.sleep(600)
        val full = instr.uiAutomation.takeScreenshot() ?: return
        val soft = full.copy(Bitmap.Config.ARGB_8888, false)
        val small = Bitmap.createScaledBitmap(soft, 360, 360 * soft.height / soft.width, true)
        val out = ByteArrayOutputStream()
        small.compress(Bitmap.CompressFormat.JPEG, 60, out)
        instr.sendStatus(0, Bundle().apply { putString("picture-$name", Base64.encodeToString(out.toByteArray(), Base64.NO_WRAP)) })
    }

    private fun field(a: MainActivity, name: String): Any? = MainActivity::class.java.getDeclaredField(name).apply { isAccessible = true }.get(a)
    private fun all(v: View): List<View> = listOf(v) + if (v is ViewGroup) (0 until v.childCount).flatMap { all(v.getChildAt(it)) } else emptyList()

    private fun <T> main(block: (MainActivity) -> T): T {
        var r: Result<T>? = null
        scenario.onActivity { a -> r = runCatching { block(a) } }
        return r!!.getOrThrow()
    }

    private fun waitFor(what: String, ms: Long = 30_000, cond: () -> Boolean) {
        val end = SystemClock.elapsedRealtime() + ms
        while (SystemClock.elapsedRealtime() < end) { if (runCatching(cond).getOrDefault(false)) return; Thread.sleep(50) }
        throw AssertionError("timed out waiting for $what; phase=${phase()} bar=${runCatching { bar() }.getOrNull()}")
    }

    private companion object { const val RATE = 8_000; const val SECONDS = 180 }
}
