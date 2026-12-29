package com.zinccast.app.core

import com.zinccast.app.model.LocalVideo
import java.text.Normalizer
import java.util.Locale

enum class VideoSort(val label: String) {
    RECENT("Recently added"),
    NAME("Name"),
    SIZE("Largest first"),
    DURATION("Longest first"),
}

data class VideoFolder(val key: String, val name: String, val count: Int)

/** Pure search, folder grouping, sorting and badge helpers for the Videos destination. */
object VideoLibrary {
    /** Longest a burst of MediaStore changes can postpone the Videos rescan (DL-13). */
    const val RESCAN_MAX_WAIT_MS = 3_000L

    /**
     * Debounce delay for a MediaStore change at [now] in a burst that began at [burstStart]:
     * [debounceMs], but never past [burstStart] + [maxWaitMs].
     */
    fun rescanDelay(now: Long, burstStart: Long, debounceMs: Long, maxWaitMs: Long): Long =
        debounceMs.coerceAtMost((burstStart + maxWaitMs - now).coerceAtLeast(0L))

    /** Label for videos without a folder ("Other" collided with a real folder of that name, DL-14). */
    const val OTHER_FOLDER = "No folder"
    const val NO_FOLDER_KEY = "\u0000other"

    private val COMBINING_MARKS = Regex("\\p{M}+")
    private val WHITESPACE = Regex("\\s+")

    fun normalize(s: String): String {
        val nfkd = Normalizer.normalize(s, Normalizer.Form.NFKD)
        val stripped = COMBINING_MARKS.replace(nfkd, "")
        return WHITESPACE.replace(stripped.lowercase(Locale.ROOT), " ").trim()
    }

    fun folderOf(v: LocalVideo): String = v.folder.trim().ifEmpty { OTHER_FOLDER }

    fun folderKeyOf(v: LocalVideo): String =
        v.bucketId.ifBlank { v.folder.trim().ifEmpty { NO_FOLDER_KEY } }

    fun matches(normTitle: String, query: String): Boolean {
        val tokens = queryTokens(query)
        if (tokens.isEmpty()) return true
        return matchesTokens(normTitle, tokens)
    }

    private fun queryTokens(query: String): List<String> {
        val nq = normalize(query)
        return if (nq.isEmpty()) emptyList() else nq.split(' ')
    }

    private fun matchesTokens(normTitle: String, tokens: List<String>): Boolean =
        tokens.all { token -> token in normTitle }

    fun sort(list: List<LocalVideo>, sort: VideoSort): List<LocalVideo> {
        if (list.size <= 1) return list.toList()
        return sortWithNormTitles(
            list.map { it to if (sort == VideoSort.NAME) normalize(it.title) else "" },
            sort,
        )
    }

    private fun sortWithNormTitles(
        items: List<Pair<LocalVideo, String>>,
        sort: VideoSort,
    ): List<LocalVideo> {
        if (items.size <= 1) return items.map { it.first }
        val comparator: Comparator<Pair<LocalVideo, String>> = when (sort) {
            VideoSort.RECENT -> compareByDescending<Pair<LocalVideo, String>> { it.first.dateModifiedSec }
                .thenByDescending { it.first.id }
            VideoSort.NAME -> compareBy<Pair<LocalVideo, String>, String>(NaturalOrder) { it.second }
                .thenByDescending { it.first.id }
            VideoSort.SIZE -> compareByDescending<Pair<LocalVideo, String>> { it.first.sizeBytes }
                .thenByDescending { it.first.id }
            VideoSort.DURATION -> compareByDescending<Pair<LocalVideo, String>> { it.first.durationMs }
                .thenByDescending { it.first.id }
        }
        return items.sortedWith(comparator).map { it.first }
    }

    fun folders(list: List<LocalVideo>): List<VideoFolder> {
        if (list.isEmpty()) return emptyList()
        val counts = LinkedHashMap<String, Int>()
        val names = HashMap<String, String>()
        for (v in list) {
            val key = folderKeyOf(v)
            counts[key] = (counts[key] ?: 0) + 1
            val currentName = names[key]
            if (currentName == null || (currentName == OTHER_FOLDER && v.folder.isNotBlank())) {
                names[key] = folderOf(v)
            }
        }
        return counts.entries
            .map { (key, count) -> VideoFolder(key, names.getValue(key), count) }
            .sortedWith(
                compareBy<VideoFolder> { it.key == NO_FOLDER_KEY }
                    .thenBy(NaturalOrder) { normalize(it.name) }
                    .thenBy { it.name }
                    .thenBy { it.key }
            )
    }

    fun apply(list: List<LocalVideo>, query: String, folder: String?, sort: VideoSort): List<LocalVideo> {
        val folderFiltered = if (folder == null) list else list.filter { folderKeyOf(it) == folder }
        if (folderFiltered.isEmpty()) return emptyList()

        val tokens = queryTokens(query)
        val needNormTitle = tokens.isNotEmpty() || sort == VideoSort.NAME
        val matched = ArrayList<Pair<LocalVideo, String>>(folderFiltered.size)
        for (v in folderFiltered) {
            val normTitle = if (needNormTitle) normalize(v.title) else ""
            if (tokens.isNotEmpty() && !matchesTokens(normTitle, tokens)) continue
            matched.add(v to normTitle)
        }
        return sortWithNormTitles(matched, sort)
    }

    /**
     * [v] and what follows it in its folder, by name, whatever order the list shows: the episodes
     * of a series. Just [v] if nothing follows.
     */
    fun folderFrom(list: List<LocalVideo>, v: LocalVideo): List<LocalVideo> {
        val folder = folderKeyOf(v)
        val all = sort(list.filter { folderKeyOf(it) == folder }, VideoSort.NAME)
        return all.dropWhile { it.id != v.id }.ifEmpty { listOf(v) }
    }

    fun countText(shown: Int, total: Int): String = when {
        total <= 0 -> ""
        shown == total -> if (total == 1) "1 video" else "$total videos"
        else -> "$shown of $total videos"
    }

    fun resolutionBadge(width: Int, height: Int): String? {
        if (width <= 0 || height <= 0) return null
        val shortSide = minOf(width, height)
        return when {
            shortSide >= 2160 -> "4K"
            shortSide >= 1080 -> "1080p"
            shortSide >= 720 -> "720p"
            else -> null
        }
    }

    fun sortFromName(name: String?): VideoSort =
        VideoSort.entries.firstOrNull { it.name == name } ?: VideoSort.RECENT
}
