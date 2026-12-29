package com.zinccast.app.ui.screens

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.StateListDrawable
import android.text.Editable
import android.text.TextWatcher
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import androidx.core.view.ViewCompat
import androidx.core.view.accessibility.AccessibilityNodeInfoCompat.AccessibilityActionCompat
import androidx.lifecycle.findViewTreeLifecycleOwner
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.snackbar.Snackbar
import com.zinccast.app.R
import com.zinccast.app.core.ChannelFilterRunner
import com.zinccast.app.core.ChannelHandoff
import com.zinccast.app.core.FAV_CAP
import com.zinccast.app.core.FavKey
import com.zinccast.app.core.FavoriteHash
import com.zinccast.app.core.FetchStage
import com.zinccast.app.core.FavouritesState
import com.zinccast.app.core.FavouritesView
import com.zinccast.app.core.Guide
import com.zinccast.app.core.GuideText
import com.zinccast.app.core.LEGACY_ID
import com.zinccast.app.core.LiveChannel
import com.zinccast.app.core.LiveChip
import com.zinccast.app.core.LiveChips
import com.zinccast.app.core.PlaylistIndex
import com.zinccast.app.core.PlaylistKind
import com.zinccast.app.core.PlaylistProblem
import com.zinccast.app.core.PlaylistRecord
import com.zinccast.app.core.PlaylistState
import com.zinccast.app.core.PlaylistText
import com.zinccast.app.core.UnavailableFavourite
import com.zinccast.app.core.UnavailableReason
import com.zinccast.app.ui.kit.ZType
import com.zinccast.app.ui.kit.Zui
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Grouped list in one rounded container: plain rows, hairline separators, whole-row targets with
 * a pressed fill, and optional long-press. Colours come from the theme tokens only.
 */
internal object GroupedList {

    data class Row(
        val title: String,
        val meta: String? = null,
        /** Spoken label; defaults to the title. */
        val description: String? = null,
        val onClick: () -> Unit,
        /** Long-press action label for accessibility services (e.g. "Copy playlist link"). */
        val longPressLabel: String? = null,
        val onLongPress: (() -> Unit)? = null,
        /** Receives the meta line's view, for rows whose meta text changes later. */
        val metaView: ((TextView) -> Unit)? = null,
        /** Optional leading icon in a 40 dp well. */
        val icon: Int? = null,
    )

    fun build(ctx: Context, rows: List<Row>): LinearLayout = Zui.vbox(ctx).apply {
        rows.forEachIndexed { i, r -> addView(row(ctx, r, i == 0, i == rows.lastIndex)) }
    }

