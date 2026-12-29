package com.zinccast.app

import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.SystemClock
import android.provider.MediaStore
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import androidx.lifecycle.Lifecycle
import androidx.media3.common.Player
import androidx.media3.ui.PlayerView
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.zinccast.app.cast.FilmTracks
import com.zinccast.app.core.queue.QueueItem
import com.zinccast.app.core.queue.QueueKind
import com.zinccast.app.core.queue.QueueOps
import com.zinccast.app.player.ItemMemory
import com.zinccast.app.player.MatroskaIndex
import com.zinccast.app.player.PlaybackKeys
import com.zinccast.app.player.PlaybackMemory
import com.zinccast.app.player.PlayerActivity
import com.zinccast.app.player.SubtitleChoice
import com.zinccast.app.player.TrackOptions
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** "Resume or start over?" on the real [PlayerActivity], and what it remembers of a video. */
@RunWith(AndroidJUnit4::class)
class ResumeTest {
    private val instr = InstrumentationRegistry.getInstrumentation()
    private val ctx: Context = instr.targetContext
    private val app = ctx.applicationContext as ZincApplication
    private val memory = PlaybackMemory.shared(ctx)
    private val one = File(ctx.cacheDir, "one.wav")
    private val two = File(ctx.cacheDir, "two.wav")
    private lateinit var scenario: ActivityScenario<PlayerActivity>

    @Before fun setUp() {
        memory.apply { load(); clear(); restoreLanguages(emptyList(), null) }
        for (f in listOf(one, two)) if (f.length() != 44L + LENGTH_S * RATE) writeWav(f)
    }

    @After fun tearDown() {
        if (::scenario.isInitialized) runCatching { scenario.close() }
        Thread.sleep(1_000) // the closed player writes its place down in its own time: not into the next test
        memory.clear()
    }

    @Test fun aVideoNeverSeenJustPlays() {
        launch(one.url)
        waitFor("it to play") { on { player(it).isPlaying } }
        assertFalse(shown("Start over"))
    }

    @Test fun resumeGoesOnThereAndTheNewPlaceIsKept() {
        remember(one.url, 200_000)
        launch(one.url)
        waitFor("the question") { shown("You stopped at 3:20 of 10:00.") && shown("Resume from 3:20") && shown("Start over") }
        waitFor("the picture of that place") { on { player(it).playbackState == Player.STATE_READY && player(it).currentPosition == 200_000L } }
        assertFalse("it waits for the answer", on { player(it).playWhenReady })
        click("Resume from 3:20")
        waitFor("it to go on") { on { player(it).isPlaying && player(it).currentPosition in 200_000..215_000 } }
        on { player(it).seekTo(300_000) }
        // Without leaving the player: as if the app were killed right after.
        waitFor("the new place on the disk", 12_000) { (onDisk(one.url)?.positionMs ?: 0) > 300_000 }
    }

    /** On a phone held sideways too, as films are watched, nobody has to scroll to an answer. */
    @Test fun bothAnswersAreInSightSideways() {
        remember(one.url, 200_000)
        launch(one.url)
        waitFor("the question") { shown("Start over") }
        on { it.requestedOrientation = android.content.pm.ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE }
        waitFor("both answers whole") {
            sync {
                listOf("Resume from 3:20", "Start over").all { name ->
                    val v = views().first { named(it, name) }
                    val seen = android.graphics.Rect()
                    v.resources.configuration.orientation == android.content.res.Configuration.ORIENTATION_LANDSCAPE &&
                        v.getGlobalVisibleRect(seen) && seen.width() == v.width && seen.height() == v.height
                }
            }
        }
    }

    @Test fun startOverBeginsAtTheBeginning() {
        remember(one.url, 200_000)
        launch(one.url)
        click("Start over")
        waitFor("the beginning") { on { player(it).isPlaying && player(it).currentPosition in 1..10_000 } }
    }

    @Test fun closingTheQuestionLeavesTheVideoAndItsPlace() {
        remember(one.url, 200_000)
        launch(one.url)
        waitFor("the question") { shown("Start over") }
        click("Close")
        waitFor("the player to close") { scenario.state == Lifecycle.State.DESTROYED }
        // The disk still holds the place of the test before until the closed player has written this one.
        waitFor("its place on the disk") { onDisk(one.url)?.positionMs == 200_000L }
    }

