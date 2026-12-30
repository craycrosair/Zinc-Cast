package com.zinccast.app

import android.Manifest
import android.content.ContentValues
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import android.provider.MediaStore
import android.view.accessibility.AccessibilityNodeInfo
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.zinccast.app.cast.FilmTracks
import com.zinccast.app.core.CastIntents
import com.zinccast.app.core.queue.QueueItem
import com.zinccast.app.core.queue.QueueKind
import com.zinccast.app.player.MatroskaIndex
import com.zinccast.app.player.PlaybackKeys
import com.zinccast.app.player.PlaybackMemory
import com.zinccast.app.player.PlayerActivity
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.net.Inet4Address
import java.net.InetAddress
import java.net.NetworkInterface
import java.net.ServerSocket
import java.net.Socket
import java.net.URI
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.concurrent.thread

/**
 * Subtitles and sound changed from the remote while a film from this phone plays on a TV: the real
 * [MainActivity], its real buttons and a scripted TV on this phone's own Wi-Fi address. What counts
 * is what the TV was given and asked to do.
 */
@RunWith(AndroidJUnit4::class)
class TvRemoteTest {
    private val instr = InstrumentationRegistry.getInstrumentation()
    private val ui get() = instr.uiAutomation
    private val ctx = instr.targetContext
    private val app = ctx.applicationContext as ZincApplication
    private val memory = PlaybackMemory.shared(ctx)
    private val tv = LanTv()
    private lateinit var scenario: ActivityScenario<MainActivity>
    private lateinit var film: Uri
    private lateinit var original: ByteArray

    @Before fun start() {
        app.prefs.coachmarkDone = true
        if (Build.VERSION.SDK_INT >= 33) ui.grantRuntimePermission(ctx.packageName, Manifest.permission.POST_NOTIFICATIONS)
        ParcelFileDescriptor.AutoCloseInputStream(ui.executeShellCommand("input keyevent KEYCODE_WAKEUP")).use { it.readBytes() }
        original = instr.context.assets.open("formats/tracks_700_1200.mkv").use { it.readBytes() }
        film = ctx.contentResolver.insert(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, ContentValues().apply {
            put(MediaStore.Video.Media.DISPLAY_NAME, "Film_${SystemClock.elapsedRealtime()}.mkv")
            put(MediaStore.Video.Media.MIME_TYPE, "video/x-matroska")
            put(MediaStore.Video.Media.RELATIVE_PATH, "Movies")
        })!!
        ctx.contentResolver.openOutputStream(film)!!.use { it.write(original) }
        memory.apply { load(); clear(); restoreLanguages(emptyList(), null) }
        scenario = ActivityScenario.launch(MainActivity::class.java)
        waitFor("the app") { app.isEngineReady && field("ready") == true && main { it.hasWindowFocus() } }
        runBlocking { app.engine.selectRenderer(app.engine.addRenderer(tv.url).id) }
    }

    @After fun stop() {
        runCatching { runBlocking { app.engine.stop() } }
        runCatching { app.phoneShares.stopAll() }
        runCatching { scenario.close() }
        tv.close()
        runCatching { ctx.contentResolver.delete(film, null, null) }
    }

