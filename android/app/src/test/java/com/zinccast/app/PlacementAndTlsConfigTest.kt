package com.zinccast.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * Structural guards (JVM tests cannot inflate the View-based screens without Robolectric, which
 * the project does not use). Rendering and interaction are verified on a device; see
 * docs/ZINC_CAST_LIVE_PLAYLISTS.md §10. Gradle runs unit tests with the module dir as cwd.
 */
class PlacementAndTlsConfigTest {
    private val main = File("src/main")
    private fun src(rel: String) = File(main, "java/com/zinccast/app/$rel").readText()

    @Test fun playlistCategoriesAreInLiveNotLibrary() {
        val live = src("ui/screens/LiveScreen.kt")
        val library = src("ui/screens/LibraryScreen.kt")
        assertTrue(live.contains("PlaylistLoader"))
        assertTrue(live.contains("ChannelsPage"))
        assertTrue(live.contains("AddPlaylistPage"))
        for (symbol in listOf("LivePlaylists", "LiveCategory", "PlaylistLoader", "ChannelsPage", "ProvidersPage", "AddPlaylistPage")) {
            assertFalse("Library must not show playlist symbols ($symbol)", library.contains(symbol))
        }
        // Library keeps its local-media section.
        assertTrue(library.contains("LocalMedia"))
    }

    @Test fun activityWiresPlaylistsToLiveAndBackToLive() {
        val activity = src("MainActivity.kt")
        assertTrue(activity.contains("live.loaderFactory"))
        assertTrue(activity.contains("live.onCopyLink"))
        assertTrue(activity.contains("live.onAddUrl"))
        assertTrue(activity.contains("live.onPickFile"))
        assertTrue(activity.contains("live.onRename"))
        assertTrue(activity.contains("live.onRemove"))
        assertTrue(activity.contains("live.onToggleFavorite"))
        assertTrue(activity.contains("liveGoBack = { live.handleBack() }"))
        assertFalse(activity.contains("library.loaderFactory"))
        assertFalse(activity.contains("libraryGoBack"))
    }

    @Test fun noBundledPlaylistUrlsUnderSrcMain() {
        val forbidden = listOf("BuddyChewChew", "plutotv", "plex_all", "samsungtvplus")
        val allMainFiles = main.walkTopDown().filter { it.isFile && (it.extension == "kt" || it.extension == "xml" || it.extension == "json") }
        for (f in allMainFiles) {
            val text = f.readText()
            for (s in forbidden) {
                assertFalse("Found forbidden string '$s' in ${f.path}", text.contains(s))
            }
            if (f.name == "PlaylistRepository.kt") {
                // BundledCaches.IDS keeps legacy cache deletion IDs
                assertFalse("Found iptv-org URL in ${f.path}", text.contains("iptv-org.github.io"))
            } else {
                assertFalse("Found forbidden string 'iptv-org' in ${f.path}", text.contains("iptv-org"))
            }
        }
    }

    @Test fun noHttpUrlConnectionOrPlaylistFetcherUnderCoreAndUi() {
        val targets = listOf(
            File(main, "java/com/zinccast/app/core"),
            File(main, "java/com/zinccast/app/ui"),
        )
        val files = targets.flatMap { it.walkTopDown().filter { f -> f.isFile && f.extension == "kt" } }
        for (f in files) {
            val text = f.readText()
            assertFalse("Found HttpURLConnection in ${f.name}", text.contains("HttpURLConnection"))
            assertFalse("Found openConnection( in ${f.name}", text.contains("openConnection("))
            // The removed Kotlin HTTP `object PlaylistFetcher` must not return; the Rust-backed `fun interface PlaylistFetcher` (WP-4b) is allowed.
            assertFalse("Found Kotlin PlaylistFetcher object/class or PlaylistFetcher.fetch( in ${f.name}",
                Regex("""\b(object|class)\s+PlaylistFetcher\b""").containsMatchIn(text) || text.contains("PlaylistFetcher.fetch("))
        }
        val mainActivityText = src("MainActivity.kt")
        assertTrue("MainActivity.kt must contain fetchPlaylist(", mainActivityText.contains("fetchPlaylist("))
    }

