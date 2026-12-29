package com.zinccast.app

import androidx.media3.common.C
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackException
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.HttpDataSource
import com.zinccast.app.core.LiveChannel
import com.zinccast.app.core.StreamRequestHeaders
import com.zinccast.app.player.ChannelQueue
import com.zinccast.app.player.Levels
import com.zinccast.app.player.MatroskaIndex
import com.zinccast.app.player.PlaybackFailure
import com.zinccast.app.player.PlaybackFailure.Category
import com.zinccast.app.player.PlaybackRequest
import com.zinccast.app.player.PlaybackStats
import com.zinccast.app.player.PlayerActivity
import com.zinccast.app.player.RecoveryPolicy
import com.zinccast.app.player.StallDetector
import com.zinccast.app.player.StreamType
import com.zinccast.app.player.ZincPlayers
import com.zinccast.app.player.sourceId
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.net.ConnectException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.security.cert.CertificateException
import javax.net.ssl.SSLHandshakeException
import javax.net.ssl.SSLPeerUnverifiedException
import kotlin.random.Random

/** Builds small but structurally real Matroska files (EBML, Segment, Info, Clusters, Cues, Chapters). */
object Mkv {
    fun id(v: Long): ByteArray { val n = (64 - java.lang.Long.numberOfLeadingZeros(v) + 7) / 8; return ByteArray(n) { (v shr (8 * (n - 1 - it))).toByte() } }
    fun size(n: Long, width: Int = 8): ByteArray { val b = ByteArray(width); var x = n or (1L shl (7 * width)); for (i in width - 1 downTo 0) { b[i] = x.toByte(); x = x shr 8 }; return b }
    val UNKNOWN = byteArrayOf(0x01, 0xFF.toByte(), 0xFF.toByte(), 0xFF.toByte(), 0xFF.toByte(), 0xFF.toByte(), 0xFF.toByte(), 0xFF.toByte())
    fun el(i: Long, payload: ByteArray) = id(i) + size(payload.size.toLong()) + payload
    fun uint(i: Long, v: Long, width: Int = 8) = el(i, ByteArray(width) { (v shr (8 * (width - 1 - it))).toByte() })
    fun str(i: Long, s: String) = el(i, s.toByteArray())
    fun float8(i: Long, d: Double) = el(i, java.nio.ByteBuffer.allocate(8).putDouble(d).array())

    val header = el(0x1A45DFA3, str(0x4282, "matroska"))
    fun info(durationMs: Double?) = el(0x1549A966, uint(0x2AD7B1, 1_000_000) + (durationMs?.let { float8(0x4489, it) } ?: ByteArray(0)))
    val tracks = el(0x1654AE6B, el(0xAE, uint(0xD7, 1, 1) + uint(0x83, 1, 1) + str(0x86, "V_MPEG4/ISO/AVC")))
    fun cluster(ms: Long, unknownSize: Boolean = false): ByteArray {
        val body = uint(0xE7, ms) + el(0xA3, byteArrayOf(0x81.toByte(), 0, 0, 0x80.toByte()) + ByteArray(300) { 7 })
        return if (unknownSize) id(0x1F43B675) + UNKNOWN + body else el(0x1F43B675, body)
    }
    fun chapters(vararg atoms: Triple<Long, String, Boolean>, defaultEdition: Boolean = true) = el(0x1043A770, el(0x45B9,
        uint(0x45DB, if (defaultEdition) 1 else 0, 1) + atoms.fold(ByteArray(0)) { acc, (ms, title, hidden) ->
            acc + el(0xB6, uint(0x73C4, ms + 1) + uint(0x91, ms * 1_000_000) + uint(0x98, if (hidden) 1 else 0, 1) + el(0x80, str(0x85, title)))
        }))

    data class Built(val bytes: ByteArray, val clusterOffsets: List<Long>)

