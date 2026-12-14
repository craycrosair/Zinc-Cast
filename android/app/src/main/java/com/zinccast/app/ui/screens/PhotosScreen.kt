package com.zinccast.app.ui.screens

import android.content.Context
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.view.ViewCompat
import androidx.core.view.accessibility.AccessibilityNodeInfoCompat.AccessibilityActionCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.findViewTreeLifecycleOwner
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.zinccast.app.R
import com.zinccast.app.ZincApplication
import com.zinccast.app.core.GrantResult
import com.zinccast.app.core.PhotoLibrary
import com.zinccast.app.core.PhotoLoader
import com.zinccast.app.core.PhotoMedia
import com.zinccast.app.core.queue.QueueItem
import com.zinccast.app.core.queue.QueueKind
import com.zinccast.app.core.queue.QueueLoad
import com.zinccast.app.core.queue.QueueOps
import com.zinccast.app.core.queue.QueueResult
import com.zinccast.app.core.queue.QueueStore
import com.zinccast.app.ui.kit.CompactHeader
import com.zinccast.app.ui.kit.ZType
import com.zinccast.app.ui.kit.ZincSheet
import com.zinccast.app.ui.kit.Zui
import com.zinccast.app.ui.sheets.PhotoSheet
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.Collections
import kotlin.math.roundToInt

/**
 * Photos destination: user-picked photos stored in the PHOTOS [QueueStore] (D-12 Photo Picker
 * only), thumbnail grid, multi-select reordering/removal with grant cleanup, and slideshow entry.
 */
class PhotosScreen(context: Context) : FrameLayout(context) {

    var onPickPhotos: ((maxItems: Int) -> Unit)? = null
    var onOpenViewer: ((startEntryId: Long, slideshow: Boolean) -> Unit)? = null
    var onCastSlideshow: (() -> Unit)? = null
    var onCastPhoto: ((entryId: Long) -> Unit)? = null
    var onShowMessage: ((String) -> Unit)? = null
    var onBackStateChanged: (() -> Unit)? = null

    private val store: QueueStore?
        get() = (context.applicationContext as? ZincApplication)?.queues?.store(QueueKind.PHOTOS)

    private val photoLoader = PhotoLoader(context)

    private val headerBox = Zui.vbox(context)
    private val normalHeader = Zui.vbox(context)
    private val titleView = Zui.text(context, ZType.DISPLAY, value = "Photos")
    private val overflowButton: ImageView
    private val countView = Zui.text(context, ZType.META, R.color.zinc_text_secondary, "")
    private val actionsBox = Zui.vbox(context)
    /** Compact `+` in the header (upgrade plan §9.1); the system Photo Picker does the browsing. */
    private val addButton: ImageView
    private val castSlideshowButton: TextView
    private val limitNoteView: TextView

    private val selectionBar = Zui.vbox(context)
    private val selectionCountView = Zui.text(context, ZType.TITLE_M, value = "0 selected", lines = 1)
    private val selectAllButton: TextView
    private val cancelSelectionButton: TextView
    private val removeSelectedButton: TextView
    private val moveStartButton: TextView
    private val moveEndButton: TextView
    private val removeUnavailableButton: TextView

    private val noticesBox = Zui.vbox(context)
    private val recoveredBanner: LinearLayout
    private val saveFailedBanner: LinearLayout

    private val list = RecyclerView(context)
    private val compactHeader = CompactHeader(headerBox, list).also {
        it.attach()
        it.onListResized = { applyBottomPadding() }
    }
    private val stateContainer = FrameLayout(context)
    private val adapter = PhotoGridAdapter()

    private var observeJob: Job? = null
    private var reconcileJob: Job? = null
    private var addJob: Job? = null
    private var mutationJob: Job? = null

    private var currentLoad: QueueLoad = QueueLoad.Loading
    private var currentItems: List<QueueItem> = emptyList()
    private var saveFailed = false
    private var tvName: String? = null
    private var selectionMode = false
    private val selectedIds = LinkedHashSet<Long>()
    private val unavailableIds = HashSet<Long>()
    private val pendingPickedUris = ArrayList<String>()

    private var bottomInset = 0
    private var miniPlayerHeight = 0

