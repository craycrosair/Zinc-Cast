package com.zinccast.app.core

import com.zinccast.app.model.LocalVideo
import kotlin.coroutines.cancellation.CancellationException

/**
 * One search over what the app has: videos, channels and songs. Nothing typed leaves the phone.
 * The three are searched one by one, so that the few videos and songs don't wait for a million
 * channels. Every word has to be found; names that begin with the search come first. Pure.
 */
class AppSearch(query: String) {
    private val whole = VideoLibrary.normalize(query)
    private val words = if (whole.isEmpty()) emptyList() else whole.split(' ')
    private val plain = whole.all { it < '\u0080' }

    val isBlank: Boolean get() = words.isEmpty()

    fun videos(all: List<LocalVideo>, max: Int = MAX, isActive: () -> Boolean = { true }): List<LocalVideo> =
        best(all.asSequence(), max, isActive) { rank(it.title) }

    fun songs(all: List<LocalTrack>, max: Int = MAX, isActive: () -> Boolean = { true }): List<LocalTrack> =
        best(all.asSequence(), max, isActive) { t ->
            rank(t.title).takeIf { it != NONE }
                ?: if (words.isNotEmpty() && MusicLibrary.matches(t, whole)) INSIDE else NONE
        }

    /**
     * Channels by name, a stream that is in several playlists once. [playlists] is read one after
     * the other, and no further than needed.
     */
    fun channels(
        playlists: Sequence<List<LiveChannel>>,
        max: Int = MAX,
        isActive: () -> Boolean = { true },
    ): List<LiveChannel> {
        val seen = HashSet<String>()
        return best(playlists.flatten(), max, isActive) { c ->
            rank(c.name).takeIf { it != NONE && seen.add(c.streamUrl) } ?: NONE
        }
    }

    private fun <T> best(all: Sequence<T>, max: Int, isActive: () -> Boolean, rank: (T) -> Int): List<T> {
        if (isBlank || max <= 0) return emptyList()
        val found = List(NONE) { ArrayList<T>() }
        for ((i, item) in all.withIndex()) {
            if (i and 1023 == 0 && !isActive()) throw CancellationException("AppSearch cancelled")
            val r = rank(item)
            if (r != NONE && found[r].size < max) found[r].add(item)
            if (found[STARTS].size == max) break // nothing better can come
        }
        return found.flatten().take(max)
    }

    private fun rank(name: String): Int {
        if (words.isEmpty()) return NONE
        // Folding accents is slow for a million names, and plain ones have none.
        val isPlain = name.all { it < '\u0080' }
        if (isPlain && !plain) return NONE
        val text = if (isPlain) name else VideoLibrary.normalize(name)
        if (text.startsWith(whole, ignoreCase = true)) return STARTS
        var allBegin = true
        for (w in words) {
            var at = text.indexOf(w, ignoreCase = true)
            if (at < 0) return NONE
            while (at > 0 && text[at - 1].isLetterOrDigit()) at = text.indexOf(w, at + 1, ignoreCase = true)
            if (at < 0) allBegin = false
        }
        return if (allBegin) WORDS else INSIDE
    }

    companion object {
        const val MAX = 30
        private const val STARTS = 0
        private const val WORDS = 1
        private const val INSIDE = 2
        private const val NONE = 3
    }
}
