package com.zinccast.app

import com.zinccast.app.core.CastReadiness
import com.zinccast.app.core.FrameElement
import com.zinccast.app.core.FrameReport
import com.zinccast.app.core.MediaElement
import com.zinccast.app.core.MediaLink
import com.zinccast.app.core.NetworkHit
import com.zinccast.app.core.PageMeta
import com.zinccast.app.core.Readiness
import com.zinccast.app.core.RestrictedSites
import com.zinccast.app.core.ServerOption
import com.zinccast.app.core.SourceRole
import com.zinccast.app.core.VideoDetection
import com.zinccast.core.CastVerdict
import com.zinccast.core.MediaCheck
import com.zinccast.core.SourceKind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Regression: https://luciferdonghua.in/oriental-martial-academy-episode-19-lucifer-donghua/
 * The fixtures mirror what that page contains (inspected 2026-11-19): a default Dailymotion
 * player injected into #pembed, a server switcher (Dailymotion / Rumble / VidHide / OK.ru,
 * each at /v/N/), a 728x115 opacity:0 iframe pointing at an unrelated article, a 300x250
 * t.co ad overlay, native-ad MP4s from runative-syndicate.com, and the site's own Download
 * link to an archive.org MP4 of the episode.
 */
class VideoDetectionTest {

    private val page = "https://luciferdonghua.in/oriental-martial-academy-episode-19-lucifer-donghua/"
    private val dmFrame = "https://geo.dailymotion.com/player/xdcdz.html?video=k43J4l6xtVpZWIMRWhE"
    private val dmManifest = "https://cdndirector.dailymotion.com/cdn/manifest/video/xbxxj0m.m3u8?sec=abc"
    private val archive = "https://ia903204.us.archive.org/16/items/oma-ep-19-engusb-multi-cc-4-k/OMA%20EP%2019%20ENGUSB%20%2B%20MULTI%20CC%20%5B4K%5D.mp4"
    private val adMp4 = "https://xvacdn77.runative-syndicate.com/library/140x250.mp4"
    private val adTpl = "https://xvacdn77.runative-syndicate.com/library/TPL.mp4"
    private val hiddenArticle = "https://luciferdonghua.in/ethereum-vs-bitcoin-which-cryptocurrency-is-the-better-investment-in-2025.html"
    private val title = "Oriental Martial Academy Episode 19 English Sub"

    private val servers = listOf(
        "[4K] Indo + Eng [Dailymotion Little Ads - Server]", "[4K] Eng [RUMBEL- Server]",
        "[4K] Eng [VID HIDE Server with ads]", "[4K] Eng [OK.RU- Server]",
    )

    private fun mainReport(url: String, playerFrame: FrameElement, selected: Int? = null) = FrameReport(
        frameUrl = url, isMainFrame = true,
        media = listOf(
            // Native ads: a small video and a hidden one.
            MediaElement(adMp4, width = 140, height = 250, visible = true, playing = true),
            MediaElement(adTpl, width = 0, height = 0, visible = false),
        ),
        frames = listOf(
            FrameElement(hiddenArticle, 728, 115, visible = false),           // opacity:0 overlay
            FrameElement("https://t.co/wzLCXLZ3Mc", 300, 250, visible = true), // ad box
            playerFrame,
        ),
        links = listOf(MediaLink(archive, "Download")),
        page = PageMeta(title = "$title - Lucifer Donghua.in - Chinese/Donghua Anime Stream", heading = title,
            videoName = "OMA EP 19 ENGUSB + MULTI CC [4K]",
            servers = servers.mapIndexed { i, s -> ServerOption(s, selected == i) }),
    )

    private val dmPlayer = FrameElement(dmFrame, 360, 203, visible = true, allowFullscreen = true)

    @Test fun recognisesThePageAndEpisode() {
        val d = VideoDetection.detect(listOf(mainReport(page, dmPlayer)), emptyList())
        assertEquals(title, d.pageTitle)
        // The default page has no server chosen; the switcher's placeholder is not a server.
        assertNull(d.selectedServer)
        val withPlaceholder = mainReport(page, dmPlayer).let { r ->
            r.copy(page = r.page!!.copy(servers = listOf(ServerOption("Select Video Server", true)) + r.page!!.servers))
        }
        assertNull(VideoDetection.detect(listOf(withPlaceholder), emptyList()).selectedServer)
    }

