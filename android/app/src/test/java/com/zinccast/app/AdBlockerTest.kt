package com.zinccast.app

import com.zinccast.app.core.AdBlocker
import com.zinccast.app.core.AdChoices
import com.zinccast.app.core.AdRules
import com.zinccast.core.FilterListDownload
import com.zinccast.core.PlaylistValidators
import com.zinccast.core.WebRequestKind
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.job
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException

/** Ad blocking as the Browser uses it: the real engine (host build), made-up lists, no network. */
class AdBlockerTest {
    @get:Rule val folder = TemporaryFolder()

    private class Choices(override var blockAds: Boolean = true, override var sitesWithAds: Set<String> = emptySet()) : AdChoices

    private val choices = Choices()
    private val asked = ArrayList<Pair<String, String?>>()
    private var time = 1_000_000_000_000L
    private var online = true
    private var ads: () -> FilterListDownload = { list("||ads.example^\n/video-ad/\n||pop.example^\$popup\n##.ad-box\n", "a1") }
    private var privacy: () -> FilterListDownload = { list("||track.example^\n", "p1") }
    private val scope = CoroutineScope(Job() + Dispatchers.Unconfined)
    private val dir get() = File(folder.root, "adblock")

    private fun list(text: String?, etag: String) = FilterListDownload(text, PlaylistValidators(etag, null))

    private fun blocker() = AdBlocker(dir, choices, scope, Dispatchers.Unconfined, ready = {},
        download = { url, v -> asked += url to v?.etag; if ("privacy" in url) privacy() else ads() },
        isOnline = { online }, now = { time }, log = {}, leavesAlone = { u -> leftAlone.any { it in u } })
    private var leftAlone = emptyList<String>()

    private fun AdBlocker.settle(retry: Boolean = false) = apply {
        ensure(retry)
        runBlocking { scope.coroutineContext.job.children.toList().joinAll() }
    }

    private val page = "https://www.video.example/watch"
    private fun AdBlocker.refuses(url: String, vararg headers: Pair<String, String>, from: String? = page) =
        AdRules.refuses(this, url, mapOf(*headers), from)

    @Test fun blocksAdsAndTrackersOnceTheListsAreHere() {
        val b = blocker()
        assertFalse("nothing waits for the lists", b.refuses("https://ads.example/a.js"))
        b.settle()
        assertTrue(b.refuses("https://ads.example/a.js"))
        assertTrue(b.refuses("https://cdn.track.example/p.gif"))
        assertFalse(b.refuses("https://www.video.example/player.js"))
        assertEquals(time, b.status.value.checkedAt)
        assertEquals(listOf("https://easylist.to/easylist/easylist.txt", "https://easylist.to/easylist/easyprivacy.txt"), asked.map { it.first })
    }

    @Test fun theSwitchAndTheSiteChoiceCountAtOnce() {
        val b = blocker().settle()
        choices.blockAds = false
        assertFalse(b.refuses("https://ads.example/a.js"))
        assertNull(b.pageRules(page, page))
        choices.blockAds = true
        choices.sitesWithAds = setOf(AdRules.siteOf(page)!!)
        assertFalse(b.refuses("https://ads.example/a.js"))
        assertFalse(b.blocks("https://pop.example/", page, WebRequestKind.POPUP))
        assertTrue("other sites", b.refuses("https://ads.example/a.js", from = "https://news.example/"))
    }

    /** The store version and the big video services: not on their pages, not in their players on other pages, not for them. */
    @Test fun sitesLeftAloneAreNotTouched() {
        val b = blocker().settle()
        leftAlone = listOf("tube.example")
        val tube = "https://www.tube.example/watch"
        assertFalse(b.refuses("https://ads.example/a.js", from = tube))
        assertFalse("its player in another page", b.refuses("https://ads.example/a.js", "Referer" to "https://www.tube.example/"))
        assertFalse(b.refuses("https://cdn.tube.example/video-ad/a.js"))
        assertNull(b.pageRules(tube, page))
        assertNull(b.pageRules(tube, tube))
        assertTrue("other sites", b.refuses("https://ads.example/a.js", "Referer" to page))
    }

    @Test fun whileSwitchedOffNothingIsDownloaded() {
        choices.blockAds = false
        assertFalse(blocker().settle(retry = true).isReady)
        assertTrue(asked.isEmpty())
    }

