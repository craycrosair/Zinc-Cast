package com.zinccast.app.core

import android.content.Context
import android.provider.Settings
import androidx.core.content.edit
import com.zinccast.app.zinc

/**
 * User preferences. Only settings a person can change in Settings live here, plus two one-time
 * flags (coachmark, dismissed clipboard). See docs/ZINC_CAST_SETTINGS_SIMPLIFICATION.md.
 */
class ZincPrefs(context: Context) : AdChoices {
    private val sp = context.getSharedPreferences("zinc_prefs", Context.MODE_PRIVATE)
    /** For [Backup]. */
    internal val file get() = sp
    private val listeners = mutableListOf<() -> Unit>()

    /** Mirrors the corner trigger, ring and bottom stack to the left (spec: mirror x only). */
    var leftHanded: Boolean
        get() = sp.getBoolean(K_LEFT, false)
        set(v) = put(K_LEFT, v)

    /** In-app "Reduce motion"; combined with the system setting by [ZincMotion]. */
    var reduceMotion: Boolean
        get() = sp.getBoolean(K_MOTION, false)
        set(v) = put(K_MOTION, v)

    /** Opens the "Go to" list instead of the ring — the non-radial navigation alternative. */
    var listNavigation: Boolean
        get() = sp.getBoolean(K_LIST, false)
        set(v) = put(K_LIST, v)

    /**
     * Reduce transparency: glass surfaces draw solid (#1A1B22 chrome, #1C1D25 sheets) and no
     * backdrop or window blur is used. Combined with system signals by [ZincGlass].
     */
    var reduceTransparency: Boolean
        get() = sp.getBoolean(K_TRANSPARENCY, false)
        set(v) = put(K_TRANSPARENCY, v)

    /** Appearance: [APPEARANCE_DARK] (default, the approved dark-first look), light, or system. */
    var appearance: Int
        get() = sp.getInt(K_APPEARANCE, APPEARANCE_DARK)
        set(v) { sp.edit().putInt(K_APPEARANCE, v).apply(); listeners.forEach { it() } }

    var coachmarkDone: Boolean
        get() = sp.getBoolean(K_COACH, false)
        set(v) = put(K_COACH, v)

    /** Desktop site for the browser (per app, not per page). */
    var desktopSite: Boolean
        get() = sp.getBoolean(K_DESKTOP, false)
        set(v) = put(K_DESKTOP, v)

    /** A tap on a video, a channel or a song plays it at once, on the TV if one is chosen; off: it asks where. */
    var tapPlays: Boolean
        get() = sp.getBoolean(K_TAP_PLAYS, true)
        set(v) = put(K_TAP_PLAYS, v)

    /** The remote's circle was turned once: its hint isn't shown any more. */
    var dialTurned: Boolean
        get() = sp.getBoolean(K_DIAL, false)
        set(v) = put(K_DIAL, v)

    /** Block ads and trackers in the Browser. On unless switched off, as in Brave. */
    override var blockAds: Boolean
        get() = sp.getBoolean(K_BLOCK_ADS, true)
        set(v) = put(K_BLOCK_ADS, v)

    /** Sites the person lets show ads (page menu), by [AdRules.siteOf]. */
    override var sitesWithAds: Set<String>
        get() = sp.getStringSet(K_SITES_WITH_ADS, null)?.toSet().orEmpty()
        set(v) { sp.edit { putStringSet(K_SITES_WITH_ADS, v) } }

    /** Text of the copied link the user dismissed; that clip never reappears (N3/N4). */
    var dismissedClip: String?
        get() = sp.getString(K_CLIP, null)
        set(v) { sp.edit().putString(K_CLIP, v).apply() }

    /** Sort order for the Videos destination ([VideoSort.name]). */
    var videoSort: String
        get() = sp.getString(K_VIDEO_SORT, "RECENT") ?: "RECENT"
        set(v) { sp.edit().putString(K_VIDEO_SORT, v).apply() }

    /** Sort order for Music songs ([TrackSort.name]). */
    var musicTrackSort: String
        get() = sp.getString(K_MUSIC_TRACK_SORT, "TITLE") ?: "TITLE"
        set(v) { sp.edit().putString(K_MUSIC_TRACK_SORT, v).apply() }

    /** Sort order for Music albums ([AlbumSort.name]). */
    var musicAlbumSort: String
        get() = sp.getString(K_MUSIC_ALBUM_SORT, "NAME") ?: "NAME"
        set(v) { sp.edit().putString(K_MUSIC_ALBUM_SORT, v).apply() }

    /** Sort order for Music artists ([ArtistSort.name]). */
    var musicArtistSort: String
        get() = sp.getString(K_MUSIC_ARTIST_SORT, "NAME") ?: "NAME"
        set(v) { sp.edit().putString(K_MUSIC_ARTIST_SORT, v).apply() }

    /** Slideshow interval for the Photos destination ([SlideInterval.name]). */
    var photoInterval: String
        get() = sp.getString(K_PHOTO_INTERVAL, "SEC_5") ?: "SEC_5"
        set(v) { sp.edit().putString(K_PHOTO_INTERVAL, v).apply() }

    /** Photo slideshow on a TV plays in a shuffled order (the Photos queue keeps its own order). */
    var photoShuffle: Boolean
        get() = sp.getBoolean(K_PHOTO_SHUFFLE, false)
        set(v) { sp.edit { putBoolean(K_PHOTO_SHUFFLE, v) } }

