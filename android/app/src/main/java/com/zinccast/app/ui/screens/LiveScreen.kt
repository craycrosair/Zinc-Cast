package com.zinccast.app.ui.screens

import android.content.Context
import android.text.Editable
import android.text.TextWatcher
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.zinccast.app.R
import com.zinccast.app.core.Input
import com.zinccast.app.model.Channel
import com.zinccast.app.model.Playlist
import com.zinccast.app.ui.kit.Zui
import com.zinccast.app.ui.kit.Zui.margins
import com.zinccast.app.ui.kit.ZType

/**
 * Live (V1–V5, V7): the user's own IPTV playlist. Zinc Cast supplies no channels. Guide data
 * (XMLTV) is not implemented, so no programme names are shown — never invented.
 */
class LiveScreen(context: Context) : FrameLayout(context) {

    var onImport: ((String) -> Unit)? = null
    var onChannel: ((Channel) -> Unit)? = null
    var onToggleFavorite: ((Channel) -> Unit)? = null
    var onMenu: (() -> Unit)? = null

    private val header = Zui.hbox(context)
    private val menuButton: View
    private val content = FrameLayout(context)
    private val listColumn = Zui.vbox(context)
    private val chipsRow = Zui.hbox(context)
    private val filter: EditText
    private val list = RecyclerView(context)
    private val adapter = ChannelAdapter()
    private val noMatch = Zui.text(context, ZType.BODY, R.color.zinc_text_secondary, "No channels match.")
    private var playlist: Playlist? = null
    private var group: String? = null   // null = All, "\u0000fav" = Favourites
    private var query = ""
    private var bottomInset = 0
    private var lastLink = ""