    /** The owner's condition: blocking never hides a real video from the app. */
    @Test fun aVideoIsNeverRefusedWhateverTheListsSay() {
        val b = blocker().settle()
        for (u in listOf("https://ads.example/film.mp4", "https://cdn.example/video-ad/master.m3u8", "https://ads.example/seg_1.ts", "https://ads.example/a.mpd?x=1"))
            assertFalse(u, b.refuses(u))
        assertFalse(b.refuses("https://ads.example/stream", "Range" to "bytes=0-"))
        assertFalse(b.refuses("https://ads.example/stream", "accept" to "application/vnd.apple.mpegurl"))
        assertTrue("same address, but a script", b.refuses("https://ads.example/stream"))
    }

    @Test fun videosOfKnownAdServersGo() {
        ads = { list("||doubleclick.net^\n", "a") }
        assertTrue(blocker().settle().refuses("https://ad.doubleclick.net/preroll.mp4"))
    }

    @Test fun windowsOpenedForAdsAreKnown() {
        val b = blocker().settle()
        assertTrue(b.blocks("https://pop.example/x", page, WebRequestKind.POPUP))
        assertFalse(b.blocks("https://shop.example/x", page, WebRequestKind.POPUP))
    }

    @Test fun hidesWhatTheListsNameAndNothingElse() {
        val b = blocker().settle()
        assertEquals(listOf(".ad-box"), b.hideFor(listOf("ad-box", "story"), listOf("main"), emptyList(), page))
        assertTrue(b.pageRules(page, page)!!.lookUp)
    }

    @Test fun theNextStartUsesTheSavedCopy() {
        blocker().settle()
        asked.clear()
        time += AdBlocker.REFRESH_MS - 1
        val again = blocker().settle()
        assertTrue(again.refuses("https://ads.example/a.js"))
        assertTrue(asked.isEmpty())
    }

    @Test fun oldListsAreAskedForAgainAndKeptWhenCurrent() {
        blocker().settle()
        asked.clear()
        time += AdBlocker.REFRESH_MS
        ads = { list(null, "a1") }
        privacy = { list("||new.example^\n", "p2") }
        val b = blocker().settle()
        assertEquals(listOf("a1", "p1"), asked.map { it.second })
        assertTrue("kept", b.refuses("https://ads.example/a.js"))
        assertTrue("new", b.refuses("https://new.example/a.js"))
        assertFalse("gone", b.refuses("https://track.example/a.js"))
        assertEquals(time, b.status.value.checkedAt)
    }

    @Test fun aDamagedSavedCopyIsBuiltAgain() {
        blocker().settle()
        asked.clear()
        File(dir, "filter.bin").writeText("damaged")
        assertTrue(blocker().settle().refuses("https://ads.example/a.js"))
        assertTrue(asked.isEmpty())
    }

    @Test fun oneFailedListLeavesTheOtherWorking() {
        privacy = { throw IOException("503") }
        val b = blocker().settle()
        assertTrue(b.refuses("https://ads.example/a.js"))
        assertTrue(b.status.value.failed)
        // Not again with every page, but as soon as the person asks.
        asked.clear(); b.settle(); assertTrue(asked.isEmpty())
        privacy = { list("||track.example^\n", "p1") }
        b.settle(retry = true)
        assertTrue(b.refuses("https://track.example/a.js"))
        assertFalse(b.status.value.failed)
    }

    @Test fun offlineIsNotAFailedTry() {
        online = false
        val b = blocker().settle()
        assertTrue(asked.isEmpty())
        online = true
        assertTrue(b.settle().refuses("https://ads.example/a.js"))
    }

    @Test fun knowsWhatIsAskedFor() {
        fun kind(url: String, accept: String? = "*/*") = AdRules.kindOf(url, if (accept == null) emptyMap() else mapOf("Accept" to accept))
        assertEquals(WebRequestKind.FRAME, kind("https://a.example/embed", "text/html,application/xhtml+xml"))
        assertEquals(WebRequestKind.IMAGE, kind("https://a.example/x", "image/avif,image/webp,*/*;q=0.8"))
        assertEquals(WebRequestKind.STYLESHEET, kind("https://a.example/x", "text/css,*/*;q=0.1"))
        assertEquals(WebRequestKind.SCRIPT, kind("https://a.example/x.js?v=1"))
        assertEquals(WebRequestKind.FONT, kind("https://a.example/f.woff2"))
        assertEquals(WebRequestKind.UNKNOWN, kind("https://a.example/api/v1", null))
        assertEquals(WebRequestKind.MEDIA, kind("https://a.example/x.mp4"))
    }

    @Test fun onlyWebRequestsAreJudged() {
        val b = blocker().settle()
        assertFalse(b.refuses("blob:https://ads.example/1"))
        assertFalse(b.refuses("data:text/javascript,1"))
        assertFalse(b.refuses("https://ads.example/a.js", from = null))
    }
}
