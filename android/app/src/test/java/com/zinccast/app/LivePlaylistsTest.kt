package com.zinccast.app

import com.zinccast.app.core.BundledCaches
import com.zinccast.app.core.CacheHeader
import com.zinccast.app.core.CacheMeta
import com.zinccast.app.core.ChannelFilter
import com.zinccast.app.core.ChannelFilterRunner
import com.zinccast.app.core.ChannelHandoff
import com.zinccast.app.core.FavKey
import com.zinccast.app.core.FavoriteHash
import com.zinccast.app.core.FavouritesState
import com.zinccast.app.core.FavouritesView
import com.zinccast.app.core.FilePlaylistCache
import com.zinccast.app.core.Fingerprint
import com.zinccast.app.core.LiveChannel
import com.zinccast.app.core.LiveChip
import com.zinccast.app.core.LiveChips
import com.zinccast.app.core.LiveNav
import com.zinccast.app.core.LivePage
import com.zinccast.app.core.PlaylistCache
import com.zinccast.app.core.PlaylistDownloader
import com.zinccast.app.core.PlaylistFailure
import com.zinccast.app.core.PlaylistIndex
import com.zinccast.app.core.PlaylistLoader
import com.zinccast.app.core.PlaylistProblem
import com.zinccast.app.core.PlaylistSnapshot
import com.zinccast.app.core.PlaylistSource
import com.zinccast.app.core.PlaylistText
import com.zinccast.app.core.StreamRequestHeaders
import com.zinccast.app.core.UnavailableFavourite
import com.zinccast.app.core.UnavailableLinks
import com.zinccast.app.core.UnavailableReason
import com.zinccast.app.ui.navigation.BackAction
import com.zinccast.app.ui.navigation.BackPolicy
import com.zinccast.app.ui.navigation.Screen
import com.zinccast.core.ZincException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.DataOutputStream
import java.io.File
import java.io.FileOutputStream
import java.security.MessageDigest
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

class LiveNavTest {
    @Test fun rootToChannelsAndBackToRoot() {
        val nav = LiveNav()
        assertFalse(nav.canGoBack)
        assertEquals(LivePage.Root, nav.current)
        assertEquals(LivePage.Channels("u-test"), nav.openChannels("u-test"))
        assertTrue(nav.canGoBack)
        assertEquals(2, nav.depth)
        assertTrue(nav.back())
        assertEquals(LivePage.Root, nav.current)
        assertFalse(nav.canGoBack)
        assertFalse(nav.back())
    }

    @Test fun rootToAddAndBackToRootAndOpenAddTwiceGivesNoDuplicate() {
        val nav = LiveNav()
        assertFalse(nav.canGoBack)
        assertEquals(LivePage.Add, nav.openAdd())
        assertEquals(LivePage.Add, nav.openAdd())
        assertEquals(2, nav.depth)
        assertTrue(nav.canGoBack)
        assertTrue(nav.back())
        assertEquals(LivePage.Root, nav.current)
        assertFalse(nav.canGoBack)

        nav.openChannels("u-test")
        assertEquals(2, nav.depth)
        assertEquals(LivePage.Add, nav.openAdd())
        assertEquals(2, nav.depth)
    }

    @Test fun backPolicyPopsLivePagesBeforeGoingHome() {
        val nav = LiveNav()
        assertFalse(nav.canGoBack)
        assertEquals(BackAction.GO_HOME, BackPolicy.decide(false, Screen.LIVE, false, liveCanGoBack = nav.canGoBack))
        nav.openChannels("u-test")
        assertTrue(nav.canGoBack)
        assertEquals(BackAction.LIVE_PAGE, BackPolicy.decide(false, Screen.LIVE, false, liveCanGoBack = nav.canGoBack))
        assertEquals(BackAction.CLOSE_RING, BackPolicy.decide(true, Screen.LIVE, false, liveCanGoBack = nav.canGoBack))
        assertEquals(BackAction.GO_HOME, BackPolicy.decide(false, Screen.VIDEOS, false, liveCanGoBack = nav.canGoBack))
    }
}

class ChannelHandoffTest {
    @Test fun streamUrlIsHandedOverUnchanged() {
        val c = LiveChannel("123GO!", "https://epg.example/parts/a/?X-Plex-Token=abc", "United States", null, false)
        val plan = ChannelHandoff.plan(c)
        assertEquals("https://epg.example/parts/a/?X-Plex-Token=abc", plan.url)
        assertEquals("123GO!", plan.title)
        assertNull(plan.warning)
        assertEquals("Live stream", plan.kind)
        assertEquals("HLS stream", ChannelHandoff.plan(c.copy(streamUrl = "https://a.example/x/index.m3u8")).kind)
    }

    @Test fun channelsNeedingHeadersAreFlaggedBeforePlayback() {
        val plan = ChannelHandoff.plan(LiveChannel("4TV", "https://a.example/4.m3u8", "News", null, needsHeaders = true))
        assertNotNull(plan.warning)
        assertTrue(plan.warning!!.contains("may not play"))
        assertNull(plan.headers)
        assertTrue(ChannelHandoff.mayNotPlay(LiveChannel("4TV", "https://a.example/4.m3u8", null, null, true)))
    }

    @Test fun capturedHeadersTravelWithThePlanAndClearTheLabel() {
        val h = StreamRequestHeaders.of("VLC/3.0", "https://site.example/live", null)!!
        val c = LiveChannel("4TV", "https://a.example/4.m3u8", "News", null, needsHeaders = true, requestHeaders = h)
        val plan = ChannelHandoff.plan(c)
        assertEquals(h, plan.headers)
        assertTrue(plan.warning!!.contains("Chromecast"))
        assertFalse(ChannelHandoff.mayNotPlay(c))
        assertFalse(ChannelHandoff.mayNotPlay(c.copy(needsHeaders = false, requestHeaders = null)))
    }
}

class StreamRequestHeadersTest {
    @Test fun keepsValidValuesUnderTheThreeFixedNames() {
        val h = StreamRequestHeaders.of("Mozilla/5.0 (X11) VLC/3.0", "https://site.example/p?a=1", "HTTPS://Site.Example:443/")!!
        assertEquals("Mozilla/5.0 (X11) VLC/3.0", h.userAgent)
        assertEquals("https://site.example/p?a=1", h.referer)
        assertEquals("https://site.example", h.origin)
        assertEquals(
            mapOf("User-Agent" to "Mozilla/5.0 (X11) VLC/3.0", "Referer" to "https://site.example/p?a=1", "Origin" to "https://site.example"),
            h.toMap(),
        )
        assertEquals("http://a.example:8080", StreamRequestHeaders.of(null, null, "http://a.example:8080")!!.origin)
        assertEquals(h, StreamRequestHeaders.fromMap(h.toMap()))
    }

    @Test fun dropsInjectionControlNonAsciiAndOverlongValues() {
        for (bad in listOf("a\r\nX-Evil: 1", "a\nb", "a\u0000b", "tab\there", "Ünïcode", "", "   ", " leading", "trailing ", "x".repeat(513))) {
            assertNull(bad, StreamRequestHeaders.of(bad, null, null))
        }
        assertNotNull(StreamRequestHeaders.of("x".repeat(512), null, null))
    }

    @Test fun refererAndOriginMustBePlainWebUrls() {
        for (bad in listOf("ftp://a.example/", "https://user:pw@a.example/", "//a.example/", "not a url", "https:///path", "javascript:alert(1)")) {
            assertNull(bad, StreamRequestHeaders.of(null, bad, null))
            assertNull(bad, StreamRequestHeaders.of(null, null, bad))
        }
        for (bad in listOf("https://a.example/path", "https://a.example/?q=1", "https://a.example/#f")) {
            assertNull(bad, StreamRequestHeaders.of(null, null, bad))
        }
    }

    @Test fun invalidValuesAreDroppedIndividually() {
        val h = StreamRequestHeaders.of("VLC", "ftp://bad", "https://a.example")!!
        assertEquals(setOf("User-Agent", "Origin"), h.toMap().keys)
        assertNull(StreamRequestHeaders.fromMap(mapOf("Cookie" to "a=b", "Host" to "evil.example")))
    }

    @Test fun toStringNeverShowsValues() {
        val h = StreamRequestHeaders.of("secret-agent", "https://a.example/?token=SECRET", null)!!
        assertFalse(h.toString().contains("SECRET"))
        assertFalse(h.toString().contains("secret-agent"))
    }
}

class PlaylistTextTest {
    @Test fun updatedLabels() {
        val now = 10_000_000_000L
        assertEquals("Updated just now", PlaylistText.updated(now - 10_000, now))
        assertEquals("Updated 5 min ago", PlaylistText.updated(now - 5 * 60_000, now))
        assertEquals("Updated 3 h ago", PlaylistText.updated(now - 3 * 3_600_000, now))
        assertEquals("Updated yesterday", PlaylistText.updated(now - 30 * 3_600_000L, now))
        assertEquals("Updated 4 days ago", PlaylistText.updated(now - 4 * 86_400_000L, now))
        assertEquals("Updated just now", PlaylistText.updated(now + 60_000, now)) // clock skew
    }

