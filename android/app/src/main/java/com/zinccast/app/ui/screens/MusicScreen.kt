package com.zinccast.app.ui.screens

import android.content.Context
import android.database.ContentObserver
import android.graphics.Bitmap
import android.graphics.drawable.StateListDrawable
import android.os.Bundle
import android.os.SystemClock
import android.text.Editable
import android.text.TextWatcher
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.view.accessibility.AccessibilityEvent
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.view.ViewCompat
import androidx.core.view.accessibility.AccessibilityNodeInfoCompat.AccessibilityActionCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.findViewTreeLifecycleOwner
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import com.zinccast.app.R
import com.zinccast.app.ZincApplication
import com.zinccast.app.core.AlbumSort
import com.zinccast.app.core.ArtistSort
import com.zinccast.app.core.ArtworkLoader
import com.zinccast.app.core.LocalTrack
import com.zinccast.app.core.MusicAlbum
import com.zinccast.app.core.MusicArtist
import com.zinccast.app.core.MusicLibrary
import com.zinccast.app.core.MusicMedia
import com.zinccast.app.core.TrackSort
import com.zinccast.app.media.MusicPlayback
import com.zinccast.app.media.MusicUiState
import com.zinccast.app.ui.kit.CompactHeader
import com.zinccast.app.ui.kit.ZType
import com.zinccast.app.ui.kit.ZincSheet
import com.zinccast.app.ui.kit.Zui
import com.zinccast.app.ui.sheets.MusicTrackSheet
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Music destination: local audio library browsing (Songs, Albums, Artists), search, sorting,
 * album/artist detail pages, and queue/playback actions via [MusicPlayback].
 */
class MusicScreen(context: Context) : FrameLayout(context) {

    var onRequestPermission: (() -> Unit)? = null
    var onOpenAppSettings: (() -> Unit)? = null
    var onShowMessage: ((String) -> Unit)? = null
    var onBackStateChanged: (() -> Unit)? = null
    var onOpenNowPlaying: (() -> Unit)? = null
    var selectedTvName: () -> String? = { null }
    /**
     * Called when the user chooses to cast [track]; [playHere] plays the track on this phone the
     * same way the track sheet's phone button does.
     */
    var onCastTrack: ((track: LocalTrack, playHere: () -> Unit) -> Unit)? = null

    private val prefs get() = (context.applicationContext as? ZincApplication)?.prefs
    private val artworkLoader = ArtworkLoader(context)

    private val mainPage = Zui.vbox(context)
    private val headerBox = Zui.vbox(context)
    private val title = Zui.text(context, ZType.DISPLAY, value = "Music")
    private val count = Zui.text(context, ZType.META, R.color.zinc_text_secondary, "")
    private val searchEdit: EditText
    private val clearButton: ImageView
    private val sortButton: ImageView
    private val searchRow = Zui.hbox(context)
    private val tabsRow = Zui.hbox(context)
    private val tabsScroll = HorizontalScrollView(context)
    private val list = RecyclerView(context)
    private val compactHeader = CompactHeader(headerBox, list).also { it.attach() }
    private val state = FrameLayout(context)
    private val mainAdapter = MainAdapter()

    private val detailPage = Zui.vbox(context)
    private val detailTitle = Zui.text(context, ZType.TITLE_M, value = "", lines = 1)
    private val detailList = RecyclerView(context)
    private val detailAdapter = DetailAdapter()

    private var scanJob: Job? = null
    private var filterJob: Job? = null
    private var detailJob: Job? = null
    private var autoRefreshJob: Job? = null
    private var mediaObserver: ContentObserver? = null

    private var loaded = false
    private var stale = false
    private var pendingRefresh = false
    private var pendingForce = false
    private var permissionDeniedPermanently = false
    private var lastScanFinishedAt = 0L
    private var typedSinceFocus = false
    private var searchRowShown = false
    private var bottomInset = 0
    private var miniPlayerHeight = 0

    private var allTracks: List<LocalTrack> = emptyList()
    private var allAlbums: List<MusicAlbum> = emptyList()
    private var allArtists: List<MusicArtist> = emptyList()
    private var albumsById: Map<Long, MusicAlbum> = emptyMap()
    private var artistsById: Map<Long, MusicArtist> = emptyMap()
    private var displayedTracks: List<LocalTrack> = emptyList()
    private var displayedAlbums: List<MusicAlbum> = emptyList()
    private var displayedArtists: List<MusicArtist> = emptyList()
    private var detailTracks: List<LocalTrack> = emptyList()

    private var currentTab: Tab = Tab.SONGS
    private var query = ""
    private var openAlbumId: Long? = null
    private var openArtistId: Long? = null
    private var trackSort: TrackSort = TrackSort.fromName(prefs?.musicTrackSort)
    private var albumSort: AlbumSort = AlbumSort.fromName(prefs?.musicAlbumSort)
    private var artistSort: ArtistSort = ArtistSort.fromName(prefs?.musicArtistSort)

    private val songThumbPx = Zui.dp(context, 48).coerceAtLeast(1)
    private val albumThumbPx = Zui.dp(context, 180).coerceAtLeast(1)
    private val detailArtPx = Zui.dp(context, 120).coerceAtLeast(1)

    private val waitingTitle = Zui.text(context, ZType.BODY_STRONG, value = "", lines = 1)
    private val waitingMeta = Zui.text(context, ZType.META, R.color.zinc_text_secondary, "", lines = 1)
    /** A paused song, or the one from last time, while the bar at the bottom is away. */
    private val waiting = Zui.hbox(context).apply {
        background = Zui.surface(context, R.color.zinc_surface_field, 22f, R.color.zinc_line_field)
        minimumHeight = Zui.dp(context, 60)
        setPadding(Zui.dp(context, 14), Zui.dp(context, 6), Zui.dp(context, 4), Zui.dp(context, 6))
        addView(Zui.icon(context, R.drawable.ic_zinc_music, 20, R.color.zinc_text_icon).apply {
            (layoutParams as MarginLayoutParams).marginEnd = Zui.dp(context, 12)
        })
        addView(Zui.vbox(context).apply {
            addView(waitingTitle)
            addView(waitingMeta)
        }, Zui.lp(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        addView(Zui.iconButton(context, R.drawable.ic_zinc_play, "Resume music", R.color.zinc_text_primary) {
            if (MusicPlayback.state.value.phase == MusicUiState.Phase.RESTORED) MusicPlayback.playQueue(context)
            else MusicPlayback.togglePlayPause(context)
        })
        Zui.pressable(this, 22f, scale = false)
        setOnClickListener { onOpenNowPlaying?.invoke() }
        visibility = GONE
    }
    private var barShown = false
    private var waitingJob: Job? = null

    init {
        setBackgroundColor(context.getColor(R.color.zinc_surface_0))
        (context.applicationContext as? ZincApplication)?.let { MusicPlayback.init(it) }

        headerBox.setPadding(Zui.dp(context, Zui.S5), Zui.dp(context, 16), Zui.dp(context, Zui.S5), 0)
        ViewCompat.setAccessibilityHeading(title, true)
        headerBox.addView(title)

        searchEdit = EditText(context).apply {
            Zui.style(this, ZType.BODY)
            background = null
            setPadding(0, 0, 0, 0)
            hint = "Search songs, albums, artists"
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
                    val hadQuery = query.isNotEmpty()
                    query = next
                    if (hadQuery != query.isNotEmpty()) onBackStateChanged?.invoke()
                    scheduleFilter(immediate = false)
                }
                override fun afterTextChanged(s: Editable?) = Unit
            })
        }

