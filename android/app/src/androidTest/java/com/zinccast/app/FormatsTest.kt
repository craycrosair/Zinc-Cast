package com.zinccast.app

import android.content.Context
import android.graphics.SurfaceTexture
import android.os.SystemClock
import android.security.NetworkSecurityPolicy
import android.view.Surface
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.analytics.AnalyticsListener
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.audio.DefaultAudioSink
import androidx.media3.exoplayer.audio.TeeAudioProcessor
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.zinccast.app.cast.FilmConverter
import com.zinccast.app.debug.DesignGalleryActivity
import com.zinccast.app.player.PlaybackController
import com.zinccast.app.player.PlaybackFailure
import com.zinccast.app.player.PlaybackRequest
import com.zinccast.app.player.SoftSound
import com.zinccast.app.player.SubtitleOffset
import com.zinccast.app.player.ZincRenderersFactory
import com.zinccast.core.ZincEngine
import com.zinccast.core.defaultEngineOptions
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.concurrent.thread
import kotlin.math.abs

/**
 * Formats and streams that used to stay silent, black or closed, through the app's real player and
 * the phone's real decoders. The files are made with ffmpeg: a test picture and one tone each, whose
 * pitch is the number in the file's name. "It has sound" means here that this pitch came out.
 */
@OptIn(UnstableApi::class)
@RunWith(AndroidJUnit4::class)
class FormatsTest {
    private val instr = InstrumentationRegistry.getInstrumentation()
    private val ctx: Context = instr.targetContext
    private val texture = SurfaceTexture(false)
    private val surface = Surface(texture)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private val server = Server()
    private var ctl: PlaybackController? = null
    /** Android gives the sound only to an app on screen, so the player gets one, as it has in real use. */
    private var screen: ActivityScenario<DesignGalleryActivity>? = null

    @After fun tearDown() {
        main { ctl?.release(); scope.cancel() }
        screen?.close(); server.close(); surface.release(); texture.release()
    }

    // ------------------------------------------------------------------ sound

    @Test fun theAppsOwnDecodersAreInThisBuild() = assertTrue(SoftSound.available)

    @Test fun dolbyDigital() { assertTone("ac3_500.mkv", 500, "FFmpeg ac3") }
    @Test fun dolbyDigitalPlus() { assertTone("eac3_600.mp4", 600, "FFmpeg eac3") }
    @Test fun dts() { assertTone("dts_700.mkv", 700, "FFmpeg dca") }
    @Test fun dolbyTrueHd() { assertTone("truehd_800.mkv", 800, "FFmpeg truehd") }
    @Test fun mpegLayerTwo() { assertTone("mp2_900.ts", 900) }
    @Test fun appleLossless() { assertTone("alac_1000.m4a", 1000) }
    @Test fun surroundSound() { assertTone("surround_1100.mkv", 1100, "FFmpeg ac3") }

    // ------------------------------------------------------------------ sound for a TV

    @Test fun aTvGetsTheSoundOfADtsFilm() = assertConverted("dts_700.mkv", 700, "DTS")
    @Test fun aTvGetsTheSoundOfATrueHdFilm() = assertConverted("truehd_800.mkv", 800, "Dolby TrueHD")

    /** Two DTS sounds in one language: the second one is asked for by its number. */
    @Test fun aTvGetsTheChosenOneOfTwoDtsSounds() = assertConverted("tracks_dts_700_1300.mkv", 1300, "DTS", nth = 1)

