package com.zinccast.app

import com.zinccast.app.core.AlbumSort
import com.zinccast.app.core.ArtistSort
import com.zinccast.app.core.LocalTrack
import com.zinccast.app.core.MusicAlbum
import com.zinccast.app.core.MusicArtist
import com.zinccast.app.core.MusicLibrary
import com.zinccast.app.core.TrackSort
import com.zinccast.app.core.queue.QueueKind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MusicLibraryTest {

    private fun track(
        id: Long,
        title: String = "Track $id",
        artist: String = "Artist 1",
        artistId: Long = 10L,
        album: String = "Album 1",
        albumId: Long = 100L,
        durationMs: Long = 180_000L,
        trackNumber: Int = 1,
        year: Int = 2020,
        dateAddedSec: Long = 1_000L,
        sizeBytes: Long = 5_000_000L,
        mime: String? = "audio/mpeg",
    ) = LocalTrack(
        id = id,
        uri = "content://media/external/audio/media/$id",
        title = title,
        artist = artist,
        artistId = artistId,
        album = album,
        albumId = albumId,
        durationMs = durationMs,
        trackNumber = trackNumber,
        year = year,
        dateAddedSec = dateAddedSec,
        sizeBytes = sizeBytes,
        mime = mime,
    )

    @Test
    fun localTrack_discAndTrackSplitHandlesPackedAndPlainNumbers() {
        val packedDisc1 = track(1, trackNumber = 1003)
        assertEquals(1, packedDisc1.disc)
        assertEquals(3, packedDisc1.track)

        val packedDisc2 = track(2, trackNumber = 2012)
        assertEquals(2, packedDisc2.disc)
        assertEquals(12, packedDisc2.track)

        val plain = track(3, trackNumber = 7)
        assertEquals(1, plain.disc)
        assertEquals(7, plain.track)

        val zeroAndNegative = track(4, trackNumber = 0)
        assertEquals(1, zeroAndNegative.disc)
        assertEquals(0, zeroAndNegative.track)

        val negative = track(5, trackNumber = -4)
        assertEquals(1, negative.disc)
        assertEquals(0, negative.track)
    }

    @Test
    fun normalizeMeta_handlesUnknownAndBlankWithFallback() {
        assertEquals(MusicLibrary.UNKNOWN_ARTIST, MusicLibrary.normalizeMeta(null))
        assertEquals(MusicLibrary.UNKNOWN_ARTIST, MusicLibrary.normalizeMeta(""))
        assertEquals(MusicLibrary.UNKNOWN_ARTIST, MusicLibrary.normalizeMeta("   "))
        assertEquals(MusicLibrary.UNKNOWN_ARTIST, MusicLibrary.normalizeMeta("<unknown>"))
        assertEquals(MusicLibrary.UNKNOWN_ARTIST, MusicLibrary.normalizeMeta(" <UNKNOWN> "))
        assertEquals(MusicLibrary.UNKNOWN_ALBUM, MusicLibrary.normalizeMeta("<unknown>", MusicLibrary.UNKNOWN_ALBUM))
        assertEquals(MusicLibrary.UNKNOWN_ALBUM, MusicLibrary.normalizeMeta("  ", MusicLibrary.UNKNOWN_ALBUM))
        assertEquals("Miles Davis", MusicLibrary.normalizeMeta("  Miles Davis  "))
    }

    @Test
    fun normalize_foldsAccentsAndCollapsesWhitespace() {
        assertEquals("cafe deja", MusicLibrary.normalize("Café  Déjà"))
        assertEquals("hello world", MusicLibrary.normalize("  Hello \t  WORLD \n "))
        assertEquals("", MusicLibrary.normalize("   "))
    }

    @Test
    fun search_matchesTokensAcrossTitleArtistAlbumWithAccentsAndCase() {
        val t1 = track(1, title = "Blue in Green", artist = "Miles Davis", album = "Kind of Blue")
        val t2 = track(2, title = "Café Déjà Vu", artist = "Björk", album = "Homogenic")
        val t3 = track(3, title = "Midnight", artist = "Coltrane", album = "Blue Train")

        assertTrue(MusicLibrary.matches(t1, ""))
        assertTrue(MusicLibrary.matches(t1, "   "))
        assertTrue(MusicLibrary.matches(t1, "miles green kind"))
        assertTrue(MusicLibrary.matches(t2, "CAFE bjork homogenic"))
        assertFalse(MusicLibrary.matches(t1, "miles homogenic"))

        assertEquals(listOf(1L, 3L), MusicLibrary.search(listOf(t1, t2, t3), "BLUE").map { it.id })
        assertEquals(listOf(2L), MusicLibrary.search(listOf(t1, t2, t3), "vu bjork").map { it.id })
        assertEquals(listOf(1L, 2L, 3L), MusicLibrary.search(listOf(t1, t2, t3), "  ").map { it.id })
    }

    @Test
    fun sortTracks_coversEverySortModeUnknownLastAndIdTieBreak() {
        val t1 = track(1, title = "B Song", artist = "Zeta", album = "Beta", dateAddedSec = 200, durationMs = 100_000)
        val t2 = track(2, title = "À Song", artist = MusicLibrary.UNKNOWN_ARTIST, album = MusicLibrary.UNKNOWN_ALBUM, dateAddedSec = 200, durationMs = 300_000)
        val t3 = track(3, title = "a song", artist = "Alpha", album = "Alpha", dateAddedSec = 300, durationMs = 200_000)
        val t4 = track(4, title = "C Song", artist = "alpha", album = "Alpha", dateAddedSec = 100, durationMs = 300_000)
        val all = listOf(t1, t2, t3, t4)

        // TITLE: "a song" (2, 3 -> id 2 before 3), "b song" (1), "c song" (4)
        assertEquals(listOf(2L, 3L, 1L, 4L), MusicLibrary.sortTracks(all, TrackSort.TITLE).map { it.id })

        // ARTIST: Alpha/alpha (3 before 4), Zeta (1), Unknown artist last (2)
        assertEquals(listOf(3L, 4L, 1L, 2L), MusicLibrary.sortTracks(all, TrackSort.ARTIST).map { it.id })

        // ALBUM: Alpha (3 before 4), Beta (1), Unknown album last (2)
        assertEquals(listOf(3L, 4L, 1L, 2L), MusicLibrary.sortTracks(all, TrackSort.ALBUM).map { it.id })

        // RECENT: 300 (3), 200 (1 before 2), 100 (4)
        assertEquals(listOf(3L, 1L, 2L, 4L), MusicLibrary.sortTracks(all, TrackSort.RECENT).map { it.id })

        // DURATION: 300_000 (2 before 4), 200_000 (3), 100_000 (1)
        assertEquals(listOf(2L, 4L, 3L, 1L), MusicLibrary.sortTracks(all, TrackSort.DURATION).map { it.id })
    }

    @Test
    fun sortAlbums_coversEverySortModeUnknownLastAndIdTieBreak() {
        val a1 = MusicAlbum(1, title = "Beta", artist = "Zeta", year = 2020, trackCount = 5, durationMs = 500, latestAddedSec = 200, artworkTrackId = 1)
        val a2 = MusicAlbum(2, title = MusicLibrary.UNKNOWN_ALBUM, artist = MusicLibrary.UNKNOWN_ARTIST, year = 2022, trackCount = 2, durationMs = 200, latestAddedSec = 200, artworkTrackId = 2)
        val a3 = MusicAlbum(3, title = "Àlpha", artist = "Alpha", year = 2022, trackCount = 3, durationMs = 300, latestAddedSec = 300, artworkTrackId = 3)
        val a4 = MusicAlbum(4, title = "alpha", artist = "alpha", year = 2018, trackCount = 4, durationMs = 400, latestAddedSec = 100, artworkTrackId = 4)
        val all = listOf(a1, a2, a3, a4)

        assertEquals(listOf(3L, 4L, 1L, 2L), MusicLibrary.sortAlbums(all, AlbumSort.NAME).map { it.id })
        assertEquals(listOf(3L, 4L, 1L, 2L), MusicLibrary.sortAlbums(all, AlbumSort.ARTIST).map { it.id })
        assertEquals(listOf(2L, 3L, 1L, 4L), MusicLibrary.sortAlbums(all, AlbumSort.YEAR).map { it.id })
        assertEquals(listOf(3L, 1L, 2L, 4L), MusicLibrary.sortAlbums(all, AlbumSort.RECENT).map { it.id })
    }

    @Test
    fun sortArtists_coversNameUnknownLastTracksAndIdTieBreak() {
        val r1 = MusicArtist(1, name = "Zebra", albumCount = 1, trackCount = 5)
        val r2 = MusicArtist(2, name = MusicLibrary.UNKNOWN_ARTIST, albumCount = 1, trackCount = 10)
        val r3 = MusicArtist(3, name = "Àlpha", albumCount = 2, trackCount = 5)
        val r4 = MusicArtist(4, name = "alpha", albumCount = 1, trackCount = 2)
        val all = listOf(r1, r2, r3, r4)

        assertEquals(listOf(3L, 4L, 1L, 2L), MusicLibrary.sortArtists(all, ArtistSort.NAME).map { it.id })
        assertEquals(listOf(2L, 1L, 3L, 4L), MusicLibrary.sortArtists(all, ArtistSort.TRACKS).map { it.id })
    }

    @Test
    fun albums_groupsByAlbumIdAndResolvesVariousArtistsRule() {
        // Album 10: 3 distinct artists, max 1/3 (< 50%) -> Various artists
        val va1 = track(1, album = "Soundtrack", albumId = 10L, artist = "Artist A", artistId = 1L, durationMs = 100_000, year = 2021, dateAddedSec = 50, trackNumber = 2)
        val va2 = track(2, album = "Soundtrack", albumId = 10L, artist = "Artist B", artistId = 2L, durationMs = 200_000, year = 2022, dateAddedSec = 90, trackNumber = 1)
        val va3 = track(3, album = "Soundtrack", albumId = 10L, artist = "Artist C", artistId = 3L, durationMs = 150_000, year = 2020, dateAddedSec = 70, trackNumber = 3)

        // Album 20: 2 of 4 tracks by Main Artist (50%) -> Main Artist
        val maj1 = track(4, album = "Collab", albumId = 20L, artist = "Main Artist", artistId = 4L, durationMs = 100_000, year = 2019, dateAddedSec = 10)
        val maj2 = track(5, album = "Collab", albumId = 20L, artist = "Main Artist", artistId = 4L, durationMs = 100_000, year = 2019, dateAddedSec = 20)
        val maj3 = track(6, album = "Collab", albumId = 20L, artist = "Guest 1", artistId = 5L, durationMs = 100_000, year = 2019, dateAddedSec = 30)
        val maj4 = track(7, album = "Collab", albumId = 20L, artist = "Guest 2", artistId = 6L, durationMs = 100_000, year = 2019, dateAddedSec = 40)

        val albums = MusicLibrary.albums(listOf(va1, va2, va3, maj1, maj2, maj3, maj4))
        assertEquals(2, albums.size)

        val collab = albums[0]
        assertEquals(20L, collab.id)
        assertEquals("Collab", collab.title)
        assertEquals("Main Artist", collab.artist)
        assertEquals(4, collab.trackCount)
        assertEquals(400_000L, collab.durationMs)
        assertEquals(40L, collab.latestAddedSec)

        val soundtrack = albums[1]
        assertEquals(10L, soundtrack.id)
        assertEquals("Soundtrack", soundtrack.title)
        assertEquals(MusicLibrary.VARIOUS_ARTISTS, soundtrack.artist)
        assertEquals(2022, soundtrack.year)
        assertEquals(3, soundtrack.trackCount)
        assertEquals(450_000L, soundtrack.durationMs)
        assertEquals(90L, soundtrack.latestAddedSec)
        assertEquals(2L, soundtrack.artworkTrackId)
    }

    @Test
    fun artists_groupsByArtistIdCountsDistinctAlbumsAndTracks() {
        val tracks = listOf(
            track(1, artist = "Miles", artistId = 1L, album = "A", albumId = 10L),
            track(2, artist = "Miles", artistId = 1L, album = "A", albumId = 10L),
            track(3, artist = "Miles", artistId = 1L, album = "B", albumId = 20L),
            track(4, artist = MusicLibrary.UNKNOWN_ARTIST, artistId = 2L, album = "C", albumId = 30L),
        )

        val artists = MusicLibrary.artists(tracks)
        assertEquals(
            listOf(
                MusicArtist(id = 1L, name = "Miles", albumCount = 2, trackCount = 3),
                MusicArtist(id = 2L, name = MusicLibrary.UNKNOWN_ARTIST, albumCount = 1, trackCount = 1),
            ),
            artists,
        )
    }

    @Test
    fun albumTracks_ordersByDiscTrackAndTitle() {
        val tracks = listOf(
            track(1, albumId = 10L, trackNumber = 2001, title = "Disc 2 Track 1"),
            track(2, albumId = 10L, trackNumber = 1002, title = "Zeta"),
            track(3, albumId = 10L, trackNumber = 1002, title = "Alpha"),
            track(4, albumId = 10L, trackNumber = 1, title = "Disc 1 Track 1"),
            track(5, albumId = 99L, trackNumber = 1, title = "Other Album"),
        )

        assertEquals(
            listOf(4L, 3L, 2L, 1L),
            MusicLibrary.albumTracks(tracks, 10L).map { it.id },
        )
    }

    @Test
    fun artistTracks_ordersByAlbumYearAlbumDiscAndTrack() {
        val tracks = listOf(
            track(1, artistId = 7L, album = "Second", albumId = 20L, year = 2022, trackNumber = 1002),
            track(2, artistId = 7L, album = "Second", albumId = 20L, year = 2022, trackNumber = 1001),
            track(3, artistId = 7L, album = "First", albumId = 10L, year = 2020, trackNumber = 2001),
            track(4, artistId = 7L, album = "First", albumId = 10L, year = 2020, trackNumber = 1001),
            track(5, artistId = 7L, album = "Undated", albumId = 30L, year = 0, trackNumber = 1),
            track(6, artistId = 8L, album = "Other Artist", albumId = 40L, year = 2019, trackNumber = 1),
        )

        assertEquals(
            listOf(4L, 3L, 2L, 1L, 5L),
            MusicLibrary.artistTracks(tracks, 7L).map { it.id },
        )
    }

    @Test
    fun countText_formatsSingularAndPlural() {
        assertEquals("0 songs", MusicLibrary.countText(0, "song"))
        assertEquals("1 song", MusicLibrary.countText(1, "song"))
        assertEquals("12 songs", MusicLibrary.countText(12, "song"))
        assertEquals("1 album", MusicLibrary.countText(1, "album"))
        assertEquals("3 albums", MusicLibrary.countText(3, "album"))
    }

    @Test
    fun formatDuration_formatsZeroSecondsMinutesAndHours() {
        assertEquals("0:00", MusicLibrary.formatDuration(0L))
        assertEquals("0:00", MusicLibrary.formatDuration(-1_000L))
        assertEquals("0:59", MusicLibrary.formatDuration(59_000L))
        assertEquals("3:07", MusicLibrary.formatDuration(187_000L))
        assertEquals("1:02:05", MusicLibrary.formatDuration(3_725_000L))
    }

    @Test
    fun toQueueItem_andQueueTitle_preserveMusicQueueFieldsWithoutArtistSubtitle() {
        val t = track(
            id = 42L,
            title = "So What",
            artist = "Miles Davis",
            durationMs = 562_000L,
            mime = "audio/flac",
        )
        assertEquals("So What", MusicLibrary.queueTitle(t))

        val item = MusicLibrary.toQueueItem(t)
        assertEquals(0L, item.entryId)
        assertEquals(QueueKind.MUSIC, item.kind)
        assertEquals("content://media/external/audio/media/42", item.uri)
        assertEquals("So What", item.title)
        assertEquals("audio/flac", item.mime)
        assertEquals(562_000L, item.durationMs)
        assertEquals(42L, item.mediaId)
    }

    @Test
    fun sortEnums_fromNameFallsBackToFirstValue() {
        assertEquals(TrackSort.TITLE, TrackSort.fromName("TITLE"))
        assertEquals(TrackSort.DURATION, TrackSort.fromName("DURATION"))
        assertEquals(TrackSort.TITLE, TrackSort.fromName(null))
        assertEquals(TrackSort.TITLE, TrackSort.fromName("UNKNOWN"))

        assertEquals(AlbumSort.NAME, AlbumSort.fromName("NAME"))
        assertEquals(AlbumSort.YEAR, AlbumSort.fromName("YEAR"))
        assertEquals(AlbumSort.NAME, AlbumSort.fromName(null))
        assertEquals(AlbumSort.NAME, AlbumSort.fromName("UNKNOWN"))

        assertEquals(ArtistSort.NAME, ArtistSort.fromName("NAME"))
        assertEquals(ArtistSort.TRACKS, ArtistSort.fromName("TRACKS"))
        assertEquals(ArtistSort.NAME, ArtistSort.fromName(null))
        assertEquals(ArtistSort.NAME, ArtistSort.fromName("UNKNOWN"))
    }
}
