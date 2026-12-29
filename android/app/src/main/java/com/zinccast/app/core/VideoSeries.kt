package com.zinccast.app.core

import com.zinccast.app.model.LocalVideo
import java.text.Normalizer
import java.util.Locale

/** One episode on this phone. [season] is null if its name says none. */
data class Episode(val video: LocalVideo, val season: Int?, val number: Int) {
    /** "S3 E13", or "Episode 13" without a season: short enough to stay readable beside a cut name. */
    val label: String get() = if (season != null) "S$season E$number" else "Episode $number"
}

/** Episodes of one name, in order. The same episode can be there twice, as two files. */
data class Series(val key: String, val title: String, val episodes: List<Episode>) {
    fun episodeOf(uri: String): Episode? = episodes.firstOrNull { it.video.uri == uri }

    /** What comes after [e]; another copy of [e] doesn't. */
    fun next(e: Episode): Episode? = episodes.firstOrNull { VideoSeries.ORDER.compare(it, e) > 0 }

    /** [e] and what follows it, each episode once: the queue that plays on by itself. */
    fun from(e: Episode): List<Episode> = generateSequence(e, ::next).toList()
}

/** Series among the videos on this phone, by their file names alone. Pure. */
object VideoSeries {
    data class Library(val series: List<Series>, val others: List<LocalVideo>) {
        private val byUri = series.flatMap { s -> s.episodes.map { it.video.uri to s } }.toMap()
        fun seriesOf(uri: String): Series? = byUri[uri]
    }

    /**
     * What a file name says. [follows]: the title comes after the number, where "S01E02 Pilot" has
     * the name of the episode; not in doubt if the number is in brackets ("[S3-E13] Title").
     */
    data class Name(val title: String, val season: Int?, val number: Int, val follows: Boolean = false)

    /** A name without a season comes with the first one. */
    val ORDER: Comparator<Episode> = compareBy<Episode> { it.season ?: 1 }.thenBy { it.number }

    private val SEASON_EPISODE = listOf(
        Regex("(?<![\\p{L}\\p{N}])s(\\d{1,2})[\\s.\\-]*(?:episode|ep|e)[\\s.\\-]*(\\d{1,4})(?!\\d)", RegexOption.IGNORE_CASE),
        Regex("(?<![\\p{L}\\p{N}])season[\\s.\\-]*(\\d{1,2})[\\s.,\\-]*(?:episode|ep|e)[\\s.\\-]*(\\d{1,4})(?!\\d)", RegexOption.IGNORE_CASE),
        Regex("(?<![\\p{L}\\p{N}])(\\d{1,2})x(\\d{2,3})(?![\\p{L}\\p{N}])", RegexOption.IGNORE_CASE),
    )
    private val EPISODE = listOf(
        Regex("(?<![\\p{L}\\p{N}])(?:episode|ep)[\\s.#\\-]*(\\d{1,4})(?!\\d)", RegexOption.IGNORE_CASE),
        Regex("(?<![\\p{L}\\p{N}])e(\\d{2,4})(?![\\p{L}\\p{N}])", RegexOption.IGNORE_CASE),
        // "Title - 04 [1080p]"
        Regex("(?<=\\S)\\s+-\\s+(\\d{1,4})(?:v\\d)?(?=\\s*(?:[\\[(]|$))"),
    )
    private val SEASON_AT_END = Regex("(?:^|[\\s\\-(]+)(?:season\\s*|s)(\\d{1,2})\\)?$", RegexOption.IGNORE_CASE)
    private val HANDLE = Regex("@[\\w.]+")
    private val IN_BRACKETS = Regex("\\[[^\\]]*]|【[^】]*】")

    /** Where the name ends and the file's qualities begin. */
    private val QUALITY = Regex(
        "(?<![\\p{L}\\p{N}])(?:\\d{3,4}[pi]|[248]k|uhd|hdr10|hdr|web[\\s.\\-]?dl|web[\\s.\\-]?rip|blu[\\s.\\-]?ray|" +
            "b[dr]rip|hdtv|dvdrip|x26[45]|h[\\s.]?26[45]|hevc|10bit)(?![\\p{L}\\p{N}]).*$",
        RegexOption.IGNORE_CASE,
    )
    private val SPACES = Regex("\\s+")
    private val NOT_LETTERS = Regex("[^\\p{L}\\p{M}\\p{N}]+")

    /** Folders that hold all sorts of things: their name is no series. */
    private val GENERAL_FOLDERS = setOf(
        "", "download", "downloads", "telegram", "telegram video", "movies", "movie", "films", "video", "videos",
        "whatsapp video", "camera", "dcim", "series", "tv", "tv shows", "shows", "anime",
    )