    init {
        setBackgroundColor(context.getColor(R.color.zinc_surface_0))

        val page = Zui.vbox(context)
        headerBox.setPadding(Zui.dp(context, Zui.S5), Zui.dp(context, 16), Zui.dp(context, Zui.S5), 0)

        ViewCompat.setAccessibilityHeading(titleView, true)
        addButton = Zui.iconButton(context, R.drawable.ic_zinc_plus, "Add photos", R.color.zinc_text_primary) {
            launchPicker()
        }
        overflowButton = Zui.iconButton(context, R.drawable.ic_zinc_more, "More options") {
            showOverflowSheet()
        }.apply {
            visibility = GONE
        }

        normalHeader.addView(
            Zui.hbox(context).apply {
                addView(
                    titleView,
                    Zui.lp(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                        marginEnd = Zui.dp(context, Zui.S2)
                    },
                )
                addView(addButton)
                addView(overflowButton)
            },
            Zui.lp(),
        )
        normalHeader.addView(
            countView.apply {
                setPadding(0, Zui.dp(context, 4), 0, 0)
            },
            Zui.lp(),
        )

        castSlideshowButton = Zui.primaryButton(context, "Cast slideshow", R.drawable.ic_zinc_tv) {
            onCastSlideshow?.invoke()
        }
        limitNoteView = Zui.text(
            context,
            ZType.META,
            R.color.zinc_text_secondary,
            "You can keep up to ${PhotoLibrary.maxPhotosFor(Build.VERSION.SDK_INT)} photos here. Remove some to add more.",
        ).apply {
            setPadding(0, Zui.dp(context, Zui.S2), 0, 0)
            visibility = GONE
        }

        actionsBox.apply {
            visibility = GONE
            addView(
                castSlideshowButton,
                Zui.lp(h = Zui.dp(context, 48)).apply { topMargin = Zui.dp(context, Zui.S3) },
            )
            addView(limitNoteView, Zui.lp())
        }
        normalHeader.addView(actionsBox, Zui.lp())
        headerBox.addView(normalHeader, Zui.lp())

        ViewCompat.setAccessibilityHeading(selectionCountView, true)
        selectAllButton = Zui.ghostButton(context, "Select all") {
            selectAll()
        }
        cancelSelectionButton = Zui.ghostButton(context, "Cancel") {
            exitSelectionMode(announce = true)
        }
        removeSelectedButton = Zui.secondaryButton(context, "Remove", R.drawable.ic_zinc_trash) {
            removeSelected()
        }.apply {
            val danger = context.getColor(R.color.zinc_status_danger)
            setTextColor(danger)
            compoundDrawablesRelative.firstOrNull()?.mutate()?.setTint(danger)
        }
        moveStartButton = Zui.secondaryButton(context, "Move to start") {
            moveSelected(toStart = true)
        }
        moveEndButton = Zui.secondaryButton(context, "Move to end") {
            moveSelected(toStart = false)
        }
        removeUnavailableButton = Zui.secondaryButton(context, "Remove all unavailable") {
            removeAllUnavailable()
        }.apply {
            visibility = GONE
        }

        selectionBar.apply {
            visibility = GONE
            addView(
                Zui.hbox(context).apply {
                    minimumHeight = Zui.dp(context, 48)
                    addView(
                        selectionCountView,
                        Zui.lp(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                            marginEnd = Zui.dp(context, Zui.S2)
                        },
                    )
                    addView(selectAllButton)
                    addView(cancelSelectionButton)
                },
                Zui.lp(),
            )
            addView(
                HorizontalScrollView(context).apply {
                    isHorizontalScrollBarEnabled = false
                    clipToPadding = false
                    addView(
                        Zui.hbox(context).apply {
                            val gap = Zui.dp(context, Zui.S2)
                            addView(removeSelectedButton, Zui.lp(-2, Zui.dp(context, 48)))
                            addView(moveStartButton, Zui.lp(-2, Zui.dp(context, 48)).apply { marginStart = gap })
                            addView(moveEndButton, Zui.lp(-2, Zui.dp(context, 48)).apply { marginStart = gap })
                            addView(removeUnavailableButton, Zui.lp(-2, Zui.dp(context, 48)).apply { marginStart = gap })
                        },
                    )
                },
                Zui.lp().apply { topMargin = Zui.dp(context, Zui.S2) },
            )
        }
        headerBox.addView(selectionBar, Zui.lp())

        recoveredBanner = Zui.notice(
            context,
            R.drawable.ic_zinc_warn,
            "Your photo list couldn't be restored and was reset.",
            tint = R.color.zinc_status_warning,
            action = "OK",
        ) {
            store?.clearRecoveredNotice()
        }.apply {
            visibility = GONE
        }

        saveFailedBanner = Zui.notice(
            context,
            R.drawable.ic_zinc_warn,
            "Couldn't save your latest changes",
            "Changes made now might not stay saved if you close the app.",
            tint = R.color.zinc_status_warning,
        ).apply {
            visibility = GONE
        }

        noticesBox.apply {
            visibility = GONE
            addView(recoveredBanner, Zui.lp().apply { topMargin = Zui.dp(context, Zui.S3) })
            addView(saveFailedBanner, Zui.lp().apply { topMargin = Zui.dp(context, Zui.S2) })
        }
        headerBox.addView(noticesBox, Zui.lp())
        headerBox.addView(Zui.spacer(context, Zui.S3))

        page.addView(headerBox, Zui.lp())

        val body = FrameLayout(context)
        list.layoutManager = GridLayoutManager(context, spanForWidthDp(resources.configuration.screenWidthDp))
        list.adapter = adapter
        list.clipToPadding = false
        list.setItemViewCacheSize(24)
        list.setPadding(Zui.dp(context, 14), 0, Zui.dp(context, 14), Zui.dp(context, 120))
        body.addView(list, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        body.addView(stateContainer, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        page.addView(body, Zui.lp(h = 0, weight = 1f))
        addView(page, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))

        applyBottomPadding()
        store?.let {
            renderLoad(it.state.value)
            renderSaveFailed(it.saveFailed.value)
        } ?: renderLoad(QueueLoad.Loading)
    }

    val canGoBack: Boolean
        get() = selectionMode

    fun handleBack(): Boolean {
        if (!selectionMode) return false
        exitSelectionMode(announce = true)
        return true
    }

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

    fun setTvAvailable(name: String?) {
        val clean = name?.trim()?.takeIf { it.isNotEmpty() }
        if (tvName == clean) return
        tvName = clean
        updateHeaderActions()
    }

    fun saveState(out: Bundle) {
        out.putBoolean(STATE_SELECTION_MODE, selectionMode)
        out.putLongArray(STATE_SELECTED_IDS, selectedIds.toLongArray())
    }

    fun restoreState(state: Bundle?) {
        if (state == null) return
        val restoredMode = state.getBoolean(STATE_SELECTION_MODE, false)
        val restoredIds = state.getLongArray(STATE_SELECTED_IDS)
        selectedIds.clear()
        if (restoredMode) {
            selectionMode = true
            if (restoredIds != null) {
                if (currentLoad is QueueLoad.Ready) {
                    val valid = currentItems.mapTo(HashSet(currentItems.size)) { it.entryId }
                    for (id in restoredIds) {
                        if (id in valid) selectedIds.add(id)
                    }
                } else {
                    for (id in restoredIds) {
                        selectedIds.add(id)
                    }
                }
            }
            if (currentLoad is QueueLoad.Ready && (currentItems.isEmpty() || selectedIds.isEmpty())) {
                selectionMode = false
                selectedIds.clear()
            }
        } else {
            selectionMode = false
        }
        compactHeader.reset()
        updateHeaderAndList()
        onBackStateChanged?.invoke()
    }

    fun refresh() {
        val s = store ?: return
        val load = s.state.value
        if (load is QueueLoad.Failed) {
            s.load()
            return
        }
        if (load is QueueLoad.Ready && unavailableIds.isNotEmpty()) {
            unavailableIds.clear()
            submitGridItems()
        }
        renderLoad(load)
        renderSaveFailed(s.saveFailed.value)
    }

    fun addPicked(uris: List<String>) {
        if (uris.isEmpty()) return
        val owner = findViewTreeLifecycleOwner()
        if (owner == null) {
            pendingPickedUris.addAll(uris)
            return
        }
        launchAddPicked(owner, uris)
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        if (w <= 0) return
        val availPx = (w - list.paddingLeft - list.paddingRight).coerceAtLeast(1)
        val availDp = (availPx / resources.displayMetrics.density).toInt()
        (list.layoutManager as? GridLayoutManager)?.spanCount = spanForWidthDp(availDp)
        compactHeader.reset()
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        val owner = findViewTreeLifecycleOwner()
        val s = store
        if (owner != null && s != null && observeJob?.isActive != true) {
            observeJob = owner.lifecycleScope.launch {
                owner.repeatOnLifecycle(Lifecycle.State.STARTED) {
                    launch {
                        s.state.collect { load -> renderLoad(load) }
                    }
                    launch {
                        s.saveFailed.collect { failed -> renderSaveFailed(failed) }
                    }
                }
            }
        }
        if (pendingPickedUris.isNotEmpty() && owner != null) {
            val queued = pendingPickedUris.toList()
            pendingPickedUris.clear()
            launchAddPicked(owner, queued)
        }
    }

    override fun onDetachedFromWindow() {
        observeJob?.cancel()
        observeJob = null
        reconcileJob?.cancel()
        reconcileJob = null
        addJob?.cancel()
        addJob = null
        mutationJob?.cancel()
        mutationJob = null
        photoLoader.clear()
        super.onDetachedFromWindow()
    }

    private fun launchPicker() {
        if (currentLoad !is QueueLoad.Ready) return // the limit is only known once the queue has loaded
        val rem = PhotoLibrary.remaining(currentItems.size, Build.VERSION.SDK_INT)
        if (rem <= 0) {
            onShowMessage?.invoke(limitMessage())
            return
        }
        onPickPhotos?.invoke(rem)
    }

    private fun launchAddPicked(owner: LifecycleOwner, uris: List<String>) {
        val s = store ?: return
        val prev = addJob
        val pendingReconcile = reconcileJob
        addJob = owner.lifecycleScope.launch {
            prev?.join()
            // A running grant reconcile could release the grants this add is about to take.
            pendingReconcile?.join()
            val currentQueue = s.awaitLoaded()
            if (s.state.value is QueueLoad.Failed) {
                onShowMessage?.invoke("Couldn't load your photos")
                return@launch
            }

            val existingUris = currentQueue.items.mapTo(HashSet(currentQueue.items.size)) { it.uri }
            val uniqueNew = PhotoLibrary.dedupe(existingUris, uris)
            val remaining = PhotoLibrary.remaining(currentQueue.size, Build.VERSION.SDK_INT)

            if (remaining <= 0) {
                onShowMessage?.invoke(limitMessage())
                return@launch
            }
            if (uniqueNew.isEmpty()) {
                onShowMessage?.invoke("Already in Photos")
                return@launch
            }

            val cappedByInitial = uniqueNew.size > remaining
            val toProcess = if (cappedByInitial) uniqueNew.take(remaining) else uniqueNew
            val appCtx = context.applicationContext ?: context

            val persistedInRun = Collections.synchronizedSet(LinkedHashSet<String>())
            val sessionOnlyInRun = Collections.synchronizedSet(HashSet<String>())
            val committedUris = HashSet<String>()
            var unreadableCount = 0
            var addedCount = 0
            var sessionOnlyAddedCount = 0
            var cappedAtUpdate = false
            var updateReason: QueueResult.Reason? = null

            try {
                val preparedItems = withContext(Dispatchers.IO) {
                    val items = ArrayList<QueueItem>(toProcess.size)
                    for (uriStr in toProcess) {
                        ensureActive()
                        val parsed = runCatching { Uri.parse(uriStr) }.getOrNull()
                        if (parsed == null) {
                            unreadableCount++
                            continue
                        }
                        when (val grantResult = PhotoMedia.takeGrant(appCtx, parsed)) {
                            GrantResult.FAILED -> {
                                unreadableCount++
                                continue
                            }
                            GrantResult.PERSISTED -> persistedInRun.add(uriStr)
                            GrantResult.SESSION_ONLY -> Unit
                        }
                        val meta = PhotoMedia.readMeta(appCtx, parsed)
                        if (meta == null) {
                            if (persistedInRun.remove(uriStr)) {
                                PhotoMedia.releaseGrant(appCtx, parsed)
                            }
                            unreadableCount++
                            continue
                        }
                        if (uriStr !in persistedInRun) {
                            sessionOnlyInRun.add(uriStr)
                        }
                        items.add(PhotoLibrary.toQueueItem(uriStr, meta))
                    }
                    items
                }

                if (preparedItems.isNotEmpty()) {
                    updateReason = s.updateAwait { q ->
                        val latestUris = q.items.mapTo(HashSet(q.items.size)) { it.uri }
                        val dedupedNow = ArrayList<QueueItem>(preparedItems.size)
                        for (item in preparedItems) {
                            if (latestUris.add(item.uri)) {
                                dedupedNow.add(item)
                            }
                        }
                        val remNow = PhotoLibrary.remaining(q.size, Build.VERSION.SDK_INT)
                        when {
                            dedupedNow.isEmpty() -> QueueResult.Rejected(QueueResult.Reason.NO_CHANGE)
                            remNow <= 0 -> {
                                cappedAtUpdate = true
                                QueueResult.Rejected(QueueResult.Reason.QUEUE_FULL)
                            }
                            else -> {
                                val accepted = if (dedupedNow.size > remNow) {
                                    cappedAtUpdate = true
                                    dedupedNow.take(remNow)
                                } else {
                                    dedupedNow
                                }
                                when (val addRes = QueueOps.addAll(q, accepted)) {
                                    is QueueResult.Ok -> {
                                        addedCount = accepted.size
                                        for (item in accepted) {
                                            committedUris.add(item.uri)
                                            if (item.uri in sessionOnlyInRun) {
                                                sessionOnlyAddedCount++
                                            }
                                        }
                                        addRes
                                    }
                                    is QueueResult.Rejected -> addRes
                                }
                            }
                        }
                    }
                    if (updateReason != null) {
                        addedCount = 0
                        sessionOnlyAddedCount = 0
                        committedUris.clear()
                    } else {
                        for (uri in committedUris) {
                            if (uri in sessionOnlyInRun) {
                                sessionOnlyUris.add(uri)
                            } else {
                                sessionOnlyUris.remove(uri)
                            }
                        }
                    }
                }
            } finally {
                val unadded = synchronized(persistedInRun) {
                    persistedInRun.filter { it !in committedUris }
                }
                if (unadded.isNotEmpty()) {
                    withContext(NonCancellable) {
                        releaseUnusedGrants(unadded, s.queue.items)
                    }
                }
            }

            val message = buildAddResultMessage(
                addedCount = addedCount,
                unreadableCount = unreadableCount,
                sessionOnlyCount = sessionOnlyAddedCount,
                hitLimit = cappedByInitial || cappedAtUpdate,
                updateReason = updateReason,
            )
            if (message != null) {
                onShowMessage?.invoke(message)
            }
        }
    }

    private fun buildAddResultMessage(
        addedCount: Int,
        unreadableCount: Int,
        sessionOnlyCount: Int,
        hitLimit: Boolean,
        updateReason: QueueResult.Reason?,
    ): String? = when {
        updateReason == QueueResult.Reason.LOAD_FAILED -> "Couldn't load your photos"
        updateReason == QueueResult.Reason.QUEUE_FULL -> limitMessage()
        addedCount > 0 -> {
            val parts = ArrayList<String>(3)
            parts.add("Added ${photoCountText(addedCount)}")
            if (unreadableCount > 0) {
                parts.add("${photoCountText(unreadableCount)} couldn't be added")
            } else if (hitLimit) {
                parts.add(limitMessage())
            }
            if (sessionOnlyCount > 0) {
                parts.add("${photoCountText(sessionOnlyCount)} can only be kept until you close the app")
            }
            parts.joinToString(". ")
        }
        unreadableCount > 0 -> "${photoCountText(unreadableCount)} couldn't be added"
        hitLimit -> limitMessage()
        else -> null
    }

    private fun renderLoad(load: QueueLoad) {
        compactHeader.reset()
        currentLoad = load
        when (load) {
            is QueueLoad.Loading -> {
                currentItems = emptyList()
                unavailableIds.clear()
                recoveredBanner.visibility = GONE
                updateNoticesVisibility()
                countView.text = ""
                overflowButton.visibility = GONE
                actionsBox.visibility = GONE
                setButtonEnabled(addButton, false) // no picking until the saved photos are known
                selectionBar.visibility = GONE
                normalHeader.visibility = VISIBLE
                adapter.submitList(emptyList())
                showState(
                    Zui.skeleton(context, 4, "Loading photos", tileDp = 56).apply {
                        setPadding(Zui.dp(context, Zui.S5), 0, Zui.dp(context, Zui.S5), 0)
                    },
                    gravity = Gravity.TOP,
                )
            }
            is QueueLoad.Failed -> {
                currentItems = emptyList()
                unavailableIds.clear()
                if (selectionMode) {
                    selectionMode = false
                    selectedIds.clear()
                    onBackStateChanged?.invoke()
                }
                recoveredBanner.visibility = GONE
                updateNoticesVisibility()
                countView.text = ""
                overflowButton.visibility = GONE
                actionsBox.visibility = GONE
                setButtonEnabled(addButton, false) // no picking until the saved photos are known
                selectionBar.visibility = GONE
                normalHeader.visibility = VISIBLE
                adapter.submitList(emptyList())
                showState(
                    Zui.emptyState(
                        context,
                        R.drawable.ic_zinc_alert,
                        "Couldn't load your photos",
                        load.message.ifBlank { "Something went wrong while opening your saved photos." },
                        action = "Try again",
                        actionIcon = R.drawable.ic_zinc_refresh,
                        iconTint = R.color.zinc_status_danger,
                    ) {
                        store?.load()
                    },
                )
            }
            is QueueLoad.Ready -> {
                currentItems = load.queue.items
                val validIds = currentItems.mapTo(HashSet(currentItems.size)) { it.entryId }
                val validUris = currentItems.mapTo(HashSet(currentItems.size)) { it.uri }
                unavailableIds.retainAll(validIds)
                selectedIds.retainAll(validIds)
                sessionOnlyUris.retainAll(validUris)
                if (selectionMode && selectedIds.isEmpty()) {
                    selectionMode = false
                    onBackStateChanged?.invoke()
                }

                if (!load.recovered && !grantsReconciled && reconcileJob?.isActive != true) {
                    val owner = findViewTreeLifecycleOwner()
                    val reconcileStore = store
                    if (owner != null && reconcileStore != null) {
                        val appCtx = context.applicationContext ?: context
                        // Never overlap an add (it takes grants for URIs not yet in the queue) or a
                        // queue mutation: wait for them, then keep every URI the queue holds *now*.
                        // launchAddPicked likewise waits for this job.
                        val pendingAdd = addJob
                        val pendingMutation = mutationJob
                        reconcileJob = owner.lifecycleScope.launch {
                            pendingAdd?.join()
                            pendingMutation?.join()
                            val keepUris = reconcileStore.queue.items.mapTo(HashSet()) { it.uri }
                            PhotoMedia.reconcileGrants(appCtx, keepUris)
                            grantsReconciled = true
                        }
                    }
                }

                recoveredBanner.visibility = if (load.recovered) VISIBLE else GONE
                updateNoticesVisibility()

                if (currentItems.isEmpty()) {
                    countView.text = ""
                    adapter.submitList(emptyList())
                    updateHeaderActions()
                    showState(
                        Zui.emptyState(
                            context,
                            R.drawable.ic_zinc_photos,
                            "No photos yet",
                            "Tap + to choose photos. Zinc Cast sees only the photos you pick.",
                        ),
                    )
                } else {
                    stateContainer.visibility = GONE
                    list.visibility = VISIBLE
                    updateHeaderAndList()
                }
            }
        }
    }

    private fun renderSaveFailed(failed: Boolean) {
        saveFailed = failed
        saveFailedBanner.visibility = if (failed) VISIBLE else GONE
        updateNoticesVisibility()
    }

    private fun updateNoticesVisibility() {
        val anyVisible = recoveredBanner.visibility == VISIBLE || saveFailedBanner.visibility == VISIBLE
        noticesBox.visibility = if (anyVisible) VISIBLE else GONE
    }

    private fun updateHeaderAndList() {
        updateHeaderActions()
        submitGridItems()
    }

    private fun updateHeaderActions() {
        val hasPhotos = currentItems.isNotEmpty()
        if (selectionMode && hasPhotos) {
            normalHeader.visibility = GONE
            selectionBar.visibility = VISIBLE
            val selCount = selectedIds.size
            selectionCountView.text = "$selCount selected"
            val anySelected = selCount > 0
            setButtonEnabled(removeSelectedButton, anySelected)
            setButtonEnabled(moveStartButton, anySelected)
            setButtonEnabled(moveEndButton, anySelected)
            setButtonEnabled(selectAllButton, selCount < currentItems.size)
            updateUnavailableActionVisibility()
        } else {
            selectionBar.visibility = GONE
            normalHeader.visibility = VISIBLE
            countView.text = if (hasPhotos) photoCountText(currentItems.size) else ""
            overflowButton.visibility = if (hasPhotos) VISIBLE else GONE
            actionsBox.visibility = if (hasPhotos) VISIBLE else GONE

            val rem = PhotoLibrary.remaining(currentItems.size, Build.VERSION.SDK_INT)
            val canAdd = rem > 0
            setButtonEnabled(addButton, canAdd)
            addButton.contentDescription = if (canAdd) {
                "Add photos"
            } else {
                "Add photos. Disabled: ${limitMessage()}"
            }
            limitNoteView.visibility = if (hasPhotos && !canAdd) VISIBLE else GONE
            val tv = tvName
            castSlideshowButton.contentDescription = if (tv != null) {
                "Cast slideshow to $tv"
            } else {
                "Cast slideshow to a TV"
            }
        }
    }

    private fun updateUnavailableActionVisibility() {
        val hasUnavailable = unavailableIds.any { id -> currentItems.any { it.entryId == id } }
        removeUnavailableButton.visibility = if (selectionMode && hasUnavailable) VISIBLE else GONE
    }

    private fun setButtonEnabled(btn: View, enabled: Boolean) {
        btn.isEnabled = enabled
        btn.alpha = if (enabled) 1f else 0.45f
    }

    private fun submitGridItems() {
        val total = currentItems.size
        val mapped = ArrayList<PhotoTileItem>(total)
        for (i in 0 until total) {
            val item = currentItems[i]
            mapped.add(
                PhotoTileItem(
                    item = item,
                    position = i,
                    totalCount = total,
                    selected = selectionMode && item.entryId in selectedIds,
                    selectionMode = selectionMode,
                    unavailable = item.entryId in unavailableIds,
                    sessionOnly = item.uri in sessionOnlyUris,
                ),
            )
        }
        adapter.submitList(mapped)
    }

    private fun enterSelectionMode(initialEntryId: Long, tileView: View) {
        if (currentItems.isEmpty()) return
        val wasSelection = selectionMode
        selectionMode = true
        selectedIds.add(initialEntryId)
        tileView.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
        updateHeaderAndList()
        if (!wasSelection) {
            compactHeader.reset()
            onBackStateChanged?.invoke()
            announceForAccessibility("Selection mode, ${selectedIds.size} selected")
        } else {
            announceForAccessibility("${selectedIds.size} selected")
        }
    }

    private fun toggleSelection(entryId: Long) {
        val nowSelected = if (entryId in selectedIds) {
            selectedIds.remove(entryId)
            false
        } else {
            selectedIds.add(entryId)
            true
        }
        updateHeaderAndList()
        val verb = if (nowSelected) "Selected" else "Deselected"
        announceForAccessibility("$verb, ${selectedIds.size} selected")
    }

    private fun selectAll() {
        if (!selectionMode || currentItems.isEmpty()) return
        selectedIds.clear()
        for (item in currentItems) {
            selectedIds.add(item.entryId)
        }
        updateHeaderAndList()
        announceForAccessibility("All ${selectedIds.size} selected")
    }

    private fun exitSelectionMode(announce: Boolean) {
        if (!selectionMode) return
        selectionMode = false
        selectedIds.clear()
        compactHeader.reset()
        updateHeaderAndList()
        onBackStateChanged?.invoke()
        if (announce) {
            announceForAccessibility("Selection cancelled")
        }
    }

    private fun removeSelected() {
        val targets = selectedIds.toSet()
        if (targets.isEmpty()) return
        removeEntries(targets, exitSelectionAfter = true)
    }

    private fun removeAllUnavailable() {
        val targets = unavailableIds.toSet()
        if (targets.isEmpty()) return
        removeEntries(targets, exitSelectionAfter = false)
    }

    private fun removeEntries(targetIds: Set<Long>, exitSelectionAfter: Boolean) {
        val s = store ?: return
        val owner = findViewTreeLifecycleOwner() ?: return
        val prev = mutationJob
        mutationJob = owner.lifecycleScope.launch {
            prev?.join()
            var committed = false
            var removedUris: List<String> = emptyList()
            var remainingItems: List<QueueItem> = emptyList()
            var removedCount = 0

            try {
                val reason = s.updateAwait { q ->
                    var nextQ = q
                    val removed = ArrayList<String>()
                    var count = 0
                    for (item in q.items) {
                        if (item.entryId in targetIds) {
                            when (val res = QueueOps.remove(nextQ, item.entryId)) {
                                is QueueResult.Ok -> {
                                    nextQ = res.queue
                                    removed.add(item.uri)
                                    count++
                                }
                                is QueueResult.Rejected -> Unit
                            }
                        }
                    }
                    if (count > 0) {
                        removedUris = removed
                        remainingItems = nextQ.items
                        removedCount = count
                        committed = true
                        QueueResult.Ok(nextQ)
                    } else {
                        QueueResult.Rejected(QueueResult.Reason.NO_CHANGE)
                    }
                }

                if (reason == null && removedCount > 0) {
                    val remainingUriSet = remainingItems.mapTo(HashSet(remainingItems.size)) { it.uri }
                    sessionOnlyUris.retainAll(remainingUriSet)
                    selectedIds.removeAll(targetIds)
                    unavailableIds.removeAll(targetIds)
                    if (exitSelectionAfter || selectedIds.isEmpty() && currentItems.isEmpty()) {
                        if (selectionMode) {
                            selectionMode = false
                            selectedIds.clear()
                            compactHeader.reset()
                            onBackStateChanged?.invoke()
                        }
                    }
                    updateHeaderAndList()
                    val msg = "Removed ${photoCountText(removedCount)}"
                    announceForAccessibility(msg)
                    onShowMessage?.invoke(msg)
                }
            } finally {
                if (committed && removedUris.isNotEmpty()) {
                    withContext(NonCancellable) {
                        releaseUnusedGrants(removedUris, s.queue.items)
                    }
                }
            }
        }
    }

    private fun moveSelected(toStart: Boolean) {
        val targets = selectedIds.toSet()
        if (targets.isEmpty()) return
        val s = store ?: return
        val owner = findViewTreeLifecycleOwner() ?: return
        val prev = mutationJob
        mutationJob = owner.lifecycleScope.launch {
            prev?.join()
            val reason = s.updateAwait { q ->
                if (q.items.size <= 1) return@updateAwait QueueResult.Rejected(QueueResult.Reason.NO_CHANGE)
                var nextQ = q
                var changed = false
                if (toStart) {
                    var targetIdx = 0
                    for (item in q.items) {
                        if (item.entryId !in targets) continue
                        val curIdx = nextQ.indexOf(item.entryId)
                        if (curIdx > targetIdx) {
                            when (val res = QueueOps.move(nextQ, curIdx, targetIdx)) {
                                is QueueResult.Ok -> {
                                    nextQ = res.queue
                                    changed = true
                                }
                                is QueueResult.Rejected -> Unit
                            }
                        }
                        targetIdx++
                    }
                } else {
                    var targetIdx = q.items.lastIndex
                    for (i in q.items.lastIndex downTo 0) {
                        val item = q.items[i]
                        if (item.entryId !in targets) continue
                        val curIdx = nextQ.indexOf(item.entryId)
                        if (curIdx in 0 until targetIdx) {
                            when (val res = QueueOps.move(nextQ, curIdx, targetIdx)) {
                                is QueueResult.Ok -> {
                                    nextQ = res.queue
                                    changed = true
                                }
                                is QueueResult.Rejected -> Unit
                            }
                        }
                        targetIdx--
                    }
                }
                if (changed) QueueResult.Ok(nextQ) else QueueResult.Rejected(QueueResult.Reason.NO_CHANGE)
            }
            if (reason == null) {
                val msg = if (toStart) "Moved to start" else "Moved to end"
                announceForAccessibility(msg)
                onShowMessage?.invoke(msg)
            }
        }
    }

    private fun showOverflowSheet() {
        if (currentItems.isEmpty()) return
        val sheet = ZincSheet(context, "Photos", photoCountText(currentItems.size))
        val unavailCount = unavailableIds.count { id -> currentItems.any { it.entryId == id } }
        if (unavailCount > 0) {
            sheet.body.addView(
                Zui.listRow(
                    context,
                    R.drawable.ic_zinc_warn,
                    "Remove all unavailable",
                    "Remove ${photoCountText(unavailCount)} that can't be opened",
                    iconTint = R.color.zinc_status_warning,
                ) {
                    sheet.dismiss()
                    removeAllUnavailable()
                }.apply {
                    layoutParams = Zui.lp().apply { bottomMargin = Zui.dp(context, Zui.S2) }
                },
            )
        }
        sheet.body.addView(
            Zui.listRow(
                context,
                R.drawable.ic_zinc_trash,
                "Clear all",
                "Remove all ${photoCountText(currentItems.size)} from Zinc Cast",
                iconTint = R.color.zinc_status_danger,
            ) {
                sheet.dismiss()
                confirmClearAll()
            },
        )
        sheet.show()
    }

    private fun confirmClearAll() {
        val count = currentItems.size
        if (count == 0) return
        MaterialAlertDialogBuilder(context)
            .setTitle("Clear all ${photoCountText(count)}?")
            .setMessage("This removes them from Zinc Cast. Nothing is deleted from your phone.")
            .setNegativeButton("Cancel", null)
            .setPositiveButton("Clear all") { _, _ -> clearAllPhotos() }
            .show()
    }

    private fun clearAllPhotos() {
        val s = store ?: return
        val owner = findViewTreeLifecycleOwner() ?: return
        val prev = mutationJob
        mutationJob = owner.lifecycleScope.launch {
            prev?.join()
            var committed = false
            var removedUris: List<String> = emptyList()
            try {
                val reason = s.updateAwait { q ->
                    if (q.isEmpty) return@updateAwait QueueResult.Rejected(QueueResult.Reason.NO_CHANGE)
                    removedUris = q.items.map { it.uri }
                    committed = true
                    QueueOps.clear(q)
                }
                if (reason == null) {
                    sessionOnlyUris.clear()
                    selectedIds.clear()
                    unavailableIds.clear()
                    if (selectionMode) {
                        selectionMode = false
                        compactHeader.reset()
                        onBackStateChanged?.invoke()
                    }
                    onShowMessage?.invoke("Cleared all photos")
                }
            } finally {
                if (committed && removedUris.isNotEmpty()) {
                    withContext(NonCancellable) {
                        releaseUnusedGrants(removedUris, s.queue.items)
                    }
                }
            }
        }
    }

    private suspend fun releaseUnusedGrants(removedUris: List<String>, remainingItems: List<QueueItem>) {
        if (removedUris.isEmpty()) return
        val remainingUriSet = remainingItems.mapTo(HashSet(remainingItems.size)) { it.uri }
        val toRelease = LinkedHashSet<String>()
        for (uri in removedUris) {
            if (uri !in remainingUriSet) {
                toRelease.add(uri)
            }
        }
        if (toRelease.isEmpty()) return
        val appCtx = context.applicationContext ?: context
        withContext(NonCancellable + Dispatchers.IO) {
            for (uriStr in toRelease) {
                runCatching { Uri.parse(uriStr) }.getOrNull()?.let { parsed ->
                    PhotoMedia.releaseGrant(appCtx, parsed)
                }
            }
        }
    }

    private fun showState(view: View, gravity: Int = Gravity.CENTER_VERTICAL) {
        compactHeader.reset()
        list.visibility = GONE
        stateContainer.removeAllViews()
        stateContainer.addView(
            view,
            LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT, gravity),
        )
        stateContainer.visibility = VISIBLE
    }