    /** Segment children in order; cluster offsets are absolute. */
    fun file(children: List<ByteArray>, unknownSegment: Boolean = false, clusterMarker: (ByteArray) -> Boolean = { it.size > 4 && it[0] == 0x1F.toByte() && it[1] == 0x43.toByte() }): Built {
        val body = ByteArrayOutputStream()
        val segHeaderLen = 4 + 8
        val base = header.size + segHeaderLen
        val offsets = ArrayList<Long>()
        for (c in children) { if (clusterMarker(c)) offsets += (base + body.size()).toLong(); body.write(c) }
        val seg = id(0x18538067) + (if (unknownSegment) UNKNOWN else size(body.size().toLong())) + body.toByteArray()
        return Built(header + seg, offsets)
    }

    fun source(b: ByteArray) = object : MatroskaIndex.Source {
        override val length = b.size.toLong()
        override fun read(pos: Long, dst: ByteArray, off: Int, len: Int): Int {
            if (pos >= b.size) return -1
            val n = minOf(len, b.size - pos.toInt()); System.arraycopy(b, pos.toInt(), dst, off, n); return n
        }
    }
}

class MatroskaIndexTest {
    private val clusters = (0 until 6).map { Mkv.cluster(it * 5_000L) }

    @Test fun cuelessFileIsIndexedByCluster() {
        val f = Mkv.file(listOf(Mkv.info(30_000.0), Mkv.tracks) + clusters)
        val l = MatroskaIndex.scan(Mkv.source(f.bytes))!!
        assertFalse(l.hasCues)
        assertTrue(l.canIndex)
        assertEquals(f.clusterOffsets, l.clusterPositions.toList())
        assertEquals((0 until 6).map { it * 5_000_000L }, l.clusterTimesUs.toList())
        assertEquals(30_000_000L, l.durationUs)
    }

    @Test fun fileWithReachableCuesIsLeftToMedia3() {
        // SeekHead → Cues (position relative to segment data start).
        val cues = Mkv.el(0x1C53BB6B, Mkv.el(0xBB, Mkv.uint(0xB3, 0)))
        val placeholderSeek = { pos: Long -> Mkv.el(0x114D9B74, Mkv.el(0x4DBB, Mkv.el(0x53AB, Mkv.id(0x1C53BB6B)) + Mkv.uint(0x53AC, pos))) }
        val head = placeholderSeek(0)
        val before = head.size + Mkv.info(30_000.0).size + Mkv.tracks.size
        val f = Mkv.file(listOf(placeholderSeek(before.toLong()), Mkv.info(30_000.0), Mkv.tracks, cues) + clusters)
        val l = MatroskaIndex.scan(Mkv.source(f.bytes))!!
        assertTrue(l.hasCues)
        assertFalse(l.canIndex)
        assertEquals(0, l.clusterPositions.size)
    }

    @Test fun seekHeadPointingPastTheEndDoesNotCountAsCues() {
        // Truncated download: the index the SeekHead promises isn't there → must still index clusters.
        val head = Mkv.el(0x114D9B74, Mkv.el(0x4DBB, Mkv.el(0x53AB, Mkv.id(0x1C53BB6B)) + Mkv.uint(0x53AC, 9_999_999)))
        val l = MatroskaIndex.scan(Mkv.source(Mkv.file(listOf(head, Mkv.info(30_000.0)) + clusters).bytes))!!
        assertFalse(l.hasCues)
        assertTrue(l.canIndex)
    }

    @Test fun liveRecordingWithUnknownSizesAndNoDuration() {
        val live = (0 until 4).map { Mkv.cluster(it * 2_000L, unknownSize = true) }
        val f = Mkv.file(listOf(Mkv.info(null), Mkv.tracks) + live, unknownSegment = true)
        val l = MatroskaIndex.scan(Mkv.source(f.bytes))!!
        assertTrue(l.canIndex)
        assertEquals(f.clusterOffsets, l.clusterPositions.toList())
        assertEquals(6_000_000L, l.durationUs) // last cluster start: honest lower bound
    }