    @Test fun subtitlesAndSoundChangeWhileTheFilmPlays() {
        cast()
        val first = tv.loads.single()
        assertArrayEquals("untouched as long as nobody chose", original, first.bytes)
        assertFalse(".srt" in first.metadata)

        openRemote()
        waitFor("what plays now") { button("Subtitles: Chosen by the TV. Change") && button("Audio: Chosen by the TV. Change") }

        // Another sound, from the same place.
        tv.jumpTo(125)
        waitFor("the TV's time on the remote") { text("2:0") }
        press("Audio: Chosen by the TV. Change")
        press("Audio: English \u00B7 Dub")
        val dub = nextLoad(2)
        assertEquals(listOf("Dub"), tracks(dub).sounds.map { it.name })
        assertEquals(original.size, dub.bytes!!.size)
        waitFor("the same place") { dub.goesOnAt(tv.seeks.lastOrNull()?.takeIf { it >= 124 }) }
        waitFor("the new sound's name") { button("Audio: English \u00B7 Dub. Change") }
        waitFor("the change to be over") { !text("Changing the audio") }

        // The film's own subtitles go along as a file, and an LG is told to show them.
        press("Subtitles: Chosen by the TV. Change")
        press("Subtitles: Spanish")
        val spanish = nextLoad(3)
        assertEquals("the sound stays", listOf("Dub"), tracks(spanish).sounds.map { it.name })
        assertEquals(listOf("spa"), tracks(spanish).subtitles.map { it.language })
        assertTrue(spanish.subtitles!!, "00:00:00,500 --> 00:00:01,500" in spanish.subtitles!! && "Hola" in spanish.subtitles!!)
        waitFor("subtitles switched on") { tv.subtitlesOn == 1 }

        // Later by half a second: the ones inside, which can't be moved, are out of the way.
        waitFor("the timing") { button("Subtitles: Spanish. Change") && !text("Changing the subtitles") }
        press("Subtitles: Spanish. Change")
        press("Missing, or not in time?")
        press("Subtitles 0.5 seconds later")
        press("Use this timing")
        val later = nextLoad(4)
        assertTrue(later.subtitles!!, "00:00:01,000 --> 00:00:02,000" in later.subtitles!!)
        assertTrue(tracks(later).subtitles.isEmpty())

        // Off.
        waitFor("the last change to be over") { button("Subtitles: Spanish. Change") && !text("Changing the subtitles") }
        press("Subtitles: Spanish. Change")
        press("Subtitles: Off")
        val off = nextLoad(5)
        assertFalse(".srt" in off.metadata)
        assertTrue(tracks(off).subtitles.isEmpty())
        waitFor("off on the remote") { button("Subtitles: Off. Change") }
        assertEquals(listOf("Dub"), tracks(off).sounds.map { it.name })
    }

    /** One TV says no at once; another says yes and then doesn't play. Either way the film comes back as it was. */
    @Test fun aTvThatRefusesGetsBackWhatItPlayed() {
        cast()
        openRemote()
        for (how in listOf(LanTv.Trouble.REFUSES, LanTv.Trouble.STOPS)) {
            val before = tv.loads.size
            waitFor("the last change to be over") { button("Audio: Chosen by the TV. Change") && !text("Going back") }
            tv.jumpTo(90)
            waitFor("the TV's time on the remote") { text("1:3") }
            tv.trouble = how
            press("Audio: Chosen by the TV. Change")
            press("Audio: English \u00B7 Dub")
            waitFor("both casts after $how: ${tv.loads.size}") { tv.loads.size == before + 2 && tv.loads.last().bytes != null }
            assertEquals(1, tracks(tv.loads[before]).sounds.size)
            assertArrayEquals("$how", original, tv.loads.last().bytes)
            waitFor("the reason") { text("couldn't play that") }
            waitFor("the same place") { tv.loads[before].goesOnAt(tv.seeks.lastOrNull()?.takeIf { it >= 89 }) }
            // Android's own media controls sent a "stop" up to nine seconds after this.
            Thread.sleep(14_000)
            assertEquals("the film goes on; ${stops()}", com.zinccast.core.PlaybackState.PLAYING, app.engine.playbackStatus().state)
        }
        instr.sendStatus(1, android.os.Bundle().apply { putString("late_stops", stops().size.toString()) })
    }

    /** What was chosen and where it stopped outlive the cast and the app; the next cast asks where to begin. */
    @Test fun theNextCastAsksWhereToBeginAndKeepsWhatWasChosen() {
        // From a list, not by the player's intent: the test library loses sight of a screen that got a new one.
        castByHand()
        nextLoad(1)
        waitFor("it to play") { app.engine.playbackStatus().state == com.zinccast.core.PlaybackState.PLAYING }
        openRemote()
        waitFor("what plays now") { button("Audio: Chosen by the TV. Change") }
        press("Audio: Chosen by the TV. Change")
        press("Audio: English \u00B7 Dub")
        nextLoad(2)
        waitFor("the change to be over") { button("Audio: English \u00B7 Dub. Change") && !text("Changing the audio") }
        tv.jumpTo(300)
        // As another start of the app would read it, without this one saying goodbye.
        val key = PlaybackKeys.of(film.toString())
        fun onDisk() = PlaybackMemory(File(ctx.filesDir, "playback_memory.json")).apply { load() }.get(key)
        waitFor("the place on the disk", 15_000) { (onDisk()?.positionMs ?: 0) >= 300_000 }
        assertEquals(1_200_000L, onDisk()!!.durationMs)
        assertEquals("eng", onDisk()!!.audioLanguage)
        // The app is swiped away; the TV plays on from this phone, and its place is still written down.
        scenario.close()
        tv.jumpTo(420)
        waitFor("the place without a screen", 20_000) { (onDisk()?.positionMs ?: 0) >= 420_000 }
        runBlocking { app.engine.stop() }
        scenario = ActivityScenario.launch(MainActivity::class.java)
        waitFor("the app") { field("ready") == true && main { it.hasWindowFocus() } }

        // Closing the question casts nothing.
        castByHand()
        waitFor("the question") { text("You stopped at 7:") && text(" of 20:00.") }
        press("Close")
        Thread.sleep(1_500)
        assertEquals(2, tv.loads.size)

        castByHand()
        pressStarting("Resume from 7:")
        assertEquals(listOf("Dub"), tracks(nextLoad(3)).sounds.map { it.name })
        waitFor("the same place") { (tv.seeks.lastOrNull() ?: 0) in 420..479 }

        val seeks = tv.seeks.size
        castByHand()
        press("Start over")
        assertEquals("the sound stays chosen", listOf("Dub"), tracks(nextLoad(4)).sounds.map { it.name })
        waitFor("it to play") { app.engine.playbackStatus().state == com.zinccast.core.PlaybackState.PLAYING }
        Thread.sleep(3_000)
        assertEquals("from the beginning", seeks, tv.seeks.size)
    }

