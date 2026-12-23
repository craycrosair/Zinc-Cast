package com.zinccast.app

import androidx.media3.common.C
import androidx.media3.common.MimeTypes
import com.zinccast.app.player.HlsManifestFix
import com.zinccast.app.player.PickedStream
import com.zinccast.app.player.PlainHttp
import com.zinccast.app.player.PlaybackFailure
import com.zinccast.app.player.SoftSound
import com.zinccast.app.player.StreamHttpDataSource
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.EOFException
import java.io.File
import java.io.IOException
import java.net.InetAddress
import java.net.ProtocolException
import java.net.ServerSocket
import java.net.SocketTimeoutException
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.concurrent.thread

/** The player's own client for unencrypted streams, against a real socket on this computer. */
class PlainHttpTest {
    private val server = ServerSocket(0, 8, InetAddress.getByName("127.0.0.1"))
    private val requests = CopyOnWriteArrayList<String>()
    private val base get() = "http://127.0.0.1:${server.localPort}"

    @After fun stop() = server.close()

    /** Answers every connection with [answer] and hangs up (unless [hang]). */
    private fun serve(answer: ByteArray, hang: Boolean = false) {
        thread(isDaemon = true) {
            while (!server.isClosed) {
                val s = runCatching { server.accept() }.getOrNull() ?: break
                val head = StringBuilder()
                val input = s.getInputStream()
                while (!head.endsWith("\r\n\r\n")) { val c = input.read(); if (c < 0) break; head.append(c.toChar()) }
                requests += head.toString()
                runCatching { s.getOutputStream().write(answer); s.getOutputStream().flush() }
                if (!hang) s.close()
            }
        }
    }

    private fun serve(answer: String, hang: Boolean = false) = serve(answer.toByteArray(Charsets.ISO_8859_1), hang)
    private fun get(url: String, headers: Map<String, String> = emptyMap(), readMs: Int = 5_000) =
        PlainHttp.get(url, headers, connectTimeoutMs = 5_000, readTimeoutMs = readMs)

    @Test fun sendsTheRequestTheServerNeeds() {
        serve("HTTP/1.1 200 OK\r\nContent-Length: 2\r\n\r\nhi")
        get("$base/live/a b.m3u8?x=1#part", mapOf("User-Agent" to "Tv/1", "Referer" to "https://site.example/", "Range" to "bytes=5-")).use {
            assertEquals("hi", it.body.readBytes().toString(Charsets.US_ASCII))
        }
        val lines = requests.single().split("\r\n")
        assertEquals("GET /live/a%20b.m3u8?x=1 HTTP/1.1", lines[0])
        assertTrue("Host: 127.0.0.1:${server.localPort}" in lines)
        assertTrue("User-Agent: Tv/1" in lines)
        assertTrue("Referer: https://site.example/" in lines)
        assertTrue("Range: bytes=5-" in lines)
        assertTrue("Accept-Encoding: identity" in lines)
    }

    @Test fun aHeaderCannotSmuggleInAnother() {
        serve("HTTP/1.1 200 OK\r\nContent-Length: 0\r\n\r\n")
        get("$base/", mapOf("User-Agent" to "a\r\nCookie: x=1", "Bad Name" to "v", "Referer" to "ok")).close()
        assertFalse(requests.single().contains("Cookie"))
        assertFalse(requests.single().contains("Bad Name"))
        assertTrue(requests.single().contains("Referer: ok"))
    }

    @Test fun readsChunkedAnswers() {
        serve("HTTP/1.1 200 OK\r\nTransfer-Encoding: chunked\r\nContent-Length: 1\r\n\r\n5;x=1\r\nhello\r\n1\r\n!\r\n0\r\n\r\n")
        get("$base/").use {
            assertEquals(-1, it.length)
            assertEquals("hello!", it.body.readBytes().toString(Charsets.US_ASCII))
        }
    }

    @Test fun readsStreamsWithoutALengthAndOldRadioServers() {
        serve("ICY 200 OK\r\ncontent-type: video/mp2t\r\n\r\nabc")
        get("$base/").use {
            assertEquals(200, it.status)
            assertEquals("video/mp2t", it.header("Content-Type"))
            assertEquals(-1, it.length)
            assertEquals("abc", it.body.readBytes().toString(Charsets.US_ASCII))
        }
    }

    @Test fun aCutOffFileIsAnErrorNotAnEnd() {
        serve("HTTP/1.1 200 OK\r\nContent-Length: 10\r\n\r\nabc")
        get("$base/").use { r -> assertThrows(EOFException::class.java) { r.body.readBytes() } }
    }

