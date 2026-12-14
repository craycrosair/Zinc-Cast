package com.zinccast.app

import com.zinccast.app.core.UrlRedaction
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class UrlRedactionTest {

    private val secrets = listOf("s3cr3tU", "p4ssW", "t0k3nX", "ab12cd", "u%40mail", "p%3Ass")
    private val forbiddenSubstrings = listOf("/live/", "get.php", "?", "@")

    private fun assertNoSecrets(out: String?) {
        if (out == null) return
        for (secret in secrets) {
            assertFalse("Output '$out' must not contain secret '$secret'", out.contains(secret, ignoreCase = true))
        }
        for (forbidden in forbiddenSubstrings) {
            assertFalse("Output '$out' must not contain forbidden substring '$forbidden'", out.contains(forbidden))
        }
    }

    @Test
    fun host_strips_userinfo_port_path_query() {
        val u1 = "https://s3cr3tU:p4ssW@Example.COM:8443/a/b?token=t0k3nX#f"
        val out1 = UrlRedaction.host(u1)
        assertNoSecrets(out1)
        assertEquals("example.com", out1)

        val u2 = "http://www.example.com/x"
        val out2 = UrlRedaction.host(u2)
        assertNoSecrets(out2)
        assertEquals("example.com", out2)

        val u3 = "http://[2001:db8::1]:8080/x"
        val out3 = UrlRedaction.host(u3)
        assertNoSecrets(out3)
        assertEquals("[2001:db8::1]", out3)
    }

    @Test
    fun host_handles_encoded_userinfo() {
        val u = "https://u%40mail:p%3Ass@cdn.example.net/x.m3u"
        val out = UrlRedaction.host(u)
        assertNoSecrets(out)
        assertEquals("cdn.example.net", out)
    }

    @Test
    fun host_is_null_for_non_http_or_garbage() {
        val inputs = listOf(
            "ftp://example.com/x",
            "not a url",
            "",
            null,
            "https://",
            "https://[::1/x",
        )
        for (input in inputs) {
            val out = UrlRedaction.host(input)
            assertNoSecrets(out)
            assertNull("Expected null host for '$input'", out)
        }
    }

    @Test
    fun playlistLabel_never_returns_the_input() {
        val malformedInputs = listOf(
            "http://example.com/live/s3cr3tU/p4ssW/1 2.ts",
            "http://exa_mple.com/get.php?username=s3cr3tU&password=p4ssW",
            "https://example.com/x?a={t0k3nX}",
            "https://s3cr3tU:p4 ssW@example.com/",
        )
        for (input in malformedInputs) {
            val label = UrlRedaction.playlistLabel(input)
            assertNoSecrets(label)
            assertFalse("playlistLabel must never return the input: '$input'", label == input)
            assertTrue(
                "Result '$label' must be either a host without secrets or UNKNOWN",
                label == UrlRedaction.UNKNOWN || label == "example.com" || label == "exa_mple.com",
            )
        }

        val garbage = "garbage s3cr3tU"
        val garbageLabel = UrlRedaction.playlistLabel(garbage)
        assertNoSecrets(garbageLabel)
        assertEquals(UrlRedaction.UNKNOWN, garbageLabel)
    }

    @Test
    fun scrub_xtream_paths_and_queries() {
        val input1 = "download from http://iptv.example:8080/live/s3cr3tU/p4ssW/101.m3u8 answered HTTP 403"
        val out1 = UrlRedaction.scrub(input1)
        assertNoSecrets(out1)
        assertEquals("download from http://iptv.example answered HTTP 403", out1)

        val input2 = "https://iptv.example/get.php?username=s3cr3tU&password=p4ssW&type=m3u_plus"
        val out2 = UrlRedaction.scrub(input2)
        assertNoSecrets(out2)
        assertEquals("https://iptv.example", out2)
    }

    @Test
    fun scrub_userinfo_and_tokens() {
        val input = "refused https://s3cr3tU:p4ssW@a.example/x?token=t0k3nX, then http://b.example/y?auth=ab12cd."
        val out = UrlRedaction.scrub(input)
        assertNoSecrets(out)
        assertEquals("refused https://a.example, then http://b.example.", out)
    }

    @Test
    fun scrub_encoded_urls() {
        val input1 = "bad link https%3A%2F%2Fs3cr3tU%3Ap4ssW%40a.example%2Flive%2Ft0k3nX here"
        val out1 = UrlRedaction.scrub(input1)
        assertNoSecrets(out1)
        assertEquals("bad link [link] here", out1)

        val input2 = "bad link https%3a%2f%2fs3cr3tU%3ap4ssW%40a.example%2flive%2ft0k3nX here"
        val out2 = UrlRedaction.scrub(input2)
        assertNoSecrets(out2)
        assertEquals("bad link [link] here", out2)
    }

    @Test
    fun scrub_other_schemes() {
        val input1 = "rtsp://s3cr3tU:p4ssW@cam.example:554/stream?token=t0k3nX"
        val out1 = UrlRedaction.scrub(input1)
        assertNoSecrets(out1)
        assertEquals("rtsp://cam.example", out1)

        val input2 = "udp://@239.0.0.1:1234"
        val out2 = UrlRedaction.scrub(input2)
        assertNoSecrets(out2)
        assertEquals("udp://239.0.0.1", out2)
    }

    @Test
    fun scrub_unknown_host_uses_ellipsis() {
        val input = "see https://%zz/s3cr3tU"
        val out = UrlRedaction.scrub(input)
        assertNoSecrets(out)
        assertEquals("see https://…", out)
    }

    @Test
    fun scrub_keeps_status_details() {
        val s1 = UrlRedaction.scrub("UPnP error 716 for http://tv.local:1400/x?t=t0k3nX")
        assertNoSecrets(s1)
        assertTrue("Expected 'UPnP error 716' in '$s1'", s1.contains("UPnP error 716"))

        val s2 = UrlRedaction.scrub("upnpCode=402 http://h.example/a/s3cr3tU")
        assertNoSecrets(s2)
        assertTrue("Expected 'upnpCode=402' in '$s2'", s2.contains("upnpCode=402"))

        val s3 = UrlRedaction.scrub("HTTP 451 from https://h.example/p4ssW")
        assertNoSecrets(s3)
        assertTrue("Expected 'HTTP 451' in '$s3'", s3.contains("HTTP 451"))

        val s4 = UrlRedaction.scrub("timed out before any video arrived")
        assertNoSecrets(s4)
        assertEquals("timed out before any video arrived", s4)
    }

    @Test
    fun scrub_null_and_plain_text() {
        val outNull = UrlRedaction.scrub(null)
        assertNoSecrets(outNull)
        assertEquals("", outNull)

        val outPlain = UrlRedaction.scrub("no links here")
        assertNoSecrets(outPlain)
        assertEquals("no links here", outPlain)
    }

    @Test
    fun safeTitle_reduces_url_titles_only() {
        val t1 = UrlRedaction.safeTitle("News HD")
        assertNoSecrets(t1)
        assertEquals("News HD", t1)

        val t2 = UrlRedaction.safeTitle("http://iptv.example/live/s3cr3tU/p4ssW/1.ts")
        assertNoSecrets(t2)
        assertEquals("iptv.example", t2) // a link title shows its host only (safeTitle rev c1)

        val t3 = UrlRedaction.safeTitle("https%3A%2F%2Fa.example%2Ft0k3nX")
        assertNoSecrets(t3)
        assertEquals("[link]", t3)

        val t4 = UrlRedaction.safeTitle("://")
        assertNoSecrets(t4)
        assertTrue("safeTitle(\"://\") must not be empty", t4.isNotEmpty())
        assertTrue(
            "safeTitle(\"://\") must be UNKNOWN or without secrets (got '$t4')",
            t4 == UrlRedaction.UNKNOWN || t4 == "://",
        )
    }
    @Test
    fun safeTitle_rawLinkTitlesWithSpacesNeverLeak() {
        // Titles saved by the old displayHost fallback: the raw link, which java.net.URI rejected.
        for (title in listOf(
            "https://s3cr3tU:p4 ssW@iptv.example/live/x.m3u",
            "http://iptv.example/live/s3cr3tU/p4ssW word/1.ts",
            "  HTTPS://iptv.example/get.php?username=s3cr3tU&password=p4ssW&x={t0k3nX}",
        )) {
            val out = UrlRedaction.safeTitle(title)
            assertEquals("iptv.example", out)
            assertNoSecrets(out)
            assertFalse(out, out.contains("ssW") || out.contains("word") || out.contains("@"))
        }
        assertEquals(UrlRedaction.UNKNOWN, UrlRedaction.safeTitle("https://s3cr3tU:p4ssW@"))
        assertEquals(UrlRedaction.UNKNOWN, UrlRedaction.safeTitle("rtsp://s3cr3tU:p4ssW@cam.example/x"))
        val mixed = UrlRedaction.safeTitle("News from https://a.example/live/s3cr3tU/p4ssW/1.ts")
        assertEquals("News from https://a.example", mixed)
    }

    @Test
    fun scrub_doubleEncodedUrls() {
        val out = UrlRedaction.scrub("x https%253A%252F%252Fs3cr3tU%253Ap4ssW%2540a.example y")
        assertEquals("x [link] y", out)
        assertNoSecrets(out)
        assertEquals("[link]", UrlRedaction.safeTitle("HTTP%25253A%25252F%25252Fa.example%25252Ft0k3nX"))
    }
    @Test
    fun reviewBypasses_areClosed() {
        // Unparseable excerpt with raw spaces (the core keeps 64 raw characters of such URLs).
        assertEquals("malformed http://… refused", UrlRedaction.scrub("malformed http://h st/live/s3cr3tU/p4ssW refused"))
        // Scheme glued to a word character, backslashes, scheme-relative userinfo, half-encoded.
        for (t in listOf(
            "_http://s3cr3tU:p4ssW@h.example/x",
            "1https://s3cr3tU:p4ssW@h.example/x",
            "http:\\\\s3cr3tU:p4ssW@h.example\\live\\t0k3nX",
            "see //s3cr3tU:p4ssW@h.example/live/x",
            "http%3A//s3cr3tU:p4ssW@h.example/x",
            "rtsp://s3cr3tU:p4ssW%40cam.example/x",
        )) {
            val out = UrlRedaction.scrub(t)
            assertNoSecrets(out)
            assertFalse(out, out.contains("@") || out.contains("live"))
        }
        // Encoded '@' in userinfo must not turn the user name into the "host".
        assertNull(UrlRedaction.host("http://s3cr3tU:p4ssW%40h.example/x"))
        assertEquals(UrlRedaction.UNKNOWN, UrlRedaction.playlistLabel("https://s3cr3tU:p4ssW%40h.example/x"))
        assertEquals("h.example", UrlRedaction.host("http://h.example:8080/x"))
        // Status words after a URL survive.
        assertEquals("SOAP fault at http://tv.example upnpCode=718", UrlRedaction.scrub("SOAP fault at http://tv.example/ctl upnpCode=718"))
    }

    @Test
    fun safeTitle_handlesBackslashAndBareSchemeLinks_andKeepsOrdinaryTitles() {
        assertEquals("News: Sports", UrlRedaction.safeTitle("News: Sports"))
        assertEquals("Movies // Kids", UrlRedaction.safeTitle("Movies // Kids"))
        for (t in listOf("http:\\\\s3cr3tU:p4ssW@h.example\\live\\t0k3nX", "http:s3cr3tU:p4ssW@h.example/live/x")) {
            val out = UrlRedaction.safeTitle(t)
            assertEquals("h.example", out)
            assertNoSecrets(out)
        }
    }

    @Test(timeout = 5_000)
    fun scrub_isBoundedOnHostileInput() {
        val hostile = "a.".repeat(200_000) + " http://h.example/" + "a/".repeat(50_000)
        val out = UrlRedaction.scrub(hostile)
        assertTrue(out.length <= 4096 + 32)
        val many = UrlRedaction.scrub(("http://x.example/s3cr3tU " ).repeat(500))
        assertNoSecrets(many)
    }
}