    @Test fun junkBetweenElementsIsSkipped() {
        val junk = ByteArray(77) { 0x0A }
        val f = Mkv.file(listOf(junk, Mkv.info(30_000.0), Mkv.tracks, clusters[0], junk, clusters[1], clusters[2]))
        val l = MatroskaIndex.scan(Mkv.source(f.bytes))!!
        assertEquals(3, l.clusterPositions.size)
        assertEquals(f.clusterOffsets, l.clusterPositions.toList())
    }

    @Test fun chaptersOfTheDefaultEditionHiddenAndControlCharsRemoved() {
        val ch = Mkv.chapters(Triple(60_000, "Final\u0007 scene", false), Triple(0, "Opening", false),
            Triple(20_000, "Secret", true), Triple(30_000, "‮Middle", false))
        val f = Mkv.file(listOf(Mkv.info(90_000.0), Mkv.tracks) + clusters + ch)
        val l = MatroskaIndex.scan(Mkv.source(f.bytes))!!
        assertEquals(listOf(0L, 30_000_000L, 60_000_000L), l.chapters.map { it.startUs })
        assertEquals(listOf("Opening", "Middle", "Final scene"), l.chapters.map { it.title })
    }

    @Test fun truncatedFileKeepsWhatWasFound() {
        val f = Mkv.file(listOf(Mkv.info(30_000.0), Mkv.tracks) + clusters)
        val cut = f.bytes.copyOf(f.clusterOffsets[3].toInt() + 10)
        val l = MatroskaIndex.scan(Mkv.source(cut))!!
        assertTrue(l.clusterPositions.size in 3..4)
    }

    @Test fun nonMatroskaIsNull() {
        assertNull(MatroskaIndex.scan(Mkv.source("ftypisom....".toByteArray())))
        assertNull(MatroskaIndex.scan(Mkv.source(ByteArray(0))))
    }

    @Test fun clustersGoingBackwardsAreDropped() {
        val f = Mkv.file(listOf(Mkv.info(30_000.0), Mkv.cluster(0), Mkv.cluster(10_000), Mkv.cluster(5_000), Mkv.cluster(20_000)))
        val l = MatroskaIndex.scan(Mkv.source(f.bytes))!!
        assertEquals(listOf(0L, 10_000_000L, 20_000_000L), l.clusterTimesUs.toList())
    }

    @Test fun fuzzNeverThrows() {
        val base = Mkv.file(listOf(Mkv.info(30_000.0), Mkv.tracks) + clusters + Mkv.chapters(Triple(0, "A", false))).bytes
        val rnd = Random(42)
        repeat(3_000) {
            val b = base.copyOf()
            repeat(1 + rnd.nextInt(12)) { b[rnd.nextInt(b.size)] = rnd.nextInt(256).toByte() }
            val cut = if (rnd.nextBoolean()) b.copyOf(rnd.nextInt(b.size)) else b
            MatroskaIndex.scan(Mkv.source(cut)) // must not throw
        }
    }

    /** Real files (Matroska test suite) when present: `-Dzinc.samples=/path`. */
    @Test fun realSamplesWhenAvailable() {
        val dir = System.getProperty("zinc.samples")?.let(::File)
        assumeTrue(dir != null && File(dir, "test6.mkv").exists())
        val t6 = MatroskaIndex.scan(File(dir, "test6.mkv"))!!
        assertFalse(t6.hasCues); assertEquals(11, t6.clusterPositions.size); assertTrue(t6.durationUs > 80_000_000)
        val t6c = MatroskaIndex.scan(File(dir, "test6_chapters.mkv"))!!
        assertEquals(listOf("Opening", "Middle part", "Final scene"), t6c.chapters.map { it.title })
        val t2 = MatroskaIndex.scan(File(dir, "test2.mkv"))!!
        assertTrue(t2.hasCues)
        val t4 = MatroskaIndex.scan(File(dir, "test4.mkv"))!!
        assertTrue("test4 live recording indexed: ${t4.clusterPositions.size}", t4.canIndex)
    }
}

