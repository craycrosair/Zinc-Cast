package com.zinccast.app

import com.sun.net.httpserver.HttpServer
import com.zinccast.app.cast.CastSubtitleSource
import com.zinccast.app.cast.DlnaRemote
import com.zinccast.app.core.events
import com.zinccast.app.player.ItemMemory
import com.zinccast.app.player.PlaybackKeys
import com.zinccast.app.player.PlaybackMemory
import com.zinccast.app.player.SubtitleChoice
import com.zinccast.app.player.SubtitleImport
import com.zinccast.app.player.SubtitleLibrary
import com.zinccast.core.EngineEvent
import com.zinccast.core.EngineOptions
import com.zinccast.core.OwnedFile
import com.zinccast.core.PlaybackState
import com.zinccast.core.StreamHeaders
import com.zinccast.core.ZincEngine
import com.zinccast.core.ZincException
import com.zinccast.core.coreVersion
import com.zinccast.core.defaultEngineOptions
import com.zinccast.core.errorCode
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import java.net.InetSocketAddress
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicLong

/**
 * JVM integration tests of the UniFFI bridge. They exercise the generated Kotlin bindings,
 * loaded through JNA against the host build of `libzinc_ffi.so`, and a mock UPnP renderer
 * served by the JDK HTTP server on 127.0.0.1.
 *
 * Covered: binding load, suspend calls, typed errors and codes, event delivery as a Flow,
 * coroutine cancellation reaching Rust, listener removal, engine shutdown, and the peer-targeted
 * local media share used for Chromecast (served bytes, revocation, peer refusal).
 */
class ZincBridgeTest {

    private lateinit var server: HttpServer
    private lateinit var engine: ZincEngine
    private val actions = CopyOnWriteArrayList<String>()
    private val loadDelayMs = AtomicLong(0)
    @Volatile private var transportState = "NO_MEDIA_PRESENT"

    private val udn = "uuid:5a17ca57-0000-4000-8000-00000000b001"

    @Before
    fun setUp() {
        server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.executor = java.util.concurrent.Executors.newCachedThreadPool()
        server.createContext("/desc.xml") { ex ->
            val body = description().toByteArray()
            ex.sendResponseHeaders(200, body.size.toLong())
            ex.responseBody.use { it.write(body) }
        }
        server.createContext("/avt") { ex ->
            val action = ex.requestHeaders.getFirst("SOAPACTION")!!.trim('"').substringAfter('#')
            ex.requestBody.readBytes()
            actions += action
            if (action == "SetAVTransportURI" && loadDelayMs.get() > 0) {
                try {
                    Thread.sleep(loadDelayMs.get())
                } catch (_: InterruptedException) {
                }
            }
            val inner = when (action) {
                "SetAVTransportURI" -> { transportState = "STOPPED"; "" }
                "Play" -> { transportState = "PLAYING"; "" }
                "Pause" -> { transportState = "PAUSED_PLAYBACK"; "" }
                "Stop" -> { transportState = "STOPPED"; "" }
                "GetTransportInfo" -> "<CurrentTransportState>$transportState</CurrentTransportState><CurrentTransportStatus>OK</CurrentTransportStatus><CurrentSpeed>1</CurrentSpeed>"
                "GetPositionInfo" -> "<Track>1</Track><TrackDuration>00:02:00</TrackDuration><TrackURI>http://192.168.1.42/San_Andreas_Fault.mp4</TrackURI><RelTime>00:00:07</RelTime>"
                else -> ""
            }
            val body = soap(action, inner).toByteArray()
            try {
                ex.sendResponseHeaders(200, body.size.toLong())
                ex.responseBody.use { it.write(body) }
            } catch (_: java.io.IOException) {
                // Client already gone (cancelled request).
            }
        }
        server.start()
        engine = ZincEngine.withOptions(testOptions())
    }

    @After
    fun tearDown() {
        engine.shutdown()
        engine.close()
        server.stop(0)
    }

    private fun testOptions(): EngineOptions =
        defaultEngineOptions().copy(allowLoopback = true, statusPollIntervalMs = 100uL)

    private val location get() = "http://127.0.0.1:${server.address.port}/desc.xml"

    @Test
    fun bindingLoadsAndReportsVersion() {
        // The loaded native library reports the product's MAJOR.MINOR.PATCH (single source: version.properties;
        // the Rust crates carry no pre-release suffix, see VersionPolicyTest).
        val props = java.util.Properties().apply {
            java.io.File("../version.properties").inputStream().use { load(it) }
        }
        assertEquals(props.getProperty("VERSION_NAME").trim().substringBefore('-'), coreVersion())
    }

