package com.zinccast.app.ui.components

import android.content.Context
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.LinearLayout
import androidx.lifecycle.findViewTreeLifecycleOwner
import androidx.lifecycle.lifecycleScope
import com.zinccast.app.R
import com.zinccast.app.core.AppSearch
import com.zinccast.app.core.LiveChannel
import com.zinccast.app.core.LocalTrack
import com.zinccast.app.core.VideoLibrary
import com.zinccast.app.model.LocalVideo
import com.zinccast.app.model.Shortcut
import com.zinccast.app.ui.kit.Zui
import com.zinccast.app.ui.kit.ZType
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * What the app has for the words in the one search: videos, songs and channels, the person's
 * shortcuts, then the web. Each kind appears as soon as it was found. Nothing typed leaves the
 * phone unless the web is chosen.
 */
class SearchHits(context: Context) : LinearLayout(context) {

    /** Where to look. Called off the main thread; a kind that isn't there (no access) is empty. */
    interface Source {
        suspend fun videos(): List<LocalVideo>
        suspend fun songs(): List<LocalTrack>
        suspend fun channels(): Sequence<List<LiveChannel>>
        fun shortcuts(): List<Shortcut>
    }

    var source: Source? = null
    var onVideo: ((LocalVideo) -> Unit)? = null
    var onSong: ((LocalTrack) -> Unit)? = null
    var onChannel: ((LiveChannel) -> Unit)? = null
    var onShortcut: ((String) -> Unit)? = null
    var onWeb: ((String) -> Unit)? = null

    private var job: Job? = null
    private val found = List(5) { Zui.vbox(context) }

    init {
        orientation = VERTICAL
        visibility = GONE
        found.forEach { addView(it, Zui.lp()) }
    }

    fun search(typed: String) {
        job?.cancel()
        val words = typed.trim()
        visibility = if (words.isEmpty()) GONE else VISIBLE
        if (words.isEmpty()) { found.forEach { it.removeAllViews() }; return }
        show(WEB, listOf(row(icon(R.drawable.ic_zinc_search), "Search the web for “$words”", "Opens in the Browser") { onWeb?.invoke(words) }))
        val from = source ?: return
        val norm = VideoLibrary.normalize(words)
        show(SHORTCUTS, from.shortcuts().filter { VideoLibrary.matches(VideoLibrary.normalize(it.title + " " + it.url), norm) }.take(3)
            .map { s -> row(icon(R.drawable.ic_zinc_browser), s.title, "Your shortcut") { onShortcut?.invoke(s.url) } })
        val owner = findViewTreeLifecycleOwner() ?: return
        job = owner.lifecycleScope.launch {
            delay(TYPING_MS)
            val search = AppSearch(words)
            if (search.isBlank) return@launch
            launch {
                val hits = withContext(Dispatchers.Default) { search.videos(from.videos(), EACH, ::isActive) }
                show(VIDEOS, hits.map { v ->
                    val picture = VideoPicture(context, Zui.R_SM).apply { show(0, null); VideoThumbs.into(art, v.uri) }
                    row(picture, Zui.readableName(v.title), "On this phone" + if (v.durationMs > 0) " · ${Zui.formatTime(v.durationMs)}" else "") { onVideo?.invoke(v) }
                })
            }
            launch {
                val hits = withContext(Dispatchers.Default) { search.songs(from.songs(), EACH, ::isActive) }
                show(SONGS, hits.map { t -> row(icon(R.drawable.ic_zinc_music), t.title, t.artist ?: "Song") { onSong?.invoke(t) } })
            }
            launch {
                val hits = withContext(Dispatchers.Default) { search.channels(from.channels(), EACH, ::isActive) }
                show(CHANNELS, hits.map { c -> row(icon(R.drawable.ic_zinc_live), c.name, listOfNotNull("Live TV", c.group).joinToString(" · ")) { onChannel?.invoke(c) } })
            }
        }
    }

    private fun show(kind: Int, rows: List<View>) {
        val into = found[kind]
        into.removeAllViews()
        rows.forEach { into.addView(it, Zui.lp()) }
    }

    private fun icon(res: Int) = FrameLayout(context).apply {
        background = Zui.surface(context, R.color.zinc_surface_control, Zui.R_SM)
        addView(Zui.icon(context, res, 20), FrameLayout.LayoutParams(Zui.dp(context, 20), Zui.dp(context, 20), Gravity.CENTER))
    }

    private fun row(lead: View, title: String, meta: String, click: () -> Unit) = Zui.hbox(context).apply {
        minimumHeight = Zui.dp(context, 64)
        setPadding(0, Zui.dp(context, 8), 0, Zui.dp(context, 8))
        addView(lead, Zui.lp(Zui.dp(context, 64), Zui.dp(context, 44)).apply { marginEnd = Zui.dp(context, 14) })
        addView(Zui.vbox(context).apply {
            addView(Zui.text(context, ZType.BODY_STRONG, value = title, lines = 1))
            addView(Zui.text(context, ZType.META, R.color.zinc_text_secondary, meta, 1).apply { setPadding(0, Zui.dp(context, 2), 0, 0) })
        }, Zui.lp(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        contentDescription = "$title, $meta"
        Zui.pressable(this, Zui.R_LG, scale = false)
        setOnClickListener { click() }
    }

    private companion object {
        const val VIDEOS = 0; const val SONGS = 1; const val CHANNELS = 2; const val SHORTCUTS = 3; const val WEB = 4
        const val EACH = 4
        const val TYPING_MS = 80L
    }
}