    @Test fun reportsErrorsAndSkipsInterimAnswers() {
        serve("HTTP/1.1 100 Continue\r\n\r\nHTTP/1.1 451 Unavailable For Legal Reasons\r\nX-A: 1\r\nx-a: 2\r\n\r\n")
        get("$base/").use {
            assertEquals(451, it.status)
            assertEquals("Unavailable For Legal Reasons", it.message)
            assertEquals(listOf("1", "2"), it.headers["X-A"])
        }
    }

    @Test fun refusesWhatIsNotHttp() {
        serve("SSH-2.0-OpenSSH\r\n")
        assertThrows(ProtocolException::class.java) { get("$base/") }
        assertThrows(ProtocolException::class.java) { get("https://a.example/") }
        assertThrows(ProtocolException::class.java) { get("http:///nohost") }
    }

    @Test fun theAnswersHeadIsBounded() {
        serve("HTTP/1.1 200 OK\r\n" + "X-Fill: ${"a".repeat(1_000)}\r\n".repeat(100) + "\r\n")
        assertThrows(ProtocolException::class.java) { get("$base/") }
    }

    @Test fun aSilentServerTimesOut() {
        serve("HTTP/1.1 200 OK\r\n", hang = true)
        assertThrows(SocketTimeoutException::class.java) { get("$base/", readMs = 300) }
    }

    @Test fun aRefusedAddressIsNeverContacted() {
        serve("HTTP/1.1 200 OK\r\n\r\n")
        assertThrows(PlainHttp.LocalAddressException::class.java) { PlainHttp.get("$base/", emptyMap(), 1_000, 1_000, allow = { false }) }
        assertTrue(requests.isEmpty())
    }
}

class StreamRulesTest {
    private fun redirect(from: String, status: Int, location: String?) =
        StreamHttpDataSource.redirectTarget(from, status, if (location == null) emptyMap() else mapOf("location" to listOf(location)))

    @Test fun redirectsLeadToWebLinksOnly() {
        assertEquals("https://b.example/x", redirect("http://a.example/l", 302, "https://b.example/x"))
        assertEquals("http://a.example/live/two.m3u8", redirect("http://a.example/live/one.m3u8", 301, "two.m3u8"))
        assertEquals("http://a.example/x%20y", redirect("http://a.example/l", 307, "/x y"))
        assertNull(redirect("http://a.example/l", 302, "file:///data/data/x"))
        assertNull(redirect("http://a.example/l", 302, "content://media/1"))
        assertNull(redirect("http://a.example/l", 302, null))
        assertNull(redirect("http://a.example/l", 200, "https://b.example/"))
        assertNull(redirect("http://a.example/l", 404, "https://b.example/"))
    }

    @Test fun aPublicStreamCannotReachTheHomeNetwork() {
        val router = InetAddress.getByName("192.168.1.1")
        val public = InetAddress.getByName("93.184.216.34")
        val picked = PickedStream()
        assertFalse(picked.allows("192.168.1.1", router))
        picked.set("https://93.184.216.34/list.m3u8")
        assertTrue(picked.allows("93.184.216.34", public))
        assertTrue(picked.allows("other.example", public))
        assertFalse(picked.allows("192.168.1.1", router))
        assertFalse(picked.allows("innocent.example", router))
        // The person's own server, and what it lists on their network.
        picked.set("http://192.168.1.20:8080/tv.m3u8")
        assertTrue(picked.allows("192.168.1.20", InetAddress.getByName("192.168.1.20")))
        assertTrue(picked.allows("192.168.1.21", InetAddress.getByName("192.168.1.21")))
        // The next item starts afresh.
        picked.set("https://93.184.216.34/list.m3u8")
        assertFalse(picked.allows("192.168.1.21", InetAddress.getByName("192.168.1.21")))
    }

    @Test fun knowsLocalAddresses() {
        for (a in listOf("127.0.0.1", "10.0.0.1", "172.16.4.4", "192.168.0.9", "169.254.1.1", "100.64.0.1", "0.0.0.0", "::1", "fd00::1", "fe80::1"))
            assertTrue(a, PlainHttp.isLocal(InetAddress.getByName(a)))
        for (a in listOf("8.8.8.8", "100.128.0.1", "172.32.0.1", "2001:4860:4860::8888"))
            assertFalse(a, PlainHttp.isLocal(InetAddress.getByName(a)))
    }

