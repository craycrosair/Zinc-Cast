package com.zinccast.app

import com.zinccast.app.core.AppSearch
import com.zinccast.app.core.LiveChannel
import com.zinccast.app.core.LocalTrack
import com.zinccast.app.model.LocalVideo
import kotlin.coroutines.cancellation.CancellationException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class AppSearchTest {
    private fun channel(name: String, url: String = "https://live.example/$name") = LiveChannel(name, url, null, null, false)
    private fun video(id: Long, title: String) = LocalVideo(id, "content://v/$id", title, 1, 1, null)
    private fun song(id: Long, title: String, artist: String) =
        LocalTrack(id, "content://a/$id", title, artist, 1, "Album", 1, 1, 1, 2020, 1, 1, null)

    private fun channels(query: String, vararg names: String) =
        AppSearch(query).channels(sequenceOf(names.map { channel(it) })).map { it.name }

    @Test fun namesThatBeginWithTheSearchComeFirst() {
        assertEquals(
            listOf("News 24", "BBC News", "Old Newsreels", "Goodnews"),
            channels("news", "Goodnews", "BBC News", "Sport", "News 24", "Old Newsreels"),
        )
    }

    @Test fun everyWordHasToBeThereInAnyOrder() {
        assertEquals(listOf("Sky Sports HD"), channels("sports sky", "Sky Sports HD", "Sky News", "Sports"))
    }

    @Test fun accentsAndCaseDoNotMatter() {
        assertEquals(listOf("TÉLÉ Québec"), channels("tele quebec", "TÉLÉ Québec", "Tele 5"))
        assertEquals(listOf("Télé 5", "TELE 5"), channels("Télé 5", "Télé 5", "TELE 5"))
        assertEquals(listOf("ഏഷ്യാനെറ്റ്"), channels("ഏഷ്യാ", "ഏഷ്യാനെറ്റ്", "Asianet"))
    }

    @Test fun videosAndSongsAreFoundToo() {
        val videos = listOf(video(1, "[S3-E13] Spare Me Great Lord"), video(2, "Holiday"))
        assertEquals(listOf(1L), AppSearch("spare e13").videos(videos).map { it.id })
        val songs = listOf(song(1, "Blue", "Somebody"), song(2, "Red", "Blue Band"), song(3, "Green", "Nobody"))
        assertEquals("the title before the artist", listOf(1L, 2L), AppSearch("blue").songs(songs).map { it.id })
    }

    @Test fun aStreamInSeveralPlaylistsIsShownOnce() {
        val found = AppSearch("news").channels(sequenceOf(listOf(channel("News", "u1")), listOf(channel("News HD", "u1"), channel("News 2", "u2"))))
        assertEquals(listOf("u1", "u2"), found.map { it.streamUrl })
    }

    @Test fun nothingTypedFindsNothing() {
        assertTrue(AppSearch("  ").isBlank)
        assertEquals(emptyList<String>(), channels("  ", "News"))
        assertEquals(emptyList<LocalTrack>(), AppSearch("").songs(listOf(song(1, "a", "b"))))
    }

    @Test fun itReadsNoFurtherThanNeeded() {
        var read = 0
        val lists = generateSequence { read++; List(100) { channel("News $read $it") } }.take(20)
        assertEquals(30, AppSearch("news").channels(lists).size)
        assertEquals(1, read)
    }

    @Test fun aSearchThatIsNoLongerWantedStops() {
        assertThrows(CancellationException::class.java) {
            AppSearch("news").channels(sequenceOf(listOf(channel("News"))), isActive = { false })
        }
    }

    @Test fun aMillionChannelsAreSearchedQuickly() {
        val playlist = List(50_000) { channel("Some Channel Name $it HD") }
        val start = System.nanoTime()
        assertEquals(emptyList<Any>(), AppSearch("name zebra").channels(generateSequence { playlist }.take(20)))
        val ms = (System.nanoTime() - start) / 1_000_000
        println("a million channels: $ms ms")
        assertTrue("$ms ms", ms < 10_000)
    }
}
