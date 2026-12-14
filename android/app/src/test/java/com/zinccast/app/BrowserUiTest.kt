package com.zinccast.app

import com.zinccast.app.core.ActivePlayer
import com.zinccast.app.core.BrowserText
import com.zinccast.app.core.CastControl
import com.zinccast.app.core.ClearOutcome
import com.zinccast.app.core.DetectedSource
import com.zinccast.app.core.Detection
import com.zinccast.app.core.FrameChannels
import com.zinccast.app.core.PopupDecision
import com.zinccast.app.core.SourceRole
import com.zinccast.app.core.addressText
import com.zinccast.app.core.clearDataSteps
import com.zinccast.app.core.clearedMessage
import com.zinccast.app.core.popupDecision
import com.zinccast.app.core.renderGoneText
import com.zinccast.app.model.Visit
import com.zinccast.app.ui.kit.Zui
import com.zinccast.app.ui.sheets.BrowserHistorySheet
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

/** Redesign display logic (docs/UX_AUDIT_AND_REMEDIATION.md): pure, no Android. */
class BrowserUiTest {

    private val hls = DetectedSource("https://cdn.example/v/master.m3u8", "hls", "Rumble", SourceRole.PLAYER)
    private val mp4 = DetectedSource("https://archive.example/f.mp4", "mp4", "Internet Archive", SourceRole.LINK)

    private fun det(player: ActivePlayer? = null, others: List<DetectedSource> = emptyList()) =
        Detection("Page", player, others, ignored = 3, selectedServer = null)

    // ------------------------------------------------------------------ cast control

    @Test fun noDetectionAndNotCastingHidesTheControl() {
        assertEquals(CastControl.Hidden, CastControl.of(det(), casting = false, tv = null))
    }

    @Test fun identifiedStreamShowsCastPillWithSourceCount() {
        val c = CastControl.of(det(ActivePlayer("Rumble", "rumble.com", hls), listOf(mp4)), casting = false, tv = "TV")
        assertEquals(CastControl.Ready("Rumble", 2), c)
        assertTrue(CastControl.describe(c).contains("1 other source"))
    }

    @Test fun playerWithoutStreamIsWaitingNotReady() {
        // A player iframe alone is not a playable source: never show the ember Cast pill for it.
        val c = CastControl.of(det(ActivePlayer("Rumble", "rumble.com", null)), casting = false, tv = null)
        assertEquals(CastControl.Waiting("Rumble"), c)
    }

    @Test fun mediaLinksOnlyAreWaiting() {
        assertEquals(CastControl.Waiting(null), CastControl.of(det(others = listOf(mp4)), casting = false, tv = null))
    }

    @Test fun castingWithNothingNewOpensRemote() {
        assertEquals(CastControl.Casting("Living Room"), CastControl.of(det(), casting = true, tv = "Living Room"))
    }

    @Test fun newStreamWhileCastingStillOffersCast() {
        val c = CastControl.of(det(ActivePlayer("Rumble", "rumble.com", hls)), casting = true, tv = "TV")
        assertTrue(c is CastControl.Ready)
    }

    // ------------------------------------------------------------------ address validation

    @Test fun otherSchemesAreInvalidAddresses() {
        assertNotNull(BrowserText.invalidAddress("ftp://example.com/file"))
        assertNotNull(BrowserText.invalidAddress("javascript://alert(1)"))
    }

    @Test fun incompleteHttpAddressIsInvalid() {
        assertNotNull(BrowserText.invalidAddress("https://"))
    }

    @Test fun searchesAndValidUrlsAreNotFlagged() {
        assertNull(BrowserText.invalidAddress("big buck bunny"))
        assertNull(BrowserText.invalidAddress("example.com"))
        assertNull(BrowserText.invalidAddress("https://example.com/a?b=c"))
        assertNull(BrowserText.invalidAddress(""))
    }

    // ------------------------------------------------------------------ recently visited

