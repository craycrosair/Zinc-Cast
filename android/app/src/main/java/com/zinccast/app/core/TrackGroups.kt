package com.zinccast.app.core

import java.util.Locale

/**
 * How a film's sounds and subtitles are listed. A few are one plain list. Of many, the one in use
 * and the languages of this phone come first ("Yours"), then all of them by language. Pure.
 */
object TrackGroups {
    /** Up to this many are seen at a glance. */
    const val FEW = 7

    data class Shown<T>(val yours: List<T>, val all: List<T>) {
        val isPlain: Boolean get() = yours.isEmpty()
    }

    fun <T> arrange(items: List<T>, title: (T) -> String, selected: (T) -> Boolean, spoken: Set<String>): Shown<T> {
        if (items.size <= FEW) return Shown(emptyList(), items)
        val mine = spoken.mapTo(HashSet()) { it.lowercase(Locale.ROOT) }
        val yours = items.filter { selected(it) || language(title(it)).lowercase(Locale.ROOT) in mine }.sortedByDescending(selected)
        return Shown(yours, items.sortedBy { language(title(it)).lowercase(Locale.ROOT) })
    }

    /** Those with every word of [words] in what is said about them. */
    fun <T> find(items: List<T>, words: String, text: (T) -> String): List<T> {
        val wanted = VideoLibrary.normalize(words).split(' ').filter { it.isNotEmpty() }
        return items.filter { i -> VideoLibrary.normalize(text(i)).let { t -> wanted.all(t::contains) } }
    }

    /** "English" of "English, hard of hearing", "English (UK)" and "English · Stereo". */
    fun language(title: String): String = title.split(',', '(', '·', '[', '|').first().substringBefore(" - ").trim()

    /** The names of [locales]' languages, in English and in themselves. */
    fun spoken(locales: List<Locale>): Set<String> = locales.flatMapTo(LinkedHashSet()) {
        listOf(it.getDisplayLanguage(Locale.ENGLISH), it.getDisplayLanguage(it), it.displayLanguage)
    }
}
