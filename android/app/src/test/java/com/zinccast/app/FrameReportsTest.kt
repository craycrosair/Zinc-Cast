package com.zinccast.app

import androidx.media3.common.ParserException
import com.zinccast.app.core.FrameElement
import com.zinccast.app.core.FrameReport
import com.zinccast.app.core.MediaElement
import com.zinccast.app.core.MediaLink
import com.zinccast.app.core.PageMeta
import com.zinccast.app.core.ServerOption
import com.zinccast.app.player.HlsManifestFix
import com.zinccast.app.ui.screens.FrameReports
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Test

/** Untrusted page/remote input bounds (F-23 browser reports; HLS playlist size). */
class FrameReportsTest {

    private fun report(frameUrl: String, main: Boolean = false) = FrameReport(
        frameUrl = frameUrl,
        isMainFrame = main,
        media = listOf(MediaElement(src = "https://cdn.example.com/v.mp4", width = 640, height = 360, visible = true)),
    )

    @Test fun aFrameReportsOnlyForItsOwnOrigin() {
        assertNotNull(FrameReports.accept(report("https://player.example.com/embed/1"), "https://player.example.com"))
        // Port and scheme are part of the origin.
        assertNull(FrameReports.accept(report("https://player.example.com/embed/1"), "https://player.example.com:8443"))
        assertNull(FrameReports.accept(report("https://player.example.com/embed/1"), "http://player.example.com"))
        // An ad frame claiming to be the site's player frame is dropped.
        assertNull(FrameReports.accept(report("https://player.example.com/embed/1"), "https://ads.example.net"))
        assertNull(FrameReports.accept(report("not a url"), "https://player.example.com"))
    }

    @Test fun opaqueOriginsAreKeptOnlyAsSubframeReports() {
        assertNotNull(FrameReports.accept(report("https://player.example.com/e", main = false), FrameReports.OPAQUE_ORIGIN))
        assertNull(FrameReports.accept(report("https://site.example.com/", main = true), FrameReports.OPAQUE_ORIGIN))
    }

    @Test fun theMainFrameFallbackHasNoOriginToCheck() {
        // evaluateJavascript fallback: the caller checks the tab's own URL instead.
        assertNotNull(FrameReports.accept(report("https://site.example.com/", main = true), null))
    }

    @Test fun boundsEveryListAndString() {
        val longUrl = "https://cdn.example.com/" + "x".repeat(FrameReports.MAX_URL_CHARS)
        val r = FrameReport(
            frameUrl = "https://site.example.com/",
            isMainFrame = true,
            media = List(100) {
                MediaElement(src = longUrl, sources = List(50) { i -> "https://cdn.example.com/$i.mp4" },
                    width = Int.MAX_VALUE, height = -5, visible = true)
            },
            frames = List(100) { FrameElement("https://f.example.com/$it", 10, 10, true) },
            links = List(500) { MediaLink("https://cdn.example.com/$it.mp4", "y".repeat(10_000)) },
            page = PageMeta(title = "t".repeat(10_000), servers = List(100) { ServerOption("s".repeat(999), false) }),
        )
        val b = FrameReports.accept(r, "https://site.example.com")!!
        assertEquals(FrameReports.MAX_MEDIA, b.media.size)
        assertNull(b.media[0].src) // over-long URL dropped, not truncated
        assertEquals(FrameReports.MAX_SOURCES, b.media[0].sources.size)
        assertEquals(FrameReports.MAX_CSS_PX, b.media[0].width)
        assertEquals(0, b.media[0].height)
        assertEquals(FrameReports.MAX_FRAMES, b.frames.size)
        assertEquals(FrameReports.MAX_LINKS, b.links.size)
        assertEquals(FrameReports.MAX_TEXT_CHARS, b.links[0].text.length)
        assertEquals(FrameReports.MAX_TEXT_CHARS, b.page!!.title!!.length)
        assertEquals(FrameReports.MAX_SERVERS, b.page!!.servers.size)
        assertNull(FrameReports.accept(r.copy(frameUrl = longUrl), "https://cdn.example.com"))
    }

    @Test fun anOpaqueReportNeverReplacesOrOutranksAVerifiedOne() {
        val real = report("https://player.example.com/embed/1")
        val fake = real.copy(media = listOf(MediaElement(src = "https://evil.example.net/x.m3u8", width = 640, height = 360, visible = true)))
        val reports = LinkedHashMap<String, FrameReport>()
        reports[FrameReports.key(fake, FrameReports.OPAQUE_ORIGIN)] = fake   // planted first
        reports[FrameReports.key(real, "https://player.example.com")] = real
        assertEquals(2, reports.size)                                       // separate keys
        // A verified frame of the claimed origin reported: the opaque claim is not used at all.
        assertEquals(listOf(real), FrameReports.ordered(reports))
        // Even when the real frame's URL changed (redirect, query) and no longer matches exactly.
        val moved = real.copy(frameUrl = "https://player.example.com/embed/1?autoplay=1")
        reports.remove(FrameReports.key(real, "https://player.example.com"))
        reports[FrameReports.key(moved, "https://player.example.com")] = moved
        assertEquals(listOf(moved), FrameReports.ordered(reports))
        // Before any verified frame of that origin reports, a sandboxed embed is still detectable.
        reports.remove(FrameReports.key(moved, "https://player.example.com"))
        assertEquals(listOf(fake), FrameReports.ordered(reports))
        reports[FrameReports.key(real, "https://player.example.com")] = real
        assertEquals(FrameReports.key(fake, FrameReports.OPAQUE_ORIGIN), FrameReports.evictable(reports.keys))
        assertEquals("main|https://site.example.com/", FrameReports.key(report("https://site.example.com/", main = true), null))
    }

    @Test fun hlsCodecsMarkerSearch() {
        val m = "CODECS=".toByteArray()
        assertEquals(true, HlsManifestFix.containsAscii("#EXT-X-STREAM-INF:CODECS=\"avc1\"".toByteArray(), m))
        assertEquals(false, HlsManifestFix.containsAscii("#EXTM3U\nseg.ts".toByteArray(), m))
        assertEquals(false, HlsManifestFix.containsAscii("CODEC".toByteArray(), m))
        assertEquals(true, HlsManifestFix.containsAscii("CODECS=".toByteArray(), m))
    }

    @Test fun hlsPlaylistsAreReadUpToTheCap() {
        val small = "#EXTM3U\n#EXTINF:4,\nseg.ts\n".toByteArray()
        assertArrayEquals(small, HlsManifestFix.readBounded(small.inputStream(), max = small.size))
        assertThrows(ParserException::class.java) {
            HlsManifestFix.readBounded(ByteArray(small.size + 1).inputStream(), max = small.size)
        }
        assertEquals(8 * 1024 * 1024, HlsManifestFix.MAX_PLAYLIST_BYTES)
    }
}