    @Test fun failureTextMentionsSavedCopyOnlyWhenThereIsOne() {
        val f = com.zinccast.app.core.PlaylistFailure(PlaylistProblem.HTTP_ERROR, 404)
        assertTrue(PlaylistText.failure(f, false).second.contains("HTTP 404"))
        assertFalse(PlaylistText.failure(f, false).second.contains("saved"))
        assertTrue(PlaylistText.failure(f, true).second.contains("saved earlier"))
        assertEquals("You're offline", PlaylistText.failure(com.zinccast.app.core.PlaylistFailure(PlaylistProblem.OFFLINE), false).first)
    }

    @Test fun counts() {
        assertEquals("1 channel", PlaylistText.count(1))
        assertEquals("3,046 channels", PlaylistText.count(3046).replace(' ', ','))
    }
}

class FilePlaylistCacheTest {
    @get:Rule val tmp = TemporaryFolder()

    private val src = PlaylistSource("t", "Test", "https://a.example/t.m3u")
    private val snap = PlaylistSnapshot(
        listOf(
            LiveChannel("മനോരമ ന്യൂസ്", "https://a.example/m.m3u8?token=1", "വാർത്ത", "https://l.example/m.png", false),
            LiveChannel("No group", "http://b.example/live", null, null, true),
        ),
        skipped = 2, fetchedAt = 1_700_000_000_000,
    )

    @Test fun roundTripsAllFields() {
        val cache = FilePlaylistCache(tmp.root)
        assertNull(cache.read(src))
        cache.write(src, snap)
        assertEquals(snap, cache.read(src))
        assertEquals(snap, FilePlaylistCache(tmp.root).read(src)) // survives a new instance (app restart)
    }

    @Test fun roundTripsRequestHeaders() {
        val withHeaders = PlaylistSnapshot(
            listOf(
                LiveChannel("A", "https://a.example/a.m3u8", null, null, true, "tvg.a",
                    StreamRequestHeaders.of("VLC/3.0", "https://site.example/", "https://site.example")),
                LiveChannel("B", "https://a.example/b.m3u8", "G", null, true, null,
                    StreamRequestHeaders.of(null, null, "https://o.example")),
                LiveChannel("C", "https://a.example/c.m3u8", null, null, false),
            ),
            skipped = 0, fetchedAt = 1_700_000_000_000,
        )
        val cache = FilePlaylistCache(tmp.root)
        cache.write(src, withHeaders)
        assertEquals(withHeaders, cache.read(src))
        assertEquals(withHeaders, cache.readVerified(src, cache.fingerprint(withHeaders)))
        assertEquals(3, java.nio.ByteBuffer.wrap(File(tmp.root, "t.bin").readBytes()).getInt(4))
    }

    @Test fun formatTwoFilesStillReadAsNoHeaders() {
        // Header-less channels encode exactly as format 2 did, so a format 2 file is this
        // file with its version field set to 2; it must be read (not discarded) unchanged.
        val cache = FilePlaylistCache(tmp.root)
        val fp = cache.fingerprint(snap)
        cache.write(src, snap)
        val f = File(tmp.root, "t.bin")
        val bytes = f.readBytes()
        java.nio.ByteBuffer.wrap(bytes).putInt(4, 2)
        f.writeBytes(bytes)
        assertEquals(snap, cache.read(src))
        assertEquals(snap, cache.readVerified(src, fp))
        assertNotNull(cache.readHeader(src.id))
        assertTrue(f.exists())
        assertTrue(snap.channels[1].needsHeaders && snap.channels.all { it.requestHeaders == null })
    }

    @Test fun headerLessFingerprintIsUnchangedByFormatThree() {
        // Fingerprint of format 2's channel bytes, computed independently.
        val md = MessageDigest.getInstance("SHA-256")
        val bos = java.io.ByteArrayOutputStream()
        DataOutputStream(bos).use { out ->
            for (c in snap.channels) {
                out.writeUTF(c.name); out.writeUTF(c.streamUrl)
                out.writeBoolean(c.group != null); c.group?.let(out::writeUTF)
                out.writeBoolean(c.logoUrl != null); c.logoUrl?.let(out::writeUTF)
                out.writeBoolean(c.needsHeaders)
                out.writeBoolean(c.tvgId != null); c.tvgId?.let(out::writeUTF)
            }
        }
        val hex = md.digest(bos.toByteArray()).joinToString("") { "%02x".format(it) }
        assertEquals(Fingerprint(2, hex), FilePlaylistCache(tmp.root).fingerprint(snap))
    }

    @Test fun unknownFormatVersionIsDiscarded() {
        val cache = FilePlaylistCache(tmp.root)
        cache.write(src, snap)
        val f = File(tmp.root, "t.bin")
        val bytes = f.readBytes()
        java.nio.ByteBuffer.wrap(bytes).putInt(4, 4)
        f.writeBytes(bytes)
        assertNull(cache.read(src))
        assertFalse(f.exists())
    }

    @Test fun cacheForAnotherUrlIsIgnored() {
        val cache = FilePlaylistCache(tmp.root)
        cache.write(src, snap)
        assertNull(cache.read(src.copy(url = "https://a.example/other.m3u")))
    }

    @Test fun corruptCacheIsDiscarded() {
        val cache = FilePlaylistCache(tmp.root)
        cache.write(src, snap)
        val f = File(tmp.root, "t.bin")
        f.writeBytes(f.readBytes().copyOf(40)) // truncated
        assertNull(cache.read(src))
        assertTrue("Truncated v2 cache file must be kept (M2)", f.exists())
        f.writeText("garbage")
        assertNull(cache.read(src))
        assertFalse("Garbage cache file must be deleted", f.exists())
    }

    @Test fun truncatedV2FileReturnsNullAndKeepsFileAnotherSourceDeleted() {
        val cache = FilePlaylistCache(tmp.root)
        cache.write(src, snap)
        val f = File(tmp.root, "t.bin")
        // Truncate to 50 bytes (past magic and version)
        f.writeBytes(f.readBytes().copyOf(50))
        assertNull(cache.read(src))
        assertTrue("Truncated file must still exist", f.exists())

        // Another source deletes the file
        val otherSrc = src.copy(url = "https://a.example/other.m3u")
        // Re-write valid file, read with wrong URL -> deleted
        cache.write(src, snap)
        assertTrue(f.exists())
        assertNull(cache.read(otherSrc))
        assertFalse("File for another source must be deleted", f.exists())
    }

    @Test fun emptyPlaylistIsCached() {
        val cache = FilePlaylistCache(tmp.root)
        val empty = PlaylistSnapshot(emptyList(), 0, 5)
        cache.write(src, empty)
        assertEquals(empty, cache.read(src))
    }
}

@OptIn(ExperimentalCoroutinesApi::class)
class PlaylistLoaderTest {
    private val src = PlaylistSource("u-test", "Test", "https://a.example/t.m3u")
    private val channels = listOf(LiveChannel("A", "https://a.example/a.m3u8", "News", null, false))
    private val NOW = 100_000_000L

    private class MemCache(var snap: PlaylistSnapshot? = null) : PlaylistCache {
        var writes = 0
        override fun read(source: PlaylistSource) = snap
        override fun write(source: PlaylistSource, snapshot: PlaylistSnapshot) { snap = snapshot; writes++ }
    }

    private class FakeDownloader(var result: () -> Pair<List<LiveChannel>, Int>) : PlaylistDownloader {
        var calls = 0
        var gate: CompletableDeferred<Unit>? = null
        var cancelled = false
        override suspend fun download(url: String): Pair<List<LiveChannel>, Int> {
            calls++
            try { gate?.await() } catch (e: kotlinx.coroutines.CancellationException) { cancelled = true; throw e }
            return result()
        }
    }

    private fun TestScope.loader(cache: PlaylistCache, dl: PlaylistDownloader, online: Boolean = true) =
        PlaylistLoader(src, cache, dl, this, StandardTestDispatcher(testScheduler), { online }, { NOW })

    @Test fun noCacheDownloadsShowsLoadingThenChannelsAndSaves() = runTest {
        val cache = MemCache(); val dl = FakeDownloader { channels to 1 }
        dl.gate = CompletableDeferred()
        val l = loader(cache, dl)
        l.open(); runCurrent()
        assertTrue(l.state.value.loading)
        assertNull(l.state.value.snapshot) // loading state: nothing invented
        dl.gate!!.complete(Unit); advanceUntilIdle()
        val s = l.state.value
        assertFalse(s.loading); assertNull(s.failure); assertFalse(s.fromCache)
        assertEquals(channels, s.snapshot!!.channels)
        assertEquals(1, s.snapshot!!.skipped)
        assertEquals(NOW, s.snapshot!!.fetchedAt)
        assertEquals(1, cache.writes)
    }