    fun parse(fileName: String): Name? =
        // A channel's handle is no title, but the number can hang on it.
        parseReadable(readable(fileName.replace(HANDLE, " "))) ?: parseReadable(readable(fileName))

    private fun parseReadable(name: String): Name? {
        for (r in SEASON_EPISODE) r.find(name)?.let {
            return named(name, it, it.groupValues[1].toInt(), it.groupValues[2].toInt())
        }
        for (r in EPISODE) r.find(name)?.let {
            val number = it.groupValues[1].toInt()
            // "Trip - 2024" and "Clip - 1080" are no episodes.
            if (r !== EPISODE.last() || (number !in 1900..2099 && number !in setOf(480, 720, 1080, 1440, 2160))) {
                return named(name, it, null, number)
            }
        }
        return null
    }

    private fun named(name: String, found: MatchResult, season: Int?, number: Int): Name {
        val before = name.substring(0, found.range.first)
        val after = name.substring(found.range.last + 1)
        var title = tidy(before)
        if (title.isEmpty()) {
            val inBrackets = after.startsWith("]")
            return Name(tidy(after.removePrefix("]")), season, number, follows = !inBrackets)
        }
        var inSeason = season
        if (inSeason == null) SEASON_AT_END.find(title)?.let {
            inSeason = it.groupValues[1].toInt()
            title = title.substring(0, it.range.first)
        }
        return Name(title, inSeason, number)
    }

    /** "Some.Title.S01E02" and "Some_Title_S01E02" with spaces. */
    private fun readable(s: String): String {
        val spaced = s.replace('_', ' ')
        return if (' ' in spaced.trim()) spaced else spaced.replace('.', ' ')
    }

    private fun tidy(part: String): String = part
        .replace(IN_BRACKETS, " ").replace(QUALITY, " ").replace(SPACES, " ")
        .trimStart { !it.isLetterOrDigit() }.trimEnd { !it.isLetterOrDigit() && it !in ")!?" }

    private fun keyOf(title: String): String =
        NOT_LETTERS.replace(Normalizer.normalize(title, Normalizer.Form.NFKC).lowercase(Locale.ROOT), "")

    /**
     * Two or more different episodes of one name make a series, in whatever folders they are;
     * every other video stays as it is. Series come newest file first, [Library.others] in the
     * order of [videos].
     */
    fun group(videos: List<LocalVideo>): Library {
        val named = videos.mapNotNull { v -> parse(v.title)?.let { Entry(it, Episode(v, it.season, it.number)) } }
        val byTitle = series(named.filter { it.name.title.isNotEmpty() }, { keyOf(it.name.title) }, { it.name.title })
        val done = byTitle.uris()
        // "S01E01 Pilot", "S01E02 The Trip": only the folder says which series it is.
        val byFolder = series(
            named.filter { it.episode.video.uri !in done && (it.name.follows || it.name.title.isEmpty()) && it.folder() != null },
            { "folder " + VideoLibrary.folderKeyOf(it.episode.video) },
            { it.folder()!! },
        )
        val all = (byTitle + byFolder).sortedByDescending { s -> s.episodes.maxOf { it.video.dateModifiedSec } }
        val grouped = all.uris()
        return Library(all, videos.filterNot { it.uri in grouped })
    }

    /**
     * [items] for a grid of [columns], where [wide] ones take a whole row: such a row waits until the one
     * before it is full, so that it leaves no hole. The order stays otherwise.
     */
    fun <T> withoutHoles(items: List<T>, columns: Int, wide: (T) -> Boolean): List<T> {
        val out = ArrayList<T>(items.size)
        val waiting = ArrayList<T>()
        var filled = 0
        for (item in items) {
            if (wide(item)) { if (filled == 0) out += item else waiting += item; continue }
            out += item
            filled = (filled + 1) % columns
            if (filled == 0) { out += waiting; waiting.clear() }
        }
        return out + waiting
    }

    private class Entry(val name: Name, val episode: Episode) {
        fun folder(): String? =
            episode.video.folder.trim().takeIf { it.lowercase(Locale.ROOT) !in GENERAL_FOLDERS }
    }

    private fun series(entries: List<Entry>, key: (Entry) -> String, title: (Entry) -> String): List<Series> =
        entries.groupBy(key).mapNotNull { (k, of) ->
            val episodes = of.map { it.episode }.sortedWith(ORDER.thenByDescending { it.video.id })
            if (k.isEmpty() || ORDER.compare(episodes.first(), episodes.last()) == 0) return@mapNotNull null
            // The spelling most of the files have.
            Series(k, of.groupingBy(title).eachCount().maxBy { it.value }.key, episodes)
        }

    private fun List<Series>.uris() = flatMapTo(HashSet()) { s -> s.episodes.map { it.video.uri } }
}
