package com.zinccast.app

import com.zinccast.app.core.FrameReport
import com.zinccast.app.core.MediaElement
import com.zinccast.app.core.NetworkHit
import com.zinccast.app.core.PageSubtitle
import com.zinccast.app.core.TrackElement
import com.zinccast.app.core.VideoDetection
import com.zinccast.app.player.ItemMemory
import com.zinccast.app.player.PageSubtitles
import com.zinccast.app.player.PlaybackKeys
import com.zinccast.app.player.PlaybackMemory
import com.zinccast.app.player.SubtitleChoice
import com.zinccast.app.player.SubtitleImport
import com.zinccast.app.player.SubtitleLibrary
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.IOException

/** Subtitles that a web page has for its video: which ones are offered, and what a tap does. */
class PageSubtitlesTest {
    @get:Rule val tmp = TemporaryFolder()

    private val page = "https://films.example/watch"
    private fun report(vararg tracks: TrackElement, visible: Boolean = true) = FrameReport(
        page, true,
        media = listOf(MediaElement("https://cdn.films.example/f.mp4", width = 640, height = 360, visible = visible, tracks = tracks.toList())),
    )
    private fun hit(url: String, origin: String? = "https://films.example") = NetworkHit(url, origin, false, 1)

    @Test fun whatThePlayerNamesComesFirstAndOnce() {
        val en = "https://cdn.films.example/en.vtt"
        val found = VideoDetection.subtitles(
            listOf(report(TrackElement(en, "English", "en"), TrackElement("https://cdn.films.example/ta.vtt", null, "ta"))),
            listOf(hit(en), hit("https://cdn.films.example/subs/Film_French.srt?x=1")),
        )
        assertEquals(listOf("English", "Tamil", "Film French"), found.map { it.label })
        assertEquals(listOf("en", "ta", null), found.map { it.language })
    }

    @Test fun piecesPicturesAdsAndUnencryptedFilesAreLeftOut() {
        val pieces = (1..5).map { hit("https://cdn.films.example/sub/seg-$it.vtt") }
        val found = VideoDetection.subtitles(
            listOf(report(TrackElement("http://cdn.films.example/plain.vtt", "Plain", "en")), report(TrackElement("https://cdn.films.example/x.vtt", "Hidden", "en"), visible = false)),
            pieces + hit("https://cdn.films.example/thumbnails.vtt") + hit("https://cdn.films.example/ok.vtt", "https://ads.exoclick.com"),
        )
        assertTrue(found.toString(), found.isEmpty())
    }

    @Test fun aPageWithoutAPlayerOffersNone() {
        val d = VideoDetection.detect(listOf(FrameReport(page, true)), emptyList(), listOf(hit("https://cdn.films.example/en.vtt")))
        assertTrue(d.subtitles.isEmpty())
        val with = VideoDetection.detect(listOf(report()), emptyList(), listOf(hit("https://cdn.films.example/en.vtt")))
        assertEquals(1, with.subtitles.size)
    }

    // ------------------------------------------------------------------ after a tap

    private val video = "https://cdn.films.example/f.mp4"
    private val english = PageSubtitle("https://cdn.films.example/en.vtt", "English", "en")
    private val vtt = "WEBVTT\n\n00:01.000 --> 00:02.000\nHello\n"
    /** Keeps files the way the library does (its own index needs Android; see ScreensTest). */
    private val library = object : PageSubtitles.Store {
        val filed = LinkedHashMap<String, SubtitleLibrary.ImportedSubtitle>()
        override fun list(itemKey: String) = listOfNotNull(filed[itemKey])
        override fun add(bytes: ByteArray, name: String, language: String?, itemKey: String, now: Long) =
            when (val r = SubtitleImport.process(bytes)) {
                is SubtitleImport.Result.Rejected -> SubtitleLibrary.ImportOutcome.Rejected(r.reason)
                is SubtitleImport.Result.Ok -> SubtitleLibrary.ImportOutcome.Added(filed.getOrPut(itemKey) {
                    SubtitleLibrary.ImportedSubtitle("a", name, language, r.format, r.charset, r.cues, now)
                })
            }
    }
    private val memory by lazy { PlaybackMemory(tmp.newFile("memory.json")) }
    private fun subject(answer: () -> String) = PageSubtitles(library, memory) { answer().byteInputStream() }

    @Test fun aTappedFileIsFiledAndChosen() {
        val key = PlaybackKeys.of(video)
        memory.put(key, ItemMemory(90_000, 600_000, "ta", null, 500, 1))
        val s = subject { vtt }
        repeat(3) { assertEquals(PageSubtitles.Result.Ready, s.use(english, listOf(video, video), 5)) }
        val filed = library.list(key).single()
        assertEquals("English" to "en", filed.label to filed.language)
        assertEquals(ItemMemory(90_000, 600_000, "ta", SubtitleChoice.Imported(filed.id), 0, 1), memory.get(key))
        assertEquals("English", s.chosen(video))
        s.off(listOf(video), 6)
        assertEquals(SubtitleChoice.Off, memory.get(key)?.subtitle)
        assertNull(s.chosen(video))
    }

    @Test fun whatCantBeUsedIsSaidAndChangesNothing() {
        for ((answer, message) in listOf<Pair<() -> String, String>>(
            { throw IOException("403") } to PageSubtitles.UNREACHABLE,
            { "WEBVTT\nX-TIMESTAMP-MAP=MPEGTS:900000,LOCAL:00:00:00.000\n\n00:01.000 --> 00:02.000\nHello\n" } to PageSubtitles.ONLY_A_PART,
            { "WEBVTT\n\n00:00.000 --> 00:05.000\nsprite.jpg#xywh=0,0,160,90\n" } to SubtitleImport.Rejection.EMPTY.message,
            { "<html>Sign in</html>" } to SubtitleImport.Rejection.UNRECOGNISED.message,
        )) {
            assertEquals(PageSubtitles.Result.Failed(message), subject(answer).use(english, listOf(video), 5))
            assertNull(memory.get(PlaybackKeys.of(video)))
        }
    }
}