    private fun applyBottomPadding() {
        val effective = bottomInset + miniPlayerHeight
        val listBottom = compactHeader.bottomPaddingFor(effective + Zui.dp(context, Zui.S6))
        list.setPadding(list.paddingLeft, 0, list.paddingRight, listBottom)
        stateContainer.setPadding(0, 0, 0, effective)
    }

    private fun cellSizePx(): Int {
        val listW = if (list.width > 0) {
            list.width - list.paddingLeft - list.paddingRight
        } else {
            val screenW = if (width > 0) width else resources.displayMetrics.widthPixels
            screenW - Zui.dp(context, 28)
        }
        val span = (list.layoutManager as? GridLayoutManager)?.spanCount?.coerceAtLeast(1)
            ?: spanForWidthDp(resources.configuration.screenWidthDp)
        val gapTotal = Zui.dp(context, 6) * span
        return ((listW - gapTotal) / span).coerceAtLeast(1)
    }

    private fun limitMessage(): String =
        "You can keep up to ${PhotoLibrary.maxPhotosFor(Build.VERSION.SDK_INT)} photos here"

    private fun spanForWidthDp(widthDp: Int): Int =
        (widthDp / 110f).roundToInt().coerceAtLeast(2)

    private fun photoCountText(n: Int): String =
        if (n == 1) "1 photo" else "$n photos"

