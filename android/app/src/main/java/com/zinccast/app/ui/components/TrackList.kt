package com.zinccast.app.ui.components

import android.content.Context
import android.view.View
import android.widget.LinearLayout
import com.zinccast.app.R
import com.zinccast.app.core.TrackGroups
import com.zinccast.app.ui.kit.Zui
import com.zinccast.app.ui.kit.Zui.margins
import com.zinccast.app.ui.kit.ZType

/** A film's sounds or subtitles to choose from ([TrackGroups]); many get a search. */
class TrackList<T>(
    context: Context,
    items: List<T>,
    title: (T) -> String,
    detail: (T) -> String?,
    selected: (T) -> Boolean,
    private val row: (T) -> View,
) : LinearLayout(context) {
    private val rows = Zui.vbox(context)

    init {
        orientation = VERTICAL
        val locales = context.resources.configuration.locales.let { l -> List(l.size()) { l[it] } }
        val shown = TrackGroups.arrange(items, title, selected, TrackGroups.spoken(locales))
        fun showAll() {
            rows.removeAllViews()
            if (!shown.isPlain) {
                heading("Yours")
                shown.yours.forEach { rows.addView(row(it)) }
                heading("All ${items.size}")
            }
            shown.all.forEach { rows.addView(row(it)) }
        }
        if (items.size > TrackGroups.FEW) addView(SearchBox(context, "Find a language") { typed ->
            if (typed.isBlank()) return@SearchBox showAll()
            rows.removeAllViews()
            val found = TrackGroups.find(items, typed) { title(it) + " " + detail(it).orEmpty() }
            if (found.isEmpty()) rows.addView(Zui.text(context, ZType.BODY, R.color.zinc_text_secondary, "Nothing here has “${typed.trim()}” in its name.").margins(top = 10))
            found.forEach { rows.addView(row(it)) }
        }, Zui.lp().apply { topMargin = Zui.dp(context, 8); bottomMargin = Zui.dp(context, 4) })
        addView(rows, Zui.lp())
        showAll()
    }

    private fun heading(text: String) =
        rows.addView(Zui.text(context, ZType.EYEBROW, R.color.zinc_text_secondary, text).margins(top = 12, bottom = 8))
}
