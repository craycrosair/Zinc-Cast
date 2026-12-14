package com.zinccast.app.core

import com.zinccast.app.core.queue.QueueItem
import com.zinccast.app.core.queue.QueueKind
import java.text.Normalizer
import java.util.Locale

/** A local audio track scanned from MediaStore. */
data class LocalTrack(
    val id: Long,
    val uri: String,
    val title: String,
    val artist: String,
    val artistId: Long,
    val album: String,
    val albumId: Long,
    val durationMs: Long,
    val trackNumber: Int,
    val year: Int,
    val dateAddedSec: Long,
    val sizeBytes: Long,
    val mime: String?,
) {
    /** 1-based disc number decoded from MediaStore TRACK (e.g. 1003 -> disc 1). */
    val disc: Int
        get() = if (trackNumber >= 1000) trackNumber / 1000 else 1

    /** Track number within [disc] decoded from MediaStore TRACK (e.g. 1003 -> track 3). */
    val track: Int
        get() = if (trackNumber >= 1000) trackNumber % 1000 else trackNumber.coerceAtLeast(0)
}

/** Aggregated album view derived from [LocalTrack] items. */
data class MusicAlbum(
    val id: Long,
    val title: String,
    val artist: String,
    val year: Int,
    val trackCount: Int,
    val durationMs: Long,
    val latestAddedSec: Long,
    val artworkTrackId: Long,
)

/** Aggregated artist view derived from [LocalTrack] items. */
data class MusicArtist(
    val id: Long,
    val name: String,
    val albumCount: Int,
    val trackCount: Int,
)

enum class TrackSort(val label: String) {
    TITLE("Title"),
    ARTIST("Artist"),
    ALBUM("Album"),
    RECENT("Recently added"),
    DURATION("Longest first");

    companion object {
        fun fromName(name: String?): TrackSort =
            entries.firstOrNull { it.name == name } ?: TITLE
    }
}

enum class AlbumSort(val label: String) {
    NAME("Name"),
    ARTIST("Artist"),
    YEAR("Newest first"),
    RECENT("Recently added");

    companion object {
        fun fromName(name: String?): AlbumSort =
            entries.firstOrNull { it.name == name } ?: NAME
    }
}

enum class ArtistSort(val label: String) {
    NAME("Name"),
    TRACKS("Most tracks");

    companion object {
        fun fromName(name: String?): ArtistSort =
            entries.firstOrNull { it.name == name } ?: NAME
    }
}

/** Pure model helpers for searching, sorting, grouping and formatting local music. */
object MusicLibrary {
    const val UNKNOWN_ARTIST = "Unknown artist"
    const val UNKNOWN_ALBUM = "Unknown album"
    const val VARIOUS_ARTISTS = "Various artists"

    private val COMBINING_MARKS = Regex("\\p{M}+")
    private val WHITESPACE = Regex("\\s+")

    /** Normalizes MediaStore metadata strings, turning blanks and "<unknown>" into [fallback]. */
    fun normalizeMeta(s: String?, fallback: String = UNKNOWN_ARTIST): String {
        val trimmed = s?.trim().orEmpty()
        if (trimmed.isEmpty() || trimmed.equals("<unknown>", ignoreCase = true)) {
            return fallback
        }
        return trimmed
    }

    /** NFKD accent-folds, lowercases with ROOT locale, and collapses whitespace. */
    fun normalize(s: String): String {
        val nfkd = Normalizer.normalize(s, Normalizer.Form.NFKD)
        val stripped = COMBINING_MARKS.replace(nfkd, "")
        return WHITESPACE.replace(stripped.lowercase(Locale.ROOT), " ").trim()
    }

    /** True when every whitespace-separated token in [query] matches [t]'s title, artist, or album. */
    fun matches(t: LocalTrack, query: String): Boolean {
        val tokens = queryTokens(query)
        if (tokens.isEmpty()) return true
        return matchesTokens(t, tokens)
    }

    fun search(list: List<LocalTrack>, query: String): List<LocalTrack> {
        val tokens = queryTokens(query)
        if (tokens.isEmpty()) return list.toList()
        return list.filter { matchesTokens(it, tokens) }
    }