    @Test fun recentCollapsesRepeatedTitlesKeepingNewest() {
        val h = listOf(
            Visit("Episode 36", "https://a.example/ep36", 100),
            Visit("Episode 36", "https://redirect.example/x", 300),
            Visit("Episode 19", "https://a.example/ep19", 200),
            Visit("episode 36 ", "https://a.example/ep36?ref=1", 50),
        )
        val r = BrowserText.recent(h)
        assertEquals(listOf("https://redirect.example/x", "https://a.example/ep19"), r.map { it.url })
    }

    @Test fun recentIsCapped() {
        val h = (1..20).map { Visit("Page $it", "https://e.example/$it", it.toLong()) }
        assertEquals(8, BrowserText.recent(h).size)
        assertEquals("Page 20", BrowserText.recent(h).first().title)
    }

    @Test fun displayHostDropsWwwAndPath() {
        assertEquals("luciferdonghua.in", BrowserText.displayHost("https://www.luciferdonghua.in/oriental-martial-academy/?x=1"))
    }

    // ------------------------------------------------------------------ labels

    @Test fun formatLabelsAreHuman() {
        assertEquals("MKV", Zui.formatLabel("video/x-matroska"))
        assertEquals("MP4", Zui.formatLabel("video/mp4"))
        assertEquals("WEBM", Zui.formatLabel("video/webm"))
        assertEquals("MOV", Zui.formatLabel("video/quicktime"))
        assertNull(Zui.formatLabel(null))
    }

    @Test fun readableNameBreaksUnderscores() {
        assertEquals("Big Buck Bunny 720 10s 2MB", Zui.readableName("Big_Buck_Bunny_720__10s_2MB"))
    }

    @Test fun relativeTime() {
        val now = 10L * 24 * 3600_000
        assertEquals("just now", Zui.relativeTime(now - 20_000, now))
        assertEquals("12 min ago", Zui.relativeTime(now - 12 * 60_000, now))
        assertEquals("2 h ago", Zui.relativeTime(now - 2 * 3600_000 - 60_000, now))
        assertEquals("yesterday", Zui.relativeTime(now - 30 * 3600_000L, now))
        assertEquals("3 days ago", Zui.relativeTime(now - 3 * 24 * 3600_000L, now))
    }

    // ------------------------------------------------------------------ blocked detection & frame channels

    @Test fun b1_detectionBlockedOnlyHiddenWhenNotCastingCastingWhenCasting() {
        val d = Detection("Page", player = null, others = emptyList(), ignored = 0, selectedServer = null, blocked = 2)
        assertEquals(CastControl.Hidden, CastControl.of(d, casting = false, tv = null))
        assertEquals(CastControl.Casting("Living Room"), CastControl.of(d, casting = true, tv = "Living Room"))
    }

    @Test fun p0_defaultCapacity() {
        assertEquals(64, FrameChannels<Any>().capacity)
    }

    @Test(expected = IllegalArgumentException::class)
    fun p0_zeroCapacityThrows() {
        FrameChannels<Any>(0)
    }

    @Test(expected = IllegalArgumentException::class)
    fun p0_negativeCapacityThrows() {
        FrameChannels<Any>(-1)
    }

    private class AlwaysEqualObj(val id: Int) {
        override fun equals(other: Any?): Boolean = true
        override fun hashCode(): Int = 1
    }

    private class FrameProxy(val url: String)

    @Test fun p1_identityBasedChannels() {
        val fc = FrameChannels<AlwaysEqualObj>(10)
        val o1 = AlwaysEqualObj(1)
        val o2 = AlwaysEqualObj(2)
        fc.seen(o1)
        fc.seen(o2)
        assertEquals(2, fc.size)
        val visited = mutableListOf<AlwaysEqualObj>()
        fc.forEach { visited.add(it) }
        assertEquals(2, visited.size)
        assertSame(o1, visited[0])
        assertSame(o2, visited[1])

        val urlFc = FrameChannels<FrameProxy>(10)
        val p1 = FrameProxy("https://example.com/frame")
        val p2 = FrameProxy("https://example.com/frame")
        urlFc.seen(p1)
        urlFc.seen(p2)
        assertEquals(2, urlFc.size)
        val visitedProxies = mutableListOf<FrameProxy>()
        urlFc.forEach { visitedProxies.add(it) }
        assertSame(p1, visitedProxies[0])
        assertSame(p2, visitedProxies[1])
    }

