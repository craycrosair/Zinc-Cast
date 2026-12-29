package com.zinccast.app.ui.screens

import android.content.Context
import android.graphics.Rect
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import androidx.core.view.ViewCompat
import androidx.core.widget.NestedScrollView
import com.zinccast.app.R
import com.zinccast.app.core.ContinueWatching
import com.zinccast.app.core.InputIntent
import com.zinccast.app.core.LiveChannel
import com.zinccast.app.model.CastRecord
import com.zinccast.app.model.Shortcut
import com.zinccast.app.ui.components.ChannelTile
import com.zinccast.app.ui.components.Featured
import com.zinccast.app.ui.components.FeaturedCardView
import com.zinccast.app.ui.components.SearchHits
import com.zinccast.app.ui.components.ShortcutsView
import com.zinccast.app.ui.components.SmartSearchView
import com.zinccast.app.ui.components.VideoPicture
import com.zinccast.app.ui.components.VideoThumbs
import com.zinccast.app.ui.kit.GlassFrame
import com.zinccast.app.ui.kit.GlassMaterial
import com.zinccast.app.ui.kit.Zui
import com.zinccast.app.ui.kit.Zui.margins
import com.zinccast.app.ui.kit.ZType

/**
 * Home: one search over the app and the web with Settings beside it (they stay while the rest
 * scrolls under them), the featured slot, what to go on with, the person's own shortcuts and
 * favourite channels. No editorial content, nothing fabricated; a section with nothing in it isn't
 * there.
 */
class HomeScreen(context: Context) : FrameLayout(context) {

    var onOpenSettings: (() -> Unit)? = null
    var onSearch: ((InputIntent) -> Unit)? = null
    var onOpenUrl: ((String) -> Unit)? = null
    var onAddShortcut: (() -> Unit)? = null
    var onEditShortcuts: (() -> Unit)? = null
    var onResumeOnTv: ((CastRecord) -> Unit)? = null
    /** A card of "Continue watching" was tapped, or held for more. */
    var onContinue: ((ContinueWatching.Item) -> Unit)? = null
    var onContinueMore: ((ContinueWatching.Item) -> Unit)? = null
    var onChannel: ((LiveChannel) -> Unit)? = null
    var onAllChannels: (() -> Unit)? = null
    /** The results of the search came or went: Back has something to do, or not. */
    var onSearching: (() -> Unit)? = null
    var onFeaturedVisibilityChanged: ((Boolean) -> Unit)? = null

    val search = SmartSearchView(context)
    /** What the app itself has for the words typed in [search]. */
    val hits = SearchHits(context)
    val featured = FeaturedCardView(context)
    private val shortcuts = ShortcutsView(context, columns = 4)
    private val shortcutsSection = Zui.vbox(context)
    private val shortcutsHeader = Zui.sectionHeader(context, "Shortcuts", "Edit") { onEditShortcuts?.invoke() }
    private val continueSection = Zui.vbox(context)
    private val continueRail = Zui.hbox(context).apply { gravity = Gravity.TOP }
    private val channelsSection = Zui.vbox(context)
    private val channelsRail = Zui.hbox(context).apply { gravity = Gravity.TOP }
    private val scroll = NestedScrollView(context)
    private val column = Zui.vbox(context)
    /** Wide windows (≥ 720 dp of content): two columns, like the tablet reference. */
    private val columns = Zui.hbox(context)
    private val leftCol = Zui.vbox(context)
    private val rightCol = Zui.vbox(context)
    private val header = Zui.hbox(context).apply { gravity = Gravity.TOP }
    private val gear = GlassFrame(context, GlassMaterial.FIELD, 26f)
    private var wide = false
    private var featuredVisible = true
    /** What the cards now show (null until the first bind). */
    private var shownContinue: List<ContinueWatching.Item>? = null
    private var shownChannels: List<LiveChannel>? = null
    private val visibleRect = Rect()