/**
 * Source-level guards (WP-4a closure follow-up): no user-visible text or log line in the playlist
 * and cast paths may carry a raw URL, a raw core error message, or a logged throwable.
 */
class PlaylistPrivacySourceTest {
    private fun readSrc(relPath: String): String {
        val candidates = listOf(
            java.io.File("src/main/$relPath"),
            java.io.File("android/app/src/main/$relPath"),
        )
        return (candidates.firstOrNull { it.exists() } ?: java.io.File("src/main/$relPath")).readText()
    }

    private val main get() = readSrc("java/com/zinccast/app/MainActivity.kt")
    private val live get() = readSrc("java/com/zinccast/app/ui/screens/LiveScreen.kt")
    private val repo get() = readSrc("java/com/zinccast/app/core/PlaylistRepository.kt")

    @Test fun noRawHostFallbackInPlaylistOrCastPaths() {
        // Zui.displayHost returns the COMPLETE input when java.net.URI rejects it.
        assertFalse("MainActivity must not use Zui.displayHost", main.contains("Zui.displayHost("))
        assertFalse("LiveScreen must not use Zui.displayHost", live.contains("Zui.displayHost("))
        assertTrue(main.contains("live.showAdding(UrlRedaction.playlistLabel(url))"))
        assertTrue(main.contains("?: UrlRedaction.playlistLabel(url).take(60)"))
        assertTrue(live.contains("UrlRedaction.playlistLabel(rec.url)"))
    }

