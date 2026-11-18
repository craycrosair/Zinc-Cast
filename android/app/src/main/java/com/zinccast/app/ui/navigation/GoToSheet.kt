package com.zinccast.app.ui.navigation

import android.content.Context
import android.view.Gravity
import android.view.ViewGroup
import com.zinccast.app.R
import com.zinccast.app.ui.kit.Zui
import com.zinccast.app.ui.kit.ZType
import com.zinccast.app.ui.kit.ZincSheet

/**
 * "Go to" — the list form of the navigation (Q6): used at font scale ≥ 1.3 and when the user turns
 * on Settings › Navigation › "List navigation". 76 dp rows, a "Current" marker, visible Close.
 * Needs no precision gesture; works with TalkBack and Switch Access as a plain list.
 */
class GoToSheet(context: Context, current: Destination, onPick: (Destination) -> Unit) :
    ZincSheet(context, "Go to") {
    init {
        Destination.entries.forEachIndexed { i, d ->
            val isCurrent = d == current
            val row = Zui.hbox(context).apply {
                minimumHeight = Zui.dp(context, 76)
                setPadding(Zui.dp(context, 16), 0, Zui.dp(context, 16), 0)
                background = if (isCurrent) Zui.surface(context, R.color.zinc_surface_selected, Zui.R_LG) else null
                addView(Zui.icon(context, d.icon, 28, if (isCurrent) R.color.zinc_accent else R.color.zinc_text_icon).apply {
                    (layoutParams as ViewGroup.MarginLayoutParams).marginEnd = Zui.dp(context, 16)
                })
                addView(Zui.text(context, ZType.TITLE_M, value = d.label).apply {
                    layoutParams = Zui.lp(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                })
                if (isCurrent) {
                    addView(Zui.icon(context, R.drawable.ic_zinc_check, 18, R.color.zinc_accent))
                    addView(Zui.text(context, ZType.LABEL, R.color.zinc_accent, "Current").apply { setPadding(Zui.dp(context, 6), 0, 0, 0) })
                }
                contentDescription = if (isCurrent) "${d.label}, current" else d.label
                Zui.pressable(this, Zui.R_LG)
                setOnClickListener { dismiss(); onPick(d) }
                layoutParams = Zui.lp().apply { bottomMargin = Zui.dp(context, 4) }
            }
            body.addView(row)
        }
        body.gravity = Gravity.CENTER_HORIZONTAL
    }
}
