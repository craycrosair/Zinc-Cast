package com.zinccast.app

import com.sun.net.httpserver.HttpServer
import com.zinccast.app.core.BundledCaches
import com.zinccast.app.core.CacheValidators
import com.zinccast.app.core.CreateResult
import com.zinccast.app.core.FetchProgress
import com.zinccast.app.core.FetchResult
import com.zinccast.app.core.FetchStage
import com.zinccast.app.core.FilePlaylistCache
import com.zinccast.app.core.FilePlaylistFs
import com.zinccast.app.core.LiveChannel
import com.zinccast.app.core.PlaylistCache
import com.zinccast.app.core.PlaylistDownloader
import com.zinccast.app.core.PlaylistFetcher
import com.zinccast.app.core.PlaylistKind
import com.zinccast.app.core.PlaylistLoader
import com.zinccast.app.core.PlaylistProblem
import com.zinccast.app.core.PlaylistSnapshot
import com.zinccast.app.core.PlaylistSource
import com.zinccast.app.core.PlaylistStore
import com.zinccast.app.core.PlaylistText
import com.zinccast.app.core.RunningFetch
import com.zinccast.app.core.StoredValidators
import com.zinccast.core.Playlist
import com.zinccast.core.PlaylistChannel
import com.zinccast.core.PlaylistFetchOutcome
import com.zinccast.core.PlaylistProgress
import com.zinccast.core.PlaylistStage
import com.zinccast.core.PlaylistValidators
import com.zinccast.core.ZincEngine
import com.zinccast.core.ZincException
import com.zinccast.core.defaultEngineOptions
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.supervisorScope
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.net.InetSocketAddress
import java.nio.ByteBuffer
import java.security.MessageDigest
import java.util.UUID
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

class PlaylistFetchTest {
    @get:Rule val tmp = TemporaryFolder()

    private val src = PlaylistSource("u-test", "Test", "https://a.example/list.m3u")
    private val snap = PlaylistSnapshot(
        listOf(
            LiveChannel("Channel One", "https://s.example/1.m3u8", "News", "https://logo.example/1.png", false),
            LiveChannel("Channel Two", "http://s.example/2", null, null, true),
        ),
        skipped = 1,
        fetchedAt = 1_700_000_000_000L,
    )

    private fun sha256(bytes: ByteArray): ByteArray =
        MessageDigest.getInstance("SHA-256").digest(bytes)

    @Test fun sidecarRoundTrip() {
        val cache = FilePlaylistCache(tmp.root)
        assertNull(cache.readValidators(src))

        val fp = cache.fingerprintOf(snap)
        val stored = StoredValidators(
            validators = CacheValidators(etag = "\"v1-abc\"", lastModified = "Wed, 21 Oct 2015 07:28:00 GMT"),
            checkedAt = 1_700_000_123_456L,
            fingerprint = fp,
        )
        cache.writeValidators(src, stored)

        assertEquals(stored, cache.readValidators(src))
        assertEquals(stored, FilePlaylistCache(tmp.root).readValidators(src))
        assertFalse(stored.validators.isEmpty)
        assertTrue(CacheValidators(null, null).isEmpty)
    }

    @Test fun sidecarNeverStoresTheUrl() {
        val cache = FilePlaylistCache(tmp.root)
        val secretUrl = "https://user:pass@private.example/tv/playlist.m3u?token=super_secret_token_99"
        val secretSrc = PlaylistSource("u-secret", "Secret", secretUrl)
        val stored = StoredValidators(
            validators = CacheValidators(etag = "\"etag-1\"", lastModified = "Thu, 01 Jan 1970 00:00:00 GMT"),
            checkedAt = 1_700_000_000_000L,
            fingerprint = cache.fingerprintOf(snap),
        )
        cache.writeValidators(secretSrc, stored)

        val valFile = File(tmp.root, "${secretSrc.id}.val")
        assertTrue(valFile.exists())
        val raw = valFile.readBytes()
        val text = raw.toString(Charsets.ISO_8859_1)
        assertFalse(text.contains(secretUrl))
        assertFalse(text.contains("user:pass"))
        assertFalse(text.contains("private.example"))
        assertFalse(text.contains("super_secret_token_99"))
    }

    @Test fun sidecarForAnotherUrlIsIgnored() {
        val cache = FilePlaylistCache(tmp.root)
        val stored = StoredValidators(
            validators = CacheValidators(etag = "\"abc\"", lastModified = null),
            checkedAt = 1_700_000_000_000L,
            fingerprint = cache.fingerprintOf(snap),
        )
        cache.writeValidators(src, stored)

        val otherSrc = src.copy(url = "https://a.example/other.m3u")
        assertNull(cache.readValidators(otherSrc))
        assertTrue(File(tmp.root, "${src.id}.val").exists())
        assertEquals(stored, cache.readValidators(src))
    }

    @Test fun corruptOrForeignSidecarIsIgnoredAndCacheUntouched() {
        val cache = FilePlaylistCache(tmp.root)
        cache.write(src, snap)
        val binFile = File(tmp.root, "${src.id}.bin")
        val originalBin = binFile.readBytes()

        val stored = StoredValidators(
            validators = CacheValidators(etag = "\"etag-ok\"", lastModified = "Mon, 01 Jan 2024 00:00:00 GMT"),
            checkedAt = 1_700_000_000_000L,
            fingerprint = cache.fingerprintOf(snap),
        )
        cache.writeValidators(src, stored)
        val valFile = File(tmp.root, "${src.id}.val")
        val validBytes = valFile.readBytes()

        // 1. Truncated sidecar
        valFile.writeBytes(validBytes.copyOf(12))
        assertNull(cache.readValidators(src))
        assertTrue(valFile.exists())
        assertArrayEquals(originalBin, binFile.readBytes())
        assertEquals(snap, cache.read(src))

        // 2. Wrong magic
        val wrongMagic = validBytes.copyOf()
        ByteBuffer.wrap(wrongMagic).putInt(0, 0x12345678)
        valFile.writeBytes(wrongMagic)
        assertNull(cache.readValidators(src))
        assertTrue(valFile.exists())
        assertArrayEquals(originalBin, binFile.readBytes())
        assertEquals(snap, cache.read(src))

        // 3. Version 1 (written before channels stored request headers: never trusted, so the
        //    playlist is refetched in full once and its headers arrive) and an unknown version 3
        for (v in listOf(1, 3)) {
            val other = validBytes.copyOf()
            ByteBuffer.wrap(other).putInt(4, v)
            valFile.writeBytes(other)
            assertNull("sidecar version $v", cache.readValidators(src))
        }
        assertTrue(valFile.exists())
        assertArrayEquals(originalBin, binFile.readBytes())
        assertEquals(snap, cache.read(src))

        // 4. Trailing byte
        valFile.writeBytes(validBytes + byteArrayOf(0x42))
        assertNull(cache.readValidators(src))
        assertTrue(valFile.exists())
        assertArrayEquals(originalBin, binFile.readBytes())
        assertEquals(snap, cache.read(src))
    }