    @Test fun picksTheVisibleDailymotionPlayerNotTheAdsOrHiddenFrames() {
        val hits = listOf(
            NetworkHit(adMp4, "https://luciferdonghua.in", mainFrame = false, seq = 1),
            NetworkHit(adTpl, "https://luciferdonghua.in", mainFrame = false, seq = 2),
            NetworkHit(dmManifest, "https://geo.dailymotion.com", mainFrame = false, seq = 3),
            NetworkHit(adTpl.replace("TPL", "TPL2"), "https://luciferdonghua.in", mainFrame = false, seq = 4),
        )
        val d = VideoDetection.detect(listOf(mainReport(page, dmPlayer)), hits)
        val p = assertNotNull(d.player).let { d.player!! }
        assertEquals("Dailymotion", p.provider)
        assertEquals(dmManifest, d.active?.url)
        assertEquals("HLS", d.active?.kind)
        // No ad anywhere in what is offered.
        val offered = listOfNotNull(d.active) + d.others
        assertFalse(offered.any { it.url.contains("runative") || it.url.contains("ethereum") })
        // Ads, the opacity:0 article frame and the 300x250 overlay were counted as left out.
        assertTrue("ignored=${d.ignored}", d.ignored >= 5)
    }

    @Test fun playerFoundBeforeItsStreamIsKnownOffersNoAd() {
        // The page loaded but the Dailymotion video hasn't started: only ads have streams so far.
        val hits = listOf(NetworkHit(adMp4, "https://luciferdonghua.in", false, 1))
        val d = VideoDetection.detect(listOf(mainReport(page, dmPlayer)), hits)
        assertEquals("Dailymotion", d.player?.provider)
        assertNull("the ad must not stand in for the player's stream", d.active)
        assertNull(d.noticeKey?.takeIf { d.active != null })
    }

    @Test fun theSitesOwnDownloadLinkIsASeparateLabelledSource() {
        val d = VideoDetection.detect(listOf(mainReport(page, dmPlayer)), emptyList())
        val link = d.others.single()
        assertEquals(archive, link.url)
        assertEquals(SourceRole.LINK, link.role)
        assertEquals("Internet Archive", link.provider)
        assertEquals("MP4", link.kind)
    }

    @Test fun rumbleServerSelectsRumblesOwnFileAndNamesTheServer() {
        val url = page + "v/2/"
        val rumbleFrame = "https://rumble.com/embed/v7gdruu/?pub=4pc9ma"
        val rumbleFile = "https://1a-1791.com/video/fwe2/3c/s8/2/a/b/c/d/abcd.caa.mp4?b=1&u=ummtf"
        val reports = listOf(
            mainReport(url, FrameElement(rumbleFrame, 360, 203, visible = true, allowFullscreen = true), selected = 1),
            FrameReport(rumbleFrame, false, media = listOf(MediaElement(rumbleFile, width = 360, height = 203, visible = true, playing = true))),
        )
        val d = VideoDetection.detect(reports, listOf(NetworkHit(rumbleFile, "https://rumble.com", false, 9)))
        assertEquals("Rumble", d.player?.provider)
        assertEquals(rumbleFile, d.active?.url)
        assertEquals(servers[1], d.selectedServer)
    }

    @Test fun switchingProvidersNeverKeepsThePreviousSource() {
        // In-page switch: the Dailymotion iframe was replaced by OK.ru, but Dailymotion's
        // manifest request is still in the network log.
        val okFrame = "https://ok.ru/videoembed/17533300771330?nochat=1"
        val okHls = "https://vd409.okcdn.ru/video.m3u8?expires=1&srcIp=1&id=17533300771330"
        val hits = listOf(
            NetworkHit(dmManifest, "https://geo.dailymotion.com", false, 1),
            NetworkHit(okHls, "https://ok.ru", false, 2),
        )
        val d = VideoDetection.detect(listOf(mainReport(page, FrameElement(okFrame, 360, 203, true, true))), hits)
        assertEquals("OK.ru", d.player?.provider)
        assertEquals(okHls, d.active?.url)
        assertFalse(d.others.any { it.url == dmManifest })
    }

