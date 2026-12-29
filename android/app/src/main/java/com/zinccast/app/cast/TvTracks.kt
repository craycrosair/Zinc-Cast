package com.zinccast.app.cast

import com.zinccast.app.cast.FilmTracks.Film
import com.zinccast.app.cast.FilmTracks.Track
import com.zinccast.app.player.ItemMemory
import com.zinccast.app.player.SubtitleChoice
import com.zinccast.app.player.TrackOptions.sameLanguage

/**
 * Which of a film's tracks go to the TV: what was chosen from the remote, or else what the phone's
 * player remembers of this film, or else the language chosen last for any video. Both are the same
 * memory, and the player and [FilmTracks] know a track by the same number. Pure.
 */
object TvTracks {
    /** Null: nothing was chosen that this film has, so the TV picks as it always did. */
    fun sound(film: Film, item: ItemMemory?, preferred: List<String>): Track? {
        if (item?.audioId == ItemMemory.BY_TV) return null
        film.sounds.firstOrNull { "${it.number}" == item?.audioId && (item.audioLanguage == null || sameLanguage(it.language, item.audioLanguage)) }?.let { return it }
        return (listOfNotNull(item?.audioLanguage) + preferred)
            .firstNotNullOfOrNull { want -> film.sounds.firstOrNull { sameLanguage(it.language, want) } }
    }

    /** The chosen one of the file's own subtitles; null if there is none, they are off or a file is used. */
    fun subtitle(film: Film, item: ItemMemory?, preferred: String?): Track? = when (val choice = item?.subtitle) {
        SubtitleChoice.Off, is SubtitleChoice.Imported -> null
        is SubtitleChoice.Embedded -> {
            fun fits(t: Track) = choice.language == null || sameLanguage(t.language, choice.language)
            film.subtitles.firstOrNull { "${it.number}" == item.textId && fits(it) }
                ?: film.subtitles.firstOrNull { it.title == choice.label && fits(it) }
                ?: film.subtitles.firstOrNull { sameLanguage(it.language, choice.language) }
        }
        null -> preferred?.let { want -> film.subtitles.firstOrNull { it.isText && sameLanguage(it.language, want) } }
    }

    /** "Japanese", or what else tells a sound without a language apart. */
    fun name(t: Track): String = t.title.takeUnless { it == UNKNOWN } ?: t.detail.ifEmpty { UNKNOWN }

    private const val UNKNOWN = "Unknown language"
}
