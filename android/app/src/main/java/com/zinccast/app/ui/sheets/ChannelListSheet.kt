package com.zinccast.app.ui.sheets

import android.content.Context
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import com.zinccast.app.R
import com.zinccast.app.core.AppSearch
import com.zinccast.app.core.LiveChannel
import com.zinccast.app.ui.components.SearchBox
import com.zinccast.app.ui.kit.ZType
import com.zinccast.app.ui.kit.ZincSheet
import com.zinccast.app.ui.kit.Zui

/** The channels that Next and Previous go through on the TV; a tap switches at once. */
class ChannelListSheet(
    context: Context,
    private val channels: List<LiveChannel>,
    private val current: LiveChannel?,
    private val onNow: (LiveChannel) -> String?,
    private val onPick: (LiveChannel) -> Unit,
) : ZincSheet(context, "Channels") {
    private val rows = Zui.vbox(context)

    init {
        if (channels.size > FEW) body.addView(SearchBox(context, "Search channels", ::show), Zui.lp().apply { bottomMargin = Zui.dp(context, 6) })
        body.addView(rows)
        show("")
    }

    private fun show(typed: String) {
        rows.removeAllViews()
        val at = channels.indexOfFirst { it.streamUrl == current?.streamUrl }.coerceAtLeast(0)
        // Around the one that is on; the rest of a long list is found with the search.
        val shown = if (typed.isBlank()) channels.drop((at - MOST / 2).coerceIn(0, (channels.size - MOST).coerceAtLeast(0))).take(MOST)
            else AppSearch(typed).channels(sequenceOf(channels), MOST)
        shown.forEach { rows.addView(row(it)) }
        if (shown.isEmpty()) rows.addView(Zui.text(context, ZType.BODY, R.color.zinc_text_secondary, "No channel has “${typed.trim()}” in its name."))
    }

    private fun row(c: LiveChannel): View = Zui.hbox(context).apply {
        val on = c.streamUrl == current?.streamUrl
        minimumHeight = Zui.dp(context, 60)
        setPadding(Zui.dp(context, 10), Zui.dp(context, 6), Zui.dp(context, 12), Zui.dp(context, 6))
        if (on) background = Zui.surface(context, R.color.zinc_accent_tint, Zui.R_LG, R.color.zinc_accent_hairline)
        addView(FrameLayout(context).apply {
            background = Zui.surface(context, R.color.zinc_surface_tile, Zui.R_SM, R.color.zinc_line_field)
            addView(Zui.text(context, ZType.LABEL, value = Zui.initials(c.name)), FrameLayout.LayoutParams(-2, -2, Gravity.CENTER))
        }, Zui.lp(Zui.dp(context, 44), Zui.dp(context, 44)).apply { marginEnd = Zui.dp(context, 14) })
        val now = onNow(c)
        addView(Zui.vbox(context).apply {
            addView(Zui.text(context, ZType.BODY_STRONG, if (on) R.color.zinc_accent_text else R.color.zinc_text_primary, c.name, 1))
            if (now != null) addView(Zui.text(context, ZType.META, R.color.zinc_text_secondary, now, 1))
        }, Zui.lp(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        if (on) addView(Zui.icon(context, R.drawable.ic_zinc_check, 18, R.color.zinc_accent))
        contentDescription = listOfNotNull(c.name, now, "on the TV".takeIf { on }).joinToString(", ")
        Zui.pressable(this, Zui.R_LG, scale = false)
        setOnClickListener { dismiss(); if (!on) onPick(c) }
        layoutParams = Zui.lp()
    }

    private companion object { const val FEW = 12; const val MOST = 60 }
}