class StreamTypeTest {
    @Test fun fromUrlIgnoresQueryAndFragment() {
        assertEquals(MimeTypes.APPLICATION_M3U8, StreamType.fromUrl("https://x/a/index.m3u8?token=1.mp4"))
        assertEquals(MimeTypes.APPLICATION_MPD, StreamType.fromUrl("https://x/out/manifest.mpd"))
        assertNull(StreamType.fromUrl("https://x/live?format=.m3u8"))
        assertNull(StreamType.fromUrl("https://x/film.mp4"))
    }

    @Test fun sniffByContentTypeThenBody() {
        assertEquals(MimeTypes.APPLICATION_M3U8, StreamType.sniff("application/vnd.apple.mpegurl; charset=utf-8", ByteArray(0)))
        assertEquals(MimeTypes.APPLICATION_M3U8, StreamType.sniff("text/plain", "﻿#EXTM3U\n#EXT-X-VERSION:3".toByteArray()))
        assertEquals(MimeTypes.APPLICATION_MPD, StreamType.sniff("application/octet-stream", "<?xml version=\"1.0\"?><MPD xmlns=…".toByteArray()))
        assertNull(StreamType.sniff("video/mp2t", byteArrayOf(0x47, 0, 0, 0)))
        assertNull(StreamType.sniff("text/html", "<!doctype html><html>".toByteArray()))
    }
}

class PlaybackFailureTest {
    /** android.net.Uri is a stub on the JVM, so the DataSpec is allocated without its constructor. */
    private val spec: DataSpec = run {
        val f = sun.misc.Unsafe::class.java.getDeclaredField("theUnsafe").apply { isAccessible = true }
        (f.get(null) as sun.misc.Unsafe).allocateInstance(DataSpec::class.java) as DataSpec
    }
    private fun http(code: Int) = HttpDataSource.InvalidResponseCodeException(code, "x", null, emptyMap(), spec, ByteArray(0))
    private fun cls(code: Int, cause: Throwable?, mime: String? = null, offline: Boolean = false) = PlaybackFailure.classify(code, cause, mime, offline)

    @Test fun aBusyPhoneIsNoFaultOfTheVideoAndIsTriedAgain() {
        val f = cls(PlaybackException.ERROR_CODE_TIMEOUT, RuntimeException("Detaching surface timed out."))
        assertEquals(Category.PHONE_BUSY, f.category)
        val p = RecoveryPolicy()
        repeat(3) { assertTrue(p.decide(f, hasPlayed = true) is RecoveryPolicy.Decision.RetryIn) }
        assertTrue("not for ever", p.decide(f, hasPlayed = true) is RecoveryPolicy.Decision.GiveUp)
    }

    @Test fun tlsIsNotReportedAsConnectivity() {
        val f = cls(PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED, IOException(SSLPeerUnverifiedException("Hostname x not verified")))
        assertEquals(Category.TLS, f.category)
        assertFalse(f.retryable)
        assertFalse(f.message.contains("internet", ignoreCase = true))
        assertEquals(Category.TLS, cls(2001, IOException(SSLHandshakeException("chain"))).category)
        assertEquals(Category.TLS, cls(2001, IOException(CertificateException("untrusted"))).category)
    }

    @Test fun httpStatusesAreNamedNotGuessed() {
        assertEquals(Category.HTTP_NOT_FOUND, cls(PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS, http(404)).category)
        val restricted = cls(PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS, http(403))
        assertEquals(Category.HTTP_RESTRICTED, restricted.category)
        assertTrue(restricted.message.contains("HTTP 403"))
        assertTrue(cls(PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS, http(503)).retryable)
        // 404 is not "blocked in your region".
        assertFalse(cls(PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS, http(404)).message.contains("region"))
    }