    @Test fun nestedPlayerFramesAreFollowed() {
        // VidHide-style: the visible iframe hosts another frame that actually plays.
        val outer = "https://yurn.online/embed/l6ooywicajvh"
        val inner = "https://cdn-player.example/e/abc"
        val stream = "https://edge.example/hls/abc/master.m3u8"
        val reports = listOf(
            mainReport(page + "v/3/", FrameElement(outer, 360, 203, true, true), selected = 2),
            FrameReport(outer, false, frames = listOf(FrameElement(inner, 360, 203, true, true))),
            FrameReport(inner, false, media = listOf(MediaElement(null, width = 360, height = 203, visible = true, playing = true))),
        )
        val d = VideoDetection.detect(reports, listOf(NetworkHit(stream, "https://cdn-player.example", false, 4)))
        assertEquals("yurn.online", d.player?.host)
        assertEquals(stream, d.active?.url)
    }

    @Test fun neverPicksTheFirstElementJustBecauseItIsFirst() {
        // Two visible players: a small teaser first, the real (fullscreen-capable) player second.
        val teaser = FrameElement("https://player.vimeo.com/video/1", 320, 180, true, false)
        val main = FrameElement("https://rumble.com/embed/x/", 640, 360, true, true)
        val report = FrameReport(page, true, frames = listOf(teaser, main))
        val d = VideoDetection.detect(listOf(report), emptyList())
        assertEquals("Rumble", d.player?.provider)
    }

    @Test fun webPagesPostersAndSegmentsAreNotStreams() {
        assertFalse(VideoDetection.isStreamUrl(page))
        assertFalse(VideoDetection.isStreamUrl("https://s2.dmcdn.net/d/1000002pgLFWw/x1080"))
        assertFalse(VideoDetection.isStreamUrl("https://cdn.example/poster.jpg"))
        assertFalse(VideoDetection.isStreamUrl("https://cdn.example/hls/seg-12.ts"))
        assertFalse(VideoDetection.isStreamUrl("blob:https://rumble.com/1234"))
        assertTrue(VideoDetection.isStreamUrl(archive))
        assertTrue(VideoDetection.isStreamUrl(dmManifest))
        assertTrue(VideoDetection.isStreamUrl("https://cdn.example/dash/manifest.mpd"))
    }

    @Test fun adsAreRecognisedByHostAndPath() {
        assertTrue(VideoDetection.isAdUrl(adMp4))
        assertTrue(VideoDetection.isAdUrl("https://pubads.g.doubleclick.net/gampad/ads?x=1"))
        assertTrue(VideoDetection.isAdUrl("https://cdn.example/vast/preroll.mp4"))
        assertFalse(VideoDetection.isAdUrl(archive))
        assertFalse(VideoDetection.isAdUrl(dmManifest))
        assertFalse(VideoDetection.isAdUrl("https://example.com/videos/load-test.mp4"))
    }

    @Test fun readinessIsHonest() {
        fun check(v: CastVerdict, kind: SourceKind = SourceKind.HLS, status: UShort? = null) =
            Readiness.Known(MediaCheck(v, kind, null, status, null, false, "x"))
        val restricted = check(CastVerdict.RESTRICTED, status = 403u)
        assertFalse(CastReadiness.canCast(restricted))
        assertFalse(CastReadiness.canPlayOnPhone(restricted))
        assertTrue(CastReadiness.status(restricted, "Dailymotion").startsWith("Can't be cast: Dailymotion only lets its own player"))
        // The page's own player keeps working in the Browser, and the user is told so.
        assertTrue(CastReadiness.status(restricted, "Dailymotion", inPage = true).endsWith("keep watching it here in the Browser."))
        val json = Readiness.Known(MediaCheck(CastVerdict.UNSUPPORTED, SourceKind.HLS, null, null, null, false,
            "the link answered with JSON data, not an HLS playlist"))
        assertEquals("Can't be cast: Dailymotion answered with JSON data, not an HLS playlist.",
            CastReadiness.status(json, "Dailymotion"))
        assertFalse(CastReadiness.canCast(Readiness.Checking))
        assertTrue(CastReadiness.canCast(check(CastVerdict.READY, SourceKind.PROGRESSIVE)))
        val dash = check(CastVerdict.UNSUPPORTED, SourceKind.DASH)
        assertFalse(CastReadiness.canCast(dash))
        assertTrue(CastReadiness.canPlayOnPhone(dash))
        assertFalse(CastReadiness.canCast(check(CastVerdict.UNAVAILABLE, status = 404u)))
    }