    private fun tileContentDescription(
        baseDesc: String,
        unavailable: Boolean,
        sessionOnly: Boolean,
        selected: Boolean,
    ): String = buildString {
        append(baseDesc)
        if (unavailable) {
            append(", unavailable")
        } else if (sessionOnly) {
            append(", may not be kept after restart")
        }
        if (selected) {
            append(", selected")
        }
    }

    private class SquareFrameLayout(ctx: Context) : FrameLayout(ctx) {
        override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
            super.onMeasure(widthMeasureSpec, widthMeasureSpec)
        }
    }

    private inner class PhotoGridAdapter : ListAdapter<PhotoTileItem, PhotoVH>(PhotoDiff) {

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): PhotoVH {
            val ctx = parent.context
            val placeholder = Zui.icon(ctx, R.drawable.ic_zinc_photos, 24, R.color.zinc_text_tertiary).apply {
                layoutParams = LayoutParams(Zui.dp(ctx, 24), Zui.dp(ctx, 24), Gravity.CENTER)
            }
            val image = ImageView(ctx).apply {
                scaleType = ImageView.ScaleType.CENTER_CROP
                visibility = GONE
                importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
            }
            val unavailableBox = Zui.vbox(ctx).apply {
                gravity = Gravity.CENTER
                setBackgroundColor(ctx.getColor(R.color.zinc_surface_raised))
                setPadding(Zui.dp(ctx, 6), Zui.dp(ctx, 6), Zui.dp(ctx, 6), Zui.dp(ctx, 6))
                visibility = GONE
                importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
                addView(
                    Zui.icon(ctx, R.drawable.ic_zinc_alert, 18, R.color.zinc_status_warning).apply {
                        layoutParams = LinearLayout.LayoutParams(Zui.dp(ctx, 18), Zui.dp(ctx, 18))
                    },
                )
                addView(
                    Zui.text(ctx, ZType.MICRO, R.color.zinc_text_secondary, "Unavailable", lines = 1).apply {
                        gravity = Gravity.CENTER
                        setPadding(0, Zui.dp(ctx, 4), 0, 0)
                    },
                )
            }
            val selectionScrim = View(ctx).apply {
                setBackgroundColor(ctx.getColor(R.color.zinc_scrim))
                alpha = 0.45f
                visibility = GONE
                importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
            }
            val selectionBorder = View(ctx).apply {
                background = Zui.rounded(ctx, 0, Zui.R_MD, ctx.getColor(R.color.zinc_accent), 2f)
                visibility = GONE
                importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
            }
            val sessionBadge = Zui.text(ctx, ZType.MICRO, R.color.zinc_brand_ink, "!", lines = 1).apply {
                gravity = Gravity.CENTER
                background = Zui.rounded(ctx, ctx.getColor(R.color.zinc_status_warning), 10f)
                layoutParams = LayoutParams(Zui.dp(ctx, 20), Zui.dp(ctx, 20), Gravity.TOP or Gravity.START).apply {
                    val m = Zui.dp(ctx, 6)
                    setMargins(m, m, m, m)
                }
                visibility = GONE
                importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
            }
            val checkIcon = Zui.icon(ctx, R.drawable.ic_zinc_check, 14, R.color.zinc_text_on_accent).apply {
                layoutParams = LayoutParams(Zui.dp(ctx, 14), Zui.dp(ctx, 14), Gravity.CENTER)
                visibility = GONE
            }
            val checkBadge = FrameLayout(ctx).apply {
                layoutParams = LayoutParams(Zui.dp(ctx, 24), Zui.dp(ctx, 24), Gravity.TOP or Gravity.END).apply {
                    val m = Zui.dp(ctx, 6)
                    setMargins(m, m, m, m)
                }
                visibility = GONE
                importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
                addView(checkIcon)
            }

            val root = SquareFrameLayout(ctx).apply {
                background = Zui.surface(ctx, R.color.zinc_surface_tile, Zui.R_MD, R.color.zinc_line_field)
                clipToOutline = true
                Zui.pressable(this, Zui.R_MD)
                val gap = Zui.dp(ctx, 3)
                layoutParams = RecyclerView.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                ).apply {
                    setMargins(gap, gap, gap, gap)
                }
                addView(placeholder)
                addView(image, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
                addView(unavailableBox, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
                addView(selectionScrim, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
                addView(selectionBorder, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
                addView(sessionBadge)
                addView(checkBadge)
            }
            return PhotoVH(
                root = root,
                placeholder = placeholder,
                image = image,
                unavailableBox = unavailableBox,
                selectionScrim = selectionScrim,
                selectionBorder = selectionBorder,
                sessionBadge = sessionBadge,
                checkBadge = checkBadge,
                checkIcon = checkIcon,
            )
        }

        override fun onBindViewHolder(holder: PhotoVH, position: Int) {
            bindTile(holder, getItem(position))
        }

        override fun onBindViewHolder(holder: PhotoVH, position: Int, payloads: MutableList<Any>) {
            if (payloads.isEmpty()) {
                onBindViewHolder(holder, position)
            } else {
                bindTile(holder, getItem(position))
            }
        }

        private fun bindTile(holder: PhotoVH, tile: PhotoTileItem) {
            val item = tile.item
            val displayName = Zui.readableName(item.title)
            val baseDesc = "Photo ${tile.position + 1} of ${tile.totalCount}, $displayName"
            holder.root.contentDescription = tileContentDescription(
                baseDesc = baseDesc,
                unavailable = tile.unavailable,
                sessionOnly = tile.sessionOnly,
                selected = tile.selected,
            )
            holder.root.isSelected = tile.selected

            holder.root.setOnClickListener {
                if (selectionMode) {
                    toggleSelection(item.entryId)
                } else {
                    PhotoSheet(
                        context = context,
                        title = "Photo ${tile.position + 1} of ${tile.totalCount}",
                        subtitle = displayName.ifBlank { null },
                        tv = tvName,
                        onCast = { onCastPhoto?.invoke(item.entryId) },
                        onView = { onOpenViewer?.invoke(item.entryId, false) },
                    ).show()
                }
            }
            holder.root.setOnLongClickListener {
                if (selectionMode) {
                    toggleSelection(item.entryId)
                } else {
                    enterSelectionMode(item.entryId, holder.root)
                }
                true
            }
            ViewCompat.replaceAccessibilityAction(
                holder.root,
                AccessibilityActionCompat.ACTION_CLICK,
                if (selectionMode) "Toggle selection" else "Choose how to show",
                null,
            )
            ViewCompat.replaceAccessibilityAction(
                holder.root,
                AccessibilityActionCompat.ACTION_LONG_CLICK,
                if (selectionMode) "Toggle selection" else "Select",
                null,
            )

            applySelectionVisual(holder, tile.selectionMode, tile.selected)
            applyAvailabilityVisual(holder, tile.unavailable, tile.sessionOnly)

            if (holder.boundUri != item.uri || (!holder.hasBitmap && !tile.unavailable && holder.loadJob?.isActive != true)) {
                holder.cancelLoad()
                holder.boundUri = item.uri
                holder.boundEntryId = item.entryId
                holder.hasBitmap = false
                holder.image.setImageDrawable(null)
                holder.image.visibility = GONE
                holder.placeholder.visibility = if (tile.unavailable) GONE else VISIBLE

                val owner = findViewTreeLifecycleOwner()
                if (owner != null) {
                    val expectedUri = item.uri
                    val expectedId = item.entryId
                    val cellPx = holder.root.width.takeIf { it > 0 } ?: cellSizePx()
                    holder.loadJob = owner.lifecycleScope.launch {
                        val bmp = try {
                            photoLoader.load(expectedUri, cellPx, cellPx, thumbnail = true)
                        } catch (ce: CancellationException) {
                            throw ce
                        } catch (_: Throwable) {
                            null
                        }
                        if (holder.boundUri != expectedUri || holder.boundEntryId != expectedId) {
                            return@launch
                        }
                        val isSessionOnly = expectedUri in sessionOnlyUris
                        if (bmp != null) {
                            holder.hasBitmap = true
                            holder.image.setImageBitmap(bmp)
                            val changedAvail = unavailableIds.remove(expectedId)
                            applyAvailabilityVisual(holder, unavailable = false, sessionOnly = isSessionOnly)
                            if (changedAvail) {
                                updateUnavailableActionVisibility()
                                holder.root.contentDescription = tileContentDescription(
                                    baseDesc = baseDesc,
                                    unavailable = false,
                                    sessionOnly = isSessionOnly,
                                    selected = selectionMode && expectedId in selectedIds,
                                )
                            }
                        } else {
                            holder.hasBitmap = false
                            val addedAvail = unavailableIds.add(expectedId)
                            applyAvailabilityVisual(holder, unavailable = true, sessionOnly = isSessionOnly)
                            if (addedAvail) {
                                updateUnavailableActionVisibility()
                                holder.root.contentDescription = tileContentDescription(
                                    baseDesc = baseDesc,
                                    unavailable = true,
                                    sessionOnly = isSessionOnly,
                                    selected = selectionMode && expectedId in selectedIds,
                                )
                            }
                        }
                    }
                }
            }
        }

        private fun applySelectionVisual(holder: PhotoVH, inSelectionMode: Boolean, selected: Boolean) {
            if (!inSelectionMode) {
                holder.checkBadge.visibility = GONE
                holder.selectionScrim.visibility = GONE
                holder.selectionBorder.visibility = GONE
                return
            }
            holder.checkBadge.visibility = VISIBLE
            if (selected) {
                holder.selectionScrim.visibility = VISIBLE
                holder.selectionBorder.visibility = VISIBLE
                holder.checkBadge.background = Zui.rounded(context, context.getColor(R.color.zinc_accent), 12f)
                holder.checkIcon.visibility = VISIBLE
            } else {
                holder.selectionScrim.visibility = GONE
                holder.selectionBorder.visibility = GONE
                holder.checkBadge.background = Zui.rounded(
                    context,
                    context.getColor(R.color.zinc_glass_clear),
                    12f,
                    context.getColor(R.color.zinc_line_control),
                    1.5f,
                )
                holder.checkIcon.visibility = GONE
            }
        }

        private fun applyAvailabilityVisual(holder: PhotoVH, unavailable: Boolean, sessionOnly: Boolean) {
            if (unavailable) {
                holder.unavailableBox.visibility = VISIBLE
                holder.image.visibility = GONE
                holder.placeholder.visibility = GONE
                holder.sessionBadge.visibility = GONE
            } else {
                holder.unavailableBox.visibility = GONE
                holder.sessionBadge.visibility = if (sessionOnly) VISIBLE else GONE
                if (holder.hasBitmap) {
                    holder.image.visibility = VISIBLE
                    holder.placeholder.visibility = GONE
                } else {
                    holder.image.visibility = GONE
                    holder.placeholder.visibility = VISIBLE
                }
            }
        }

        override fun onViewRecycled(holder: PhotoVH) {
            holder.cancelLoad()
            holder.boundUri = null
            holder.boundEntryId = 0L
            holder.hasBitmap = false
            holder.image.setImageDrawable(null)
            holder.image.visibility = GONE
            holder.sessionBadge.visibility = GONE
            super.onViewRecycled(holder)
        }
    }

    private class PhotoVH(
        val root: FrameLayout,
        val placeholder: ImageView,
        val image: ImageView,
        val unavailableBox: LinearLayout,
        val selectionScrim: View,
        val selectionBorder: View,
        val sessionBadge: TextView,
        val checkBadge: FrameLayout,
        val checkIcon: ImageView,
    ) : RecyclerView.ViewHolder(root) {
        var boundUri: String? = null
        var boundEntryId: Long = 0L
        var hasBitmap: Boolean = false
        var loadJob: Job? = null

        fun cancelLoad() {
            loadJob?.cancel()
            loadJob = null
        }
    }

    private data class PhotoTileItem(
        val item: QueueItem,
        val position: Int,
        val totalCount: Int,
        val selected: Boolean,
        val selectionMode: Boolean,
        val unavailable: Boolean,
        val sessionOnly: Boolean,
    )

    private object PhotoDiff : DiffUtil.ItemCallback<PhotoTileItem>() {
        override fun areItemsTheSame(oldItem: PhotoTileItem, newItem: PhotoTileItem): Boolean =
            oldItem.item.entryId == newItem.item.entryId

        override fun areContentsTheSame(oldItem: PhotoTileItem, newItem: PhotoTileItem): Boolean =
            oldItem == newItem

        override fun getChangePayload(oldItem: PhotoTileItem, newItem: PhotoTileItem): Any? =
            if (oldItem.item.uri == newItem.item.uri) PAYLOAD_META_CHANGE else null
    }

    private companion object {
        const val PAYLOAD_META_CHANGE = "meta"
        const val STATE_SELECTION_MODE = "zinc.photos.selection_mode"
        const val STATE_SELECTED_IDS = "zinc.photos.selected_ids"
        val sessionOnlyUris = HashSet<String>()
        var grantsReconciled = false
    }
}