    /** Without converting: a few bytes of the file are changed while it is read, wherever a reader jumps to. */
    @Test fun aFileIsHandedOnWithOneOfItsSounds() = runBlocking {
        for (name in listOf("tracks_700_1200.mkv", "tracks_700_1200.mp4")) {
            val file = java.io.File(ctx.cacheDir, name).apply { writeBytes(asset(name)!!) }
            val film = com.zinccast.app.player.MatroskaIndex.FileSource(file).use { com.zinccast.app.cast.FilmTracks.read(it)!! }
            for ((n, hz) in listOf(700, 1200).withIndex()) {
                val patches = com.zinccast.app.cast.FilmTracks.patches(film, film.sounds[n], subtitles = true, keep = null)
                val want = file.readBytes().also { com.zinccast.app.cast.FilmTracks.apply(patches, 0, it, it.size) }
                val engine = ZincEngine.withOptions(defaultEngineOptions().copy(allowLoopback = true))
                try {
                    val open = android.os.ParcelFileDescriptor.open(file, android.os.ParcelFileDescriptor.MODE_READ_ONLY)
                    val fd = com.zinccast.app.cast.PatchedFile.open(ctx, open, patches).detachFd()
                    val served = engine.shareFileTo(com.zinccast.core.OwnedFile.adopt(fd), "video/x-matroska", name, "127.0.0.1")
                    org.junit.Assert.assertArrayEquals(name, want, fetch(served))
                    val from = want.size / 2 + 1
                    org.junit.Assert.assertArrayEquals(name, want.copyOfRange(from, want.size), fetch(served, from))
                } finally {
                    engine.shutdown(); engine.close()
                }
                val got = java.io.File(ctx.cacheDir, "one_sound_$name").apply { writeBytes(want) }
                assertTone(got.name, hz, uri = got.toURI().toString())
            }
        }
    }

    @Test fun onlyFilmsThatATvPlaysSilentlyAreAskedAbout() = runBlocking {
        for (file in listOf("ac3_500.mkv", "eac3_600.mp4", "mp2_900.ts")) assertNull(file, FilmConverter.look(ctx, copy(file))!!.silent)
        assertNull("no film at all", FilmConverter.look(ctx, java.io.File(ctx.cacheDir, "missing.mkv").toURI().toString()))
        assertNull(FilmConverter.open(ctx, copy("alac_1000.m4a"), emptyList(), 0))
    }

    /**
     * The whole way: [file] is cast to a scripted TV, which gets it from the phone as a TV would, with the
     * subtitles beside it. What arrived is played: it has its picture, and the tone comes from an ordinary
     * sound that Android and TVs decode by themselves.
     */
    private fun assertConverted(file: String, hz: Int, name: String, nth: Int? = null) = runBlocking {
        val uri = copy(file)
        val look = FilmConverter.look(ctx, uri)!!
        assertEquals(name, look.silent)
        assertTrue(look.convertible)
        val engine = ZincEngine.withOptions(defaultEngineOptions().copy(allowLoopback = true))
        val tv = Tv()
        val got = java.io.File(ctx.cacheDir, "converted_$hz.ts")
        try {
            engine.selectRenderer(engine.addRenderer(tv.url).id)
            val converter = FilmConverter.open(ctx, uri, emptyList(), 0, nth)!!
            val film = converter.film()
            val serving = scope.launch(Dispatchers.Default) { try { converter.serve(film) } finally { film.destroy() } }
            val srt = "1\n00:00:01,000 --> 00:00:02,000\nHello\n".toByteArray()
            assertTrue("the TV took the subtitles", engine.castConverted(film, "Film", uri, 0uL, srt, 500))
            assertEquals(uri, engine.refreshStatus().mediaUrl)
            got.writeBytes(fetch(tv.media!!))
            val subtitles = String(fetch(Regex("http://[^<\"&]*\\.srt").find(tv.metadata!!)!!.value))
            assertTrue(subtitles, "00:00:01,500 --> 00:00:02,500" in subtitles && "Hello" in subtitles)
            engine.stop()
            engine.stopSharing()
            withTimeout(20_000) { serving.join() } // nothing is left running
        } finally {
            engine.shutdown(); engine.close(); tv.close()
        }
        val used = assertTone(got.name, hz, uri = got.toURI().toString())
        assertFalse("decoded by $used", used!!.startsWith("FFmpeg"))
        play(got.toURI().toString())
        Unit
    }

