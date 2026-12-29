package com.zinccast.app.ui.screens

import android.content.Context
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.accessibility.AccessibilityEvent
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.ScrollView
import androidx.core.view.ViewCompat
import androidx.core.view.accessibility.AccessibilityNodeInfoCompat.AccessibilityActionCompat
import androidx.lifecycle.findViewTreeLifecycleOwner
import androidx.lifecycle.lifecycleScope
import com.zinccast.app.R
import com.zinccast.app.core.FavKey
import com.zinccast.app.core.GuideText
import com.zinccast.app.core.LEGACY_ID
import com.zinccast.app.core.LiveChannel
import com.zinccast.app.core.LiveNav
import com.zinccast.app.core.LiveNotice
import com.zinccast.app.core.LivePage
import com.zinccast.app.core.MyChannels
import com.zinccast.app.core.PlaylistKind
import com.zinccast.app.core.PlaylistLoader
import com.zinccast.app.core.PlaylistRecord
import com.zinccast.app.core.PlaylistText
import com.zinccast.app.core.TvGuides
import com.zinccast.app.core.UnavailableFavourite
import com.zinccast.app.core.UrlRedaction
import com.zinccast.app.core.ZincMotion
import com.zinccast.app.ui.components.ChannelTile
import com.zinccast.app.ui.components.SearchBox
import com.zinccast.app.ui.kit.ZType
import com.zinccast.app.ui.kit.ZincSheet
import com.zinccast.app.ui.kit.Zui
import com.zinccast.app.ui.sheets.PlaylistActionsSheet
import com.zinccast.app.ui.sheets.UnavailableFavouriteSheet
import com.zinccast.app.zinc
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * The Live destination: user-managed playlists only (M3U/M3U8 links and imported files).
 *
 * Root: the person's favourite channels of all playlists and the ones watched lately, with a chip
 * per playlist and one search over all of them; playlists themselves are behind "Playlists".
 * Until there is a favourite or a recent channel it lists the playlists instead (or says how to
 * add one). Sub-pages (Add playlist, Channels) live on a [LiveNav] stack.
 */
class LiveScreen(context: Context) : FrameLayout(context) {

    /** One row on the Root page. Prepared off the main thread by the activity. */
    data class Row(
        val record: PlaylistRecord, val channelCount: Int?, val updatedAt: Long?, val lastFailureTitle: String?,
        /** An imported file saved before channels kept what they need to play (DL-34). */
        val importAgain: Boolean = false,
    )

    // ---- set by the activity
    var loaderFactory: ((PlaylistRecord) -> PlaylistLoader)? = null
    var onBackStateChanged: (() -> Unit)? = null
    var onLiveChannel: ((LiveChannel, List<LiveChannel>) -> Unit)? = null
    var onAddUrl: ((url: String, title: String?) -> Unit)? = null      // activity validates further, downloads, saves; then calls showAddResult / openPlaylist
    var onCancelAdd: (() -> Unit)? = null
    var onPickFile: (() -> Unit)? = null                                 // add a new FILE playlist
    var onImportAgain: ((PlaylistRecord) -> Unit)? = null               // FILE kind: pick a file for this playlist
    var onRename: ((PlaylistRecord, String) -> Unit)? = null
    var onRemove: ((PlaylistRecord) -> Unit)? = null                     // called after the user confirmed
    var onCopyLink: ((String) -> Unit)? = null
    var onToggleFavorite: ((PlaylistRecord, FavKey, Boolean, Long) -> Unit)? = null
    var onUnavailableAction: ((UnavailableFavourite, action: String /* "open" | "copy" | "remove" */) -> Unit)? = null
    var onDismissNotice: ((LiveNotice) -> Unit)? = null
    var unavailableProvider: ((PlaylistRecord, (List<UnavailableFavourite>) -> Unit) -> Unit)? = null  // async, legacy only

    /** A tile or a row was held: everything that can be done with a channel. */
    var onChannelMore: ((LiveChannel, List<LiveChannel>) -> Unit)? = null
    /** Finds channels in all playlists. Runs off the main thread. */
    var searchChannels: (suspend (words: String) -> List<LiveChannel>)? = null