    @Test
    fun suspendCallsCastFlowAndStateFromRenderer() = runBlocking {
        val renderer = engine.addRenderer(location)
        assertEquals(udn, renderer.id)
        assertEquals("127.0.0.1", renderer.address)
        engine.selectRenderer(renderer.id)
        engine.cast("http://192.168.1.42/San_Andreas_Fault.mp4?token=t", "Quake")
        val status = engine.refreshStatus()
        assertEquals(PlaybackState.PLAYING, status.state)
        assertEquals(7_000uL, status.positionMs)
        assertEquals(120_000uL, status.durationMs)
        engine.pause()
        assertEquals(PlaybackState.PAUSED, engine.refreshStatus().state)
        assertTrue(actions.containsAll(listOf("SetAVTransportURI", "Play", "Pause", "GetTransportInfo")))
    }

    @Test
    fun typedErrorsWithStableCodes() = runBlocking {
        try {
            engine.play()
            fail("expected NoRendererSelected")
        } catch (e: ZincException.NoRendererSelected) {
            assertEquals("no_renderer_selected", errorCode(e))
        }
        try {
            engine.addRenderer("http://8.8.8.8/desc.xml")
            fail("expected InvalidEndpoint")
        } catch (e: ZincException.InvalidEndpoint) {
            assertEquals("invalid_endpoint", errorCode(e))
        }
        try {
            engine.cast("ftp://example.com/a.mp4", null)
            fail("expected an error")
        } catch (e: ZincException) {
            // No renderer is selected yet, so either category is acceptable here.
            assertTrue(errorCode(e) in setOf("unsupported_media", "no_renderer_selected"))
        }
    }

    /** libc through JNA: the JVM has no public way to get a raw descriptor to hand to Rust. */
    private interface LibC : com.sun.jna.Library {
        fun open(path: String, flags: Int): Int
        fun close(fd: Int): Int
    }
    private val libc: LibC by lazy { com.sun.jna.Native.load("c", LibC::class.java) }

    private fun openReadOnly(file: java.io.File): Int =
        libc.open(file.path, 0 /* O_RDONLY */).also { assertTrue("open ${file.name}", it >= 0) }

    @Test
    fun shareLocalMediaToServesTheGivenPeerUntilStopped() = runBlocking {
        val bytes = ByteArray(64 * 1024) { (it % 251).toByte() }
        val file = java.io.File.createTempFile("zc-share", ".mp4").apply { deleteOnExit(); writeBytes(bytes) }
        // The test engine allows loopback, so this JVM (127.0.0.1) is the receiver.
        val url = engine.shareLocalMediaTo(openReadOnly(file), "video/mp4", "clip.mp4", "127.0.0.1")
        assertTrue(url, url.startsWith("http://127.0.0.1:") && url.contains("/media/"))
        assertTrue(engine.isSharing())

        val conn = java.net.URI(url).toURL().openConnection() as java.net.HttpURLConnection
        try {
            assertEquals(200, conn.responseCode)
            assertEquals("video/mp4", conn.contentType)
            assertTrue(bytes.contentEquals(conn.inputStream.use { it.readBytes() }))
        } finally {
            conn.disconnect()
        }

        engine.stopSharing()
        assertFalse(engine.isSharing())
        val after = runCatching {
            val c = java.net.URI(url).toURL().openConnection() as java.net.HttpURLConnection
            try { c.responseCode } finally { c.disconnect() }
        }.getOrNull()
        assertTrue("revoked share still served: $after", after == null || after == 404)
    }

    /** Whether descriptor [fd] of this process is still open on [file] (robust to fd reuse). */
    private fun openOn(fd: Int, file: java.io.File): Boolean = runCatching {
        java.nio.file.Files.readSymbolicLink(java.nio.file.Paths.get("/proc/self/fd/$fd")).toString() == file.canonicalPath
    }.getOrDefault(false)

