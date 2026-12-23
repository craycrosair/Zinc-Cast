package com.zinccast.app.player

import android.content.Context
import android.content.Intent
import android.net.Uri

/**
 * Stage B player preferences. Local only: shared preferences are excluded from cloud backup and
 * device transfer by `data_extraction_rules.xml` (PrivacyConfigTest), like every other setting.
 */
class PlayerSettings(context: Context) {
    private val prefs = context.applicationContext.getSharedPreferences(FILE, Context.MODE_PRIVATE)

    /** For [com.zinccast.app.core.Backup]. */
    internal val file get() = prefs

    /** Enter picture-in-picture when the user leaves a playing video (default on). */
    var pipOnHome: Boolean
        get() = prefs.getBoolean(K_PIP, true)
        set(v) { prefs.edit().putBoolean(K_PIP, v).apply() }

    /** Keep the sound playing with the screen off or the app in the background (default off). */
    var backgroundAudio: Boolean
        get() = prefs.getBoolean(K_BG, false)
        set(v) { prefs.edit().putBoolean(K_BG, v).apply() }

    /** Seconds one double-tap on the video skips, in both directions. Read at every tap, so a change applies at once. */
    var doubleTapSeekSeconds: Int
        get() = PlayerGestures.SeekInterval.sanitize(prefs.getInt(K_SEEK, PlayerGestures.SeekInterval.DEFAULT_SECONDS))
        set(v) { prefs.edit().putInt(K_SEEK, PlayerGestures.SeekInterval.sanitize(v)).apply() }

    /** False until the user picks a style: until then the phone's own caption settings apply. */
    val hasSubtitleStyle: Boolean get() = prefs.contains(K_STYLE)

    var subtitleStyle: SubtitleStyle
        get() = SubtitleStyle.decode(prefs.getString(K_STYLE, null))
        set(v) { prefs.edit().putString(K_STYLE, v.encode()).apply() }

    /** Folders granted for sidecar subtitles (most recent first, at most [MAX_TREES]). */
    val sidecarTrees: List<Uri>
        get() = prefs.getString(K_TREES, null)
            ?.split('\n')
            ?.filter { it.startsWith("content://") }
            ?.map(Uri::parse)
            .orEmpty()

    /**
     * Records [tree] (permission already taken) and gives back the folders that fell off the
     * list, whose persisted permission the caller releases.
     */
    fun addSidecarTree(tree: Uri): List<Uri> {
        val all = listOf(tree) + sidecarTrees.filter { it != tree }
        val kept = all.take(MAX_TREES)
        prefs.edit().putString(K_TREES, kept.joinToString("\n")).apply()
        return all.drop(MAX_TREES)
    }

    fun removeSidecarTree(tree: Uri) {
        prefs.edit().putString(K_TREES, sidecarTrees.filter { it != tree }.joinToString("\n")).apply()
    }

    companion object {
        private const val FILE = "zinc_player_settings"
        private const val K_PIP = "pip_on_home"
        private const val K_BG = "background_audio"
        private const val K_SEEK = "double_tap_seek_seconds"
        private const val K_STYLE = "subtitle_style"
        private const val K_TREES = "sidecar_trees"
        const val MAX_TREES = 5

        /** What a backup takes along, each with a value of its type (not the folders: access to them can't be). */
        internal val BACKED_UP: Map<String, Any> = mapOf(K_PIP to true, K_BG to false, K_SEEK to 0, K_STYLE to "")
        const val TREE_FLAGS = Intent.FLAG_GRANT_READ_URI_PERMISSION
    }
}