    @Test fun freshCacheIsShownWithoutDownloading() = runTest {
        val cache = MemCache(PlaylistSnapshot(channels, 0, NOW - 60_000))
        val dl = FakeDownloader { error("must not download") }
        val l = loader(cache, dl)
        l.open(); advanceUntilIdle()
        assertEquals(0, dl.calls)
        assertTrue(l.state.value.fromCache)
        assertEquals(channels, l.state.value.snapshot!!.channels)
    }

    @Test fun staleCacheIsShownThenRefreshed() = runTest {
        val old = PlaylistSnapshot(listOf(LiveChannel("Old", "https://o.example/o", null, null, false)), 0, NOW - PlaylistLoader.STALE_AFTER_MS)
        val cache = MemCache(old); val dl = FakeDownloader { channels to 0 }
        dl.gate = CompletableDeferred()
        val l = loader(cache, dl)
        l.open(); runCurrent()
        assertEquals(old, l.state.value.snapshot) // cached list visible while refreshing
        assertTrue(l.state.value.loading)
        dl.gate!!.complete(Unit); advanceUntilIdle()
        assertEquals(channels, l.state.value.snapshot!!.channels)
        assertFalse(l.state.value.fromCache)
    }

    @Test fun offlineWithoutCacheIsAnOfflineErrorAndNothingIsRequested() = runTest {
        val dl = FakeDownloader { channels to 0 }
        val l = loader(MemCache(), dl, online = false)
        l.open(); advanceUntilIdle()
        assertEquals(0, dl.calls)
        assertNull(l.state.value.snapshot)
        assertEquals(PlaylistProblem.OFFLINE, l.state.value.failure!!.problem)
    }

    @Test fun offlineWithCacheKeepsShowingTheSavedCopy() = runTest {
        val saved = PlaylistSnapshot(channels, 0, NOW - PlaylistLoader.STALE_AFTER_MS * 2)
        val l = loader(MemCache(saved), FakeDownloader { channels to 0 }, online = false)
        l.open(); advanceUntilIdle()
        assertEquals(saved, l.state.value.snapshot)
        assertEquals(PlaylistProblem.OFFLINE, l.state.value.failure!!.problem)
    }

    @Test fun networkErrorsAreClassifiedAndKeepTheSavedCopy() = runTest {
        val saved = PlaylistSnapshot(channels, 0, NOW - 1)
        val cases = listOf(
            ZincException.SourceUnavailable("404", 404.toUShort()) to PlaylistProblem.HTTP_ERROR,
            ZincException.SourceUnavailable("refused", null) to PlaylistProblem.UNREACHABLE,
            ZincException.Timeout("download", 30_000uL) to PlaylistProblem.TIMEOUT,
            ZincException.InvalidPlaylist("html") to PlaylistProblem.INVALID,
            ZincException.ResponseTooLarge(8uL) to PlaylistProblem.TOO_LARGE,
            ZincException.InvalidEndpoint("redirect") to PlaylistProblem.REFUSED,
        )
        for ((err, expected) in cases) {
            val l = loader(MemCache(saved), FakeDownloader { throw err })
            l.refresh(); advanceUntilIdle()
            val s = l.state.value
            assertEquals(err.toString(), expected, s.failure!!.problem)
            assertEquals(saved, s.snapshot)
            assertFalse(s.loading)
        }
        val l = loader(MemCache(), FakeDownloader { throw ZincException.SourceUnavailable("404", 404.toUShort()) })
        l.open(); advanceUntilIdle()
        assertEquals(404, l.state.value.failure!!.httpStatus)
        assertNull(l.state.value.snapshot)
    }

    @Test fun timeoutWhileOfflineIsReportedAsOffline() {
        assertEquals(PlaylistProblem.OFFLINE, PlaylistLoader.classify(ZincException.Timeout("x", 1uL), online = false).problem)
        assertEquals(PlaylistProblem.OFFLINE, PlaylistLoader.classify(ZincException.SourceUnavailable("dns", null), online = false).problem)
    }

    @Test fun emptyPlaylistIsALoadedEmptyState() = runTest {
        val l = loader(MemCache(), FakeDownloader { emptyList<LiveChannel>() to 0 })
        l.open(); advanceUntilIdle()
        assertTrue(l.state.value.snapshot!!.channels.isEmpty())
        assertNull(l.state.value.failure)
    }

    @Test fun successfulRefreshClearsAnEarlierError() = runTest {
        var fail = true
        val l = loader(MemCache(), FakeDownloader { if (fail) throw ZincException.SourceUnavailable("x", null) else channels to 0 })
        l.open(); advanceUntilIdle()
        assertNotNull(l.state.value.failure)
        fail = false
        l.refresh(); advanceUntilIdle()
        assertNull(l.state.value.failure)
        assertEquals(channels, l.state.value.snapshot!!.channels)
    }

    @Test fun cancelStopsTheDownloadAndClearsLoading() = runTest {
        val cache = MemCache(); val dl = FakeDownloader { channels to 0 }
        dl.gate = CompletableDeferred()
        val l = loader(cache, dl)
        l.open(); runCurrent()
        assertTrue(l.state.value.loading)
        l.cancel(); advanceUntilIdle()
        assertTrue("download coroutine must be cancelled", dl.cancelled)
        assertFalse(l.state.value.loading)
        assertNull(l.state.value.snapshot)
        assertEquals(0, cache.writes)
        // Reopening starts a fresh download.
        dl.gate = null
        l.open(); advanceUntilIdle()
        assertEquals(2, dl.calls)
        assertEquals(channels, l.state.value.snapshot!!.channels)
    }

    @Test fun refreshWhileDownloadingDoesNotStartASecondRequest() = runTest {
        val dl = FakeDownloader { channels to 0 }
        dl.gate = CompletableDeferred()
        val l = loader(MemCache(), dl)
        l.open(); runCurrent()
        l.refresh(); l.open(); runCurrent()
        dl.gate!!.complete(Unit); advanceUntilIdle()
        assertEquals(1, dl.calls)
    }
}

class CacheV2Test {
    @get:Rule val tmp = TemporaryFolder()

    private val src = PlaylistSource("local-1", "Local File", "content://media/1")
    private val snap = PlaylistSnapshot(
        listOf(
            LiveChannel("C1", "https://s.example/1", "News", "https://logo/1", false, tvgId = "tvg.1"),
            LiveChannel("C2", "https://s.example/2", null, null, true, tvgId = null),
        ),
        skipped = 3, fetchedAt = 1_700_000_000_000L,
    )
    private val meta = CacheMeta(kind = 1, title = "Local File", fileName = "test.m3u", addedAt = 1_600_000_000_000L)

    @Test fun roundTripWithTvgIdFileMetaAndFileName() {
        val cache = FilePlaylistCache(tmp.root)
        cache.write(src, snap, meta)
        val readSnap = cache.read(src)
        assertEquals(snap, readSnap)
        assertEquals("tvg.1", readSnap!!.channels[0].tvgId)
        assertNull(readSnap.channels[1].tvgId)

        val header = cache.readHeader(src.id)
        assertNotNull(header)
        assertEquals(CacheHeader("local-1", 1, "content://media/1", "test.m3u", "Local File", 1_600_000_000_000L, 1_700_000_000_000L, 3, 2), header)
    }

    @Test fun readHeaderWithoutChannels() {
        val cache = FilePlaylistCache(tmp.root)
        cache.write(src, snap, meta)
        val header = cache.readHeader(src.id)
        assertNotNull(header)
        assertEquals(2, header!!.count)
        assertEquals("test.m3u", header.fileName)
        assertEquals("Local File", header.title)
    }

    @Test fun idOrSourceKeyMismatchReturnsNull() {
        val cache = FilePlaylistCache(tmp.root)
        cache.write(src, snap, meta)
        assertNull(cache.read(src.copy(url = "content://media/other")))
        assertNull(cache.read(src.copy(id = "other-id")))
        assertNull(cache.readHeader("non-existent-id"))
    }

    @Test fun v1FormatFileReadsAsNullAndIsDeleted() {
        val cache = FilePlaylistCache(tmp.root)
        val v1Src = PlaylistSource("v1-test", "V1", "https://v1.example/test.m3u")
        val v1File = File(tmp.root, "${v1Src.id}.bin")
        DataOutputStream(v1File.outputStream()).use { out ->
            out.writeInt(0x5A43504C) // MAGIC
            out.writeInt(1)          // VERSION 1
            out.writeUTF(v1Src.url)
            out.writeLong(1_000L)
            out.writeInt(0)
            out.writeInt(0)
        }
        assertTrue(v1File.exists())
        assertNull(cache.read(v1Src))
        assertFalse(v1File.exists())
    }

    @Test fun deleteRemovesBinAndTmp() {
        val cache = FilePlaylistCache(tmp.root)
        cache.write(src, snap, meta)
        val binFile = File(tmp.root, "${src.id}.bin")
        val tmpFile = File(tmp.root, "${src.id}.tmp")
        tmpFile.writeText("leftover tmp")
        assertTrue(binFile.exists())
        assertTrue(tmpFile.exists())
        cache.delete(src)
        assertFalse(binFile.exists())
        assertFalse(tmpFile.exists())
    }