    fun row(ctx: Context, r: Row, first: Boolean, last: Boolean): View = Zui.vbox(ctx).apply {
        background = segment(ctx, first, last)
        foreground = Zui.focusRing(ctx, Zui.R_LG)
        isClickable = true; isFocusable = true
        val line = Zui.hbox(ctx).apply {
            minimumHeight = Zui.dp(ctx, 56)
            setPadding(Zui.dp(ctx, if (r.icon != null) 12 else Zui.S4), Zui.dp(ctx, 10), Zui.dp(ctx, 12), Zui.dp(ctx, 10))
            if (r.icon != null) addView(FrameLayout(ctx).apply {
                background = Zui.surface(ctx, R.color.zinc_surface_control, Zui.R_SM)
                layoutParams = Zui.lp(Zui.dp(ctx, 40), Zui.dp(ctx, 40)).apply { marginEnd = Zui.dp(ctx, 12) }
                addView(Zui.icon(ctx, r.icon, 20, R.color.zinc_accent).apply {
                    layoutParams = FrameLayout.LayoutParams(Zui.dp(ctx, 20), Zui.dp(ctx, 20), Gravity.CENTER)
                })
            })
            addView(Zui.vbox(ctx).apply {
                layoutParams = Zui.lp(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                addView(Zui.text(ctx, ZType.BODY_STRONG, value = r.title, lines = 2))
                if (!r.meta.isNullOrEmpty()) addView(Zui.text(ctx, ZType.META, R.color.zinc_text_secondary, r.meta, 2).apply {
                    setPadding(0, Zui.dp(ctx, 2), 0, 0)
                    r.metaView?.invoke(this)
                })
            })
            addView(Zui.icon(ctx, R.drawable.ic_zinc_chevright, 18, R.color.zinc_text_tertiary).apply {
                (layoutParams as LinearLayout.LayoutParams).marginStart = Zui.dp(ctx, 8)
            })
        }
        addView(line)
        if (!last) addView(separator(ctx))
        contentDescription = r.description ?: r.title
        setOnClickListener { r.onClick() }
        if (r.onLongPress != null) {
            setOnLongClickListener { r.onLongPress.invoke(); true }
            ViewCompat.replaceAccessibilityAction(this, AccessibilityActionCompat.ACTION_LONG_CLICK, r.longPressLabel, null)
        }
    }

    fun separator(ctx: Context) = View(ctx).apply {
        setBackgroundColor(ctx.getColor(R.color.zinc_line_field))
        layoutParams = Zui.lp(h = (Zui.dp(ctx, 1) / 2).coerceAtLeast(1)).apply { marginStart = Zui.dp(ctx, Zui.S4); marginEnd = Zui.dp(ctx, Zui.S4) } // hairline
        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
    }

    /** Card fill with rounded outer corners only; darker fill while pressed. */
    fun segment(ctx: Context, first: Boolean, last: Boolean): Drawable {
        fun shape(color: Int) = GradientDrawable().apply {
            setColor(color)
            val r = Zui.dpf(ctx, Zui.R_LG)
            val t = if (first) r else 0f; val b = if (last) r else 0f
            cornerRadii = floatArrayOf(t, t, t, t, b, b, b, b)
        }
        return StateListDrawable().apply {
            addState(intArrayOf(android.R.attr.state_pressed), shape(ctx.getColor(R.color.zinc_surface_pressed)))
            addState(intArrayOf(), shape(ctx.getColor(R.color.zinc_surface_card)))
        }
    }

    /** Back button + heading (+ trailing actions), same shape as the Settings header. */
    fun topBar(ctx: Context, title: String, backLabel: String, onBack: () -> Unit, vararg trailing: View): LinearLayout =
        Zui.hbox(ctx).apply {
            minimumHeight = Zui.dp(ctx, 56)
            // One line, never touching the screen edge (long titles ellipsise; the full title is the heading).
            setPadding(Zui.dp(ctx, 8), Zui.dp(ctx, 8), Zui.dp(ctx, if (trailing.isEmpty()) Zui.S5 else 8), 0)
            addView(Zui.iconButton(ctx, R.drawable.ic_zinc_back, backLabel) { onBack() })
            addView(Zui.text(ctx, ZType.TITLE_M, value = title, lines = 1).apply {
                contentDescription = title
                layoutParams = Zui.lp(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                ViewCompat.setAccessibilityHeading(this, true)
            })
            trailing.forEach { addView(it) }
        }
}

/**
 * One playlist's channels with real loading, empty, error, offline, cached and refreshing
 * states (derived from [PlaylistState]). Channels are filtered and indexed asynchronously.
 */
internal class ChannelsPage(
    context: Context,
    val record: PlaylistRecord,
    onBack: () -> Unit,
    /** The tapped channel and the list it was tapped in (for channel up/down in the player). */
    private val onChannel: (LiveChannel, List<LiveChannel>) -> Unit,
    /** It was held: everything that can be done with it. */
    private val onChannelMore: (LiveChannel, List<LiveChannel>) -> Unit,
    private val onRefresh: () -> Unit,
    private val onCancelLoad: () -> Unit,
    private val onImportAgain: () -> Unit,
    private val onMenu: () -> Unit,
    private val onToggleFavorite: (FavKey, Boolean, Long) -> Unit,
    private val onUnavailable: (UnavailableFavourite) -> Unit,
) : LinearLayout(context) {

    private val refreshButton = Zui.iconButton(context, R.drawable.ic_zinc_refresh, "Refresh playlist") { onRefresh() }
    private val cancelButton = Zui.ghostButton(context, "Cancel") { onCancelLoad() }.apply {
        minHeight = Zui.dp(context, 44)
        visibility = GONE
    }
    private val importAgainButton = Zui.iconButton(context, R.drawable.ic_zinc_download, "Import again") { onImportAgain() }
    private val menuButton = Zui.iconButton(context, R.drawable.ic_zinc_more, "Playlist options") { onMenu() }
    private val spinner = ProgressBar(context).apply {
        indeterminateTintList = ColorStateList.valueOf(context.getColor(R.color.zinc_accent))
        layoutParams = LayoutParams(Zui.dp(context, 48), Zui.dp(context, 48))
        setPadding(Zui.dp(context, 12), Zui.dp(context, 12), Zui.dp(context, 12), Zui.dp(context, 12))
        contentDescription = "Refreshing playlist"
        visibility = GONE
    }
    private val status = Zui.text(context, ZType.META, R.color.zinc_text_secondary, "").apply {
        accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
    }
    private val notice = Zui.vbox(context)
    private val filter: EditText
    private val filterBox: LinearLayout
    private val list = RecyclerView(context)
    private val adapter = Adapter()
    private val body = FrameLayout(context)
    private val stateHolder = FrameLayout(context)
    private val noMatch = Zui.text(context, ZType.BODY, R.color.zinc_text_secondary, "No channels match.").apply { gravity = Gravity.CENTER }
    private val noFavouritesText = Zui.text(context, ZType.BODY, R.color.zinc_text_secondary, "No favourites yet. Tap the star on a channel to add it.").apply {
        gravity = Gravity.CENTER
    }

    /** The playlist's TV guide, when it has one. */
    private var guide: Guide? = null
    private var guideClock: Job? = null
    private val timeOfDay = android.text.format.DateFormat.getTimeFormat(context)
    private fun clock(ms: Long): String = timeOfDay.format(java.util.Date(ms))

    fun setGuide(g: Guide?) {
        if (g === guide) return
        guide = g
        refreshProgrammes()
        runGuideClock()
    }

    private fun refreshProgrammes() = adapter.notifyItemRangeChanged(0, adapter.itemCount, PROGRAMMES)

    /** Programmes change on the minute. */
    private fun runGuideClock() {
        guideClock?.cancel()
        if (guide == null) return
        guideClock = findViewTreeLifecycleOwner()?.lifecycleScope?.launch {
            while (isActive) { delay(60_000 - System.currentTimeMillis() % 60_000); refreshProgrammes() }
        }
    }

    private var allChannels: List<LiveChannel> = emptyList()
    private var currentIndex: PlaylistIndex? = null
    private val favorites = LinkedHashSet<FavKey>()
    private val keyGenerations = HashMap<FavKey, Long>()
    private var unavailable: List<UnavailableFavourite> = emptyList()
    private var query = ""
    private var selectedChip: LiveChip = LiveChip.All
    private val chipsRow = Zui.hbox(context)
    private val chipsScroll = HorizontalScrollView(context)
    private var bottomInset = 0

    private var runner: ChannelFilterRunner? = null
    private var indexJob: Job? = null
    private var countsJob: Job? = null
    private var displayedChannels: List<LiveChannel> = emptyList()
    private var currentState: PlaylistState? = null
    private var lastNow: Long = System.currentTimeMillis()
    private var lastAnnouncedStage: FetchStage? = null

    init {
        orientation = VERTICAL
        setBackgroundColor(context.getColor(R.color.zinc_surface_0))

        val trailingViews = if (record.kind == PlaylistKind.URL) {
            arrayOf(refreshButton, cancelButton, spinner, menuButton)
        } else {
            arrayOf(importAgainButton, menuButton)
        }
        addView(GroupedList.topBar(context, record.title, "Back to Live", onBack, *trailingViews))

        val head = Zui.vbox(context).apply {
            setPadding(Zui.dp(context, Zui.S5), 0, Zui.dp(context, Zui.S5), 0)
            addView(status.apply { setPadding(0, 0, 0, Zui.dp(context, 10)) })
            addView(notice)
        }
        addView(head)

        filter = EditText(context).apply {
            Zui.style(this, ZType.BODY)
            background = null
            hint = "Search channels"
            setHintTextColor(context.getColor(R.color.zinc_text_secondary))
            setTextColor(context.getColor(R.color.zinc_text_primary))
            isSingleLine = true
            imeOptions = EditorInfo.IME_ACTION_SEARCH
            layoutParams = Zui.lp(0, Zui.dp(context, 48), 1f)
            addTextChangedListener(object : TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) = Unit
                override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {
                    query = s?.toString() ?: ""
                    submitFilter()
                }
                override fun afterTextChanged(s: Editable?) = Unit
            })
        }
        filterBox = Zui.hbox(context).apply {
            background = Zui.surface(context, R.color.zinc_surface_field, 22f, R.color.zinc_line_field)
            setPadding(Zui.dp(context, 14), 0, Zui.dp(context, 8), 0)
            addView(Zui.icon(context, R.drawable.ic_zinc_search, 18).apply { (layoutParams as MarginLayoutParams).marginEnd = Zui.dp(context, 10) })
            addView(filter)
            visibility = GONE
        }
        addView(filterBox, Zui.lp().apply { setMargins(Zui.dp(context, Zui.S5), 0, Zui.dp(context, Zui.S5), Zui.dp(context, 10)) })

        chipsScroll.apply {
            isHorizontalScrollBarEnabled = false
            clipToPadding = false
            setPadding(Zui.dp(context, Zui.S5), 0, Zui.dp(context, Zui.S5), 0)
            addView(chipsRow)
            visibility = GONE
        }
        addView(chipsScroll, Zui.lp().apply { bottomMargin = Zui.dp(context, 8) })

        list.layoutManager = LinearLayoutManager(context)
        list.adapter = adapter
        list.clipToPadding = false
        body.addView(list, FrameLayout.LayoutParams(-1, -1))
        body.addView(noMatch.apply { visibility = GONE }, FrameLayout.LayoutParams(-1, -2, Gravity.TOP).apply { topMargin = Zui.dp(context, 40) })
        body.addView(noFavouritesText.apply { visibility = GONE }, FrameLayout.LayoutParams(-1, -2, Gravity.TOP).apply { topMargin = Zui.dp(context, 40) })
        body.addView(stateHolder.apply { visibility = GONE }, FrameLayout.LayoutParams(-1, -1))
        addView(body, Zui.lp(h = 0, weight = 1f))
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        ensureRunner()
        runGuideClock()
        if (currentIndex == null && allChannels.isNotEmpty() && indexJob?.isActive != true) {
            buildIndexAsync(allChannels)
        }
    }