    @Test fun aChromecastIsJudgedByWhatItPlaysItself() {
        fun known(v: CastVerdict, k: SourceKind, mime: String? = null, detail: String = "") =
            Readiness.Known(MediaCheck(v, k, mime, null, null, false, detail))
        val dash = known(CastVerdict.UNSUPPORTED, SourceKind.DASH)
        assertTrue(CastReadiness.canCast(dash, chromecast = true))
        assertTrue(CastReadiness.status(dash, "Site", chromecast = true).contains("may play it"))
        assertTrue(CastReadiness.status(dash, "Site").startsWith("Only a Chromecast"))
        val av1 = known(CastVerdict.UNSUPPORTED, SourceKind.HLS, detail = "this stream comes only in newer formats (AV1 or VP9), which the TV can't get")
        assertTrue(CastReadiness.canCast(av1, chromecast = true))
        assertFalse(CastReadiness.canCast(av1))
        for (no in listOf("this stream is DRM-protected (encrypted), so it can't be cast", "the link answered with a web page, not an HLS playlist"))
            assertFalse(no, CastReadiness.canCast(known(CastVerdict.UNSUPPORTED, SourceKind.HLS, detail = no), chromecast = true))
        assertFalse(CastReadiness.canCast(known(CastVerdict.RESTRICTED, SourceKind.HLS), chromecast = true))
        val mkv = known(CastVerdict.READY, SourceKind.PROGRESSIVE, "video/x-matroska")
        assertTrue(CastReadiness.canCast(mkv, chromecast = true))
        assertTrue(CastReadiness.status(mkv, "Site", chromecast = true).contains("may not play MKV"))
        assertTrue(CastReadiness.status(mkv, "Site").startsWith("Ready to cast"))
    }

    // ------------------------------------------------------------------ restricted & DRM detection

    @Test fun d1_youtubeEmbedBlocked() {
        val ytFrame = FrameElement("https://www.youtube.com/embed/abc", 640, 360, visible = true, allowFullscreen = true)
        val report = FrameReport("https://example.com/page", isMainFrame = true, frames = listOf(ytFrame))
        val d = VideoDetection.detect(listOf(report), emptyList())
        assertNull(d.player)
        assertEquals(1, d.blocked)
        assertTrue(d.others.isEmpty())
    }

    @Test fun d2_youtubeAndRumbleEmbed() {
        val ytFrame = FrameElement("https://www.youtube.com/embed/abc", 640, 360, visible = true, allowFullscreen = true)
        val rumbleFrame = "https://rumble.com/embed/v123/"
        val rumbleHls = "https://1a-1791.com/video/live.m3u8"
        val rFrame = FrameElement(rumbleFrame, 640, 360, visible = true, allowFullscreen = true)
        val main = FrameReport("https://example.com/page", isMainFrame = true, frames = listOf(ytFrame, rFrame))
        val rReport = FrameReport(rumbleFrame, isMainFrame = false)
        val hits = listOf(NetworkHit(rumbleHls, "https://rumble.com", mainFrame = false, seq = 1))
        val d = VideoDetection.detect(listOf(main, rReport), hits)
        assertNotNull(d.player)
        assertEquals("Rumble", d.player?.provider)
        assertEquals(rumbleHls, d.active?.url)
        assertEquals(1, d.blocked)
        assertFalse(d.others.any { RestrictedSites.isRestricted(it.url) })
    }

