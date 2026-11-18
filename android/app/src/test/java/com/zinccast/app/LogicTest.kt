package com.zinccast.app

import com.zinccast.app.core.ErrorText
import com.zinccast.app.core.Input
import com.zinccast.app.core.InputIntent
import com.zinccast.app.core.M3u
import com.zinccast.app.model.CastRecord
import com.zinccast.app.ui.navigation.BackAction
import com.zinccast.app.ui.navigation.BackPolicy
import com.zinccast.app.ui.navigation.Screen
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class BackPolicyTest {
    @Test fun ringClosesFirst() = assertEquals(BackAction.CLOSE_RING, BackPolicy.decide(true, Screen.BROWSER, true))
    @Test fun browserHistoryBeforeLeaving() = assertEquals(BackAction.BROWSER_HISTORY, BackPolicy.decide(false, Screen.BROWSER, true))
    @Test fun browserWithoutHistoryGoesHome() = assertEquals(BackAction.GO_HOME, BackPolicy.decide(false, Screen.BROWSER, false))
    @Test fun settingsAndTabsGoHome() {
        assertEquals(BackAction.GO_HOME, BackPolicy.decide(false, Screen.SETTINGS, false))
        assertEquals(BackAction.GO_HOME, BackPolicy.decide(false, Screen.LIVE, false))
    }
    @Test fun homeExits() = assertEquals(BackAction.EXIT, BackPolicy.decide(false, Screen.HOME, false))
}

class InputTest {
    @Test fun urlsSearchesAndMedia() {
        assertEquals(InputIntent.OpenPage("https://example.com"), Input.classify("example.com"))
        assertEquals(InputIntent.OpenPage("http://192.168.1.5:8080/x"), Input.classify("http://192.168.1.5:8080/x"))
        assertTrue(Input.classify("big buck bunny") is InputIntent.Search)
        assertTrue(Input.classify("example") is InputIntent.Search)
        assertEquals(InputIntent.Media("https://cdn.example.com/a/film.mp4?token=1"), Input.classify("https://cdn.example.com/a/film.mp4?token=1"))
        assertTrue(Input.classify("https://x.example/live/index.m3u8") is InputIntent.Media)
        assertNull(Input.classify("   "))
    }

    @Test fun clipboardPreviewHidesQueryAndFragment() {
        assertEquals("example.com/watch · query hidden", Input.redactForPreview("https://www.example.com/watch?v=secret&t=1"))
        assertEquals("example.com/a/b", Input.redactForPreview("https://example.com/a/b/"))
        assertEquals("example.com · query hidden", Input.redactForPreview("https://example.com#token"))
        assertNull(Input.redactForPreview("not a link"))
        assertNull(Input.redactForPreview("javascript:alert(1)"))
    }

    @Test fun mediaNames() {
        assertEquals("Big Buck Bunny", Input.mediaTitle("https://h.example/v/Big_Buck_Bunny.mp4"))
        assertEquals("HLS stream", Input.mediaKind("https://h.example/v/index.m3u8"))
        assertEquals("MP4", Input.mediaKind("https://h.example/v/a.mp4"))
    }
}

class M3uTest {
    @Test fun parsesExtinfAttributesAndGroups() {
        val r = M3u.parse("""
            #EXTM3U
            #EXTINF:-1 tvg-name="News One" tvg-logo="https://l.example/1.png" group-title="News",News One HD
            https://s.example/1.m3u8
            #EXTINF:-1,Second
            #EXTGRP:Sports
            http://s.example/2.ts
            #EXTINF:-1,Broken
            notaurl
        """.trimIndent())
        assertEquals(2, r.channels.size); assertEquals(1, r.skipped)
        assertEquals("News One HD", r.channels[0].name); assertEquals("News", r.channels[0].group)
        assertEquals("https://l.example/1.png", r.channels[0].logo)
        assertEquals("Sports", r.channels[1].group)
    }

    @Test(expected = M3u.NotAPlaylist::class) fun htmlIsRejected() { M3u.parse("<!doctype html><html></html>") }
    @Test(expected = M3u.NotAPlaylist::class) fun emptyIsRejected() { M3u.parse("\n\n") }
    @Test(expected = M3u.NotAPlaylist::class) fun noChannelsIsRejected() { M3u.parse("#EXTM3U\n#EXTINF:-1,x\nftp://nope\n") }
    @Test fun bomIsTolerated() = assertEquals(1, M3u.parse("﻿#EXTM3U\n#EXTINF:-1,A\nhttps://a.example/a\n").channels.size)
}

class DomainTest {
    @Test fun unfinishedMeansProgressAndTimeLeft() {
        assertTrue(CastRecord("u", "t", 60_000, 600_000, 0, null).isUnfinished)
        assertFalse(CastRecord("u", "t", 590_000, 600_000, 0, null).isUnfinished)
        assertFalse(CastRecord("u", "t", 1_000, 600_000, 0, null).isUnfinished)
        assertTrue(CastRecord("u", "t", 60_000, null, 0, null).isUnfinished)
    }

    @Test fun errorsArePlainLanguage() {
        val m = ErrorText.describe("timeout", ErrorText.Action.CONNECT, "Bedroom TV")
        assertEquals("Bedroom TV didn't answer. Is it switched on and on this Wi-Fi?", m)
        assertFalse(ErrorText.describe("renderer_unavailable", ErrorText.Action.CAST, null).contains("renderer"))
    }
}

class UpnpErrorTest {
    @Test fun extractsUpnpCodeFromBothShapes() {
        assertEquals(716, ErrorText.upnpCode("action=SetAVTransportURI, upnpCode=716, description=Resource not found"))
        assertEquals(716, ErrorText.upnpCode("SetAVTransportURI failed with UPnP error Some(716): Resource not found"))
        assertNull(ErrorText.upnpCode("no code here"))
    }

    @Test fun resourceNotFoundExplainsTheLikelyCause() {
        val m = ErrorText.describe("soap_fault", ErrorText.Action.CAST, "Bedroom TV", "upnpCode=716, description=Resource not found")
        assertTrue(m.startsWith("Bedroom TV couldn't open this link."))
        assertFalse(m.contains("upnpCode"))
    }
}

class InitialsTest {
    @Test fun initialsIgnorePunctuation() {
        assertEquals("A", com.zinccast.app.ui.kit.Zui.initials("Avatar (Germany)").take(1))
        assertEquals("AG", com.zinccast.app.ui.kit.Zui.initials("Avatar (Germany)"))
        assertEquals("IA", com.zinccast.app.ui.kit.Zui.initials("Internet Archive"))
        assertEquals("C", com.zinccast.app.ui.kit.Zui.initials("&& C"))
    }
}

class SegmentTest {
    @Test fun streamSegmentsAreNotOfferedAsVideos() {
        assertTrue(Input.isSegment("https://cdn.example/live/seg_00123.ts"))
        assertTrue(Input.isSegment("https://cdn.example/dash/chunk-5.m4s?x=1"))
        assertFalse(Input.isSegment("https://cdn.example/film.mp4"))
        assertFalse(Input.isSegment("https://cdn.example/live/index.m3u8"))
    }
}
