package com.zinccast.app.cast

import com.zinccast.app.player.TrackOptions
import com.zinccast.core.StreamChoices
import com.zinccast.core.StreamQuality
import com.zinccast.core.StreamSound

/** The language and picture quality wanted for a web video on the TV; null = as the site has it. Pure. */
data class StreamWish(val sound: String? = null, val maxBandwidth: ULong? = null) {

    companion object {
        /** What the engine takes for [s]: its name says it exactly, a code would fit two tracks of one language. */
        fun soundOf(s: StreamSound): String? = s.name.ifBlank { null } ?: s.language

        /** "Hindi", or the site's own name if it says more ("Commentary"). */
        fun label(s: StreamSound): String {
            val language = s.language?.let(TrackOptions::languageLabel)
            val name = s.name.trim()
            return when {
                language == null -> name.ifEmpty { "Unknown language" }
                name.isEmpty() || name.equals(language, ignoreCase = true) || name.equals(s.language, ignoreCase = true) -> language
                else -> "$language · $name"
            }
        }

        fun label(q: StreamQuality): String {
            val mbps = String.format(java.util.Locale.ROOT, "%.1f Mbit/s", q.bandwidth.toLong() / 1e6)
            return q.height?.let { "${it}p" } ?: mbps
        }

        /** Something to choose from: one language in one quality is no choice. */
        fun offered(c: StreamChoices?): Boolean = c != null && (c.sounds.size > 1 || c.qualities.size > 1)

        /** "Hindi · 720p": what plays on the TV with [wish]. */
        fun summary(c: StreamChoices, wish: StreamWish): String {
            val sound = c.sounds.firstOrNull { matches(it, wish.sound) } ?: c.sounds.firstOrNull { it.isDefault } ?: c.sounds.firstOrNull()
            val quality = wish.maxBandwidth?.let { max -> c.qualities.firstOrNull { it.bandwidth <= max } }
            return listOfNotNull(sound?.takeIf { c.sounds.size > 1 }?.let(::label), quality?.let(::label) ?: "Automatic quality".takeIf { c.qualities.size > 1 })
                .joinToString(" · ")
        }

        /** Whether [wanted] (a name or a language code) means [s], as the engine decides it. */
        fun matches(s: StreamSound, wanted: String?): Boolean =
            wanted != null && (s.name.trim().equals(wanted.trim(), ignoreCase = true) || TrackOptions.sameLanguage(s.language, wanted))
    }
}
