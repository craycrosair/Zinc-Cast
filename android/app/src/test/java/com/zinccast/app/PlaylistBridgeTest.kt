package com.zinccast.app

import com.sun.net.httpserver.HttpServer
import com.zinccast.app.core.FilePlaylistCache
import com.zinccast.app.core.LiveChannel
import com.zinccast.app.core.PlaylistLoader
import com.zinccast.app.core.PlaylistProblem
import com.zinccast.app.core.PlaylistSource
import com.zinccast.core.ZincEngine
import com.zinccast.core.ZincException
import com.zinccast.core.defaultEngineOptions
import com.zinccast.core.errorCode
import com.zinccast.core.parsePlaylist
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.net.InetSocketAddress
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Live TV playlists through the UniFFI bridge: the generated Kotlin bindings call the host build
 * of the Rust core (JNA), which downloads from a JDK HTTP server on 127.0.0.1. Loopback is only
 * reachable because the test engine sets `allowLoopback` (production refuses it).
 */
class PlaylistBridgeTest {
    @get:Rule val tmp = TemporaryFolder()

    private lateinit var server: HttpServer
    private lateinit var engine: ZincEngine
    private val clientGone = CountDownLatch(1)
    private val handlerEntered = CountDownLatch(1)
    private val release = CountDownLatch(1)

    private val m3u = "#EXTM3U\r\n#EXTINF:-1 tvg-id=\"m\" group-title=\"News\",മനോരമ ന്യൂസ്\r\nhttps://s.example/m.m3u8?token=t\r\n" +
        "#EXTINF:-1,Needs headers\r\n#EXTVLCOPT:http-user-agent=Mozilla\r\nhttps://s.example/h.m3u8\r\n#EXTINF:-1,SRT\r\nsrt://1.2.3.4:1\r\n"

    @Before
    fun setUp() {
        server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.executor = java.util.concurrent.Executors.newCachedThreadPool()
        fun reply(path: String, status: Int, body: String) = server.createContext(path) { ex ->
            val b = body.toByteArray(Charsets.UTF_8)
            ex.sendResponseHeaders(status, b.size.toLong()); ex.responseBody.use { it.write(b) }
        }
        reply("/ok.m3u", 200, m3u)
        reply("/empty.m3u", 200, "#EXTM3U\n")
        reply("/page.m3u", 200, "<!DOCTYPE html><html>Not found</html>")
        reply("/gone.m3u", 404, "missing")
        server.createContext("/slow.m3u") { ex ->
            handlerEntered.countDown()
            // Wait until the test releases us; then try to answer. A closed connection fails.
            release.await(10, TimeUnit.SECONDS)
            try {
                val b = m3u.toByteArray()
                ex.sendResponseHeaders(200, b.size.toLong()); ex.responseBody.use { it.write(b) }
            } catch (_: java.io.IOException) {
                clientGone.countDown()
            }
        }
        server.start()
        engine = ZincEngine.withOptions(defaultEngineOptions().copy(allowLoopback = true))
    }

    @After
    fun tearDown() {
        release.countDown()
        engine.shutdown(); engine.close()
        server.stop(0)
    }

    private fun url(path: String) = "http://127.0.0.1:${server.address.port}$path"

    @Test fun validPlaylistIsFetchedAndParsedInRust() = runBlocking {
        val p = engine.fetchPlaylist(url("/ok.m3u"))
        assertEquals(listOf("മനോരമ ന്യൂസ്", "Needs headers"), p.channels.map { it.name })
        assertEquals("https://s.example/m.m3u8?token=t", p.channels[0].streamUrl)
        assertEquals("News", p.channels[0].group)
        assertTrue(p.channels[1].needsHeaders)
        assertEquals(1u, p.skippedEntries)
    }

    @Test fun emptyPlaylistIsNotAnError() = runBlocking {
        assertTrue(engine.fetchPlaylist(url("/empty.m3u")).channels.isEmpty())
    }

    @Test fun httpErrorCarriesTheStatus() = runBlocking {
        try {
            engine.fetchPlaylist(url("/gone.m3u")); fail("expected SourceUnavailable")
        } catch (e: ZincException.SourceUnavailable) {
            assertEquals(404.toUShort(), e.httpStatus)
            assertEquals("source_unavailable", errorCode(e))
        }
    }

    @Test fun webPageIsAnInvalidPlaylist() = runBlocking {
        try {
            engine.fetchPlaylist(url("/page.m3u")); fail("expected InvalidPlaylist")
        } catch (e: ZincException.InvalidPlaylist) {
            assertEquals("invalid_playlist", errorCode(e))
        }
    }

    @Test fun invalidUrlsAreRefusedByTheRustPolicy() = runBlocking {
        val prod = ZincEngine()
        try {
            for (bad in listOf("", "not a url", "http://iptv-org.github.io/x.m3u", url("/ok.m3u"), "https://10.0.0.1/x.m3u", "file:///etc/hosts")) {
                try {
                    prod.fetchPlaylist(bad); fail("expected InvalidEndpoint for '$bad'")
                } catch (e: ZincException.InvalidEndpoint) { /* expected */ }
            }
        } finally { prod.shutdown(); prod.close() }
    }

    @Test fun cancellingTheCoroutineAbortsTheRustDownload() = runBlocking {
        val job = async(Dispatchers.Default) { engine.fetchPlaylist(url("/slow.m3u")) }
        assertTrue("request reached the server", handlerEntered.await(5, TimeUnit.SECONDS))
        job.cancel()
        delay(300) // the dropped Rust future aborts its task, which closes the socket
        release.countDown()
        assertTrue("server saw the client go away", clientGone.await(5, TimeUnit.SECONDS))
        assertTrue(job.isCancelled)
    }

    @Test fun parserIsReachableWithoutNetwork() {
        val p = parsePlaylist("#EXTM3U\n#EXTINF:-1,A\nhttps://a.example/a\n")
        assertEquals("A", p.channels.single().name)
    }

    /** End to end: loader + Rust download + file cache; reopening offline shows the saved copy. */
    @Test fun loaderCachesRealDownloadsAndServesThemOffline() = runBlocking {
        val source = PlaylistSource("bridge", "Bridge", url("/ok.m3u"))
        val cache = FilePlaylistCache(tmp.root)
        val downloader = com.zinccast.app.core.PlaylistDownloader { u ->
            val p = engine.fetchPlaylist(u)
            p.channels.map { LiveChannel(it.name, it.streamUrl, it.group, it.logoUrl, it.needsHeaders) } to p.skippedEntries.toInt()
        }
        val online = AtomicBoolean(true)
        val first = PlaylistLoader(source, cache, downloader, this, Dispatchers.IO, { online.get() })
        first.open()
        withTimeout(5_000) { while (first.state.value.snapshot == null) delay(20) }
        assertEquals(2, first.state.value.snapshot!!.channels.size)

        online.set(false)
        val reopened = PlaylistLoader(source, cache, downloader, this, Dispatchers.IO, { online.get() })
        reopened.open()
        withTimeout(5_000) { while (!reopened.state.value.cacheChecked) delay(20) }
        val s = reopened.state.value
        assertTrue(s.fromCache)
        assertEquals(first.state.value.snapshot, s.snapshot)
        assertNull("fresh copy: no download attempted, so no offline error", s.failure)

        reopened.refresh()
        withTimeout(5_000) { while (reopened.state.value.failure == null) delay(20) }
        assertEquals(PlaylistProblem.OFFLINE, reopened.state.value.failure!!.problem)
        assertEquals(first.state.value.snapshot, reopened.state.value.snapshot)
    }
}