    override fun onDetachedFromWindow() {
        runner?.cancel()
        runner = null
        indexJob?.cancel()
        indexJob = null
        countsJob?.cancel()
        countsJob = null
        guideClock?.cancel()
        super.onDetachedFromWindow()
    }

    private fun ensureRunner() {
        val scope = findViewTreeLifecycleOwner()?.lifecycleScope
        if (scope != null && runner == null) {
            runner = ChannelFilterRunner(
                scope = scope,
                worker = Dispatchers.Default,
                debounceMs = 150,
                onResult = { result ->
                    displayedChannels = result
                    updateListAndEmptyStates()
                },
            )
        }
    }

    fun setBottomInset(px: Int) {
        bottomInset = px
        list.setPadding(Zui.dp(context, Zui.S5), 0, Zui.dp(context, Zui.S5), px + Zui.dp(context, Zui.S6))
        stateHolder.setPadding(0, 0, 0, px)
    }

    fun setFavorites(set: Set<FavKey>) {
        keyGenerations.clear()
        favorites.clear()
        favorites.addAll(set)
        buildChips()
        if (selectedChip is LiveChip.Favourites) {
            submitFilter()
        } else {
            adapter.notifyDataSetChanged()
        }
    }

    fun favoritesChanged(key: FavKey, gen: Long, set: Set<FavKey>) {
        if (gen != (keyGenerations[key] ?: 0L)) return
        keyGenerations.remove(key)
        val pending = keyGenerations.keys.toSet()
        // Optimistic state of keys whose toggles are still pending (favourites ∩ pending).
        val preserved = HashSet<FavKey>(pending.size)
        for (k in pending) if (k in favorites) preserved.add(k)
        favorites.clear()
        favorites.addAll(set)
        for (k in pending) {
            if (k in preserved) favorites.add(k) else favorites.remove(k)
        }
        buildChips()
        if (selectedChip is LiveChip.Favourites) {
            submitFilter()
        } else {
            adapter.notifyDataSetChanged()
        }
    }