    @Test fun p2_seenTwiceKeepsSizeOne() {
        val fc = FrameChannels<Any>(10)
        val a = Any()
        fc.seen(a)
        fc.seen(a)
        assertEquals(1, fc.size)
        assertEquals(0, fc.evicted)
    }

    @Test fun p3_lruEvictionReSeenEntryNotEvicted() {
        val fc = FrameChannels<String>(3)
        val a = String(charArrayOf('a'))
        val b = String(charArrayOf('b'))
        val c = String(charArrayOf('c'))
        val d = String(charArrayOf('d'))
        fc.seen(a)
        fc.seen(b)
        fc.seen(c)
        fc.seen(a) // re-seen: moved to newest
        fc.seen(d) // b should be evicted
        assertEquals(3, fc.size)
        assertEquals(1, fc.evicted)
        val visited = mutableListOf<String>()
        fc.forEach { visited.add(it) }
        assertEquals(listOf(c, a, d), visited)
        assertSame(c, visited[0])
        assertSame(a, visited[1])
        assertSame(d, visited[2])
    }

    @Test fun p4_capacityBoundedWithDistinctInserts() {
        val fc = FrameChannels<Any>(64)
        for (i in 1..1000) {
            fc.seen(Any())
        }
        assertEquals(64, fc.size)
        assertEquals(936, fc.evicted)
    }

    @Test fun p5_clearEmptiesChannels() {
        val fc = FrameChannels<Any>(10)
        fc.seen(Any())
        fc.seen(Any())
        assertEquals(2, fc.size)
        fc.clear()
        assertEquals(0, fc.size)
        var count = 0
        fc.forEach { count++ }
        assertEquals(0, count)
    }

    @Test fun p7_broadcastReachesEveryChannelIncludingSameUrl() {
        val fc = FrameChannels<FrameProxy>(10)
        val a = FrameProxy("https://p.example/f")
        val b = FrameProxy("https://p.example/f")
        val c = FrameProxy("https://q.example/g")
        fc.seen(a)
        fc.seen(b)
        fc.seen(c)
        val visited = mutableListOf<FrameProxy>()
        val count = fc.broadcast { visited.add(it) }
        assertEquals(3, count)
        assertEquals(3, visited.size)
        assertSame(a, visited[0])
        assertSame(b, visited[1])
        assertSame(c, visited[2])
    }

    @Test fun p8_staleChannelIsRemovedAndOthersStillReached() {
        val fc = FrameChannels<FrameProxy>(10)
        val a = FrameProxy("https://a.example/f")
        val stale = FrameProxy("https://stale.example/f")
        val c = FrameProxy("https://c.example/f")
        fc.seen(a)
        fc.seen(stale)
        fc.seen(c)
        val visited = mutableListOf<FrameProxy>()
        val delivered = fc.broadcast {
            if (it === stale) throw IllegalStateException("stale frame")
            visited.add(it)
        }
        assertEquals(2, delivered)
        assertEquals(2, visited.size)
        assertSame(a, visited[0])
        assertSame(c, visited[1])
        assertEquals(2, fc.size)
        assertEquals(1, fc.failed)

        val visited2 = mutableListOf<FrameProxy>()
        val delivered2 = fc.broadcast { visited2.add(it) }
        assertEquals(2, delivered2)
        assertEquals(2, visited2.size)
        assertSame(a, visited2[0])
        assertSame(c, visited2[1])
        assertEquals(1, fc.failed)

        val sendResult = fc.send(stale) { throw IllegalStateException("stale frame") }
        assertFalse(sendResult)
        assertEquals(1, fc.failed)
    }

