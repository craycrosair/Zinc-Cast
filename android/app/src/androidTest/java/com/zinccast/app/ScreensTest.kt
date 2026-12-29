package com.zinccast.app

import android.app.Dialog
import android.content.Context
import android.content.pm.ActivityInfo
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.Canvas
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import android.view.View
import android.view.ViewGroup
import androidx.recyclerview.widget.RecyclerView
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.airbnb.lottie.LottieAnimationView
import com.airbnb.lottie.LottieCompositionFactory
import com.airbnb.lottie.LottieDrawable
import com.google.android.gms.cast.MediaTrack
import com.zinccast.app.cast.CastSubtitleSource
import com.zinccast.app.cast.CastSubtitles
import com.zinccast.app.cast.ChromecastManager
import com.zinccast.app.cast.ChromecastManager.SessionState
import com.zinccast.app.cast.ChromecastMedia
import com.zinccast.app.cast.RemoteSessionState
import com.zinccast.app.cast.StreamWish
import com.zinccast.app.core.ActivePlayer
import com.zinccast.app.core.Backup
import com.zinccast.app.core.CacheMeta
import com.zinccast.app.core.CreateResult
import com.zinccast.app.core.DetectedSource
import com.zinccast.app.core.Detection
import com.zinccast.app.core.FavKey
import com.zinccast.app.core.FavoriteHash
import com.zinccast.app.core.Guide
import com.zinccast.app.core.LiveChannel
import com.zinccast.app.core.PageSubtitle
import com.zinccast.app.core.PlaylistKind
import com.zinccast.app.core.PlaylistRecord
import com.zinccast.app.core.PlaylistSnapshot
import com.zinccast.app.core.PlaylistSource
import com.zinccast.app.core.PlaylistState
import com.zinccast.app.core.Programme
import com.zinccast.app.core.SourceRole
import com.zinccast.app.core.Stores
import com.zinccast.app.core.StreamRequestHeaders
import com.zinccast.app.core.queue.QueueItem
import com.zinccast.app.core.queue.QueueKind
import com.zinccast.app.core.queue.QueueLoad
import com.zinccast.app.core.queue.QueueResult
import com.zinccast.app.debug.DesignGalleryActivity
import com.zinccast.app.model.CastRecord
import com.zinccast.app.model.LocalVideo
import com.zinccast.app.model.Shortcut
import com.zinccast.app.player.ItemMemory
import com.zinccast.app.player.OpenSubtitles
import com.zinccast.app.player.PlaybackKeys
import com.zinccast.app.player.PlaybackMemory
import com.zinccast.app.player.PlayerSettings
import com.zinccast.app.player.SubtitleChoice
import com.zinccast.app.player.SubtitleLibrary
import com.zinccast.app.ui.components.BootLoaderView
import com.zinccast.app.ui.components.CastDockView
import com.zinccast.app.ui.components.DockState
import com.zinccast.app.ui.kit.Zui
import com.zinccast.app.ui.screens.ChannelsPage
import com.zinccast.app.ui.screens.PhotosScreen
import com.zinccast.app.ui.sheets.LocalVideoSheet
import com.zinccast.app.ui.sheets.PageVideoSheet
import com.zinccast.app.ui.remote.DialGeometry
import com.zinccast.app.ui.sheets.RemoteModel
import com.zinccast.app.ui.sheets.RemoteSheet
import com.zinccast.app.ui.sheets.SoundAnswer
import com.zinccast.app.ui.sheets.StreamChoiceSheet
import com.zinccast.app.ui.sheets.SubtitleSearchSheet
import com.zinccast.app.ui.sheets.TvSoundSheet
import com.zinccast.core.OwnedFile
import com.zinccast.core.PlaybackState
import com.zinccast.core.PlaybackStatus
import com.zinccast.core.StreamChoices
import com.zinccast.core.StreamQuality
import com.zinccast.core.StreamSound
import com.zinccast.core.ZincEngine
import com.zinccast.core.defaultEngineOptions
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.net.Socket
import java.net.URI
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.math.abs

private const val SRT = "1\n00:00:01,000 --> 00:00:02,000\nHello\n"

/** Single screens and stores with the real framework underneath. */
@RunWith(AndroidJUnit4::class)
class ScreensTest {
    private val instr = InstrumentationRegistry.getInstrumentation()
    private val ctx: Context = instr.targetContext

    /**
     * Landscape phone, header shown, Dock and mini player floating over the list (DL-37): the last
     * row must scroll clear of them, also after photos were added, and all its tiles keep their size.
     */
    @Test fun lastPhotosScrollClearOfTheFloatingControlsInLandscape() {
        val store = (ctx.applicationContext as ZincApplication).queues.store(QueueKind.PHOTOS)
        waitFor("the photo queue") { store.state.value is QueueLoad.Ready }
        ActivityScenario.launch(DesignGalleryActivity::class.java).use { s ->
            s.onActivity { it.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE }
            waitFor("landscape") { on(s) { it.resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE } }
            lateinit var photos: PhotosScreen
            for (count in listOf(3, 17, 40, 41)) {
                store.update { q -> QueueResult.Ok(q.copy(items = items(count), currentIndex = 0)) }
                if (count == 3) s.onActivity { a -> photos = PhotosScreen(a); a.setContentView(photos) }
                val floating = on(s) { Zui.dp(it, 150) } // what the Dock and the mini player take
                s.onActivity { photos.setBottomInset(floating / 2); photos.setMiniPlayerHeight(floating - floating / 2) }
                val list = on(s) { find(photos)!! }
                waitFor("$count photos") { on(s) { list.isShown && list.adapter!!.itemCount >= count && list.childCount > 0 && !list.isLayoutRequested } }
                Thread.sleep(500)
                on(s) { list.scrollBy(0, 100_000) }
                Thread.sleep(500)
                on(s) {
                    val header = (list.parent.parent as ViewGroup).getChildAt(0)
                    assertTrue("$count: the header is shown", header.isShown && header.height > 0)
                    val last = list.findViewHolderForLayoutPosition(list.adapter!!.itemCount - 1)!!.itemView
                    val clear = list.height - floating
                    assertTrue("$count photos: the last one ends at ${last.bottom}, the controls start at $clear", last.bottom <= clear)
                    val sizes = (0 until list.childCount).map { i -> list.getChildAt(i).height }.toSet()
                    assertEquals("$count photos: no stretched tiles $sizes", 1, sizes.size)
                }
            }
        }
    }