    @Test
    fun ownedFileDiscardIsIdempotentAndDropClosesAnUnsharedDescriptor() {
        val file = java.io.File.createTempFile("zc-owned", ".mp4").apply { deleteOnExit(); writeBytes(ByteArray(16)) }
        val fd = openReadOnly(file)
        val owned = OwnedFile.adopt(fd)
        assertTrue(owned.isOpen())
        assertTrue(openOn(fd, file))
        owned.discard()
        assertFalse(owned.isOpen())
        assertFalse("discard() must close the descriptor", openOn(fd, file))
        owned.discard() // idempotent: no double close
        owned.destroy()

        // Never shared, never closed: dropping the last reference closes it (DL-23).
        val fd2 = openReadOnly(file)
        OwnedFile.adopt(fd2).destroy()
        assertFalse("Drop must close the descriptor", openOn(fd2, file))

        try {
            OwnedFile.adopt(-1)
            fail("expected UnsupportedMedia for a bad descriptor")
        } catch (e: ZincException.UnsupportedMedia) {
            assertEquals("unsupported_media", errorCode(e))
        }
    }

    @Test
    fun cancelledBeforeTheShareRanTheDescriptorIsClosed() = runBlocking {
        // DL-23: the coroutine is cancelled before the Rust future is ever polled. The adopted
        // descriptor is not leaked: the caller's finally (discard) releases it.
        val file = java.io.File.createTempFile("zc-cancel", ".mp4").apply { deleteOnExit(); writeBytes(ByteArray(16)) }
        val fd = openReadOnly(file)
        val owned = OwnedFile.adopt(fd)
        val share = async(start = CoroutineStart.LAZY) { engine.shareFileTo(owned, "video/mp4", "clip.mp4", "127.0.0.1") }
        share.cancel()
        try { share.await(); fail("expected cancellation") } catch (_: kotlinx.coroutines.CancellationException) {}
        assertTrue(owned.isOpen())
        owned.discard(); owned.destroy()
        assertFalse(openOn(fd, file))
        assertFalse(engine.isSharing())
    }

    @Test
    fun aShareRefusedAfterTakingTheFileClosesItOnceInRust() = runBlocking {
        // The share takes the descriptor, then the engine refuses the peer: Rust closes it, and
        // the caller's discard() in finally is a no-op (no double close of a reused number).
        val file = java.io.File.createTempFile("zc-taken", ".mp4").apply { deleteOnExit(); writeBytes(ByteArray(16)) }
        val fd = openReadOnly(file)
        val owned = OwnedFile.adopt(fd)
        try {
            engine.shareFileTo(owned, "video/mp4", "clip.mp4", "8.8.8.8")
            fail("expected InvalidEndpoint for a non-LAN peer")
        } catch (e: ZincException.InvalidEndpoint) {
            assertEquals("invalid_endpoint", errorCode(e))
        }
        assertFalse("the refused share still took the descriptor", owned.isOpen())
        assertFalse("Rust closed the taken descriptor", openOn(fd, file))
        // A descriptor opened now may reuse the number; discard() must not touch it.
        val reused = openReadOnly(file)
        owned.discard(); owned.destroy()
        assertTrue("discard() closed an unrelated descriptor", openOn(reused, file))
        libc.close(reused)
        assertFalse(engine.isSharing())
    }

    @Test
    fun shareFileToTakesTheDescriptorExactlyOnce() = runBlocking {
        val bytes = ByteArray(4096) { (it % 251).toByte() }
        val file = java.io.File.createTempFile("zc-once", ".mp4").apply { deleteOnExit(); writeBytes(bytes) }
        val owned = OwnedFile.adopt(openReadOnly(file))
        val url = engine.shareFileTo(owned, "video/mp4", "clip.mp4", "127.0.0.1")
        assertFalse("the share took the descriptor", owned.isOpen())
        owned.discard() // no effect on the share
        val conn = java.net.URI(url).toURL().openConnection() as java.net.HttpURLConnection
        try {
            assertEquals(200, conn.responseCode)
            assertTrue(bytes.contentEquals(conn.inputStream.use { it.readBytes() }))
        } finally {
            conn.disconnect()
        }
        try {
            engine.shareFileTo(owned, "video/mp4", "clip.mp4", "127.0.0.1")
            fail("expected UnsupportedMedia for a second share of one file")
        } catch (e: ZincException.UnsupportedMedia) {
            assertEquals("unsupported_media", errorCode(e))
        }
        owned.destroy()
        engine.stopSharing()
        assertFalse(engine.isSharing())
    }