    private val nav = LiveNav()
    private val rootPage = ScrollView(context)
    private val rootColumn = Zui.vbox(context)
    private val noticesContainer = Zui.vbox(context)
    private val playlistsContainer = FrameLayout(context)
    private val playlistsButton = Zui.iconButton(context, R.drawable.ic_zinc_more, "Playlists") { showPlaylists() }
    private val search = SearchBox(context, "Search channels") { showFound(it) }
    private val chips = Zui.hbox(context)
    private val chipsScroll = HorizontalScrollView(context)
    private val mineContainer = Zui.vbox(context)
    private val foundContainer = Zui.vbox(context)
    private var mine = MyChannels.Found(emptyList(), emptyList())
    private var onNow: (LiveChannel) -> String? = { null }
    private var onTvUrl: String? = null
    private var findJob: Job? = null
    private val pageHost = FrameLayout(context)
    private val addPage = AddPlaylistPage(context, onBack = { handleBack() })

    private var pageView: View? = null
    private var pageJob: Job? = null
    private val loaders = HashMap<String, PlaylistLoader>()
    private var openLoader: PlaylistLoader? = null
    private var bottomInset = 0
    private var canAddPlaylists = true
    private var currentRows: List<Row> = emptyList()
    private var pendingOpenId: String? = null
    private var isAdding = false

