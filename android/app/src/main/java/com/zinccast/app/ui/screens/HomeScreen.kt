package com.zinccast.app.ui.screens

import android.content.Context
import android.graphics.Rect
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ProgressBar
import androidx.core.widget.NestedScrollView
import com.zinccast.app.R
import com.zinccast.app.core.InputIntent
import com.zinccast.app.model.CastRecord
import com.zinccast.app.model.Shortcut
import com.zinccast.app.ui.components.Featured
import com.zinccast.app.ui.components.FeaturedCardView
import com.zinccast.app.ui.components.ShortcutsView
import com.zinccast.app.ui.components.SmartSearchView
import com.zinccast.app.ui.kit.Zui
import com.zinccast.app.ui.kit.Zui.margins
import com.zinccast.app.ui.kit.ZType

/**
 * Home (H1–H6): logo-only header + Settings gear, Smart Search, the featured slot, the user's
 * shortcuts and their own cast history. No editorial content, no "Explore sources" chips
 * (ZC-UX-028: they duplicated destinations), nothing fabricated.
 */
class HomeScreen(context: Context) : NestedScrollView(context) {

    var onOpenSettings: (() -> Unit)? = null
    var onSearch: ((InputIntent) -> Unit)? = null
    var onOpenUrl: ((String) -> Unit)? = null
    var onAddShortcut: (() -> Unit)? = null
    var onEditShortcuts: (() -> Unit)? = null
    var onResumeOnTv: ((CastRecord) -> Unit)? = null
    var onFeaturedVisibilityChanged: ((Boolean) -> Unit)? = null

    val search = SmartSearchView(context)
    val featured = FeaturedCardView(context)
    private val shortcuts = ShortcutsView(context, columns = 5)
    private val historySection = Zui.vbox(context)
    private val historyRail = Zui.hbox(context)
    private val column = Zui.vbox(context)
    private var featuredVisible = true

    init {
        isFillViewport = true
        clipToPadding = false
        background = HomeGlow(context)
        column.setPadding(Zui.dp(context, Zui.S5), Zui.dp(context, 8), Zui.dp(context, Zui.S5), Zui.dp(context, 120))

        // Header: the mark at 30 dp, accessible name "Zinc Cast", not a focus stop; gear on the right.
        val header = Zui.hbox(context).apply { minimumHeight = Zui.dp(context, 56) }
        header.addView(ImageView(context).apply {
            setImageResource(R.drawable.zinc_mark)
            contentDescription = "Zinc Cast"
            isFocusable = false
            layoutParams = Zui.lp(Zui.dp(context, 30), Zui.dp(context, 30))
        })
        header.addView(Zui.flex(context))
        header.addView(Zui.iconButton(context, R.drawable.ic_zinc_gear, "Settings") { onOpenSettings?.invoke() })
        column.addView(header)

        column.addView(search.margins(top = 4, bottom = Zui.S4))
        search.onSubmit = { onSearch?.invoke(it); search.edit.setText("") }

        column.addView(featured, Zui.lp())

        column.addView(Zui.sectionHeader(context, "Shortcuts", "Edit") { onEditShortcuts?.invoke() }.margins(top = Zui.S6, bottom = 4))
        shortcuts.onOpen = { onOpenUrl?.invoke(it) }
        shortcuts.onAdd = { onAddShortcut?.invoke() }
        column.addView(shortcuts, Zui.lp())

        historySection.addView(Zui.sectionHeader(context, "Continue watching").margins(top = Zui.S5))
        historySection.addView(HorizontalScrollView(context).apply {
            isHorizontalScrollBarEnabled = false
            clipToPadding = false
            addView(historyRail)
        }, Zui.lp())
        historySection.visibility = GONE
        column.addView(historySection, Zui.lp())
        addView(column)

        setOnScrollChangeListener(OnScrollChangeListener { _, _, _, _, _ -> checkFeaturedVisible() })
    }

    /** Bottom padding = measured bottom stack + 24 (WCAG 2.4.11: focus never hidden by the Dock). */
    fun setBottomInset(px: Int) {
        column.setPadding(column.paddingLeft, column.paddingTop, column.paddingRight, px + Zui.dp(context, Zui.S6))
    }