    @Test fun networkStages() {
        assertEquals(Category.DNS, cls(2001, IOException(UnknownHostException("h"))).category)
        assertEquals(Category.TIMEOUT, cls(2002, SocketTimeoutException()).category)
        assertEquals(Category.CONNECT, cls(2001, ConnectException("refused")).category)
        assertEquals(Category.OFFLINE, cls(2001, ConnectException("x"), offline = true).category)
        assertEquals(Category.CLEARTEXT, cls(PlaybackException.ERROR_CODE_IO_CLEARTEXT_NOT_PERMITTED, null).category)
    }

    /** A file from another app: no word about channels or servers, and no pointless retries. */
    @Test fun aPhoneFileIsNotCalledAChannel() {
        fun file(code: Int, cause: Throwable? = null) = PlaybackFailure.classify(code, cause, null, offline = true, phoneFile = true)
        val refused = file(PlaybackException.ERROR_CODE_IO_UNSPECIFIED, IOException(SecurityException("Permission Denial")))
        assertEquals(Category.NO_ACCESS, refused.category)
        assertTrue(refused.message.contains("isn't allowed to read"))
        for (code in listOf(PlaybackException.ERROR_CODE_IO_UNSPECIFIED, PlaybackException.ERROR_CODE_IO_READ_POSITION_OUT_OF_RANGE,
            PlaybackException.ERROR_CODE_PARSING_CONTAINER_UNSUPPORTED, PlaybackException.ERROR_CODE_IO_FILE_NOT_FOUND)) {
            val f = file(code)
            assertFalse(f.message, Regex("channel|server|link|stream|offline").containsMatchIn(f.message))
            assertFalse(f.retryable)
        }
        assertFalse(PlaybackFailure.isTransient(IOException(SecurityException("Permission Denial"))))
    }

    @Test fun decoderFailuresNameTheCodec() {
        val f = cls(PlaybackException.ERROR_CODE_DECODING_FORMAT_UNSUPPORTED, null, MimeTypes.VIDEO_MPEG2)
        assertEquals(Category.CODEC_UNSUPPORTED, f.category)
        assertTrue(f.message.contains("MPEG-2 video"))
        assertEquals(Category.DECODER_FAILED, cls(PlaybackException.ERROR_CODE_DECODING_FAILED, null, MimeTypes.VIDEO_VP9).category)
        assertEquals(Category.CONTAINER_UNSUPPORTED, cls(PlaybackException.ERROR_CODE_PARSING_CONTAINER_UNSUPPORTED, null).category)
        assertEquals(Category.DRM, cls(PlaybackException.ERROR_CODE_DRM_SCHEME_UNSUPPORTED, null).category)
        assertEquals(Category.BEHIND_LIVE, cls(PlaybackException.ERROR_CODE_BEHIND_LIVE_WINDOW, null).category)
    }

    @Test fun loadRetryRules() {
        assertFalse(PlaybackFailure.isTransient(IOException(SSLHandshakeException("x"))))
        assertFalse(PlaybackFailure.isTransient(http(404)))
        assertFalse(PlaybackFailure.isTransient(http(403)))
        assertTrue(PlaybackFailure.isTransient(http(503)))
        assertTrue(PlaybackFailure.isTransient(http(429)))
        assertTrue(PlaybackFailure.isTransient(SocketTimeoutException()))
        // A live segment the CDN doesn't serve yet: retried; a missing playlist: not.
        assertTrue(PlaybackFailure.isTransient(http(404), mediaSegment = true))
        assertFalse(PlaybackFailure.isTransient(http(404), mediaSegment = false))
        assertFalse(PlaybackFailure.isTransient(http(403), mediaSegment = true))
    }