    /** The controls that Android draws itself, in the notifications and on the lock screen, have the app's own Stop. */
    @Test fun androidsOwnControlsCanStopTheTv() {
        cast()
        val session = (field("notifications") as com.zinccast.app.media.MediaNotificationManager).mediaSession
        val controls = android.support.v4.media.session.MediaControllerCompat(ctx, session.sessionToken)
        fun stop() = controls.playbackState?.customActions?.firstOrNull { it.name == "Stop casting" }
        waitFor("a stop button") { stop() != null }
        shell("cmd statusbar expand-notifications")
        Thread.sleep(3_000)
        ui.takeScreenshot()?.copy(android.graphics.Bitmap.Config.ARGB_8888, false)?.let { full ->
            val small = android.graphics.Bitmap.createScaledBitmap(full, 360, 360 * full.height / full.width, true)
            val out = java.io.ByteArrayOutputStream()
            small.compress(android.graphics.Bitmap.CompressFormat.JPEG, 60, out)
            instr.sendStatus(1, android.os.Bundle().apply { putString("picture-controls", android.util.Base64.encodeToString(out.toByteArray(), android.util.Base64.NO_WRAP)) })
        }
        shell("cmd statusbar collapse")
        assertFalse("Stop" in tv.actions)
        controls.transportControls.sendCustomAction(stop()!!, null)
        waitFor("the TV to stop") { "Stop" in tv.actions }
    }

    /** Before 2026-12-30 this closed the app: the failure had no place on the screen while the TV plays. */
    @Test fun deadChannelsPickedWhileTheTvPlaysAreSaidAndTheAppStaysOpen() {
        cast()
        val dead = (1..3).map { com.zinccast.app.core.LiveChannel("Dead $it", "http://no-such-host-$it.invalid/live.m3u8", null, null, false) }
        for (c in dead) {
            main { a ->
                MainActivity::class.java.getDeclaredMethod("channelToTv", c.javaClass, List::class.java, Boolean::class.javaPrimitiveType)
                    .apply { isAccessible = true }.invoke(a, c, dead, true)
                Unit
            }
            // Any of the app's own words for it; each goes away again before the next.
            waitFor("the message for ${c.name}") { text("right now") || text("didn't answer") }
            waitFor("the message to go") { !text("right now") && !text("didn't answer") }
        }
        assertEquals("nothing dead was sent to the TV", 1, tv.loads.size)
        assertTrue("the app is still there", main { it.hasWindowFocus() })
    }

    // ------------------------------------------------------------------ helpers

    /** "Cast" on a video in a list. */
    private fun castByHand() = main { a ->
        MainActivity::class.java.getDeclaredMethod("castFromQueue", QueueItem::class.java, Long::class.javaObjectType).apply { isAccessible = true }
            .invoke(a, QueueItem(0, QueueKind.VIDEOS, film.toString(), "Film", "video/x-matroska", 0, 0), null)
        Unit
    }

    private fun pressStarting(name: String) = waitFor("'$name\u2026'") {
        node { it.isClickable && (it.contentDescription ?: it.text)?.startsWith(name) == true }?.performAction(AccessibilityNodeInfo.ACTION_CLICK) == true
    }