    @Test fun theQuestionComesBackWithTheScreen() {
        remember(one.url, 200_000)
        launch(one.url)
        waitFor("the question") { shown("Start over") }
        scenario.moveToState(Lifecycle.State.CREATED)
        assertFalse("not over other apps", shown("Start over"))
        scenario.moveToState(Lifecycle.State.RESUMED)
        waitFor("the question again") { shown("Start over") }
        scenario.recreate()
        click("Resume from 3:20")
        waitFor("it to go on") { on { player(it).isPlaying && player(it).currentPosition in 200_000..215_000 } }
        scenario.recreate()
        waitFor("it to go on without a question") { on { player(it).isPlaying && player(it).currentPosition > 200_000 } }
        assertFalse(shown("Start over"))
    }

    @Test fun seenToTheEndItStartsAgainAsItWasSet() {
        memory.put(PlaybackKeys.of(one.url), ItemMemory(0, LENGTH_S * 1_000L, null, SubtitleChoice.Off, 0, 1))
        launch(one.url)
        waitFor("it to play") { on { player(it).isPlaying } }
        on { player(it).seekTo(LENGTH_S * 1_000L - 1_500) }
        waitFor("the end") { on { player(it).playbackState == Player.STATE_ENDED } }
        waitFor("the end on the disk") { onDisk(one.url)?.let { it.positionMs == 0L && it.finished } == true }
        assertEquals(SubtitleChoice.Off, onDisk(one.url)!!.subtitle)
        on { player(it).seekTo(60_000); player(it).play() }
        waitFor("started again: no longer one that is finished") { onDisk(one.url)?.let { it.positionMs >= 60_000 && !it.finished } == true }
    }

    @Test fun theNextInAQueueGoesOnWithoutAQuestion() {
        // A queue takes only files that the phone's library knows.
        val (first, second) = listOf(one, two).map { f ->
            ctx.contentResolver.insert(MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, ContentValues().apply {
                put(MediaStore.MediaColumns.DISPLAY_NAME, "resume_${SystemClock.elapsedRealtimeNanos()}.wav")
                put(MediaStore.MediaColumns.MIME_TYPE, "audio/x-wav")
            })!!.also { uri -> ctx.contentResolver.openOutputStream(uri)!!.use { out -> f.inputStream().use { it.copyTo(out) } } }.toString()
        }
        try {
            remember(second, 200_000)
            val store = app.queues.store(QueueKind.VIDEOS)
            runBlocking {
                store.awaitLoaded()
                store.updateAwait { q -> QueueOps.replaceAll(q, listOf(first, second).map { QueueItem(0, QueueKind.VIDEOS, it, "Test", "audio/x-wav", LENGTH_S * 1_000L, 0) }, 0) }
            }
            scenario = ActivityScenario.launch(Intent(ctx, PlayerActivity::class.java).putExtra("com.zinccast.app.player.QUEUE_KIND", QueueKind.VIDEOS.name))
            waitFor("the first") { on { player(it).isPlaying && player(it).currentMediaItem?.mediaId == first } }
            on { player(it).seekTo(LENGTH_S * 1_000L - 1_500) }
            waitFor("the second, where it was left") { on { player(it).isPlaying && player(it).currentMediaItem?.mediaId == second && player(it).currentPosition in 200_000..215_000 } }
            assertTrue("says so", shown("Resumed at 3:20"))
            assertFalse(shown("You stopped at 3:20 of 10:00."))
        } finally {
            for (u in listOf(first, second)) ctx.contentResolver.delete(Uri.parse(u), null, null)
        }
    }

