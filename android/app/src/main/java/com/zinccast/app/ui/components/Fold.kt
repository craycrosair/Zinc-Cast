package com.zinccast.app.ui.components

import android.content.Context
import android.view.View
import android.widget.LinearLayout
import androidx.core.view.ViewCompat
import com.zinccast.app.R
import com.zinccast.app.ui.kit.Zui

/** Rarely needed things behind one row; a tap shows them right below it. */
class Fold(context: Context, title: String, meta: String, private val content: View, open: Boolean = false) : LinearLayout(context) {
    private val row = Zui.listRow(context, R.drawable.ic_zinc_info, title, meta) { set(content.visibility != VISIBLE, fromTap = true) }

    init {
        orientation = VERTICAL
        addView(row, Zui.lp().apply { topMargin = Zui.dp(context, 8) })
        addView(content, Zui.lp())
        set(open, fromTap = false)
    }

    private fun set(open: Boolean, fromTap: Boolean) {
        content.visibility = if (open) VISIBLE else GONE
        ViewCompat.setStateDescription(row, if (open) "Open" else "Closed")
        // Below the edge of the sheet it would open unseen.
        if (open && fromTap) post { content.requestRectangleOnScreen(android.graphics.Rect(0, 0, content.width, content.height)) }
    }
}