    fun revertFavorite(key: FavKey, gen: Long, wasOn: Boolean) {
        if (gen != (keyGenerations[key] ?: 0L)) return
        keyGenerations.remove(key)
        FavouritesView.revert(favorites, key, wasOn)
        buildChips()
        if (selectedChip is LiveChip.Favourites) {
            submitFilter()
        } else {
            adapter.notifyDataSetChanged()
        }
        Snackbar.make(this, "Couldn't save this favourite. Try again.", Snackbar.LENGTH_LONG).show()
    }

    fun revertFavorite(key: FavKey, wasOn: Boolean) {
        keyGenerations.remove(key)
        FavouritesView.revert(favorites, key, wasOn)
        buildChips()
        if (selectedChip is LiveChip.Favourites) {
            submitFilter()
        } else {
            adapter.notifyDataSetChanged()
        }
        Snackbar.make(this, "Couldn't save this favourite. Try again.", Snackbar.LENGTH_LONG).show()
    }

    fun setUnavailable(list: List<UnavailableFavourite>) {
        unavailable = list
        if (selectedChip is LiveChip.Favourites) {
            updateListAndEmptyStates()
        }
    }

    fun render(s: PlaylistState, now: Long) {
        val prev = currentState
        currentState = s
        lastNow = now
        updateStatusAndAnnounce(s, now)
        if (prev != null && prev.snapshot === s.snapshot && prev.copy(progress = s.progress, snapshot = s.snapshot) == s) {
            return
        }

        val snap = s.snapshot
        refreshButton.visibility = if (s.loading) GONE else VISIBLE
        cancelButton.visibility = if (s.loading) VISIBLE else GONE
        spinner.visibility = if (s.loading && snap != null) VISIBLE else GONE
        refreshButton.isEnabled = s.cacheChecked

        notice.removeAllViews()
        val failure = s.failure
        if (failure != null && snap != null && !s.loading) {
            val (title, text) = PlaylistText.failure(failure, hasCopy = true)
            notice.addView(Zui.hbox(context).apply {
                background = Zui.surface(context, R.color.zinc_surface_raised, Zui.R_MD, R.color.zinc_line_field)
                setPadding(Zui.dp(context, 14), Zui.dp(context, 10), Zui.dp(context, 4), Zui.dp(context, 10))
                addView(Zui.icon(context, R.drawable.ic_zinc_warn, 18, R.color.zinc_status_warning).apply {
                    (layoutParams as LinearLayout.LayoutParams).marginEnd = Zui.dp(context, 10)
                })
                addView(Zui.vbox(context).apply {
                    layoutParams = Zui.lp(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                    addView(Zui.text(context, ZType.BODY_STRONG, value = title))
                    addView(Zui.text(context, ZType.META, R.color.zinc_text_secondary, text))
                })
                val retryAction = if (record.kind == PlaylistKind.FILE) onImportAgain else onRefresh
                addView(Zui.ghostButton(context, "Retry") { retryAction() }.apply { minHeight = Zui.dp(context, 44) })
                accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
            }, Zui.lp().apply { bottomMargin = Zui.dp(context, 10) })
        }

        when {
            snap == null && (s.loading || !s.cacheChecked) -> showState(
                Zui.skeleton(context, 8, "Loading ${record.title}", tileDp = 44).apply {
                    setPadding(Zui.dp(context, Zui.S5), 0, Zui.dp(context, Zui.S5), 0)
                }
            )
            snap == null && failure != null -> {
                val (title, text) = PlaylistText.failure(failure, hasCopy = false)
                val icon = if (failure.problem == PlaylistProblem.OFFLINE) R.drawable.ic_zinc_wifioff else R.drawable.ic_zinc_warn
                val btnLabel = if (record.kind == PlaylistKind.FILE) "Import again" else "Try again"
                val btnAction = if (record.kind == PlaylistKind.FILE) onImportAgain else onRefresh
                showState(Zui.emptyState(context, icon, title, text, btnLabel, R.drawable.ic_zinc_refresh) { btnAction() })
            }
            snap == null -> {
                val btnLabel = if (record.kind == PlaylistKind.FILE) "Import again" else "Try again"
                val btnAction = if (record.kind == PlaylistKind.FILE) onImportAgain else onRefresh
                val body = if (record.kind == PlaylistKind.FILE) {
                    "The saved copy isn't available. Import the file again."
                } else {
                    "The download was stopped."
                }
                showState(
                    Zui.emptyState(
                        context,
                        R.drawable.ic_zinc_tvoff,
                        "Playlist not loaded",
                        body,
                        btnLabel,
                        R.drawable.ic_zinc_refresh,
                    ) { btnAction() }
                )
            }
            snap.channels.isEmpty() -> {
                val btnLabel = if (record.kind == PlaylistKind.FILE) "Import again" else "Refresh"
                val btnAction = if (record.kind == PlaylistKind.FILE) onImportAgain else onRefresh
                showState(Zui.emptyState(context, R.drawable.ic_zinc_tvoff, "No channels in this playlist",
                    if (snap.skipped > 0) "The source lists ${snap.skipped} entries, but none has a stream Zinc Cast can play."
                    else "The source currently lists no channels. Try again later.",
                    btnLabel, R.drawable.ic_zinc_refresh) { btnAction() })
            }
            else -> {
                stateHolder.visibility = GONE
                list.visibility = VISIBLE
                filterBox.visibility = VISIBLE
                if (snap.channels !== allChannels) {
                    allChannels = snap.channels
                    buildIndexAsync(snap.channels)
                }
            }
        }
    }

    private fun updateStatusAndAnnounce(s: PlaylistState, now: Long) {
        val snap = s.snapshot
        val progress = s.progress
        val stageText = progress?.let { PlaylistText.stage(it) }

        val newStatusText = when {
            snap == null && s.loading -> stageText ?: "Loading playlist…"
            snap == null -> ""
            else -> buildString {
                append(PlaylistText.count(snap.channels.size))
                append(" · ")
                val displayTime = maxOf(snap.fetchedAt, s.checkedAt ?: snap.fetchedAt)
                if (record.kind == PlaylistKind.URL) {
                    append(PlaylistText.updated(displayTime, now))
                } else if (record.id == LEGACY_ID) {
                    append("Moved from your previous playlist")
                } else {
                    val updatedWithoutPrefix = PlaylistText.updated(displayTime, now).removePrefix("Updated ")
                    append("Imported from ${record.fileName ?: ""} · $updatedWithoutPrefix")
                }
                if (!s.loading && s.upToDate && s.failure == null) {
                    append(" · ")
                    append(PlaylistText.UP_TO_DATE)
                }
                if (s.fromCache && !s.upToDate) append(" · saved copy")
                val st = PlaylistText.status(snap.channels.size, snap.skipped, legacy = record.id == LEGACY_ID)
                if (st != null) append(" · $st")
                if (s.loading) {
                    append(" · ")
                    append(stageText ?: "refreshing…")
                }
            }
        }

        status.accessibilityLiveRegion = if (s.loading && progress != null) {
            View.ACCESSIBILITY_LIVE_REGION_NONE
        } else {
            View.ACCESSIBILITY_LIVE_REGION_POLITE
        }
        if (status.text.toString() != newStatusText) {
            status.text = newStatusText
        }
        status.visibility = if (newStatusText.isEmpty()) GONE else VISIBLE

        if (s.loading && progress != null) {
            if (progress.stage != lastAnnouncedStage) {
                lastAnnouncedStage = progress.stage
                status.announceForAccessibility(stageText)
            }
        } else {
            lastAnnouncedStage = null
        }
    }

    private fun showState(v: View) {
        list.visibility = GONE
        noMatch.visibility = GONE
        noFavouritesText.visibility = GONE
        filterBox.visibility = GONE
        chipsScroll.visibility = GONE
        stateHolder.removeAllViews()
        stateHolder.addView(v, FrameLayout.LayoutParams(-1, -2, if (v is LinearLayout && v.contentDescription?.startsWith("Loading") == true) Gravity.TOP else Gravity.CENTER_VERTICAL).apply {
            if (v is ProgressBar) { width = -2; gravity = Gravity.CENTER }
        })
        stateHolder.visibility = VISIBLE
    }

    private fun buildIndexAsync(channels: List<LiveChannel>) {
        indexJob?.cancel()
        ensureRunner()
        val scope = findViewTreeLifecycleOwner()?.lifecycleScope
        if (scope == null) return
        indexJob = scope.launch {
            val idx = withContext(Dispatchers.Default) {
                PlaylistIndex.build(channels) { isActive }
            }
            currentIndex = idx
            withContext(Dispatchers.Main) {
                buildChips()
                submitFilter()
            }
        }
    }

    private fun buildChips() {
        val index = currentIndex ?: return
        val chips = LiveChips.of(index, favorites.size)
        chipsRow.removeAllViews()
        if (chips.isEmpty()) {
            chipsScroll.visibility = GONE
            selectedChip = LiveChip.All
            return
        }
        chipsScroll.visibility = VISIBLE
        if (selectedChip !in chips) {
            selectedChip = LiveChip.All
        }
        chips.forEach { chip ->
            val label = when (chip) {
                is LiveChip.All -> "All"
                is LiveChip.Favourites -> "★ Favourites"
                is LiveChip.Group -> chip.name
                is LiveChip.Uncategorised -> "Uncategorised"
            }
            val isSelected = chip == selectedChip
            chipsRow.addView(Zui.chip(context, label, isSelected) {
                selectedChip = chip
                buildChips()
                submitFilter()
            }.apply {
                layoutParams = Zui.lp(-2, Zui.dp(context, 48)).apply { marginEnd = Zui.dp(context, 8) }
                contentDescription = "$label channels" + if (isSelected) ", selected" else ""
            })
        }
    }

    private fun submitFilter() {
        ensureRunner()
        val index = currentIndex ?: return
        runner?.submit(index, query, selectedChip, favorites.toSet())
    }

    private fun updateListAndEmptyStates() {
        val index = currentIndex ?: return
        if (selectedChip is LiveChip.Favourites) {
            countsJob?.cancel()
            val scope = findViewTreeLifecycleOwner()?.lifecycleScope ?: return
            val favsSnapshot = favorites.toSet()
            val unavList = unavailable
            val unavSize = unavList.size
            val currentQ = query
            val currentChannels = displayedChannels
            countsJob = scope.launch {
                val (counts, unavFiltered, items) = withContext(Dispatchers.Default) {
                    val c = FavouritesView.counts(index, favsSnapshot, unavSize) { isActive }
                    val u = FavouritesView.filterUnavailable(unavList, currentQ)
                    val trimmedQ = currentQ.trim()
                    val favState = FavouritesView.state(c)
                    val displayItems = ArrayList<DisplayItem>()
                    when (favState) {
                        FavouritesState.NONE, FavouritesState.ALL_MISSING -> Unit
                        FavouritesState.NONE_PLAYABLE_UNAVAILABLE_ONLY -> {
                            if (trimmedQ.isEmpty() || u.isNotEmpty()) {
                                displayItems.add(DisplayItem.EmptyBanner(
                                    "None of your saved favourites can play in Zinc Cast",
                                    "They use links Zinc Cast can't play. You can open them in another app or copy the link.",
                                ))
                                if (u.isNotEmpty()) {
                                    displayItems.add(DisplayItem.UnavailableHeader(u.size))
                                    for (entry in u) {
                                        displayItems.add(DisplayItem.Unavailable(entry))
                                    }
                                }
                            }
                        }
                        FavouritesState.PLAYABLE -> {
                            if (trimmedQ.isEmpty() || currentChannels.isNotEmpty() || u.isNotEmpty()) {
                                for (ch in currentChannels) {
                                    val idx = index.indexOf(ch)
                                    val k = if (idx >= 0) index.favKey(idx) else FavoriteHash.of(ch.streamUrl)
                                    displayItems.add(DisplayItem.Channel(ch, k))
                                }
                                if (trimmedQ.isEmpty()) {
                                    val note = FavouritesView.missingNote(c.missing)
                                    if (note != null) displayItems.add(DisplayItem.MissingNote(note))
                                }
                                if (u.isNotEmpty()) {
                                    displayItems.add(DisplayItem.UnavailableHeader(u.size))
                                    for (entry in u) {
                                        displayItems.add(DisplayItem.Unavailable(entry))
                                    }
                                }
                            }
                        }
                    }
                    Triple(c, u, displayItems)
                }
                if (!isActive) return@launch
                applyFavouritesState(counts, unavFiltered, currentQ, currentChannels, items)
            }
        } else {
            countsJob?.cancel()
            val scope = findViewTreeLifecycleOwner()?.lifecycleScope ?: return
            val currentChannels = displayedChannels
            countsJob = scope.launch {
                val items = withContext(Dispatchers.Default) {
                    val list = ArrayList<DisplayItem>(currentChannels.size)
                    for (c in currentChannels) {
                        val idx = index.indexOf(c)
                        val k = if (idx >= 0) index.favKey(idx) else FavoriteHash.of(c.streamUrl)
                        list.add(DisplayItem.Channel(c, k))
                    }
                    list
                }
                if (!isActive) return@launch
                noFavouritesText.visibility = GONE
                stateHolder.visibility = GONE
                if (items.isEmpty() && allChannels.isNotEmpty()) {
                    list.visibility = GONE
                    noMatch.visibility = VISIBLE
                    adapter.submit(emptyList())
                } else {
                    list.visibility = VISIBLE
                    noMatch.visibility = GONE
                    adapter.submit(items)
                }
            }
        }
    }

    private fun applyFavouritesState(
        counts: FavouritesView.Counts,
        unavFiltered: List<UnavailableFavourite>,
        currentQ: String,
        channels: List<LiveChannel>,
        items: List<DisplayItem>,
    ) {
        val favState = FavouritesView.state(counts)
        val trimmedQ = currentQ.trim()

        when (favState) {
            FavouritesState.NONE -> {
                list.visibility = GONE
                noMatch.visibility = GONE
                noFavouritesText.visibility = VISIBLE
                adapter.submit(emptyList())
            }
            FavouritesState.ALL_MISSING -> {
                list.visibility = GONE
                noMatch.visibility = GONE
                noFavouritesText.visibility = GONE
                showState(Zui.emptyState(context, R.drawable.ic_zinc_star,
                    "None of your saved favourites are in this playlist right now",
                    "They'll show again if the playlist lists them."))
            }
            FavouritesState.NONE_PLAYABLE_UNAVAILABLE_ONLY -> {
                noFavouritesText.visibility = GONE
                if (trimmedQ.isNotEmpty() && unavFiltered.isEmpty()) {
                    list.visibility = GONE
                    noMatch.visibility = VISIBLE
                    adapter.submit(emptyList())
                } else {
                    list.visibility = VISIBLE
                    noMatch.visibility = GONE
                    stateHolder.visibility = GONE
                    adapter.submit(items)
                }
            }
            FavouritesState.PLAYABLE -> {
                noFavouritesText.visibility = GONE
                if (trimmedQ.isNotEmpty() && channels.isEmpty() && unavFiltered.isEmpty()) {
                    list.visibility = GONE
                    noMatch.visibility = VISIBLE
                    adapter.submit(emptyList())
                } else {
                    list.visibility = VISIBLE
                    noMatch.visibility = GONE
                    stateHolder.visibility = GONE
                    adapter.submit(items)
                }
            }
        }
    }

    private sealed class DisplayItem {
        data class Channel(val channel: LiveChannel, val favKey: FavKey) : DisplayItem()
        data class MissingNote(val text: String) : DisplayItem()
        data class UnavailableHeader(val count: Int) : DisplayItem()
        data class Unavailable(val entry: UnavailableFavourite) : DisplayItem()
        data class EmptyBanner(val title: String, val body: String) : DisplayItem()
    }

    private inner class Adapter : RecyclerView.Adapter<RecyclerView.ViewHolder>() {
        private var items: List<DisplayItem> = emptyList()

        fun submit(l: List<DisplayItem>) {
            items = l
            notifyDataSetChanged()
        }

        override fun getItemCount() = items.size

        override fun getItemViewType(position: Int) = when (items[position]) {
            is DisplayItem.Channel -> 0
            is DisplayItem.MissingNote -> 1
            is DisplayItem.UnavailableHeader -> 2
            is DisplayItem.Unavailable -> 3
            is DisplayItem.EmptyBanner -> 4
        }

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RecyclerView.ViewHolder {
            val ctx = parent.context
            return when (viewType) {
                0 -> {
                    val tile = Zui.text(ctx, ZType.LABEL, R.color.zinc_text_primary).apply {
                        gravity = Gravity.CENTER
                        background = Zui.surface(ctx, R.color.zinc_surface_tile, Zui.R_SM, R.color.zinc_line_field)
                        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
                    }
                    val name = Zui.text(ctx, ZType.BODY_STRONG, value = "", lines = 2)
                    val meta = Zui.text(ctx, ZType.META, R.color.zinc_text_secondary, "", 1)
                    val programme = Zui.text(ctx, ZType.META, R.color.zinc_text_primary, "", 1).apply { visibility = GONE }
                    val star = Zui.iconButton(ctx, R.drawable.ic_zinc_star, "Favourite") {}
                    val sep = GroupedList.separator(ctx)
                    val root = Zui.vbox(ctx).apply {
                        background = StateListDrawable().apply {
                            addState(intArrayOf(android.R.attr.state_pressed), Zui.rounded(ctx, ctx.getColor(R.color.zinc_surface_pressed), Zui.R_MD))
                        }
                        foreground = Zui.focusRing(ctx, Zui.R_MD)
                        isClickable = true
                        isFocusable = true
                        addView(Zui.hbox(ctx).apply {
                            minimumHeight = Zui.dp(ctx, 64)
                            setPadding(Zui.dp(ctx, 4), Zui.dp(ctx, 10), Zui.dp(ctx, 8), Zui.dp(ctx, 10))
                            addView(tile, Zui.lp(Zui.dp(ctx, 44), Zui.dp(ctx, 44)).apply { marginEnd = Zui.dp(ctx, 12) })
                            addView(Zui.vbox(ctx).apply {
                                layoutParams = Zui.lp(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                                addView(name)
                                addView(meta.apply { setPadding(0, Zui.dp(ctx, 2), 0, 0) })
                                addView(programme.apply { setPadding(0, Zui.dp(ctx, 2), 0, 0) })
                            })
                            addView(star)
                        })
                        addView(sep.apply { (layoutParams as LayoutParams).marginStart = Zui.dp(ctx, 60) })
                        layoutParams = RecyclerView.LayoutParams(-1, -2)
                    }
                    ChannelVH(root, tile, name, meta, programme, star, sep)
                }
                1 -> {
                    val tv = Zui.text(ctx, ZType.META, R.color.zinc_text_secondary, "").apply {
                        setPadding(Zui.dp(ctx, Zui.S5), Zui.dp(ctx, 8), Zui.dp(ctx, Zui.S5), Zui.dp(ctx, 8))
                    }
                    SimpleVH(tv)
                }
                2 -> {
                    val tv = Zui.text(ctx, ZType.EYEBROW, R.color.zinc_text_secondary, "").apply {
                        setPadding(Zui.dp(ctx, Zui.S5), Zui.dp(ctx, 16), Zui.dp(ctx, Zui.S5), Zui.dp(ctx, 8))
                        ViewCompat.setAccessibilityHeading(this, true)
                    }
                    SimpleVH(tv)
                }
                3 -> {
                    val icon = FrameLayout(ctx).apply {
                        background = Zui.surface(ctx, R.color.zinc_surface_tile, Zui.R_SM, R.color.zinc_line_field)
                        layoutParams = Zui.lp(Zui.dp(ctx, 44), Zui.dp(ctx, 44)).apply { marginEnd = Zui.dp(ctx, 12) }
                        addView(Zui.icon(ctx, R.drawable.ic_zinc_alert, 20, R.color.zinc_text_secondary).apply {
                            layoutParams = FrameLayout.LayoutParams(Zui.dp(ctx, 20), Zui.dp(ctx, 20), Gravity.CENTER)
                        })
                    }
                    val name = Zui.text(ctx, ZType.BODY_STRONG, value = "", lines = 2)
                    val meta = Zui.text(ctx, ZType.META, R.color.zinc_text_secondary, "", 2)
                    val sep = GroupedList.separator(ctx)
                    val root = Zui.vbox(ctx).apply {
                        background = StateListDrawable().apply {
                            addState(intArrayOf(android.R.attr.state_pressed), Zui.rounded(ctx, ctx.getColor(R.color.zinc_surface_pressed), Zui.R_MD))
                        }
                        foreground = Zui.focusRing(ctx, Zui.R_MD)
                        isClickable = true
                        isFocusable = true
                        addView(Zui.hbox(ctx).apply {
                            minimumHeight = Zui.dp(ctx, 64)
                            setPadding(Zui.dp(ctx, 4), Zui.dp(ctx, 10), Zui.dp(ctx, 12), Zui.dp(ctx, 10))
                            addView(icon)
                            addView(Zui.vbox(ctx).apply {
                                layoutParams = Zui.lp(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                                addView(name)
                                addView(meta.apply { setPadding(0, Zui.dp(ctx, 2), 0, 0) })
                            })
                        })
                        addView(sep.apply { (layoutParams as LayoutParams).marginStart = Zui.dp(ctx, 60) })
                        layoutParams = RecyclerView.LayoutParams(-1, -2)
                    }
                    UnavailableVH(root, name, meta, sep)
                }
                4 -> {
                    val banner = FrameLayout(ctx).apply {
                        layoutParams = RecyclerView.LayoutParams(-1, -2)
                    }
                    BannerVH(banner)
                }
                else -> throw IllegalStateException("unknown viewType $viewType")
            }
        }

        override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int, payloads: MutableList<Any>) {
            if (payloads.isEmpty() || payloads.any { it !== PROGRAMMES }) onBindViewHolder(holder, position)
            else if (holder is ChannelVH) bindProgramme(holder)
        }

        private fun bindProgramme(h: ChannelVH) {
            val c = h.channel ?: return
            val (onNow, next) = guide?.at(c, System.currentTimeMillis()) ?: (null to null)
            val line = GuideText.line(onNow, next, ::clock)
            h.programme.text = line.orEmpty()
            h.programme.visibility = if (line == null) View.GONE else View.VISIBLE
            h.root.contentDescription = listOfNotNull(
                c.name, c.group?.ifBlank { null } ?: "Uncategorised", if (ChannelHandoff.mayNotPlay(c)) "may not play" else null,
                GuideText.spoken(onNow, next, ::clock),
            ).joinToString(", ")
        }

        override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) {
            when (val item = items[position]) {
                is DisplayItem.Channel -> {
                    val h = holder as ChannelVH
                    val c = item.channel
                    val key = item.favKey
                    h.channel = c
                    h.favKey = key
                    h.tile.text = Zui.initials(c.name).take(2)
                    h.name.text = c.name
                    val grp = c.group?.ifBlank { null } ?: "Uncategorised"
                    val metaText = listOfNotNull(grp, if (ChannelHandoff.mayNotPlay(c)) "may not play" else null).joinToString(" · ")
                    h.meta.text = metaText
                    h.meta.visibility = if (metaText.isEmpty()) View.GONE else View.VISIBLE

                    val isFav = key in favorites
                    h.setStarState(isFav, c.name)

                    h.star.setOnClickListener {
                        val boundKey = h.favKey ?: return@setOnClickListener
                        val boundChannel = h.channel ?: return@setOnClickListener
                        val currentlyFav = boundKey in favorites
                        if (!currentlyFav && favorites.size >= FAV_CAP && record.id != LEGACY_ID) {
                            Snackbar.make(this@ChannelsPage, "You can star up to 50,000 channels in a playlist.", Snackbar.LENGTH_LONG).show()
                            return@setOnClickListener
                        }
                        val gen = (keyGenerations[boundKey] ?: 0L) + 1L
                        keyGenerations[boundKey] = gen
                        val newState = !currentlyFav
                        if (newState) favorites.add(boundKey) else favorites.remove(boundKey)
                        h.setStarState(newState, boundChannel.name)
                        buildChips()
                        onToggleFavorite(boundKey, newState, gen)
                    }

                    bindProgramme(h)
                    h.root.setOnClickListener {
                        val boundChannel = h.channel ?: return@setOnClickListener
                        onChannel(boundChannel, displayedChannels)
                    }
                    h.root.setOnLongClickListener { h.channel?.let { onChannelMore(it, displayedChannels) }; true }
                    ViewCompat.replaceAccessibilityAction(h.root, AccessibilityActionCompat.ACTION_LONG_CLICK, "More options", null)
                }
                is DisplayItem.MissingNote -> {
                    val h = holder as SimpleVH
                    (h.itemView as TextView).text = item.text
                }
                is DisplayItem.UnavailableHeader -> {
                    val h = holder as SimpleVH
                    (h.itemView as TextView).text = "UNAVAILABLE (${item.count})"
                }
                is DisplayItem.Unavailable -> {
                    val h = holder as UnavailableVH
                    val entry = item.entry
                    h.entry = entry
                    h.name.text = entry.name
                    val (metaText, reasonText) = when (entry.reason) {
                        UnavailableReason.UNSUPPORTED_SCHEME -> "rtmp/rtsp/udp/rtp link · can't play here" to "rtmp, rtsp, udp or rtp link"
                        UnavailableReason.URL_TOO_LONG -> "link too long · can't play here" to "link too long"
                        UnavailableReason.MALFORMED -> "link isn't valid · can't play here" to "link isn't valid"
                    }
                    h.meta.text = metaText
                    h.root.contentDescription = "${entry.name}, unavailable, $reasonText. Double-tap for options."
                    h.root.setOnClickListener {
                        val boundEntry = h.entry ?: return@setOnClickListener
                        onUnavailable(boundEntry)
                    }
                }
                is DisplayItem.EmptyBanner -> {
                    val h = holder as BannerVH
                    h.container.removeAllViews()
                    h.container.addView(Zui.emptyState(context, R.drawable.ic_zinc_alert, item.title, item.body))
                }
            }
        }
    }

    private class ChannelVH(
        val root: LinearLayout,
        val tile: TextView,
        val name: TextView,
        val meta: TextView,
        val programme: TextView,
        val star: ImageView,
        val sep: View,
    ) : RecyclerView.ViewHolder(root) {
        var channel: LiveChannel? = null
        var favKey: FavKey? = null

        fun setStarState(isFav: Boolean, channelName: String) {
            val ctx = itemView.context
            star.setImageResource(if (isFav) R.drawable.ic_zinc_starfill else R.drawable.ic_zinc_star)
            star.imageTintList = ColorStateList.valueOf(ctx.getColor(if (isFav) R.color.zinc_accent else R.color.zinc_text_icon))
            star.contentDescription = if (isFav) "Remove $channelName from favourites" else "Add $channelName to favourites"
        }
    }

    private class UnavailableVH(
        val root: LinearLayout,
        val name: TextView,
        val meta: TextView,
        val sep: View,
    ) : RecyclerView.ViewHolder(root) {
        var entry: UnavailableFavourite? = null
    }

    private class SimpleVH(view: View) : RecyclerView.ViewHolder(view)
    private class BannerVH(val container: FrameLayout) : RecyclerView.ViewHolder(container)

    private companion object {
        /** A refresh of the guide's line only. */
        val PROGRAMMES = Any()
    }
}
