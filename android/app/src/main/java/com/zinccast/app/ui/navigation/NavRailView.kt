package com.zinccast.app.ui.navigation

import android.content.Context
import android.content.res.ColorStateList
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.core.view.ViewCompat
import androidx.core.view.accessibility.AccessibilityNodeInfoCompat
import com.zinccast.app.R
import com.zinccast.app.core.ZincMotion
import com.zinccast.app.ui.kit.Zui
import com.zinccast.app.ui.kit.ZType
import kotlin.math.roundToInt

/**
 * Leading navigation rail for phone landscape (height < 600 dp) and tablets (width ≥ 600 dp),
 * where the ring is not used (spec "Landscape and tablets"). The same six destinations; the
 * active one has an accent bar, accent icon and primary label.
 */
class NavRailView(context: Context) : ScrollView(context) {
    var onNavigate: ((Destination) -> Unit)? = null
    private val items = mutableListOf<Triple<View, ImageView, TextView>>()
    private val bars = mutableListOf<View>()
    private val list = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        gravity = Gravity.CENTER_HORIZONTAL
    }

    private var updatingPadding = false
    private var externalPadTop = 0
    private var externalPadBottom = 0
    private var lastItemPx = -1
    private var lastGapPx = -1
    private var lastCompact: Boolean? = null

    init {
        isFillViewport = true
        isVerticalScrollBarEnabled = false
        overScrollMode = OVER_SCROLL_NEVER
        background = com.zinccast.app.ui.kit.ZincGlass.background(context, com.zinccast.app.ui.kit.GlassMaterial.CHROME, 0f)
        super.setPadding(0, Zui.dp(context, 24), 0, Zui.dp(context, 24))
        ViewCompat.setAccessibilityPaneTitle(this, "Main navigation")
        addView(list, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        val count = Destination.entries.size
        Destination.entries.forEachIndexed { i, d ->
            val icon = Zui.icon(context, d.icon, 22)
            val label = Zui.text(context, ZType.MICRO, R.color.zinc_text_secondary, d.label).apply { gravity = Gravity.CENTER }
            val bar = View(context).apply {
                background = Zui.rounded(context, context.getColor(R.color.zinc_accent), 2f)
                layoutParams = FrameLayout.LayoutParams(Zui.dp(context, 3), Zui.dp(context, 32), Gravity.START or Gravity.CENTER_VERTICAL)
            }
            val item = FrameLayout(context).apply {
                layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, Zui.dp(context, RailMetrics.MAX_ITEM_DP)).apply {
                    marginStart = Zui.dp(context, 6)
                    marginEnd = Zui.dp(context, 6)
                    bottomMargin = if (i == count - 1) 0 else Zui.dp(context, RailMetrics.GAP_DP)
                }
                addView(bar)
                addView(Zui.vbox(context).apply {
                    gravity = Gravity.CENTER
                    layoutParams = FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT)
                    addView(icon); addView(label.apply { setPadding(0, Zui.dp(context, 3), 0, 0) })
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
            list.addView(item)
        }
        setCurrent(Destination.HOME)
    }

    override fun setPadding(left: Int, top: Int, right: Int, bottom: Int) {
        if (!updatingPadding) {
            externalPadTop = top
            externalPadBottom = bottom
        }
        super.setPadding(left, top, right, bottom)
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        if (MeasureSpec.getMode(heightMeasureSpec) != MeasureSpec.UNSPECIFIED) {
            val hPx = MeasureSpec.getSize(heightMeasureSpec)
            val density = resources.displayMetrics.density
            val totalDp = (hPx / density).roundToInt()
            val extTopDp = (externalPadTop / density).roundToInt()
            val extBottomDp = (externalPadBottom / density).roundToInt()
            val count = items.size
            val layout = RailMetrics.layout(totalDp, count, extTopDp, extBottomDp)
            val topPad = maxOf(externalPadTop, Zui.dp(context, layout.padTopDp))
            val bottomPad = maxOf(externalPadBottom, Zui.dp(context, layout.padBottomDp))
            if (paddingTop != topPad || paddingBottom != bottomPad) {
                updatingPadding = true
                setPadding(paddingLeft, topPad, paddingRight, bottomPad)
                updatingPadding = false
            }
            val itemPx = Zui.dp(context, layout.itemDp)
            val gapPx = Zui.dp(context, layout.gapDp)
            // Icon and name fit into 48 dp, but not at large text.
            val compact = layout.itemDp < 56 && resources.configuration.fontScale >= 1.15f
            if (itemPx != lastItemPx || gapPx != lastGapPx || compact != lastCompact) {
                lastItemPx = itemPx
                lastGapPx = gapPx
                lastCompact = compact
                items.forEachIndexed { i, (item, _, label) ->
                    val lp = item.layoutParams as LinearLayout.LayoutParams
                    val bottom = if (i == count - 1) 0 else gapPx
                    if (lp.height != itemPx || lp.bottomMargin != bottom) {
                        lp.height = itemPx
                        lp.bottomMargin = bottom
                        item.layoutParams = lp
                    }
                    label.visibility = if (compact) GONE else VISIBLE
                }
            }
        }
        super.onMeasure(widthMeasureSpec, heightMeasureSpec)
    }

    fun setCurrent(d: Destination) {
        items.forEachIndexed { i, (item, icon, label) ->
            val on = i == d.ordinal
            item.isSelected = on
            bars[i].visibility = INVISIBLE
            // Selected: tinted pill behind icon + label (reference tablet rail); colour is not the only cue (label weight too).
            item.background = if (on) Zui.surface(context, R.color.zinc_accent_tint, 16f, R.color.zinc_accent_hairline) else null
            label.typeface = Zui.typeface(context, if (on) 700 else 600)
            icon.imageTintList = ColorStateList.valueOf(context.getColor(if (on) R.color.zinc_accent else R.color.zinc_text_icon))
            label.setTextColor(context.getColor(if (on) R.color.zinc_text_primary else R.color.zinc_text_secondary))
        }
        val selected = items.getOrNull(d.ordinal)?.first ?: return
        post {
            val child = getChildAt(0) ?: return@post
            val viewH = (height - paddingTop - paddingBottom).coerceAtLeast(0)
            if (child.height <= viewH) return@post
            val target = when {
                selected.top < scrollY -> selected.top
                selected.bottom > scrollY + viewH -> selected.bottom - viewH
                else -> return@post
            }
            if (ZincMotion.reduced(context)) scrollTo(0, target) else smoothScrollTo(0, target)
        }
    }
}