    /** As a TV asks for it, in the plainest way there is. */
    private fun fetch(address: String, from: Int = 0): ByteArray {
        val u = java.net.URI(address)
        val answer = Socket(u.host, u.port).use { s ->
            s.soTimeout = 30_000
            s.getOutputStream().write("GET ${u.rawPath} HTTP/1.0\r\nHost: ${u.host}:${u.port}\r\n${if (from > 0) "Range: bytes=$from-\r\n" else ""}\r\n".toByteArray())
            s.getInputStream().readBytes()
        }
        val head = String(answer, 0, minOf(answer.size, 4_096), Charsets.ISO_8859_1)
        assertTrue(head.take(300), head.startsWith("HTTP/1.") && head.substringAfter(' ').startsWith(if (from > 0) "206" else "200") && "chunked" !in head.substringBefore("\r\n\r\n"))
        return answer.copyOfRange(head.indexOf("\r\n\r\n") + 4, answer.size)
    }

    /** A DLNA TV that says yes to everything and remembers what it was given. */
    private class Tv : java.io.Closeable {
        private val socket = ServerSocket(0, 50, InetAddress.getByName("127.0.0.1"))
        val url = "http://127.0.0.1:${socket.localPort}/desc.xml"
        @Volatile var media: String? = null
        @Volatile var metadata: String? = null
        @Volatile private var state = "NO_MEDIA_PRESENT"

        init {
            thread(isDaemon = true) {
                while (!socket.isClosed) {
                    val s = runCatching { socket.accept() }.getOrNull() ?: break
                    thread(isDaemon = true) { runCatching { s.use(::answer) } }
                }
            }
        }

        private fun answer(s: Socket) {
            val r = s.getInputStream().bufferedReader(Charsets.ISO_8859_1)
            val lines = generateSequence { r.readLine()?.takeIf { it.isNotEmpty() } }.toList()
            fun header(n: String) = lines.firstOrNull { it.startsWith("$n:", true) }?.substringAfter(':')?.trim()
            val body = CharArray(header("Content-Length")?.toInt() ?: 0).also { b -> var n = 0; while (n < b.size) n += r.read(b, n, b.size - n).also { check(it > 0) } }.concatToString()
            val action = header("SOAPACTION")?.trim('"')?.substringAfter('#')
            fun field(n: String) = Regex("<$n[^>]*>(.*?)</$n>", RegexOption.DOT_MATCHES_ALL).find(body)?.groupValues?.get(1)
                ?.replace("&lt;", "<")?.replace("&gt;", ">")?.replace("&quot;", "\"")?.replace("&amp;", "&")
            val inner = when (action) {
                "SetAVTransportURI" -> { media = field("CurrentURI"); metadata = field("CurrentURIMetaData"); state = "STOPPED"; "" }
                "Play" -> { state = "PLAYING"; "" }
                "Stop" -> { state = "STOPPED"; "" }
                "GetTransportInfo" -> "<CurrentTransportState>$state</CurrentTransportState><CurrentTransportStatus>OK</CurrentTransportStatus><CurrentSpeed>1</CurrentSpeed>"
                "GetPositionInfo" -> "<Track>1</Track><TrackDuration>00:00:02</TrackDuration><TrackURI></TrackURI><RelTime>00:00:01</RelTime>"
                else -> ""
            }
            val xml = if (action == null) DESCRIPTION else
                """<?xml version="1.0"?><s:Envelope xmlns:s="http://schemas.xmlsoap.org/soap/envelope/"><s:Body><u:${action}Response xmlns:u="urn:schemas-upnp-org:service:AVTransport:1">$inner</u:${action}Response></s:Body></s:Envelope>"""
            s.getOutputStream().write("HTTP/1.1 200 OK\r\nContent-Type: text/xml\r\nConnection: close\r\nContent-Length: ${xml.length}\r\n\r\n$xml".toByteArray())
        }