    @Test fun p9_overflowEvictedPlayingFrameIsPausedAtItsNextHeartbeat() {
        val fc = FrameChannels<FrameProxy>(64)
        val playing = FrameProxy("https://player.example/embed")
        fc.seen(playing)
        for (i in 0 until 64) {
            fc.seen(FrameProxy("https://ads.example/$i"))
        }
        assertEquals(1, fc.evicted)
        assertEquals(64, fc.size)

        val paused = mutableListOf<FrameProxy>()
        val delivered = fc.broadcast { paused.add(it) }
        assertEquals(64, delivered)
        assertTrue(paused.none { it === playing })

        assertTrue(fc.seen(playing, sendNow = true) { paused.add(it) })
        assertSame(playing, paused.last())
        assertEquals(64, fc.size)
        assertEquals(2, fc.evicted)
    }

    @Test fun p10_clearThenHeartbeatReRegistersAndPauses() {
        val fc = FrameChannels<FrameProxy>(64)
        for (i in 1..5) {
            fc.seen(FrameProxy("https://example.com/$i"))
        }
        fc.clear()
        val count = fc.broadcast { }
        assertEquals(0, count)

        val f = FrameProxy("https://new.example/")
        val list = mutableListOf<FrameProxy>()
        val result = fc.seen(f, sendNow = true) { list.add(it) }
        assertTrue(result)
        assertEquals(1, list.size)
        assertSame(f, list[0])
        assertEquals(1, fc.size)
    }

    @Test fun p11_duplicateUrlFramesBothPausedAfterOverflow() {
        val fc = FrameChannels<FrameProxy>(4)
        val d1 = FrameProxy("https://dup.example/v")
        val d2 = FrameProxy("https://dup.example/v")
        fc.seen(d1)
        fc.seen(d2)
        for (i in 1..4) {
            fc.seen(FrameProxy("https://other.example/$i"))
        }
        assertEquals(2, fc.evicted)

        val broadcastList = mutableListOf<FrameProxy>()
        fc.broadcast { broadcastList.add(it) }
        assertTrue(broadcastList.none { it === d1 || it === d2 })

        val heartbeatList = mutableListOf<FrameProxy>()
        val r1 = fc.seen(d1, sendNow = true) { heartbeatList.add(it) }
        val r2 = fc.seen(d2, sendNow = true) { heartbeatList.add(it) }
        assertTrue(r1)
        assertTrue(r2)
        assertEquals(2, heartbeatList.size)
        assertSame(d1, heartbeatList[0])
        assertSame(d2, heartbeatList[1])

        val broadcastAfter = mutableListOf<FrameProxy>()
        fc.broadcast { broadcastAfter.add(it) }
        assertTrue(broadcastAfter.any { it === d1 })
        assertTrue(broadcastAfter.any { it === d2 })
    }

    @Test fun p12_heartbeatWhenNotSuspendedDoesNotPause() {
        val fc = FrameChannels<FrameProxy>(10)
        val f = FrameProxy("https://frame.example/")
        val result = fc.seen(f, sendNow = false) { throw AssertionError("must not run") }
        assertFalse(result)
        assertEquals(1, fc.size)
        assertEquals(0, fc.failed)
    }

    @Test fun p13_heartbeatingFrameSurvivesChattyFrames() {
        val fc = FrameChannels<FrameProxy>(64)
        val playing = FrameProxy("https://player.example/embed")
        fc.seen(playing)
        repeat(20) { round ->
            for (i in 1..63) {
                fc.seen(FrameProxy("https://chatty.example/$round/$i"))
            }
            fc.seen(playing)
        }
        val broadcastList = mutableListOf<FrameProxy>()
        fc.broadcast { broadcastList.add(it) }
        assertTrue(broadcastList.any { it === playing })
        assertEquals(64, fc.size)
    }

    // ------------------------------------------------------------------ browser reliability (F-11, F-13, F-20)