    fun sortTracks(list: List<LocalTrack>, sort: TrackSort): List<LocalTrack> {
        if (list.size <= 1) return list.toList()
        val comparator: Comparator<LocalTrack> = when (sort) {
            TrackSort.TITLE -> compareBy<LocalTrack> { normalize(it.title) }
                .thenBy { it.id }
            TrackSort.ARTIST -> compareBy<LocalTrack> { isUnknown(it.artist, UNKNOWN_ARTIST) }
                .thenBy { normalize(it.artist) }
                .thenBy { it.id }
            TrackSort.ALBUM -> compareBy<LocalTrack> { isUnknown(it.album, UNKNOWN_ALBUM) }
                .thenBy { normalize(it.album) }
                .thenBy { it.id }
            TrackSort.RECENT -> compareByDescending<LocalTrack> { it.dateAddedSec }
                .thenBy { it.id }
            TrackSort.DURATION -> compareByDescending<LocalTrack> { it.durationMs }
                .thenBy { it.id }
        }
        return list.sortedWith(comparator)
    }

    fun sortAlbums(list: List<MusicAlbum>, sort: AlbumSort): List<MusicAlbum> {
        if (list.size <= 1) return list.toList()
        val comparator: Comparator<MusicAlbum> = when (sort) {
            AlbumSort.NAME -> compareBy<MusicAlbum> { isUnknown(it.title, UNKNOWN_ALBUM) }
                .thenBy { normalize(it.title) }
                .thenBy { it.id }
            AlbumSort.ARTIST -> compareBy<MusicAlbum> { isUnknown(it.artist, UNKNOWN_ARTIST) }
                .thenBy { normalize(it.artist) }
                .thenBy { it.id }
            AlbumSort.YEAR -> compareByDescending<MusicAlbum> { it.year }
                .thenBy { it.id }
            AlbumSort.RECENT -> compareByDescending<MusicAlbum> { it.latestAddedSec }
                .thenBy { it.id }
        }
        return list.sortedWith(comparator)
    }

    fun sortArtists(list: List<MusicArtist>, sort: ArtistSort): List<MusicArtist> {
        if (list.size <= 1) return list.toList()
        val comparator: Comparator<MusicArtist> = when (sort) {
            ArtistSort.NAME -> compareBy<MusicArtist> { isUnknown(it.name, UNKNOWN_ARTIST) }
                .thenBy { normalize(it.name) }
                .thenBy { it.id }
            ArtistSort.TRACKS -> compareByDescending<MusicArtist> { it.trackCount }
                .thenBy { it.id }
        }
        return list.sortedWith(comparator)
    }

    fun albums(tracks: List<LocalTrack>): List<MusicAlbum> {
        if (tracks.isEmpty()) return emptyList()
        val grouped = tracks.groupBy { it.albumId }
        val result = ArrayList<MusicAlbum>(grouped.size)
        for ((albumId, group) in grouped) {
            val title = mostCommonLabel(group.map { normalizeMeta(it.album, UNKNOWN_ALBUM) }, UNKNOWN_ALBUM)
            val artist = resolveAlbumArtist(group)
            val year = group.maxOf { it.year.coerceAtLeast(0) }
            val durationMs = group.sumOf { it.durationMs.coerceAtLeast(0L) }
            val latestAddedSec = group.maxOf { it.dateAddedSec }
            val artworkTrackId = group.minWith(
                compareBy<LocalTrack> { it.disc }.thenBy { it.track }.thenBy { it.id }
            ).id
            result.add(
                MusicAlbum(
                    id = albumId,
                    title = title,
                    artist = artist,
                    year = year,
                    trackCount = group.size,
                    durationMs = durationMs,
                    latestAddedSec = latestAddedSec,
                    artworkTrackId = artworkTrackId,
                )
            )
        }
        return sortAlbums(result, AlbumSort.NAME)
    }

    fun artists(tracks: List<LocalTrack>): List<MusicArtist> {
        if (tracks.isEmpty()) return emptyList()
        val grouped = tracks.groupBy { it.artistId }
        val result = ArrayList<MusicArtist>(grouped.size)
        for ((artistId, group) in grouped) {
            val name = mostCommonLabel(group.map { normalizeMeta(it.artist, UNKNOWN_ARTIST) }, UNKNOWN_ARTIST)
            val albumCount = group.map { it.albumId }.distinct().size
            result.add(
                MusicArtist(
                    id = artistId,
                    name = name,
                    albumCount = albumCount,
                    trackCount = group.size,
                )
            )
        }
        return sortArtists(result, ArtistSort.NAME)
    }