    /**
     * Android's start window shows the loader's own pictures: frame 4 where it begins, frame 48 where
     * it rests, in the size the loader has. A new animation file needs loader_to_splash.py again.
     */
    @Test fun theStartWindowShowsTheLoadersOwnFrames() {
        val animation = LottieCompositionFactory.fromAssetSync(ctx, "lottie/zinc-cast-loader.json").value!!
        val size = Zui.dp(ctx, 240)
        val loader = LottieDrawable().apply { composition = animation; setBounds(0, 0, size, size) }
        fun picture(draw: (Canvas) -> Unit) = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888).also {
            it.eraseColor(ctx.getColor(R.color.zinc_boot_bg)); draw(Canvas(it))
        }
        fun loaderAt(frame: Int) = picture { loader.frame = frame; loader.draw(it) }
        fun difference(a: Bitmap, b: Bitmap): Double {
            val x = IntArray(size * size); val y = IntArray(size * size)
            a.getPixels(x, 0, size, 0, 0, size, size); b.getPixels(y, 0, size, 0, 0, size, size)
            return x.indices.sumOf { i -> (0..16 step 8).sumOf { abs((x[i] shr it and 255) - (y[i] shr it and 255)) } } / (3.0 * x.size)
        }
        val begins = picture { c ->
            val whole = Zui.dp(ctx, 288); val edge = (size - whole) / 2
            ctx.getDrawable(R.drawable.splash_loader)!!.apply { setBounds(edge, edge, edge + whole, edge + whole) }.draw(c)
        }
        val rests = picture { c -> ctx.getDrawable(R.drawable.loader_mark)!!.apply { setBounds(0, 0, size, size) }.draw(c) }
        val apart = difference(loaderAt(4), loaderAt(48))
        for ((name, d) in listOf("begins" to difference(begins, loaderAt(4)), "rests" to difference(rests, loaderAt(48)))) {
            assertTrue("the picture where it $name differs by $d (two different frames: $apart)", d < 1.0 && d < apart / 5)
        }
    }

    /** The loader goes on where the start window is, waits for the app in its loop, and then ends once. */
    @Test fun theLoaderGoesOnFromTheStartWindow() {
        ActivityScenario.launch(DesignGalleryActivity::class.java).use { s ->
            var ended = 0
            lateinit var boot: BootLoaderView
            s.onActivity { a -> boot = BootLoaderView(a); boot.start({ ended++ }, {}); a.setContentView(boot) }
            fun frame() = on(s) { ((boot.getChildAt(0)) as LottieAnimationView).frame }
            waitFor("the animation") { frame() >= 4 }
            on(s) { boot.followStartWindow(5_000) }
            waitFor("the loop") { frame() in 50..167 }
            Thread.sleep(2_500) // more than one round
            assertTrue("still in the loop: ${frame()}", frame() in 48..168)
            assertEquals(0, ended)
            on(s) { boot.notifyBootSuccess() }
            waitFor("the end") { on(s) { ended == 1 && !boot.isShown } }
        }
    }

    /** A history that couldn't be cleared is there again, also after the app starts anew (DL-39). */
    @Test fun historyThatCouldNotBeClearedSurvivesARestart() {
        val stores = Stores(ctx)
        instr.runOnMainSync {
            stores.recordVisit("One", "https://one.example/")
            stores.recordVisit("Two", "https://two.example/")
        }
        var before = emptyList<String>()
        instr.runOnMainSync {
            before = stores.history.map { it.url }
            val taken = stores.clearHistory()
            // As with a full disk: the preferences in memory have already let go of it.
            stores.commitClearedHistory()
            stores.recordVisit("Three", "https://three.example/")
            stores.restoreHistory(taken)
        }
        val next = Stores(ctx).apply { warmUp() }
        assertEquals(listOf("https://three.example/") + before, next.history.map { it.url })
        instr.runOnMainSync { stores.clearHistory() }
        stores.commitClearedHistory()
    }

    /** The remote for a DLNA TV: volume and mute as the TV reported them, and no button for what it lacks. */
    @Test fun theRemoteShowsATvsVolumeAndItsMuteOnlyIfItHasOne() {
        ActivityScenario.launch(DesignGalleryActivity::class.java).use { s ->
            val asked = ArrayList<Boolean>()
            val volumes = ArrayList<Int>()
            lateinit var sheet: RemoteSheet
            s.onActivity { a -> sheet = RemoteSheet(a, {}, {}, {}, {}, { volumes += it }, { asked += it }, {}, {}, {}, { _, _ -> }, {}); sheet.show() }
            s.onActivity { sheet.bind(RemoteModel("TV", onTv(3_600_000), stalled = false, lost = false)) }
            waitFor("the keys") { on(s) { key(sheet, "Volume up") } != null }
            assertEquals("no volume to change yet", false, on(s) { key(sheet, "Volume up") })
            on(s) { press(sheet, "More") }
            waitFor("More") { on(s) { sheet.more?.let { shownText(it, "Switch TV") } } == true }
            fun button(name: String) = on(s) { shownButton(sheet.more!!, name)?.takeIf { it.isClickable } }
            fun bind(muted: Boolean?) = s.onActivity {
                sheet.bindTv(RemoteSessionState(connection = SessionState.CONNECTED, volumePercent = 35, muted = muted))
            }
            assertEquals(null, button("Mute the TV"))
            bind(muted = false)
            waitFor("the mute button") { button("Mute the TV") != null }
            on(s) { shownButton(sheet.more!!, "Mute the TV")!!.performClick() }
            bind(muted = true)
            waitFor("the unmute button") { button("Unmute the TV") != null }
            on(s) { shownButton(sheet.more!!, "Unmute the TV")!!.performClick() }
            assertEquals(listOf(true, false), asked)
            bind(muted = null)
            assertEquals(null, button("Mute the TV")); assertEquals(null, button("Unmute the TV"))
            on(s) { sheet.more!!.dismiss(); assertEquals(true, key(sheet, "Volume up")); press(sheet, "Volume up"); press(sheet, "Volume up") }
            assertEquals("the second press counts from the first", listOf(36, 37), volumes)
            s.onActivity { sheet.dismiss() }
        }
    }

    /** A website video on a TV that knows its length: time bar, skips, the queue's next item, sleep timer. */
    @Test fun theRemoteSkipsShowsTheTimeAndTheNextItem() {
        ActivityScenario.launch(DesignGalleryActivity::class.java).use { s ->
            val asked = ArrayList<String>()
            lateinit var sheet: RemoteSheet
            fun status(durationMs: Long?) = PlaybackStatus("tv", PlaybackState.PLAYING, "PLAYING", "https://films.example/f.m3u8", "Film", 65_000u, durationMs?.toULong(), null)
            s.onActivity { a ->
                sheet = RemoteSheet(a, {}, {}, {}, { asked += "skip $it" }, {}, {}, {}, {}, {}, { _, _ -> }, {},
                    onNext = { asked += "next" }, onSleepTimer = { asked += "sleep" })
                sheet.show()
                sheet.bind(RemoteModel("TV", status(3_600_000), stalled = false, lost = false, next = "Part 2", sleep = "23 min left"))
            }
            waitFor("the skip keys") { on(s) { key(sheet, "Forward 10 seconds") } == true }
            on(s) { press(sheet, "More") }
            waitFor("the sleep timer") { on(s) { sheet.more?.let { shownText(it, "Sleep timer \u00B7 23 min left") } } == true }
            on(s) {
                sheet.more!!.dismiss()
                assertTrue(shownText(sheet, "1:05"))
                press(sheet, "Forward 10 seconds")
                press(sheet, "Back 10 seconds")
                shownButton(sheet, "Play next in the queue: Part 2")!!.performClick()
                sheet.showPosition(66_000) // between two answers of the TV
                assertTrue(shownText(sheet, "1:06"))
                sheet.bind(RemoteModel("TV", status(null), stalled = false, lost = false))
                assertEquals("nothing to skip in without a length", false, key(sheet, "Forward 10 seconds"))
            }
            assertEquals(listOf("skip 10000", "skip -10000", "next"), asked)
            s.onActivity { sheet.dismiss() }
        }
    }

    /** A channel turns the skip keys into channel keys; turning the dial moves through a film. */
    @Test fun theRemoteChangesChannelsAndTurnsThroughAFilm() {
        ActivityScenario.launch(DesignGalleryActivity::class.java).use { s ->
            val asked = ArrayList<String>()
            lateinit var sheet: RemoteSheet
            s.onActivity { a ->
                sheet = RemoteSheet(a, {}, {}, { asked += "seek" }, {}, {}, {}, {}, {}, {}, { _, _ -> }, {},
                    onChannel = { asked += "$it" }, onChannels = { asked += "list" }, onTurned = { asked += "turned" })
                sheet.show()
                sheet.bind(RemoteModel("TV", onTv(null), stalled = false, lost = false, channel = RemoteModel.OnTv("News One", "Evening news", canStep = true, last = "Sports 2")))
            }
            waitFor("the channel keys") { on(s) { key(sheet, "Next channel") } == true }
            on(s) {
                assertTrue(shownText(sheet, "News One") && shownText(sheet, "Evening news"))
                listOf("Next channel", "Previous channel", "Back to Sports 2", "Channels").forEach { press(sheet, it) }
                sheet.bind(RemoteModel("TV", onTv(3_600_000), stalled = false, lost = false))
                assertEquals(null, key(sheet, "Next channel"))
            }
            assertEquals(listOf("1", "-1", "0", "list"), asked)
            asked.clear()
            on(s) { // a quarter turn round the outer ring
                val r = sheet.dial.width * 0.42f; val c = sheet.dial.width / 2f; val t = android.os.SystemClock.uptimeMillis()
                fun touch(action: Int, deg: Int) = Math.toRadians(deg.toDouble()).let { android.view.MotionEvent.obtain(t, t + deg, action, c + r * Math.cos(it).toFloat(), c + r * Math.sin(it).toFloat(), 0) }.let { sheet.dial.dispatchTouchEvent(it); it.recycle() }
                touch(android.view.MotionEvent.ACTION_DOWN, 20)
                for (d in 25..110 step 5) touch(android.view.MotionEvent.ACTION_MOVE, d)
                touch(android.view.MotionEvent.ACTION_UP, 110)
                assertTrue("later than before: turned clockwise", !shownText(sheet, "1:05"))
            }
            assertEquals(listOf("turned", "seek"), asked)
            s.onActivity { sheet.dismiss() }
        }
    }

    private fun onTv(durationMs: Long?) = PlaybackStatus("tv", PlaybackState.PLAYING, "PLAYING", "https://films.example/f.m3u8", "Film", 65_000u, durationMs?.toULong(), null)

    /** Whether the dial's key [name] does something; null if there is none. */
    private fun key(sheet: RemoteSheet, name: String): Boolean? = node(sheet, name)?.second

    private fun press(sheet: RemoteSheet, name: String) =
        assertTrue(name, sheet.dial.accessibilityNodeProvider!!.performAction(node(sheet, name)!!.first, android.view.accessibility.AccessibilityNodeInfo.ACTION_CLICK, null))

    private fun node(sheet: RemoteSheet, name: String): Pair<Int, Boolean>? {
        if (sheet.dial.width == 0) return null
        val provider = sheet.dial.accessibilityNodeProvider ?: return null
        return DialGeometry.Zone.entries.firstNotNullOfOrNull { z ->
            provider.createAccessibilityNodeInfo(z.ordinal)?.takeIf { it.contentDescription == name }?.let { z.ordinal to it.isEnabled }
        }
    }

    @Test fun thePagesSubtitlesCanBeChosenBesideItsVideo() {
        ActivityScenario.launch(DesignGalleryActivity::class.java).use { s ->
            val asked = ArrayList<String?>()
            lateinit var sheet: PageVideoSheet
            val video = DetectedSource("https://films.example/f.mp4", "MP4", "films.example", SourceRole.PLAYER)
            val page = Detection("Film", ActivePlayer("films.example", "films.example", video), emptyList(), 0, null,
                subtitles = listOf(PageSubtitle("https://films.example/en.vtt", "English", "en"), PageSubtitle("https://films.example/ta.vtt", "Tamil", "ta")))
            s.onActivity { a -> sheet = PageVideoSheet(a, page, "TV", false, {}, {}, { asked += it?.label }); sheet.show() }
            waitFor("no subtitles at first") { on(s) { shownButton(sheet, "Subtitles: Off, selected") } != null }
            on(s) { shownButton(sheet, "Subtitles: Tamil")!!.performClick() }
            waitFor("Tamil in use") { on(s) { shownButton(sheet, "Subtitles: Tamil, selected") } != null }
            on(s) { sheet.showSubtitle(null, "The site said no.") }
            waitFor("the reason") { on(s) { shownText(sheet, "The site said no.") && shownButton(sheet, "Subtitles: Off, selected") != null } }
            on(s) { shownButton(sheet, "Subtitles: Off, selected")!!.performClick() }
            assertEquals(listOf("Tamil", null), asked)
            s.onActivity { sheet.dismiss() }
        }
    }

    /** The question before a film that the TV would play silently, and what closing it means. */
    @Test fun theTvSoundQuestionTakesEachAnswerOnce() {
        ActivityScenario.launch(DesignGalleryActivity::class.java).use { s ->
            val answers = ArrayList<SoundAnswer?>()
            lateinit var sheet: TvSoundSheet
            fun ask(convertible: Boolean, chromecast: Boolean) =
                s.onActivity { a -> sheet = TvSoundSheet(a, "DTS", "Living room", convertible, chromecast) { answers += it }; sheet.show() }
            for ((label, answer) in listOf("Convert the sound" to SoundAnswer.CONVERT, "Send as it is" to SoundAnswer.AS_IT_IS, "Play on this phone" to SoundAnswer.PHONE)) {
                ask(convertible = true, chromecast = false)
                waitFor(label) { on(s) { shownText(sheet, label) } }
                on(s) { tapText(sheet, label) }
                waitFor("an answer to $label") { answers.lastOrNull() == answer }
            }
            ask(convertible = false, chromecast = true)
            waitFor("the Chromecast's words") { on(s) { shownText(sheet, "A Chromecast can't play DTS") } }
            assertTrue("no promise this phone can't keep", on(s) { !shownText(sheet, "Convert the sound") })
            on(s) { sheet.dismiss() }
            waitFor("no answer") { answers.size == 4 }
            assertEquals(null, answers.last())
        }
    }

    /** Language, quality and sound of what the TV plays stand on the remote, each with a button of its own. */
    @Test fun theRemoteShowsLanguageQualityAndConvertedSound() {
        ActivityScenario.launch(DesignGalleryActivity::class.java).use { s ->
            val asked = ArrayList<String>()
            lateinit var sheet: RemoteSheet
            val status = PlaybackStatus("tv", PlaybackState.PLAYING, "PLAYING", "https://films.example/f.m3u8", "Film", 65_000u, 3_600_000u, null)
            s.onActivity { a ->
                sheet = RemoteSheet(a, {}, {}, {}, {}, {}, {}, {}, {}, {}, { _, _ -> }, {}, onStream = { asked += "stream" }, onSound = { asked += "sound" })
                sheet.show()
                sheet.bind(RemoteModel("TV", status, stalled = false, lost = false, stream = "Hindi \u00B7 720p"))
            }
            // One tap on the remote, where a web video has nothing else to choose there.
            waitFor("the language") { on(s) { key(sheet, "Language and quality: Hindi \u00B7 720p. Change") } == true }
            on(s) { press(sheet, "Language and quality: Hindi \u00B7 720p. Change"); press(sheet, "More") }
            waitFor("More") { on(s) { sheet.more?.let { shownText(it, "Language and quality \u00B7 Hindi \u00B7 720p") } } == true }
            on(s) {
                val more = sheet.more!!
                assertTrue(!shownText(more, "Sound \u00B7"))
                tapText(more, "Language and quality \u00B7 Hindi \u00B7 720p")
                sheet.bind(RemoteModel("TV", status, stalled = false, lost = false, sound = "converted from DTS"))
                assertTrue(!shownText(more, "Language and quality"))
                tapText(more, "Sound \u00B7 converted from DTS")
            }
            assertEquals(listOf("stream", "stream", "sound"), asked)
            s.onActivity { sheet.dismiss() }
        }
    }

    /** Subtitles and audio stand on the remote with what is set now; what doesn't apply isn't there. */
    @Test fun theRemoteHasSubtitlesAndAudio() {
        ActivityScenario.launch(DesignGalleryActivity::class.java).use { s ->
            val asked = ArrayList<String>()
            lateinit var sheet: RemoteSheet
            val status = PlaybackStatus("tv", PlaybackState.PLAYING, "PLAYING", "content://media/external/video/media/1", "Film", 65_000u, 3_600_000u, null)
            s.onActivity { a ->
                sheet = RemoteSheet(a, {}, {}, {}, {}, {}, {}, {}, {}, {}, { _, _ -> }, {}, onSubtitles = { asked += "subtitles" }, onAudio = { asked += "audio" })
                sheet.show()
                sheet.bind(RemoteModel("TV", status, stalled = false, lost = false))
                sheet.bind(RemoteModel("TV", status, stalled = false, lost = false, audio = "Japanese", subtitles = "Off"))
            }
            waitFor("both") { on(s) { key(sheet, "Subtitles: Off. Change") == true && key(sheet, "Audio: Japanese. Change") == true } }
            on(s) {
                press(sheet, "Subtitles: Off. Change")
                press(sheet, "Audio: Japanese. Change")
                sheet.bind(RemoteModel("TV", status.copy(state = PlaybackState.STOPPED, positionMs = 0u), stalled = false, lost = false, audio = "English", subtitles = "Off", changing = "Changing the audio"))
                assertTrue(shownText(sheet, "Changing the audio\u2026") && !shownText(sheet, "Finished"))
                sheet.showPosition(0)
                assertTrue("the place stays meanwhile", shownText(sheet, "1:05"))
                sheet.bind(RemoteModel("TV", status, stalled = false, lost = false, audio = "Japanese", subtitles = "Off", note = "TV couldn't play that."))
                assertTrue(shownText(sheet, "TV couldn't play that.") && shownText(sheet, "Playing"))
            }
            assertEquals(listOf("subtitles", "audio"), asked)
            s.onActivity { sheet.dismiss() }
        }
    }

    /** A press shows before the TV answers, and a pause from the TV's own remote says so. */
    @Test fun theRemoteFollowsThePressAndTheTvItself() {
        ActivityScenario.launch(DesignGalleryActivity::class.java).use { s ->
            var queue = 0
            lateinit var sheet: RemoteSheet
            val status = PlaybackStatus("tv", PlaybackState.PLAYING, "PLAYING", "content://media/external/video/media/1", "Film", 65_000u, 3_600_000u, null)
            s.onActivity { a ->
                sheet = RemoteSheet(a, {}, {}, {}, {}, {}, {}, {}, {}, {}, { _, _ -> }, {}, onQueue = { queue++ })
                sheet.show()
                sheet.bind(RemoteModel("TV", status, stalled = false, lost = false))
            }
            waitFor("Pause") { on(s) { key(sheet, "Pause") } == true }
            on(s) {
                sheet.bind(RemoteModel("TV", status, stalled = false, lost = false, waitingFor = false))
                assertEquals("the button changes at once", true, key(sheet, "Play"))
                assertTrue(shownText(sheet, "Paused"))
                sheet.bind(RemoteModel("TV", status.copy(state = PlaybackState.PAUSED), stalled = false, lost = false, pausedByTv = true, queue = "Videos queue"))
                assertTrue(shownText(sheet, "Paused on the TV itself"))
                press(sheet, "More")
            }
            waitFor("the queue") { on(s) { sheet.more?.let { shownText(it, "Videos queue") } } == true }
            on(s) { tapText(sheet.more!!, "Videos queue") }
            assertEquals(1, queue)
            s.onActivity { sheet.dismiss() }
        }
    }

    /** On its side too, no key of the dial is cut off by the sheet. */
    @Test fun theWholeDialShowsSideways() {
        ActivityScenario.launch(DesignGalleryActivity::class.java).use { s ->
            s.onActivity { it.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE }
            waitFor("landscape") { on(s) { it.resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE } }
            lateinit var sheet: RemoteSheet
            val status = PlaybackStatus("tv", PlaybackState.PLAYING, "PLAYING", "content://media/external/video/media/1", "Film", 65_000u, 3_600_000u, null)
            s.onActivity { a ->
                sheet = RemoteSheet(a, {}, {}, {}, {}, {}, {}, {}, {}, {}, { _, _ -> }, {})
                sheet.show()
                sheet.bind(RemoteModel("TV", status, stalled = false, lost = false, audio = "Japanese", subtitles = "Off"))
            }
            waitFor("the whole dial") {
                on(s) {
                    val seen = android.graphics.Rect()
                    sheet.dial.height > 0 && sheet.dial.getLocalVisibleRect(seen) && seen.height() == sheet.dial.height && seen.width() == sheet.dial.width
                }
            }
            s.onActivity { sheet.dismiss() }
        }
    }

    /** The TV bar steps through channels; a film keeps pause and stop. */
    @Test fun theTvBarHasTheButtonsForWhatPlays() {
        ActivityScenario.launch(DesignGalleryActivity::class.java).use { s ->
            on(s) { a ->
                val steps = ArrayList<Int>()
                val dock = CastDockView(a).apply { onChannel = { steps += it } }
                fun button(says: String) = arrayListOf<View>().also { dock.findViewsWithText(it, says, View.FIND_VIEWS_WITH_CONTENT_DESCRIPTION) }
                    .firstOrNull { it.contentDescription == says } // hidden ones are left out
                dock.render(DockState.Casting("News One", "TV", playing = true, buffering = false, progress = null, asChip = false, channel = true))
                button("Next channel")!!.performClick(); button("Previous channel")!!.performClick()
                assertEquals(listOf(1, -1), steps)
                assertTrue(button("Pause") == null && button("Stop casting") == null)
                dock.render(DockState.Casting("Film", "TV", playing = true, buffering = false, progress = 0.4f, asChip = false))
                assertTrue(button("Pause") != null && button("Stop casting") != null && button("Next channel") == null)
            }
        }
    }

    @Test fun aFolderPlaysFromTheVideosOwnSheet() {
        ActivityScenario.launch(DesignGalleryActivity::class.java).use { s ->
            val asked = ArrayList<Boolean>()
            lateinit var sheet: LocalVideoSheet
            fun open(fromHere: Int) = s.onActivity { a ->
                val video = LocalVideo(1, "content://media/external/video/media/1", "Episode 2", 60_000, 1_000_000, "video/mp4")
                sheet = LocalVideoSheet(a, video, "TV", {}, {}, fromHere = fromHere, onPlayFolder = { asked += it }); sheet.show()
            }
            for (tv in listOf(true, false)) {
                open(fromHere = 5)
                waitFor("the folder") { on(s) { shownText(sheet, "Play the folder from here \u00B7 5 videos") } }
                on(s) { shownButton(sheet, "Play 5 videos from here on " + if (tv) "the TV" else "this phone")!!.performClick() }
            }
            open(fromHere = 1)
            waitFor("the sheet") { on(s) { shownText(sheet, "Play on this phone") } }
            assertTrue("one video is no folder", on(s) { !shownText(sheet, "Play the folder") })
            s.onActivity { sheet.dismiss() }
            assertEquals(listOf(true, false), asked)
        }
    }

    @Test fun languageAndQualityAreChosenTogether() {
        ActivityScenario.launch(DesignGalleryActivity::class.java).use { s ->
            val chosen = ArrayList<StreamWish>()
            val choices = StreamChoices(
                listOf(StreamSound("en", "English", true), StreamSound("hi", "Hindi", false)),
                listOf(StreamQuality(1080u, 5_000_000uL), StreamQuality(480u, 900_000uL)),
            )
            lateinit var sheet: StreamChoiceSheet
            s.onActivity { a -> sheet = StreamChoiceSheet(a, choices, StreamWish(), "Play on TV") { chosen += it }; sheet.show() }
            waitFor("English as the site has it") { on(s) { shownButton(sheet, "Language: English, selected") } != null }
            on(s) { shownButton(sheet, "Language: Hindi")!!.performClick() }
            on(s) { shownButton(sheet, "Quality: 480p")!!.performClick() }
            waitFor("both choices") { on(s) { shownButton(sheet, "Language: Hindi, selected") != null && shownButton(sheet, "Quality: 480p, selected") != null } }
            assertTrue("nothing happens before the button", chosen.isEmpty())
            on(s) { tapText(sheet, "Play on TV") }
            assertEquals(listOf(StreamWish("Hindi", 900_000uL)), chosen)
        }
    }

    /** Without a key nothing can be sent; with one, only what the field shows; the file that comes back is used. */
    @Test fun subtitlesAreSearchedOnlineOnlyWhenAskedTo() {
        val prefs = (ctx.applicationContext as ZincApplication).prefs
        val before = prefs.openSubtitlesKey
        prefs.openSubtitlesKey = null
        val asked = CopyOnWriteArrayList<OpenSubtitles.Request>()
        val service = OpenSubtitles("1.0") { r -> asked += r; answerOf(r) }
        ActivityScenario.launch(DesignGalleryActivity::class.java).use { s ->
            var got: Pair<OpenSubtitles.File, OpenSubtitles.Found>? = null
            lateinit var sheet: SubtitleSearchSheet
            fun open() = s.onActivity { a ->
                sheet = SubtitleSearchSheet(a, "Some.Film.2021.1080p.WEB-DL.mkv", service, prefs, listOf("ta", "en")) { f, d -> got = f to d }; sheet.show()
            }
            try {
                open()
                waitFor("the way to a key") { on(s) { shownText(sheet, "Add your key") && !shownText(sheet, "Search sends") } }
                on(s) { sheet.dismiss() }
                prefs.openSubtitlesKey = "abcDEF123456"
                open()
                waitFor("the search") { on(s) { shownText(sheet, "Search sends") } }
                assertTrue("nothing sent by itself", asked.isEmpty())
                on(s) { shownText(sheet, "Some Film 2021") }.let(::assertTrue)
                on(s) { all(sheet.window!!.decorView).first { it is android.widget.TextView && it.isShown && it.isClickable && it.text.toString() == "Search" }.performClick() }
                waitFor("what was found") { on(s) { shownText(sheet, "Some.Film.2021.BluRay") } }
                assertEquals("https://api.opensubtitles.com/api/v1/subtitles?languages=en,ta&query=some+film+2021", asked.single().url)
                assertTrue(on(s) { shownText(sheet, "Tamil \u00B7 1,234 downloads \u00B7 trusted") || shownText(sheet, "1,234") })
                on(s) { tapText(sheet, "Some.Film.2021.BluRay") }
                waitFor("the file") { got != null }
                assertEquals(SRT, String(got!!.first.data))
                assertEquals("ta" to 19, got!!.second.language to got!!.first.remaining)
                assertTrue("""{"file_id":42""" in asked[1].body!!.replace(" ", ""))
                assertEquals("the key stays with the service's own address", null, asked[2].headers["Api-Key"])
            } finally {
                prefs.openSubtitlesKey = before
            }
        }
    }

    /** What the service may answer besides a list, and where its links may lead. */
    @Test fun openSubtitlesRefusalsAreSaidInWords() {
        fun refusal(reply: OpenSubtitles.Reply): OpenSubtitles.Refused =
            assertThrows(OpenSubtitles.Refused::class.java) { OpenSubtitles("1") { reply }.search("key12345", "film", emptyList()) }
        fun status(n: Int) = refusal(OpenSubtitles.Reply(n, ByteArray(0)))
        assertTrue(status(401).badKey && status(403).badKey)
        assertTrue("today's downloads" in status(406).message!!)
        assertTrue("short break" in status(429).message!!)
        assertTrue("down" in status(503).message!!)
        assertTrue("can't read" in refusal(OpenSubtitles.Reply(200, "<html>".toByteArray())).message!!)
        assertTrue("can't read" in refusal(OpenSubtitles.Reply(200, "{}".toByteArray())).message!!)
        assertTrue("no detour to another host", "can't read" in refusal(OpenSubtitles.Reply(302, ByteArray(0), "https://evil.example/x")).message!!)
        for (link in listOf("https://evil.example/a.srt", "http://www.opensubtitles.com/a.srt", "https://opensubtitles.com.evil.example/a", "https://www.opensubtitles.com@evil.example/a")) {
            val asked = ArrayList<String>()
            val service = OpenSubtitles("1") { r -> asked += r.url; OpenSubtitles.Reply(200, org.json.JSONObject().put("link", link).toString().toByteArray()) }
            assertThrows(OpenSubtitles.Refused::class.java) { service.download("key12345", 1) }
            assertEquals("$link isn't opened", 1, asked.size)
        }
    }

    private fun answerOf(r: OpenSubtitles.Request): OpenSubtitles.Reply = when {
        "/subtitles?" in r.url -> OpenSubtitles.Reply(200, """{"total_count":2,"data":[
            {"id":"1","attributes":{"language":"en","download_count":7,"release":"Some.Film.2021.WEB","files":[{"file_id":41,"file_name":"a"}]}},
            {"id":"2","attributes":{"language":"ta","download_count":1234,"from_trusted":true,"release":"Some.Film.2021.BluRay","files":[{"file_id":42,"file_name":null}]}},
            {"id":"3","attributes":{"language":"ta","files":[]}}]}""".toByteArray())
        r.url.endsWith("/download") -> OpenSubtitles.Reply(200, """{"link":"https://www.opensubtitles.com/download/x/a.srt","file_name":"a.srt","remaining":19}""".toByteArray())
        r.url == "https://www.opensubtitles.com/download/x/a.srt" -> OpenSubtitles.Reply(200, SRT.toByteArray())
        else -> OpenSubtitles.Reply(404, ByteArray(0))
    }

    /** What the Cast SDK really sends for a video with a subtitle file, and for one without. */
    @Test fun aChromecastLoadCarriesTheSubtitleFileSwitchedOn() {
        val plain = ChromecastMedia.LoadPlan("http://192.168.1.5/v.mp4", "video/mp4", ChromecastMedia.Kind.VIDEO, live = false, title = "Film")
        val without = ChromecastManager.loadRequest(plain, 1_000)
        assertEquals(null, without.activeTrackIds)
        assertTrue(without.mediaInfo!!.mediaTracks.isNullOrEmpty())
        val with = ChromecastManager.loadRequest(plain.copy(subtitles = listOf(ChromecastMedia.SubtitleTrack("http://192.168.1.5/s0.vtt", "Film.srt", "und"))), 1_000)
        val track = with.mediaInfo!!.mediaTracks!!.single()
        assertEquals("http://192.168.1.5/s0.vtt", track.contentId)
        assertEquals("text/vtt", track.contentType)
        assertEquals(MediaTrack.TYPE_TEXT, track.type)
        assertEquals(MediaTrack.SUBTYPE_SUBTITLES, track.subtype)
        assertEquals("Film.srt", track.name)
        assertEquals(listOf(track.id), with.activeTrackIds!!.toList())
        assertEquals(1_000L, with.currentTime)
    }

    /**
     * The whole way of a subtitle file on Android itself: imported and chosen for a phone video, looked
     * up when that video is cast, converted by the engine and fetched the way a receiver does.
     */
    @Test fun anImportedSubtitleFileIsServedBesideTheVideo() {
        val dir = File(ctx.cacheDir, "subtitle-test").apply { deleteRecursively(); mkdirs() }
        val srt = File(dir, "in.srt").apply { writeText("1\n00:00:01,000 --> 00:00:02,000\n\u0B95\u0BA3\u0BBF Hello\n") }
        val video = "content://media/external/video/media/7"
        val key = PlaybackKeys.of(video)
        val library = SubtitleLibrary(File(dir, "store"))
        val added = library.import(ctx.contentResolver, Uri.fromFile(srt), key, 1) as SubtitleLibrary.ImportOutcome.Added
        // The same text from a web page is kept once, with the language the page gives.
        val pageKey = PlaybackKeys.of("https://films.example/f.mp4")
        repeat(2) { assertTrue(library.add(srt.readBytes(), "Tamil", "ta", pageKey, 2) is SubtitleLibrary.ImportOutcome.Added) }
        assertEquals("Tamil" to "ta", library.list(pageKey).single().let { it.label to it.language })
        val memory = PlaybackMemory(File(dir, "memory.json"))
        memory.put(key, ItemMemory(0, 0, null, SubtitleChoice.Imported(added.sub.id), 1_500, 1))
        val engine = ZincEngine.withOptions(defaultEngineOptions().copy(allowLoopback = true))
        try {
            val clip = File(dir, "clip.mp4").apply { writeBytes(ByteArray(64)) }
            val owned = OwnedFile.adopt(ParcelFileDescriptor.open(clip, ParcelFileDescriptor.MODE_READ_ONLY).detachFd())
            val served = runBlocking { engine.shareFileTo(owned, "video/mp4", "clip.mp4", "127.0.0.1") }
            owned.destroy()
            val source = CastSubtitleSource(memory, CastSubtitleSource.Files.Of(library)) { url, f, offset -> engine.attachSubtitles(url!!, listOf(f), offset) }
            val url = URI(runBlocking { source.prepare(video, chromecast = true, servedUrl = served) }.tracks.single().url)
            val answer = Socket(url.host, url.port).use { s ->
                s.getOutputStream().write("GET ${url.rawPath} HTTP/1.1\r\nHost: ${url.host}\r\nConnection: close\r\n\r\n".toByteArray())
                String(s.getInputStream().readBytes())
            }
            assertTrue(answer, answer.startsWith("HTTP/1.1 200") && "text/vtt" in answer)
            assertTrue(answer, "00:00:02.500 --> 00:00:03.500\n\u0B95\u0BA3\u0BBF Hello" in answer)
            assertNotNull(runBlocking { source.prepare(video, chromecast = false, servedUrl = null) }.file)
        } finally {
            engine.shutdown()
            engine.close()
            dir.deleteRecursively()
        }
    }

    /** Save, lose everything as after an uninstall, restore: it is all there again. */
    /** Older versions came with three examples: they are gone, the person's own shortcuts stay. */
    @Test fun exampleShortcutsAreGone_ownOnesStay() {
        val ctx = InstrumentationRegistry.getInstrumentation().targetContext
        val file = ctx.getSharedPreferences("zinc_stores", android.content.Context.MODE_PRIVATE)
        val before = file.all.toMap()
        fun json(items: List<Shortcut>) = org.json.JSONArray(items.map { org.json.JSONObject().put("t", it.title).put("u", it.url) }).toString()
        val own = Shortcut("Site", "https://site.example/")
        try {
            file.edit().clear().commit()
            assertEquals(emptyList<Shortcut>(), Stores(ctx).apply { warmUp() }.shortcuts)
            file.edit().putString("shortcuts", json(Stores.EXAMPLES + own)).commit()
            assertEquals(listOf(own), Stores(ctx).apply { warmUp() }.shortcuts)
            // One of them, added again by hand.
            file.edit().putString("shortcuts", json(Stores.EXAMPLES.take(1) + own)).putBoolean("ownShortcuts", true).commit()
            assertEquals(Stores.EXAMPLES.take(1) + own, Stores(ctx).apply { warmUp() }.shortcuts)
        } finally {
            file.edit().clear().apply {
                before.forEach { (k, v) -> when (v) { is String -> putString(k, v); is Boolean -> putBoolean(k, v) } }
            }.commit()
        }
    }

    @Test fun aBackupBringsEverythingBack() {
        val app = ctx.applicationContext as ZincApplication
        runBlocking { app.boot().await(); app.liveReady.await() }
        val store = app.live.store
        val memory = PlaybackMemory.shared(ctx).apply { load() }
        val backup = Backup(app)
        fun wipe() {
            runBlocking(app.liveWriter) { store.playlists().forEach { store.remove(it.id) } }
            instr.runOnMainSync {
                app.stores.shortcuts.forEach(app.stores::removeShortcut)
                app.stores.clearBrowsingData()
                app.prefs.blockAds = true; app.prefs.sitesWithAds = emptySet(); app.prefs.leftHanded = false
            }
            memory.forget("k1"); memory.forget("k2")
            PlayerSettings(ctx).doubleTapSeekSeconds = 10
        }
        wipe()
        val headers = StreamRequestHeaders.of("Tv/1", "https://site.example/", null)
        val channels = listOf(LiveChannel("One", "http://tv.example/1.m3u8", "News", null, true, "One.in", headers), LiveChannel("Two", "https://tv.example/2.m3u8", null, null, false))
        val link = "https://tv.example/list.m3u?user=me&password=secret"
        try {
            runBlocking(app.liveWriter) {
                val web = store.reserveId()
                assertTrue(store.create(PlaylistKind.URL, link, null, "Web list", 5, web) is CreateResult.Committed)
                store.setFavorite(web, FavoriteHash.of("https://x/1"), true); store.setFavorite(web, FavKey(-1, Long.MIN_VALUE), true)
                app.guides.setOwn(web, "https://guide.example/a.xml.gz")
                val file = store.reserveId()
                app.live.cache.write(PlaylistSource(file, "My file", "file-import:$file"), PlaylistSnapshot(channels, 3, 77), CacheMeta(1, "My file", "tv.m3u", 6))
                assertTrue(store.create(PlaylistKind.FILE, null, "tv.m3u", "My file", 6, file) is CreateResult.Committed)
                store.setFavorite(file, FavoriteHash.of(channels[0].streamUrl), true)
            }
            instr.runOnMainSync {
                app.stores.addShortcut(Shortcut("Site", "https://site.example/"))
                app.stores.recordCast(CastRecord("https://v.example/f.mp4", "Film", 60_000, 600_000, 9, "TV"))
                app.prefs.blockAds = false; app.prefs.sitesWithAds = setOf("news.example"); app.prefs.leftHanded = true
            }
            PlayerSettings(ctx).doubleTapSeekSeconds = 30
            memory.put("k1", ItemMemory(90_000, 900_000, "ta", SubtitleChoice.Embedded("en", null), 500, 100))
            memory.put("k2", ItemMemory(1, 2, null, SubtitleChoice.Imported("gone"), 0, 100))
            val out = java.io.ByteArrayOutputStream()
            runBlocking { backup.save(out) }
            val before = store.playlists().map { listOf(it.kind, it.url, it.fileName, it.title, it.addedAt, it.favorites) }
            assertEquals(2, before.size)

            wipe()
            assertTrue(store.playlists().isEmpty())
            val r = runBlocking { backup.restore(out.toByteArray().inputStream()) }
            assertEquals(listOf(2, 3, 1, 2, 0), listOf(r.playlists, r.favourites, r.shortcuts, r.positions, r.left.size))
            assertEquals(before, store.playlists().map { listOf(it.kind, it.url, it.fileName, it.title, it.addedAt, it.favorites) })
            val (web, file) = store.playlists().sortedBy { it.addedAt }
            assertEquals("https://guide.example/a.xml.gz", app.guides.links(web.id).own)
            val snap = app.live.cache.read(PlaylistSource(file.id, file.title, "file-import:${file.id}"))!!
            assertEquals(channels.map { listOf(it.name, it.streamUrl, it.group, it.tvgId, it.requestHeaders?.userAgent) },
                snap.channels.map { listOf(it.name, it.streamUrl, it.group, it.tvgId, it.requestHeaders?.userAgent) })
            assertEquals(listOf(Shortcut("Site", "https://site.example/")), app.stores.shortcuts)
            assertEquals(60_000L, app.stores.casts.single().positionMs)
            assertEquals(false, app.prefs.blockAds); assertEquals(setOf("news.example"), app.prefs.sitesWithAds); assertTrue(app.prefs.leftHanded)
            assertEquals(30, PlayerSettings(ctx).doubleTapSeekSeconds)
            assertEquals(90_000L, memory.get("k1")!!.positionMs)
            assertEquals("a subtitle file stays behind", null, memory.get("k2")!!.subtitle)

            // Once more: nothing doubles. And nothing else passes for a backup.
            val again = runBlocking { backup.restore(out.toByteArray().inputStream()) }
            assertEquals(listOf(0, 0, 0, 0, 0), listOf(again.playlists, again.favourites, again.shortcuts, again.positions, again.left.size))
            assertEquals(2, store.playlists().size)
            for (junk in listOf("hello", "")) assertTrue(runCatching { runBlocking { backup.restore(junk.byteInputStream()) } }.exceptionOrNull() is Backup.NotABackup)
        } finally {
            wipe()
        }
    }

    /** A channel's row says what is on now and next, and the screen reader hears it. */
    @Test fun channelRowsShowTheProgramme() {
        val channel = LiveChannel("One", "https://tv.example/1.m3u8", "News", null, false, "One.in")
        val now = System.currentTimeMillis()
        val hour = 3_600_000L
        val guide = Guide(now, mapOf(Guide.key(channel) to listOf(Programme(now - hour, now + hour, "News at Six"), Programme(now + hour, now + 2 * hour, "Film"))))
        ActivityScenario.launch(DesignGalleryActivity::class.java).use { s ->
            lateinit var page: ChannelsPage
            s.onActivity { a ->
                page = ChannelsPage(a, PlaylistRecord("u-legacy", PlaylistKind.FILE, null, "tv.m3u", "Mine", 1, emptyList()), {}, { _, _ -> }, { _, _ -> }, {}, {}, {}, {}, { _, _, _ -> }, {})
                a.setContentView(page)
                page.render(PlaylistState(snapshot = PlaylistSnapshot(listOf(channel), 0, now), cacheChecked = true), now)
            }
            fun line() = on(s) { texts(page).firstOrNull { "News at Six" in it } }
            waitFor("the channel") { on(s) { "One" in texts(page) } }
            assertEquals(null, line())
            s.onActivity { page.setGuide(guide) }
            waitFor("the programme") { line() != null }
            assertTrue(line()!!, line()!!.startsWith("News at Six · ") && line()!!.endsWith(" Film"))
            assertTrue(on(s) { described(page).any { "now News at Six" in it } })
            s.onActivity { page.setGuide(null) }
            waitFor("the row without it") { line() == null }
        }
    }

    private fun all(v: View): List<View> = listOf(v) + ((v as? ViewGroup)?.let { g -> (0 until g.childCount).flatMap { all(g.getChildAt(it)) } }.orEmpty())
    private fun texts(v: View) = all(v).filter { it.isShown }.mapNotNull { (it as? android.widget.TextView)?.text?.toString() }
    private fun described(v: View) = all(v).mapNotNull { it.contentDescription?.toString() }

    private fun shownText(sheet: Dialog, text: String): Boolean = arrayListOf<View>().also {
        sheet.window!!.decorView.findViewsWithText(it, text, View.FIND_VIEWS_WITH_TEXT)
    }.any { it.isShown }

    private fun tapText(sheet: Dialog, text: String) {
        val v = all(sheet.window!!.decorView).first { it.isShown && (it as? android.widget.TextView)?.text?.toString() == text }
        generateSequence(v) { it.parent as? View }.first { it.isClickable }.performClick()
    }

    private fun shownButton(sheet: Dialog, name: String): View? = arrayListOf<View>().also {
        sheet.window!!.decorView.findViewsWithText(it, name, View.FIND_VIEWS_WITH_CONTENT_DESCRIPTION)
    }.firstOrNull { it.isShown && it.isClickable && it.contentDescription == name }

    private fun items(n: Int) = (1..n).map { QueueItem(it.toLong(), QueueKind.PHOTOS, "content://media/external/images/media/${900_000 + it}", "Photo $it", "image/jpeg", 0, it.toLong()) }

    private fun find(v: View): RecyclerView? =
        v as? RecyclerView ?: (v as? ViewGroup)?.let { g -> (0 until g.childCount).firstNotNullOfOrNull { find(g.getChildAt(it)) } }

    private fun <T> on(s: ActivityScenario<DesignGalleryActivity>, f: (DesignGalleryActivity) -> T): T {
        var r: Result<T>? = null
        s.onActivity { a -> r = runCatching { f(a) } }
        return r!!.getOrThrow()
    }

    private fun waitFor(what: String, ms: Long = 30_000, cond: () -> Boolean) {
        val end = SystemClock.elapsedRealtime() + ms
        while (SystemClock.elapsedRealtime() < end) { if (cond()) return; Thread.sleep(50) }
        throw AssertionError("timed out waiting for $what")
    }
}