    @Test fun d3_googlevideoHitExcluded() {
        val playerFrame = "https://example.com/player"
        val f = FrameElement(playerFrame, 640, 360, visible = true)
        val main = FrameReport("https://example.com/page", isMainFrame = true, frames = listOf(f))
        val fReport = FrameReport(playerFrame, isMainFrame = false)
        val gvHit = NetworkHit("https://rr1---sn.googlevideo.com/videoplayback.mp4", "https://www.youtube.com", mainFrame = false, seq = 1)
        val d = VideoDetection.detect(listOf(main, fReport), listOf(gvHit))
        val allSources = listOfNotNull(d.active?.url) + d.others.map { it.url }
        assertFalse(allSources.any { it.contains("googlevideo") })
        assertEquals(0, d.blocked)
    }

    @Test fun d4_mainFrameMediaElementDrm() {
        val media = MediaElement("https://example.com/video.mp4", width = 640, height = 360, visible = true, drm = true)
        val main = FrameReport("https://example.com/page", isMainFrame = true, media = listOf(media))
        val d = VideoDetection.detect(listOf(main), emptyList())
        assertNull(d.player)
        assertEquals(1, d.blocked)
    }

    @Test fun d5_iframeWithDrmReportExcluded() {
        val iframeUrl = "https://player.example/e/1"
        val f = FrameElement(iframeUrl, 640, 360, visible = true)
        val main = FrameReport("https://example.com/page", isMainFrame = true, frames = listOf(f))
        val subReport = FrameReport(
            frameUrl = iframeUrl,
            isMainFrame = false,
            media = listOf(MediaElement("https://player.example/v.mp4", width = 640, height = 360, visible = true)),
            drm = true,
        )
        val d = VideoDetection.detect(listOf(main, subReport), emptyList())
        assertNull(d.player)
        assertEquals(1, d.blocked)
    }

    @Test fun d5b_wrapperAroundYoutubeEmbed() {
        val wrapUrl = "https://wrap.example/p"
        val ytUrl = "https://www.youtube.com/embed/x"
        val wrapFrame = FrameElement(wrapUrl, 640, 360, visible = true)
        val main = FrameReport("https://example.com/page", isMainFrame = true, frames = listOf(wrapFrame))
        val wrapReport = FrameReport(
            frameUrl = wrapUrl,
            isMainFrame = false,
            frames = listOf(FrameElement(ytUrl, 640, 360, visible = true)),
            media = emptyList(),
        )
        val d = VideoDetection.detect(listOf(main, wrapReport), emptyList())
        assertNull(d.player)
        assertEquals(1, d.blocked)
    }

    @Test fun d6_youtubeEmbedPlusNetworkHitCountsBlockedOnce() {
        val ytFrame = FrameElement("https://www.youtube.com/embed/abc", 640, 360, visible = true, allowFullscreen = true)
        val main = FrameReport("https://example.com/page", isMainFrame = true, frames = listOf(ytFrame))
        val gvHit = NetworkHit("https://manifest.googlevideo.com/x/index.m3u8", "https://www.youtube.com", mainFrame = false, seq = 1)
        val d = VideoDetection.detect(listOf(main), listOf(gvHit))
        assertNull(d.player)
        assertEquals(1, d.blocked)
        assertTrue(d.others.isEmpty())
    }

    @Test fun s2_piratedProvidersReturnBareHostAndYouTubeReturnsYouTube() {
        assertEquals("streamtape.com", VideoDetection.provider("https://streamtape.com/e/x"))
        assertEquals("dood.watch", VideoDetection.provider("https://dood.watch/e/x"))
        assertEquals("mixdrop.co", VideoDetection.provider("https://mixdrop.co/e/x"))
        assertEquals("filemoon.sx", VideoDetection.provider("https://filemoon.sx/e/x"))
        assertEquals("voe.sx", VideoDetection.provider("https://voe.sx/e/x"))
        assertEquals("streamwish.to", VideoDetection.provider("https://streamwish.to/e/x"))
        assertEquals("vidhide.com", VideoDetection.provider("https://vidhide.com/e/x"))
        assertEquals("YouTube", VideoDetection.provider("https://www.youtube.com/watch?v=123"))
        assertEquals("YouTube", VideoDetection.provider("https://youtu.be/123"))
    }
}
