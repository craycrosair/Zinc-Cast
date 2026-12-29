package com.zinccast.app

import com.zinccast.app.core.ZincPrefs
import com.zinccast.app.player.OpenSubtitles
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The words and codes for OpenSubtitles. Its answers are read on Android itself (ScreensTest). */
class OpenSubtitlesTest {
    @Test fun aFilesNameBecomesTheFilmsName() {
        for ((file, words) in listOf(
            "Some.Film.2021.1080p.WEB-DL.x264-GROUP.mkv" to "Some Film 2021",
            "Some_Film_(2021)_[1080p].mp4" to "Some Film 2021",
            "Some Film 2021 Hindi Dubbed.mp4" to "Some Film 2021",
            "The.Show.S02E05.The.Title.720p.HDTV.mkv" to "The Show S02E05",
            "The.Show.2019.S02E05.720p.mkv" to "The Show 2019 S02E05",
            "The Show 2x05 Title.avi" to "The Show 2x05",
            "[Group] The Show - 05 [720p].mkv" to "The Show 05",
            "2012.2009.BluRay.mkv" to "2012 2009",
            "Blade.Runner.2049.2017.2160p.mkv" to "Blade Runner 2049",
            "Holiday video" to "Holiday video",
            "" to "",
        )) {
            assertEquals(file, words, OpenSubtitles.wordsFor(file))
        }
        assertTrue(OpenSubtitles.wordsFor("a".repeat(500)).length <= 120)
    }

    @Test fun languagesHaveTheServicesCodes() {
        for ((code, theirs) in listOf("eng" to "en", "ta" to "ta", "hin" to "hi", "en-IN" to "en", "pt-BR" to "pt-br", "pt" to "pt-pt", "zh" to "zh-cn", "zh-TW" to "zh-tw")) {
            assertEquals(theirs, OpenSubtitles.code(code))
        }
        for (none in listOf("und", "", "qaa")) assertNull(none, OpenSubtitles.code(none))
    }

    @Test fun onlyWhatCanBeAKeyIsKept() {
        assertTrue(ZincPrefs.isKey("abcDEF1234567890abcDEF1234567890"))
        for (bad in listOf("", "short", "two words here", "abc\r\nHost: x.example", "k\u00E9y12345678", "a".repeat(201))) assertFalse(bad, ZincPrefs.isKey(bad))
    }

    @Test fun linksLeadOnlyToTheService() {
        assertTrue(OpenSubtitles.isTheirs("https://www.opensubtitles.com/download/a.srt"))
        for (bad in listOf("http://www.opensubtitles.com/a", "https://opensubtitles.com.evil.example/a", "https://evilopensubtitles.com/a", "https://www.opensubtitles.com@evil.example/", "file:///a", "")) {
            assertFalse(bad, OpenSubtitles.isTheirs(bad))
        }
    }
}