    init {
        setBackgroundColor(context.getColor(R.color.zinc_surface_0))

        addPage.onAddUrl = { url, title -> onAddUrl?.invoke(url, title) }
        addPage.onPickFile = { onPickFile?.invoke() }
        addPage.onCancel = { onCancelAdd?.invoke() }

        rootColumn.setPadding(Zui.dp(context, Zui.S5), Zui.dp(context, 16), Zui.dp(context, Zui.S5), 0)
        rootColumn.addView(Zui.hbox(context).apply {
            addView(Zui.text(context, ZType.DISPLAY, value = "Live TV").apply { ViewCompat.setAccessibilityHeading(this, true) },
                Zui.lp(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            minimumHeight = Zui.dp(context, 48)
            addView(playlistsButton)
        }, Zui.lp().apply { bottomMargin = Zui.dp(context, 10) })

        noticesContainer.visibility = GONE
        rootColumn.addView(noticesContainer)

        rootColumn.addView(search, Zui.lp().apply { bottomMargin = Zui.dp(context, 6) })
        chipsScroll.isHorizontalScrollBarEnabled = false
        chipsScroll.addView(chips)
        rootColumn.addView(chipsScroll, Zui.lp().apply { bottomMargin = Zui.dp(context, 10) })
        rootColumn.addView(foundContainer)
        rootColumn.addView(mineContainer)
        rootColumn.addView(playlistsContainer)
        arrange()

        rootPage.addView(rootColumn)
        rootPage.clipToPadding = false
        addView(rootPage, LayoutParams(-1, -1))
        addView(pageHost.apply { visibility = GONE }, LayoutParams(-1, -1))
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        Zui.constrainWidth(rootColumn, w)
        val fit = ((w - rootColumn.paddingLeft - rootColumn.paddingRight) / Zui.dp(context, TILE_DP)).coerceAtLeast(2)
        if (fit != tileColumns) { tileColumns = fit; post(::buildMine) }
    }

    // ---- the person's own channels

    private var tileColumns = 3
    private val hasMine get() = mine.favourites.isNotEmpty() || mine.recent.isNotEmpty()
    private val searching get() = search.edit.text.isNotBlank()

    /** Favourites and recent channels of all playlists; [onNow] is what the guide says is on. */
    fun bindMine(found: MyChannels.Found, onNow: (LiveChannel) -> String? = { null }) {
        this.onNow = onNow
        mine = found
        buildMine()
        arrange()
    }

    /** The channel on the TV, or null. */
    fun setCasting(url: String?) {
        if (url == onTvUrl) return
        onTvUrl = url
        buildMine()
    }

    private fun arrange() {
        val has = currentRows.isNotEmpty()
        fun show(v: View, on: Boolean) { v.visibility = if (on) VISIBLE else GONE }
        show(playlistsButton, has)
        show(search, has)
        show(chipsScroll, has && hasMine && !searching)
        show(foundContainer, has && searching)
        show(mineContainer, has && hasMine && !searching)
        show(playlistsContainer, !has || (!hasMine && !searching))
    }

    private fun buildMine() {
        mineContainer.removeAllViews()
        if (!hasMine) return
        val favourites = mine.favourites.map { it.channel }
        if (favourites.isEmpty()) {
            mineContainer.addView(Zui.text(context, ZType.BODY, R.color.zinc_text_secondary,
                "Channels that you give a star wait here.").apply { setPadding(0, Zui.dp(context, 4), 0, Zui.dp(context, 8)) })
        }
        // Tiles as far as a glance reaches; what is beyond them is found with the search.
        favourites.take(MAX_TILES).chunked(tileColumns).forEach { line ->
            mineContainer.addView(Zui.hbox(context).apply {
                gravity = Gravity.TOP
                line.forEachIndexed { i, c ->
                    addView(ChannelTile(context).apply {
                        bind(c, onNow(c), onTv = c.streamUrl == onTvUrl) { onLiveChannel?.invoke(c, favourites) }
                        hold(this, c, favourites)
                    }, Zui.lp(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { if (i > 0) marginStart = Zui.dp(context, 10) })
                }
                repeat(tileColumns - line.size) { addView(View(context), Zui.lp(0, 1, 1f).apply { marginStart = Zui.dp(context, 10) }) }
            }, Zui.lp().apply { bottomMargin = Zui.dp(context, 14) })
        }
        val recent = mine.recent.map { it.channel }.filter { c -> favourites.none { it.streamUrl == c.streamUrl } }.take(MAX_RECENT)
        if (recent.isNotEmpty()) {
            mineContainer.addView(Zui.sectionHeader(context, "Recent"), Zui.lp().apply { topMargin = Zui.dp(context, 10); bottomMargin = Zui.dp(context, 4) })
            recent.forEach { mineContainer.addView(channelRow(it, recent)) }
        }
    }

    private fun hold(v: View, c: LiveChannel, list: List<LiveChannel>) {
        v.setOnLongClickListener { onChannelMore?.let { more -> more(c, list); true } ?: false }
        ViewCompat.replaceAccessibilityAction(v, AccessibilityActionCompat.ACTION_LONG_CLICK, "More options", null)
    }

    private fun channelRow(c: LiveChannel, list: List<LiveChannel>): View = Zui.hbox(context).apply {
        minimumHeight = Zui.dp(context, 64)
        addView(FrameLayout(context).apply {
            background = Zui.surface(context, R.color.zinc_surface_tile, Zui.R_MD, R.color.zinc_line_field)
            addView(Zui.text(context, ZType.LABEL, value = Zui.initials(c.name)), LayoutParams(-2, -2, Gravity.CENTER))
        }, Zui.lp(Zui.dp(context, 48), Zui.dp(context, 48)).apply { marginEnd = Zui.dp(context, 14) })
        val meta = if (c.streamUrl == onTvUrl) "On the TV" else onNow(c) ?: c.group.orEmpty()
        addView(Zui.vbox(context).apply {
            addView(Zui.text(context, ZType.BODY_STRONG, value = c.name, lines = 1))
            if (meta.isNotEmpty()) addView(Zui.text(context, ZType.META, R.color.zinc_text_secondary, meta, 1).apply { setPadding(0, Zui.dp(context, 2), 0, 0) })
        }, Zui.lp(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        contentDescription = listOf(c.name, meta).filter { it.isNotEmpty() }.joinToString(", ")
        Zui.pressable(this, Zui.R_LG, scale = false)
        setOnClickListener { onLiveChannel?.invoke(c, list) }
        hold(this, c, list)
        layoutParams = Zui.lp()
    }

    private fun buildChips() {
        chips.removeAllViews()
        fun add(label: String, on: Boolean, click: () -> Unit) = chips.addView(Zui.chip(context, label, on) { click() },
            Zui.lp(-2, Zui.dp(context, 48)).apply { marginEnd = Zui.dp(context, 8) })
        add("Favourites", true) {}
        currentRows.forEach { r -> add(UrlRedaction.safeTitle(r.record.title), false) { openPlaylist(r.record.id) } }
    }

    private fun showFound(typed: String) {
        findJob?.cancel()
        arrange()
        val words = typed.trim()
        if (words.isEmpty()) { foundContainer.removeAllViews(); return }
        val find = searchChannels ?: return
        findJob = findViewTreeLifecycleOwner()?.lifecycleScope?.launch {
            delay(150)
            val list = find(words)
            foundContainer.removeAllViews()
            if (list.isEmpty()) foundContainer.addView(Zui.text(context, ZType.BODY, R.color.zinc_text_secondary, "No channel has “$words” in its name.")
                .apply { setPadding(0, Zui.dp(context, 12), 0, 0) })
            list.forEach { foundContainer.addView(channelRow(it, list)) }
        }
    }

    /** All playlists with their options, and the way to add one. */
    private fun showPlaylists() {
        val sheet = ZincSheet(context, "Playlists")
        sheet.body.addView(buildPlaylistsList(currentRows, header = false) { sheet.dismiss() })
        if (canAddPlaylists) sheet.body.addView(Zui.secondaryButton(context, "Add playlist", R.drawable.ic_zinc_plus) { sheet.dismiss(); showAddPage() },
            Zui.lp(h = Zui.dp(context, 48)).apply { topMargin = Zui.dp(context, 14) })
        sheet.show()
    }

    // ---- called by the activity (main thread)

    fun bindPlaylists(rows: List<Row>, canAdd: Boolean) {
        currentRows = rows
        canAddPlaylists = canAdd
        playlistsContainer.removeAllViews()

        if (rows.isEmpty()) {
            playlistsContainer.addView(buildEmptyState())
        } else {
            playlistsContainer.addView(buildPlaylistsList(rows))
        }
        buildChips()
        arrange()

        val pending = pendingOpenId
        if (pending != null && rows.any { it.record.id == pending }) {
            pendingOpenId = null
            openPlaylist(pending)
        }
    }

    fun bindNotices(notices: List<LiveNotice>) {
        noticesContainer.removeAllViews()
        if (notices.isEmpty()) {
            noticesContainer.visibility = GONE
            return
        }
        noticesContainer.visibility = VISIBLE
        notices.forEachIndexed { index, notice ->
            val card = buildNoticeCard(index, notice)
            noticesContainer.addView(card, Zui.lp().apply { bottomMargin = Zui.dp(context, 10) })
        }
    }

    fun showLoadingPlaylists() {
        playlistsContainer.removeAllViews()
        playlistsContainer.addView(Zui.skeleton(context, 4, "Loading playlists", tileDp = 40))
    }

    fun showAddPage(prefillUrl: String = "") {
        isAdding = false
        pendingOpenId = null
        closePage()
        val page = nav.openAdd()
        addPage.showForm(prefillUrl, canAdd = canAddPlaylists)
        showPage(page)
    }

    fun showAdding(label: String) {
        if (nav.current != LivePage.Add) {
            closePage()
            val page = nav.openAdd()
            showPage(page)
        }
        isAdding = true
        addPage.showAdding(label)
        findCancelButton(addPage)?.minimumHeight = Zui.dp(context, 48)
    }

    fun updateAddingProgress(stage: String) {
        if (isAdding) {
            addPage.updateAddingStage(stage)
        }
    }

    private fun findCancelButton(v: View): View? {
        if (v is android.widget.TextView && v.text == "Cancel") return v
        if (v is ViewGroup) {
            for (i in 0 until v.childCount) {
                val found = findCancelButton(v.getChildAt(i))
                if (found != null) return found
            }
        }
        return null
    }

    fun showAddError(title: String, body: String) {
        isAdding = false
        if (nav.current != LivePage.Add) {
            closePage()
            val page = nav.openAdd()
            showPage(page)
        }
        addPage.showError(title, body)
    }

    fun openPlaylist(id: String) {
        if (currentRows.none { it.record.id == id }) {
            pendingOpenId = id
            return
        }
        pendingOpenId = null
        closePage()
        val page = nav.openChannels(id)
        showPage(page)
    }

    fun favoritesChanged(id: String, favorites: Set<FavKey>) {
        val page = pageView as? ChannelsPage
        if (page != null && page.record.id == id) {
            page.setFavorites(favorites)
        }
    }

    fun favoritesChanged(id: String, key: FavKey, gen: Long, favorites: Set<FavKey>) {
        val page = pageView as? ChannelsPage
        if (page != null && page.record.id == id) {
            page.favoritesChanged(key, gen, favorites)
        }
    }

    fun favoriteFailed(id: String, key: FavKey, wasOn: Boolean) {
        val page = pageView as? ChannelsPage
        if (page != null && page.record.id == id) {
            page.revertFavorite(key, wasOn)
        }
    }

    fun favoriteFailed(id: String, key: FavKey, gen: Long, wasOn: Boolean) {
        val page = pageView as? ChannelsPage
        if (page != null && page.record.id == id) {
            page.revertFavorite(key, gen, wasOn)
        }
    }

    fun playlistRenamed(id: String, newTitle: String) {
        currentRows = currentRows.map {
            if (it.record.id == id) it.copy(record = it.record.copy(title = newTitle)) else it
        }
        val cur = nav.current
        if (cur is LivePage.Channels && cur.playlistId == id) {
            closePage()
            showPage(cur)
        }
    }

    fun unavailableChanged(id: String, list: List<UnavailableFavourite>) {
        val page = pageView as? ChannelsPage
        if (page != null && page.record.id == id) {
            page.setUnavailable(list)
        }
    }

    fun reloadPlaylist(id: String) {
        loaders[id]?.reload()
    }

    fun playlistRemoved(id: String) {
        if (pendingOpenId == id) pendingOpenId = null
        loaders.remove(id)?.cancel()
        context.zinc.guides.remove(id)
        val cur = nav.current
        if (cur is LivePage.Channels && cur.playlistId == id) {
            handleBack()
        }
    }

    fun setBottomInset(px: Int) {
        bottomInset = px
        rootPage.setPadding(0, 0, 0, px + Zui.dp(context, Zui.S6))
        addPage.setBottomInset(px)
        (pageView as? ChannelsPage)?.setBottomInset(px)
    }

    /** Pops one Live page. Returns false when the root list is showing. */
    fun handleBack(): Boolean {
        pendingOpenId = null
        if (!nav.canGoBack) {
            if (!searching) return false
            search.edit.setText("")
            search.hideKeyboard()
            return true
        }
        if (nav.current == LivePage.Add && isAdding) {
            isAdding = false
            onCancelAdd?.invoke()
        }
        closePage()
        nav.back()
        showPage(nav.current)
        return true
    }

    val isShowingSubPage: Boolean get() = nav.canGoBack || searching

    // ---- internal helpers

    private fun buildEmptyState(): View {
        val col = Zui.vbox(context).apply {
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(0, Zui.dp(context, 32), 0, Zui.dp(context, 24))
        }
        col.addView(FrameLayout(context).apply {
            background = Zui.rounded(context, context.getColor(R.color.zinc_surface_control), 26f)
            layoutParams = Zui.lp(Zui.dp(context, 52), Zui.dp(context, 52)).apply {
                bottomMargin = Zui.dp(context, Zui.S4)
                gravity = Gravity.CENTER_HORIZONTAL
            }
            addView(Zui.icon(context, R.drawable.ic_zinc_tv, 24).apply {
                layoutParams = FrameLayout.LayoutParams(Zui.dp(context, 24), Zui.dp(context, 24), Gravity.CENTER)
            })
        })
        col.addView(Zui.text(context, ZType.TITLE_S, value = "Add your own playlist").apply {
            gravity = Gravity.CENTER
            ViewCompat.setAccessibilityHeading(this, true)
        })
        col.addView(Zui.text(context, ZType.BODY, R.color.zinc_text_secondary,
            "Zinc Cast doesn't provide TV channels. Add a playlist you have the right to use.").apply {
            gravity = Gravity.CENTER
            setPadding(0, Zui.dp(context, 6), 0, Zui.dp(context, Zui.S5))
        })
        col.addView(Zui.primaryButton(context, "Add playlist link", R.drawable.ic_zinc_link) {
            showAddPage()
        }.apply {
            layoutParams = Zui.lp(ViewGroup.LayoutParams.WRAP_CONTENT, Zui.dp(context, 48)).apply {
                bottomMargin = Zui.dp(context, 8)
            }
        })
        col.addView(Zui.ghostButton(context, "Import a downloaded file", R.drawable.ic_zinc_file) {
            onPickFile?.invoke()
        }.apply {
            layoutParams = Zui.lp(ViewGroup.LayoutParams.WRAP_CONTENT, Zui.dp(context, 48))
        })
        col.addView(Zui.text(context, ZType.META, R.color.zinc_text_secondary,
            "M3U and M3U8 playlists. Links must use https; for other links, save the file first and import it.").apply {
            gravity = Gravity.CENTER
            setPadding(0, Zui.dp(context, 16), 0, 0)
        })
        return col
    }

    /** [then] runs first whenever a playlist is opened or its options are. */
    private fun buildPlaylistsList(rows: List<Row>, header: Boolean = true, then: () -> Unit = {}): View {
        val col = Zui.vbox(context)
        val title = Zui.hbox(context).apply {
            minimumHeight = Zui.dp(context, 48)
            setPadding(0, 0, 0, Zui.dp(context, 10))
            addView(Zui.text(context, ZType.TITLE_S, value = "My playlists").apply {
                layoutParams = Zui.lp(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                ViewCompat.setAccessibilityHeading(this, true)
            })
            addView(Zui.iconButton(context, R.drawable.ic_zinc_plus, "Add playlist") {
                showAddPage()
            })
        }
        if (header) col.addView(title)

        val groupedRows = rows.map { row ->
            val meta = formatRowMeta(row)
            val shortMeta = formatRowSummary(row)
            val iconRes = when {
                row.lastFailureTitle != null -> R.drawable.ic_zinc_warn
                row.record.kind == PlaylistKind.FILE -> R.drawable.ic_zinc_file
                else -> R.drawable.ic_zinc_tv
            }
            GroupedList.Row(
                title = UrlRedaction.safeTitle(row.record.title),
                meta = shortMeta,
                icon = iconRes,
                description = "${UrlRedaction.safeTitle(row.record.title)}, $meta. Double-tap to open. Actions available.",
                onClick = { then(); openPlaylist(row.record.id) },
                longPressLabel = "Playlist options",
                onLongPress = { then(); showPlaylistActions(row.record, formatRowMeta(row)) }, // its age as of now
            )
        }
        // R-09: the rights notice lives on the Add page (MyPlaylistPage), not under every list.
        col.addView(GroupedList.build(context, groupedRows))
        return col
    }

    /** R-09: the list row shows only the channel count (or what is wrong); details are in [formatRowMeta]. */
    private fun formatRowSummary(row: Row): String {
        val count = row.channelCount ?: return "Not loaded yet"
        val countStr = PlaylistText.count(count)
        return when {
            row.lastFailureTitle != null -> "$countStr · ${row.lastFailureTitle}"
            row.importAgain -> "$countStr · Import again to play all"
            else -> countStr
        }
    }

    private fun formatRowMeta(row: Row): String {
        val rec = row.record
        val hostOrFile = if (rec.kind == PlaylistKind.URL) {
            UrlRedaction.playlistLabel(rec.url)
        } else {
            rec.fileName ?: ""
        }

        if (row.channelCount == null) {
            return "Not loaded yet · $hostOrFile"
        }

        val countStr = PlaylistText.count(row.channelCount)

        if (row.lastFailureTitle != null) {
            return "$countStr · ${row.lastFailureTitle}"
        }

        if (row.importAgain) {
            return "$countStr · $hostOrFile · An older version saved this file without the details some channels need. Import it again to play them."
        }

        if (rec.id == LEGACY_ID) {
            return "$countStr · Moved from your previous playlist"
        }

        val now = System.currentTimeMillis()
        if (rec.kind == PlaylistKind.URL) {
            val updatedStr = if (row.updatedAt != null) PlaylistText.updated(row.updatedAt, now) else "Updated recently"
            return "$countStr · $hostOrFile · $updatedStr"
        } else {
            val updatedStr = if (row.updatedAt != null) {
                PlaylistText.updated(row.updatedAt, now).removePrefix("Updated ")
            } else "recently"
            return "$countStr · $hostOrFile · Imported $updatedStr"
        }
    }

    private fun showPlaylistActions(rec: PlaylistRecord, meta: String) {
        PlaylistActionsSheet(
            context = context,
            title = UrlRedaction.safeTitle(rec.title),
            meta = meta,
            kind = rec.kind,
            url = rec.url,
            onRename = { newTitle -> onRename?.invoke(rec, newTitle) },
            onRefresh = { loaders[rec.id]?.refresh() },
            onImportAgain = { onImportAgain?.invoke(rec) },
            onCopy = { url -> onCopyLink?.invoke(url) },
            onRemove = { onRemove?.invoke(rec) },
            guide = GuideText.summary(context.zinc.guides.links(rec.id), context.zinc.guides.state.value.takeIf { it.playlistId == rec.id } ?: TvGuides.State(), System.currentTimeMillis()),
            guideLink = context.zinc.guides.links(rec.id).own,
            onGuideLink = { context.zinc.guides.setOwn(rec.id, it) },
        ).show()
    }

    private fun buildNoticeCard(index: Int, notice: LiveNotice): View {
        val isWarn = notice is LiveNotice.RecoveredL2 ||
            notice is LiveNotice.Unreadable ||
            notice is LiveNotice.LegacyUnreadable
        val iconRes = if (isWarn) R.drawable.ic_zinc_warn else R.drawable.ic_zinc_info
        val iconTint = if (isWarn) R.color.zinc_status_warning else R.color.zinc_accent

        val text = when (notice) {
            is LiveNotice.RecoveredL2 -> {
                val titles = notice.titles.map { UrlRedaction.safeTitle(it) }
                if (titles.size == 1) {
                    "Some details of ‘${titles[0]}’ couldn't be read. It was restored from its saved channel list, but its favourites couldn't be restored and its name may have changed."
                } else {
                    val titlesStr = when {
                        titles.size == 2 -> "‘${titles[0]}’ and ‘${titles[1]}’"
                        titles.size == 3 -> "‘${titles[0]}’, ‘${titles[1]}’ and ‘${titles[2]}’"
                        else -> "‘${titles[0]}’, ‘${titles[1]}’, ‘${titles[2]}’ and ${titles.size - 3} more"
                    }
                    "Some details of $titlesStr couldn't be read. They were restored from their saved channel lists, but their favourites couldn't be restored and their names may have changed."
                }
            }
            is LiveNotice.Unreadable -> {
                if (notice.count == 1) {
                    "1 playlist couldn't be read and isn't shown."
                } else {
                    "${notice.count} playlists couldn't be read and aren't shown."
                }
            }
            is LiveNotice.LegacyMigrated -> {
                val a = notice.unsupportedScheme
                val b = notice.tooLong
                val c = notice.malformed
                val u = notice.unavailableFavourites
                val n = a + b + c
                val parts = mutableListOf<String>()
                if (a == 1) parts.add("1 uses rtmp, rtsp, udp or rtp")
                else if (a > 1) parts.add("$a use rtmp, rtsp, udp or rtp")
                if (b == 1) parts.add("1 link is too long")
                else if (b > 1) parts.add("$b links are too long")
                if (c == 1) parts.add("1 link isn't valid")
                else if (c > 1) parts.add("$c links aren't valid")

                val base = if (n > 0) {
                    val reasonStr = if (parts.isNotEmpty()) " (${parts.joinToString("; ")})" else ""
                    if (n == 1) {
                        "Your playlist is now in My playlists. 1 channel wasn't carried over because Zinc Cast can't play its link$reasonStr."
                    } else {
                        "Your playlist is now in My playlists. $n channels weren't carried over because Zinc Cast can't play their links$reasonStr."
                    }
                } else {
                    "Your playlist is now in My playlists."
                }
                if (u > 0) {
                    val favSentence = if (u == 1) {
                        "Your favourite among them is kept under Favourites › Unavailable, where you can open it in another app."
                    } else {
                        "Your favourites among them are kept under Favourites › Unavailable, where you can open them in another app."
                    }
                    "$base $favSentence"
                } else {
                    base
                }
            }
            LiveNotice.LegacyDeferred -> {
                "Your previous playlist is too large to move automatically (more than 200,000 channels or favourites). It's still saved on this phone. To use it here, add it again from a link or a downloaded file."
            }
            LiveNotice.LegacyUnreadable -> {
                "Your previous playlist couldn't be read, so it wasn't moved. It's kept on this phone. Add it again from a link or a downloaded file."
            }
        }

        return Zui.hbox(context).apply {
            background = Zui.surface(context, R.color.zinc_surface_raised, Zui.R_MD, R.color.zinc_line_field)
            setPadding(Zui.dp(context, 14), Zui.dp(context, 10), Zui.dp(context, 4), Zui.dp(context, 10))
            addView(Zui.icon(context, iconRes, 18, iconTint).apply {
                (layoutParams as LinearLayout.LayoutParams).marginEnd = Zui.dp(context, 10)
            })
            addView(Zui.vbox(context).apply {
                layoutParams = Zui.lp(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                addView(Zui.text(context, ZType.BODY, value = text))
            })
            val dismissBtn = Zui.ghostButton(context, "Dismiss") {}.apply {
                minHeight = Zui.dp(context, 44)
            }
            dismissBtn.setOnClickListener {
                dismissBtn.isEnabled = false
                onDismissNotice?.invoke(notice)
            }
            addView(dismissBtn)
            accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
        }
    }

    private fun closePage() {
        pageJob?.cancel()
        pageJob = null
        openLoader?.cancel()
        openLoader = null
    }

    private fun showPage(page: LivePage) {
        // The keyboard of the page before would cover this one.
        findFocus()?.let { context.getSystemService(android.view.inputmethod.InputMethodManager::class.java)?.hideSoftInputFromWindow(it.windowToken, 0) }
        val view: View? = when (page) {
            LivePage.Root -> null
            LivePage.Add -> addPage.apply { setBottomInset(bottomInset) }
            is LivePage.Channels -> {
                val pageView = channelsPage(page.playlistId)
                if (pageView == null) {
                    nav.toRoot()
                    null
                } else {
                    pageView
                }
            }
        }
        pageHost.removeAllViews()
        pageView = view
        if (view == null) {
            fade(pageHost, show = false)
            rootPage.importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_AUTO
        } else {
            (view.parent as? ViewGroup)?.removeView(view)
            pageHost.addView(view, LayoutParams(-1, -1))
            fade(pageHost, show = true)
            rootPage.importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
            view.post { view.sendAccessibilityEvent(AccessibilityEvent.TYPE_VIEW_FOCUSED) }
        }
        onBackStateChanged?.invoke()
    }

    private fun channelsPage(id: String): View? {
        val factory = loaderFactory ?: return null
        val row = currentRows.firstOrNull { it.record.id == id } ?: return null
        val record = row.record
        val loader = loaders.getOrPut(id) { factory(record) }
        openLoader = loader

        val page = ChannelsPage(
            context = context,
            record = record,
            onBack = { handleBack() },
            onChannel = { c, list -> onLiveChannel?.invoke(c, list) },
            onChannelMore = { c, list -> (onChannelMore ?: onLiveChannel)?.invoke(c, list) },
            onRefresh = { loader.refresh() },
            onCancelLoad = { loader.cancel() },
            onImportAgain = { onImportAgain?.invoke(record) },
            onMenu = { showPlaylistActions(record, formatRowMeta(row)) },
            onToggleFavorite = { key, newState, gen -> onToggleFavorite?.invoke(record, key, newState, gen) },
            onUnavailable = { entry ->
                UnavailableFavouriteSheet(
                    context = context,
                    entry = entry,
                    onOpen = { onUnavailableAction?.invoke(entry, "open") },
                    onCopy = { onUnavailableAction?.invoke(entry, "copy") },
                    onRemove = { onUnavailableAction?.invoke(entry, "remove") },
                ).show()
            },
        ).apply { setBottomInset(bottomInset) }

        page.setFavorites(record.favorites.toSet())

        if (record.id == LEGACY_ID) {
            unavailableProvider?.invoke(record) { unavList ->
                page.setUnavailable(unavList)
            }
        }

        val owner = findViewTreeLifecycleOwner()
        if (owner != null) {
            val guides = context.zinc.guides
            pageJob = owner.lifecycleScope.launch {
                launch { guides.state.collect { page.setGuide(it.guide.takeIf { _ -> it.playlistId == id }) } }
                loader.state.collect {
                    page.render(it, System.currentTimeMillis())
                    if (!it.loading) it.snapshot?.let { s -> guides.open(id, s.channels) }
                }
            }
        }
        loader.open()
        return page
    }

    private fun fade(v: View, show: Boolean) {
        v.animate().cancel()
        if (ZincMotion.reduced(context)) {
            v.alpha = 1f
            v.visibility = if (show) VISIBLE else GONE
            return
        }
        if (show) {
            if (v.visibility != VISIBLE) {
                v.alpha = 0f
                v.visibility = VISIBLE
            }
            v.animate().alpha(1f).setDuration(160).start()
        } else {
            v.animate().alpha(0f).setDuration(120).withEndAction {
                v.visibility = GONE
                v.alpha = 1f
            }.start()
        }
    }

    private companion object {
        const val TILE_DP = 104
        const val MAX_TILES = 60
        const val MAX_RECENT = 8
    }
}