    @Test fun unsupportedTracksAreExplainedInsteadOfABlackScreen() {
        val v = PlaybackFailure.TrackInfo(C.TRACK_TYPE_VIDEO, MimeTypes.VIDEO_MPEG2, false)
        val a = PlaybackFailure.TrackInfo(C.TRACK_TYPE_AUDIO, MimeTypes.AUDIO_AAC, true)
        val soundOnly = PlaybackFailure.assessTracks(listOf(v, a))
        assertTrue(soundOnly is PlaybackFailure.TrackVerdict.Partial && soundOnly.message.contains("MPEG-2"))
        val mp2 = PlaybackFailure.assessTracks(listOf(PlaybackFailure.TrackInfo(C.TRACK_TYPE_VIDEO, MimeTypes.VIDEO_H264, true),
            PlaybackFailure.TrackInfo(C.TRACK_TYPE_AUDIO, MimeTypes.AUDIO_MPEG_L2, false)))
        assertTrue(mp2 is PlaybackFailure.TrackVerdict.Partial && mp2.message.startsWith("No sound"))
        assertTrue(PlaybackFailure.assessTracks(listOf(v)) is PlaybackFailure.TrackVerdict.Unplayable)
        assertTrue(PlaybackFailure.assessTracks(listOf(v.copy(supported = true), a)) is PlaybackFailure.TrackVerdict.Ok)
        // Two video variants, one decodable: fine.
        assertTrue(PlaybackFailure.assessTracks(listOf(v, v.copy(mime = MimeTypes.VIDEO_H264, supported = true), a)) is PlaybackFailure.TrackVerdict.Ok)
    }
}

class RecoveryTest {
    private val net = PlaybackFailure.Failure(Category.CONNECT, "m", "d")
    private val tls = PlaybackFailure.Failure(Category.TLS, "m", "d")

    @Test fun boundedBackoffThenGiveUp() {
        val p = RecoveryPolicy()
        val d = (1..4).map { p.decide(net) }
        assertEquals(listOf(1_000L, 3_000L, 6_000L), d.take(3).map { (it as RecoveryPolicy.Decision.RetryIn).delayMs })
        assertTrue(d[3] is RecoveryPolicy.Decision.GiveUp)
    }

    @Test fun permanentFailuresAreNotRetried() {
        assertTrue(RecoveryPolicy().decide(tls) is RecoveryPolicy.Decision.GiveUp)
        assertTrue(RecoveryPolicy().decide(net.copy(category = Category.HTTP_NOT_FOUND)) is RecoveryPolicy.Decision.GiveUp)
        assertTrue(RecoveryPolicy().decide(net.copy(category = Category.CODEC_UNSUPPORTED)) is RecoveryPolicy.Decision.GiveUp)
    }

    @Test fun a404InTheMiddleOfALiveBroadcastIsAHiccupButADeadLinkIsNot() {
        val gone = net.copy(category = Category.HTTP_NOT_FOUND)
        assertTrue(RecoveryPolicy().decide(gone) is RecoveryPolicy.Decision.GiveUp)
        assertTrue(RecoveryPolicy().decide(gone, hasPlayed = true, live = false) is RecoveryPolicy.Decision.GiveUp)
        val p = RecoveryPolicy()
        assertTrue(p.decide(gone, hasPlayed = true, live = true) is RecoveryPolicy.Decision.RetryIn)
        repeat(2) { p.decide(gone, hasPlayed = true, live = true) }
        assertTrue("still bounded", p.decide(gone, hasPlayed = true, live = true) is RecoveryPolicy.Decision.GiveUp)
    }

    @Test fun offlineWaitsAndBehindLiveRejoinsWithoutSpendingAttempts() {
        val p = RecoveryPolicy()
        assertTrue(p.decide(net.copy(category = Category.OFFLINE)) is RecoveryPolicy.Decision.WaitForNetwork)
        repeat(10) { assertTrue(p.decide(net.copy(category = Category.BEHIND_LIVE)) is RecoveryPolicy.Decision.RetryIn) }
        assertEquals(0, p.attempts)
    }

    @Test fun healthyPlaybackResetsTheBudget() {
        val p = RecoveryPolicy(healthyResetMs = 30_000)
        repeat(3) { p.decide(net) }
        p.onHealthy(1_000); p.onHealthy(20_000)
        assertEquals(3, p.attempts)
        p.onHealthy(31_000)
        assertEquals(0, p.attempts)
    }

