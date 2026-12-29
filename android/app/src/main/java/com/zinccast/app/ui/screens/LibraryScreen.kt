package com.zinccast.app.ui.screens

import android.content.Context
import android.database.ContentObserver
import android.graphics.Bitmap
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.CancellationSignal
import android.os.SystemClock
import android.text.Editable
import android.text.TextWatcher
import android.util.LruCache
import android.util.Size
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import androidx.annotation.RequiresApi
import androidx.core.view.ViewCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.findViewTreeLifecycleOwner
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.zinccast.app.R
import com.zinccast.app.ZincApplication
import com.zinccast.app.core.LocalMedia
import com.zinccast.app.core.VideoFolder
import com.zinccast.app.core.VideoLibrary
import com.zinccast.app.core.VideoSort
import com.zinccast.app.core.WatchProgress
import com.zinccast.app.model.LocalVideo
import com.zinccast.app.ui.kit.CompactHeader
import com.zinccast.app.ui.kit.ZType
import com.zinccast.app.ui.kit.ZincSheet
import com.zinccast.app.ui.kit.Zui
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Videos destination (L1–L3): local videos on this phone from MediaStore with search,
 * folder filtering, sorting, error/empty states and automatic MediaStore refresh.
 */
class LibraryScreen(context: Context) : FrameLayout(context) {

    var onRequestPermission: (() -> Unit)? = null
    var onVideo: ((LocalVideo) -> Unit)? = null
    var onOpenQueue: (() -> Unit)? = null

    private val prefs get() = (context.applicationContext as? ZincApplication)?.prefs

    private val title = Zui.text(context, ZType.DISPLAY, value = "Videos")
    private val queueButton: TextView
    private val searchEdit: EditText
    private val clearButton: ImageView
    private val sortButton: ImageView
    private val searchRow = Zui.hbox(context)
    private val chipsRow = Zui.hbox(context)
    private val chipsScroll = HorizontalScrollView(context)
    private val count = Zui.text(context, ZType.META, R.color.zinc_text_secondary, "")
    private val headerContainer = Zui.vbox(context)
    private val list = RecyclerView(context)
    private val compactHeader = CompactHeader(headerContainer, list)
    private val state = FrameLayout(context)
    private val adapter = VideoAdapter()

    private var scanJob: Job? = null
    private var filterJob: Job? = null
    private var autoRefreshJob: Job? = null
    /** When the current burst of MediaStore changes started (elapsedRealtime). */
    private var firstPendingChangeAt = 0L
    private var mediaObserver: ContentObserver? = null

    private var loaded = false
    private var stale = false
    private var lastScanFinishedAt = 0L
    private var typedSinceFocus = false
    private var searchRowShown = false
    private var bottomInset = 0
    private var allVideos: List<LocalVideo> = emptyList()
    private var folders: List<VideoFolder> = emptyList()
    private var query = ""
    private var selectedFolderKey: String? = null
    private var currentSort: VideoSort = VideoLibrary.sortFromName(prefs?.videoSort)

