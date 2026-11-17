package com.zinccast.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.BeforeClass
import org.junit.Test

/**
 * JVM Unit tests verifying Rust-to-Android JNI interoperability for Phase 2 DLNA Core.
 */
class ZincCoreTest {

    companion object {
        @BeforeClass
        @JvmStatic
        fun setUp() {
            assertTrue("Native library 'zinc_core' must be successfully loaded", ZincCore.isLoaded())
        }
    }

    @Test
    fun testVersionMatches() {
        val version = ZincCore.getVersion()
        assertEquals("0.2.0-alpha", version)
    }

    @Test
    fun testPingRoundtripTransformation() {
        val nonce = 0x123456789ABCDEF0L
        val response = ZincCore.ping(nonce)

        assertNotEquals(nonce, response)
        val expected = nonce xor 0x5A17CA5700000001L
        assertEquals(expected, response)

        // Verifies XOR symmetry (f(f(x)) == x)
        val inverted = ZincCore.ping(response)
        assertEquals(nonce, inverted)
    }

    @Test
    fun testFormatGreeting() {
        val greeting = ZincCore.formatGreeting("JUnit Runner")
        assertEquals("Hello JUnit Runner, greetings from Zinc Cast Rust Core (v0.2.0-alpha)!", greeting)
    }

    @Test
    fun testGetCoreInfo() {
        val info = ZincCore.getCoreInfo()
        assertTrue("Core info must contain engine name", info.contains("ZincCast-Core"))
        assertTrue("Core info must contain version", info.contains("0.2.0-alpha"))
        assertTrue("Core info must indicate initialized", info.contains("Initialized: true"))
    }

    @Test
    fun testStartDiscoveryReturnsValidResult() {
        // Runs SSDP discovery for 1 second in test sandbox
        val result = ZincCore.startDiscovery(1)
        assertNotNull("DiscoveryResult must not be null", result)
        assertNotNull("Devices list must not be null", result.devices)
    }

    @Test
    fun testGetDiscoveredDevices() {
        val devices = ZincCore.getDiscoveredDevices()
        assertNotNull("Devices list must not be null", devices)
    }

    @Test
    fun testSelectNonExistentDevice() {
        val result = ZincCore.selectDevice("uuid:non-existent-device-12345")
        assertFalse("Selecting non-existent device must return ok=false", result.ok)
        assertNotNull("Must return error description", result.error)
        assertTrue(
            "Error should mention device not found, got: ${result.error}",
            result.error!!.contains("Device with UDN") || result.error!!.contains("not found")
        )
    }

    @Test
    fun testCastUrlWithoutSelectedDevice() {
        val result = ZincCore.castUrl("http://commondatastorage.googleapis.com/gtv-videos-bucket/sample/BigBuckBunny.mp4")
        assertFalse("Casting without selected device must fail", result.ok)
        assertNotNull("Error description must be present", result.error)
        assertTrue(
            "Error should mention no device selected, got: ${result.error}",
            result.error!!.contains("No DLNA MediaRenderer is currently selected")
        )
    }

    @Test
    fun testCastInvalidUrlSyntax() {
        val result = ZincCore.castUrl("not-a-valid-url")
        assertFalse("Invalid URL syntax must fail", result.ok)
        assertNotNull("Error description must be present", result.error)
    }

    @Test
    fun testPlaybackStatusStructure() {
        val status = ZincCore.getPlaybackStatus()
        assertNotNull("PlaybackStatus must not be null", status)
        assertNotNull("State string must not be null", status.state)
        assertNotNull("Raw transport state must not be null", status.rawTransportState)
    }
}