    @Test fun popupDecisionBlocksNonGestureDialogsAndAtLimit() {
        assertEquals(PopupDecision.BLOCK, popupDecision(isUserGesture = false, isDialog = false, tabCount = 1, maxTabs = 12))
        assertEquals(PopupDecision.BLOCK, popupDecision(isUserGesture = false, isDialog = true, tabCount = 1, maxTabs = 12))
        assertEquals(PopupDecision.BLOCK, popupDecision(isUserGesture = true, isDialog = true, tabCount = 1, maxTabs = 12))
        assertEquals(PopupDecision.OPEN_IN_NEW_TAB, popupDecision(isUserGesture = true, isDialog = false, tabCount = 1, maxTabs = 12))
        assertEquals(PopupDecision.OPEN_IN_NEW_TAB, popupDecision(isUserGesture = true, isDialog = false, tabCount = 11, maxTabs = 12))
        assertEquals(PopupDecision.BLOCK, popupDecision(isUserGesture = true, isDialog = false, tabCount = 12, maxTabs = 12))
        assertEquals(PopupDecision.BLOCK, popupDecision(isUserGesture = true, isDialog = false, tabCount = 13, maxTabs = 12))
    }

    @Test fun clearDataStepsOrderMatchesContract() {
        val full = clearDataSteps(fullDeleteSupported = true)
        assertEquals(listOf("tabs", "deleteBrowsingData", "httpAuth", "flushCookies"), full)
        assertEquals("tabs", full.first())
        assertTrue(full.contains("deleteBrowsingData"))
        assertEquals("flushCookies", full.last())

        val fallback = clearDataSteps(fullDeleteSupported = false)
        assertEquals(listOf("tabs", "cache", "storage", "httpAuth", "cookies", "flushCookies"), fallback)
        assertEquals("tabs", fallback.first())
        assertTrue(fallback.containsAll(listOf("cache", "storage", "cookies")))
        assertEquals("flushCookies", fallback.last())
    }

    @Test fun clearedMessageMatchesOutcomeAndDoesNotOverclaim() {
        val complete = clearedMessage(ClearOutcome.COMPLETE)
        val partial = clearedMessage(ClearOutcome.PARTIAL)
        assertEquals(BrowserText.CLEARED_COMPLETE, complete)
        assertEquals(BrowserText.CLEARED_PARTIAL, partial)
        assertTrue(partial.contains("may remain"))
        listOf(complete, partial, BrowserText.CLEARING).forEach { msg ->
            assertFalse(msg.contains("service worker", ignoreCase = true))
            assertFalse(msg.contains("Cache API", ignoreCase = true))
            assertFalse(msg.contains("autofill", ignoreCase = true))
        }
    }

    @Test fun renderGoneTextDistinguishesCrashFromReclamation() {
        assertEquals(BrowserText.CRASHED_TITLE to BrowserText.CRASHED_BODY, renderGoneText(true))
        assertEquals(BrowserText.RECLAIMED_TITLE to BrowserText.RECLAIMED_BODY, renderGoneText(false))
    }

    @Test fun addressTextIdentifiesPageOpenedAboutBlankPopups() {
        assertEquals("about:blank", addressText(null, openedByPage = true))
        assertEquals("about:blank", addressText("", openedByPage = true))
        assertEquals("about:blank", addressText("about:blank", openedByPage = true))
        assertEquals("about:blank", addressText("about:srcdoc", openedByPage = true))
        assertNull(addressText(null, openedByPage = false))
        assertNull(addressText("", openedByPage = false))
        assertNull(addressText("about:blank", openedByPage = false))
        assertNull(addressText("about:srcdoc", openedByPage = false))
        assertNull(addressText("https://x.example/", openedByPage = true))
        assertNull(addressText("https://x.example/", openedByPage = false))
    }

    @Test fun browserReliabilityStringsAreNonBlankAndHaveNoUrls() {
        listOf(
            BrowserText.CRASHED_TITLE,
            BrowserText.CRASHED_BODY,
            BrowserText.RECLAIMED_TITLE,
            BrowserText.RECLAIMED_BODY,
            BrowserText.POPUP_BLOCKED,
            BrowserText.CLEARING,
            BrowserText.CLEARED_COMPLETE,
            BrowserText.CLEARED_PARTIAL,
        ).forEach { text ->
            assertTrue(text.isNotBlank())
            assertFalse(text.contains("http", ignoreCase = true))
        }
    }

    // ------------------------------------------------------------------ browser history grouping