    init {
        setBackgroundColor(context.getColor(R.color.zinc_surface_0))
        header.setPadding(Zui.dp(context, Zui.S5), Zui.dp(context, 16), Zui.dp(context, 8), Zui.dp(context, 8))
        header.addView(Zui.text(context, ZType.DISPLAY, value = "Live").apply {
            androidx.core.view.ViewCompat.setAccessibilityHeading(this, true); layoutParams = Zui.lp(0, -2, 1f)
        })
        menuButton = Zui.iconButton(context, R.drawable.ic_zinc_list, "Playlist options") { onMenu?.invoke() }
        header.addView(menuButton)
        addView(header, LayoutParams(-1, -2))

        filter = EditText(context).apply {
            Zui.style(this, ZType.BODY)
            background = null
            hint = "Search channels"
            setHintTextColor(context.getColor(R.color.zinc_text_secondary))
            setTextColor(context.getColor(R.color.zinc_text_primary))
            isSingleLine = true
            imeOptions = EditorInfo.IME_ACTION_SEARCH
            layoutParams = Zui.lp(0, Zui.dp(context, 44), 1f)
            addTextChangedListener(object : TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) = Unit
                override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) { query = s.toString(); apply() }
                override fun afterTextChanged(s: Editable?) = Unit
            })
        }
        listColumn.addView(Zui.hbox(context).apply {
            background = Zui.surface(context, R.color.zinc_surface_field, 22f, R.color.zinc_line_field)
            setPadding(Zui.dp(context, 14), 0, Zui.dp(context, 8), 0)
            addView(Zui.icon(context, R.drawable.ic_zinc_search, 18).apply { (layoutParams as MarginLayoutParams).marginEnd = Zui.dp(context, 10) })
            addView(filter)
        }, Zui.lp().apply { setMargins(Zui.dp(context, Zui.S5), 0, Zui.dp(context, Zui.S5), Zui.dp(context, 10)) })
        listColumn.addView(HorizontalScrollView(context).apply {
            isHorizontalScrollBarEnabled = false; clipToPadding = false
            setPadding(Zui.dp(context, Zui.S5), 0, Zui.dp(context, Zui.S5), 0)
            addView(chipsRow)
        }, Zui.lp().apply { bottomMargin = Zui.dp(context, 8) })
        list.layoutManager = LinearLayoutManager(context)
        list.adapter = adapter
        list.clipToPadding = false
        listColumn.addView(FrameLayout(context).apply {
            addView(list, LayoutParams(-1, -1))
            addView(noMatch.apply { visibility = GONE; gravity = Gravity.CENTER }, LayoutParams(-1, -2, Gravity.TOP).apply { topMargin = Zui.dp(context, 40) })
        }, Zui.lp(h = 0, weight = 1f))
        content.addView(listColumn, LayoutParams(-1, -1))
        addView(content, LayoutParams(-1, -1).apply { topMargin = Zui.dp(context, 72) })
        showOnboarding()
    }

    fun setBottomInset(px: Int) {
        bottomInset = px
        list.setPadding(Zui.dp(context, Zui.S5), 0, Zui.dp(context, Zui.S5), px + Zui.dp(context, Zui.S6))
        content.setPadding(0, 0, 0, 0)
    }

    fun bind(p: Playlist?) {
        playlist = p
        if (p == null) { showOnboarding(); return }
        menuButton.visibility = VISIBLE
        content.getChildAt(0).let { if (it !== listColumn) { content.removeAllViews(); content.addView(listColumn, LayoutParams(-1, -1)) } }
        buildChips(p)
        apply()
    }

    private fun buildChips(p: Playlist) {
        chipsRow.removeAllViews()
        val groups = p.channels.flatMap { groupsOf(it) }.groupingBy { it }.eachCount()
            .entries.sortedByDescending { it.value }.map { it.key }.take(30)
        val entries = listOf<Pair<String, String?>>("All" to null, "Favourites" to FAV) + groups.map { it to it }
        if (group != null && entries.none { it.second == group }) group = null
        entries.forEach { (label, key) ->
            chipsRow.addView(Zui.chip(context, label, key == group) { group = key; buildChips(p); apply() }.apply {
                layoutParams = Zui.lp(-2, Zui.dp(context, 40)).apply { marginEnd = Zui.dp(context, 8) }
            })
        }
    }

    private fun apply() {
        val p = playlist ?: return
        val q = query.trim().lowercase()
        val shown = p.channels.filter { c ->
            (group == null || (group == FAV && c.favorite) || group in groupsOf(c)) &&
                (q.isEmpty() || c.name.lowercase().contains(q) || c.group?.lowercase()?.contains(q) == true)
        }
        adapter.submit(shown)
        noMatch.text = if (group == FAV && q.isEmpty()) "No favourites yet. Tap the star on a channel to add it." else "No channels match."
        noMatch.visibility = if (shown.isEmpty()) VISIBLE else GONE
    }

    // ---------------------------------------------------------------- V1 / V2 / V5
    fun showOnboarding(prefill: String = lastLink, error: String? = null) {
        menuButton.visibility = if (playlist != null) VISIBLE else GONE
        val ctx = context
        val col = Zui.vbox(ctx).apply { setPadding(Zui.dp(ctx, Zui.S5), Zui.dp(ctx, 8), Zui.dp(ctx, Zui.S5), 0) }
        col.addView(FrameLayout(ctx).apply {
            background = Zui.rounded(ctx, ctx.getColor(R.color.zinc_surface_control), 26f)
            layoutParams = Zui.lp(Zui.dp(ctx, 52), Zui.dp(ctx, 52)).apply { bottomMargin = Zui.dp(ctx, Zui.S4) }
            addView(Zui.icon(ctx, R.drawable.ic_zinc_live, 24).apply { layoutParams = LayoutParams(Zui.dp(ctx, 24), Zui.dp(ctx, 24), Gravity.CENTER) })
        })
        col.addView(Zui.text(ctx, ZType.TITLE_S, value = if (error != null) "Couldn't import the playlist" else "Add your IPTV playlist").apply { androidx.core.view.ViewCompat.setAccessibilityHeading(this, true) })
        col.addView(Zui.text(ctx, ZType.BODY, R.color.zinc_text_secondary,
            error ?: "Paste an M3U playlist link from your provider. Zinc Cast doesn't supply channels; it plays the ones you add.").apply {
            setPadding(0, Zui.dp(ctx, 6), 0, Zui.dp(ctx, Zui.S5))
            if (error != null) { setTextColor(ctx.getColor(R.color.zinc_status_danger)); accessibilityLiveRegion = ACCESSIBILITY_LIVE_REGION_POLITE }
        })
        val label = Zui.text(ctx, ZType.EYEBROW, R.color.zinc_text_secondary, "Playlist link (M3U)")
        col.addView(label)
        val field = EditText(ctx).apply {
            Zui.style(this, ZType.BODY)
            setText(prefill)
            hint = "https://"
            setHintTextColor(ctx.getColor(R.color.zinc_text_tertiary))
            setTextColor(ctx.getColor(R.color.zinc_text_primary))
            background = Zui.surface(ctx, R.color.zinc_surface_field, Zui.R_LG, R.color.zinc_line_field)
            setPadding(Zui.dp(ctx, 14), 0, Zui.dp(ctx, 14), 0)
            isSingleLine = true
            inputType = EditorInfo.TYPE_CLASS_TEXT or EditorInfo.TYPE_TEXT_VARIATION_URI
            imeOptions = EditorInfo.IME_ACTION_DONE
            contentDescription = "Playlist link (M3U)"
            layoutParams = Zui.lp(h = Zui.dp(ctx, 48)).apply { topMargin = Zui.dp(ctx, 6) }
        }
        col.addView(field)
        val hint = Zui.text(ctx, ZType.META, R.color.zinc_text_secondary, "Use the https link your provider gave you.").apply {
            setPadding(0, Zui.dp(ctx, 6), 0, 0)
        }
        col.addView(hint)
        val submit = {
            val link = field.text.toString().trim()
            lastLink = link
            when {
                link.isEmpty() -> hint.showError("Paste your playlist link first.")
                link.startsWith("http://", true) -> hint.showError("This link isn't secure (http). Ask your provider for an https link.")
                !Input.isValidHttpUrl(link) -> hint.showError("That doesn't look like a web link. It should start with https://")
                else -> onImport?.invoke(link)
            }
        }
        field.setOnEditorActionListener { _, id, _ -> if (id == EditorInfo.IME_ACTION_DONE) { submit(); true } else false }
        col.addView(Zui.primaryButton(ctx, if (error != null) "Try again" else "Add playlist", if (error != null) R.drawable.ic_zinc_refresh else R.drawable.ic_zinc_plus) { submit() }.apply {
            layoutParams = Zui.lp(h = Zui.dp(ctx, 48)).apply { topMargin = Zui.dp(ctx, Zui.S5) }
        })
        if (playlist != null) col.addView(Zui.ghostButton(ctx, "Back to channels", null, R.color.zinc_text_secondary) { bind(playlist) }.margins(top = 8))
        content.removeAllViews()
        content.addView(androidx.core.widget.NestedScrollView(ctx).apply { addView(col) }, LayoutParams(-1, -1))
    }

    private fun TextView.showError(msg: String) {
        text = msg; setTextColor(context.getColor(R.color.zinc_status_danger))
        accessibilityLiveRegion = ACCESSIBILITY_LIVE_REGION_POLITE
    }

    fun showImporting(link: String) {
        val ctx = context
        content.removeAllViews()
        content.addView(Zui.vbox(ctx).apply {
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(Zui.dp(ctx, Zui.S6), Zui.dp(ctx, 48), Zui.dp(ctx, Zui.S6), 0)
            addView(ProgressBar(ctx, null, android.R.attr.progressBarStyleHorizontal).apply {
                isIndeterminate = true
                indeterminateTintList = android.content.res.ColorStateList.valueOf(ctx.getColor(R.color.zinc_accent))
                layoutParams = Zui.lp(Zui.dp(ctx, 160), Zui.dp(ctx, 4))
            })
            addView(Zui.text(ctx, ZType.BODY_STRONG, value = "Importing playlist…").margins(top = 16))
            addView(Zui.text(ctx, ZType.META, R.color.zinc_text_secondary, Zui.displayHost(link)).margins(top = 4))
            accessibilityLiveRegion = ACCESSIBILITY_LIVE_REGION_POLITE
        }, LayoutParams(-1, -2))
    }

    // ---------------------------------------------------------------- rows
    private inner class ChannelAdapter : RecyclerView.Adapter<ChannelAdapter.VH>() {
        private var items: List<Channel> = emptyList()
        fun submit(l: List<Channel>) { items = l; notifyDataSetChanged() }
        override fun getItemCount() = items.size
        inner class VH(val row: LinearLayout, val letters: TextView, val name: TextView, val meta: TextView, val star: android.widget.ImageView) : RecyclerView.ViewHolder(row)

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH {
            val ctx = parent.context
            val letters = Zui.text(ctx, ZType.LABEL, R.color.zinc_text_primary).apply {
                gravity = Gravity.CENTER
                background = Zui.surface(ctx, R.color.zinc_surface_tile, Zui.R_SM, R.color.zinc_line_field)
                layoutParams = Zui.lp(Zui.dp(ctx, 52), Zui.dp(ctx, 40)).apply { marginEnd = Zui.dp(ctx, 12) }
            }
            val name = Zui.text(ctx, ZType.BODY_STRONG, value = "", lines = 2)
            val meta = Zui.text(ctx, ZType.META, R.color.zinc_text_secondary, "", 1)
            val star = Zui.iconButton(ctx, R.drawable.ic_zinc_star, "Favourite") {}
            val row = Zui.hbox(ctx).apply {
                minimumHeight = Zui.dp(ctx, 64)
                setPadding(0, Zui.dp(ctx, 6), 0, Zui.dp(ctx, 6))
                addView(letters)
                addView(Zui.vbox(ctx).apply { layoutParams = Zui.lp(0, -2, 1f); addView(name); addView(meta.apply { setPadding(0, Zui.dp(ctx, 2), 0, 0) }) })
                addView(star)
                layoutParams = RecyclerView.LayoutParams(-1, -2)
                Zui.pressable(this, Zui.R_LG)
            }
            return VH(row, letters, name, meta, star)
        }

        override fun onBindViewHolder(h: VH, position: Int) {
            val c = items[position]
            h.letters.text = Zui.initials(c.name).take(2)
            h.name.text = c.name
            h.meta.text = groupsOf(c).joinToString(" · ").ifEmpty { "No group" }
            h.star.setImageResource(if (c.favorite) R.drawable.ic_zinc_starfill else R.drawable.ic_zinc_star)
            h.star.setColorFilter(context.getColor(if (c.favorite) R.color.zinc_accent else R.color.zinc_text_icon))
            h.star.contentDescription = if (c.favorite) "Remove ${c.name} from favourites" else "Add ${c.name} to favourites"
            h.star.setOnClickListener { onToggleFavorite?.invoke(c) }
            h.row.contentDescription = "${c.name}. ${c.group ?: ""}"
            h.row.setOnClickListener { onChannel?.invoke(c) }
        }
    }

    private fun groupsOf(c: Channel): List<String> =
        c.group?.split(';')?.map { it.trim() }?.filter { it.isNotEmpty() } ?: emptyList()

    private companion object { const val FAV = "\u0000fav" }
}
