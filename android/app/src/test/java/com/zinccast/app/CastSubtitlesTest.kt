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
import com.zinccast.app.player.SubtitleLibrary.ImportedSubtitle
import com.zinccast.core.ZincException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class CastSubtitlesTest {
    private fun sub(id: String, format: Format = Format.SRT, language: String? = null) =
        ImportedSubtitle(id, "Film.en.srt", language, format, "UTF-8", cues = 3, addedAt = 1)
    private val files = listOf(sub("a"), sub("b", Format.VTT, "en"), sub("c", Format.SSA), sub("t", Format.TTML))
    private fun imported(id: String) = SubtitleChoice.Imported(id)

    @Test fun aPhoneVideoTakesItsChosenFileToAChromecast() {
        for (f in files.filter { it.format != Format.TTML }) {
            assertEquals(Decision.Send(f), CastSubtitles.decide(imported(f.id), files))
        }
    }

    @Test fun nothingIsSaidWithoutAChosenFile() {
        for (choice in listOf(null, SubtitleChoice.Off, SubtitleChoice.Embedded("en", "English"), imported("deleted"))) {
            assertEquals(Decision.Nothing, CastSubtitles.decide(choice, files))
        }
    }

    @Test fun aDlnaTvGetsTheFileWithTheVideo() = runBlocking {
        val never: suspend (String?, ByteArray, Long) -> List<String> = { _, _, _ -> throw AssertionError("served alone") }
        val r = source(attach = never).prepare(video, chromecast = false, servedUrl = null)
        assertEquals("text of a", r.file?.data?.let { String(it) })
        assertEquals(-750L, r.file?.offsetMs)
        assertNull(r.note)
        assertTrue(r.tracks.isEmpty())
        val t = source(imported("t"), never).prepare(video, chromecast = false, servedUrl = null)
        assertEquals(CastSubtitles.FORMAT_UNSUPPORTED, t.note)
        assertNull(t.file)
    }

    @Test fun whatTheServerCantHandOverIsSaid() {
        assertEquals(Decision.Tell(CastSubtitles.FORMAT_UNSUPPORTED), CastSubtitles.decide(imported("t"), files))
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

    private val video = "content://media/external/video/media/7"

    private fun source(choice: SubtitleChoice? = imported("a"), attach: suspend (String?, ByteArray, Long) -> List<String>): CastSubtitleSource {
        val memory = PlaybackMemory(File("unused"))
        memory.put(PlaybackKeys.of(video), ItemMemory(60_000, 600_000, null, choice, -750, 1))
        return CastSubtitleSource(memory, filesOf(video, files), attach = attach)
    }

    @Test fun theChosenFileAndItsOffsetReachTheServer() = runBlocking {
        val asked = ArrayList<Triple<String?, String, Long>>()
        val r = source { url, file, offset -> asked += Triple(url, String(file), offset); listOf("$url/s0") }
            .prepare(video, chromecast = true, servedUrl = "http://192.168.1.5/v")
        assertEquals(listOf(Triple<String?, String, Long>("http://192.168.1.5/v", "text of a", -750L)), asked)
        assertEquals(listOf(ChromecastMedia.SubtitleTrack("http://192.168.1.5/v/s0", "Film.en.srt", "und")), r.tracks)
        assertNull(r.note)
    }

    @Test fun aWebVideosFileIsServedAlone() = runBlocking {
        val r = source { url, _, _ -> assertNull(url); listOf("http://192.168.1.5/s0") }.prepare(video, chromecast = true, servedUrl = null)
        assertEquals("http://192.168.1.5/s0", r.tracks.single().url)
        assertNull(r.note)
    }

    @Test fun nothingIsServedForOtherVideosTvsOrChoices() = runBlocking {
        val never: suspend (String?, ByteArray, Long) -> List<String> = { _, _, _ -> throw AssertionError("served") }
        with(source(attach = never)) {
            assertNull(prepare("content://media/external/video/media/8", chromecast = true, servedUrl = "http://x/v").note)
            assertNull(prepare("content://media/external/video/media/8", chromecast = false, servedUrl = null).file)
        }
        with(source(SubtitleChoice.Off, never).prepare(video, chromecast = true, servedUrl = "http://x/v")) {
            assertNull(note); assertTrue(tracks.isEmpty())
        }
    }

    @Test fun aFileThatFailsNeverStopsTheVideo() = runBlocking {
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

/** [subs] as the imported files of [video]; each one reads as "text of <id>". */
internal fun filesOf(video: String, subs: List<ImportedSubtitle>, text: (ImportedSubtitle) -> String = { "text of ${it.id}" }) =
    object : CastSubtitleSource.Files {
        override fun list(key: String) = if (key == PlaybackKeys.of(video)) subs else emptyList()
        override fun read(key: String, file: ImportedSubtitle) = text(file).toByteArray()
    }