        clearButton = Zui.iconButton(context, R.drawable.ic_zinc_x, "Clear search", R.color.zinc_text_secondary) {
            clearSearch()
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

        sortButton = Zui.iconButton(context, R.drawable.ic_zinc_sort, currentSortDesc()) {
            showSortSheet()
        }

        searchRow.apply {
            addView(searchBox, Zui.lp(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                marginEnd = Zui.dp(context, Zui.S2)
            })
            addView(sortButton)
            visibility = GONE
        }
        headerBox.addView(waiting, Zui.lp().apply { topMargin = Zui.dp(context, 12) })
        headerBox.addView(searchRow, Zui.lp().apply { topMargin = Zui.dp(context, 12) })

        tabsScroll.apply {
            isHorizontalScrollBarEnabled = false
            clipToPadding = false
            setPadding(Zui.dp(context, Zui.S5), 0, Zui.dp(context, Zui.S5), 0)
            addView(tabsRow)
            visibility = GONE
        }
        buildTabChips()

        headerBox.addView(count.apply { setPadding(0, Zui.dp(context, 8), 0, Zui.dp(context, 10)) })
        mainPage.addView(headerBox, Zui.lp())
        mainPage.addView(tabsScroll, Zui.lp().apply { bottomMargin = Zui.dp(context, 8) })

        val body = FrameLayout(context)
        applyLayoutManager()
        list.adapter = mainAdapter
        list.clipToPadding = false
        list.setItemViewCacheSize(20)
        list.setHasFixedSize(true)
        list.setPadding(Zui.dp(context, 14), 0, Zui.dp(context, 14), Zui.dp(context, 120))
        body.addView(list, LayoutParams(-1, -1))
        body.addView(state, LayoutParams(-1, -1))
        mainPage.addView(body, Zui.lp(h = 0, weight = 1f))
        addView(mainPage, LayoutParams(-1, -1))

        detailPage.apply {
            setBackgroundColor(context.getColor(R.color.zinc_surface_0))
            visibility = GONE
            val topBar = Zui.hbox(context).apply {
                minimumHeight = Zui.dp(context, 56)
                setPadding(Zui.dp(context, 8), Zui.dp(context, 8), Zui.dp(context, Zui.S5), 0)
                addView(Zui.iconButton(context, R.drawable.ic_zinc_back, "Back to Music") {
                    closeDetail()
                })
                addView(detailTitle.apply {
                    layoutParams = Zui.lp(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                        marginStart = Zui.dp(context, 4)
                    }
                    ViewCompat.setAccessibilityHeading(this, true)
                })
            }
            addView(topBar, Zui.lp())
            detailList.layoutManager = LinearLayoutManager(context)
            detailList.adapter = detailAdapter
            detailList.clipToPadding = false
            detailList.setItemViewCacheSize(20)
            detailList.setPadding(Zui.dp(context, 14), 0, Zui.dp(context, 14), Zui.dp(context, 120))
            addView(detailList, Zui.lp(h = 0, weight = 1f))
        }
        addView(detailPage, LayoutParams(-1, -1))
        applyBottomPadding()
    }

    // ------------------------------------------------------------------ the song that waits

    /** The bar at the bottom shows the song; otherwise this screen offers it. */
    fun setMusicBarShown(shown: Boolean) { barShown = shown; showWaiting(MusicPlayback.state.value) }

    private fun showWaiting(m: MusicUiState) {
        val item = m.item.takeIf { !barShown && m.phase != MusicUiState.Phase.IDLE }
        waiting.visibility = if (item != null) VISIBLE else GONE
        if (item == null) return
        waitingTitle.text = Zui.readableName(item.title)
        waitingMeta.text = listOfNotNull(
            if (m.phase == MusicUiState.Phase.ERROR) "This song couldn't be played" else "Tap play to resume",
            m.positionMs.takeIf { it > 0 && m.phase != MusicUiState.Phase.ENDED && m.phase != MusicUiState.Phase.ERROR }?.let { "at ${Zui.formatTime(it)}" },
        ).joinToString(" ")
        waiting.contentDescription = "${waitingTitle.text}. ${waitingMeta.text}. Open now playing"
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        if (currentTab == Tab.ALBUMS) {
            (list.layoutManager as? GridLayoutManager)?.spanCount =
                spanFor((w / resources.displayMetrics.density).toInt())
        }
        compactHeader.reset()
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        ensureObserver()
        waitingJob = findViewTreeLifecycleOwner()?.lifecycleScope?.launch { MusicPlayback.state.collect(::showWaiting) }
        if (pendingRefresh) {
            val force = pendingForce
            pendingRefresh = false
            pendingForce = false
            refresh(force = force)
        }
    }