    @Test fun stallNeedsBothTimeAndNoProgress() {
        val s = StallDetector(30_000)
        s.onBuffering(0)
        s.onProgress(20_000)
        assertFalse(s.stalled(40_000))
        assertTrue(s.stalled(50_000))
        s.onNotBuffering()
        assertFalse(s.stalled(100_000))
    }
}

class PlayerStateTest {
    @Test fun queueZapsBothWaysAndRemembersTheLastChannel() {
        val q = ChannelQueue((0 until 4).map { PlaybackRequest("https://c/$it.m3u8", "C$it", null) }, 1)
        assertEquals("C2", q.next()!!.title)
        assertEquals("C1", q.last()!!.title)
        assertEquals("C2", q.last()!!.title)
        assertEquals("C1", q.previous()!!.title)
        assertEquals("C0", q.previous()!!.title)
        assertEquals("C3", q.previous()!!.title) // wraps
    }

    @Test fun queueSkipsLinksThePlayerCantOpen() {
        val list = listOf(LiveChannel("A", "https://a/x.m3u8", null, null, false), LiveChannel("B", "rtmp://b/x", null, null, false),
            LiveChannel("C", "https://c/x.m3u8", null, null, false))
        val q = PlayerActivity.queueOf(list, list[2])!!
        assertEquals(listOf("A", "C"), q.items.map { it.title })
        assertEquals(1, q.index)
        assertNull(PlayerActivity.queueOf(list.take(1), list[0]))
    }

    @Test fun channelQueueCarriesEachChannelsRequestHeaders() {
        val h = StreamRequestHeaders.of("VLC/3.0", "https://site.example/", null)!!
        val list = listOf(
            LiveChannel("A", "https://a/x.m3u8", null, null, true, requestHeaders = h),
            LiveChannel("C", "https://c/x.m3u8", null, null, false),
        )
        val q = PlayerActivity.queueOf(list, list[0])!!
        assertEquals(mapOf("User-Agent" to "VLC/3.0", "Referer" to "https://site.example/"), q.items[0].headers)
        assertEquals(emptyMap<String, String>(), q.items[1].headers)
    }

    @Test fun sourceUserAgentBecomesTheFactorysOwn() {
        // Media3 would overwrite a User-Agent request property with the factory's (ADR-0002).
        val (ua, rest) = ZincPlayers.splitUserAgent(mapOf("user-agent" to "VLC/3.0", "Referer" to "https://r.example/", "Origin" to "https://o.example"))
        assertEquals("VLC/3.0", ua)
        assertEquals(mapOf("Referer" to "https://r.example/", "Origin" to "https://o.example"), rest)
        val (none, only) = ZincPlayers.splitUserAgent(mapOf("Referer" to "https://r.example/"))
        assertNull(none)
        assertEquals(mapOf("Referer" to "https://r.example/"), only)
        assertEquals(null to emptyMap<String, String>(), ZincPlayers.splitUserAgent(emptyMap()))
    }

    @Test fun levels() {
        assertEquals(Levels.MIN_BRIGHTNESS, Levels.clampBrightness(-3f))
        assertEquals(1f, Levels.stepBrightness(0.99f, true))
        assertEquals(0.5f, Levels.fromSystemBrightness(255) / 2, 0.01f)
        assertEquals(15, Levels.volumeAfterDrag(10, 15, 0.5f))
        assertEquals(0, Levels.volumeAfterDrag(3, 15, -1f))
        assertEquals(8, Levels.volumeAfterDrag(7, 15, 0.05f))
        assertEquals(53, Levels.volumePercent(8, 15))
    }