    @Test fun coreErrorMessagesAreAlwaysScrubbed() {
        // Every e.message / e.error.message in MainActivity sits inside UrlRedaction.scrub(...).
        for (m in Regex("""\be(?:\.error)?\.message\b""").findAll(main)) {
            val before = main.substring((m.range.first - 20).coerceAtLeast(0), m.range.first)
            assertTrue("unscrubbed '${m.value}' near: $before${m.value}", before.endsWith("UrlRedaction.scrub("))
        }
        assertFalse(Regex("""ErrorText\.describe\([^\n]*,\s*e(?:\.error)?\.message\)""").containsMatchIn(main))
    }

    @Test fun throwablesAreLoggedByClassNameOnly() {
        assertFalse(main.contains("Log.e(TAG, \"Add URL failed\", t)"))
        assertFalse(main.contains("Log.e(TAG, \"File import failed\", t)"))
        assertTrue(main.contains("Log.e(TAG, \"Add URL failed: \${t.javaClass.simpleName}\")"))
        assertTrue(main.contains("Log.e(TAG, \"File import failed: \${t.javaClass.simpleName}\")"))
        // No log line in MainActivity interpolates a raw url variable.
        assertFalse(Regex("""Log\.[diwev]\([^\n]*\$\{?url\b""").containsMatchIn(main))
    }