    @Test fun readVerifiedAcceptsExactMatchAndRejectsWrongCountWrongFingerprintWrongSourceKey() {
        val cache = FilePlaylistCache(tmp.root)
        cache.write(src, snap, meta)
        val fp = cache.fingerprint(snap)
        val verified = cache.readVerified(src, fp)
        assertEquals(snap, verified)

        // Wrong count
        assertNull(cache.readVerified(src, fp.copy(count = fp.count + 1)))

        // Wrong sourceKey
        assertNull(cache.readVerified(src.copy(url = "https://wrong.url"), fp))

        // Wrong fingerprint
        assertNull(cache.readVerified(src, fp.copy(sha256Hex = "00".repeat(32))))

        // Corrupt one byte in a channel record, keeping file structure valid
        val binFile = File(tmp.root, "${src.id}.bin")
        val bytes = binFile.readBytes()
        val flipped = bytes.clone()
        flipped[flipped.lastIndex - 2] = (flipped[flipped.lastIndex - 2].toInt() xor 1).toByte()
        binFile.writeBytes(flipped)
        assertNull(cache.readVerified(src, fp))
    }

    @Test fun readVerifiedReturnsNullWhenExtraTrailingChannelAppended() {
        val cache = FilePlaylistCache(tmp.root)
        cache.write(src, snap, meta)
        val fp = cache.fingerprint(snap)
        assertNotNull(cache.readVerified(src, fp))

        val binFile = File(tmp.root, "${src.id}.bin")
        FileOutputStream(binFile, true).use { fos ->
            DataOutputStream(fos).use { dos ->
                dos.writeUTF("Extra Channel")
                dos.writeUTF("https://extra.example/stream")
                dos.writeBoolean(false)
                dos.writeBoolean(false)
                dos.writeBoolean(false)
                dos.writeBoolean(false)
            }
        }
        assertNull(cache.readVerified(src, fp))
    }

    @Test fun pathUnsafeIdIsRefused() {
        val cache = FilePlaylistCache(tmp.root)
        val unsafeIds = listOf("../x", "", "a/b", ".", "..")
        for (badId in unsafeIds) {
            val badSrc = PlaylistSource(badId, "Bad", "https://bad.example")
            assertNull(cache.read(badSrc))
            assertNull(cache.readHeader(badId))
            assertNull(cache.readVerified(badSrc, Fingerprint(0, "abc")))
            try {
                cache.write(badSrc, snap, meta)
                fail("expected IllegalArgumentException for write with id '$badId'")
            } catch (_: IllegalArgumentException) {}
            try {
                cache.delete(badSrc)
                fail("expected IllegalArgumentException for delete with id '$badId'")
            } catch (_: IllegalArgumentException) {}
        }
    }

    @Test fun oversizedStreamUrlThrowsLeavesNoTmpAndKeepsOldBinIntact() {
        val cache = FilePlaylistCache(tmp.root)
        cache.write(src, snap, meta)
        val binFile = File(tmp.root, "${src.id}.bin")
        val oldBytes = binFile.readBytes()

        val badChannel = LiveChannel("Big", "a".repeat(65_536), null, null, false)
        val badSnap = PlaylistSnapshot(listOf(badChannel), 0, 2000L)
        try {
            cache.write(src, badSnap, meta)
            fail("expected write to fail for 65,536-byte string")
        } catch (_: Exception) {}

        val tmpFile = File(tmp.root, "${src.id}.tmp")
        assertFalse("tmp file should be deleted on failure", tmpFile.exists())
        assertTrue("old bin file should exist", binFile.exists())
        assertTrue("old bin content should be intact", binFile.readBytes().contentEquals(oldBytes))
    }

    @Test fun syncDirIsInvokedAfterSuccessfulRename() {
        var recordedDir: File? = null
        val cache = FilePlaylistCache(tmp.root, syncDir = { recordedDir = it; true })
        cache.write(src, snap, meta)
        assertEquals(tmp.root, recordedDir)
    }

    @Test fun bundledCachesListIsExposed() {
        assertEquals(
            listOf("iptv-org-mal","iptv-org-movies","iptv-org-eng","iptv-org-in","fast-plex","fast-pluto","fast-samsung"),
            BundledCaches.IDS,
        )
    }
}

class FavoriteHashTest {
    @Test fun knownAnswerVectorMatchesIndependentSha256() {
        val url = "https://a.example/x"
        val expectedBytes = MessageDigest.getInstance("SHA-256")
            .digest(url.toByteArray(Charsets.UTF_8))
            .copyOf(16)
        val key = FavoriteHash.of(url)
        val actualBytes = FavoriteHash.toBytes(key)
        assertTrue(expectedBytes.contentEquals(actualBytes))
    }

    @Test fun bytesRoundTrip() {
        val key = FavKey(0x123456789ABCDEF0L, -0x123456789ABCDEF0L)
        val bytes = FavoriteHash.toBytes(key)
        assertEquals(16, bytes.size)
        val decoded = FavoriteHash.fromBytes(bytes, 0)
        assertEquals(key, decoded)

        val hex = FavoriteHash.hex(key)
        assertEquals(32, hex.length)
        assertTrue(hex.all { it in "0123456789abcdef" })
    }

    @Test fun orderingMatchesUnsignedByteOrder() {
        val kSmall = FavKey(0x7FFFFFFFFFFFFFFFL, 0L)
        val kLarge = FavKey(Long.MIN_VALUE, 0L)
        assertTrue(kLarge > kSmall)

        val bSmall = FavoriteHash.toBytes(kSmall)
        val bLarge = FavoriteHash.toBytes(kLarge)
        val byteCmp = (bLarge[0].toInt() and 0xFF).compareTo(bSmall[0].toInt() and 0xFF)
        assertTrue(byteCmp > 0)
        assertTrue(kLarge.compareTo(kSmall) > 0)
    }
}

class ChipsTest {
    @Test fun uncategorisedChipOnlyForMixedList() {
        // Mixed: some grouped, some ungrouped
        val mixed = listOf(
            LiveChannel("A", "https://s/1", "News", null, false),
            LiveChannel("B", "https://s/2", null, null, false),
        )
        val idxMixed = PlaylistIndex.build(mixed)
        val chipsMixed = LiveChips.of(idxMixed, 0)
        assertTrue(LiveChip.Uncategorised in chipsMixed)

        // All grouped
        val allGrouped = listOf(
            LiveChannel("A", "https://s/1", "News", null, false),
            LiveChannel("B", "https://s/2", "Sports", null, false),
        )
        val idxGrouped = PlaylistIndex.build(allGrouped)
        val chipsGrouped = LiveChips.of(idxGrouped, 0)
        assertFalse(LiveChip.Uncategorised in chipsGrouped)

        // All ungrouped
        val allUngrouped = listOf(
            LiveChannel("A", "https://s/1", null, null, false),
            LiveChannel("B", "https://s/2", null, null, false),
        )
        val idxUngrouped = PlaylistIndex.build(allUngrouped)
        val chipsUngrouped = LiveChips.of(idxUngrouped, 0)
        assertFalse(LiveChip.Uncategorised in chipsUngrouped)
    }

    @Test fun multiGroupSemicolonSplitting() {
        val channels = listOf(
            LiveChannel("A", "https://s/1", "News; Sports", null, false),
            LiveChannel("B", "https://s/2", "Music", null, false),
        )
        val index = PlaylistIndex.build(channels)
        assertTrue("News" in index.groups)
        assertTrue("Sports" in index.groups)
        assertTrue("Music" in index.groups)
    }

    @Test fun favouritesChipAppearsWhenCountPositive() {
        val channels = listOf(
            LiveChannel("A", "https://s/1", "News", null, false),
            LiveChannel("B", "https://s/2", "Sports", null, false),
        )
        val index = PlaylistIndex.build(channels)
        val withFavs = LiveChips.of(index, favouriteCount = 2)
        assertTrue(LiveChip.Favourites in withFavs)
        assertEquals(LiveChip.All, withFavs[0])
        assertEquals(LiveChip.Favourites, withFavs[1])

        val noFavs = LiveChips.of(index, favouriteCount = 0)
        assertFalse(LiveChip.Favourites in noFavs)
    }

    @Test fun top12CapOnGroups() {
        val channels = (1..15).map {
            LiveChannel("Ch$it", "https://s/$it", "Group_$it", null, false)
        }
        val index = PlaylistIndex.build(channels)
        val chips = LiveChips.of(index, favouriteCount = 0)
        val groupChips = chips.filterIsInstance<LiveChip.Group>()
        assertEquals(12, groupChips.size)
    }

    @Test fun fewerThanTwoCategoriesGivesEmptyList() {
        // 1 group, 0 favs, 0 uncategorised = 1 category -> empty list
        val channels = listOf(LiveChannel("A", "https://s/1", "OnlyGroup", null, false))
        val index = PlaylistIndex.build(channels)
        assertTrue(LiveChips.of(index, 0).isEmpty())

        // 1 group + Favourites = 2 categories -> shown
        val chipsWithFav = LiveChips.of(index, 1)
        assertEquals(listOf(LiveChip.All, LiveChip.Favourites, LiveChip.Group("OnlyGroup")), chipsWithFav)
    }
}