    init {
        setBackgroundColor(context.getColor(R.color.zinc_surface_0))
        // Header and grid stack vertically (a fixed top margin overlapped the header at large text).
        val page = Zui.vbox(context)
        val col = Zui.vbox(context)
        col.setPadding(Zui.dp(context, Zui.S5), Zui.dp(context, 16), Zui.dp(context, Zui.S5), 0)
        ViewCompat.setAccessibilityHeading(title, true)
        queueButton = Zui.secondaryButton(context, "Queue", R.drawable.ic_zinc_list) {
            onOpenQueue?.invoke()
        }.apply {
            setPadding(Zui.dp(context, 14), 0, Zui.dp(context, 14), 0)
        }
        setQueueCount(0)
        col.addView(Zui.hbox(context).apply {
            addView(title, Zui.lp(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                marginEnd = Zui.dp(context, Zui.S2)
            })
            addView(queueButton, Zui.lp(ViewGroup.LayoutParams.WRAP_CONTENT, Zui.dp(context, 48)))
        })

        searchEdit = EditText(context).apply {
            Zui.style(this, ZType.BODY)
            background = null
            setPadding(0, 0, 0, 0)
            hint = "Search videos"
            setHintTextColor(context.getColor(R.color.zinc_text_secondary))
            setTextColor(context.getColor(R.color.zinc_text_primary))
            isSingleLine = true
            imeOptions = EditorInfo.IME_ACTION_SEARCH or EditorInfo.IME_FLAG_NO_EXTRACT_UI
            layoutParams = Zui.lp(0, Zui.dp(context, 48), 1f)
            setOnEditorActionListener { _, actionId, ev ->
                if (actionId == EditorInfo.IME_ACTION_SEARCH ||
                    (ev?.keyCode == KeyEvent.KEYCODE_ENTER && ev.action == KeyEvent.ACTION_DOWN)
                ) {
                    hideKeyboard()
                    true
                } else {
                    false
                }
            }
            setOnFocusChangeListener { _, _ -> typedSinceFocus = false }
            addTextChangedListener(object : TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
                override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
                    if (hasFocus() && (before > 0 || count > 0)) typedSinceFocus = true
                    val next = s?.toString() ?: ""
                    clearButton.visibility = if (next.isNotEmpty()) VISIBLE else GONE
                    if (next == query) return
                    query = next
                    scheduleFilter(immediate = false)
                }
                override fun afterTextChanged(s: Editable?) = Unit
            })
        }

        clearButton = Zui.iconButton(context, R.drawable.ic_zinc_x, "Clear search", R.color.zinc_text_secondary) {
            if (searchEdit.text.isNotEmpty()) {
                searchEdit.setText("")
                query = ""
                clearButton.visibility = GONE
                scheduleFilter(immediate = true)
            }
        }.apply {
            visibility = GONE
        }

        val searchBox = Zui.hbox(context).apply {
            background = Zui.surface(context, R.color.zinc_surface_field, 22f, R.color.zinc_line_field)
            minimumHeight = Zui.dp(context, 48)
            setPadding(Zui.dp(context, 14), 0, Zui.dp(context, 4), 0)
            addView(Zui.icon(context, R.drawable.ic_zinc_search, 18).apply {
                (layoutParams as MarginLayoutParams).marginEnd = Zui.dp(context, 10)
            })
            addView(searchEdit)
            addView(clearButton)
        }

        sortButton = Zui.iconButton(context, R.drawable.ic_zinc_sort, "Sort: ${currentSort.label}") {
            showSortSheet()
        }

        searchRow.apply {
            addView(searchBox, Zui.lp(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                marginEnd = Zui.dp(context, Zui.S2)
            })
            addView(sortButton)
            visibility = GONE
        }
        col.addView(searchRow, Zui.lp().apply { topMargin = Zui.dp(context, 12) })

        chipsScroll.apply {
            isHorizontalScrollBarEnabled = false
            clipToPadding = false
            setPadding(Zui.dp(context, Zui.S5), 0, Zui.dp(context, Zui.S5), 0)
            addView(chipsRow)
            visibility = GONE
        }

        col.addView(count.apply { setPadding(0, Zui.dp(context, 8), 0, Zui.dp(context, 10)) })
        headerContainer.addView(col, Zui.lp())
        headerContainer.addView(chipsScroll, Zui.lp().apply { bottomMargin = Zui.dp(context, 8) })
        page.addView(headerContainer, Zui.lp())

        val body = FrameLayout(context)
        list.layoutManager = GridLayoutManager(context, spanFor(resources.configuration.screenWidthDp))
        list.adapter = adapter
        list.clipToPadding = false
        list.setPadding(Zui.dp(context, 14), 0, Zui.dp(context, 14), Zui.dp(context, 120))
        body.addView(list, LayoutParams(-1, -1))
        body.addView(state, LayoutParams(-1, -1))
        page.addView(body, Zui.lp(h = 0, weight = 1f))
        addView(page, LayoutParams(-1, -1))
        compactHeader.attach()
    }

    private fun spanFor(widthDp: Int) = when { widthDp >= 840 -> 4; widthDp >= 600 -> 3; else -> 2 }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        (list.layoutManager as? GridLayoutManager)?.spanCount = spanFor((w / resources.displayMetrics.density).toInt())
        compactHeader.reset()
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        ensureObserver()
    }

    override fun onDetachedFromWindow() {
        autoRefreshJob?.cancel()
        autoRefreshJob = null
        filterJob?.cancel()
        filterJob = null
        scanJob?.cancel()
        scanJob = null
        mediaObserver?.let { LocalMedia.unobserve(context, it) }
        mediaObserver = null
        super.onDetachedFromWindow()
    }

    override fun onVisibilityChanged(changedView: View, visibility: Int) {
        super.onVisibilityChanged(changedView, visibility)
        if (changedView === this) {
            if (visibility == VISIBLE) {
                clearAutoSearchFocus()
            } else if (searchEdit.hasFocus()) {
                hideKeyboard()
            }
        } else if (changedView === searchRow && visibility == VISIBLE && !searchRowShown) {
            searchRowShown = true
            clearAutoSearchFocus()
        }
    }

    fun setBottomInset(px: Int) {
        bottomInset = px
        list.setPadding(list.paddingLeft, 0, list.paddingRight, px + Zui.dp(context, Zui.S6))
        state.setPadding(0, 0, 0, px)
    }

    fun setQueueCount(n: Int) {
        val count = n.coerceAtLeast(0)
        queueButton.text = if (count > 0) "Queue · $count" else "Queue"
        queueButton.contentDescription = if (count == 1) "Videos queue, 1 item" else "Videos queue, $count items"
    }

    fun saveState(out: Bundle) {
        out.putString(STATE_QUERY, query)
        out.putString(STATE_FOLDER, selectedFolderKey)
    }

    fun restoreState(state: Bundle?) {
        if (state == null) return
        val restoredQuery = state.getString(STATE_QUERY) ?: ""
        val restoredFolder = state.getString(STATE_FOLDER)
        query = restoredQuery
        selectedFolderKey = restoredFolder
        if (searchEdit.text?.toString() != restoredQuery) {
            searchEdit.setText(restoredQuery)
            searchEdit.setSelection(restoredQuery.length)
        }
        clearButton.visibility = if (restoredQuery.isNotEmpty()) VISIBLE else GONE
    }

    /** Called when the screen becomes visible and after a permission result. */
    fun refresh(force: Boolean = false) {
        if (!LocalMedia.hasPermission(context)) {
            loaded = false
            stale = false
            allVideos = emptyList()
            folders = emptyList()
            searchRow.visibility = GONE
            chipsScroll.visibility = GONE
            mediaObserver?.let { LocalMedia.unobserve(context, it) }
            mediaObserver = null
            showPermission()
            return
        }
        if (isAttachedToWindow) ensureObserver()
        if (loaded && !stale && !force) return

        stale = false
        autoRefreshJob?.cancel()
        scanJob?.cancel()
        filterJob?.cancel()

        val keepContent = loaded && allVideos.isNotEmpty()
        if (!keepContent) {
            searchRow.visibility = GONE
            chipsScroll.visibility = GONE
            showScanning()
        }

        val owner = findViewTreeLifecycleOwner() ?: return
        scanJob = owner.lifecycleScope.launch {
            try {
                val items = LocalMedia.scan(context)
                val computedFolders = withContext(Dispatchers.Default) { VideoLibrary.folders(items) }
                if (selectedFolderKey != null && computedFolders.none { it.key == selectedFolderKey }) {
                    selectedFolderKey = null
                }
                if (computedFolders.size < 2) {
                    selectedFolderKey = null
                }
                val filtered = withContext(Dispatchers.Default) {
                    VideoLibrary.apply(items, query, selectedFolderKey, currentSort)
                }
                filterJob?.cancel()
                filterJob = null
                loaded = true
                allVideos = items
                folders = computedFolders
                lastScanFinishedAt = SystemClock.elapsedRealtime()
                if (items.isEmpty()) {
                    searchRow.visibility = GONE
                    chipsScroll.visibility = GONE
                    adapter.submit(emptyList())
                    count.text = VideoLibrary.countText(0, 0)
                    showEmpty()
                } else {
                    searchRow.visibility = VISIBLE
                    buildChips()
                    renderFiltered(filtered, items.size)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Throwable) {
                filterJob?.cancel()
                filterJob = null
                loaded = false
                allVideos = emptyList()
                folders = emptyList()
                lastScanFinishedAt = SystemClock.elapsedRealtime()
                searchRow.visibility = GONE
                chipsScroll.visibility = GONE
                adapter.submit(emptyList())
                count.text = ""
                showError()
            }
        }
    }

    private fun ensureObserver() {
        if (mediaObserver != null) return
        if (!LocalMedia.hasPermission(context)) return
        mediaObserver = LocalMedia.observe(context) { onMediaStoreChanged() }
    }

    private fun onMediaStoreChanged() {
        stale = true
        if (!isShown) return
        val owner = findViewTreeLifecycleOwner() ?: return
        if (!owner.lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) return
        // Debounced, but a steady stream of changes (< 500 ms apart) can't postpone the rescan
        // for ever: it runs at most RESCAN_MAX_WAIT_MS after the first change of the burst (DL-13).
        val now = SystemClock.elapsedRealtime()
        if (autoRefreshJob?.isActive != true) firstPendingChangeAt = now
        val wait = VideoLibrary.rescanDelay(now, firstPendingChangeAt, RESCAN_DEBOUNCE_MS, VideoLibrary.RESCAN_MAX_WAIT_MS)
        autoRefreshJob?.cancel()
        autoRefreshJob = owner.lifecycleScope.launch {
            delay(wait)
            while (lastScanFinishedAt > 0L) {
                val remaining = RESCAN_THROTTLE_MS - (SystemClock.elapsedRealtime() - lastScanFinishedAt)
                if (remaining <= 0L) break
                delay(remaining)
            }
            if (isShown && stale && owner.lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) {
                refresh(force = true)
            }
        }
    }

    private fun scheduleFilter(immediate: Boolean) {
        filterJob?.cancel()
        if (!loaded || allVideos.isEmpty()) return
        val owner = findViewTreeLifecycleOwner() ?: return
        val snapshot = allVideos
        val q = query
        val folder = selectedFolderKey
        val sort = currentSort
        filterJob = owner.lifecycleScope.launch {
            if (!immediate) delay(120)
            val filtered = withContext(Dispatchers.Default) {
                VideoLibrary.apply(snapshot, q, folder, sort)
            }
            if (snapshot !== allVideos) return@launch
            compactHeader.reset()
            renderFiltered(filtered, snapshot.size)
        }
    }

    private fun renderFiltered(filtered: List<LocalVideo>, total: Int) {
        count.text = VideoLibrary.countText(filtered.size, total)
        adapter.submit(filtered)
        if (filtered.isEmpty() && total > 0) {
            showNoMatch()
        } else {
            state.visibility = GONE
            list.visibility = VISIBLE
        }
    }

    private fun buildChips() {
        chipsRow.removeAllViews()
        if (folders.size < 2) {
            chipsScroll.visibility = GONE
            return
        }
        chipsScroll.visibility = VISIBLE
        val total = allVideos.size
        val allSelected = selectedFolderKey == null
        chipsRow.addView(chipView(
            label = "All · $total",
            desc = "All, $total ${if (total == 1) "video" else "videos"}",
            selected = allSelected,
            folderKey = null,
        ))
        folders.forEach { folder ->
            val selected = selectedFolderKey == folder.key
            chipsRow.addView(chipView(
                label = "${folder.name} · ${folder.count}",
                desc = "Folder ${folder.name}, ${folder.count} ${if (folder.count == 1) "video" else "videos"}",
                selected = selected,
                folderKey = folder.key,
            ))
        }
    }

    private fun chipView(label: String, desc: String, selected: Boolean, folderKey: String?): TextView =
        Zui.chip(context, label, selected) {
            if (selectedFolderKey != folderKey) {
                selectedFolderKey = folderKey
                updateChipSelection()
                scheduleFilter(immediate = true)
            }
        }.apply {
            tag = folderKey to desc
            contentDescription = if (selected) "$desc, selected" else desc
            layoutParams = Zui.lp(-2, Zui.dp(context, 48)).apply { marginEnd = Zui.dp(context, 8) }
        }

    private fun updateChipSelection() {
        for (i in 0 until chipsRow.childCount) {
            val child = chipsRow.getChildAt(i) as? TextView ?: continue
            @Suppress("UNCHECKED_CAST")
            val tagged = child.tag as? Pair<String?, String> ?: continue
            val (folderKey, baseDesc) = tagged
            val selected = selectedFolderKey == folderKey
            Zui.setChipSelected(child, selected)
            child.contentDescription = if (selected) "$baseDesc, selected" else baseDesc
        }
    }

    private fun clearSearchAndFolder() {
        query = ""
        if (searchEdit.text.isNotEmpty()) searchEdit.setText("")
        clearButton.visibility = GONE
        selectedFolderKey = null
        updateChipSelection()
        scheduleFilter(immediate = true)
    }

    private fun clearAutoSearchFocus() {
        if (isInTouchMode && searchEdit.hasFocus() && !typedSinceFocus) {
            val wasFocusableInTouch = searchEdit.isFocusableInTouchMode
            val wasFocusable = searchEdit.isFocusable
            searchEdit.isFocusableInTouchMode = false
            searchEdit.isFocusable = false
            searchEdit.clearFocus()
            searchEdit.isFocusable = wasFocusable
            searchEdit.isFocusableInTouchMode = wasFocusableInTouch
        }
    }

    private fun hideKeyboard() {
        searchEdit.clearFocus()
        (context.getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager)
            ?.hideSoftInputFromWindow(searchEdit.windowToken, 0)
    }

    private fun showSortSheet() {
        val sheet = ZincSheet(context, "Sort by")
        VideoSort.entries.forEach { option ->
            val isCurrent = option == currentSort
            val row = Zui.hbox(context).apply {
                minimumHeight = Zui.dp(context, 56)
                setPadding(Zui.dp(context, 16), 0, Zui.dp(context, 16), 0)
                background = if (isCurrent) Zui.surface(context, R.color.zinc_surface_selected, Zui.R_LG) else null
                addView(Zui.text(context, ZType.BODY_STRONG, value = option.label).apply {
                    layoutParams = Zui.lp(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                })
                if (isCurrent) {
                    addView(Zui.icon(context, R.drawable.ic_zinc_check, 18, R.color.zinc_accent))
                    addView(Zui.text(context, ZType.LABEL, R.color.zinc_accent, "Current").apply {
                        setPadding(Zui.dp(context, 6), 0, 0, 0)
                    })
                }
                contentDescription = if (isCurrent) "${option.label}, current" else option.label
                Zui.pressable(this, Zui.R_LG, scale = false)
                setOnClickListener {
                    sheet.dismiss()
                    if (option != currentSort) {
                        currentSort = option
                        prefs?.videoSort = option.name
                        sortButton.contentDescription = "Sort: ${option.label}"
                        scheduleFilter(immediate = true)
                    }
                }
                layoutParams = Zui.lp().apply { bottomMargin = Zui.dp(context, 4) }
            }
            sheet.body.addView(row)
        }
        sheet.show()
    }

    private fun showState(v: View) {
        compactHeader.reset()
        list.visibility = GONE
        state.removeAllViews()
        state.addView(v, LayoutParams(-1, -2, if (v.contentDescription == "Finding videos") Gravity.TOP else Gravity.CENTER_VERTICAL))
        state.visibility = VISIBLE
    }

    private fun showPermission() {
        count.text = ""
        showState(Zui.emptyState(context, R.drawable.ic_zinc_folder, "Allow access to your videos",
            "Zinc Cast lists the videos stored on this phone so you can play them. Nothing leaves your phone.",
            "Allow access", R.drawable.ic_zinc_check) { onRequestPermission?.invoke() })
    }

    private fun showScanning() {
        count.text = "Finding videos…"
        showState(Zui.skeleton(context, 4, "Finding videos", tileDp = 72).apply {
            setPadding(Zui.dp(context, Zui.S5), 0, Zui.dp(context, Zui.S5), 0)
        })
    }

    private fun showEmpty() = showState(Zui.emptyState(context, R.drawable.ic_zinc_folder, "No videos on this phone yet",
        "Videos you record or save appear here.", "Search again", R.drawable.ic_zinc_refresh) { refresh(force = true) })

    private fun showNoMatch() = showState(Zui.emptyState(context, R.drawable.ic_zinc_search, "No videos match",
        "Try another word or folder.", "Clear search") { clearSearchAndFolder() })

    private fun showError() = showState(Zui.emptyState(context, R.drawable.ic_zinc_alert, "Couldn't read your videos",
        "Something went wrong while reading this phone's videos.", "Try again") { refresh(force = true) })

    // ---------------------------------------------------------------- grid
    private val thumbs = LruCache<Long, Bitmap>(60)
    /** Few at a time: a fast scroll would otherwise decode dozens of videos at once. */
    @OptIn(ExperimentalCoroutinesApi::class)
    private val thumbLoads = Dispatchers.IO.limitedParallelism(4)

    /** Gives memory back under pressure (DL-12); held here, registered weakly. */
    private val trimmer = com.zinccast.app.core.MemoryTrim.Trimmable { level ->
        if (level == com.zinccast.app.core.MemoryTrim.Level.CLEAR) {
            thumbs.evictAll()
        } else {
            thumbs.trimToSize(thumbs.maxSize() / 2)
        }
    }

    init {
        com.zinccast.app.core.MemoryTrim.register(trimmer)
    }
    private var castingUri: String? = null
    private var castingTv: String? = null

    /** [v] and the videos after it in its folder ([VideoLibrary.folderFrom]). */
    fun folderFrom(v: LocalVideo): List<LocalVideo> = VideoLibrary.folderFrom(allVideos, v)

    /** Every video in the folder of [v]. */
    fun folderOf(v: LocalVideo): List<LocalVideo> = VideoLibrary.folderKeyOf(v).let { key -> allVideos.filter { VideoLibrary.folderKeyOf(it) == key } }

    private var progress: WatchProgress? = null

    /** How far the videos were watched; asked for again whenever the screen comes back. */
    fun setProgress(p: WatchProgress) {
        progress = p
        adapter.notifyDataSetChanged()
    }

    /** Marks the item being cast (L1: "/ On <TV>"). */
    fun setCasting(uri: String?, tv: String?) {
        if (uri == castingUri && tv == castingTv) return
        castingUri = uri; castingTv = tv
        adapter.notifyDataSetChanged()
    }

    private inner class VideoAdapter : RecyclerView.Adapter<VideoAdapter.VH>() {
        private var items: List<LocalVideo> = emptyList()
        fun submit(list: List<LocalVideo>) { items = list; notifyDataSetChanged() }
        override fun getItemCount() = items.size

        inner class VH(val root: LinearLayout, val art: ImageView, val dur: TextView, val watched: ProgressBar, val name: TextView, val meta: TextView) :
            RecyclerView.ViewHolder(root) { var job: Job? = null }

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH {
            val ctx = parent.context
            val art = ImageView(ctx).apply { scaleType = ImageView.ScaleType.CENTER_CROP }
            val dur = Zui.text(ctx, ZType.NUMERIC, R.color.zinc_on_media).apply {
                background = Zui.rounded(ctx, ctx.getColor(R.color.zinc_media_scrim), Zui.R_XS)
                setPadding(Zui.dp(ctx, 6), Zui.dp(ctx, 2), Zui.dp(ctx, 6), Zui.dp(ctx, 2))
            }
            val watched = ProgressBar(ctx, null, android.R.attr.progressBarStyleHorizontal).apply {
                max = 1_000
                progressDrawable = android.graphics.drawable.LayerDrawable(arrayOf(
                    android.graphics.drawable.ColorDrawable(ctx.getColor(R.color.zinc_media_scrim)),
                    android.graphics.drawable.ClipDrawable(android.graphics.drawable.ColorDrawable(ctx.getColor(R.color.zinc_accent)),
                        Gravity.START, android.graphics.drawable.ClipDrawable.HORIZONTAL),
                )).apply { setId(0, android.R.id.background); setId(1, android.R.id.progress) }
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            }
            val frame = FrameLayout(ctx).apply {
                background = Zui.surface(ctx, R.color.zinc_surface_tile, Zui.R_LG, R.color.zinc_line_field)
                clipToOutline = true
                addView(Zui.icon(ctx, R.drawable.ic_zinc_play, 22).apply { layoutParams = LayoutParams(Zui.dp(ctx, 22), Zui.dp(ctx, 22), Gravity.CENTER) })
                addView(art, LayoutParams(-1, -1))
                addView(dur, LayoutParams(-2, -2, Gravity.BOTTOM or Gravity.END).apply { setMargins(0, 0, Zui.dp(ctx, 6), Zui.dp(ctx, 6)) })
                addView(watched, LayoutParams(-1, Zui.dp(ctx, 3), Gravity.BOTTOM))
            }
            val name = Zui.text(ctx, ZType.BODY_STRONG, value = "", lines = 2)
            val meta = Zui.text(ctx, ZType.META, R.color.zinc_text_secondary, "", 1)
            val root = Zui.vbox(ctx).apply {
                setPadding(Zui.dp(ctx, 6), Zui.dp(ctx, 6), Zui.dp(ctx, 6), Zui.dp(ctx, 10))
                addView(frame, Zui.lp(h = Zui.dp(ctx, 100)))
                addView(name.apply { setPadding(0, Zui.dp(ctx, 8), 0, 0) })
                addView(meta.apply { setPadding(0, Zui.dp(ctx, 2), 0, 0) })
                layoutParams = RecyclerView.LayoutParams(-1, -2)
                Zui.pressable(this, Zui.R_LG)
            }
            return VH(root, art, dur, watched, name, meta)
        }

        override fun onBindViewHolder(h: VH, position: Int) {
            val v = items[position]
            h.root.tag = v.id
            h.name.text = Zui.readableName(v.title)
            val onTv = v.uri == castingUri
            val badge = VideoLibrary.resolutionBadge(v.width, v.height)
            h.meta.text = if (onTv) "Playing on ${castingTv ?: "TV"}"
            else listOfNotNull(Zui.formatLabel(v.mime), formatSize(v.sizeBytes), badge).joinToString(" · ")
            h.meta.setTextColor(context.getColor(if (onTv) R.color.zinc_accent_text else R.color.zinc_text_secondary))
            h.dur.text = Zui.formatTime(v.durationMs)
            h.dur.visibility = if (v.durationMs > 0) View.VISIBLE else View.GONE
            val watched = progress?.of(v.uri, v.durationMs)?.fraction
            h.watched.visibility = if (watched != null) View.VISIBLE else View.GONE
            h.watched.progress = ((watched ?: 0f) * 1_000).toInt()
            h.root.contentDescription = listOfNotNull(
                v.title,
                if (v.durationMs > 0) Zui.formatTime(v.durationMs) else null,
                watched?.let { "${(it * 100).toInt()} percent watched" },
                badge,
                if (onTv) "playing on ${castingTv ?: "TV"}" else null,
            ).joinToString(", ")
            h.root.setOnClickListener { onVideo?.invoke(v) }
            h.art.setImageBitmap(thumbs.get(v.id))
            h.job?.cancel()
            if (thumbs.get(v.id) == null && Build.VERSION.SDK_INT >= 29) {
                val owner = findViewTreeLifecycleOwner() ?: return
                h.job = owner.lifecycleScope.launch {
                    val bmp = loadThumbnail(v)
                    if (bmp != null) { thumbs.put(v.id, bmp); if (h.root.tag == v.id) h.art.setImageBitmap(bmp) }
                }
            }
        }

        override fun onViewRecycled(h: VH) {
            h.job?.cancel()
        }
    }

    @RequiresApi(Build.VERSION_CODES.Q)
    private suspend fun loadThumbnail(v: LocalVideo): Bitmap? = withContext(thumbLoads) {
        val signal = CancellationSignal()
        // Runs at once when the row scrolls away, so that the phone stops decoding for it (as ArtworkLoader).
        val watcher = launch(Dispatchers.Unconfined) { try { awaitCancellation() } finally { signal.cancel() } }
        try {
            runCatching { context.contentResolver.loadThumbnail(Uri.parse(v.uri), Size(360, 200), signal) }.getOrNull()
        } finally {
            watcher.cancel()
        }
    }

    private fun formatSize(b: Long): String? = when {
        b <= 0 -> null
        b >= 1_000_000_000 -> "%.1f GB".format(b / 1e9)
        else -> "${(b / 1_000_000).coerceAtLeast(1)} MB"
    }

    private companion object {
        const val RESCAN_DEBOUNCE_MS = 500L
        const val RESCAN_THROTTLE_MS = 5_000L
        const val STATE_QUERY = "zinc.videos.query"
        const val STATE_FOLDER = "zinc.videos.folder"
    }
}