    /** The remote and the player mean the same track by the same number, in both kinds of file. */
    @Test fun theTracksChosenForATvAreTheOnesOnThePhone() {
        for (name in listOf("tracks_700_1200.mkv", "tracks_700_1200.mp4")) {
            val file = File(ctx.cacheDir, name)
            instr.context.assets.open("formats/$name").use { i -> file.outputStream().use { i.copyTo(it) } }
            val film = MatroskaIndex.FileSource(file).use { FilmTracks.read(it)!! }
            val sound = film.sounds.last(); val text = film.subtitles.last()
            memory.put(PlaybackKeys.of(file.url), ItemMemory(0, 0, sound.language, SubtitleChoice.Embedded(text.language, text.title), 0, 1, "${sound.number}", "${text.number}"))
            launch(file.url)
            waitFor("the tracks of $name") {
                on { a ->
                    val t = player(a).currentTracks
                    TrackOptions.audio(t).singleOrNull { it.selected }?.id == "${sound.number}" && TrackOptions.text(t).singleOrNull { it.selected }?.id == "${text.number}"
                }
            }
            on { a ->
                val t = player(a).currentTracks
                assertEquals(film.sounds.map { "${it.number}" }, TrackOptions.audio(t).map { it.id })
                assertEquals(film.subtitles.map { "${it.number}" }, TrackOptions.text(t).map { it.id })
            }
            scenario.close()
            val kept = onDisk(file.url)!!
            assertEquals("${sound.number}" to "${text.number}", kept.audioId to kept.textId)
        }
    }

    // ------------------------------------------------------------------ helpers

    private val File.url get() = Uri.fromFile(this).toString()
    private fun remember(url: String, at: Long) = memory.put(PlaybackKeys.of(url), ItemMemory(at, LENGTH_S * 1_000L, null, null, 0, 1))
    /** As the next start of the app will read it. */
    private fun onDisk(url: String) = PlaybackMemory(File(ctx.filesDir, "playback_memory.json")).apply { load() }.get(PlaybackKeys.of(url))

    private fun launch(url: String) {
        scenario = ActivityScenario.launch(Intent(ctx, PlayerActivity::class.java)
            .putExtra("com.zinccast.app.player.URL", url).putExtra("com.zinccast.app.player.TITLE", "Test"))
    }

    private fun views() = android.view.inspector.WindowInspector.getGlobalWindowViews().reversed().flatMap(::all).filter { it.isShown }
    private fun named(v: View, name: String) = v.contentDescription == name || (v is TextView && v.text.toString() == name)
    private fun shown(name: String) = sync { views().any { named(it, name) } }

    private fun click(name: String) {
        waitFor("'$name'") {
            sync { views().firstOrNull { named(it, name) }?.let { v -> generateSequence(v) { it.parent as? View }.first { it.isClickable }.performClick() } == true }
        }
        instr.waitForIdleSync()
    }

    private fun all(v: View): List<View> = listOf(v) + if (v is ViewGroup) (0 until v.childCount).flatMap { all(v.getChildAt(it)) } else emptyList()
    private fun player(a: PlayerActivity): Player = (all(a.window.decorView).first { it is PlayerView } as PlayerView).player!!

    private fun <T> on(f: (PlayerActivity) -> T): T {
        var r: Result<T>? = null
        scenario.onActivity { a -> r = runCatching { f(a) } }
        return r!!.getOrThrow()
    }

    private fun <T> sync(f: () -> T): T {
        var r: Result<T>? = null
        instr.runOnMainSync { r = runCatching(f) }
        return r!!.getOrThrow()
    }

    private fun waitFor(what: String, ms: Long = 20_000, cond: () -> Boolean) {
        val end = SystemClock.elapsedRealtime() + ms
        while (SystemClock.elapsedRealtime() < end) { if (runCatching(cond).getOrDefault(false)) return; Thread.sleep(50) }
        val texts = runCatching { sync { views().mapNotNull { (it as? TextView)?.text?.toString()?.takeIf(String::isNotBlank) } } }.getOrNull()
        val state = runCatching { on { a -> "state=${player(a).playbackState} play=${player(a).playWhenReady} at=${player(a).currentPosition}" } }.getOrNull()
        throw AssertionError("timed out waiting for $what; $state texts=$texts")
    }

    private fun writeWav(f: File) = f.outputStream().buffered().use { out ->
        val data = LENGTH_S * RATE
        val h = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN)
        h.put("RIFF".toByteArray()).putInt(36 + data).put("WAVEfmt ".toByteArray()).putInt(16)
        h.putShort(1).putShort(1).putInt(RATE).putInt(RATE).putShort(1).putShort(8)
        h.put("data".toByteArray()).putInt(data)
        out.write(h.array())
        val second = ByteArray(RATE) { 0x80.toByte() }
        repeat(LENGTH_S) { out.write(second) }
    }

    private companion object {
        const val RATE = 8_000
        const val LENGTH_S = 600
    }
}