    @Test
    fun castWithHeadersRefusesInvalidHeadersAndSourcesTheTvCantGetThrough() = runBlocking {
        val r = engine.addRenderer(location)
        engine.selectRenderer(r.id)
        val injected = StreamHeaders("a\r\nX-Injected: 1", null, null)
        try {
            engine.castWithHeaders("https://cdn.example/a.m3u8", null, injected)
            fail("expected UnsupportedMedia for an injected header")
        } catch (e: ZincException.UnsupportedMedia) {
            assertEquals("unsupported_media", errorCode(e))
        }
        // A LAN source with headers can't be relayed (public sources only): refused, not sent.
        try {
            engine.castWithHeaders("http://192.168.1.42/a.mp4", null, StreamHeaders("VLC/3.0", null, null))
            fail("expected UnsupportedMedia for a headered LAN source")
        } catch (e: ZincException.UnsupportedMedia) {
            assertEquals("unsupported_media", errorCode(e))
        }
        assertFalse("nothing was sent to the TV", actions.any { it.contains("SetAVTransportURI") })
    }

    @Test
    fun shareLocalMediaToRefusesNonLanPeers() = runBlocking {
        val file = java.io.File.createTempFile("zc-share", ".jpg").apply { deleteOnExit(); writeBytes(ByteArray(16)) }
        for (peer in listOf("8.8.8.8", "::1", "fe80::1", "224.0.0.251", "not-an-address", "")) {
            try {
                engine.shareLocalMediaTo(openReadOnly(file), "image/jpeg", "Photo 1", peer)
                fail("expected InvalidEndpoint for '$peer'")
            } catch (e: ZincException.InvalidEndpoint) {
                assertEquals("invalid_endpoint", errorCode(e))
            }
            assertFalse(engine.isSharing())
        }
        try {
            engine.shareLocalMediaTo(-1, "image/jpeg", "Photo 1", "127.0.0.1")
            fail("expected UnsupportedMedia for a bad descriptor")
        } catch (e: ZincException.UnsupportedMedia) {
            assertEquals("unsupported_media", errorCode(e))
        }
    }

    @Test
    fun eventsAreDeliveredAsFlow() = runBlocking {
        val discovered = async(Dispatchers.IO) {
            withTimeout(5_000) { engine.events().first { it is EngineEvent.RendererDiscovered } }
        }
        delay(200) // let the collector subscribe
        engine.addRenderer(location)
        val ev = discovered.await() as EngineEvent.RendererDiscovered
        assertEquals(udn, ev.renderer.id)
    }

    @Test
    fun coroutineCancellationCancelsRustWork() = runBlocking {
        val r = engine.addRenderer(location)
        engine.selectRenderer(r.id)
        loadDelayMs.set(10_000)
        val started = System.nanoTime()
        try {
            withTimeout(300) { engine.cast("http://192.168.1.42/a.mp4", null) }
            fail("expected timeout")
        } catch (_: TimeoutCancellationException) {
        }
        assertTrue("returned promptly", (System.nanoTime() - started) / 1_000_000 < 2_000)
        // If cancellation had not reached Rust, the session actor would still be awaiting the
        // 10 s SetAVTransportURI and this cast would queue behind it. It completes quickly
        // only because the Rust future (and its HTTP request) was dropped.
        loadDelayMs.set(0)
        val second = System.nanoTime()
        engine.cast("http://192.168.1.42/b.mp4", null) // engine still usable
        assertTrue("actor was not blocked by the cancelled request", (System.nanoTime() - second) / 1_000_000 < 3_000)
    }

    @Test
    fun listenerRemovalAndShutdown() = runBlocking {
        val stream = engine.subscribe()
        assertEquals(1u, engine.subscriberCount())
        stream.unsubscribe()
        assertNull(stream.next())
        assertTrue(stream.isClosed())
        stream.close()
        assertEquals(0u, engine.subscriberCount())

        val collected = async(Dispatchers.IO) { engine.events().toList() }
        delay(200)
        engine.notifyNetworkChanged(true, "192.168.1.42")
        engine.shutdown()
        val events = withTimeout(5_000) { collected.await() }
        assertTrue(events.first() is EngineEvent.NetworkChanged)
        assertEquals(EngineEvent.EngineShutDown, events.last())
        assertTrue(engine.isShutDown())
        try {
            engine.play()
            fail("expected ShutDown")
        } catch (e: ZincException.ShutDown) {
            assertEquals("shut_down", errorCode(e))
        }
        assertFalse(engine.isDiscovering())
    }