    private fun cast() {
        main {
            it.startActivity(Intent(ctx, MainActivity::class.java).setAction(PlayerActivity.ACTION_CAST)
                .putExtra(PlayerActivity.EXTRA_CAST_URL, film.toString()).putExtra(PlayerActivity.EXTRA_CAST_TITLE, "Film")
                .putExtra(CastIntents.EXTRA_NONCE, CastIntents.nonce()))
        }
        nextLoad(1)
        waitFor("it to play") { app.engine.playbackStatus().state == com.zinccast.core.PlaybackState.PLAYING }
    }

    private fun nextLoad(n: Int): LanTv.Load {
        waitFor("load $n of ${tv.loads.size}") { tv.loads.size >= n && tv.loads[n - 1].bytes != null }
        assertEquals(n, tv.loads.size)
        return tv.loads[n - 1]
    }

    private fun tracks(l: LanTv.Load): FilmTracks.Film {
        val file = File(ctx.cacheDir, "given.mkv").apply { writeBytes(l.bytes!!) }
        return MatroskaIndex.FileSource(file).use { FilmTracks.read(it)!! }
    }

    private fun shell(command: String) = ParcelFileDescriptor.AutoCloseInputStream(ui.executeShellCommand(command)).use { String(it.readBytes()) }

    private fun openRemote() = main { a -> MainActivity::class.java.getDeclaredMethod("openRemote").apply { isAccessible = true }.invoke(a); Unit }

    private fun field(name: String): Any? = main { a -> MainActivity::class.java.getDeclaredField(name).apply { isAccessible = true }.get(a) }

    private fun node(match: (AccessibilityNodeInfo) -> Boolean): AccessibilityNodeInfo? {
        fun look(n: AccessibilityNodeInfo?): AccessibilityNodeInfo? {
            if (n == null) return null
            if (match(n)) return n
            for (i in 0 until n.childCount) look(n.getChild(i))?.let { return it }
            return null
        }
        return look(ui.rootInActiveWindow)
    }

    private fun button(name: String) = node { it.isClickable && it.contentDescription?.toString() == name } != null
    private fun text(part: String) = node { it.text?.contains(part) == true } != null

    /** Its own words, or those of the line in it (a row reads out its lines). */
    private fun says(n: AccessibilityNodeInfo, name: String): Boolean {
        val own = n.contentDescription ?: n.text
        if (own != null) return own.toString() == name
        fun line(c: AccessibilityNodeInfo?): Boolean = c != null && !c.isClickable &&
            (c.text?.toString() == name || (0 until c.childCount).any { line(c.getChild(it)) })
        return (0 until n.childCount).any { line(n.getChild(it)) }
    }

    /** Also what has to be scrolled to. */
    private fun press(name: String) {
        waitFor("'$name'") {
            node { it.isClickable && says(it, name) }?.performAction(AccessibilityNodeInfo.ACTION_CLICK) == true ||
                run { node { it.isScrollable }?.performAction(AccessibilityNodeInfo.ACTION_SCROLL_FORWARD); false }
        }
        instr.waitForIdleSync()
    }

    private fun <T> main(block: (MainActivity) -> T): T {
        var r: Result<T>? = null
        scenario.onActivity { a -> r = runCatching { block(a) } }
        return r!!.getOrThrow()
    }

    private fun waitFor(what: String, ms: Long = 40_000, cond: () -> Boolean) {
        val end = SystemClock.elapsedRealtime() + ms
        while (SystemClock.elapsedRealtime() < end) { if (runCatching(cond).getOrDefault(false)) return; Thread.sleep(100) }
        val seen = ArrayList<String>()
        node { n -> (n.contentDescription ?: n.text)?.let { seen += it.toString() }; false }
        val all = ParcelFileDescriptor.AutoCloseInputStream(ui.executeShellCommand("logcat -d -v threadtime *:I")).use { String(it.readBytes()) }.lines()
            .filterNot { l -> listOf("ZincPlayback", "HWUI", "Choreographer", "audit", "GraphicsEnvironment", "OpenGLRenderer", "TestRunner").any { it in l } }
        val stop = all.indexOfLast { "casting stopped from the" in it }
        val log = (if (stop < 0) all.takeLast(60) else all.subList(maxOf(0, stop - 130), minOf(all.size, stop + 8))).map { it.take(260) }
        throw AssertionError("timed out waiting for $what; log=$log; loads=${tv.loads.size} seeks=${tv.seeks} actions=${tv.actions.takeLast(12)} on screen=$seen")
    }

