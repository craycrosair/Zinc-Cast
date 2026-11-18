package com.zinccast.app.ui.navigation

import android.content.Context
import android.content.res.ColorStateList
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.view.ViewCompat
import androidx.core.view.accessibility.AccessibilityNodeInfoCompat
import com.zinccast.app.R
import com.zinccast.app.ui.kit.Zui
import com.zinccast.app.ui.kit.ZType

/**
 * Leading navigation rail for phone landscape (height < 600 dp) and tablets (width ≥ 600 dp),
 * where the ring is not used (spec "Landscape and tablets"). The same four destinations; the
 * active one has an accent bar, accent icon and primary label.
 */
class NavRailView(context: Context) : LinearLayout(context) {
    var onNavigate: ((Destination) -> Unit)? = null
    private val items = mutableListOf<Triple<View, ImageView, TextView>>()
    private val bars = mutableListOf<View>()

    init {
        orientation = VERTICAL
        gravity = Gravity.CENTER_HORIZONTAL
        setBackgroundColor(context.getColor(R.color.zinc_surface_nav))
        setPadding(0, Zui.dp(context, 24), 0, Zui.dp(context, 24))
        ViewCompat.setAccessibilityPaneTitle(this, "Main navigation")
        Destination.entries.forEachIndexed { i, d ->
            val icon = Zui.icon(context, d.icon, 24)
            val label = Zui.text(context, ZType.MICRO, R.color.zinc_text_secondary, d.label).apply { gravity = Gravity.CENTER }
            val bar = View(context).apply {
                background = Zui.rounded(context, context.getColor(R.color.zinc_accent), 2f)
                layoutParams = FrameLayout.LayoutParams(Zui.dp(context, 3), Zui.dp(context, 32), Gravity.START or Gravity.CENTER_VERTICAL)
            }
            val item = FrameLayout(context).apply {
                layoutParams = LayoutParams(LayoutParams.MATCH_PARENT, Zui.dp(context, 72))
                addView(bar)
                addView(Zui.vbox(context).apply {
                    gravity = Gravity.CENTER
                    layoutParams = FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT)
                    addView(icon); addView(label.apply { setPadding(0, Zui.dp(context, 4), 0, 0) })
                })
                contentDescription = d.label
                Zui.pressable(this, 12f)
                setOnClickListener { onNavigate?.invoke(d) }
                ViewCompat.setAccessibilityDelegate(this, object : androidx.core.view.AccessibilityDelegateCompat() {
                    override fun onInitializeAccessibilityNodeInfo(host: View, info: AccessibilityNodeInfoCompat) {
                        super.onInitializeAccessibilityNodeInfo(host, info)
                        info.className = "android.widget.Button"
                        info.setCollectionItemInfo(AccessibilityNodeInfoCompat.CollectionItemInfoCompat.obtain(i, 1, 0, 1, false, host.isSelected))
                    }
                })
            }
            items += Triple(item, icon, label); bars += bar
            addView(item)
        }
        setCurrent(Destination.HOME)
    }

    fun setCurrent(d: Destination) {
        items.forEachIndexed { i, (item, icon, label) ->
            val on = i == d.ordinal
            item.isSelected = on
            bars[i].visibility = if (on) VISIBLE else INVISIBLE
            icon.imageTintList = ColorStateList.valueOf(context.getColor(if (on) R.color.zinc_accent else R.color.zinc_text_icon))
            label.setTextColor(context.getColor(if (on) R.color.zinc_text_primary else R.color.zinc_text_secondary))
        }
    }
}