    /** Adds a second mock TV with a volume and, unless [mute] is null, a mute control. */
    private fun volumeTv(volume: java.util.concurrent.atomic.AtomicInteger, mute: java.util.concurrent.atomic.AtomicBoolean?): String {
        server.createContext("/tv2.xml") { ex ->
            val rc = "<service><serviceType>urn:schemas-upnp-org:service:RenderingControl:1</serviceType><controlURL>/rc</controlURL></service>"
            val body = description().replace(udn, "$udn-2").replace("</serviceList>", "$rc</serviceList>").toByteArray()
            ex.sendResponseHeaders(200, body.size.toLong())
            ex.responseBody.use { it.write(body) }
        }
        server.createContext("/rc") { ex ->
            val action = ex.requestHeaders.getFirst("SOAPACTION")!!.trim('"').substringAfter('#')
            val asked = String(ex.requestBody.readBytes())
            fun arg(name: String) = asked.substringAfter("<$name>").substringBefore("</$name>")
            val inner = when (action) {
                "GetVolume" -> "<CurrentVolume>${volume.get()}</CurrentVolume>"
                "SetVolume" -> { volume.set(arg("DesiredVolume").toInt()); "" }
                "GetMute" -> mute?.let { "<CurrentMute>${if (it.get()) 1 else 0}</CurrentMute>" }
                "SetMute" -> mute?.let { it.set(arg("DesiredMute") == "1"); "" }
                else -> null
            }
            val body = (if (inner != null) soap(action, inner).replace("AVTransport", "RenderingControl") else INVALID_ACTION).toByteArray()
            ex.sendResponseHeaders(if (inner != null) 200 else 500, body.size.toLong())
            ex.responseBody.use { it.write(body) }
        }
        return "http://127.0.0.1:${server.address.port}/tv2.xml"
    }

    private fun tvOf(engine: ZincEngine) = object : DlnaRemote.Tv {
        override fun isTarget() = true
        override suspend fun volume() = engine.volume().toInt()
        override suspend fun muted() = engine.muted()
        override suspend fun setVolume(percent: Int) = engine.setVolume(percent.toUByte())
        override suspend fun setMuted(on: Boolean) = engine.setMuted(on)
        override fun changes() = object : DlnaRemote.Changes {
            private val stream = engine.volumeChanges()
            override suspend fun next() = stream.next()
            override fun stop() { stream.unsubscribe(); stream.destroy() }
        }
    }

    private suspend fun until(what: String, seen: () -> Boolean) {
        try { withTimeout(15_000) { while (!seen()) delay(20) } } catch (_: TimeoutCancellationException) { fail("waited for: $what") }
    }

    @Test
    fun theRemoteFollowsAndChangesTheTvsVolumeAndMute() = runBlocking {
        val volume = java.util.concurrent.atomic.AtomicInteger(12)
        val mute = java.util.concurrent.atomic.AtomicBoolean(false)
        engine.selectRenderer(engine.addRenderer(volumeTv(volume, mute)).id)
        engine.cast("http://192.168.1.42/a.mp4", null) // the engine asks for the volume only while something plays
        val before = engine.subscriberCount()
        val remote = DlnaRemote(this, tvOf(engine), System::currentTimeMillis, {}, { c, e -> fail("$c failed: $e") })
        remote.open("TV")
        until("the first reading") { remote.state.volumePercent == 12 && remote.state.muted == false }
        assertTrue(remote.state.showsVolume && remote.state.showsMute)

        remote.setMuted(true); remote.setVolume(30)
        until("the commands at the TV") { mute.get() && volume.get() == 30 && remote.state.pending.isEmpty() }
        assertEquals(true, remote.state.muted); assertEquals(30, remote.state.volumePercent)

        volume.set(44); mute.set(false) // the TV's own remote control
        until("the TV's own change") { remote.state.volumePercent == 44 && remote.state.muted == false }

        remote.close()
        until("the subscription to end") { engine.subscriberCount() == before }
    }

    @Test
    fun aTvWithoutMuteControlKeepsItsVolumeOnly() = runBlocking {
        engine.selectRenderer(engine.addRenderer(volumeTv(java.util.concurrent.atomic.AtomicInteger(5), mute = null)).id)
        val remote = DlnaRemote(this, tvOf(engine), System::currentTimeMillis, {}, { c, e -> fail("$c failed: $e") })
        remote.open("TV")
        until("the volume") { remote.state.showsVolume }
        delay(300)
        assertFalse(remote.state.showsMute)
        remote.close()
    }