    /** The door for unencrypted streams is in the player only. */
    @Test fun nothingOutsideThePlayerUsesThePlainClient() {
        val root = File("src/main/java/com/zinccast/app")
        assertTrue(root.isDirectory)
        val users = root.walkTopDown().filter { it.extension == "kt" && it.parentFile.name != "player" }
            .filter { f -> f.readText().let { "PlainHttp" in it || "StreamHttpDataSource" in it } }.map { it.name }.toList()
        assertEquals(emptyList<String>(), users)
    }

    @Test fun aManifestThatNamesOnlyHalfIsNotBelieved() {
        fun line(attrs: String) = "#EXTM3U\n#EXT-X-STREAM-INF:BANDWIDTH=1,$attrs\nv.m3u8"
        // Pictures only named, and no separate sound: the player would never look for the sound.
        assertFalse(HlsManifestFix.repair(line("CODECS=\"avc1.4d401f\""))!!.contains("CODECS"))
        // Sound only named, although there is a picture size.
        assertFalse(HlsManifestFix.repair(line("CODECS=\"mp4a.40.2\",RESOLUTION=640x360"))!!.contains("CODECS"))
        // Sound comes as a stream of its own, or this really is sound only: believed.
        assertNull(HlsManifestFix.repair(line("CODECS=\"avc1.4d401f\",AUDIO=\"aac\"")))
        assertNull(HlsManifestFix.repair(line("CODECS=\"mp4a.40.2\"")))
        assertNull(HlsManifestFix.repair("#EXTM3U\n#EXT-X-I-FRAME-STREAM-INF:BANDWIDTH=1,CODECS=\"avc1.4d401f\",URI=\"i.m3u8\""))
    }

    @Test fun protectedVideoIsNamedAsSuch() {
        val v = PlaybackFailure.TrackInfo(C.TRACK_TYPE_VIDEO, MimeTypes.VIDEO_H264, supported = false, protected = true)
        val a = PlaybackFailure.TrackInfo(C.TRACK_TYPE_AUDIO, MimeTypes.AUDIO_AAC, supported = true)
        val verdict = PlaybackFailure.assessTracks(listOf(v, a)) as PlaybackFailure.TrackVerdict.Unplayable
        assertEquals(PlaybackFailure.Category.DRM, verdict.failure.category)
        assertTrue(verdict.failure.message.contains("copy-protected"))
        assertTrue(PlaybackFailure.assessTracks(listOf(v.copy(supported = true), a)) is PlaybackFailure.TrackVerdict.Ok)
    }

    @Test fun refusalsGetTheirOwnWords() {
        val local = PlaybackFailure.classify(androidx.media3.common.PlaybackException.ERROR_CODE_IO_UNSPECIFIED,
            IOException(PlainHttp.LocalAddressException()), null, offline = false)
        assertEquals(PlaybackFailure.Category.LOCAL_ADDRESS, local.category)
        assertFalse(local.retryable)
        assertFalse(PlaybackFailure.isTransient(IOException(PlainHttp.LocalAddressException())))
    }

    @Test fun ownSoundDecodersCoverWhatPhonesLack() {
        for (m in listOf(MimeTypes.AUDIO_AC3, MimeTypes.AUDIO_E_AC3, MimeTypes.AUDIO_E_AC3_JOC, MimeTypes.AUDIO_DTS, MimeTypes.AUDIO_DTS_HD,
            MimeTypes.AUDIO_TRUEHD, MimeTypes.AUDIO_MPEG_L2, MimeTypes.AUDIO_ALAC))
            assertTrue(m, SoftSound.decoderName(m) != null)
        assertNull(SoftSound.decoderName(MimeTypes.VIDEO_MPEG2))
        assertNull(SoftSound.decoderName(null))
        assertEquals(setOf(MimeTypes.AUDIO_E_AC3, MimeTypes.AUDIO_E_AC3_JOC), SoftSound.sameDecoder(MimeTypes.AUDIO_E_AC3))
        // Every decoder the app asks for is one the build puts in.
        val script = File("../../scripts/build-native.sh").readText()
        for (d in listOf("mp3float", "mp1float", "mp2float", "aac", "alac", "ac3", "eac3", "truehd", "dca"))
            assertTrue(d, Regex("\\b$d\\b").containsMatchIn(script))
        assertArrayEquals(byteArrayOf(0, 0, 0, 14) + "alac".toByteArray() + byteArrayOf(0, 0, 0, 0, 7, 8), SoftSound.setup(
            androidx.media3.common.Format.Builder().setSampleMimeType(MimeTypes.AUDIO_ALAC).setInitializationData(listOf(byteArrayOf(7, 8))).build()))
    }
}