    @Test fun invalidValidatorStringsAreDropped() {
        val cache = FilePlaylistCache(tmp.root)
        val bad = StoredValidators(
            validators = CacheValidators(
                etag = "\"bad\"\r\nInjected: yes",
                lastModified = "x".repeat(300),
            ),
            checkedAt = 1_700_000_000_000L,
            fingerprint = cache.fingerprintOf(snap),
        )
        cache.writeValidators(src, bad)

        val read = cache.readValidators(src)
        if (read != null) {
            assertNull(read.validators.etag)
            assertNull(read.validators.lastModified)
            assertTrue(read.validators.isEmpty)
        }

        val mixed = StoredValidators(
            validators = CacheValidators(
                etag = "\"good-etag\"",
                lastModified = "   ",
            ),
            checkedAt = 1_700_000_000_000L,
            fingerprint = cache.fingerprintOf(snap),
        )
        cache.writeValidators(src, mixed)
        val readMixed = cache.readValidators(src)
        assertNotNull(readMixed)
        assertEquals("\"good-etag\"", readMixed!!.validators.etag)
        assertNull(readMixed.validators.lastModified)
    }

    @Test fun writingValidatorsLeavesV2CacheBytesIdentical() {
        val cache = FilePlaylistCache(tmp.root)
        cache.write(src, snap)
        val binFile = File(tmp.root, "${src.id}.bin")
        val initialBytes = binFile.readBytes()
        val initialHash = sha256(initialBytes)

        val fp = cache.fingerprintOf(snap)
        cache.writeValidators(src, StoredValidators(CacheValidators("\"1\"", null), 100L, fp))
        assertArrayEquals(initialHash, sha256(binFile.readBytes()))
        assertArrayEquals(initialBytes, binFile.readBytes())

        cache.writeValidators(src, StoredValidators(CacheValidators("\"2\"", "Tue, 02 Jan 2024 00:00:00 GMT"), 200L, fp))
        assertArrayEquals(initialHash, sha256(binFile.readBytes()))
        assertArrayEquals(initialBytes, binFile.readBytes())

        cache.writeValidators(src, null)
        assertArrayEquals(initialHash, sha256(binFile.readBytes()))
        assertArrayEquals(initialBytes, binFile.readBytes())
        assertEquals(snap, cache.read(src))
    }

    @Test fun deleteRemovesSidecar() {
        val cache = FilePlaylistCache(tmp.root)
        cache.write(src, snap)
        val stored = StoredValidators(CacheValidators("\"v1\"", null), 100L, cache.fingerprintOf(snap))
        cache.writeValidators(src, stored)

        val binFile = File(tmp.root, "${src.id}.bin")
        val valFile = File(tmp.root, "${src.id}.val")
        val valTmpFile = File(tmp.root, "${src.id}.val.tmp")
        valTmpFile.writeText("leftover")

        assertTrue(binFile.exists())
        assertTrue(valFile.exists())
        assertTrue(valTmpFile.exists())

        cache.delete(src)
        assertFalse(binFile.exists())
        assertFalse(valFile.exists())
        assertFalse(valTmpFile.exists())

        // writeValidators(source, null) removes .val and .val.tmp without touching .bin
        cache.write(src, snap)
        cache.writeValidators(src, stored)
        valTmpFile.writeText("leftover")
        cache.writeValidators(src, null)
        assertTrue(binFile.exists())
        assertFalse(valFile.exists())
        assertFalse(valTmpFile.exists())
    }

    @Test fun fingerprintOfMatchesFingerprint() {
        val cache = FilePlaylistCache(tmp.root)
        assertEquals(cache.fingerprint(snap), cache.fingerprintOf(snap))
        val empty = PlaylistSnapshot(emptyList(), 0, 0L)
        assertEquals(cache.fingerprint(empty), cache.fingerprintOf(empty))
    }

    @Test fun stageTexts() {
        val connecting = PlaylistText.stage(FetchProgress(FetchStage.CONNECTING, 0L, null, 0))
        val downloadingKnown = PlaylistText.stage(FetchProgress(FetchStage.DOWNLOADING, 1_200_000L, 4_000_000L, 0))
        val downloadingUnknown = PlaylistText.stage(FetchProgress(FetchStage.DOWNLOADING, 1_200_000L, null, 0))
        val reading = PlaylistText.stage(FetchProgress(FetchStage.READING, 1_200_000L, null, 12_345))
        val done = PlaylistText.stage(FetchProgress(FetchStage.DONE, 1_200_000L, 1_200_000L, 12_345))

        assertEquals("Connecting…", connecting)
        assertEquals("Downloading 1.2 of 4.0 MB", downloadingKnown)
        assertEquals("Downloading 1.2 MB", downloadingUnknown)
        assertEquals("Reading 12,345 channels", reading)
        assertEquals("Finishing…", done)
        assertEquals("Up to date", PlaylistText.UP_TO_DATE)

        for (line in listOf(connecting, downloadingKnown, downloadingUnknown, reading, done, PlaylistText.UP_TO_DATE)) {
            assertFalse("Stage text must never contain a URL: $line", line.contains("http", ignoreCase = true))
        }
    }