    @Test
    fun aSubtitleFileCanBeServedAloneForAVideoFromTheWeb() = runBlocking {
        val srt = "1\n00:00:01,000 --> 00:00:02,000\nHello\n".toByteArray()
        val file = java.io.File.createTempFile("zc-subs", null).apply { writeBytes(srt) }
        val opened = openReadOnly(file)
        assertTrue(file.delete()) // the app keeps no copy: the open file stays readable
        val owned = OwnedFile.adopt(opened)
        val url = engine.shareFileTo(owned, "text/plain", "subtitles", "127.0.0.1")
        owned.destroy()
        val track = engine.attachSubtitles(url, listOf(srt), 0).single()
        val vtt = java.net.URI(track).toURL().readText()
        assertTrue(vtt, vtt.startsWith("WEBVTT") && vtt.contains("Hello"))
        engine.stopSharing()
    }

    @Test
    fun subtitlesAreServedBesideASharedVideoAsWebVttWithTheOffset() = runBlocking {
        val file = java.io.File.createTempFile("zc-subs", ".mp4").apply { deleteOnExit(); writeBytes(ByteArray(64)) }
        val srt = "1\n00:00:01,000 --> 00:00:02,000\nHello\n".toByteArray()
        val owned = OwnedFile.adopt(openReadOnly(file))
        val url = engine.shareFileTo(owned, "video/mp4", "clip.mp4", "127.0.0.1")
        owned.destroy()
        // The way the app does it: the file and the offset the player remembers for this video.
        val video = "content://media/external/video/media/7"
        val sub = SubtitleLibrary.ImportedSubtitle("a", "Film.srt", null, SubtitleImport.Format.SRT, "UTF-8", cues = 1, addedAt = 1)
        val memory = PlaybackMemory(java.io.File("unused"))
        memory.put(PlaybackKeys.of(video), ItemMemory(0, 0, null, SubtitleChoice.Imported(sub.id), 1_500, 1))
        val track = CastSubtitleSource(memory, filesOf(video, listOf(sub)) { String(srt) }) { media, f, offset -> engine.attachSubtitles(media!!, listOf(f), offset) }
            .prepare(video, chromecast = true, servedUrl = url).tracks.single().url
        val conn = java.net.URI(track).toURL().openConnection() as java.net.HttpURLConnection
        try {
            assertEquals(200, conn.responseCode)
            assertTrue(conn.contentType.startsWith("text/vtt"))
            assertEquals("the receiver's page is another origin", "*", conn.getHeaderField("Access-Control-Allow-Origin"))
            val vtt = String(conn.inputStream.use { it.readBytes() })
            assertTrue(vtt, vtt.startsWith("WEBVTT") && vtt.contains("00:00:02.500 --> 00:00:03.500") && vtt.contains("Hello"))
        } finally {
            conn.disconnect()
        }
        try {
            engine.attachSubtitles(url, listOf("not subtitles".toByteArray()), 0)
            fail("expected UnsupportedMedia")
        } catch (_: ZincException.UnsupportedMedia) {
        }
        engine.stopSharing()
        try {
            engine.attachSubtitles(url, listOf(srt), 0)
            fail("expected InvalidState once the video isn't shared")
        } catch (_: ZincException.InvalidState) {
        }
        Unit
    }

    private fun description() = """<?xml version="1.0"?>
<root xmlns="urn:schemas-upnp-org:device-1-0"><device>
<deviceType>urn:schemas-upnp-org:device:MediaRenderer:1</deviceType>
<friendlyName>JVM Mock</friendlyName><manufacturer>Zinc</manufacturer><modelName>T</modelName>
<UDN>$udn</UDN><serviceList><service>
<serviceType>urn:schemas-upnp-org:service:AVTransport:1</serviceType>
<controlURL>/avt</controlURL><eventSubURL>/evt</eventSubURL></service></serviceList></device></root>"""

    private fun soap(action: String, inner: String) =
        """<?xml version="1.0"?><s:Envelope xmlns:s="http://schemas.xmlsoap.org/soap/envelope/"><s:Body><u:${action}Response xmlns:u="urn:schemas-upnp-org:service:AVTransport:1">$inner</u:${action}Response></s:Body></s:Envelope>"""

    private companion object {
        const val INVALID_ACTION =
            """<?xml version="1.0"?><s:Envelope xmlns:s="http://schemas.xmlsoap.org/soap/envelope/"><s:Body><s:Fault><faultcode>s:Client</faultcode><faultstring>UPnPError</faultstring><detail><UPnPError xmlns="urn:schemas-upnp-org:control-1-0"><errorCode>401</errorCode><errorDescription>Invalid Action</errorDescription></UPnPError></detail></s:Fault></s:Body></s:Envelope>"""
    }
}