    /** What the app's log says about casts that were stopped, or stops that were ignored. */
    private fun stops() = ParcelFileDescriptor.AutoCloseInputStream(ui.executeShellCommand("logcat -d --pid=${android.os.Process.myPid()} -s ZincMain:I"))
        .use { String(it.readBytes()) }.lines().filter { "stopped from the" in it || "was ignored" in it }

    /** An LG as far as this app sees one: fetches what it is given, plays, reports its time. */
    private class LanTv : java.io.Closeable {
        /** [was]: the second the TV had reached when it came. */
        class Load(val media: String, val metadata: String, val was: Int) {
            /** Going on from there; a slow emulator takes its time between the press and the TV. */
            fun goesOnAt(second: Int?) = second != null && second in was - 40..was + 2
            @Volatile var bytes: ByteArray? = null
            @Volatile var subtitles: String? = null
        }
        enum class Trouble { REFUSES, STOPS }

        /** A fresh emulator joins its Wi-Fi a moment after it says it is ready. */
        private val host: InetAddress = generateSequence {
            NetworkInterface.getNetworkInterfaces().toList().filter { it.isUp && !it.isLoopback }
                .flatMap { it.inetAddresses.toList() }.firstOrNull { it is Inet4Address && it.isSiteLocalAddress }.let { listOf(it) }
        }.take(60).onEach { if (it.single() == null) Thread.sleep(500) }.firstNotNullOf { it.single() }
        private val socket = ServerSocket(0, 50, host)
        val url = "http://${host.hostAddress}:${socket.localPort}/desc.xml"
        /** A TV of its own for each test: the engine refuses one that it knows at another address. */
        private val id = java.util.UUID.randomUUID().toString()
        val loads = CopyOnWriteArrayList<Load>()
        val seeks = CopyOnWriteArrayList<Int>()
        val actions = CopyOnWriteArrayList<String>()
        @Volatile var subtitlesOn = 0
        /** Happens with the next video only. */
        @Volatile var trouble: Trouble? = null
        @Volatile private var state = "NO_MEDIA_PRESENT"
        @Volatile private var placeMs = 0L
        @Volatile private var since = 0L

        init {
            thread(isDaemon = true) {
                while (!socket.isClosed) {
                    val s = runCatching { socket.accept() }.getOrNull() ?: break
                    thread(isDaemon = true) { runCatching { s.use(::answer) } }
                }
            }
        }

        fun jumpTo(seconds: Int) { placeMs = seconds * 1000L; since = SystemClock.elapsedRealtime() }
        private fun seconds() = ((placeMs + if (state == "PLAYING") SystemClock.elapsedRealtime() - since else 0) / 1000).toInt()
        private fun clock(s: Int) = "%02d:%02d:%02d".format(s / 3600, s / 60 % 60, s % 60)

        private fun fetch(address: String): ByteArray {
            val u = URI(address)
            // From the TV's own address: the phone hands the file to nobody else, and it may have two.
            val answer = Socket(InetAddress.getByName(u.host), u.port, host, 0).use { s ->
                s.soTimeout = 20_000
                s.getOutputStream().write("GET ${u.rawPath} HTTP/1.0\r\nHost: ${u.host}:${u.port}\r\n\r\n".toByteArray())
                s.getInputStream().readBytes()
            }
            val head = String(answer, 0, minOf(answer.size, 4_096), Charsets.ISO_8859_1)
            check(head.substringAfter(' ').startsWith("200")) { head.take(200) }
            return answer.copyOfRange(head.indexOf("\r\n\r\n") + 4, answer.size)
        }