    @Test fun janitorAndOrphanStepRemoveSidecars() {
        val dir = tmp.newFolder("user_playlists_sidecars")
        val fs = FilePlaylistFs(dir) { true }
        val cache = FilePlaylistCache(dir)
        val store = PlaylistStore(fs, headerReader = cache::readHeader)

        // 1. Janitor removes .val on store.remove(id)
        val created = store.create(PlaylistKind.URL, "https://a.example/live.m3u", null, "Live", 100L)
        val removedId = (created as CreateResult.Committed).id
        val removedSrc = PlaylistSource(removedId, "Live", "https://a.example/live.m3u")
        cache.write(removedSrc, snap)
        cache.writeValidators(removedSrc, StoredValidators(CacheValidators("\"v1\"", null), 100L, cache.fingerprintOf(snap)))
        assertTrue(File(dir, "$removedId.val").exists())

        store.remove(removedId)
        assertFalse(File(dir, "$removedId.bin").exists())
        assertFalse(File(dir, "$removedId.val").exists())

        // 2. Startup orphan step cleans orphaned .val without incrementing orphansDeleted
        val validCreated = store.create(PlaylistKind.URL, "https://a.example/keep.m3u", null, "Keep", 200L)
        val validId = (validCreated as CreateResult.Committed).id
        val validSrc = PlaylistSource(validId, "Keep", "https://a.example/keep.m3u")
        cache.write(validSrc, snap)
        cache.writeValidators(validSrc, StoredValidators(CacheValidators("\"keep\"", null), 200L, cache.fingerprintOf(snap)))

        val orphanValId = "u-" + UUID.randomUUID()
        File(dir, "$orphanValId.val").writeBytes(byteArrayOf(1, 2, 3))
        File(dir, "$validId.val.tmp").writeBytes(byteArrayOf(4, 5))

        val bundledOrphanId = BundledCaches.IDS[0]
        File(dir, "$bundledOrphanId.val").writeBytes(byteArrayOf(6, 7))

        val bundledKeptId = BundledCaches.IDS[1]
        val bundledKeptSrc = PlaylistSource(bundledKeptId, "Bundled", "https://b.example/b.m3u")
        cache.write(bundledKeptSrc, snap)
        cache.writeValidators(bundledKeptSrc, StoredValidators(CacheValidators("\"b1\"", null), 300L, cache.fingerprintOf(snap)))

        val orphanBinAndValId = "u-" + UUID.randomUUID()
        val orphanSrc = PlaylistSource(orphanBinAndValId, "Orphan", "https://o.example/o.m3u")
        cache.write(orphanSrc, snap)
        cache.writeValidators(orphanSrc, StoredValidators(CacheValidators("\"o1\"", null), 400L, cache.fingerprintOf(snap)))

        val bootStore = PlaylistStore(fs, headerReader = cache::readHeader)
        val report = bootStore.load()

        // Only orphanBinAndValId.bin counts in orphansDeleted; .val cleanups do not
        assertEquals(1, report.orphansDeleted)
        assertFalse(File(dir, "$orphanValId.val").exists())
        assertFalse(File(dir, "$validId.val.tmp").exists())
        assertFalse(File(dir, "$bundledOrphanId.val").exists())
        assertFalse(File(dir, "$orphanBinAndValId.bin").exists())
        assertFalse(File(dir, "$orphanBinAndValId.val").exists())

        assertTrue(File(dir, "$validId.bin").exists())
        assertTrue(File(dir, "$validId.val").exists())
        assertTrue(File(dir, "$bundledKeptId.bin").exists())
        assertTrue(File(dir, "$bundledKeptId.val").exists())
    }

    private class FakeRunning(
        var currentProgress: FetchProgress = FetchProgress(FetchStage.CONNECTING, 0L, null, 0),
    ) : RunningFetch {
        val deferred = CompletableDeferred<FetchResult>()
        var cancelled = false
        var closeCount = 0

        override fun progress(): FetchProgress = currentProgress

        override suspend fun result(): FetchResult = deferred.await()

        override fun cancel() {
            cancelled = true
            deferred.cancel()
        }

        override fun close() {
            closeCount++
        }
    }

    private class FakeFetcher(
        private val onStart: (url: String, validators: CacheValidators?, running: FakeRunning) -> Unit = { _, _, _ -> },
    ) : PlaylistFetcher {
        val started = mutableListOf<Pair<String, CacheValidators?>>()
        val runs = mutableListOf<FakeRunning>()

        override fun start(url: String, validators: CacheValidators?): RunningFetch {
            started += url to validators
            val running = FakeRunning()
            runs += running
            onStart(url, validators, running)
            return running
        }
    }

    private val loaderNow = 1_700_100_000_000L
    private val unusedDownloader = PlaylistDownloader { error("downloader must not be called when fetcher is provided") }