    override fun onDetachedFromWindow() {
        waitingJob?.cancel()
        waitingJob = null
        autoRefreshJob?.cancel()
        autoRefreshJob = null
        filterJob?.cancel()
        filterJob = null
        detailJob?.cancel()
        detailJob = null
        scanJob?.cancel()
        scanJob = null
        mediaObserver?.let { MusicMedia.unobserve(context, it) }
        mediaObserver = null
        artworkLoader.clear()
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

    /** True when closing a detail page or clearing an active search would consume Back. */
    val canGoBack: Boolean
        get() = openAlbumId != null || openArtistId != null || query.isNotEmpty()

    fun setBottomInset(px: Int) {
        val clamped = px.coerceAtLeast(0)
        if (bottomInset == clamped) return
        bottomInset = clamped
        applyBottomPadding()
    }

    fun setMiniPlayerHeight(px: Int) {
        val clamped = px.coerceAtLeast(0)
        if (miniPlayerHeight == clamped) return
        miniPlayerHeight = clamped
        applyBottomPadding()
    }

    fun setPermissionDeniedPermanently(denied: Boolean) {
        if (permissionDeniedPermanently == denied) return
        permissionDeniedPermanently = denied
        if (!MusicMedia.hasPermission(context)) {
            showPermission()
        }
    }

    fun saveState(out: Bundle) {
        out.putString(STATE_TAB, currentTab.name)
        out.putString(STATE_QUERY, query)
        val album = openAlbumId
        if (album != null) out.putLong(STATE_ALBUM_ID, album) else out.remove(STATE_ALBUM_ID)
        val artist = openArtistId
        if (artist != null) out.putLong(STATE_ARTIST_ID, artist) else out.remove(STATE_ARTIST_ID)
    }

    fun restoreState(state: Bundle?) {
        if (state == null) return
        val restoredTab = Tab.fromName(state.getString(STATE_TAB))
        val restoredQuery = state.getString(STATE_QUERY) ?: ""
        val restoredAlbum = if (state.containsKey(STATE_ALBUM_ID)) state.getLong(STATE_ALBUM_ID) else null
        val restoredArtist = if (state.containsKey(STATE_ARTIST_ID)) state.getLong(STATE_ARTIST_ID) else null

        val tabChanged = restoredTab != currentTab
        currentTab = restoredTab
        query = restoredQuery
        openAlbumId = restoredAlbum
        openArtistId = if (restoredAlbum == null) restoredArtist else null

        if (searchEdit.text?.toString() != restoredQuery) {
            searchEdit.setText(restoredQuery)
            searchEdit.setSelection(restoredQuery.length)
        }
        clearButton.visibility = if (restoredQuery.isNotEmpty()) VISIBLE else GONE
        updateTabChipSelection()
        sortButton.contentDescription = currentSortDesc()
        if (tabChanged) applyLayoutManager()
        compactHeader.reset()

        if (loaded && MusicMedia.hasPermission(context)) {
            scheduleFilter(immediate = true)
            restoreOpenDetailIfReady()
        }
        onBackStateChanged?.invoke()
    }

    fun handleBack(): Boolean {
        if (openAlbumId != null || openArtistId != null) {
            closeDetail()
            return true
        }
        if (query.isNotEmpty()) {
            clearSearch()
            return true
        }
        return false
    }

    /** Called when the screen becomes visible and after a permission result. */
    fun refresh(force: Boolean = false) {
        if (!MusicMedia.hasPermission(context)) {
            clearLibraryForMissingPermission()
            showPermission()
            return
        }
        if (isAttachedToWindow) ensureObserver()
        if (loaded && !stale && !force) return
        if (!force && !stale && scanJob?.isActive == true) return
        if (loaded && stale && !force && autoRefreshJob?.isActive == true) return

        val owner = findViewTreeLifecycleOwner()
        if (owner == null) {
            pendingRefresh = true
            pendingForce = pendingForce || force
            return
        }

        stale = false
        autoRefreshJob?.cancel()
        scanJob?.cancel()
        filterJob?.cancel()

        val keepContent = loaded && allTracks.isNotEmpty()
        if (!keepContent) {
            searchRow.visibility = GONE
            tabsScroll.visibility = GONE
            showScanning()
        }

        val appCtx = context.applicationContext ?: context
        val tabSnap = currentTab
        val querySnap = query
        val tSort = trackSort
        val aSort = albumSort
        val rSort = artistSort

        scanJob = owner.lifecycleScope.launch {
            try {
                val tracks = withContext(Dispatchers.IO) { MusicMedia.scan(appCtx) }
                MusicPlayback.remember(tracks)

                val prepared = withContext(Dispatchers.Default) {
                    val albums = MusicLibrary.albums(tracks)
                    val artists = MusicLibrary.artists(tracks)
                    val albumMap = albums.associateBy { it.id }
                    val artistMap = artists.associateBy { it.id }
                    val filtered = filterAndSort(tracks, albums, artists, tabSnap, querySnap, tSort, aSort, rSort)
                    ScanResult(tracks, albums, artists, albumMap, artistMap, filtered)
                }

                filterJob?.cancel()
                filterJob = null
                loaded = true
                allTracks = prepared.tracks
                allAlbums = prepared.albums
                allArtists = prepared.artists
                albumsById = prepared.albumsById
                artistsById = prepared.artistsById
                lastScanFinishedAt = SystemClock.elapsedRealtime()

                if (prepared.tracks.isEmpty()) {
                    displayedTracks = emptyList()
                    displayedAlbums = emptyList()
                    displayedArtists = emptyList()
                    closeDetailInternal(announce = false)
                    searchRow.visibility = GONE
                    tabsScroll.visibility = GONE
                    mainAdapter.submitList(emptyList())
                    count.text = countSummary(0, 0)
                    showEmpty()
                } else {
                    searchRow.visibility = VISIBLE
                    tabsScroll.visibility = VISIBLE
                    if (currentTab == tabSnap && query == querySnap &&
                        trackSort == tSort && albumSort == aSort && artistSort == rSort
                    ) {
                        applyFilterResult(prepared.filtered)
                    } else {
                        scheduleFilter(immediate = true)
                    }
                    restoreOpenDetailIfReady()
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Throwable) {
                filterJob?.cancel()
                filterJob = null
                loaded = false
                allTracks = emptyList()
                allAlbums = emptyList()
                allArtists = emptyList()
                albumsById = emptyMap()
                artistsById = emptyMap()
                displayedTracks = emptyList()
                displayedAlbums = emptyList()
                displayedArtists = emptyList()
                closeDetailInternal(announce = false)
                lastScanFinishedAt = SystemClock.elapsedRealtime()
                searchRow.visibility = GONE
                tabsScroll.visibility = GONE
                mainAdapter.submitList(emptyList())
                count.text = ""
                showError()
            }
        }
    }

    private fun clearLibraryForMissingPermission() {
        autoRefreshJob?.cancel()
        autoRefreshJob = null
        scanJob?.cancel()
        scanJob = null
        filterJob?.cancel()
        filterJob = null
        detailJob?.cancel()
        detailJob = null
        loaded = false
        stale = false
        allTracks = emptyList()
        allAlbums = emptyList()
        allArtists = emptyList()
        albumsById = emptyMap()
        artistsById = emptyMap()
        displayedTracks = emptyList()
        displayedAlbums = emptyList()
        displayedArtists = emptyList()
        detailTracks = emptyList()
        artworkLoader.clear()
        closeDetailInternal(announce = false)
        mainAdapter.submitList(emptyList())
        detailAdapter.submitList(emptyList())
        searchRow.visibility = GONE
        tabsScroll.visibility = GONE
        count.text = ""
        mediaObserver?.let { MusicMedia.unobserve(context, it) }
        mediaObserver = null
    }

    private fun ensureObserver() {
        if (mediaObserver != null) return
        if (!MusicMedia.hasPermission(context)) return
        mediaObserver = MusicMedia.observe(context) { onMediaStoreChanged() }
    }

    private fun onMediaStoreChanged() {
        stale = true
        if (!isShown) return
        val owner = findViewTreeLifecycleOwner() ?: return
        if (!owner.lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) return
        autoRefreshJob?.cancel()
        autoRefreshJob = owner.lifecycleScope.launch {
            delay(RESCAN_DEBOUNCE_MS)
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
        if (!loaded || allTracks.isEmpty()) return
        val owner = findViewTreeLifecycleOwner() ?: return
        val tracksSnap = allTracks
        val albumsSnap = allAlbums
        val artistsSnap = allArtists
        val tabSnap = currentTab
        val qSnap = query
        val tSort = trackSort
        val aSort = albumSort
        val rSort = artistSort

        filterJob = owner.lifecycleScope.launch {
            if (!immediate) delay(SEARCH_DEBOUNCE_MS)
            val result = withContext(Dispatchers.Default) {
                filterAndSort(tracksSnap, albumsSnap, artistsSnap, tabSnap, qSnap, tSort, aSort, rSort)
            }
            if (tracksSnap !== allTracks || currentTab != tabSnap || query != qSnap) return@launch
            applyFilterResult(result)
        }
    }

    private fun filterAndSort(
        tracks: List<LocalTrack>,
        albums: List<MusicAlbum>,
        artists: List<MusicArtist>,
        tab: Tab,
        q: String,
        tSort: TrackSort,
        aSort: AlbumSort,
        rSort: ArtistSort,
    ): FilterResult {
        val matchingTracks = if (q.isBlank()) tracks else MusicLibrary.search(tracks, q)
        return when (tab) {
            Tab.SONGS -> {
                val sorted = MusicLibrary.sortTracks(matchingTracks, tSort)
                val items = if (sorted.isEmpty()) emptyList()
                else ArrayList<MainItem>(sorted.size + 1).apply {
                    add(MainItem.ActionHeader)
                    for (t in sorted) add(MainItem.Song(t))
                }
                FilterResult(
                    tab = tab,
                    tracks = sorted,
                    albums = emptyList(),
                    artists = emptyList(),
                    items = items,
                    shownCount = sorted.size,
                    totalCount = tracks.size,
                )
            }
            Tab.ALBUMS -> {
                val matchingAlbums = if (q.isBlank()) {
                    albums
                } else {
                    val ids = HashSet<Long>(matchingTracks.size)
                    for (t in matchingTracks) ids.add(t.albumId)
                    albums.filter { it.id in ids }
                }
                val sorted = MusicLibrary.sortAlbums(matchingAlbums, aSort)
                val items = if (sorted.isEmpty()) emptyList()
                else ArrayList<MainItem>(sorted.size + 1).apply {
                    add(MainItem.ActionHeader)
                    for (a in sorted) add(MainItem.Album(a))
                }
                FilterResult(
                    tab = tab,
                    tracks = emptyList(),
                    albums = sorted,
                    artists = emptyList(),
                    items = items,
                    shownCount = sorted.size,
                    totalCount = albums.size,
                )
            }
            Tab.ARTISTS -> {
                val matchingArtists = if (q.isBlank()) {
                    artists
                } else {
                    val ids = HashSet<Long>(matchingTracks.size)
                    for (t in matchingTracks) ids.add(t.artistId)
                    artists.filter { it.id in ids }
                }
                val sorted = MusicLibrary.sortArtists(matchingArtists, rSort)
                val items = if (sorted.isEmpty()) emptyList()
                else ArrayList<MainItem>(sorted.size + 1).apply {
                    add(MainItem.ActionHeader)
                    for (a in sorted) add(MainItem.Artist(a))
                }
                FilterResult(
                    tab = tab,
                    tracks = emptyList(),
                    albums = emptyList(),
                    artists = sorted,
                    items = items,
                    shownCount = sorted.size,
                    totalCount = artists.size,
                )
            }
        }
    }

    private fun applyFilterResult(res: FilterResult) {
        compactHeader.reset()
        displayedTracks = res.tracks
        displayedAlbums = res.albums
        displayedArtists = res.artists
        count.text = countSummary(res.shownCount, res.totalCount)
        mainAdapter.submitList(res.items)
        if (res.shownCount == 0 && allTracks.isNotEmpty()) {
            showNoMatch()
        } else {
            state.visibility = GONE
            list.visibility = VISIBLE
        }
    }

    private fun countSummary(shown: Int, total: Int): String {
        val noun = when (currentTab) {
            Tab.SONGS -> "song"
            Tab.ALBUMS -> "album"
            Tab.ARTISTS -> "artist"
        }
        return if (query.isNotBlank() && shown != total) {
            "$shown of ${MusicLibrary.countText(total, noun)}"
        } else {
            MusicLibrary.countText(shown, noun)
        }
    }

    private fun buildTabChips() {
        tabsRow.removeAllViews()
        Tab.entries.forEach { tab ->
            val selected = tab == currentTab
            tabsRow.addView(Zui.chip(context, tab.label, selected) {
                selectTab(tab)
            }.apply {
                tag = tab
                contentDescription = if (selected) "${tab.label}, selected" else tab.label
                layoutParams = Zui.lp(-2, Zui.dp(context, 48)).apply { marginEnd = Zui.dp(context, 8) }
            })
        }
    }

    private fun updateTabChipSelection() {
        for (i in 0 until tabsRow.childCount) {
            val child = tabsRow.getChildAt(i) as? TextView ?: continue
            val tab = child.tag as? Tab ?: continue
            val selected = tab == currentTab
            Zui.setChipSelected(child, selected)
            child.contentDescription = if (selected) "${tab.label}, selected" else tab.label
        }
    }

    private fun selectTab(tab: Tab) {
        if (tab == currentTab) return
        currentTab = tab
        updateTabChipSelection()
        sortButton.contentDescription = currentSortDesc()
        mainAdapter.submitList(null)
        applyLayoutManager()
        list.scrollToPosition(0)
        compactHeader.reset()
        scheduleFilter(immediate = true)
    }

    private fun applyLayoutManager() {
        if (currentTab == Tab.ALBUMS) {
            val cols = spanFor((width.takeIf { it > 0 }?.let { (it / resources.displayMetrics.density).toInt() }
                ?: resources.configuration.screenWidthDp))
            list.layoutManager = GridLayoutManager(context, cols).apply {
                spanSizeLookup = object : GridLayoutManager.SpanSizeLookup() {
                    override fun getSpanSize(position: Int): Int =
                        if (position in mainAdapter.currentList.indices &&
                            mainAdapter.currentList[position] is MainItem.ActionHeader
                        ) spanCount else 1
                }
            }
        } else {
            list.layoutManager = LinearLayoutManager(context)
        }
    }

    private fun spanFor(widthDp: Int) = when {
        widthDp >= 840 -> 4
        widthDp >= 600 -> 3
        else -> 2
    }

    private fun currentSortDesc(): String = when (currentTab) {
        Tab.SONGS -> "Sort: ${trackSort.label}"
        Tab.ALBUMS -> "Sort: ${albumSort.label}"
        Tab.ARTISTS -> "Sort: ${artistSort.label}"
    }

    private fun showSortSheet() {
        val sheet = ZincSheet(context, "Sort by")
        when (currentTab) {
            Tab.SONGS -> addSortRows(sheet, TrackSort.entries, trackSort, { it.label }) { option ->
                trackSort = option
                prefs?.musicTrackSort = option.name
            }
            Tab.ALBUMS -> addSortRows(sheet, AlbumSort.entries, albumSort, { it.label }) { option ->
                albumSort = option
                prefs?.musicAlbumSort = option.name
            }
            Tab.ARTISTS -> addSortRows(sheet, ArtistSort.entries, artistSort, { it.label }) { option ->
                artistSort = option
                prefs?.musicArtistSort = option.name
            }
        }
        sheet.show()
    }

    private fun <T> addSortRows(
        sheet: ZincSheet,
        options: List<T>,
        current: T,
        labelOf: (T) -> String,
        onSelect: (T) -> Unit,
    ) {
        options.forEach { option ->
            val label = labelOf(option)
            val isCurrent = option == current
            val row = Zui.hbox(context).apply {
                minimumHeight = Zui.dp(context, 56)
                setPadding(Zui.dp(context, 16), 0, Zui.dp(context, 16), 0)
                background = if (isCurrent) Zui.surface(context, R.color.zinc_surface_selected, Zui.R_LG) else null
                addView(Zui.text(context, ZType.BODY_STRONG, value = label).apply {
                    layoutParams = Zui.lp(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                })
                if (isCurrent) {
                    addView(Zui.icon(context, R.drawable.ic_zinc_check, 18, R.color.zinc_accent))
                    addView(Zui.text(context, ZType.LABEL, R.color.zinc_accent, "Current").apply {
                        setPadding(Zui.dp(context, 6), 0, 0, 0)
                    })
                }
                contentDescription = if (isCurrent) "$label, current" else label
                Zui.pressable(this, Zui.R_LG, scale = false)
                setOnClickListener {
                    sheet.dismiss()
                    if (!isCurrent) {
                        onSelect(option)
                        sortButton.contentDescription = currentSortDesc()
                        scheduleFilter(immediate = true)
                    }
                }
                layoutParams = Zui.lp().apply { bottomMargin = Zui.dp(context, 4) }
            }
            sheet.body.addView(row)
        }
    }

    private fun playVisibleTab(shuffle: Boolean) {
        if (!loaded || allTracks.isEmpty()) return
        val tabSnap = currentTab
        if (tabSnap == Tab.SONGS) {
            if (displayedTracks.isNotEmpty()) {
                MusicPlayback.playTracks(context, displayedTracks, 0, shuffle)
            }
            return
        }
        val tracksSnap = allTracks
        val visibleAlbumIds = if (tabSnap == Tab.ALBUMS) displayedAlbums.map { it.id } else emptyList()
        val visibleArtistIds = if (tabSnap == Tab.ARTISTS) displayedArtists.map { it.id } else emptyList()
        val owner = findViewTreeLifecycleOwner() ?: return
        owner.lifecycleScope.launch {
            val collected = withContext(Dispatchers.Default) {
                when (tabSnap) {
                    Tab.ALBUMS -> {
                        val byAlbum = tracksSnap.groupBy { it.albumId }
                        val out = ArrayList<LocalTrack>()
                        for (id in visibleAlbumIds) {
                            val group = byAlbum[id] ?: continue
                            out.addAll(MusicLibrary.albumTracks(group, id))
                        }
                        out
                    }
                    Tab.ARTISTS -> {
                        val byArtist = tracksSnap.groupBy { it.artistId }
                        val out = ArrayList<LocalTrack>()
                        for (id in visibleArtistIds) {
                            val group = byArtist[id] ?: continue
                            out.addAll(MusicLibrary.artistTracks(group, id))
                        }
                        out
                    }
                    Tab.SONGS -> emptyList()
                }
            }
            if (collected.isNotEmpty()) {
                MusicPlayback.playTracks(context, collected, 0, shuffle)
            }
        }
    }

    private fun openAlbum(albumId: Long) {
        val album = albumsById[albumId] ?: return
        openAlbumId = albumId
        openArtistId = null
        detailJob?.cancel()
        val tracksSnap = allTracks
        val owner = findViewTreeLifecycleOwner()
        if (owner == null) {
            val tracks = MusicLibrary.albumTracks(tracksSnap, albumId)
            showAlbumDetail(album, tracks)
            return
        }
        detailJob = owner.lifecycleScope.launch {
            val tracks = withContext(Dispatchers.Default) { MusicLibrary.albumTracks(tracksSnap, albumId) }
            if (openAlbumId != albumId) return@launch
            showAlbumDetail(album, tracks)
        }
    }

    private fun openArtist(artistId: Long) {
        val artist = artistsById[artistId] ?: return
        openArtistId = artistId
        openAlbumId = null
        detailJob?.cancel()
        val tracksSnap = allTracks
        val owner = findViewTreeLifecycleOwner()
        if (owner == null) {
            val tracks = MusicLibrary.artistTracks(tracksSnap, artistId)
            showArtistDetail(artist, tracks)
            return
        }
        detailJob = owner.lifecycleScope.launch {
            val tracks = withContext(Dispatchers.Default) { MusicLibrary.artistTracks(tracksSnap, artistId) }
            if (openArtistId != artistId) return@launch
            showArtistDetail(artist, tracks)
        }
    }

    private fun restoreOpenDetailIfReady() {
        val albumId = openAlbumId
        val artistId = openArtistId
        when {
            albumId != null -> {
                if (albumsById.containsKey(albumId)) openAlbum(albumId)
                else closeDetailInternal(announce = false)
            }
            artistId != null -> {
                if (artistsById.containsKey(artistId)) openArtist(artistId)
                else closeDetailInternal(announce = false)
            }
        }
    }

    private fun showAlbumDetail(album: MusicAlbum, tracks: List<LocalTrack>) {
        if (tracks.isEmpty()) {
            closeDetailInternal(announce = false)
            return
        }
        detailTracks = tracks
        detailTitle.text = "Album"
        val totalDuration = tracks.sumOf { it.durationMs.coerceAtLeast(0L) }
        val line1 = listOfNotNull(
            album.artist,
            album.year.takeIf { it > 0 }?.toString(),
        ).joinToString(" · ")
        val line2 = "${MusicLibrary.countText(tracks.size, "song")} · ${MusicLibrary.formatDuration(totalDuration)}"
        val header = DetailItem.Header(
            name = album.title,
            meta = "$line1\n$line2",
            artworkTrackId = album.artworkTrackId,
            artworkAlbumId = album.id,
        )
        showDetailContent(header, tracks, album.title)
    }

    private fun showArtistDetail(artist: MusicArtist, tracks: List<LocalTrack>) {
        if (tracks.isEmpty()) {
            closeDetailInternal(announce = false)
            return
        }
        detailTracks = tracks
        detailTitle.text = "Artist"
        val totalDuration = tracks.sumOf { it.durationMs.coerceAtLeast(0L) }
        val meta = "${MusicLibrary.countText(artist.albumCount, "album")} · " +
            "${MusicLibrary.countText(tracks.size, "song")} · ${MusicLibrary.formatDuration(totalDuration)}"
        val artTrack = tracks.firstOrNull { it.albumId > 0L } ?: tracks.first()
        val header = DetailItem.Header(
            name = artist.name,
            meta = meta,
            artworkTrackId = artTrack.id,
            artworkAlbumId = artTrack.albumId,
        )
        showDetailContent(header, tracks, artist.name)
    }

    private fun showDetailContent(header: DetailItem.Header, tracks: List<LocalTrack>, heading: String) {
        compactHeader.reset()
        val items = ArrayList<DetailItem>(tracks.size + 1).apply {
            add(header)
            for (t in tracks) add(DetailItem.Song(t))
        }
        detailAdapter.submitList(items)
        detailList.scrollToPosition(0)
        if (detailPage.visibility != VISIBLE) {
            detailPage.visibility = VISIBLE
            mainPage.importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
            detailPage.post {
                detailPage.sendAccessibilityEvent(AccessibilityEvent.TYPE_VIEW_FOCUSED)
                detailPage.announceForAccessibility(heading)
            }
        }
        onBackStateChanged?.invoke()
    }

    private fun closeDetail() {
        closeDetailInternal(announce = true)
    }

    private fun closeDetailInternal(announce: Boolean) {
        val wasOpen = openAlbumId != null || openArtistId != null || detailPage.visibility == VISIBLE
        detailJob?.cancel()
        detailJob = null
        openAlbumId = null
        openArtistId = null
        detailTracks = emptyList()
        detailAdapter.submitList(emptyList())
        detailPage.visibility = GONE
        mainPage.importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_AUTO
        if (wasOpen) {
            compactHeader.reset()
            if (announce) mainPage.announceForAccessibility("Music")
            onBackStateChanged?.invoke()
        }
    }

    private fun showTrackSheet(track: LocalTrack, onPhone: () -> Unit) {
        val tv = selectedTvName()?.trim()?.takeIf { it.isNotEmpty() }
        MusicTrackSheet(
            context = context,
            title = track.title,
            subtitle = "${track.artist} · ${track.album}",
            tv = tv,
            onCast = { onCastTrack?.invoke(track, onPhone) },
            onPhone = onPhone,
            onPlayNext = { enqueueAction("Plays next") { MusicPlayback.playNext(listOf(track)) } },
            onAddToQueue = { enqueueAction("Added to Music queue") { MusicPlayback.addToQueue(listOf(track)) } },
        ).show()
    }

    private fun songsAdded(n: Int) = if (n == 1) "Added to Music queue" else "Added $n songs to Music queue"

    private fun enqueueAction(successMessage: String, action: suspend () -> String?) {
        (context.applicationContext as? ZincApplication)?.let { MusicPlayback.init(it) }
        val owner = findViewTreeLifecycleOwner() ?: return
        owner.lifecycleScope.launch {
            val error = action()
            onShowMessage?.invoke(error ?: successMessage)
        }
    }

    private fun clearSearch() {
        val hadQuery = query.isNotEmpty()
        query = ""
        if (searchEdit.text.isNotEmpty()) searchEdit.setText("")
        clearButton.visibility = GONE
        if (hadQuery) {
            onBackStateChanged?.invoke()
            scheduleFilter(immediate = true)
        }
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

    private fun applyBottomPadding() {
        val effective = bottomInset + miniPlayerHeight
        val listBottom = effective + Zui.dp(context, Zui.S6)
        list.setPadding(list.paddingLeft, 0, list.paddingRight, listBottom)
        detailList.setPadding(detailList.paddingLeft, 0, detailList.paddingRight, listBottom)
        state.setPadding(0, 0, 0, effective)
    }

    private fun showState(v: View) {
        compactHeader.reset()
        list.visibility = GONE
        state.removeAllViews()
        state.addView(
            v,
            LayoutParams(
                LayoutParams.MATCH_PARENT,
                LayoutParams.WRAP_CONTENT,
                if (v.contentDescription == "Finding music") Gravity.TOP else Gravity.CENTER_VERTICAL,
            ),
        )
        state.visibility = VISIBLE
    }

    private fun showPermission() {
        count.text = ""
        if (permissionDeniedPermanently) {
            showState(
                Zui.emptyState(
                    context,
                    R.drawable.ic_zinc_music,
                    "Music access is off",
                    "Allow music and audio access in Zinc Cast's app settings to see your library.",
                    "Open settings",
                    R.drawable.ic_zinc_gear,
                ) { onOpenAppSettings?.invoke() }
            )
        } else {
            showState(
                Zui.emptyState(
                    context,
                    R.drawable.ic_zinc_music,
                    "Allow access to your music",
                    "Zinc Cast lists the songs stored on this phone so you can play them. Nothing leaves your phone.",
                    "Allow access",
                    R.drawable.ic_zinc_check,
                ) { onRequestPermission?.invoke() }
            )
        }
    }

    private fun showScanning() {
        count.text = "Finding music…"
        showState(
            Zui.skeleton(context, 6, "Finding music", tileDp = 48).apply {
                setPadding(Zui.dp(context, Zui.S5), 0, Zui.dp(context, Zui.S5), 0)
            }
        )
    }

    private fun showEmpty() {
        showState(
            Zui.emptyState(
                context,
                R.drawable.ic_zinc_music,
                "No music on this phone",
                "Audio files saved on this device will appear here.",
                "Search again",
                R.drawable.ic_zinc_refresh,
            ) { refresh(force = true) }
        )
    }

    private fun showNoMatch() {
        val titleText = when (currentTab) {
            Tab.SONGS -> "No songs match"
            Tab.ALBUMS -> "No albums match"
            Tab.ARTISTS -> "No artists match"
        }
        showState(
            Zui.emptyState(
                context,
                R.drawable.ic_zinc_search,
                titleText,
                "Try a different song, artist, or album.",
                "Clear search",
            ) { clearSearch() }
        )
    }

    private fun showError() {
        showState(
            Zui.emptyState(
                context,
                R.drawable.ic_zinc_alert,
                "Couldn't read your music",
                "Something went wrong while reading this phone's music.",
                "Try again",
                R.drawable.ic_zinc_refresh,
            ) { refresh(force = true) }
        )
    }

    // ---------------------------------------------------------------- shared artwork & row helpers

    private interface ArtHolder {
        fun cancelArt()
    }

    private fun bindArtwork(
        artView: ImageView,
        trackId: Long,
        albumId: Long,
        sizePx: Int,
        keyTag: String,
        previousJob: Job?,
    ): Job? {
        previousJob?.cancel()
        artView.tag = keyTag
        artView.setImageDrawable(null)
        artView.visibility = GONE
        if (sizePx <= 0 || (trackId <= 0L && albumId <= 0L)) return null
        val owner = findViewTreeLifecycleOwner() ?: return null
        return owner.lifecycleScope.launch {
            val bmp: Bitmap? = artworkLoader.load(trackId, albumId, sizePx)
            if (bmp != null && artView.tag == keyTag) {
                artView.setImageBitmap(bmp)
                artView.visibility = VISIBLE
            }
        }
    }

    private fun createArtworkBox(
        ctx: Context,
        sizeDp: Int,
        radiusDp: Float,
        iconSizeDp: Int,
        squareGrid: Boolean = false,
    ): Pair<FrameLayout, ImageView> {
        val art = ImageView(ctx).apply {
            scaleType = ImageView.ScaleType.CENTER_CROP
            visibility = GONE
        }
        val box = (if (squareGrid) SquareFrameLayout(ctx) else FrameLayout(ctx)).apply {
            background = Zui.surface(ctx, R.color.zinc_surface_tile, radiusDp, R.color.zinc_line_field)
            clipToOutline = true
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
            addView(
                Zui.icon(ctx, R.drawable.ic_zinc_music, iconSizeDp, R.color.zinc_text_icon).apply {
                    layoutParams = LayoutParams(Zui.dp(ctx, iconSizeDp), Zui.dp(ctx, iconSizeDp), Gravity.CENTER)
                }
            )
            addView(art, LayoutParams(-1, -1))
            if (!squareGrid) {
                layoutParams = Zui.lp(Zui.dp(ctx, sizeDp), Zui.dp(ctx, sizeDp))
            }
        }
        return box to art
    }

    private class SquareFrameLayout(ctx: Context) : FrameLayout(ctx) {
        override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
            super.onMeasure(widthMeasureSpec, widthMeasureSpec)
        }
    }

    private fun createTrackVH(parent: ViewGroup): TrackVH {
        val ctx = parent.context
        val (artBox, art) = createArtworkBox(ctx, 48, Zui.R_SM, 22)
        (artBox.layoutParams as LinearLayout.LayoutParams).marginEnd = Zui.dp(ctx, Zui.S3)
        val name = Zui.text(ctx, ZType.BODY_STRONG, value = "", lines = 1)
        val meta = Zui.text(ctx, ZType.META, R.color.zinc_text_secondary, "", lines = 1)
        val dur = Zui.text(ctx, ZType.NUMERIC, R.color.zinc_text_secondary, "", lines = 1).apply {
            setPadding(Zui.dp(ctx, Zui.S2), 0, Zui.dp(ctx, 2), 0)
        }
        val more = Zui.iconButton(ctx, R.drawable.ic_zinc_more, "Song options") {}
        val root = Zui.hbox(ctx).apply {
            minimumHeight = Zui.dp(ctx, 64)
            setPadding(Zui.dp(ctx, 6), Zui.dp(ctx, 8), Zui.dp(ctx, 2), Zui.dp(ctx, 8))
            background = rowPressedBg(ctx)
            foreground = Zui.focusRing(ctx, Zui.R_MD)
            isClickable = true
            isFocusable = true
            addView(artBox)
            addView(Zui.vbox(ctx).apply {
                layoutParams = Zui.lp(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                addView(name)
                addView(meta.apply { setPadding(0, Zui.dp(ctx, 2), 0, 0) })
            })
            addView(dur)
            addView(more)
            layoutParams = RecyclerView.LayoutParams(-1, -2)
        }
        return TrackVH(root, art, name, meta, dur, more)
    }

    private fun bindTrackVH(
        h: TrackVH,
        track: LocalTrack,
        onTap: () -> Unit,
    ) {
        h.name.text = track.title
        h.meta.text = "${track.artist} · ${track.album}"
        val durText = MusicLibrary.formatDuration(track.durationMs)
        h.dur.text = durText
        h.dur.visibility = if (track.durationMs > 0L) View.VISIBLE else View.GONE
        h.root.contentDescription = "${track.title}, ${track.artist}, $durText"
        h.more.contentDescription = "More options for ${track.title}"
        val openSheet = { showTrackSheet(track, onTap) }
        h.root.setOnClickListener { openSheet() }
        h.root.setOnLongClickListener { openSheet(); true }
        ViewCompat.replaceAccessibilityAction(
            h.root,
            AccessibilityActionCompat.ACTION_CLICK,
            "Choose where to play",
            null,
        )
        ViewCompat.replaceAccessibilityAction(
            h.root,
            AccessibilityActionCompat.ACTION_LONG_CLICK,
            "Song options",
            null,
        )
        h.more.setOnClickListener { openSheet() }
        h.artJob = bindArtwork(
            artView = h.art,
            trackId = track.id,
            albumId = track.albumId,
            sizePx = songThumbPx,
            keyTag = "song:${track.id}:${track.albumId}",
            previousJob = h.artJob,
        )
    }

    private fun rowPressedBg(ctx: Context): StateListDrawable = StateListDrawable().apply {
        addState(
            intArrayOf(android.R.attr.state_pressed),
            Zui.rounded(ctx, ctx.getColor(R.color.zinc_surface_pressed), Zui.R_MD),
        )
    }

    // ---------------------------------------------------------------- adapters

    private inner class MainAdapter : ListAdapter<MainItem, RecyclerView.ViewHolder>(MainDiff) {
        override fun getItemViewType(position: Int): Int = when (getItem(position)) {
            is MainItem.ActionHeader -> VIEW_ACTION_HEADER
            is MainItem.Song -> VIEW_SONG
            is MainItem.Album -> VIEW_ALBUM
            is MainItem.Artist -> VIEW_ARTIST
        }

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RecyclerView.ViewHolder {
            val ctx = parent.context
            return when (viewType) {
                VIEW_ACTION_HEADER -> {
                    val playBtn = Zui.primaryButton(ctx, "Play all", R.drawable.ic_zinc_play) {
                        playVisibleTab(shuffle = false)
                    }
                    val shuffleBtn = Zui.secondaryButton(ctx, "Shuffle") {
                        playVisibleTab(shuffle = true)
                    }
                    val row = Zui.hbox(ctx).apply {
                        setPadding(Zui.dp(ctx, 6), 0, Zui.dp(ctx, 6), Zui.dp(ctx, 10))
                        addView(playBtn, Zui.lp(0, Zui.dp(ctx, 48), 1f))
                        addView(shuffleBtn, Zui.lp(0, Zui.dp(ctx, 48), 1f).apply { marginStart = Zui.dp(ctx, 8) })
                        layoutParams = RecyclerView.LayoutParams(-1, -2)
                    }
                    ActionHeaderVH(row, playBtn, shuffleBtn)
                }
                VIEW_SONG -> createTrackVH(parent)
                VIEW_ALBUM -> {
                    val (artBox, art) = createArtworkBox(ctx, 0, Zui.R_LG, 28, squareGrid = true)
                    val titleView = Zui.text(ctx, ZType.BODY_STRONG, value = "", lines = 1)
                    val metaView = Zui.text(ctx, ZType.META, R.color.zinc_text_secondary, "", lines = 1)
                    val root = Zui.vbox(ctx).apply {
                        setPadding(Zui.dp(ctx, 6), Zui.dp(ctx, 6), Zui.dp(ctx, 6), Zui.dp(ctx, 12))
                        addView(artBox, Zui.lp(-1, -2))
                        addView(titleView.apply { setPadding(0, Zui.dp(ctx, 8), 0, 0) })
                        addView(metaView.apply { setPadding(0, Zui.dp(ctx, 2), 0, 0) })
                        layoutParams = RecyclerView.LayoutParams(-1, -2)
                        Zui.pressable(this, Zui.R_LG)
                    }
                    AlbumVH(root, art, titleView, metaView)
                }
                VIEW_ARTIST -> {
                    val well = FrameLayout(ctx).apply {
                        background = Zui.surface(ctx, R.color.zinc_surface_tile, Zui.R_SM, R.color.zinc_line_field)
                        layoutParams = Zui.lp(Zui.dp(ctx, 44), Zui.dp(ctx, 44)).apply { marginEnd = Zui.dp(ctx, Zui.S3) }
                        addView(Zui.icon(ctx, R.drawable.ic_zinc_music, 20, R.color.zinc_text_icon).apply {
                            layoutParams = LayoutParams(Zui.dp(ctx, 20), Zui.dp(ctx, 20), Gravity.CENTER)
                        })
                    }
                    val nameView = Zui.text(ctx, ZType.BODY_STRONG, value = "", lines = 1)
                    val metaView = Zui.text(ctx, ZType.META, R.color.zinc_text_secondary, "", lines = 1)
                    val chev = Zui.icon(ctx, R.drawable.ic_zinc_chevright, 18, R.color.zinc_text_tertiary).apply {
                        (layoutParams as LinearLayout.LayoutParams).marginStart = Zui.dp(ctx, Zui.S2)
                    }
                    val root = Zui.hbox(ctx).apply {
                        minimumHeight = Zui.dp(ctx, 64)
                        setPadding(Zui.dp(ctx, 6), Zui.dp(ctx, 8), Zui.dp(ctx, 10), Zui.dp(ctx, 8))
                        background = rowPressedBg(ctx)
                        foreground = Zui.focusRing(ctx, Zui.R_MD)
                        isClickable = true
                        isFocusable = true
                        addView(well)
                        addView(Zui.vbox(ctx).apply {
                            layoutParams = Zui.lp(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                            addView(nameView)
                            addView(metaView.apply { setPadding(0, Zui.dp(ctx, 2), 0, 0) })
                        })
                        addView(chev)
                        layoutParams = RecyclerView.LayoutParams(-1, -2)
                    }
                    ArtistVH(root, nameView, metaView)
                }
                else -> throw IllegalStateException("Unknown viewType $viewType")
            }
        }

        override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) {
            when (val item = getItem(position)) {
                is MainItem.ActionHeader -> {
                    val h = holder as ActionHeaderVH
                    val tabLabel = currentTab.label.lowercase()
                    h.play.contentDescription = "Play all $tabLabel on this phone"
                    h.shuffle.contentDescription = "Shuffle $tabLabel on this phone"
                }
                is MainItem.Song -> {
                    val h = holder as TrackVH
                    val track = item.track
                    bindTrackVH(h, track) {
                        val pos = h.adapterPosition
                        val startIdx = if (pos > 0 && pos - 1 < displayedTracks.size && displayedTracks[pos - 1].id == track.id) {
                            pos - 1
                        } else {
                            displayedTracks.indexOfFirst { it.id == track.id }.coerceAtLeast(0)
                        }
                        MusicPlayback.playTracks(context, displayedTracks, startIdx, shuffle = false)
                    }
                }
                is MainItem.Album -> {
                    val h = holder as AlbumVH
                    val album = item.album
                    h.name.text = album.title
                    val yearStr = album.year.takeIf { it > 0 }?.toString()
                    h.meta.text = listOfNotNull(album.artist, yearStr).joinToString(" · ")
                    h.root.contentDescription = listOfNotNull(
                        album.title,
                        album.artist,
                        yearStr,
                        MusicLibrary.countText(album.trackCount, "song"),
                    ).joinToString(", ")
                    h.root.setOnClickListener { openAlbum(album.id) }
                    h.artJob = bindArtwork(
                        artView = h.art,
                        trackId = album.artworkTrackId,
                        albumId = album.id,
                        sizePx = albumThumbPx,
                        keyTag = "album:${album.id}:${album.artworkTrackId}",
                        previousJob = h.artJob,
                    )
                }
                is MainItem.Artist -> {
                    val h = holder as ArtistVH
                    val artist = item.artist
                    h.name.text = artist.name
                    val albumsText = MusicLibrary.countText(artist.albumCount, "album")
                    val songsText = MusicLibrary.countText(artist.trackCount, "song")
                    h.meta.text = "$albumsText · $songsText"
                    h.root.contentDescription = "${artist.name}, $albumsText, $songsText"
                    h.root.setOnClickListener { openArtist(artist.id) }
                }
            }
        }

        override fun onViewRecycled(holder: RecyclerView.ViewHolder) {
            (holder as? ArtHolder)?.cancelArt()
            super.onViewRecycled(holder)
        }
    }

    private inner class DetailAdapter : ListAdapter<DetailItem, RecyclerView.ViewHolder>(DetailDiff) {
        override fun getItemViewType(position: Int): Int = when (getItem(position)) {
            is DetailItem.Header -> VIEW_DETAIL_HEADER
            is DetailItem.Song -> VIEW_SONG
        }

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RecyclerView.ViewHolder {
            val ctx = parent.context
            if (viewType == VIEW_SONG) return createTrackVH(parent)

            val (artBox, art) = createArtworkBox(ctx, 120, Zui.R_LG, 36)
            (artBox.layoutParams as LinearLayout.LayoutParams).gravity = Gravity.CENTER_HORIZONTAL
            val nameView = Zui.text(ctx, ZType.TITLE_L, value = "", lines = 2).apply {
                gravity = Gravity.CENTER_HORIZONTAL
                ViewCompat.setAccessibilityHeading(this, true)
            }
            val metaView = Zui.text(ctx, ZType.META, R.color.zinc_text_secondary, "").apply {
                gravity = Gravity.CENTER_HORIZONTAL
            }
            val playBtn = Zui.primaryButton(ctx, "Play", R.drawable.ic_zinc_play) {
                if (detailTracks.isNotEmpty()) {
                    MusicPlayback.playTracks(context, detailTracks, 0, shuffle = false)
                }
            }
            val shuffleBtn = Zui.secondaryButton(ctx, "Shuffle") {
                if (detailTracks.isNotEmpty()) {
                    MusicPlayback.playTracks(context, detailTracks, 0, shuffle = true)
                }
            }
            val playNextBtn = Zui.secondaryButton(ctx, "Play next") {
                val tracks = detailTracks
                if (tracks.isNotEmpty()) enqueueAction(if (tracks.size == 1) "Plays next" else "${tracks.size} songs play next") { MusicPlayback.playNext(tracks) }
            }
            val addQueueBtn = Zui.secondaryButton(ctx, "Add to queue") {
                val tracks = detailTracks
                // N-1: state how many were added, so adding an album twice is visible.
                if (tracks.isNotEmpty()) enqueueAction(songsAdded(tracks.size)) { MusicPlayback.addToQueue(tracks) }
            }

            val root = Zui.vbox(ctx).apply {
                setPadding(Zui.dp(ctx, 6), Zui.dp(ctx, 8), Zui.dp(ctx, 6), Zui.dp(ctx, 16))
                addView(artBox)
                addView(nameView, Zui.lp().apply { topMargin = Zui.dp(ctx, 14) })
                addView(metaView, Zui.lp().apply { topMargin = Zui.dp(ctx, 6) })
                addView(Zui.hbox(ctx).apply {
                    addView(playBtn, Zui.lp(0, Zui.dp(ctx, 48), 1f))
                    addView(shuffleBtn, Zui.lp(0, Zui.dp(ctx, 48), 1f).apply { marginStart = Zui.dp(ctx, 8) })
                }, Zui.lp().apply { topMargin = Zui.dp(ctx, 16) })
                addView(Zui.hbox(ctx).apply {
                    addView(playNextBtn, Zui.lp(0, Zui.dp(ctx, 48), 1f))
                    addView(addQueueBtn, Zui.lp(0, Zui.dp(ctx, 48), 1f).apply { marginStart = Zui.dp(ctx, 8) })
                }, Zui.lp().apply { topMargin = Zui.dp(ctx, 8) })
                layoutParams = RecyclerView.LayoutParams(-1, -2)
            }
            return DetailHeaderVH(root, art, nameView, metaView)
        }

        override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) {
            when (val item = getItem(position)) {
                is DetailItem.Header -> {
                    val h = holder as DetailHeaderVH
                    h.name.text = item.name
                    h.meta.text = item.meta
                    h.artJob = bindArtwork(
                        artView = h.art,
                        trackId = item.artworkTrackId,
                        albumId = item.artworkAlbumId,
                        sizePx = detailArtPx,
                        keyTag = "detail:${item.artworkAlbumId}:${item.artworkTrackId}",
                        previousJob = h.artJob,
                    )
                }
                is DetailItem.Song -> {
                    val h = holder as TrackVH
                    val track = item.track
                    bindTrackVH(h, track) {
                        val pos = h.adapterPosition
                        val startIdx = if (pos > 0 && pos - 1 < detailTracks.size && detailTracks[pos - 1].id == track.id) {
                            pos - 1
                        } else {
                            detailTracks.indexOfFirst { it.id == track.id }.coerceAtLeast(0)
                        }
                        MusicPlayback.playTracks(context, detailTracks, startIdx, shuffle = false)
                    }
                }
            }
        }

        override fun onViewRecycled(holder: RecyclerView.ViewHolder) {
            (holder as? ArtHolder)?.cancelArt()
            super.onViewRecycled(holder)
        }
    }

    private class ActionHeaderVH(
        root: LinearLayout,
        val play: TextView,
        val shuffle: TextView,
    ) : RecyclerView.ViewHolder(root)

    private class TrackVH(
        val root: LinearLayout,
        val art: ImageView,
        val name: TextView,
        val meta: TextView,
        val dur: TextView,
        val more: ImageView,
    ) : RecyclerView.ViewHolder(root), ArtHolder {
        var artJob: Job? = null
        override fun cancelArt() {
            artJob?.cancel()
            artJob = null
        }
    }

    private class AlbumVH(
        val root: LinearLayout,
        val art: ImageView,
        val name: TextView,
        val meta: TextView,
    ) : RecyclerView.ViewHolder(root), ArtHolder {
        var artJob: Job? = null
        override fun cancelArt() {
            artJob?.cancel()
            artJob = null
        }
    }

    private class ArtistVH(
        val root: LinearLayout,
        val name: TextView,
        val meta: TextView,
    ) : RecyclerView.ViewHolder(root)

    private class DetailHeaderVH(
        root: LinearLayout,
        val art: ImageView,
        val name: TextView,
        val meta: TextView,
    ) : RecyclerView.ViewHolder(root), ArtHolder {
        var artJob: Job? = null
        override fun cancelArt() {
            artJob?.cancel()
            artJob = null
        }
    }

    private enum class Tab(val label: String) {
        SONGS("Songs"),
        ALBUMS("Albums"),
        ARTISTS("Artists");

        companion object {
            fun fromName(name: String?): Tab = entries.firstOrNull { it.name == name } ?: SONGS
        }
    }

    private data class ScanResult(
        val tracks: List<LocalTrack>,
        val albums: List<MusicAlbum>,
        val artists: List<MusicArtist>,
        val albumsById: Map<Long, MusicAlbum>,
        val artistsById: Map<Long, MusicArtist>,
        val filtered: FilterResult,
    )

    private data class FilterResult(
        val tab: Tab,
        val tracks: List<LocalTrack>,
        val albums: List<MusicAlbum>,
        val artists: List<MusicArtist>,
        val items: List<MainItem>,
        val shownCount: Int,
        val totalCount: Int,
    )

    private sealed class MainItem {
        data object ActionHeader : MainItem()
        data class Song(val track: LocalTrack) : MainItem()
        data class Album(val album: MusicAlbum) : MainItem()
        data class Artist(val artist: MusicArtist) : MainItem()
    }

    private sealed class DetailItem {
        data class Header(
            val name: String,
            val meta: String,
            val artworkTrackId: Long,
            val artworkAlbumId: Long,
        ) : DetailItem()
        data class Song(val track: LocalTrack) : DetailItem()
    }

    private object MainDiff : DiffUtil.ItemCallback<MainItem>() {
        override fun areItemsTheSame(oldItem: MainItem, newItem: MainItem): Boolean = when {
            oldItem is MainItem.ActionHeader && newItem is MainItem.ActionHeader -> true
            oldItem is MainItem.Song && newItem is MainItem.Song -> oldItem.track.id == newItem.track.id
            oldItem is MainItem.Album && newItem is MainItem.Album -> oldItem.album.id == newItem.album.id
            oldItem is MainItem.Artist && newItem is MainItem.Artist -> oldItem.artist.id == newItem.artist.id
            else -> false
        }

        override fun areContentsTheSame(oldItem: MainItem, newItem: MainItem): Boolean = oldItem == newItem
    }

    private object DetailDiff : DiffUtil.ItemCallback<DetailItem>() {
        override fun areItemsTheSame(oldItem: DetailItem, newItem: DetailItem): Boolean = when {
            oldItem is DetailItem.Header && newItem is DetailItem.Header -> true
            oldItem is DetailItem.Song && newItem is DetailItem.Song -> oldItem.track.id == newItem.track.id
            else -> false
        }

        override fun areContentsTheSame(oldItem: DetailItem, newItem: DetailItem): Boolean = oldItem == newItem
    }

    private companion object {
        const val SEARCH_DEBOUNCE_MS = 120L
        const val RESCAN_DEBOUNCE_MS = 500L
        const val RESCAN_THROTTLE_MS = 5_000L

        const val VIEW_ACTION_HEADER = 0
        const val VIEW_SONG = 1
        const val VIEW_ALBUM = 2
        const val VIEW_ARTIST = 3
        const val VIEW_DETAIL_HEADER = 4

        const val STATE_TAB = "zinc.music.tab"
        const val STATE_QUERY = "zinc.music.query"
        const val STATE_ALBUM_ID = "zinc.music.album_id"
        const val STATE_ARTIST_ID = "zinc.music.artist_id"
    }
}
