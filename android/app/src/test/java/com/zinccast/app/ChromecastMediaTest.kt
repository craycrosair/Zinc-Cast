package com.zinccast.app

import com.google.android.gms.cast.MediaStatus
import com.zinccast.app.cast.ChromecastMedia
import com.zinccast.app.cast.ChromecastMedia.Decision
import com.zinccast.app.cast.ChromecastMedia.Kind
import com.zinccast.core.PlaybackState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ChromecastMediaTest {

    private fun load(d: Decision): ChromecastMedia.LoadPlan {
        assertTrue("expected Load, got $d", d is Decision.Load)
        return (d as Decision.Load).plan
    }

    @Test fun rawPhoneUrisAreNeverSentToTheReceiver() {
        // Phone files reach the Chromecast only as the phone's media server URL (Batch C2).
        for (u in listOf("content://media/external/video/media/12", "file:///data/user/0/x/cache/cast/cast-1.jpg", "CONTENT://x/y")) {
            val d = ChromecastMedia.plan(u, "Clip")
            assertEquals(Decision.Refuse(ChromecastMedia.NOT_CASTABLE), d)
        }
    }

    @Test fun channelsNeedingRequestHeadersAreRefusedWithAClearMessage() {
        // The receiver fetches by itself and can't send headers (ADR-0002, LIM-33).
        val d = ChromecastMedia.plan("https://a.example/live.m3u8", "4TV", live = true, needsHeaders = true)
        assertEquals(Decision.Refuse(ChromecastMedia.NEEDS_HEADERS), d)
        assertTrue(ChromecastMedia.plan("https://a.example/live.m3u8", "4TV", live = true) is Decision.Load)
    }

    @Test fun servedPhoneFilesUseOnlyCleanMediaTypes() {
        val served = "http://192.168.1.20:41234/media/0123456789abcdef0123456789abcdef/My_Song"
        // A provider's generic or missing type: the kind decides (not video/mp4 for a song).
        for (bad in listOf(null, "", "application/octet-stream", "*/*", "audio", "audio/mpeg\r\nX: 1", "text/plain")) {
            val audio = load(ChromecastMedia.plan(served, "My Song", isAudio = true, mimeHint = bad))
            assertEquals("hint $bad", Kind.AUDIO, audio.kind)
            assertEquals("hint $bad", "audio/mpeg", audio.contentType)
            val video = load(ChromecastMedia.plan(served, "Clip", mimeHint = bad))
            assertEquals("hint $bad", Kind.VIDEO, video.kind)
            assertEquals("hint $bad", "video/mp4", video.contentType)
        }
        // Real types pass through, lowercased; a type of another kind is not sent.
        assertEquals("audio/x-flac", load(ChromecastMedia.plan(served, "x", isAudio = true, mimeHint = " Audio/X-FLAC ")).contentType)
        assertEquals("video/3gpp", load(ChromecastMedia.plan(served, "x", mimeHint = "video/3gpp")).contentType)
        assertEquals("image/jpeg", load(ChromecastMedia.plan(served, "Photo 1", isPhoto = true, mimeHint = "image/jpeg")).contentType)
        assertEquals("audio/mpeg", load(ChromecastMedia.plan(served, "x", isAudio = true, mimeHint = "video/mp4")).contentType)
        assertEquals(false, load(ChromecastMedia.plan(served, "x", isAudio = true, mimeHint = "audio/ogg")).live)
    }

    @Test fun servedNamesOfUnknownTypeDoNotTurnSongsOrPhotosIntoVideo() {
        // The media server names a file of unknown type "<name>.mp4" (serve.rs safe_file_name).
        val mp4 = "http://192.168.1.20:41234/media/0123456789abcdef0123456789abcdef/My_Song.mp4"
        for (bad in listOf(null, "application/octet-stream")) {
            assertEquals("hint $bad", "audio/mp4", load(ChromecastMedia.plan(mp4, "My Song", isAudio = true, mimeHint = bad)).contentType)
            assertEquals("hint $bad", "image/jpeg", load(ChromecastMedia.plan(mp4, "Photo 2", isPhoto = true, mimeHint = bad)).contentType)
            assertEquals("hint $bad", "video/mp4", load(ChromecastMedia.plan(mp4, "Clip", mimeHint = bad)).contentType)
        }
        assertEquals("audio/webm", ChromecastMedia.contentTypeFor("/media/t/a.webm", Kind.AUDIO))
        assertEquals("audio/mpeg", ChromecastMedia.contentTypeFor("/media/t/a.mkv", Kind.AUDIO))
        assertEquals("image/jpeg", ChromecastMedia.contentTypeFor("/media/t/a.mp3", Kind.PHOTO))
        // Manifests keep their type whatever the kind (audio-only HLS exists).
        assertEquals(ChromecastMedia.HLS, ChromecastMedia.contentTypeFor("/radio/index.m3u8", Kind.AUDIO))
        assertEquals("application/dash+xml", ChromecastMedia.contentTypeFor("/m.mpd", Kind.AUDIO))
    }

    @Test fun mediaMimeAcceptsOnlyMediaAndManifestTypes() {
        assertEquals("video/mp4", ChromecastMedia.mediaMime("VIDEO/MP4"))
        assertEquals("application/vnd.apple.mpegurl", ChromecastMedia.mediaMime("application/vnd.apple.mpegurl"))
        assertEquals("application/dash+xml", ChromecastMedia.mediaMime("application/dash+xml"))
        for (bad in listOf(null, "", "application/octet-stream", "video/", "video/mp4; codecs=avc1", "image/svg xml",
            "video/" + "a".repeat(70))) {
            assertEquals("$bad", null, ChromecastMedia.mediaMime(bad))
        }
    }

    @Test fun onlyHttpAndHttpsWithAHostAndNoCredentials() {
        for (u in listOf("ftp://example.com/a.mp4", "javascript:alert(1)", "data:video/mp4;base64,AA", "rtsp://cam/x",
            "https://user:pass@example.com/a.mp4", "https://user@example.com/a.mp4", "http:///nohost.mp4", "", "   ", "not a url")) {
            assertTrue("must refuse $u", ChromecastMedia.plan(u, "x") is Decision.Refuse)
        }
        assertTrue(ChromecastMedia.plan("https://example.com/" + "a".repeat(ChromecastMedia.MAX_URL_LENGTH), "x") is Decision.Refuse)
        assertEquals("https://cdn.example.com/v.mp4", load(ChromecastMedia.plan("  https://cdn.example.com/v.mp4 ", "x")).url)
        assertEquals("http://192.168.1.5:8000/v.mp4", load(ChromecastMedia.plan("http://192.168.1.5:8000/v.mp4", "x")).url)
    }

    @Test fun contentTypeFollowsTheExtensionAndQueryStringsAreIgnored() {
        assertEquals("application/x-mpegURL", load(ChromecastMedia.plan("https://e.com/live/index.m3u8?token=abc", "x")).contentType)
        assertEquals("application/dash+xml", load(ChromecastMedia.plan("https://e.com/m.mpd", "x")).contentType)
        assertEquals("video/mp4", load(ChromecastMedia.plan("https://e.com/movie.MP4", "x")).contentType)
        assertEquals("video/webm", load(ChromecastMedia.plan("https://e.com/a.webm", "x")).contentType)
        assertEquals("video/mp2t", load(ChromecastMedia.plan("https://e.com/a.ts", "x")).contentType)
        assertEquals("video/mp4", load(ChromecastMedia.plan("https://e.com/watch", "x")).contentType)
        assertEquals(Kind.VIDEO, load(ChromecastMedia.plan("https://e.com/watch", "x")).kind)
    }

    @Test fun audioAndPhotoKinds() {
        val song = load(ChromecastMedia.plan("https://e.com/s.flac", "Song", isAudio = true))
        assertEquals(Kind.AUDIO, song.kind); assertEquals("audio/flac", song.contentType)
        assertEquals(Kind.AUDIO, load(ChromecastMedia.plan("https://e.com/s.mp3", "x")).kind)
        assertEquals("audio/mpeg", load(ChromecastMedia.plan("https://e.com/stream", "x", isAudio = true)).contentType)
        val photo = load(ChromecastMedia.plan("http://192.168.1.2:4000/media/t/Photo_3.jpg", "Photo 3", isPhoto = true))
        assertEquals(Kind.PHOTO, photo.kind); assertEquals("image/jpeg", photo.contentType)
        assertFalse("a photo is never a live stream", load(ChromecastMedia.plan("https://e.com/p.png", "x", isPhoto = true, live = true)).live)
    }

    @Test fun mimeHintWinsOverTheExtension() {
        val p = load(ChromecastMedia.plan("http://192.168.1.2:4000/media/token/clip", "x", mimeHint = "Video/X-Matroska"))
        assertEquals("video/x-matroska", p.contentType); assertEquals(Kind.VIDEO, p.kind)
        assertEquals(Kind.AUDIO, load(ChromecastMedia.plan("http://h/media/t/a", "x", mimeHint = "audio/ogg")).kind)
        assertEquals(Kind.PHOTO, load(ChromecastMedia.plan("http://h/media/t/a", "x", mimeHint = "image/png")).kind)
    }

    @Test fun liveFlagIsKeptForStreams() {
        assertTrue(load(ChromecastMedia.plan("https://e.com/ch1.m3u8", "Channel 1", live = true)).live)
        assertFalse(load(ChromecastMedia.plan("https://e.com/ch1.m3u8", "Channel 1")).live)
    }

    @Test fun liveChannelsWithoutAnExtensionAreSentAsHls() {
        assertEquals(ChromecastMedia.HLS, load(ChromecastMedia.plan("http://iptv.example/live/user/123", "Ch", live = true)).contentType)
        // Not live: no guess beyond the kind fallback.
        assertEquals("video/mp4", load(ChromecastMedia.plan("http://iptv.example/live/user/123", "Ch")).contentType)
        // A telling extension still wins for live streams.
        assertEquals("video/mp2t", load(ChromecastMedia.plan("http://iptv.example/live/123.ts", "Ch", live = true)).contentType)
    }

    @Test fun anM3uChannelListIsNotTreatedAsAStream() {
        assertEquals("video/mp4", load(ChromecastMedia.plan("https://e.com/list.m3u", "x")).contentType)
    }

    @Test fun schemeIsCaseInsensitiveAndMalformedUrlsAreRefused() {
        assertEquals("HTTPS://e.com/a.mp4", load(ChromecastMedia.plan("HTTPS://e.com/a.mp4", "x")).url)
        assertTrue(ChromecastMedia.plan("https://e.com/a b.mp4", "x") is Decision.Refuse)
        assertTrue(ChromecastMedia.plan("https://e.com/a.mp4|User-Agent=x", "x") is Decision.Refuse)
    }

    @Test fun titlesAreCleanedAndBounded() {
        assertEquals("A b", ChromecastMedia.cleanTitle("  A\u0000b \n"))
        assertEquals("Zinc Cast", ChromecastMedia.cleanTitle("   "))
        assertEquals(ChromecastMedia.MAX_TITLE_LENGTH, ChromecastMedia.cleanTitle("x".repeat(500)).length)
    }

    @Test fun receiverStatesMapToTheSharedModel() {
        assertEquals(PlaybackState.PLAYING, ChromecastMedia.playbackState(MediaStatus.PLAYER_STATE_PLAYING, MediaStatus.IDLE_REASON_NONE))
        assertEquals(PlaybackState.PAUSED, ChromecastMedia.playbackState(MediaStatus.PLAYER_STATE_PAUSED, MediaStatus.IDLE_REASON_NONE))
        assertEquals(PlaybackState.LOADING, ChromecastMedia.playbackState(MediaStatus.PLAYER_STATE_BUFFERING, MediaStatus.IDLE_REASON_NONE))
        assertEquals(PlaybackState.LOADING, ChromecastMedia.playbackState(MediaStatus.PLAYER_STATE_LOADING, MediaStatus.IDLE_REASON_NONE))
        assertEquals(PlaybackState.IDLE, ChromecastMedia.playbackState(MediaStatus.PLAYER_STATE_IDLE, MediaStatus.IDLE_REASON_NONE))
        for (r in listOf(MediaStatus.IDLE_REASON_FINISHED, MediaStatus.IDLE_REASON_CANCELED, MediaStatus.IDLE_REASON_INTERRUPTED, MediaStatus.IDLE_REASON_ERROR)) {
            assertEquals(PlaybackState.STOPPED, ChromecastMedia.playbackState(MediaStatus.PLAYER_STATE_IDLE, r))
        }
        assertEquals(PlaybackState.UNKNOWN, ChromecastMedia.playbackState(MediaStatus.PLAYER_STATE_UNKNOWN, MediaStatus.IDLE_REASON_NONE))
        assertTrue(ChromecastMedia.isLoadError(MediaStatus.PLAYER_STATE_IDLE, MediaStatus.IDLE_REASON_ERROR))
        assertFalse(ChromecastMedia.isLoadError(MediaStatus.PLAYER_STATE_IDLE, MediaStatus.IDLE_REASON_FINISHED))
        assertFalse(ChromecastMedia.isLoadError(MediaStatus.PLAYER_STATE_PLAYING, MediaStatus.IDLE_REASON_ERROR))
    }

    @Test fun volumeScaleRoundTrips() {
        assertEquals(0, ChromecastMedia.toPercent(-0.5)); assertEquals(100, ChromecastMedia.toPercent(1.7))
        assertEquals(50, ChromecastMedia.toPercent(0.5)); assertEquals(33, ChromecastMedia.toPercent(0.33))
        for (p in 0..100) assertEquals(p, ChromecastMedia.toPercent(ChromecastMedia.fromPercent(p)))
        assertEquals(1.0, ChromecastMedia.fromPercent(250), 0.0); assertEquals(0.0, ChromecastMedia.fromPercent(-3), 0.0)
    }
}