        override fun close() = socket.close()

        private companion object {
            const val DESCRIPTION = """<?xml version="1.0"?><root xmlns="urn:schemas-upnp-org:device-1-0"><device><deviceType>urn:schemas-upnp-org:device:MediaRenderer:1</deviceType><friendlyName>Test TV</friendlyName><manufacturer>Zinc</manufacturer><modelName>T</modelName><UDN>uuid:5a17ca57-0000-4000-8000-00000000c001</UDN><serviceList><service><serviceType>urn:schemas-upnp-org:service:AVTransport:1</serviceType><controlURL>/avt</controlURL><eventSubURL>/evt</eventSubURL></service></serviceList></device></root>"""
        }
    }

    /** Plays [file] with the app's own renderers and measures the pitch that leaves the decoder, which is returned. */
    private fun assertTone(file: String, hz: Int, decoder: String? = null, uri: String = copy(file)): String? {
        val heard = Heard()
        var used: String? = null
        var error: Exception? = null
        lateinit var player: ExoPlayer
        main {
            val renderers = object : ZincRenderersFactory(ctx, SubtitleOffset()) {
                override fun buildAudioSink(context: Context, enableFloatOutput: Boolean, enableAudioOutputPlaybackParams: Boolean): AudioSink =
                    DefaultAudioSink.Builder(context).setAudioProcessors(arrayOf(TeeAudioProcessor(heard))).build()
            }
            player = ExoPlayer.Builder(ctx, renderers).build()
            player.addAnalyticsListener(object : AnalyticsListener {
                override fun onAudioDecoderInitialized(e: AnalyticsListener.EventTime, name: String, ts: Long, ms: Long) { used = name }
                override fun onPlayerError(e: AnalyticsListener.EventTime, x: androidx.media3.common.PlaybackException) { error = x }
            })
            player.setVideoSurface(surface)
            player.setMediaItem(MediaItem.fromUri(uri))
            player.prepare(); player.play()
        }
        try {
            waitFor("$file to end; decoder=$used error=$error heard=${heard.seconds} s") { error != null || main { player.playbackState } == Player.STATE_ENDED }
            assertNull("$file: ${error?.cause}", error)
            if (decoder != null) assertEquals(decoder, used)
            assertTrue("$file: ${heard.seconds} s of sound", heard.seconds > 1.5)
            val pitch = heard.pitch()
            assertTrue("$file: heard $pitch Hz from $used", abs(pitch - hz) < hz * 0.02)
            return used
        } finally {
            main { player.release() }
        }
    }

    private class Heard : TeeAudioProcessor.AudioBufferSink {
        private var rate = 0; private var channels = 0
        private val samples = java.io.ByteArrayOutputStream()
        val seconds: Double get() = if (rate == 0) 0.0 else synchronized(samples) { samples.size() } / 2.0 / channels / rate
        override fun flush(sampleRateHz: Int, channelCount: Int, encoding: Int) {
            check(encoding == C.ENCODING_PCM_16BIT) { "encoding $encoding" }
            rate = sampleRateHz; channels = channelCount
        }
        override fun handleBuffer(buffer: ByteBuffer) {
            val b = ByteArray(buffer.remaining()); buffer.duplicate().get(b)
            synchronized(samples) { samples.write(b) }
        }
        /** Zero crossings of the loudest channel in the second after the first half. */
        fun pitch(): Double {
            val all = ByteBuffer.wrap(synchronized(samples) { samples.toByteArray() }).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer()
            fun at(i: Int, ch: Int) = all.get((rate / 2 + i) * channels + ch).toInt()
            val ch = (0 until channels).maxBy { c -> (0 until rate).sumOf { abs(at(it, c)).toLong() } }
            if ((0 until rate).maxOf { abs(at(it, ch)) } < 500) return 0.0
            return (1 until rate).count { (at(it - 1, ch) < 0) != (at(it, ch) < 0) } / 2.0
        }
    }

