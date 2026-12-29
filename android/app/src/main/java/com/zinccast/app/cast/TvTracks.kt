package com.zinccast.app.cast

import com.zinccast.app.cast.FilmTracks.Film
import com.zinccast.app.cast.FilmTracks.Track
import com.zinccast.app.player.ItemMemory
import com.zinccast.app.player.SubtitleChoice
import com.zinccast.app.player.TrackOptions.sameLanguage

/**
 * Which of a film's tracks go to the TV: what was chosen from the remote, or else what the phone's
 * player remembers of this film, or else the language chosen last for any video. Pure.
 */
object TvTracks {
    /**
     * Chosen from the remote [at] this time, by the tracks' own numbers. The player remembers only
     * languages, and a film can have two sounds in one language.
     */
    data class Picked(val at: Long, val sound: Long? = null, val soundByTv: Boolean = false, val subtitle: Long? = null)

    /** Null: nothing was chosen that this film has, so the TV picks as it always did. */
    fun sound(film: Film, picked: Picked?, item: ItemMemory?, preferred: List<String>): Track? {
        val p = picked.stillHolds(item)
        if (p?.soundByTv == true) return null
        p?.sound?.let { n -> film.sounds.firstOrNull { it.number == n } }?.let { return it }
        return (listOfNotNull(item?.audioLanguage) + preferred)
            .firstNotNullOfOrNull { want -> film.sounds.firstOrNull { sameLanguage(it.language, want) } }
    }

    /** The chosen one of the file's own subtitles; null if there is none, they are off or a file is used. */
    fun subtitle(film: Film, picked: Picked?, item: ItemMemory?, preferred: String?): Track? {
        when (val choice = item?.subtitle) {
            SubtitleChoice.Off, is SubtitleChoice.Imported -> return null
            is SubtitleChoice.Embedded -> {
                picked.stillHolds(item)?.subtitle?.let { n -> film.subtitles.firstOrNull { it.number == n } }?.let { return it }
                return film.subtitles.firstOrNull { it.title == choice.label && (choice.language == null || sameLanguage(it.language, choice.language)) }
                    ?: film.subtitles.firstOrNull { sameLanguage(it.language, choice.language) }
            }
            null -> return preferred?.let { want -> film.subtitles.firstOrNull { it.isText && sameLanguage(it.language, want) } }
        }
    }

    /** The player writes its own choice when the film is watched on the phone afterwards. */
    private fun Picked?.stillHolds(item: ItemMemory?) = this?.takeIf { (item?.updatedAt ?: 0) <= it.at }

    /** "Japanese", or what else tells a sound without a language apart. */
    fun name(t: Track): String = t.title.takeUnless { it == UNKNOWN } ?: t.detail.ifEmpty { UNKNOWN }

    private const val UNKNOWN = "Unknown language"
}
