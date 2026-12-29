package com.zinccast.app

import com.zinccast.app.core.VideoSeries
import com.zinccast.app.model.LocalVideo
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class VideoSeriesTest {
    private var id = 0L
    private fun video(title: String, folder: String = "Telegram", modified: Long = 100) = LocalVideo(
        ++id, "content://media/external/video/media/$id", title, 1_200_000, 1_000, "video/mp4",
        folder = folder, dateModifiedSec = modified, bucketId = folder,
    )

    private fun library(vararg titles: String, folder: String = "Telegram") = VideoSeries.group(titles.map { video(it, folder) })

    private fun check(name: String, title: String, season: Int?, number: Int) {
        val n = VideoSeries.parse(name)
        assertEquals(name, Triple(title, season, number), n?.let { Triple(it.title, it.season, it.number) })
    }

    @Test fun readsTheUsualNames() {
        check("[S3-E13] Spare Me Great Lord [4K][Sub]@Donghua_Pav", "Spare Me Great Lord", 3, 13)
        check("[4K] [S3-E13] Spare Me Great Lord", "Spare Me Great Lord", 3, 13)
        check("Some.Show.S01E02.1080p.WEB-DL.x265", "Some Show", 1, 2)
        check("Some_Show_s1_e2", "Some Show", 1, 2)
        check("Some Show - S01 E02 - The Pilot", "Some Show", 1, 2)
        check("Some Show (2019) S01E02", "Some Show (2019)", 1, 2)
        check("Some Show (S01E02)", "Some Show", 1, 2)
        check("Some Show 1x05", "Some Show", 1, 5)
        check("Some Show Season 2 Episode 4", "Some Show", 2, 4)
        check("Some Show Season 2 - 04 [1080p]", "Some Show", 2, 4)
        check("Some Show Episode 4", "Some Show", null, 4)
        check("Some Show Ep.04 720p", "Some Show", null, 4)
        check("Some Show E04", "Some Show", null, 4)
        check("[Group] Some Show - 12v2 [ABCD1234]", "Some Show", null, 12)
        check("Ep 04 Some Show 720p", "Some Show", null, 4)
        check("@Some_Channel_S01E02", "Some Channel", 1, 2)
        check("പരമ്പര S01E02", "പരമ്പര", 1, 2)
    }

    @Test fun otherNumbersAreNoEpisodes() {
        for (name in listOf(
            "VID_20261229_194500", "VID-20261229-WA0004", "Movie 1080p", "Movie (2024) 4K", "Holiday - 2024",
            "Clip - 1080", "Some Film Part 2", "Clip 1920x1080", "Step 4", "Se7en", "Ocean's 11", "Screen 3", "2012", "",
        )) assertNull(name, VideoSeries.parse(name))
    }

    @Test fun theOwnersEpisodesAreOneSeriesInOrder() {
        val lib = library(
            "[S3-E16] Spare Me Great Lord [4K][Sub]@Donghua_Pav", "Holiday", "[S3-E13] Spare Me, Great Lord! [4K][Sub]@Donghua_Pav",
            "[S3-E15] Spare Me Great Lord [4K][Sub]@Donghua_Pav", "[S1-E2] Another Show [4K]",
        )
        val s = lib.series.single()
        assertEquals("Spare Me Great Lord", s.title)
        assertEquals(listOf("S3 E13", "S3 E15", "S3 E16"), s.episodes.map { it.label })
        assertEquals("a single episode stays a video", listOf("Holiday", "[S1-E2] Another Show [4K]"), lib.others.map { it.title })
    }

    @Test fun differentShowsOfOneChatStayApart() {
        val lib = library("[S1-E1] First Show", "[S1-E2] Second Show", "S01E03 Third", "S01E04 Fourth")
        assertEquals(emptyList<Any>(), lib.series)
        assertEquals(4, lib.others.size)
    }

    @Test fun theFolderNamesASeriesWhoseFilesOnlyNameTheEpisode() {
        val lib = library("S01E01 - Pilot", "S01E02 - The Trip", "S01E03", folder = "My Show")
        assertEquals("My Show", lib.series.single().title)
        assertEquals(3, lib.series.single().episodes.size)
        assertEquals(emptyList<Any>(), library("S01E01 - Pilot", "S01E02 - The Trip", folder = "Download").series)
    }

    @Test fun nextGoesOnOverSeasonsAndCopies() {
        val lib = library("Show S01E02 720p", "Show S01E01", "Show S02E01", "Show S01E02 1080p")
        val s = lib.series.single()
        val first = s.episodes.first()
        assertEquals("S1 E1", first.label)
        assertEquals(listOf("S1 E1", "S1 E2", "S2 E1"), s.from(first).map { it.label })
        assertNull(s.next(s.episodes.last()))
        assertEquals(s, lib.seriesOf(first.video.uri))
        assertEquals(first, s.episodeOf(first.video.uri))
    }

    @Test fun twoCopiesOfOneEpisodeAreNoSeries() {
        assertEquals(emptyList<Any>(), library("Show S01E02 720p", "Show S01E02 1080p").series)
    }

    @Test fun theSeriesWithTheNewestFileComesFirst() {
        val lib = VideoSeries.group(
            listOf(video("Old S01E01", modified = 1), video("New S01E01", modified = 2), video("Old S01E02", modified = 3), video("New S01E02", modified = 9)),
        )
        assertEquals(listOf("New", "Old"), lib.series.map { it.title })
    }

    @Test fun manyLongNamesTakeNoTime() {
        val many = (1..5_000).map { video("Show ${it % 50} S01E${it % 90 + 10} " + "x - ".repeat(40)) }
        val start = System.nanoTime()
        assertEquals(50, VideoSeries.group(many).series.size)
        val ms = (System.nanoTime() - start) / 1_000_000
        assertTrue("$ms ms", ms < 5_000)
    }

    @Test fun aSeriesWaitsForTheRowBeforeItToBeFull() {
        fun laid(of: String, columns: Int = 2) = VideoSeries.withoutHoles(of.toList(), columns) { it.isUpperCase() }.joinToString("")
        assertEquals("abcdS", laid("abcSd"))
        assertEquals("Sab", laid("Sab"))
        assertEquals("abSTc", laid("aSTbc"))
        assertEquals("aS", laid("aS")) // nothing comes that could fill it
        assertEquals("abcSd", laid("aSbcd", columns = 3))
        assertEquals("", laid(""))
    }
}