    fun bindShortcuts(items: List<Shortcut>) = shortcuts.bind(items)

    /** Other unfinished casts (the featured one is excluded so nothing appears twice). */
    fun bindHistory(records: List<CastRecord>, featuredUrl: String?) {
        historyRail.removeAllViews()
        val list = records.filter { it.url != featuredUrl }.take(8)
        historySection.visibility = if (list.isEmpty()) GONE else VISIBLE
        list.forEach { r -> historyRail.addView(historyCard(r)) }
    }

    private fun historyCard(r: CastRecord): View = Zui.vbox(context).apply {
        layoutParams = LinearLayout.LayoutParams(Zui.dp(context, 168), ViewGroup.LayoutParams.WRAP_CONTENT).apply { marginEnd = Zui.dp(context, Zui.S3H) }
        val art = FrameLayout(context).apply {
            background = Zui.surface(context, R.color.zinc_surface_tile, Zui.R_MD, R.color.zinc_line_field)
            layoutParams = Zui.lp(h = Zui.dp(context, 94))
            clipToOutline = true
            addView(Zui.icon(context, R.drawable.ic_zinc_play, 22, R.color.zinc_text_icon).apply {
                layoutParams = FrameLayout.LayoutParams(Zui.dp(context, 22), Zui.dp(context, 22), Gravity.CENTER)
            })
            r.durationMs?.takeIf { it > 0 }?.let { d ->
                addView(ProgressBar(context, null, android.R.attr.progressBarStyleHorizontal).apply {
                    max = 1000; progress = ((r.positionMs.toDouble() / d) * 1000).toInt()
                    progressTintList = android.content.res.ColorStateList.valueOf(context.getColor(R.color.zinc_accent))
                    progressBackgroundTintList = android.content.res.ColorStateList.valueOf(context.getColor(R.color.zinc_track))
                    layoutParams = FrameLayout.LayoutParams(-1, Zui.dp(context, 3), Gravity.BOTTOM)
                })
            }
        }
        addView(art)
        addView(Zui.text(context, ZType.BODY_STRONG, value = r.title, lines = 1).margins(top = 8))
        val left = r.durationMs?.let { "${((it - r.positionMs) / 60_000).coerceAtLeast(1)} min left" }
        addView(Zui.text(context, ZType.META, R.color.zinc_text_secondary, listOfNotNull(Zui.displayHost(r.url), left).joinToString(" · "), 1))
        contentDescription = "${r.title}. Resume on TV"
        Zui.pressable(this, Zui.R_MD)
        setOnClickListener { onResumeOnTv?.invoke(r) }
    }

    fun checkFeaturedVisible() {
        val rect = Rect()
        val visible = featured.getLocalVisibleRect(rect) && rect.height() > featured.height / 3
        if (visible != featuredVisible) {
            featuredVisible = visible
            onFeaturedVisibilityChanged?.invoke(visible)
        }
    }

    val isFeaturedVisible get() = featuredVisible
}

/** Ambient glow behind Home's top area: brand plum + flame, ≤ 55 % (Imagery rule: one per screen). */
private class HomeGlow(ctx: Context) : android.graphics.drawable.Drawable() {
    private val base = ctx.getColor(R.color.zinc_surface_0)
    private val p = android.graphics.Paint()
    override fun draw(c: android.graphics.Canvas) {
        val b = bounds
        c.drawColor(base)
        val w = b.width().toFloat()
        p.shader = android.graphics.RadialGradient(w * 0.85f, 0f, w * 0.9f, 0x2ECE3F1E, 0x00CE3F1E, android.graphics.Shader.TileMode.CLAMP)
        c.drawRect(0f, 0f, w, w * 1.1f, p)
        p.shader = android.graphics.RadialGradient(w * 0.1f, w * 0.15f, w * 0.8f, 0x26963259, 0x00963259, android.graphics.Shader.TileMode.CLAMP)
        c.drawRect(0f, 0f, w, w * 1.1f, p)
    }
    override fun setAlpha(alpha: Int) = Unit
    override fun setColorFilter(cf: android.graphics.ColorFilter?) = Unit
    @Deprecated("Deprecated in Java")
    override fun getOpacity() = android.graphics.PixelFormat.OPAQUE
}