class ChannelFilterTest {
    private val channels = listOf(
        LiveChannel("BBC ONE News", "https://s/1", "News", null, false),
        LiveChannel("Alpha TV Ελληνικά", "https://s/2", "Greek", null, false),
        LiveChannel("മനോരമ ന്യൂസ്", "https://s/3", "Malayalam", null, false),
        LiveChannel("EuroNews", "https://s/4", "News; International", null, false),
        LiveChannel("Lone Stream", "https://s/5", null, null, false),
    )
    private val index = PlaylistIndex.build(channels)

    @Test fun caseInsensitiveMatchingForAsciiAndGreekAndMalayalam() {
        assertEquals(listOf(channels[0]), ChannelFilter.apply(index, "bbc", LiveChip.All, emptySet()))
        assertEquals(listOf(channels[1]), ChannelFilter.apply(index, "ελληνικά", LiveChip.All, emptySet()))
        assertEquals(listOf(channels[1]), ChannelFilter.apply(index, "ΕΛΛΗΝΙΚΆ", LiveChip.All, emptySet()))
        assertEquals(listOf(channels[2]), ChannelFilter.apply(index, "മനോരമ", LiveChip.All, emptySet()))
    }

    @Test fun queryMatchesOnNameOrGroup() {
        val matches = ChannelFilter.apply(index, "International", LiveChip.All, emptySet())
        assertEquals(listOf(channels[3]), matches)
    }

    @Test fun chipAndQueryCombination() {
        val matches = ChannelFilter.apply(index, "News", LiveChip.Group("News"), emptySet())
        assertEquals(listOf(channels[0], channels[3]), matches)
    }

    @Test fun favouritesChipFiltering() {
        val favKey = index.favKey(2)
        val matches = ChannelFilter.apply(index, "", LiveChip.Favourites, setOf(favKey))
        assertEquals(listOf(channels[2]), matches)
    }

    @Test fun uncategorisedChipFiltering() {
        val matches = ChannelFilter.apply(index, "", LiveChip.Uncategorised, emptySet())
        assertEquals(listOf(channels[4]), matches)
    }

    @Test fun orderIsPreserved() {
        val matches = ChannelFilter.apply(index, "News", LiveChip.All, emptySet())
        assertEquals(listOf(channels[0], channels[3]), matches)
    }

    @Test(expected = kotlinx.coroutines.CancellationException::class)
    fun isActiveFalseThrowsCancellationException() {
        ChannelFilter.apply(index, "", LiveChip.All, emptySet(), isActive = { false })
    }
}

class FilterRunnerTest {
    @Test(timeout = 10_000)
    fun threadIdentityVerification() {
        val workerExec = java.util.concurrent.Executors.newSingleThreadExecutor { Thread(it, "test-worker") }
        val uiExec = java.util.concurrent.Executors.newSingleThreadExecutor { Thread(it, "test-ui") }
        val worker = workerExec.asCoroutineDispatcher()
        val ui = uiExec.asCoroutineDispatcher()
        val scope = CoroutineScope(ui + Job())

        var filterThread = ""
        var resultThread = ""
        val latch = CountDownLatch(1)

        val runner = ChannelFilterRunner(
            scope = scope,
            worker = worker,
            debounceMs = 0,
            filter = { idx, q, c, f, a ->
                filterThread = Thread.currentThread().name
                ChannelFilter.apply(idx, q, c, f, a)
            },
            onResult = {
                resultThread = Thread.currentThread().name
                latch.countDown()
            },
        )

        val idx = PlaylistIndex.build(listOf(LiveChannel("A", "https://s/a", null, null, false)))
        runner.submit(idx, "", LiveChip.All, emptySet())

        assertTrue(latch.await(5, TimeUnit.SECONDS))
        assertTrue("Filter should run on test-worker, was: $filterThread", filterThread.startsWith("test-worker"))
        assertTrue("onResult should run on test-ui, was: $resultThread", resultThread.startsWith("test-ui"))

        workerExec.shutdown()
        uiExec.shutdown()
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun debounceAndCancelWithTestDispatcher() = runTest {
        val testDispatcher = StandardTestDispatcher(testScheduler)
        var filterCallCount = 0
        var delivered: List<LiveChannel>? = null

        val runner = ChannelFilterRunner(
            scope = CoroutineScope(testDispatcher),
            worker = testDispatcher,
            debounceMs = 150,
            filter = { idx, q, c, f, a ->
                filterCallCount++
                ChannelFilter.apply(idx, q, c, f, a)
            },
            onResult = { delivered = it },
        )

        val channels = listOf(
            LiveChannel("A", "https://s/a", null, null, false),
            LiveChannel("B", "https://s/b", null, null, false),
        )
        val idx = PlaylistIndex.build(channels)

        runner.submit(idx, "a", LiveChip.All, emptySet())
        runner.submit(idx, "b", LiveChip.All, emptySet())
        runner.submit(idx, "B", LiveChip.All, emptySet())

        advanceUntilIdle()

        assertEquals("Earlier filters should be cancelled by debounce", 1, filterCallCount)
        assertNotNull(delivered)
        assertEquals(listOf(channels[1]), delivered)
    }

    @Test(timeout = 15_000)
    fun cancellationLatencyWithRealThreads() {
        val channels = ArrayList<LiveChannel>(200_000)
        for (i in 0 until 200_000) {
            val name = if (i % 2 == 0) "Channel A $i" else "Channel B $i"
            channels.add(LiveChannel(name, "https://s/ch_$i", "Group_${i % 100}", null, false))
        }
        val idx = PlaylistIndex.build(channels)

        val workerExec = java.util.concurrent.Executors.newFixedThreadPool(2)
        val uiExec = java.util.concurrent.Executors.newSingleThreadExecutor()
        try {
            val worker = workerExec.asCoroutineDispatcher()
            val ui = uiExec.asCoroutineDispatcher()
            val scope = CoroutineScope(ui + Job())

            // The first filter pauses at a check in the middle of the list until the second submit
            // is through. Without that it could finish first whenever this thread was held up, and
            // there was nothing left to cancel. It has already read "still active" when it pauses,
            // so it is the running filter that has to notice, across threads, at a later check.
            val firstFilterMidway = CountDownLatch(1)
            val secondSubmitted = CountDownLatch(1)
            val firstThrew = CountDownLatch(1)
            val secondDelivered = CountDownLatch(1)
            val firstFilterThrewAt = AtomicLong(0L)
            // Worker CPU time at the filter's last passing cancellation check, and at its throw.
            val cpuAtLastActiveCheck = AtomicLong(-1L)
            val cpuAtThrow = AtomicLong(-1L)
            var secondSubmittedAt = 0L
            val deliveredResults = java.util.concurrent.CopyOnWriteArrayList<List<LiveChannel>>()

            val isFirst = AtomicBoolean(true)
            val runner = ChannelFilterRunner(
                scope = scope,
                worker = worker,
                debounceMs = 0,
                filter = { index, query, chip, favs, isActive ->
                    if (isFirst.compareAndSet(true, false)) {
                        var checks = 0
                        val timedIsActive = {
                            val active = isActive()
                            if (++checks == 50) {
                                firstFilterMidway.countDown()
                                check(secondSubmitted.await(5, TimeUnit.SECONDS)) { "no second submit" }
                            }
                            if (active) cpuAtLastActiveCheck.set(ThreadCpu.nanos())
                            active
                        }
                        try {
                            ChannelFilter.apply(index, query, chip, favs, timedIsActive)
                        } catch (e: kotlinx.coroutines.CancellationException) {
                            cpuAtThrow.set(ThreadCpu.nanos())
                            firstFilterThrewAt.set(System.nanoTime())
                            firstThrew.countDown()
                            throw e
                        }
                    } else {
                        ChannelFilter.apply(index, query, chip, favs, isActive)
                    }
                },
                onResult = { res ->
                    deliveredResults.add(res)
                    secondDelivered.countDown()
                },
            )

            runner.submit(idx, "a", LiveChip.All, emptySet())
            assertTrue(firstFilterMidway.await(5, TimeUnit.SECONDS))

            secondSubmittedAt = System.nanoTime()
            runner.submit(idx, "b", LiveChip.All, emptySet())
            secondSubmitted.countDown()

            assertTrue(firstThrew.await(5, TimeUnit.SECONDS))
            assertTrue(secondDelivered.await(10, TimeUnit.SECONDS))
            // The first filter stopped because of the second submit, not before it.
            assertTrue("first filter threw before the second submit", firstFilterThrewAt.get() >= secondSubmittedAt)
            // Cancellation latency the code controls: the work the filter does between two
            // cancellation checks, as worker CPU time. Wall-clock latency also counts time the
            // worker isn't running (GC pauses, scheduling, swapping on a loaded host), which made
            // this flaky (DL-29); it is printed for information only.
            assertTrue("thread CPU time unsupported on this JVM", ThreadCpu.supported())
            assertTrue("no passing cancellation check recorded", cpuAtLastActiveCheck.get() >= 0)
            val cpuMs = (cpuAtThrow.get() - cpuAtLastActiveCheck.get()) / 1_000_000.0
            val wallMs = (firstFilterThrewAt.get() - secondSubmittedAt) / 1_000_000.0
            println("BENCH cancellation cpu=%.3fms wall=%.3fms".format(cpuMs, wallMs))
            assertTrue("Cancellation latency (worker CPU) $cpuMs ms should be <= 50 ms", cpuMs in 0.0..50.0)
            assertEquals(1, deliveredResults.size)
            val delivered = deliveredResults[0]
            assertFalse(delivered.isEmpty())
            assertTrue(delivered.all { it.name.contains("b", ignoreCase = true) })
        } finally {
            workerExec.shutdown()
            uiExec.shutdown()
        }
    }

    /** No pauses here: the second submit lands before, during or after the first filter's work. */
    @Test(timeout = 30_000)
    fun theLatestSubmitAlwaysWinsWhateverTheTiming() {
        val idx = PlaylistIndex.build((0 until 20_000).map { LiveChannel(if (it % 2 == 0) "Alpha $it" else "Bob $it", "https://s/$it", null, null, false) })
        val workerExec = java.util.concurrent.Executors.newFixedThreadPool(2)
        val uiExec = java.util.concurrent.Executors.newSingleThreadExecutor()
        try {
            val delivered = java.util.concurrent.LinkedBlockingQueue<List<LiveChannel>>()
            val runner = ChannelFilterRunner(CoroutineScope(uiExec.asCoroutineDispatcher() + Job()), workerExec.asCoroutineDispatcher(), debounceMs = 0) { delivered.add(it) }
            val random = java.util.Random(7)
            repeat(300) { round ->
                delivered.clear()
                // As in the app, submits come from the thread that also delivers.
                uiExec.execute { runner.submit(idx, "alpha", LiveChip.All, emptySet()) }
                java.util.concurrent.locks.LockSupport.parkNanos(random.nextInt(2_000_000).toLong())
                uiExec.execute { runner.submit(idx, "bob", LiveChip.All, emptySet()) }
                val results = ArrayList<String>()
                while (results.lastOrNull() != "Bob") {
                    val r = delivered.poll(5, TimeUnit.SECONDS) ?: throw AssertionError("round $round: nothing delivered after $results")
                    results += r.first().name.substringBefore(' ')
                }
                assertTrue("round $round: $results", results == listOf("Bob") || results == listOf("Alpha", "Bob"))
                uiExec.submit { }.get() // whatever was still on its way to the UI thread has run
                assertTrue("round $round: a late result", delivered.isEmpty())
            }
        } finally {
            workerExec.shutdown()
            uiExec.shutdown()
        }
    }

    @Test(timeout = 5_000)
    fun throwingFilterCallsOnErrorAndDeliversEmptyList() {
        val workerExec = java.util.concurrent.Executors.newSingleThreadExecutor()
        val uiExec = java.util.concurrent.Executors.newSingleThreadExecutor()
        try {
            val worker = workerExec.asCoroutineDispatcher()
            val ui = uiExec.asCoroutineDispatcher()
            val scope = CoroutineScope(ui + Job())

            var loggedError: Throwable? = null
            var delivered: List<LiveChannel>? = null
            val latch = CountDownLatch(1)

            val runner = ChannelFilterRunner(
                scope = scope,
                worker = worker,
                debounceMs = 0,
                filter = { _, _, _, _, _ -> throw RuntimeException("filter exploded") },
                onError = { err -> loggedError = err },
                onResult = { res ->
                    delivered = res
                    latch.countDown()
                },
            )

            val idx = PlaylistIndex.build(listOf(LiveChannel("A", "https://s/a", null, null, false)))
            runner.submit(idx, "", LiveChip.All, emptySet())

            assertTrue(latch.await(5, TimeUnit.SECONDS))
            assertNotNull(loggedError)
            assertEquals("filter exploded", loggedError!!.message)
            assertNotNull(delivered)
            assertTrue(delivered!!.isEmpty())
        } finally {
            workerExec.shutdown()
            uiExec.shutdown()
        }
    }
}

class FavouritesViewTest {
    @Test fun statesCoverAllCombinations() {
        assertEquals(FavouritesState.NONE, FavouritesView.state(FavouritesView.Counts(0, 0, 0)))
        assertEquals(FavouritesState.PLAYABLE, FavouritesView.state(FavouritesView.Counts(1, 0, 0)))
        assertEquals(FavouritesState.PLAYABLE, FavouritesView.state(FavouritesView.Counts(1, 3, 2)))
        assertEquals(FavouritesState.NONE_PLAYABLE_UNAVAILABLE_ONLY, FavouritesView.state(FavouritesView.Counts(0, 0, 2)))
        assertEquals(FavouritesState.NONE_PLAYABLE_UNAVAILABLE_ONLY, FavouritesView.state(FavouritesView.Counts(0, 3, 2)))
        assertEquals(FavouritesState.ALL_MISSING, FavouritesView.state(FavouritesView.Counts(0, 4, 0)))
    }

