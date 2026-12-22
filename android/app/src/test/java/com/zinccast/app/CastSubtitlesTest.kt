package com.zinccast.app

import com.zinccast.app.cast.CastSubtitles
import com.zinccast.app.cast.CastSubtitles.Decision
import com.zinccast.app.cast.ChromecastMedia
import com.zinccast.app.player.SubtitleChoice
import com.zinccast.app.player.SubtitleImport.Format
import com.zinccast.app.player.SubtitleLibrary.ImportedSubtitle
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class CastSubtitlesTest {
    private fun sub(id: String, format: Format = Format.SRT, language: String? = null) =
        ImportedSubtitle(id, "Film.en.srt", language, format, "UTF-8", cues = 3, addedAt = 1)
    private val files = listOf(sub("a"), sub("b", Format.VTT, "en"), sub("c", Format.SSA), sub("t", Format.TTML))
    private fun imported(id: String) = SubtitleChoice.Imported(id)

    @Test fun aPhoneVideoTakesItsChosenFileToAChromecast() {
        for (f in files.filter { it.format != Format.TTML }) {
            assertEquals(Decision.Send(f), CastSubtitles.decide(imported(f.id), files, chromecast = true, phoneFile = true))
        }
    }

    @Test fun nothingIsSaidWithoutAChosenFile() {
        for (choice in listOf(null, SubtitleChoice.Off, SubtitleChoice.Embedded("en", "English"), imported("deleted"))) {
            for (chromecast in listOf(true, false)) for (phoneFile in listOf(true, false)) {
                assertEquals(Decision.Nothing, CastSubtitles.decide(choice, files, chromecast, phoneFile))
            }
        }
    }

    @Test fun aDlnaTvGetsTheHonestMessage() {
        for (f in files) for (phoneFile in listOf(true, false)) {
            assertEquals(
                Decision.Tell("This TV can't show subtitle files from Zinc Cast."),
                CastSubtitles.decide(imported(f.id), files, chromecast = false, phoneFile = phoneFile),
            )
        }
    }

    @Test fun whatTheServerCantHandOverIsSaid() {
        assertEquals(Decision.Tell(CastSubtitles.WEB_VIDEO), CastSubtitles.decide(imported("a"), files, chromecast = true, phoneFile = false))
        assertEquals(Decision.Tell(CastSubtitles.FORMAT_UNSUPPORTED), CastSubtitles.decide(imported("t"), files, chromecast = true, phoneFile = true))
    }

    @Test fun theTrackKeepsTheFilesNameAndLanguage() {
        assertEquals(ChromecastMedia.SubtitleTrack("http://x/s0", "Film.en.srt", "en"), CastSubtitles.track(sub("b", language = "en"), "http://x/s0"))
        assertEquals("und", CastSubtitles.track(sub("a"), "http://x/s0").language)
    }

    @Test fun aPlanHasNoSubtitlesUnlessGiven() {
        val load = ChromecastMedia.plan("https://a.example/film.mp4", "Film") as ChromecastMedia.Decision.Load
        assertTrue(load.plan.subtitles.isEmpty())
    }
}