    @Test fun historyGroupsEmptyInputReturnsEmptyList() {
        val nowMs = Instant.parse("2026-12-03T12:00:00Z").toEpochMilli()
        assertEquals(
            emptyList<Pair<String, List<Visit>>>(),
            BrowserHistorySheet.historyGroups(emptyList(), nowMs, ZoneId.of("UTC")),
        )
    }

    @Test fun historyGroupsLabelsTodayYesterdayOlderNewestFirstAndStableForTies() {
        val utc = ZoneId.of("UTC")
        val nowMs = Instant.parse("2026-12-03T18:00:00Z").toEpochMilli()

        val olderEarlier = Visit("Older 1", "https://older1.example/", Instant.parse("2026-11-30T09:00:00Z").toEpochMilli())
        val yesterdayTieFirst = Visit("Yesterday Tie A", "https://ya.example/", Instant.parse("2026-12-02T14:00:00Z").toEpochMilli())
        val yesterdayTieSecond = Visit("Yesterday Tie B", "https://yb.example/", Instant.parse("2026-12-02T14:00:00Z").toEpochMilli())
        val yesterdayLater = Visit("Yesterday Later", "https://yl.example/", Instant.parse("2026-12-02T21:15:00Z").toEpochMilli())
        val todayEarly = Visit("Today Early", "https://te.example/", Instant.parse("2026-12-03T08:00:00Z").toEpochMilli())
        val todayLate = Visit("Today Late", "https://tl.example/", Instant.parse("2026-12-03T17:45:00Z").toEpochMilli())

        val input = listOf(
            olderEarlier,
            yesterdayTieFirst,
            todayEarly,
            yesterdayTieSecond,
            todayLate,
            yesterdayLater,
        )

        val groups = BrowserHistorySheet.historyGroups(input, nowMs, utc)
        val expectedOlderLabel = DateTimeFormatter.ofPattern("EEE d MMM", Locale.getDefault())
            .format(LocalDate.of(2026, 11, 30))

        assertEquals(listOf("Today", "Yesterday", expectedOlderLabel), groups.map { it.first })
        assertEquals(listOf(todayLate, todayEarly), groups[0].second)
        assertEquals(listOf(yesterdayLater, yesterdayTieFirst, yesterdayTieSecond), groups[1].second)
        assertEquals(listOf(olderEarlier), groups[2].second)
    }

    @Test fun historyGroupsVisitAtLocalMidnightBelongsToThatDay() {
        val utc = ZoneId.of("UTC")
        val nowMs = Instant.parse("2026-12-03T12:00:00Z").toEpochMilli()
        val todayMidnight = Instant.parse("2026-12-03T00:00:00Z").toEpochMilli()
        val yesterdayLastMs = todayMidnight - 1L
        val yesterdayMidnight = Instant.parse("2026-12-02T00:00:00Z").toEpochMilli()
        val twoDaysAgoLastMs = yesterdayMidnight - 1L

        val atTodayMidnight = Visit("Today Midnight", "https://t0.example/", todayMidnight)
        val beforeTodayMidnight = Visit("Yesterday End", "https://y1.example/", yesterdayLastMs)
        val atYesterdayMidnight = Visit("Yesterday Midnight", "https://y0.example/", yesterdayMidnight)
        val beforeYesterdayMidnight = Visit("Older End", "https://o1.example/", twoDaysAgoLastMs)

        val groups = BrowserHistorySheet.historyGroups(
            listOf(beforeYesterdayMidnight, atYesterdayMidnight, beforeTodayMidnight, atTodayMidnight),
            nowMs,
            utc,
        )
        val expectedOlderLabel = DateTimeFormatter.ofPattern("EEE d MMM", Locale.getDefault())
            .format(LocalDate.of(2026, 12, 1))

        assertEquals(listOf("Today", "Yesterday", expectedOlderLabel), groups.map { it.first })
        assertEquals(listOf(atTodayMidnight), groups[0].second)
        assertEquals(listOf(beforeTodayMidnight, atYesterdayMidnight), groups[1].second)
        assertEquals(listOf(beforeYesterdayMidnight), groups[2].second)
    }
}