    @Test(expected = kotlinx.coroutines.CancellationException::class)
    fun countsThrowsCancellationExceptionWhenIsActiveFalse() {
        val channels = listOf(
            LiveChannel("A", "https://s/1", null, null, false),
            LiveChannel("B", "https://s/2", null, null, false),
        )
        val index = PlaylistIndex.build(channels)
        FavouritesView.counts(index, setOf(index.favKey(0)), 0, isActive = { false })
    }

    @Test fun missingNoteSingularPluralAndNull() {
        assertNull(FavouritesView.missingNote(0))
        assertEquals(
            "1 saved favourite isn't in the current playlist. It'll show again if the playlist lists it.",
            FavouritesView.missingNote(1),
        )
        assertEquals(
            "5 saved favourites aren't in the current playlist. They'll show again if the playlist lists them.",
            FavouritesView.missingNote(5),
        )
        assertEquals(
            "1,234 saved favourites aren't in the current playlist. They'll show again if the playlist lists them.",
            FavouritesView.missingNote(1234),
        )
    }

    @Test fun countsCalculationFromIndex() {
        val channels = listOf(
            LiveChannel("A", "https://s/1", null, null, false),
            LiveChannel("B", "https://s/2", null, null, false),
        )
        val index = PlaylistIndex.build(channels)
        val keyA = index.favKey(0)
        val keyB = index.favKey(1)
        val missingKey = FavoriteHash.of("https://s/missing")

        val counts = FavouritesView.counts(index, setOf(keyA, missingKey), unavailable = 1)
        assertEquals(1, counts.playable)
        assertEquals(1, counts.missing)
        assertEquals(1, counts.unavailable)
    }

    @Test fun filterUnavailableCases() {
        val list = listOf(
            UnavailableFavourite(FavKey(1L, 1L), UnavailableReason.UNSUPPORTED_SCHEME, "BBC News", "rtmp://s/1"),
            UnavailableFavourite(FavKey(2L, 2L), UnavailableReason.URL_TOO_LONG, "Alpha TV Ελληνικά", "https://s/2"),
            UnavailableFavourite(FavKey(3L, 3L), UnavailableReason.MALFORMED, "മനോരമ ന്യൂസ്", "bad://s/3"),
            UnavailableFavourite(FavKey(4L, 4L), UnavailableReason.UNSUPPORTED_SCHEME, "BBC One", "rtsp://s/4"),
        )

        // Empty and blank query return full list unchanged
        assertEquals(list, FavouritesView.filterUnavailable(list, ""))
        assertEquals(list, FavouritesView.filterUnavailable(list, "   "))

        // Case-insensitive substring matching
        val bbcMatches = FavouritesView.filterUnavailable(list, "bbc")
        assertEquals(listOf(list[0], list[3]), bbcMatches)

        val greekMatches = FavouritesView.filterUnavailable(list, "ελληνικά")
        assertEquals(listOf(list[1]), greekMatches)

        val malayalamMatches = FavouritesView.filterUnavailable(list, "മനോരമ")
        assertEquals(listOf(list[2]), malayalamMatches)

        // Preserves original order
        assertEquals(listOf(list[0], list[3]), FavouritesView.filterUnavailable(list, "BBC"))

        // No matches returns empty list
        assertTrue(FavouritesView.filterUnavailable(list, "NonExistent").isEmpty())
    }
}

class PlaylistTextImportTest {
    @Test fun importFailureCases() {
        assertEquals("You're offline" to "Connect to the internet to add this playlist.",
            PlaylistText.importFailure(PlaylistProblem.OFFLINE, null, false))
        assertEquals("Couldn't reach the playlist" to "The playlist server didn't answer. Try again later.",
            PlaylistText.importFailure(PlaylistProblem.UNREACHABLE, null, false))
        assertEquals("Playlist unavailable" to "The playlist server answered with an error (HTTP 500). It may have moved or be down.",
            PlaylistText.importFailure(PlaylistProblem.HTTP_ERROR, 500, false))
        assertEquals("The playlist took too long" to "The download timed out. Check your connection and try again.",
            PlaylistText.importFailure(PlaylistProblem.TIMEOUT, null, false))
        assertEquals("This isn't a valid playlist" to "The link didn't return an M3U playlist.",
            PlaylistText.importFailure(PlaylistProblem.INVALID, null, isFile = false))
        assertEquals("This isn't a valid playlist" to "The file isn't an M3U playlist.",
            PlaylistText.importFailure(PlaylistProblem.INVALID, null, isFile = true))
        assertEquals("Playlist too large" to "Zinc Cast accepts playlist links up to 16 MiB (after decompression).",
            PlaylistText.importFailure(PlaylistProblem.TOO_LARGE, null, false))
        assertEquals("Couldn't open the playlist securely" to "Zinc Cast only downloads playlists from public https addresses and follows up to 5 redirects, each checked the same way. If your link is on your home network, save the playlist file to this phone and import it.",
            PlaylistText.importFailure(PlaylistProblem.REFUSED, null, false))
        assertEquals("Playlist too large" to "Zinc Cast accepts playlist files up to 8 MiB.",
            PlaylistText.importFailure(PlaylistProblem.TOO_LARGE, null, isFile = true))
        assertEquals("Couldn't add the playlist" to "Something went wrong. Try again.",
            PlaylistText.importFailure(PlaylistProblem.UNKNOWN, null, false))
    }