    @Test fun livePlaylistPagesUsesChannelFilterRunnerAndNoChannelFilter() {
        val text = src("ui/screens/LivePlaylistPages.kt")
        assertTrue("LivePlaylistPages.kt must contain ChannelFilterRunner(", text.contains("ChannelFilterRunner("))
        assertTrue("LivePlaylistPages.kt must contain Dispatchers.Default", text.contains("Dispatchers.Default"))
        // Channels filtering is offloaded to ChannelFilterRunner on Dispatchers.Default; never .filter over channels in the View
        val nonUnavailable = text.lines().filterNot { it.contains("unavailable.filter") }.joinToString("\n")
        assertFalse("LivePlaylistPages.kt must not contain .filter { over channels", nonUnavailable.contains(".filter {"))
        assertFalse("LivePlaylistPages.kt must not contain .filter(", text.contains(".filter("))
    }

    @Test fun liveScreenAndPagesContainNoForbiddenSymbols() {
        val forbidden = listOf("checkMedia", ".cast(", "URL(", "Glide", "Coil", "BitmapFactory")
        val files = listOf(src("ui/screens/LiveScreen.kt"), src("ui/screens/LivePlaylistPages.kt"))
        for (text in files) {
            for (symbol in forbidden) {
                assertFalse("Found $symbol in Live screen/pages", text.contains(symbol))
            }
        }
    }

    @Test fun storesDoesNotContainPlaylistJson() {
        val stores = src("core/Stores.kt")
        assertFalse("Stores.kt must not contain playlist.json", stores.contains("playlist.json"))
    }

    @Test fun mainActivityUsesOpenDocumentWithoutPersistablePermission() {
        val activity = src("MainActivity.kt")
        assertTrue("MainActivity.kt must contain OpenDocument()", activity.contains("OpenDocument()"))
        assertFalse("MainActivity.kt must not contain takePersistableUriPermission", activity.contains("takePersistableUriPermission"))
    }

    @Test fun thereIsExactlyOneLiveDestination() {
        val nav = src("ui/navigation/NavigationManager.kt")
        assertEquals(1, Regex("""\bLIVE\(""").findAll(nav).count())
    }

    /**
     * The verifier AAR supplies @xml/network_security_config with the CRL-host cleartext
     * allowances its revocation checks need. An app resource of the same name would silently
     * replace it (the cause of "Certificate does not specify OCSP responder" → Revoked).
     */
    @Test fun appDoesNotShadowTheVerifierNetworkSecurityConfig() {
        assertFalse(File(main, "res/xml/network_security_config.xml").exists())
        val manifest = File(main, "AndroidManifest.xml").readText().replace(Regex("<!--.*?-->", RegexOption.DOT_MATCHES_ALL), "")
        assertFalse(Regex("""android:networkSecurityConfig\s*=""").containsMatchIn(manifest))
        assertFalse(Regex("""android:usesCleartextTraffic\s*=\s*"true"""").containsMatchIn(manifest))
    }

    @Test fun proguardKeepsTheVerifierJniClasses() {
        val rules = File("proguard-rules.pro").readText()
        assertTrue(rules.contains("-keep, includedescriptorclasses class org.rustls.platformverifier.** { *; }"))
    }

    @Test fun cargoLockPinsTheFixedVerifierVersions() {
        val lock = File("../../rust/Cargo.lock").readLines()
        fun version(name: String): String {
            val i = lock.indexOfFirst { it.trim() == "name = \"$name\"" }
            assertTrue("$name missing from Cargo.lock", i >= 0)
            return lock[i + 1].substringAfter('"').substringBefore('"')
        }
        assertEquals("0.7.1", version("rustls-platform-verifier"))
        assertEquals("0.2.0", version("rustls-platform-verifier-android"))
    }
}