        private fun answer(s: Socket) {
            val r = s.getInputStream().bufferedReader(Charsets.ISO_8859_1)
            val lines = generateSequence { r.readLine()?.takeIf { it.isNotEmpty() } }.toList()
            fun header(n: String) = lines.firstOrNull { it.startsWith("$n:", true) }?.substringAfter(':')?.trim()
            val body = CharArray(header("Content-Length")?.toInt() ?: 0).also { b -> var n = 0; while (n < b.size) n += r.read(b, n, b.size - n).also { check(it > 0) } }.concatToString()
            val action = header("SOAPACTION")?.trim('"')?.substringAfter('#')
            fun field(n: String) = Regex("<$n[^>]*>(.*?)</$n>", RegexOption.DOT_MATCHES_ALL).find(body)?.groupValues?.get(1)
                ?.replace("&lt;", "<")?.replace("&gt;", ">")?.replace("&quot;", "\"")?.replace("&amp;", "&")
            if (action != null && !action.startsWith("Get")) actions += action
            var fault = 0
            val inner = when (action) {
                "SetAVTransportURI" -> {
                    val load = Load(field("CurrentURI")!!, field("CurrentURIMetaData")!!, seconds())
                    load.bytes = try { fetch(load.media) } catch (e: Exception) { actions += "couldn't fetch ${load.media} from ${host.hostAddress}: $e"; throw e }
                    load.subtitles = Regex("http://[^<\"&]*\\.srt").find(load.metadata)?.let { String(fetch(it.value)) }
                    loads += load
                    state = "STOPPED"; placeMs = 0
                    if (trouble == Trouble.REFUSES) { trouble = null; fault = 714 }
                    ""
                }
                "Play" -> {
                    if (trouble == Trouble.STOPS) trouble = null
                    else { state = "PLAYING"; since = SystemClock.elapsedRealtime() }
                    ""
                }
                "Stop" -> { state = "STOPPED"; "" }
                "Pause" -> { placeMs = seconds() * 1000L; state = "PAUSED_PLAYBACK"; "" }
                "Seek" -> { val t = field("Target")!!.split(':').map { it.substringBefore('.').toInt() }; val to = t[0] * 3600 + t[1] * 60 + t[2]; seeks += to; jumpTo(to); "" }
                "X_SetSubtitle" -> { if (field("DesiredSubtitle") == "ON") subtitlesOn++; "" }
                "GetTransportInfo" -> "<CurrentTransportState>$state</CurrentTransportState><CurrentTransportStatus>OK</CurrentTransportStatus><CurrentSpeed>1</CurrentSpeed>"
                "GetPositionInfo" -> "<Track>1</Track><TrackDuration>00:20:00</TrackDuration><TrackURI></TrackURI><RelTime>${clock(seconds())}</RelTime>"
                "GetVolume" -> "<CurrentVolume>31</CurrentVolume>"
                "GetMute" -> "<CurrentMute>0</CurrentMute>"
                "GetProtocolInfo" -> "<Source></Source><Sink>http-get:*:video/x-matroska:*</Sink>"
                else -> ""
            }
            val known = action != null || lines.firstOrNull()?.contains("/desc.xml") == true
            val xml = when {
                fault != 0 -> """<?xml version="1.0"?><s:Envelope xmlns:s="http://schemas.xmlsoap.org/soap/envelope/"><s:Body><s:Fault><faultcode>s:Client</faultcode><faultstring>UPnPError</faultstring><detail><UPnPError xmlns="urn:schemas-upnp-org:control-1-0"><errorCode>$fault</errorCode><errorDescription>no</errorDescription></UPnPError></detail></s:Fault></s:Body></s:Envelope>"""
                action == null -> DESCRIPTION.replace("THIS_ONE", id)
                else -> """<?xml version="1.0"?><s:Envelope xmlns:s="http://schemas.xmlsoap.org/soap/envelope/"><s:Body><u:${action}Response xmlns:u="urn:schemas-upnp-org:service:AVTransport:1">$inner</u:${action}Response></s:Body></s:Envelope>"""
            }
            val status = if (!known) "404 Not Found" else if (fault != 0) "500 Internal Server Error" else "200 OK"
            s.getOutputStream().write("HTTP/1.1 $status\r\nContent-Type: text/xml\r\nConnection: close\r\nContent-Length: ${xml.length}\r\n\r\n$xml".toByteArray())
        }

        override fun close() = socket.close()

        private companion object {
            const val DESCRIPTION = """<?xml version="1.0"?><root xmlns="urn:schemas-upnp-org:device-1-0"><device><deviceType>urn:schemas-upnp-org:device:MediaRenderer:1</deviceType><friendlyName>Test TV</friendlyName><manufacturer>LG Electronics.</manufacturer><modelName>LG TV</modelName><UDN>uuid:THIS_ONE</UDN><serviceList><service><serviceType>urn:schemas-upnp-org:service:AVTransport:1</serviceType><controlURL>/avt</controlURL><eventSubURL>/evt</eventSubURL></service><service><serviceType>urn:schemas-upnp-org:service:RenderingControl:1</serviceType><controlURL>/rc</controlURL><eventSubURL>/rcevt</eventSubURL></service><service><serviceType>urn:schemas-upnp-org:service:ConnectionManager:1</serviceType><controlURL>/cm</controlURL><eventSubURL>/cmevt</eventSubURL></service></serviceList></device></root>"""
        }
    }
}