    fun albumTracks(tracks: List<LocalTrack>, albumId: Long): List<LocalTrack> =
        tracks.filter { it.albumId == albumId }
            .sortedWith(
                compareBy<LocalTrack> { it.disc }
                    .thenBy { it.track }
                    .thenBy { normalize(it.title) }
                    .thenBy { it.id }
            )

    fun artistTracks(tracks: List<LocalTrack>, artistId: Long): List<LocalTrack> {
        val filtered = tracks.filter { it.artistId == artistId }
        if (filtered.size <= 1) return filtered
        val albumYears = filtered.groupBy { it.albumId }
            .mapValues { (_, group) -> group.maxOf { it.year.coerceAtLeast(0) } }
        return filtered.sortedWith(
            compareBy<LocalTrack> { (albumYears[it.albumId] ?: 0) <= 0 }
                .thenBy { albumYears[it.albumId] ?: 0 }
                .thenBy { isUnknown(it.album, UNKNOWN_ALBUM) }
                .thenBy { normalize(it.album) }
                .thenBy { it.albumId }
                .thenBy { it.disc }
                .thenBy { it.track }
                .thenBy { normalize(it.title) }
                .thenBy { it.id }
        )
    }

    fun countText(n: Int, noun: String): String {
        val count = n.coerceAtLeast(0)
        return if (count == 1) "1 $noun" else "$count ${noun}s"
    }

    fun formatDuration(ms: Long): String {
        val totalSec = (ms / 1000L).coerceAtLeast(0L)
        val hours = totalSec / 3600L
        val minutes = (totalSec % 3600L) / 60L
        val seconds = totalSec % 60L
        return if (hours > 0L) {
            String.format(Locale.ROOT, "%d:%02d:%02d", hours, minutes, seconds)
        } else {
            String.format(Locale.ROOT, "%d:%02d", minutes, seconds)
        }
    }

    fun queueTitle(t: LocalTrack): String = t.title.trim().ifEmpty { "Untitled" }

    fun toQueueItem(t: LocalTrack): QueueItem = QueueItem(
        entryId = 0L,
        kind = QueueKind.MUSIC,
        uri = t.uri,
        title = queueTitle(t),
        mime = t.mime,
        durationMs = t.durationMs.coerceAtLeast(0L),
        mediaId = t.id,
    )

    private fun queryTokens(query: String): List<String> {
        val normalized = normalize(query)
        return if (normalized.isEmpty()) emptyList() else normalized.split(' ')
    }

    private fun matchesTokens(t: LocalTrack, tokens: List<String>): Boolean {
        val normTitle = normalize(t.title)
        val normArtist = normalize(t.artist)
        val normAlbum = normalize(t.album)
        return tokens.all { token ->
            token in normTitle || token in normArtist || token in normAlbum
        }
    }

    private fun isUnknown(value: String, unknownLabel: String): Boolean {
        val trimmed = value.trim()
        return trimmed.isEmpty() ||
            trimmed.equals("<unknown>", ignoreCase = true) ||
            trimmed == unknownLabel
    }

    private fun resolveAlbumArtist(group: List<LocalTrack>): String {
        val counts = LinkedHashMap<String, Int>()
        for (track in group) {
            val artist = normalizeMeta(track.artist, UNKNOWN_ARTIST)
            counts[artist] = (counts[artist] ?: 0) + 1
        }
        val maxCount = counts.values.maxOrNull() ?: 0
        if (counts.size > 1 && maxCount * 2 < group.size) {
            return VARIOUS_ARTISTS
        }
        return counts.entries
            .sortedWith(
                compareByDescending<Map.Entry<String, Int>> { it.value }
                    .thenBy { isUnknown(it.key, UNKNOWN_ARTIST) }
                    .thenBy { normalize(it.key) }
            )
            .firstOrNull()
            ?.key ?: UNKNOWN_ARTIST
    }

    private fun mostCommonLabel(values: List<String>, unknownLabel: String): String {
        val counts = LinkedHashMap<String, Int>()
        for (value in values) {
            counts[value] = (counts[value] ?: 0) + 1
        }
        return counts.entries
            .sortedWith(
                compareByDescending<Map.Entry<String, Int>> { it.value }
                    .thenBy { isUnknown(it.key, unknownLabel) }
                    .thenBy { normalize(it.key) }
            )
            .firstOrNull()
            ?.key ?: unknownLabel
    }
}
