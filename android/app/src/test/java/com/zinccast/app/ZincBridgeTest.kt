package com.zinccast.app

import com.sun.net.httpserver.HttpServer
import com.zinccast.app.core.events
import com.zinccast.core.EngineEvent
import com.zinccast.core.EngineOptions
import com.zinccast.core.PlaybackState
import com.zinccast.core.ZincEngine
import com.zinccast.core.ZincException
import com.zinccast.core.coreVersion
import com.zinccast.core.defaultEngineOptions
import com.zinccast.core.errorCode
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
 * coroutine cancellation reaching Rust, listener removal, and engine shutdown.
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
        assertEquals("0.3.0", coreVersion())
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

    private fun description() = """<?xml version="1.0"?>
<root xmlns="urn:schemas-upnp-org:device-1-0"><device>
<deviceType>urn:schemas-upnp-org:device:MediaRenderer:1</deviceType>
<friendlyName>JVM Mock</friendlyName><manufacturer>Zinc</manufacturer><modelName>T</modelName>
<UDN>$udn</UDN><serviceList><service>
<serviceType>urn:schemas-upnp-org:service:AVTransport:1</serviceType>
<controlURL>/avt</controlURL><eventSubURL>/evt</eventSubURL></service></serviceList></device></root>"""

    private fun soap(action: String, inner: String) =
        """<?xml version="1.0"?><s:Envelope xmlns:s="http://schemas.xmlsoap.org/soap/envelope/"><s:Body><u:${action}Response xmlns:u="urn:schemas-upnp-org:service:AVTransport:1">$inner</u:${action}Response></s:Body></s:Envelope>"""
}