    @OptIn(ExperimentalCoroutinesApi::class)
    private fun TestScope.loader(
        cache: PlaylistCache,
        fetcher: PlaylistFetcher? = null,
        downloader: PlaylistDownloader = unusedDownloader,
        online: Boolean = true,
        now: () -> Long = { loaderNow },
        staleAfterMs: Long = PlaylistLoader.STALE_AFTER_MS,
        pollMs: Long = 250L,
    ) = PlaylistLoader(
        source = src,
        cache = cache,
        downloader = downloader,
        scope = this,
        io = StandardTestDispatcher(testScheduler),
        isOnline = { online },
        now = now,
        staleAfterMs = staleAfterMs,
        remote = true,
        fetcher = fetcher,
        pollMs = pollMs,
    )

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test fun noSidecar_sendsNoValidators() = runTest {
        val cache = FilePlaylistCache(tmp.root)
        cache.write(src, snap)
        val fetcher = FakeFetcher { _, _, r ->
            r.deferred.complete(FetchResult.Fetched(snap.channels, snap.skipped, CacheValidators(null, null)))
        }
        val l = loader(cache, fetcher)
        l.open(); advanceUntilIdle()

        assertEquals(listOf(src.url to null), fetcher.started)
        assertEquals(1, fetcher.runs.single().closeCount)
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test fun matchingFingerprint_sendsStoredValidators() = runTest {
        val cache = FilePlaylistCache(tmp.root)
        cache.write(src, snap)
        val expected = CacheValidators("\"v1\"", "Wed, 21 Oct 2015 07:28:00 GMT")
        cache.writeValidators(
            src,
            StoredValidators(expected, loaderNow - PlaylistLoader.STALE_AFTER_MS, cache.fingerprintOf(snap)),
        )
        val fetcher = FakeFetcher { _, _, r ->
            r.deferred.complete(FetchResult.NotModified(expected))
        }
        val l = loader(cache, fetcher)
        l.open(); advanceUntilIdle()

        assertEquals(listOf(src.url to expected), fetcher.started)
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test fun mismatchedFingerprint_sendsNone() = runTest {
        val cache = FilePlaylistCache(tmp.root)
        cache.write(src, snap)
        val otherSnap = PlaylistSnapshot(
            listOf(LiveChannel("Other", "https://other.example/stream.m3u8", null, null, false)),
            skipped = 0,
            fetchedAt = snap.fetchedAt,
        )
        cache.writeValidators(
            src,
            StoredValidators(
                CacheValidators("\"stale\"", null),
                loaderNow - PlaylistLoader.STALE_AFTER_MS,
                cache.fingerprintOf(otherSnap),
            ),
        )
        val fetcher = FakeFetcher { _, _, r ->
            r.deferred.complete(FetchResult.Fetched(snap.channels, snap.skipped, CacheValidators("\"fresh\"", null)))
        }
        val l = loader(cache, fetcher)
        l.open(); advanceUntilIdle()

        assertEquals(listOf(src.url to null), fetcher.started)
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test fun notModified_keepsCacheBytesAndUpdatesCheckedAt() = runTest {
        val cache = FilePlaylistCache(tmp.root)
        cache.write(src, snap)
        val binFile = File(tmp.root, "${src.id}.bin")
        val beforeSha = sha256(binFile.readBytes())
        val sent = CacheValidators("\"v1\"", "Mon, 01 Jan 2024 00:00:00 GMT")
        cache.writeValidators(
            src,
            StoredValidators(sent, loaderNow - PlaylistLoader.STALE_AFTER_MS - 1_000L, cache.fingerprintOf(snap)),
        )

        val updated = CacheValidators("\"v2\"", null)
        val fetcher = FakeFetcher { _, _, r ->
            r.deferred.complete(FetchResult.NotModified(updated))
        }
        val l = loader(cache, fetcher)
        l.open(); advanceUntilIdle()

        assertArrayEquals(beforeSha, sha256(binFile.readBytes()))
        val sidecar = cache.readValidators(src)
        assertNotNull(sidecar)
        assertEquals(StoredValidators(updated, loaderNow, cache.fingerprintOf(snap)), sidecar)
        val s = l.state.value
        assertTrue(s.upToDate)
        assertNull(s.failure)
        assertFalse(s.loading)
        assertNull(s.progress)
        assertEquals(loaderNow, s.checkedAt)
        assertEquals(snap, s.snapshot)
        assertEquals(1, fetcher.runs.single().closeCount)
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test fun staleness_usesCheckedAt() = runTest {
        val cache = FilePlaylistCache(tmp.root)
        val oldSnap = snap.copy(fetchedAt = loaderNow - PlaylistLoader.STALE_AFTER_MS * 2)
        cache.write(src, oldSnap)

        val recentCheckedAt = loaderNow - 60_000L
        cache.writeValidators(
            src,
            StoredValidators(CacheValidators("\"v1\"", null), recentCheckedAt, cache.fingerprintOf(oldSnap)),
        )
        val fetcher1 = FakeFetcher()
        val l1 = loader(cache, fetcher1)
        l1.open(); advanceUntilIdle()
        assertTrue(fetcher1.started.isEmpty())
        assertEquals(recentCheckedAt, l1.state.value.checkedAt)
        assertEquals(oldSnap, l1.state.value.snapshot)

        val oldCheckedAt = loaderNow - PlaylistLoader.STALE_AFTER_MS
        cache.writeValidators(
            src,
            StoredValidators(CacheValidators("\"v1\"", null), oldCheckedAt, cache.fingerprintOf(oldSnap)),
        )
        val fetcher2 = FakeFetcher { _, _, r ->
            r.deferred.complete(FetchResult.NotModified(CacheValidators("\"v1\"", null)))
        }
        val l2 = loader(cache, fetcher2)
        l2.open(); advanceUntilIdle()
        assertEquals(1, fetcher2.started.size)
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test fun fetched_writesCacheThenSidecar() = runTest {
        val cache = FilePlaylistCache(tmp.root)
        val validators = CacheValidators("\"v9\"", "Tue, 02 Jan 2024 00:00:00 GMT")
        val fetcher = FakeFetcher { _, _, r ->
            r.deferred.complete(FetchResult.Fetched(snap.channels, snap.skipped, validators))
        }
        val l = loader(cache, fetcher)
        l.open(); advanceUntilIdle()

        val expectedSnap = snap.copy(fetchedAt = loaderNow)
        assertEquals(expectedSnap, cache.read(src))
        assertEquals(StoredValidators(validators, loaderNow, cache.fingerprintOf(expectedSnap)), cache.readValidators(src))
        val s = l.state.value
        assertEquals(expectedSnap, s.snapshot)
        assertFalse(s.loading)
        assertNull(s.failure)
        assertNull(s.progress)
        assertFalse(s.upToDate)
        assertEquals(loaderNow, s.checkedAt)
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test fun fetched_withEmptyValidators_removesSidecar() = runTest {
        val cache = FilePlaylistCache(tmp.root)
        cache.write(src, snap)
        cache.writeValidators(
            src,
            StoredValidators(CacheValidators("\"v1\"", null), loaderNow - PlaylistLoader.STALE_AFTER_MS, cache.fingerprintOf(snap)),
        )
        val valFile = File(tmp.root, "${src.id}.val")
        assertTrue(valFile.exists())

        val newChannels = listOf(LiveChannel("New", "https://new.example/1.m3u8", null, null, false))
        val fetcher = FakeFetcher { _, _, r ->
            r.deferred.complete(FetchResult.Fetched(newChannels, 0, CacheValidators(null, null)))
        }
        val l = loader(cache, fetcher)
        l.open(); advanceUntilIdle()

        assertEquals(newChannels, cache.read(src)!!.channels)
        assertNull(cache.readValidators(src))
        assertFalse(valFile.exists())
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test fun userCancel_keepsSnapshotAndWritesNothing() = runTest {
        val cache = FilePlaylistCache(tmp.root)
        cache.write(src, snap)
        cache.writeValidators(
            src,
            StoredValidators(CacheValidators("\"v1\"", null), loaderNow - PlaylistLoader.STALE_AFTER_MS, cache.fingerprintOf(snap)),
        )
        val binFile = File(tmp.root, "${src.id}.bin")
        val valFile = File(tmp.root, "${src.id}.val")
        val beforeBin = binFile.readBytes()
        val beforeVal = valFile.readBytes()

        val fetcher = FakeFetcher()
        val l = loader(cache, fetcher)
        l.open(); runCurrent()
        assertTrue(l.state.value.loading)

        l.cancel(); advanceUntilIdle()
        val run = fetcher.runs.single()
        assertTrue(run.cancelled)
        assertEquals(1, run.closeCount)
        assertFalse(l.state.value.loading)
        assertNull(l.state.value.progress)
        assertNull(l.state.value.failure)
        assertEquals(snap, l.state.value.snapshot)
        assertArrayEquals(beforeBin, binFile.readBytes())
        assertArrayEquals(beforeVal, valFile.readBytes())
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test fun cancelRacingCompletion_writesNothing() = runTest {
        val cache = FilePlaylistCache(tmp.root)
        val fetcher1 = FakeFetcher()
        val l1 = loader(cache, fetcher1)
        l1.open(); runCurrent()
        fetcher1.runs.single().deferred.complete(
            FetchResult.Fetched(snap.channels, snap.skipped, CacheValidators("\"race1\"", null)),
        )
        l1.cancel()
        advanceUntilIdle()
        assertNull(cache.read(src))
        assertNull(cache.readValidators(src))
        assertNull(l1.state.value.snapshot)
        assertEquals(1, fetcher1.runs.single().closeCount)

        var racingCloseCount = 0
        var racingCancelled = false
        lateinit var l2: PlaylistLoader
        val fetcher2 = PlaylistFetcher { _, _ ->
            object : RunningFetch {
                override fun progress() = FetchProgress(FetchStage.DONE, 100L, 100L, 1)
                override suspend fun result(): FetchResult {
                    l2.cancel()
                    return FetchResult.Fetched(snap.channels, snap.skipped, CacheValidators("\"race2\"", null))
                }
                override fun cancel() { racingCancelled = true }
                override fun close() { racingCloseCount++ }
            }
        }
        l2 = loader(cache, fetcher2)
        l2.open(); advanceUntilIdle()
        assertTrue(racingCancelled)
        assertEquals(1, racingCloseCount)
        assertNull(cache.read(src))
        assertNull(cache.readValidators(src))
        assertNull(l2.state.value.snapshot)
        assertFalse(l2.state.value.loading)
        assertNull(l2.state.value.progress)
        assertNull(l2.state.value.failure)
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test fun coreCancelError_isNotAFailure() = runTest {
        val cache = FilePlaylistCache(tmp.root)
        val fetcher = FakeFetcher { _, _, r ->
            r.deferred.completeExceptionally(ZincException.OperationCancelled())
        }
        val l = loader(cache, fetcher)
        l.open(); advanceUntilIdle()

        assertNull(l.state.value.failure)
        assertFalse(l.state.value.loading)
        assertNull(l.state.value.progress)
        assertEquals(1, fetcher.runs.single().closeCount)
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test fun interrupted_keepsSnapshotAndClassifies() = runTest {
        val cache = FilePlaylistCache(tmp.root)
        cache.write(src, snap)
        cache.writeValidators(
            src,
            StoredValidators(CacheValidators("\"v1\"", null), loaderNow - PlaylistLoader.STALE_AFTER_MS, cache.fingerprintOf(snap)),
        )
        val binFile = File(tmp.root, "${src.id}.bin")
        val valFile = File(tmp.root, "${src.id}.val")
        val beforeBin = binFile.readBytes()
        val beforeVal = valFile.readBytes()

        val httpFetcher = FakeFetcher { _, _, r ->
            r.deferred.completeExceptionally(ZincException.SourceUnavailable("503", 503.toUShort()))
        }
        val l1 = loader(cache, httpFetcher)
        l1.open(); advanceUntilIdle()
        assertEquals(PlaylistProblem.HTTP_ERROR, l1.state.value.failure?.problem)
        assertEquals(503, l1.state.value.failure?.httpStatus)
        assertEquals(snap, l1.state.value.snapshot)
        assertFalse(l1.state.value.loading)
        assertNull(l1.state.value.progress)
        assertEquals(1, httpFetcher.runs.single().closeCount)
        assertArrayEquals(beforeBin, binFile.readBytes())
        assertArrayEquals(beforeVal, valFile.readBytes())

        val timeoutFetcher = FakeFetcher { _, _, r ->
            r.deferred.completeExceptionally(ZincException.Timeout("download", 10_000uL))
        }
        val l2 = loader(cache, timeoutFetcher)
        l2.open(); advanceUntilIdle()
        assertEquals(PlaylistProblem.TIMEOUT, l2.state.value.failure?.problem)
        assertEquals(snap, l2.state.value.snapshot)
        assertFalse(l2.state.value.loading)
        assertNull(l2.state.value.progress)
        assertEquals(1, timeoutFetcher.runs.single().closeCount)
        assertArrayEquals(beforeBin, binFile.readBytes())
        assertArrayEquals(beforeVal, valFile.readBytes())
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test fun progressIsPublished() = runTest {
        val cache = FilePlaylistCache(tmp.root)
        val fetcher = FakeFetcher()
        val l = loader(cache, fetcher, pollMs = 250L)
        l.open(); runCurrent()

        assertEquals(FetchProgress(FetchStage.CONNECTING, 0L, null, 0), l.state.value.progress)

        val run = fetcher.runs.single()
        val downloading = FetchProgress(FetchStage.DOWNLOADING, 500_000L, 2_000_000L, 0)
        run.currentProgress = downloading
        advanceTimeBy(250L); runCurrent()
        assertEquals(downloading, l.state.value.progress)

        run.deferred.complete(FetchResult.Fetched(snap.channels, 0, CacheValidators(null, null)))
        advanceUntilIdle()
        assertNull(l.state.value.progress)
        assertEquals(1, run.closeCount)
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test fun largePlaylist50k_roundTrip() = runTest {
        val cache = FilePlaylistCache(tmp.root)
        val channels = List(50_000) { i ->
            LiveChannel("Channel $i", "https://s.example/$i.m3u8", "Group ${i % 20}", null, false, "tvg.$i")
        }
        val validators = CacheValidators("\"50k\"", null)
        val fetcher = FakeFetcher { _, _, r ->
            r.deferred.complete(FetchResult.Fetched(channels, skipped = 7, validators = validators))
        }
        val l = loader(cache, fetcher)
        val t0 = System.nanoTime()
        l.open(); advanceUntilIdle()
        val elapsedMs = (System.nanoTime() - t0) / 1_000_000L
        println("largePlaylist50k_roundTrip: $elapsedMs ms")

        assertTrue("50k round-trip took too long: $elapsedMs ms", elapsedMs < 30_000L)
        val stateSnap = l.state.value.snapshot
        assertNotNull(stateSnap)
        assertEquals(50_000, stateSnap!!.channels.size)
        assertEquals(stateSnap, cache.read(src))
        assertEquals(cache.fingerprintOf(stateSnap), cache.readValidators(src)?.fingerprint)
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test fun withoutFetcher_behaviourUnchanged() = runTest {
        val cache = FilePlaylistCache(tmp.root)
        var calls = 0
        val l = PlaylistLoader(
            source = src,
            cache = cache,
            downloader = PlaylistDownloader {
                calls++
                snap.channels to 2
            },
            scope = this,
            io = StandardTestDispatcher(testScheduler),
            isOnline = { true },
            now = { loaderNow },
        )
        l.open(); advanceUntilIdle()

        val expected = snap.copy(skipped = 2, fetchedAt = loaderNow)
        assertEquals(1, calls)
        assertEquals(expected, l.state.value.snapshot)
        assertEquals(expected, cache.read(src))
        assertNull(l.state.value.progress)
        assertFalse(l.state.value.upToDate)
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test fun clockMovedBack_checkedAtInFuture_isStale() = runTest {
        val cache = FilePlaylistCache(tmp.root)
        val pastSnap = snap.copy(fetchedAt = loaderNow - 10_000L)
        cache.write(src, pastSnap)
        cache.writeValidators(
            src,
            StoredValidators(
                CacheValidators("\"v1\"", null),
                checkedAt = loaderNow + 60_000L,
                fingerprint = cache.fingerprintOf(pastSnap),
            ),
        )
        val fetcher = FakeFetcher { _, _, r ->
            r.deferred.complete(FetchResult.NotModified(CacheValidators("\"v1\"", null)))
        }
        val l = loader(cache, fetcher)
        l.open(); advanceUntilIdle()

        assertEquals(1, fetcher.started.size)
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test fun sidecarForOtherCopy_checkedAtIgnored() = runTest {
        val cache = FilePlaylistCache(tmp.root)
        val oldSnap = snap.copy(fetchedAt = loaderNow - PlaylistLoader.STALE_AFTER_MS)
        cache.write(src, oldSnap)

        val otherSnap = PlaylistSnapshot(
            listOf(LiveChannel("Other", "https://other.example/stream.m3u8", null, null, false)),
            skipped = 0,
            fetchedAt = oldSnap.fetchedAt,
        )
        cache.writeValidators(
            src,
            StoredValidators(
                CacheValidators("\"other\"", null),
                checkedAt = loaderNow - 60_000L,
                fingerprint = cache.fingerprintOf(otherSnap),
            ),
        )

        val fetcher = FakeFetcher()
        val l = loader(cache, fetcher)
        l.open(); runCurrent()

        assertTrue(l.state.value.cacheChecked)
        assertNull(l.state.value.checkedAt)
        assertEquals(listOf(src.url to null), fetcher.started)

        fetcher.runs.single().deferred.complete(
            FetchResult.Fetched(snap.channels, snap.skipped, CacheValidators("\"new\"", null)),
        )
        advanceUntilIdle()
        assertEquals(loaderNow, l.state.value.checkedAt)
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test fun offline_clearsUpToDate() = runTest {
        val cache = FilePlaylistCache(tmp.root)
        cache.write(src, snap)
        val v = CacheValidators("\"v1\"", null)
        cache.writeValidators(
            src,
            StoredValidators(v, loaderNow - PlaylistLoader.STALE_AFTER_MS, cache.fingerprintOf(snap)),
        )

        var online = true
        val fetcher = FakeFetcher { _, _, r ->
            r.deferred.complete(FetchResult.NotModified(v))
        }
        val l = PlaylistLoader(
            source = src,
            cache = cache,
            downloader = unusedDownloader,
            scope = this,
            io = StandardTestDispatcher(testScheduler),
            isOnline = { online },
            now = { loaderNow },
            fetcher = fetcher,
        )
        l.open(); advanceUntilIdle()
        assertTrue(l.state.value.upToDate)

        online = false
        l.refresh(); advanceUntilIdle()
        assertFalse(l.state.value.upToDate)
        assertEquals(PlaylistProblem.OFFLINE, l.state.value.failure?.problem)
        assertEquals(1, fetcher.started.size)
    }

    @Test fun progressMapping() {
        assertEquals(
            FetchProgress(FetchStage.CONNECTING, 0L, null, 0),
            PlaylistProgress(PlaylistStage.CONNECTING, 0uL, null, 0u).toFetchProgress(),
        )
        assertEquals(
            FetchProgress(FetchStage.DOWNLOADING, 123_456L, 999_999L, 12),
            PlaylistProgress(PlaylistStage.DOWNLOADING, 123_456uL, 999_999uL, 12u).toFetchProgress(),
        )
        assertEquals(
            FetchProgress(FetchStage.READING, 500L, null, Int.MAX_VALUE),
            PlaylistProgress(PlaylistStage.READING, 500uL, null, UInt.MAX_VALUE).toFetchProgress(),
        )
        assertEquals(
            FetchProgress(FetchStage.DONE, 500L, 500L, Int.MAX_VALUE),
            PlaylistProgress(PlaylistStage.DONE, 500uL, 500uL, Int.MAX_VALUE.toUInt() + 1u).toFetchProgress(),
        )
    }

    @Test fun outcomeMapping() {
        val nmWithVals = PlaylistFetchOutcome.NotModified(
            PlaylistValidators("\"e1\"", "Mon, 01 Jan 2024 00:00:00 GMT"),
        ).toFetchResult()
        assertEquals(
            FetchResult.NotModified(CacheValidators("\"e1\"", "Mon, 01 Jan 2024 00:00:00 GMT")),
            nmWithVals,
        )

        val nmEmpty = PlaylistFetchOutcome.NotModified(
            PlaylistValidators(null, null),
        ).toFetchResult()
        assertEquals(FetchResult.NotModified(CacheValidators(null, null)), nmEmpty)
        assertTrue((nmEmpty as FetchResult.NotModified).validators.isEmpty)

        val channels = listOf(
            PlaylistChannel("One", "https://s.example/1.m3u8", "News", "https://l.example/1.png", "tvg.1", true),
            PlaylistChannel("Two", "http://s.example/2", null, null, null, false),
        )
        val fetched = PlaylistFetchOutcome.Fetched(
            Playlist(channels, 3u),
            PlaylistValidators("\"e2\"", null),
        ).toFetchResult()
        assertEquals(
            FetchResult.Fetched(
                channels = listOf(
                    LiveChannel("One", "https://s.example/1.m3u8", "News", "https://l.example/1.png", true, "tvg.1"),
                    LiveChannel("Two", "http://s.example/2", null, null, false, null),
                ),
                skipped = 3,
                validators = CacheValidators("\"e2\"", null),
            ),
            fetched,
        )

        val fetchedEmpty = PlaylistFetchOutcome.Fetched(
            Playlist(emptyList(), 0u),
            PlaylistValidators(null, null),
        ).toFetchResult() as FetchResult.Fetched
        assertTrue(fetchedEmpty.channels.isEmpty())
        assertEquals(0, fetchedEmpty.skipped)
        assertTrue(fetchedEmpty.validators.isEmpty)
    }

    private var bridgeServer: HttpServer? = null
    private var bridgeExecutor: ExecutorService? = null
    private var bridgeEngine: ZincEngine? = null
    private var bridgeRelease: CountDownLatch? = null

    private fun startBridge(configure: (HttpServer) -> Unit): Pair<ZincEngine, String> {
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        val executor = Executors.newCachedThreadPool()
        bridgeExecutor = executor
        server.executor = executor
        configure(server)
        server.start()
        bridgeServer = server
        val engine = ZincEngine.withOptions(defaultEngineOptions().copy(allowLoopback = true))
        bridgeEngine = engine
        return engine to "http://127.0.0.1:${server.address.port}"
    }

    @After
    fun tearDownBridge() {
        bridgeRelease?.countDown()
        bridgeRelease = null
        bridgeEngine?.let {
            it.shutdown()
            it.close()
        }
        bridgeEngine = null
        bridgeServer?.stop(0)
        bridgeServer = null
        bridgeExecutor?.shutdownNow()
        bridgeExecutor = null
    }

    @Test fun bridge_fetchThenConditional304() = runBlocking {
        val m3u = "#EXTM3U\n#EXTINF:-1,Bridge One\nhttps://s.example/one.m3u8\n"
        val seenIfNoneMatch = CopyOnWriteArrayList<String?>()
        val (engine, baseUrl) = startBridge { server ->
            server.createContext("/cond.m3u") { ex ->
                val inm = ex.requestHeaders.getFirst("If-None-Match")
                seenIfNoneMatch += inm
                if (inm == "\"v1\"") {
                    ex.responseHeaders.add("ETag", "\"v1\"")
                    ex.sendResponseHeaders(304, -1)
                    ex.close()
                } else {
                    val bytes = m3u.toByteArray(Charsets.UTF_8)
                    ex.responseHeaders.add("ETag", "\"v1\"")
                    ex.sendResponseHeaders(200, bytes.size.toLong())
                    ex.responseBody.use { it.write(bytes) }
                }
            }
        }

        val fetcher = EnginePlaylistFetcher(engine)
        val url = "$baseUrl/cond.m3u"

        val run1 = fetcher.start(url, null)
        val res1 = try {
            withTimeout(5_000) { run1.result() }
        } finally {
            run1.close()
        }
        assertTrue(res1 is FetchResult.Fetched)
        val fetched = res1 as FetchResult.Fetched
        assertEquals("\"v1\"", fetched.validators.etag)
        assertEquals(listOf("Bridge One"), fetched.channels.map { it.name })

        val run2 = fetcher.start(url, fetched.validators)
        val res2 = try {
            withTimeout(5_000) { run2.result() }
        } finally {
            run2.close()
        }
        assertTrue(res2 is FetchResult.NotModified)
        assertEquals(listOf<String?>(null, "\"v1\""), seenIfNoneMatch.toList())
    }

    @Test fun bridge_progressDuringSlowDownload() = runBlocking {
        val chunks = listOf(
            "#EXTM3U\n#EXTINF:-1,Ch 1\nhttps://s.example/1.m3u8\n",
            "#EXTINF:-1,Ch 2\nhttps://s.example/2.m3u8\n",
            "#EXTINF:-1,Ch 3\nhttps://s.example/3.m3u8\n",
            "#EXTINF:-1,Ch 4\nhttps://s.example/4.m3u8\n",
        ).map { it.toByteArray(Charsets.UTF_8) }
        val totalSize = chunks.sumOf { it.size }.toLong()

        val (engine, baseUrl) = startBridge { server ->
            server.createContext("/slow-chunks.m3u") { ex ->
                ex.sendResponseHeaders(200, totalSize)
                ex.responseBody.use { out ->
                    for ((idx, chunk) in chunks.withIndex()) {
                        out.write(chunk)
                        out.flush()
                        if (idx < chunks.lastIndex) Thread.sleep(250)
                    }
                }
            }
        }

        val running = EnginePlaylistFetcher(engine).start("$baseUrl/slow-chunks.m3u", null)
        try {
            val stages = CopyOnWriteArrayList<FetchStage>()
            var maxPollMs = 0L
            val res = coroutineScope {
                val poller = launch {
                    while (isActive) {
                        val t0 = System.nanoTime()
                        val p = running.progress()
                        val dtMs = (System.nanoTime() - t0) / 1_000_000L
                        if (dtMs > maxPollMs) maxPollMs = dtMs
                        stages += p.stage
                        delay(15)
                    }
                }
                try {
                    withTimeout(10_000) { running.result() }
                } finally {
                    poller.cancel()
                }
            }
            assertTrue("progress() took ${maxPollMs}ms (>= 100ms)", maxPollMs < 100L)
            assertTrue("expected non-CONNECTING stage, saw $stages", stages.any { it != FetchStage.CONNECTING })
            assertTrue(res is FetchResult.Fetched)
            assertEquals(4, (res as FetchResult.Fetched).channels.size)
        } finally {
            running.close()
        }
    }

    @Test fun bridge_cancelStopsFetch() = runBlocking {
        val handlerEntered = CountDownLatch(1)
        val release = CountDownLatch(1)
        bridgeRelease = release
        val m3u = "#EXTM3U\n#EXTINF:-1,Slow\nhttps://s.example/slow.m3u8\n"

        val (engine, baseUrl) = startBridge { server ->
            server.createContext("/slow.m3u") { ex ->
                handlerEntered.countDown()
                release.await(10, TimeUnit.SECONDS)
                runCatching {
                    val b = m3u.toByteArray(Charsets.UTF_8)
                    ex.sendResponseHeaders(200, b.size.toLong())
                    ex.responseBody.use { it.write(b) }
                }
            }
        }

        val running = EnginePlaylistFetcher(engine).start("$baseUrl/slow.m3u", null)
        try {
            supervisorScope {
                val deferred = async(Dispatchers.Default) { running.result() }
                assertTrue("request reached server", handlerEntered.await(5, TimeUnit.SECONDS))
                running.cancel()
                var thrown: Throwable? = null
                try {
                    withTimeout(5_000) { deferred.await() }
                } catch (e: Throwable) {
                    thrown = e
                }
                assertTrue("expected OperationCancelled, got $thrown", thrown is ZincException.OperationCancelled)
            }
        } finally {
            release.countDown()
            running.close()
            running.close()
        }
    }

    @Test fun bridge_refusedUrl() {
        val prod = ZincEngine()
        try {
            val fetcher = EnginePlaylistFetcher(prod)
            var thrown: Throwable? = null
            try {
                fetcher.start("http://127.0.0.1/x", null)
            } catch (e: Throwable) {
                thrown = e
            }
            assertTrue("expected InvalidEndpoint, got $thrown", thrown is ZincException.InvalidEndpoint)
        } finally {
            prod.shutdown()
            prod.close()
        }
    }

    private fun blockingWriteCache(
        realCache: FilePlaylistCache,
        entered: CountDownLatch,
        release: CountDownLatch,
        exited: CountDownLatch,
    ): PlaylistCache = object : PlaylistCache {
        override fun read(source: PlaylistSource) = realCache.read(source)
        override fun write(source: PlaylistSource, snapshot: PlaylistSnapshot) {
            entered.countDown()
            release.await(5, TimeUnit.SECONDS)
            try {
                realCache.write(source, snapshot)
            } finally {
                exited.countDown()
            }
        }
        override fun delete(source: PlaylistSource) = realCache.delete(source)
        override fun readValidators(source: PlaylistSource) = realCache.readValidators(source)
        override fun writeValidators(source: PlaylistSource, stored: StoredValidators?) =
            realCache.writeValidators(source, stored)
        override fun fingerprintOf(snapshot: PlaylistSnapshot) = realCache.fingerprintOf(snapshot)
    }

    @Test fun cancelDuringBlockedWrite_thenRefresh_staysLoading() = runBlocking {
        val realCache = FilePlaylistCache(tmp.root)
        val writeEntered = CountDownLatch(1)
        val releaseWrite = CountDownLatch(1)
        val writeExited = CountDownLatch(1)
        val cache = blockingWriteCache(realCache, writeEntered, releaseWrite, writeExited)
        val io = Executors.newSingleThreadExecutor().asCoroutineDispatcher()
        val supervisor = SupervisorJob()
        val scope = CoroutineScope(supervisor + Dispatchers.Default)
        try {
            val fetchCount = AtomicInteger(0)
            val fetcher = FakeFetcher { _, _, r ->
                if (fetchCount.incrementAndGet() == 1) {
                    r.deferred.complete(FetchResult.Fetched(snap.channels, snap.skipped, CacheValidators("\"v1\"", null)))
                }
            }
            val loader = PlaylistLoader(
                source = src,
                cache = cache,
                downloader = unusedDownloader,
                scope = scope,
                io = io,
                isOnline = { true },
                now = { loaderNow },
                fetcher = fetcher,
            )

            loader.open()
            assertTrue(writeEntered.await(5, TimeUnit.SECONDS))
            val firstJob = supervisor.children.single()

            loader.cancel()
            loader.refresh()

            withTimeout(5_000) {
                while (!loader.state.value.loading || fetcher.runs.size < 2) delay(10)
            }

            releaseWrite.countDown()
            assertTrue(writeExited.await(5, TimeUnit.SECONDS))
            withTimeout(5_000) {
                firstJob.join()
            }
            assertEquals(1, fetcher.runs[0].closeCount)

            assertTrue(loader.state.value.loading)
            val diskSnap = cache.read(src)
            val diskVals = cache.readValidators(src)
            if (diskSnap == null) {
                assertNull(diskVals)
            } else {
                assertEquals(cache.fingerprintOf(diskSnap), diskVals?.fingerprint)
            }

            loader.cancel()
            assertFalse(loader.state.value.loading)
        } finally {
            releaseWrite.countDown()
            scope.cancel()
            io.close()
        }
    }

    @Test fun nonFetcher_cancelDuringBlockedWrite_thenRefresh_staysLoading() = runBlocking {
        val realCache = FilePlaylistCache(tmp.root)
        val writeEntered = CountDownLatch(1)
        val releaseWrite = CountDownLatch(1)
        val writeExited = CountDownLatch(1)
        val cache = blockingWriteCache(realCache, writeEntered, releaseWrite, writeExited)
        val io = Executors.newSingleThreadExecutor().asCoroutineDispatcher()
        val supervisor = SupervisorJob()
        val scope = CoroutineScope(supervisor + Dispatchers.Default)
        try {
            val calls = AtomicInteger(0)
            val secondDownloadEntered = CountDownLatch(1)
            val secondDownload = CompletableDeferred<Pair<List<LiveChannel>, Int>>()
            val loader = PlaylistLoader(
                source = src,
                cache = cache,
                downloader = PlaylistDownloader {
                    if (calls.incrementAndGet() == 1) {
                        snap.channels to snap.skipped
                    } else {
                        secondDownloadEntered.countDown()
                        secondDownload.await()
                    }
                },
                scope = scope,
                io = io,
                isOnline = { true },
                now = { loaderNow },
            )

            loader.open()
            assertTrue(writeEntered.await(5, TimeUnit.SECONDS))
            val firstJob = supervisor.children.single()

            loader.cancel()
            loader.refresh()

            assertTrue(secondDownloadEntered.await(5, TimeUnit.SECONDS))
            withTimeout(5_000) {
                while (!loader.state.value.loading) delay(10)
            }

            releaseWrite.countDown()
            assertTrue(writeExited.await(5, TimeUnit.SECONDS))
            withTimeout(5_000) {
                firstJob.join()
            }

            assertTrue(loader.state.value.loading)

            loader.cancel()
            assertFalse(loader.state.value.loading)
        } finally {
            releaseWrite.countDown()
            scope.cancel()
            io.close()
        }
    }
}