    @Test fun savedTitlesAreShownThroughSafeTitle() {
        assertTrue(live.contains("title = UrlRedaction.safeTitle(row.record.title)"))
        assertTrue(live.contains("\${UrlRedaction.safeTitle(row.record.title)}, \$meta."))
        assertTrue(live.contains("title = UrlRedaction.safeTitle(rec.title)"))
    }

    @Test fun playlistTextsStateTheRealLimits() {
        assertFalse(repo.contains("8 MB"))
        assertFalse(repo.contains("without redirects"))
        assertTrue(repo.contains("16 MiB") && repo.contains("8 MiB") && repo.contains("5 redirects"))
    }

    @Test fun scrubbedCoreErrorsStaySafeInUserText() {
        // What the user would see for a cast failure carrying a core error about a credentialed stream.
        val detail = "unsupported media at http://iptv.example:8080/live/s3cr3tU/p4ssW/101.ts?token=t0k3nX"
        val shown = com.zinccast.app.core.ErrorText.describe(
            "unsupported_media", com.zinccast.app.core.ErrorText.Action.CAST, "Living Room", UrlRedaction.scrub(detail),
        )
        for (s in listOf("s3cr3tU", "p4ssW", "t0k3nX", "/live/", "101.ts")) assertFalse(shown, shown.contains(s))
        assertTrue(shown, shown.contains("iptv.example"))
        // The status detail ErrorText relies on survives scrubbing.
        val forbidden = UrlRedaction.scrub("download from https://h.example/get.php?username=s3cr3tU answered HTTP 403")
        assertTrue(forbidden, Regex("HTTP (401|403|451)\\b").containsMatchIn(forbidden))
        assertFalse(forbidden, forbidden.contains("s3cr3tU"))
    }

    private fun allMainSources(): List<java.io.File> {
        val root = listOf(java.io.File("src/main/java"), java.io.File("android/app/src/main/java")).first { it.exists() }
        return root.walkTopDown().filter { it.isFile && it.name.endsWith(".kt") }.toList()
    }

