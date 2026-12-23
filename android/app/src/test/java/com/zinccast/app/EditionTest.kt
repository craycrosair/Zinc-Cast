package com.zinccast.app

import androidx.media3.common.MimeTypes
import com.zinccast.app.core.Edition
import com.zinccast.app.core.Licences
import com.zinccast.app.core.PrivacyPolicy
import com.zinccast.app.core.Stores
import com.zinccast.app.player.SoftSound
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.util.Properties

/** The Google Play version differs from the owner's own only where it must (docs/BUILD.md). */
class EditionTest {
    private val store = Properties().apply { File("../store.properties").inputStream().use { load(it) } }

    @Test fun theOwnersVersionIsNotTheStoreVersion() {
        assertFalse(Edition.store)
        assertEquals("Zinc Cast", Edition.NAME)
        assertEquals(Stores.DEFAULT_SHORTCUTS, Stores.firstShortcuts(store = false))
        assertEquals("truehd", SoftSound.decoderName(MimeTypes.AUDIO_TRUEHD))
        assertEquals("dca", SoftSound.decoderName(MimeTypes.AUDIO_DTS_HD))
    }

    @Test fun theStoreVersionLeavesOutWhatIsNotCleared() {
        assertEquals(listOf("Internet Archive"), Stores.firstShortcuts(store = true).map { it.title })
        val all = SoftSound.decoders(store = false)
        val left = SoftSound.decoders(store = true)
        assertEquals(
            setOf(MimeTypes.AUDIO_TRUEHD, MimeTypes.AUDIO_DTS, MimeTypes.AUDIO_DTS_HD, MimeTypes.AUDIO_DTS_EXPRESS),
            all.keys - left.keys,
        )
    }

    /** What scripts/build-native.sh builds and what the app asks for stay in step, in both versions. */
    @Test fun decodersMatchTheNativeBuild() {
        val script = File("../../scripts/build-native.sh").readText()
        val built = Regex("ffmpeg_decoders=([a-z0-9,]+)").find(script)!!.groupValues[1].split(',').toSet()
        assertTrue(script.contains("%,mlp,truehd,dca}"))
        assertTrue(built.containsAll(SoftSound.decoders(store = false).values))
        assertTrue((built - setOf("mlp", "truehd", "dca")).containsAll(SoftSound.decoders(store = true).values))
    }

    @Test fun storeVersionFollowsTheVersionPolicy() {
        val name = store.getProperty("STORE_VERSION_NAME").trim()
        val code = VersionPolicyTest.Rules.code(name, store.getProperty("STORE_VERSION_BUILD").trim().toInt())
        assertTrue("$name must be a final version", code != null && '-' !in name)
        assertTrue(Regex("[a-z][a-z0-9_]*(\\.[a-z][a-z0-9_]*)+").matches(store.getProperty("STORE_ID").trim()))
        assertTrue("Play takes 30 characters", store.getProperty("STORE_NAME").trim().length in 1..30)
    }

    @Test fun privacyPolicyIsFilledIn() {
        val page = File("src/release/assets/${PrivacyPolicy.FILE}").readText()
        val body = PrivacyPolicy.body(page, "An App", "A & B", "help@example.com")
        assertTrue(body.contains("An App is made by A &amp; B. Questions: help@example.com."))
        assertFalse(body.contains("{{") || body.contains("<style>"))
        assertTrue(PrivacyPolicy.body(page, "An App", "", "").contains("[your support email]"))
    }

    @Test fun licenceFileIsRead() {
        val read = Licences.parse("a 1, b 2\nMIT\nCopyright A\n\nPermission\n\u000C\nc 3\nApache License 2.0\nTerms\n")
        assertEquals(listOf("a 1, b 2", "c 3"), read.map { it.parts })
        assertEquals("Copyright A\n\nPermission", read[0].text)
        assertEquals("Apache License 2.0", read[1].licence)
        assertTrue(Licences.NOTICES.any { it.parts.startsWith("FFmpeg") })
    }
}