    @Test fun failureTextsStateTheRealLimits() {
        val big = PlaylistText.failure(PlaylistFailure(PlaylistProblem.TOO_LARGE), hasCopy = false).second
        assertTrue(big, big.contains("16 MiB") && big.contains("8 MiB"))
        val refused = PlaylistText.failure(PlaylistFailure(PlaylistProblem.REFUSED), hasCopy = true).second
        assertTrue(refused, refused.contains("5 redirects") && refused.endsWith("Showing the list saved earlier."))
        assertFalse(PlaylistText.importFailure(PlaylistProblem.REFUSED, null, false).second.contains("without redirects"))
    }

    @Test fun importFailureHttpErrorWithoutStatusHasNoNull() {
        val (title, body) = PlaylistText.importFailure(PlaylistProblem.HTTP_ERROR, null, false)
        assertEquals("Playlist unavailable", title)
        assertEquals("The playlist server answered with an error. It may have moved or be down.", body)
        assertFalse(body.contains("null"))
    }

    @Test fun noPlayableChannelsSingularPlural() {
        assertEquals(
            "No playable channels found" to "The playlist lists 1 entry, but none has an http or https stream.",
            PlaylistText.noPlayableChannels(1),
        )
        assertEquals(
            "No playable channels found" to "The playlist lists 12 entries, but none has an http or https stream.",
            PlaylistText.noPlayableChannels(12),
        )
    }

    @Test fun fileUnreadable() {
        assertEquals("Couldn't read that file" to "Try choosing it again.", PlaylistText.fileUnreadable())
    }

    @Test fun statusAllCases() {
        assertNull(PlaylistText.status(100, 5, legacy = true))
        assertNull(PlaylistText.status(50_000, 0, legacy = false))
        assertEquals(
            "1 entry wasn't added: unplayable, or beyond the 50,000-channel limit",
            PlaylistText.status(50_000, 1, legacy = false),
        )
        assertEquals(
            "20 entries weren't added: unplayable, or beyond the 50,000-channel limit",
            PlaylistText.status(50_000, 20, legacy = false),
        )
        assertEquals("1 entry skipped (no playable stream)", PlaylistText.status(100, 1, legacy = false))
        assertEquals("15 entries skipped (no playable stream)", PlaylistText.status(100, 15, legacy = false))
        assertNull(PlaylistText.status(100, 0, legacy = false))
    }
}

class LegacyScaleTest {
    @get:Rule val tmp = TemporaryFolder()

    companion object {
        fun printMaxHeap() {
            val maxMb = Runtime.getRuntime().maxMemory() / (1024 * 1024)
            println("BENCH maxHeap=${maxMb} MiB")
        }

        fun generateRealistic(count: Int): List<LiveChannel> {
            val rng = java.util.Random(42)
            val pool = (0 until 300).map { "Group_$it" }
            val list = ArrayList<LiveChannel>(count)
            for (i in 0 until count) {
                val nonAscii = (i % 20 == 0)
                val name = if (nonAscii) "മനോരമ ചാനൽ $i" else "Channel Alpha $i"
                val url = "https://stream.example.com/live/ch_$i/index.m3u8?token=" + "0123456789abcdef".repeat(3) + "_$i"
                val grp = if (i % 10 == 0) null else pool[rng.nextInt(pool.size)]
                val logo = "https://logo.example.com/img/2026/logos/channel_$i.png" + "_pad_pad_pad"
                list.add(LiveChannel(name, url, grp, logo, false))
            }
            return list
        }

        fun generatePathological(count: Int): List<LiveChannel> {
            val name = "A".repeat(200)
            val urlBase = "https://p.example/" + "u".repeat(4096 - 18)
            val grp = "G".repeat(200)
            val logo = "https://p.example/" + "l".repeat(4096 - 18)
            val list = ArrayList<LiveChannel>(count)
            for (i in 0 until count) {
                list.add(LiveChannel(name, urlBase, grp, logo, false))
            }
            return list
        }

        fun measureHeap(): Long {
            val samples = LongArray(5)
            for (i in 0 until 5) {
                System.gc()
                Thread.sleep(50)
                val rt = Runtime.getRuntime()
                samples[i] = rt.totalMemory() - rt.freeMemory()
            }
            samples.sort()
            return samples[2]
        }
    }

    @Test(timeout = 60_000)
    fun g1CacheV2WriteAndReadVerified() {
        printMaxHeap()
        val channels = generateRealistic(200_000)
        val snap = PlaylistSnapshot(channels, skipped = 5, fetchedAt = 1_700_000_000_000L)
        val src = PlaylistSource("scale-test", "Scale Test", "https://scale.example/m3u")
        val cache = FilePlaylistCache(tmp.root)

        val t0 = System.currentTimeMillis()
        cache.write(src, snap)
        val writeTime = System.currentTimeMillis() - t0

        val file = File(tmp.root, "${src.id}.bin")
        val fileSize = file.length()

        val fp = cache.fingerprint(snap)
        val t1 = System.currentTimeMillis()
        val verified = cache.readVerified(src, fp)
        val readTime = System.currentTimeMillis() - t1

        assertNotNull(verified)
        assertEquals(200_000, verified!!.channels.size)
        assertEquals(fp, cache.fingerprint(verified))

        println("BENCH G1 write=${writeTime}ms readVerified=${readTime}ms fileSize=${fileSize / (1024 * 1024)}MiB")
    }

    @Test(timeout = 60_000)
    fun g2PlaylistIndexBuild() {
        printMaxHeap()
        val channels = generateRealistic(200_000)

        // 3 warm-up rounds
        repeat(3) {
            PlaylistIndex.build(channels)
        }

        // Measured rounds (DL-19: nearest-rank p95 over BENCH_SAMPLES, monotonic clock; the old
        // times[19] of 20 was the maximum, so one GC pause failed a p95 requirement).
        val times = LongArray(BENCH_SAMPLES)
        for (i in times.indices) {
            val t0 = System.nanoTime()
            PlaylistIndex.build(channels)
            times[i] = (System.nanoTime() - t0) / 1_000_000
        }
        times.sort()
        val p50 = percentile(times, 50)
        val p95 = percentile(times, 95)

        println("BENCH G2 p50=${p50}ms p95=${p95}ms max=${times.last()}ms")
        assertTrue("G2 p95 ($p95 ms) must be <= 300 ms", p95 <= 300)
    }

    @Test(timeout = 60_000)
    fun g3ChannelFilterApply() {
        printMaxHeap()
        val channels = generateRealistic(200_000)
        val index = PlaylistIndex.build(channels)

        val popularGroup = index.groups[0]
        val favs1k = (0 until 1_000).map { index.favKey(it) }.toSet()
        val favs200k = (0 until 200_000).map { index.favKey(it) }.toSet()

        val scenarios = listOf(
            "query=1" to { ChannelFilter.apply(index, "a", LiveChip.All, emptySet()) },
            "query=3" to { ChannelFilter.apply(index, "alp", LiveChip.All, emptySet()) },
            "query=8" to { ChannelFilter.apply(index, "alpha 12", LiveChip.All, emptySet()) },
            "chip_only" to { ChannelFilter.apply(index, "", LiveChip.Group(popularGroup), emptySet()) },
            "chip_and_query" to { ChannelFilter.apply(index, "alp", LiveChip.Group(popularGroup), emptySet()) },
            "favs_1k" to { ChannelFilter.apply(index, "", LiveChip.Favourites, favs1k) },
            "favs_200k" to { ChannelFilter.apply(index, "", LiveChip.Favourites, favs200k) },
        )

        for ((name, action) in scenarios) {
            repeat(3) { action() }
            val times = LongArray(BENCH_SAMPLES)
            for (i in times.indices) {
                val t0 = System.nanoTime()
                action()
                times[i] = (System.nanoTime() - t0) / 1_000_000
            }
            times.sort()
            val p50 = percentile(times, 50)
            val p95 = percentile(times, 95)
            println("BENCH G3 $name p50=${p50}ms p95=${p95}ms max=${times.last()}ms")
            assertTrue("G3 $name p95 ($p95 ms) must be <= 250 ms", p95 <= 250)
        }
    }