    // ------------------------------------------------------------------ streams

    @Test fun anUnencryptedStreamPlaysWithDolbySoundAndCanBeSkippedThrough() {
        val s = play("${server.url}/ac3_500.mkv")
        assertEquals("FFmpeg ac3", main { ctl!!.stats!!.audioDecoder })
        assertNull(s.notice)
        main { ctl!!.player.seekTo(2_500) }
        waitFor("playback after the skip") { main { ctl!!.player.currentPosition } > 3_000 }
    }

    /** The rest of the app stays as strict as before. */
    @Test fun unencryptedTrafficStaysClosedOutsideThePlayer() {
        assertFalse(NetworkSecurityPolicy.getInstance().isCleartextTrafficPermitted("127.0.0.1"))
        assertFalse(NetworkSecurityPolicy.getInstance().isCleartextTrafficPermitted("tv.example"))
        val refused = runCatching { java.net.URL("${server.url}/ac3_500.mkv").openStream().close() }.exceptionOrNull()
        assertTrue("$refused", refused is java.io.IOException)
        assertTrue(server.asked.isEmpty())
    }

    /** The list names only the picture; the sound is in the stream all the same. */
    @Test fun aChannelWhoseListHidesItsSoundHasSound() {
        play("${server.url}/hls_1300.m3u8")
        assertTrue(main { ctl!!.player.currentTracks.isTypeSelected(C.TRACK_TYPE_AUDIO) })
        assertTrue("audio decoder", main { ctl!!.stats!!.audioDecoder } != null)
    }

    /** A broadcast joined in the middle, with no clean restart picture: used to stay black. */
    @Test fun aBroadcastWithoutCleanRestartPicturesShowsItsPicture() { play("${server.url}/joined_1200.ts") }

    @Test fun redirectsAreFollowed() {
        play("${server.url}/moved/hls_1300.m3u8")
        assertTrue("/hls_1300.m3u8" in server.asked)
    }

    @Test fun aChannelGetsTheHeadersItsEntryAsksFor() {
        play("${server.url}/guarded/ac3_500.mkv", mapOf("User-Agent" to "Tv/1", "Referer" to "https://site.example/"))
    }

    @Test fun aRefusedStreamSaysWhy() {
        assertFails("/guarded/ac3_500.mkv", PlaybackFailure.Category.HTTP_RESTRICTED, "HTTP 403")
        assertFails("/gone.m3u8", PlaybackFailure.Category.HTTP_NOT_FOUND, "HTTP 404")
        assertFails("/country.m3u8", PlaybackFailure.Category.HTTP_RESTRICTED, "isn't allowed in your country")
        assertFails("/page", PlaybackFailure.Category.CONTAINER_UNSUPPORTED, "isn't a video format")
    }

    private fun assertFails(path: String, category: PlaybackFailure.Category, words: String) {
        open("${server.url}$path", emptyMap())
        waitFor("a reason for $path") { main { ctl!!.state.value.failure } != null }
        val f = main { ctl!!.state.value.failure }!!
        assertEquals(path, category, f.category)
        assertTrue("$path: ${f.message}", f.message.contains(words))
    }

    private fun open(url: String, headers: Map<String, String>) {
        if (screen == null) screen = ActivityScenario.launch(DesignGalleryActivity::class.java)
        main { openNow(url, headers) }
    }

    private fun openNow(url: String, headers: Map<String, String>) {
        val c = ctl ?: PlaybackController(ctx, scope).also { ctl = it; it.player.setVideoSurface(surface) }
        c.open(PlaybackRequest(url, "Test", null, headers))
    }