    /** Android's start window shows the still mark (set through SplashScreen from [reduceMotion]). */
    var stillStartWindow: Boolean
        get() = sp.getBoolean(K_STILL_START, false)
        set(v) { sp.edit { putBoolean(K_STILL_START, v) } }

    /** Whether films with a sound that the TV [id] can't play are converted for it; null until chosen. */
    fun convertsSoundFor(id: String): Boolean? = when (id) {
        in sp.getStringSet(K_SOUND_CONVERT, null).orEmpty() -> true
        in sp.getStringSet(K_SOUND_AS_IS, null).orEmpty() -> false
        else -> null
    }

    fun setConvertsSoundFor(id: String, convert: Boolean) = sp.edit {
        fun set(key: String, has: Boolean) = putStringSet(key, sp.getStringSet(key, null).orEmpty().let { if (has) it + id else it - id })
        set(K_SOUND_CONVERT, convert)
        set(K_SOUND_AS_IS, !convert)
    }

    /** The person's own key for OpenSubtitles.com; null without one. Never logged, not in backups. */
    var openSubtitlesKey: String?
        get() = sp.getString(K_OPEN_SUBTITLES, null)
        set(v) = sp.edit { if (v == null) remove(K_OPEN_SUBTITLES) else putString(K_OPEN_SUBTITLES, v) }

    /** True the first time it is asked for the TV [id]. */
    fun firstSubtitlesFor(id: String): Boolean {
        val known = sp.getStringSet(K_SUBTITLE_TVS, null).orEmpty()
        if (id in known) return false
        sp.edit { putStringSet(K_SUBTITLE_TVS, known + id) }
        return true
    }

    fun addListener(l: () -> Unit) { listeners += l }

    private fun put(key: String, v: Boolean) {
        sp.edit().putBoolean(key, v).apply()
        listeners.forEach { it() }
    }

    companion object {
        const val APPEARANCE_DARK = 0
        const val APPEARANCE_LIGHT = 1
        const val APPEARANCE_SYSTEM = 2

        /** AppCompat night mode for an appearance value. */
        fun nightModeFor(appearance: Int): Int = when (appearance) {
            APPEARANCE_LIGHT -> androidx.appcompat.app.AppCompatDelegate.MODE_NIGHT_NO
            APPEARANCE_SYSTEM -> androidx.appcompat.app.AppCompatDelegate.MODE_NIGHT_FOLLOW_SYSTEM
            else -> androidx.appcompat.app.AppCompatDelegate.MODE_NIGHT_YES
        }

        private const val K_TRANSPARENCY = "reduce_transparency"
        private const val K_APPEARANCE = "appearance"
        private const val K_LEFT = "left_handed"
        private const val K_MOTION = "reduce_motion"
        private const val K_STILL_START = "still_start_window"
        private const val K_LIST = "list_navigation"
        private const val K_COACH = "coachmark_done"
        private const val K_DESKTOP = "desktop_site"
        private const val K_TAP_PLAYS = "tapPlays"
        private const val K_DIAL = "dialTurned"
        private const val K_BLOCK_ADS = "block_ads"
        private const val K_SITES_WITH_ADS = "sites_with_ads"
        private const val K_CLIP = "dismissed_clip"
        private const val K_VIDEO_SORT = "video_sort"
        private const val K_MUSIC_TRACK_SORT = "music_track_sort"
        private const val K_MUSIC_ALBUM_SORT = "music_album_sort"
        private const val K_MUSIC_ARTIST_SORT = "music_artist_sort"
        // TVs are known by an identifier of their own, which means nothing on another phone: not backed up.
        private const val K_SOUND_CONVERT = "tv_sound_convert"
        private const val K_SOUND_AS_IS = "tv_sound_as_is"
        private const val K_SUBTITLE_TVS = "tv_subtitles_sent"
        private const val K_OPEN_SUBTITLES = "opensubtitles_key"

        /** What can be a key at all; it goes into a request's header, so nothing else may get there. */
        fun isKey(text: String): Boolean = text.length in 8..200 && text.all { it in 'a'..'z' || it in 'A'..'Z' || it in '0'..'9' || it in "-_.=+/" }

        private const val K_PHOTO_INTERVAL = "photo_interval"
        private const val K_PHOTO_SHUFFLE = "photo_shuffle"

        /** What a backup takes along, each with a value of its type. A new setting belongs here too. */
        internal val BACKED_UP: Map<String, Any> = mapOf(
            K_TRANSPARENCY to false, K_APPEARANCE to 0, K_LEFT to false, K_MOTION to false, K_LIST to false, K_COACH to false,
            K_DESKTOP to false, K_BLOCK_ADS to true, K_TAP_PLAYS to true, K_SITES_WITH_ADS to emptySet<String>(), K_VIDEO_SORT to "", K_MUSIC_TRACK_SORT to "",
            K_MUSIC_ALBUM_SORT to "", K_MUSIC_ARTIST_SORT to "", K_PHOTO_INTERVAL to "", K_PHOTO_SHUFFLE to false,
        )
    }
}

/** Reduced motion = Android "Remove animations" OR the in-app setting. Read live, never cached. */
object ZincMotion {
    fun reduced(context: Context): Boolean {
        val system = try {
            Settings.Global.getFloat(context.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f) == 0f
        } catch (_: Exception) {
            false
        }
        return system || context.zinc.prefs.reduceMotion
    }
}