    @Test fun displayHostFallbackOnlyInBrowserCode() {
        // displayHost returns the complete input when java.net.URI rejects it: allowed only where the
        // user's own browsing address is shown (Browser screen, Browser sheets, the Browser page menu).
        // Bare calls count too (Zui.sourceLabel once called displayHost(url) directly).
        val call = Regex("""(?<![A-Za-z0-9_.])(?:Zui\.)?displayHost\(""")
        for (f in allMainSources()) {
            val text = f.readText().replace("fun displayHost(", "fun DEFINITION(")
            val n = call.findAll(text).count()
            when (f.name) {
                "BrowserScreen.kt", "BrowserSheets.kt" -> Unit
                "ActionSheets.kt" -> {
                    assertEquals("ActionSheets: only PageMenuSheet may use displayHost", 1, n)
                    val line = f.readLines().first { it.contains("Zui.displayHost(") }
                    assertTrue(line, line.contains("\"Page\""))
                }
                else -> assertEquals("${f.name} must not call displayHost", 0, n)
            }
        }
    }

    @Test fun castHistoryAndMediaTitlesNeverShowTheUrl() {
        // Kodi-style stream entry from a playlist: java.net.URI rejects the '|'.
        val kodi = "http://s3cr3tU:p4ssW@iptv.example/live/x.ts?token=t0k3nX|User-Agent=VLC"
        val label = com.zinccast.app.ui.kit.Zui.sourceLabel(kodi)
        assertEquals("iptv.example", label)
        val title = com.zinccast.app.core.Input.mediaTitle(kodi)
        assertEquals("iptv.example", title)
        for (out in listOf(label, title, com.zinccast.app.core.Input.mediaTitle("http://exa mple/s3cr3tU"))) {
            for (s in listOf("s3cr3tU", "p4ssW", "t0k3nX", "User-Agent", "live")) assertFalse(out, out.contains(s))
        }
        assertEquals("On this phone", com.zinccast.app.ui.kit.Zui.sourceLabel("content://media/external/video/1"))
        assertEquals("Big Buck Bunny", com.zinccast.app.core.Input.mediaTitle("https://h.example/v/Big_Buck_Bunny.mp4"))
    }

    @Test fun sinkFilesNeverShowOrLogRawMessagesOrThrowables() {
        val sinks = listOf(
            "java/com/zinccast/app/MainActivity.kt",
            "java/com/zinccast/app/ui/screens/LiveScreen.kt",
            "java/com/zinccast/app/ui/sheets/ActionSheets.kt",
            "java/com/zinccast/app/ui/sheets/RemoteSheet.kt",
            "java/com/zinccast/app/ui/sheets/DeviceSheet.kt",
            "java/com/zinccast/app/cast/ChromecastManager.kt",
            "java/com/zinccast/app/cast/ChromecastMedia.kt",
        )
        for (path in sinks) {
            val src = readSrc(path)
            // Any `x.message` / `x.localizedMessage` / `x.error.message` must sit inside UrlRedaction.scrub(...).
            for (m in Regex("""[A-Za-z_][A-Za-z0-9_]*(?:\.error)?\.(?:message|localizedMessage)\b""").findAll(src)) {
                val before = src.substring((m.range.first - 20).coerceAtLeast(0), m.range.first)
                assertTrue("$path: unscrubbed '${m.value}'", before.endsWith("UrlRedaction.scrub("))
            }
            // No Log call passes a throwable (its message and stack trace) as an argument.
            assertFalse("$path logs a throwable", Regex("""Log\.[diwev]\([^\n]*,\s*[a-z][A-Za-z0-9_]*\)\s*$""", RegexOption.MULTILINE).containsMatchIn(src))
            // No log line interpolates a URL-carrying value directly.
            assertFalse("$path logs a raw url", Regex("""Log\.[diwev]\([^\n]*\$\{?(?:url|u|uri)\b""").containsMatchIn(src))
            assertFalse("$path logs a raw url", Regex("""Log\.[diwev]\([^\n]*\$\{[^}]*\.url\b""").containsMatchIn(src))
            assertFalse("$path interpolates an exception", Regex("""\$\{?(?:e|t|err|it)\}?(?:\.toString\(\))?["\s]""").containsMatchIn(src.lines().filter { it.contains("Log.") }.joinToString("\n")))
        }
    }
}