    /** Opens [url] and returns once its picture is shown and it has played for a second. */
    private fun play(url: String, headers: Map<String, String> = emptyMap()): PlaybackController.UiState {
        open(url, headers)
        waitFor("$url to play") {
            main { ctl!!.state.value.failure }?.let { throw AssertionError("$url: ${it.message} ${it.detail}") }
            main { ctl!!.stats!!.firstFrameMs >= 0 && ctl!!.player.currentPosition > 1_000 }
        }
        return main { ctl!!.state.value }
    }

    // ------------------------------------------------------------------ helpers

    private fun asset(name: String): ByteArray? = runCatching { instr.context.assets.open("formats/$name").use { it.readBytes() } }.getOrNull()

    private fun copy(name: String): String =
        java.io.File(ctx.cacheDir, name).apply { writeBytes(asset(name)!!) }.toURI().toString()

    private fun <T> main(block: () -> T): T {
        var r: Result<T>? = null
        instr.runOnMainSync { r = runCatching(block) }
        return r!!.getOrThrow()
    }

    private fun waitFor(what: String, ms: Long = 30_000, cond: () -> Boolean) {
        val end = SystemClock.elapsedRealtime() + ms
        while (SystemClock.elapsedRealtime() < end) { if (cond()) return; Thread.sleep(50) }
        throw AssertionError("timed out waiting for $what; ${main { ctl?.state?.value.toString() }} asked=${server.asked}")
    }

    /** An http server on this phone for the test files, with ranges, a redirect and the usual refusals. */
    private inner class Server : java.io.Closeable {
        private val socket = ServerSocket(0, 50, InetAddress.getByName("127.0.0.1"))
        val url = "http://127.0.0.1:${socket.localPort}"
        val asked = CopyOnWriteArrayList<String>()

        init {
            thread(isDaemon = true) {
                while (!socket.isClosed) {
                    val s = runCatching { socket.accept() }.getOrNull() ?: break
                    thread(isDaemon = true) { runCatching { s.use(::answer) } }
                }
            }
        }

        private fun answer(s: Socket) {
            val lines = s.getInputStream().bufferedReader(Charsets.ISO_8859_1).let { r -> generateSequence { r.readLine()?.takeIf { it.isNotEmpty() } }.toList() }
            val path = lines.first().split(' ')[1]
            asked += path
            fun header(n: String) = lines.firstOrNull { it.startsWith("$n: ", true) }?.substringAfter(": ")
            val out = s.getOutputStream()
            fun reply(status: String, body: ByteArray, vararg more: String) {
                out.write(("HTTP/1.1 $status\r\nContent-Length: ${body.size}\r\n" + more.joinToString("") { "$it\r\n" } + "\r\n").toByteArray())
                out.write(body); out.flush()
            }
            val none = ByteArray(0)
            when {
                path == "/country.m3u8" -> return reply("451 Unavailable For Legal Reasons", none)
                path == "/page" -> return reply("200 OK", "<!doctype html><html><body>Sign in</body></html>".toByteArray(), "Content-Type: text/html")
                path.startsWith("/moved/") -> return reply("302 Found", none, "Location: ../${path.substringAfterLast('/')}")
                path.startsWith("/guarded/") && (header("User-Agent") != "Tv/1" || header("Referer") != "https://site.example/") -> return reply("403 Forbidden", none)
            }
            val body = asset(path.substringAfterLast('/')) ?: return reply("404 Not Found", none)
            val from = header("Range")?.removePrefix("bytes=")?.substringBefore('-')?.toIntOrNull()
                ?: return reply("200 OK", body, "Accept-Ranges: bytes")
            if (from >= body.size) return reply("416 Range Not Satisfiable", none, "Content-Range: bytes */${body.size}")
            val to = header("Range")!!.substringAfter('-').toIntOrNull()?.coerceAtMost(body.size - 1) ?: (body.size - 1)
            reply("206 Partial Content", body.copyOfRange(from, to + 1), "Accept-Ranges: bytes", "Content-Range: bytes $from-$to/${body.size}")
        }

        override fun close() = socket.close()
    }
}