    init {
        // The logo used to name this screen; TalkBack now announces the pane instead (no visible title, §9.9).
        ViewCompat.setAccessibilityPaneTitle(this, "Home")
        scroll.isFillViewport = true
        scroll.clipToPadding = false
        scroll.background = HomeGlow(context)
        val side = Zui.dp(context, Zui.S5)
        column.setPadding(side, Zui.dp(context, HEADER_DP), side, Zui.dp(context, 120))

        search.onSubmit = { onSearch?.invoke(it); search.edit.setText(""); showHits("") }
        search.onTyped = ::showHits
        featured.layoutParams = Zui.lp()

        continueSection.addView(Zui.sectionHeader(context, "Continue watching"))
        continueSection.addView(rail(continueRail), Zui.lp())
        continueSection.visibility = GONE

        shortcutsSection.addView(shortcutsHeader)
        shortcuts.onOpen = { onOpenUrl?.invoke(it) }
        shortcuts.onAdd = { onAddShortcut?.invoke() }
        shortcutsSection.addView(shortcuts, Zui.lp())

        channelsSection.addView(Zui.sectionHeader(context, "Favourite channels", "All") { onAllChannels?.invoke() })
        channelsSection.addView(rail(channelsRail), Zui.lp())
        channelsSection.visibility = GONE

        column.addView(hits, Zui.lp())
        column.addView(columns, Zui.lp())
        columns.gravity = Gravity.TOP
        arrange(false)
        scroll.addView(column)
        scroll.setOnScrollChangeListener(NestedScrollView.OnScrollChangeListener { _, _, _, _, _ -> checkFeaturedVisible() })
        addView(scroll, LayoutParams(-1, -1))

        // The search field and the Settings gear share one row. Top-aligned: the search view grows
        // downwards when its copied-link or invalid-address row appears.
        header.setPadding(side, Zui.dp(context, 8), side, 0)
        header.addView(search, Zui.lp(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { marginEnd = Zui.dp(context, Zui.S2) })
        gear.addView(Zui.icon(context, R.drawable.ic_zinc_gear, 22), LayoutParams(Zui.dp(context, 22), Zui.dp(context, 22), Gravity.CENTER))
        gear.contentDescription = "Settings"
        gear.setOnClickListener { onOpenSettings?.invoke() }
        Zui.glassPressable(gear, 26f)
        header.addView(gear, Zui.lp(Zui.dp(context, 52), Zui.dp(context, 52)))
        addView(header, LayoutParams(-1, -2, Gravity.TOP))
        search.setBackdrop(scroll)
        gear.setBackdrop(scroll)
    }

    /** A row of cards that scrolls sideways out to the screen's edges. */
    private fun rail(cards: View) = HorizontalScrollView(context).apply {
        isHorizontalScrollBarEnabled = false
        clipToPadding = false
        addView(cards)
    }

    /**
     * Phone: one column: featured, continue watching, shortcuts, channels.
     * Wide: featured and channels on the left; continue watching and shortcuts on the right.
     */
    private fun arrange(twoColumns: Boolean) {
        wide = twoColumns
        listOf(featured, continueSection, shortcutsSection, channelsSection).forEach { (it.parent as? ViewGroup)?.removeView(it) }
        columns.removeAllViews(); leftCol.removeAllViews(); rightCol.removeAllViews()
        fun gap(dp: Int) = Zui.lp().apply { topMargin = Zui.dp(context, dp) }
        leftCol.addView(featured, gap(Zui.S1))
        val second = if (twoColumns) rightCol else leftCol
        second.addView(continueSection, gap(if (twoColumns) Zui.S1 else Zui.S6))
        second.addView(shortcutsSection, gap(Zui.S5))
        leftCol.addView(channelsSection, gap(Zui.S5))
        columns.addView(leftCol, Zui.lp(0, ViewGroup.LayoutParams.WRAP_CONTENT, if (twoColumns) 1.1f else 1f))
        if (twoColumns) columns.addView(rightCol, Zui.lp(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { marginStart = Zui.dp(context, Zui.S8) })
        shortcuts.columns = ShortcutsView.columnsFor(context).let { if (twoColumns && it == 4) 5 else it }
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        val wantWide = w / resources.displayMetrics.density >= 720
        if (wantWide != wide) post { arrange(wantWide); requestLayout() }
        featured.pictureHeight = (h * 0.17f).toInt().coerceIn(Zui.dp(context, 92), Zui.dp(context, 146))
    }

    /** Bottom padding = measured bottom stack + 24 (WCAG 2.4.11: focus never hidden by the Dock). */
    fun setBottomInset(px: Int) {
        column.setPadding(column.paddingLeft, column.paddingTop, column.paddingRight, px + Zui.dp(context, Zui.S6))
    }

    /** After Reduce transparency changed. */
    fun refreshGlass() { search.refreshGlass(); gear.refreshMode() }

    // ---------------------------------------------------------------- search

    private fun showHits(words: String) {
        val searching = words.isNotBlank()
        hits.search(words)
        columns.visibility = if (searching) GONE else VISIBLE
        if (searching) scroll.scrollTo(0, 0)
        checkFeaturedVisible()
        onSearching?.invoke()
    }

    val isSearching: Boolean get() = columns.visibility != VISIBLE

    /** Back: from the results to Home. False if there are none. */
    fun closeSearch(): Boolean {
        if (!isSearching) return false
        search.edit.setText("")
        search.dismissKeyboard()
        showHits("")
        return true
    }

    // ---------------------------------------------------------------- content

    fun bindShortcuts(items: List<Shortcut>) {
        // Nothing to edit while there are none; "Add" stays.
        shortcutsHeader.getChildAt(1)?.visibility = if (items.isEmpty()) View.INVISIBLE else View.VISIBLE
        shortcuts.bind(items)
    }

    /** Other unfinished casts (the featured one is excluded so nothing appears twice). */
    fun bindHistory(records: List<CastRecord>, featuredUrl: String?) =
        bindContinue(records.map { Featured.itemOf(it) }, featuredUrl)

    /** What to go on with; [featuredUri] is in the featured slot already. */
    fun bindContinue(items: List<ContinueWatching.Item>, featuredUri: String?) {
        val list = items.filter { it.uri != featuredUri }.take(MAX_CARDS)
        // Called on every engine event (discovery, playback): cards are a pure function of the
        // items, so identical ones keep the existing cards instead of rebuilding them.
        if (list == shownContinue) return
        shownContinue = list
        continueRail.removeAllViews()
        continueSection.visibility = if (list.isEmpty()) GONE else VISIBLE
        list.forEach { continueRail.addView(continueCard(it)) }
    }

    private fun continueCard(item: ContinueWatching.Item): View = Zui.vbox(context).apply {
        layoutParams = LinearLayout.LayoutParams(Zui.dp(context, 168), ViewGroup.LayoutParams.WRAP_CONTENT).apply { marginEnd = Zui.dp(context, Zui.S3) }
        val length = item.video?.durationMs ?: item.cast?.durationMs ?: 0
        addView(VideoPicture(context).apply {
            show(if (item.isNext) length else 0, item.fraction)
            VideoThumbs.into(art, item.video?.uri)
        }, Zui.lp(h = Zui.dp(context, 94)))
        val title = Zui.readableName(item.title)
        addView(Zui.text(context, ZType.BODY_STRONG, value = title, lines = 1).margins(top = 8))
        val state = Featured.stateOf(item)
        addView(Zui.text(context, ZType.META, R.color.zinc_text_secondary, listOfNotNull(item.episode, state).joinToString(" · "), 1).margins(top = 2))
        contentDescription = listOfNotNull("Continue $title", item.episode, state).joinToString(", ")
        Zui.pressable(this, Zui.R_LG)
        setOnClickListener { val go = onContinue; if (go != null) go(item) else item.cast?.let { c -> onResumeOnTv?.invoke(c) } }
        setOnLongClickListener { onContinueMore?.let { more -> more(item); true } ?: false }
    }

    /** The favourites of all playlists; [onNow] is what the guide says is on. */
    fun bindChannels(channels: List<LiveChannel>, onNow: (LiveChannel) -> String? = { null }) {
        val list = channels.take(MAX_CARDS)
        if (list == shownChannels) return
        shownChannels = list
        channelsRail.removeAllViews()
        channelsSection.visibility = if (list.isEmpty()) GONE else VISIBLE
        list.forEach { c ->
            channelsRail.addView(ChannelTile(context).apply { bind(c, onNow(c), onTv = false) { onChannel?.invoke(c) } },
                Zui.lp(Zui.dp(context, 104)).apply { marginEnd = Zui.dp(context, 10) })
        }
    }

    fun checkFeaturedVisible() {
        val rect = visibleRect // runs on every scroll frame: no allocation
        val visible = !isSearching && featured.getLocalVisibleRect(rect) && rect.height() > featured.height / 3
        if (visible != featuredVisible) {
            featuredVisible = visible
            onFeaturedVisibilityChanged?.invoke(visible)
        }
    }

    val isFeaturedVisible get() = featuredVisible

    private companion object {
        const val HEADER_DP = 72
        const val MAX_CARDS = 12
    }
}

/**
 * Ambient glow behind Home's top area: brand plum + flame, ≤ 55 % (Imagery rule: one per screen).
 * [around]: drawn by the view Home stands in, so that it goes on behind the status bar without an edge.
 */
internal class HomeGlow(ctx: Context, private val around: View? = null) : android.graphics.drawable.Drawable() {
    private val base = ctx.getColor(R.color.zinc_surface_0)
    private val p = android.graphics.Paint()
    // The two glows depend only on the width: built once per width, not on every draw.
    private var glowW = Float.NaN
    private var flame: android.graphics.Shader? = null
    private var plum: android.graphics.Shader? = null
    override fun draw(c: android.graphics.Canvas) {
        val b = bounds
        c.drawColor(base)
        val left = around?.paddingLeft?.toFloat() ?: 0f
        val top = around?.paddingTop?.toFloat() ?: 0f
        val w = b.width() - left - (around?.paddingRight ?: 0)
        c.translate(left, top)
        if (w != glowW) {
            glowW = w
            flame = android.graphics.RadialGradient(w * 0.85f, 0f, w * 0.9f, 0x2ECE3F1E, 0x00CE3F1E, android.graphics.Shader.TileMode.CLAMP)
            plum = android.graphics.RadialGradient(w * 0.1f, w * 0.15f, w * 0.8f, 0x26963259, 0x00963259, android.graphics.Shader.TileMode.CLAMP)
        }
        p.shader = flame
        c.drawRect(-left, -top, b.width() - left, w * 1.1f, p)
        p.shader = plum
        c.drawRect(-left, -top, b.width() - left, w * 1.1f, p)
        c.translate(-left, -top)
    }
    override fun setAlpha(alpha: Int) = Unit
    override fun setColorFilter(cf: android.graphics.ColorFilter?) = Unit
    @Deprecated("Deprecated in Java")
    override fun getOpacity() = android.graphics.PixelFormat.OPAQUE
}
