package com.zinccast.app

import com.zinccast.app.core.ContinueWatching
import com.zinccast.app.core.ContinueWatching.Watched
import com.zinccast.app.core.VideoSeries
import com.zinccast.app.model.CastRecord
import com.zinccast.app.model.LocalVideo
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ContinueWatchingTest {
    private val length = 1_200_000L
    private fun uri(id: Long) = "content://media/external/video/media/$id"
    private fun video(id: Long, title: String) = LocalVideo(id, uri(id), title, length, 1, "video/mp4", folder = "Telegram")

    private val film = video(1, "Film")
    private val e1 = video(11, "Show S01E01")
    private val e2 = video(12, "Show S01E02")
    private val e3 = video(13, "Show S01E03")
    private val videos = listOf(film, e1, e2, e3)

    private fun cast(url: String, position: Long, at: Long, duration: Long? = length, headers: Boolean = false) =
        CastRecord(url, "cast", position, duration, at, "TV", headers)

    private fun of(
        phone: Map<String, Watched> = emptyMap(),
        casts: List<CastRecord> = emptyList(),
        videos: List<LocalVideo>? = this.videos,
        isChannel: (String) -> Boolean = { false },
    ) = ContinueWatching.of(videos, VideoSeries.group(videos.orEmpty()), { phone[it] }, casts, isChannel)

    @Test fun phoneAndTvComeTogetherNewestFirst() {
        val items = of(
            mapOf(film.uri to Watched(600_000, length, 5)),
            listOf(cast("https://site.example/a.mp4", 300_000, at = 9)),
        )
        assertEquals(listOf("https://site.example/a.mp4", film.uri), items.map { it.uri })
        assertEquals(0.5f, items[1].fraction!!, 0.001f)
        assertEquals(film, items[1].video)
        assertNull(items[1].cast)
    }

    @Test fun theLastPlaceCountsWhereverItWas() {
        val phone = mapOf(film.uri to Watched(600_000, length, 5))
        assertEquals(700_000L, of(phone, listOf(cast(film.uri, 700_000, at = 6))).single().positionMs)
        assertEquals(600_000L, of(phone, listOf(cast(film.uri, 700_000, at = 4))).single().positionMs)
        assertTrue("finished on the TV since", of(phone, listOf(cast(film.uri, length - 1_000, at = 6))).isEmpty())
    }

    @Test fun aSeriesShowsOnlyTheEpisodeItIsAt() {
        val item = of(mapOf(e1.uri to Watched(100_000, length, 5), e2.uri to Watched(200_000, length, 6))).single()
        assertEquals(e2.uri, item.uri)
        assertEquals("S1 E2", item.episode)
        assertEquals(false, item.isNext)
    }

    @Test fun theNextEpisodeFollowsAFinishedOne() {
        val item = of(casts = listOf(cast(e1.uri, length, at = 5))).single()
        assertEquals(e2.uri, item.uri)
        assertEquals(0L, item.positionMs)
        assertTrue(item.isNext)
        // The next one was only just opened.
        assertEquals(e2.uri, of(mapOf(e2.uri to Watched(2_000, length, 6)), listOf(cast(e1.uri, length, at = 5))).single().uri)
        assertTrue("nothing after the last", of(casts = listOf(cast(e3.uri, length, at = 7))).isEmpty())
    }

    @Test fun theNextEpisodeFollowsOneFinishedOnThePhone() {
        // The phone's store begins a finished video again from the start.
        val item = of(mapOf(e1.uri to Watched(0, length, 5, finished = true))).single()
        assertEquals(e2.uri, item.uri)
        assertTrue(item.isNext)
        assertTrue("no next for a film", of(mapOf(film.uri to Watched(0, length, 5, finished = true))).isEmpty())
    }

    @Test fun aCastThatHasOnlyJustBegunDoesNotHideThePlaceOnThePhone() {
        val phone = mapOf(film.uri to Watched(600_000, length, 5))
        assertEquals(600_000L, of(phone, listOf(cast(film.uri, 0, at = 6, duration = null))).single().positionMs)
    }

    @Test fun whatHasNoPlaceToGoOnIsLeftOut() {
        val casts = listOf(
            cast("https://live.example/a.m3u8", 90_000, 1, duration = null),
            cast("https://live.example/b.m3u8", 90_000, 2, duration = null, headers = true),
            cast("content://media/external/audio/media/4", 90_000, 3),
            cast(uri(99), 90_000, 4), // deleted
            cast("https://site.example/begun.mp4", 1_000, 5),
            cast("https://site.example/unknown-length", 90_000, 6, duration = null),
        )
        val items = of(casts = casts, isChannel = { "live.example" in it })
        assertEquals(listOf("https://site.example/unknown-length"), items.map { it.uri })
        assertNull(items.single().fraction)
    }

    @Test fun castsOfPhoneFilesStayWhileTheVideosAreNotKnown() {
        assertEquals(listOf(uri(99)), of(casts = listOf(cast(uri(99), 90_000, 4)), videos = null).map { it.uri })
    }
}
