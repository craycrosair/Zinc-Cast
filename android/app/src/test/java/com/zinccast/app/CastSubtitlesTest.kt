package com.zinccast.app

import com.zinccast.app.cast.CastSubtitleSource
import com.zinccast.app.cast.CastSubtitles
import com.zinccast.app.cast.CastSubtitles.Decision
import com.zinccast.app.cast.ChromecastMedia
import com.zinccast.app.player.ItemMemory
import com.zinccast.app.player.PlaybackKeys
import com.zinccast.app.player.PlaybackMemory
import com.zinccast.app.player.SubtitleChoice
import com.zinccast.app.player.SubtitleImport.Format
import com.zinccast.app.player.SubtitleLibrary
import com.zinccast.app.player.SubtitleLibrary.ImportedSubtitle
import com.zinccast.core.ZincException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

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

    // ------------------------------------------------------------------ from the player's memory to the cast

    @get:Rule val tmp = TemporaryFolder()
    private val video = "content://media/external/video/media/7"
    private val id = "0123456789abcdef"

    /** The player's stores as they are after "[id].srt" was imported and chosen for [video]. */
    private fun source(choice: SubtitleChoice? = imported(id), attach: (String, ByteArray, Long) -> List<String>): CastSubtitleSource {
        storeSubtitle(tmp.root, PlaybackKeys.of(video), id, "srt text")
        val memory = PlaybackMemory(File(tmp.root, "memory.json")).apply { load() }
        memory.put(PlaybackKeys.of(video), ItemMemory(60_000, 600_000, null, choice, -750, 1))
        return CastSubtitleSource(memory, SubtitleLibrary(tmp.root), attach)
    }

    @Test fun theChosenFileAndItsOffsetReachTheServer() {
        val asked = ArrayList<Triple<String, String, Long>>()
        val r = source { url, file, offset -> asked += Triple(url, String(file), offset); listOf("$url/s0") }
            .prepare(video, chromecast = true, servedUrl = "http://192.168.1.5/v")
        assertEquals(listOf(Triple("http://192.168.1.5/v", "srt text", -750L)), asked)
        assertEquals(listOf(ChromecastMedia.SubtitleTrack("http://192.168.1.5/v/s0", "Film.srt", "und")), r.tracks)
        assertNull(r.note)
    }

    @Test fun nothingIsServedForOtherVideosTvsOrChoices() {
        val never = { _: String, _: ByteArray, _: Long -> throw AssertionError("served") }
        with(source(attach = never)) {
            assertNull(prepare("content://media/external/video/media/8", chromecast = true, servedUrl = "http://x/v").note)
            assertEquals(CastSubtitles.DLNA_UNSUPPORTED, prepare(video, chromecast = false, servedUrl = null).note)
            assertEquals(CastSubtitles.WEB_VIDEO, prepare(video, chromecast = true, servedUrl = null).note)
        }
        with(source(SubtitleChoice.Off, never).prepare(video, chromecast = true, servedUrl = "http://x/v")) {
            assertNull(note); assertTrue(tracks.isEmpty())
        }
    }

    @Test fun aFileThatFailsNeverStopsTheVideo() {
        for ((error, note) in listOf(
            ZincException.UnsupportedMedia("x") to CastSubtitles.UNREADABLE,
            ZincException.InvalidState("x") to CastSubtitles.NOT_SENT,
            java.io.IOException("x") to CastSubtitles.UNREADABLE,
        )) {
            val r = source { _, _, _ -> throw error }.prepare(video, chromecast = true, servedUrl = "http://x/v")
            assertEquals(note, r.note); assertTrue(r.tracks.isEmpty())
        }
    }
}

/** Writes a subtitle file the way [SubtitleLibrary] stores an import. */
internal fun storeSubtitle(root: File, key: String, id: String, text: String) {
    val dir = File(root, key).apply { mkdirs() }
    File(dir, "$id.srt").writeText(text)
    File(dir, "index.json").writeText("""{"v":1,"subs":[{"id":"$id","label":"Film.srt","fmt":"SRT","cs":"UTF-8","cues":1,"at":1}]}""")
}