    @Test(timeout = 60_000)
    fun g5MemoryRetainedHeap() {
        printMaxHeap()
        // Baseline before (b)
        val baseB = measureHeap()
        val channelsModel = ArrayList<com.zinccast.app.model.Channel>(200_000)
        val rng = java.util.Random(42)
        val pool = (0 until 300).map { "Group_$it" }
        for (i in 0 until 200_000) {
            val nonAscii = (i % 20 == 0)
            val name = if (nonAscii) "മനോരമ ചാനൽ $i" else "Channel Alpha $i"
            val url = "https://stream.example.com/live/ch_$i/index.m3u8?token=" + "0123456789abcdef".repeat(3) + "_$i"
            val grp = if (i % 10 == 0) null else pool[rng.nextInt(pool.size)]
            val logo = "https://logo.example.com/img/2026/logos/channel_$i.png" + "_pad_pad_pad"
            channelsModel.add(com.zinccast.app.model.Channel(name, url, grp, logo))
        }
        val heapB = (measureHeap() - baseB).coerceAtLeast(1)
        val mbB = heapB.toDouble() / (1024 * 1024)

        // Clear (b)
        channelsModel.clear()
        System.gc()
        Thread.sleep(100)

        // Baseline before (a)
        val baseA = measureHeap()
        val channelsLive = generateRealistic(200_000)
        val index = PlaylistIndex.build(channelsLive)
        val favs = HashSet<FavKey>(1000)
        for (i in 0 until 1000) favs.add(index.favKey(i))

        val heapA = (measureHeap() - baseA).coerceAtLeast(1)
        val mbA = heapA.toDouble() / (1024 * 1024)

        println("BENCH G5 heapA=${"%.2f".format(mbA)}MiB heapB=${"%.2f".format(mbB)}MiB")

        val limit = (1.10 * heapB + 4L * 1024 * 1024).toLong()
        assertTrue("Retained heap a ($mbA MiB) should be <= 1.10 * b + 4 MiB (${limit / (1024 * 1024)} MiB)", heapA <= limit)

        // Hold references alive
        assertEquals(200_000, channelsLive.size)
        assertEquals(200_000, index.channels.size)
        assertEquals(1000, favs.size)
    }

    /**
     * Inputs are capped (Rust 8 MiB, legacy file 32 MiB), so "50,000 channels at maximum field lengths" cannot occur.
     */
    @Test(timeout = 60_000)
    fun g6PathologicalAndRealisticEndToEnd() {
        printMaxHeap()
        val cache = FilePlaylistCache(tmp.root)

        // 1. Pathological channels respecting 32 MiB legacy input cap
        val perChannelChars = 200 + 4096 + 200 + 4096
        val pathologicalCount = (32 * 1024 * 1024) / perChannelChars
        println("BENCH G6 pathological_count=$pathologicalCount")

        val t0Path = System.currentTimeMillis()
        val pathChannels = generatePathological(pathologicalCount)
        val pathSnap = PlaylistSnapshot(pathChannels, 0, 1_700_000_000_000L)
        val pathSrc = PlaylistSource("path-max", "Pathological", "https://path.example/m3u")
        cache.write(pathSrc, pathSnap)
        val pathFp = cache.fingerprint(pathSnap)
        val pathVerified = cache.readVerified(pathSrc, pathFp)
        assertNotNull(pathVerified)
        val pathIndex = PlaylistIndex.build(pathVerified!!.channels)
        val pathFiltered = ChannelFilter.apply(pathIndex, "test", LiveChip.All, emptySet())
        val timePath = System.currentTimeMillis() - t0Path
        println("BENCH G6 pathological_${pathologicalCount} time=${timePath}ms filtered=${pathFiltered.size}")

        // Clear pathological references before realistic
        cache.delete(pathSrc)
        System.gc()
        Thread.sleep(50)

        // 2. Realistic 200,000 channels
        val t0Real = System.currentTimeMillis()
        val realChannels = generateRealistic(200_000)
        val realSnap = PlaylistSnapshot(realChannels, 0, 1_700_000_000_000L)
        val realSrc = PlaylistSource("real-200k", "Realistic", "https://real.example/m3u")
        cache.write(realSrc, realSnap)
        val realFp = cache.fingerprint(realSnap)
        val realVerified = cache.readVerified(realSrc, realFp)
        assertNotNull(realVerified)
        val realIndex = PlaylistIndex.build(realVerified!!.channels)
        val realFiltered = ChannelFilter.apply(realIndex, "Alpha", LiveChip.All, emptySet())
        val timeReal = System.currentTimeMillis() - t0Real
        println("BENCH G6 realistic_200k time=${timeReal}ms filtered=${realFiltered.size}")
    }

    @Test
    fun favouritesViewRevertOnFailNotStarred() {
        // Channel was originally unstarred (wasOn = false). User tapped star (optimistic on).
        // Save failed -> revert to pre-tap state (wasOn = false), so it must be not starred.
        val set = mutableSetOf<FavKey>()
        val key = FavKey(1234L, 5678L)
        set.add(key) // optimistic state after tap
        val removed = FavouritesView.revert(set, key, wasOn = false)
        assertTrue(removed)
        assertFalse(set.contains(key))
    }

    @Test
    fun favouritesViewRevertOffFailStarred() {
        // Channel was originally starred (wasOn = true). User tapped unstar (optimistic off).
        // Save failed -> revert to pre-tap state (wasOn = true), so it must be starred.
        val set = mutableSetOf<FavKey>() // optimistic state after tap (removed)
        val key = FavKey(1234L, 5678L)
        val added = FavouritesView.revert(set, key, wasOn = true)
        assertTrue(added)
        assertTrue(set.contains(key))
    }

    @Test
    fun unavailableLinksAllowedSchemes() {
        val allowed = listOf(
            "rtmp://example.com/live",
            "RTMP://example.com/live",
            "rtmps://example.com/live",
            "rtsp://example.com/live",
            "rtsps://example.com/live",
            "udp://@239.1.1.1:1234",
            "rtp://@239.1.1.1:1234",
            "http://example.com/stream.m3u8",
            "https://example.com/stream.m3u8",
            "mms://example.com/live",
            "mmsh://example.com/live",
        )
        for (url in allowed) {
            assertTrue("Expected allowed scheme for $url", UnavailableLinks.canOpen(url))
        }

        val rejected = listOf(
            "content://media/external/video/media/1",
            "file:///sdcard/Download/test.m3u",
            "intent://view#Intent;scheme=http;package=com.test;end",
            "javascript:alert(1)",
            "data:text/html,hello",
            "about:blank",
            "custom://example.com",
            "",
            "no_scheme_at_all",
            "://no_scheme",
            ":empty_scheme",
        )
        for (url in rejected) {
            assertFalse("Expected rejected scheme for $url", UnavailableLinks.canOpen(url))
        }
    }
}

/** Benchmark samples per measurement: p95 (nearest rank) is then the 38th of 40 sorted samples. */
internal const val BENCH_SAMPLES = 40

/** Nearest-rank percentile of [sorted] (ascending): the smallest value with at least [p]% at or below it. */
internal fun percentile(sorted: LongArray, p: Int): Long {
    require(sorted.isNotEmpty() && p in 1..100)
    val rank = Math.ceil(p / 100.0 * sorted.size).toInt()
    return sorted[rank - 1]
}

/**
 * The current thread's CPU time, through java.lang.management by reflection (the unit-test
 * classpath is android.jar, which lacks that package; the host JVM running the tests has it).
 */
internal object ThreadCpu {
    private val bean: Any? = runCatching {
        Class.forName("java.lang.management.ManagementFactory").getMethod("getThreadMXBean").invoke(null)
    }.getOrNull()
    private val itf = runCatching { Class.forName("java.lang.management.ThreadMXBean") }.getOrNull()
    private val cpuTime = itf?.let { runCatching { it.getMethod("getCurrentThreadCpuTime") }.getOrNull() }
    private val supportedM = itf?.let { runCatching { it.getMethod("isCurrentThreadCpuTimeSupported") }.getOrNull() }

    fun supported(): Boolean =
        bean != null && cpuTime != null && (supportedM?.invoke(bean) as? Boolean) == true && nanos() >= 0

    fun nanos(): Long = (cpuTime?.invoke(bean) as? Long) ?: -1L
}
