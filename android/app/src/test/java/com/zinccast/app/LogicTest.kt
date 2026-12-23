package com.zinccast.app

import com.zinccast.app.core.ErrorText
import com.zinccast.app.core.Input
import com.zinccast.app.core.InputIntent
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
    @Test fun bootAlwaysHandled() = assertTrue(BackPolicy.appHandlesBack(true, false, false, Screen.HOME, false, false))
    @Test fun pageFullscreenHandled() = assertTrue(BackPolicy.appHandlesBack(false, true, false, Screen.HOME, false, false))
    @Test fun ringOpenHandled() = assertTrue(BackPolicy.appHandlesBack(false, false, true, Screen.HOME, false, false))
    @Test fun browserHistoryHandled() = assertTrue(BackPolicy.appHandlesBack(false, false, false, Screen.BROWSER, true, false))
    @Test fun liveSubPageHandled() = assertTrue(BackPolicy.appHandlesBack(false, false, false, Screen.LIVE, false, true))
    @Test fun nonHomeScreenHandled() = assertTrue(BackPolicy.appHandlesBack(false, false, false, Screen.SETTINGS, false, false))
    @Test fun homeIdleLeavesBackToSystem() = assertFalse(BackPolicy.appHandlesBack(false, false, false, Screen.HOME, false, false))
    @Test fun homeIgnoresBrowserHistory() = assertFalse(BackPolicy.appHandlesBack(false, false, false, Screen.HOME, true, true))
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

class PhonePlayerTest {
    @Test fun builtInPlayerTakesWebLinksAndPhoneFiles() {
        val p = com.zinccast.app.player.PlayerLinks
        assertTrue(p.canPlay("https://da86m1sqpm3o0.cloudfront.net/28072023/smil:starasianet.smil/chunklist_b1928000.m3u8"))
        assertTrue(p.canPlay("content://media/external/video/media/42"))
        assertTrue(p.canPlay("HTTPS://example.com/a.mp4"))
        // Unencrypted streams play here since the owner allowed them (2026-12-23), and only here.
        assertTrue(p.canPlay("http://stream.example/live/index.m3u8"))
        assertFalse(p.canPlay("rtmp://x/y"))
        assertFalse(p.canPlay(""))
    }

    @Test fun hlsIsRecognisedDespiteQueryStrings() {
        val p = com.zinccast.app.player.PlayerLinks
        assertTrue(p.isHls("https://s.example/live/playlist.m3u8?token=a.mp4"))
        assertTrue(p.isHls("https://s.example/live/PLAYLIST.M3U8"))
        assertFalse(p.isHls("https://s.example/film.mp4?x=.m3u8"))
    }
}

class LiveChannelErrorTest {
    @Test fun relayFailuresBlameTheChannelNotTheTv() {
        val gone = ErrorText.describe("source_unavailable", ErrorText.Action.CAST, "Living Room TV", "https://x answered HTTP 404")
        assertTrue(gone.startsWith("This video or channel isn't available right now."))
        // A provider's refusal is named as such, not as an outage.
        val signed = ErrorText.describe("source_unavailable", ErrorText.Action.CAST, "Living Room TV", "https://x answered HTTP 403")
        assertTrue(signed.startsWith("This site only lets its own player load this video"))
        val slow = ErrorText.describe("timeout", ErrorText.Action.CAST, "Living Room TV", "operation 'download from https://x/a.m3u8' timed out")
        assertTrue(slow.startsWith("The channel didn't respond in time."))
        // A TV timeout still names the TV.
        assertEquals("Living Room TV didn't answer. Is it switched on and on this Wi-Fi?",
            ErrorText.describe("timeout", ErrorText.Action.CAST, "Living Room TV", "operation 'SetAVTransportURI' timed out"))
    }
}