    @Test fun volumeGoesAboveFullOnlyFromFull() {
        assertEquals("a long drag stops at full", 15, Levels.volumeAfterDrag(14, 15, 1f))
        assertEquals(21, Levels.volumeAfterDrag(15, 15, 0.4f))
        assertEquals(30, Levels.volumeAfterDrag(23, 15, 1f))
        assertEquals(12, Levels.volumeAfterDrag(18, 15, -0.4f))
        assertEquals(153, Levels.volumePercent(23, 15))
        assertEquals(0, Levels.gainMb(15, 15))
        assertEquals("twice as loud is 6 dB", 602, Levels.gainMb(30, 15))
        assertEquals(602, Levels.gainMb(99, 15))
        assertTrue(Levels.gainMb(16, 15) in 50..60)
    }

    @Test fun statsDetectASourceThatDeliversBarelyInRealTime() {
        // Potta-Divine TV as measured: throughput (3.1 Mbit/s) above the bitrate (1.7), but each
        // segment takes ~3.7 s to arrive for ~4 s of media because of latency.
        val s = PlaybackStats(1, "h#1", "hls", 0)
        s.bitrateBps = 1_700_000
        repeat(5) { s.onSegment(3_700, 1_450_000, 4_000) }
        assertTrue(s.sourceSlowerThanStream)
        assertEquals(92, s.medianRealTimePercent)
        val fast = PlaybackStats(2, "h#2", "hls", 0)
        repeat(5) { fast.onSegment(300, 1_450_000, 4_000) }
        assertFalse(fast.sourceSlowerThanStream)
    }

    @Test fun statsDetectASourceSlowerThanTheStream() {
        val s = PlaybackStats(1, "h#1", "hls", 0)
        s.bitrateBps = 1_850_000
        repeat(5) { s.onSegment(7_300, 1_391_200) } // KCL TV as measured: ~1.5 Mbit/s
        assertTrue(s.sourceSlowerThanStream)
        s.onReady(1); s.onBuffering(10); s.onReady(1_510)
        assertEquals(1, s.rebuffers); assertEquals(1_500, s.rebufferMs)
    }

    @Test fun sourceIdHasNoPathOrToken() {
        val id = sourceId("https://cdn.example/live/abc/index.m3u8?token=SECRET")
        assertTrue(id.startsWith("cdn.example#"))
        assertFalse(id.contains("SECRET") || id.contains("live"))
        assertNotNull(id)
    }
}

class HlsManifestFixTest {
    @Test fun emptyCodecEntryIsDropped() {
        // DD Malayalam's multivariant playlist as served on 2026-11-19 (structure preserved).
        val m = "#EXTM3U\n#EXT-X-MEDIA:TYPE=AUDIO,GROUP-ID=\"group_aac\",URI=\"a.m3u8\"\n" +
            "#EXT-X-STREAM-INF:BANDWIDTH=3162738,CODECS=\",mp4a.40.2\",RESOLUTION=720x576,AUDIO=\"group_aac\"\nv.m3u8\n"
        val fixed = com.zinccast.app.player.HlsManifestFix.repair(m)!!
        assertFalse(fixed.contains("CODECS"))
        assertTrue(fixed.contains("#EXT-X-STREAM-INF:BANDWIDTH=3162738,RESOLUTION=720x576,AUDIO=\"group_aac\""))
        assertTrue(fixed.contains("#EXT-X-MEDIA:TYPE=AUDIO"))
        // CODECS as the first attribute.
        assertEquals("#EXT-X-STREAM-INF:BANDWIDTH=1\nv.m3u8",
            com.zinccast.app.player.HlsManifestFix.repair("#EXT-X-STREAM-INF:CODECS=\"avc1.4d401f,\",BANDWIDTH=1\nv.m3u8"))
    }

    @Test fun wellFormedManifestsAreUntouched() {
        val ok = "#EXTM3U\n#EXT-X-STREAM-INF:BANDWIDTH=1,CODECS=\"avc1.4d401f,mp4a.40.2\"\nv.m3u8\n"
        assertNull(com.zinccast.app.player.HlsManifestFix.repair(ok))
        assertNull(com.zinccast.app.player.HlsManifestFix.repair("#EXTM3U\n#EXTINF:4,\na.ts\n"))
    }
}
