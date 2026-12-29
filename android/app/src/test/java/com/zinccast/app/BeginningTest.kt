package com.zinccast.app

import com.zinccast.app.player.Beginning
import com.zinccast.app.player.ItemMemory
import com.zinccast.app.player.PlaybackKeys
import com.zinccast.app.player.PlaybackMemory
import com.zinccast.app.player.ResumeQuestion
import com.zinccast.app.player.SubtitleChoice
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/** Where a video begins, and what is remembered of it on the phone and on a TV alike. */
class BeginningTest {
    @get:Rule val folder = TemporaryFolder()
    private val hour = 3_600_000L

    @Test fun onlyAVideoLeftInTheMiddleAsks() {
        fun of(at: Long, length: Long = hour) = Beginning.of(at, length, byHand = true)
        assertEquals(Beginning.Start, of(0))
        assertEquals("only looked in", Beginning.Start, of(29_999))
        assertEquals(Beginning.Ask(ResumeQuestion(30_000, hour)), of(30_000))
        assertEquals(Beginning.Ask(ResumeQuestion(754_000, hour)), of(754_000))
        assertEquals("the closing credits", Beginning.Start, of(hour - 100_000))
        assertEquals("a clip of half a minute", Beginning.Start, of(12_000, 30_000))
        assertEquals("length unknown", Beginning.Ask(ResumeQuestion(60_000, -1)), of(60_000, -1))
    }

    @Test fun theNextInAFolderNeverWaitsForAnAnswer() {
        assertEquals(Beginning.GoOn(754_000), Beginning.of(754_000, hour, byHand = false))
        assertEquals(Beginning.Start, Beginning.of(0, hour, byHand = false))
    }

    @Test fun theQuestionSaysWhereItStopped() {
        val q = ResumeQuestion(754_000, 2 * hour + 5_000)
        assertEquals("You stopped at 12:34 of 2:00:05.", q.stopped)
        assertEquals("Resume from 12:34", q.resume)
        assertEquals("Start over", q.startOver)
        assertEquals("You stopped at 1:05:09.", ResumeQuestion(hour + 309_000, -1).stopped)
    }

    @Test fun aPlaceOnTheTvKeepsWhatWasChosenAndOutlivesTheApp() {
        val file = File(folder.root, "m.json")
        val key = PlaybackKeys.of("content://media/external/video/media/7")
        PlaybackMemory(file).apply {
            load()
            put(key, ItemMemory(0, hour, "ja", SubtitleChoice.Embedded("en", "English"), 500, 1, audioId = "3", textId = "5"))
            place(key, 754_000, hour, 2)
            save()
        }
        val again = PlaybackMemory(file).apply { load() }
        assertEquals(ItemMemory(754_000, hour, "ja", SubtitleChoice.Embedded("en", "English"), 500, 2, "3", "5"), again.get(key))

        again.place(key, hour - 10_000, hour, 3)
        assertEquals("seen to the end: from the start, as chosen", ItemMemory(0, hour, "ja", SubtitleChoice.Embedded("en", "English"), 500, 3, "3", "5", finished = true), again.get(key))
        again.save()
        assertTrue("also after the app was closed", PlaybackMemory(file).apply { load() }.get(key)!!.finished)
        again.place(key, 5_000, hour, 4)
        assertFalse("started again", again.get(key)!!.finished)

        again.notePreferredAudioLanguage("ja")
        again.clear()
        again.save()
        val cleared = PlaybackMemory(file).apply { load() }
        assertNull(cleared.get(key))
        assertEquals("a setting, not history", listOf("ja"), cleared.preferredAudioLanguages())
    }

    @Test fun aLinkThatExpiresIsStillTheSameVideo() {
        fun same(a: String, b: String) = assertEquals(PlaybackKeys.of(a), PlaybackKeys.of(b))
        fun other(a: String, b: String) = assertNotEquals(PlaybackKeys.of(a), PlaybackKeys.of(b))
        val v = "https://cdn.example/v/film.mp4"
        same(v, "$v?token=abc&expires=1700000000")
        same(v, "$v#t=120")
        same("$v?id=7&token=a", "$v?token=b&id=7")
        same("$v?X-Amz-Date=1&X-Amz-Signature=2&part=3", "$v?part=3")
        same("$v?st=Ab&e=1700000000", "$v?st=Cd&e=1700009999")
        same("$v?sv=2024&se=2026&sr=b&sig=x", "$v?sv=2024&se=2027&sr=b&sig=y")
        other("$v?id=7", "$v?id=8")
        other("$v?s=1&e=2", "$v?s=1&e=3") // season and episode
        other("https://cdn.example/v/a.m3u8", "https://cdn.example/v/b.m3u8")
        assertEquals("HTTPS://h.example/a", PlaybackKeys.lasting("HTTPS://h.example/a?sig=1"))
    }

    @Test fun aFileFromAnotherAppGoesByItsNameAndSize() {
        PlaybackKeys.know("content://chat.example/1", "Film.mkv", 700)
        PlaybackKeys.know("content://chat.example/2", "Film.mkv", 700)
        PlaybackKeys.know("content://chat.example/3", "Film.mkv", 701)
        assertEquals(PlaybackKeys.of("content://chat.example/1"), PlaybackKeys.of("content://chat.example/2"))
        assertNotEquals(PlaybackKeys.of("content://chat.example/1"), PlaybackKeys.of("content://chat.example/3"))
        assertNotEquals(PlaybackKeys.of("content://media/external/video/media/7"), PlaybackKeys.of("content://media/external/video/media/8"))
    }
}
