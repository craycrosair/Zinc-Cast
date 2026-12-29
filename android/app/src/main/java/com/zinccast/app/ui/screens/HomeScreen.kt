package com.zinccast.app.ui.screens

import android.content.Context
import android.graphics.Rect
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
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
    private val shortcuts = ShortcutsView(context, columns = 4)
    private val shortcutsSection = Zui.vbox(context)
    private val shortcutsHeader = Zui.sectionHeader(context, "Shortcuts", "Edit") { onEditShortcuts?.invoke() }
    private val historySection = Zui.vbox(context)
    private val historyRail = Zui.hbox(context)
    private val column = Zui.vbox(context)
    /** Wide windows (≥ 720 dp of content): two columns, like the tablet reference. */
    private val columns = Zui.hbox(context)
    private val leftCol = Zui.vbox(context)
    private val rightCol = Zui.vbox(context)
    private var wide = false
    private var featuredVisible = true
    /** Records behind the cards currently in [historyRail] (null until the first bind). */
    private var shownHistory: List<CastRecord>? = null
    private val visibleRect = Rect()

    init {
        isFillViewport = true
        clipToPadding = false
        background = HomeGlow(context)
        // The logo used to name this screen; TalkBack now announces the pane instead (no visible title, §9.9).
        androidx.core.view.ViewCompat.setAccessibilityPaneTitle(this, "Home")
        column.setPadding(Zui.dp(context, Zui.S5), Zui.dp(context, 8), Zui.dp(context, Zui.S5), Zui.dp(context, 120))

        // Header (§9.9: no in-app logo): the search field and the Settings gear share one row.
        // Top-aligned, with the gear centred on the field itself: the search view grows downwards
        // when its copied-link or invalid-address row appears, and the gear must not drift with it.
        val header = Zui.hbox(context).apply { minimumHeight = Zui.dp(context, 56); gravity = Gravity.TOP }
        header.addView(search, Zui.lp(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { marginEnd = Zui.dp(context, Zui.S2) })
        val gear = Zui.glassIconButton(context, R.drawable.ic_zinc_gear, "Settings", com.zinccast.app.ui.kit.GlassMaterial.FIELD,
            R.color.zinc_text_icon) { onOpenSettings?.invoke() }
        header.addView(gear)
        search.field.addOnLayoutChangeListener { f, _, _, _, _, _, _, _, _ ->
            val top = ((f.height - gear.layoutParams.height) / 2).coerceAtLeast(0)
            val lp = gear.layoutParams as LinearLayout.LayoutParams
            if (lp.topMargin != top) gear.post { lp.topMargin = top; gear.requestLayout() }
        }
        column.addView(header)

        search.onSubmit = { onSearch?.invoke(it); search.edit.setText("") }
        featured.layoutParams = Zui.lp()

        historySection.addView(Zui.sectionHeader(context, "Continue watching"))
        historySection.addView(HorizontalScrollView(context).apply {
            isHorizontalScrollBarEnabled = false
            clipToPadding = false
            addView(historyRail)
        }, Zui.lp())
        historySection.visibility = GONE

        shortcutsSection.addView(shortcutsHeader)
        shortcuts.onOpen = { onOpenUrl?.invoke(it) }
        shortcuts.onAdd = { onAddShortcut?.invoke() }
        shortcutsSection.addView(shortcuts, Zui.lp())

        column.addView(columns, Zui.lp())
        columns.gravity = Gravity.TOP
        arrange(false)
        addView(column)

        setOnScrollChangeListener(OnScrollChangeListener { _, _, _, _, _ -> checkFeaturedVisible() })
    }

    /**
     * Search sits in the header row. Phone: one column — featured, continue watching, shortcuts.
     * Wide: featured on the left; continue watching + shortcuts on the right.
     */
    private fun arrange(twoColumns: Boolean) {
        wide = twoColumns
        listOf(featured, historySection, shortcutsSection).forEach { (it.parent as? ViewGroup)?.removeView(it) }
        columns.removeAllViews(); leftCol.removeAllViews(); rightCol.removeAllViews()
        leftCol.addView(featured, Zui.lp().apply { topMargin = Zui.dp(context, Zui.S3) })
        val target = if (twoColumns) rightCol else leftCol
        target.addView(historySection, Zui.lp().apply { topMargin = Zui.dp(context, if (twoColumns) 4 else Zui.S6) })
        target.addView(shortcutsSection, Zui.lp().apply { topMargin = Zui.dp(context, Zui.S6) })
        columns.addView(leftCol, Zui.lp(0, ViewGroup.LayoutParams.WRAP_CONTENT, if (twoColumns) 1.1f else 1f))
        if (twoColumns) columns.addView(rightCol, Zui.lp(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { marginStart = Zui.dp(context, Zui.S8) })
        shortcuts.columns = ShortcutsView.columnsFor(context).let { if (twoColumns && it == 4) 5 else it }
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        val wantWide = (w - paddingLeft - paddingRight) / resources.displayMetrics.density >= 720
        if (wantWide != wide) post { arrange(wantWide); requestLayout() }
    }

    /** Bottom padding = measured bottom stack + 24 (WCAG 2.4.11: focus never hidden by the Dock). */
    fun setBottomInset(px: Int) {
        column.setPadding(column.paddingLeft, column.paddingTop, column.paddingRight, px + Zui.dp(context, Zui.S6))
    }

    fun bindShortcuts(items: List<Shortcut>) {
        // Nothing to edit while there are none; "Add" stays.
        if (shortcutsHeader.childCount > 1) shortcutsHeader.getChildAt(1).visibility = if (items.isEmpty()) INVISIBLE else VISIBLE
        shortcuts.bind(items)
    }

    /** Other unfinished casts (the featured one is excluded so nothing appears twice). */
    fun bindHistory(records: List<CastRecord>, featuredUrl: String?) {
        val list = records.filter { it.url != featuredUrl }.take(8)
        // Called on every engine event (discovery, playback): cards are a pure function of the
        // records, so identical records keep the existing cards instead of rebuilding them.
        if (list == shownHistory) return
        shownHistory = list
        historyRail.removeAllViews()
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
        addView(Zui.text(context, ZType.META, R.color.zinc_text_secondary, listOfNotNull(Zui.sourceLabel(r.url), left).joinToString(" · "), 1))
        contentDescription = "${r.title}. Resume on TV"
        Zui.pressable(this, Zui.R_MD)
        setOnClickListener { onResumeOnTv?.invoke(r) }
    }

    fun checkFeaturedVisible() {
        val rect = visibleRect // runs on every scroll frame: no allocation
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
    // The two glows depend only on the width: built once per width, not on every draw.
    private var glowW = Float.NaN
    private var flame: android.graphics.Shader? = null
    private var plum: android.graphics.Shader? = null
    override fun draw(c: android.graphics.Canvas) {
        val b = bounds
        c.drawColor(base)
        val w = b.width().toFloat()
        if (w != glowW) {
            glowW = w
            flame = android.graphics.RadialGradient(w * 0.85f, 0f, w * 0.9f, 0x2ECE3F1E, 0x00CE3F1E, android.graphics.Shader.TileMode.CLAMP)
            plum = android.graphics.RadialGradient(w * 0.1f, w * 0.15f, w * 0.8f, 0x26963259, 0x00963259, android.graphics.Shader.TileMode.CLAMP)
        }
        p.shader = flame
        c.drawRect(0f, 0f, w, w * 1.1f, p)
        p.shader = plum
        c.drawRect(0f, 0f, w, w * 1.1f, p)
    }
    override fun setAlpha(alpha: Int) = Unit
    override fun setColorFilter(cf: android.graphics.ColorFilter?) = Unit
    @Deprecated("Deprecated in Java")
    override fun getOpacity() = android.graphics.PixelFormat.OPAQUE
}
