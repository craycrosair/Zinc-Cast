package com.zinccast.app.ui.components

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.RectF
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.view.GestureDetector
import android.view.Gravity
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.view.View
import android.view.ViewGroup
import android.view.accessibility.AccessibilityManager
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import androidx.appcompat.widget.AppCompatImageView
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.findViewTreeLifecycleOwner
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.PagerSnapHelper
import androidx.recyclerview.widget.RecyclerView
import com.zinccast.app.R
import com.zinccast.app.ZincApplication
import com.zinccast.app.core.PhotoLibrary
import com.zinccast.app.core.PhotoLoader
import com.zinccast.app.core.PhotoMedia
import com.zinccast.app.core.PhotoMeta
import com.zinccast.app.core.ZincMotion
import com.zinccast.app.core.queue.QueueItem
import com.zinccast.app.core.queue.QueueKind
import com.zinccast.app.core.queue.QueueLoad
import com.zinccast.app.core.queue.QueueStore
import com.zinccast.app.core.queue.RepeatMode
import com.zinccast.app.media.PhotoSlideshow
import com.zinccast.app.media.SlideState
import com.zinccast.app.media.SlideTarget
import com.zinccast.app.ui.kit.GlassMaterial
import com.zinccast.app.ui.kit.ZType
import com.zinccast.app.ui.kit.ZincGlass
import com.zinccast.app.ui.kit.Zui
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.text.DateFormat
import java.util.Date
import java.util.Locale

/**
 * Full-screen photo viewer and slideshow overlay hosted by MainActivity.
 * Pages horizontally through the PHOTOS [QueueStore], decodes screen-sized EXIF-correct bitmaps
 * for the current page and ±1 neighbours, and controls phone/TV slideshows via [PhotoSlideshow].
 */
class PhotoViewerView(context: Context) : FrameLayout(context) {

    var onClosed: (() -> Unit)? = null
    var onCast: ((QueueItem) -> Unit)? = null
    var onCastSlideshow: ((startEntryId: Long) -> Unit)? = null

    val isShowing: Boolean
        get() = showing

    private val store: QueueStore?
        get() = (context.applicationContext as? ZincApplication)?.queues?.store(QueueKind.PHOTOS)

    private val photoLoader = PhotoLoader(context, LOADER_MAX_BYTES)
    private val pagerLayoutManager = ZoomAwareLayoutManager(context)
    private val pager = RecyclerView(context)
    private val snapHelper = PagerSnapHelper()
    private val adapter = PhotoPagerAdapter()

    private val crossfadeOverlay = ImageView(context).apply {
        scaleType = ImageView.ScaleType.FIT_CENTER
        setBackgroundColor(Color.BLACK)
        visibility = GONE
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
    }

    private val topBar = LinearLayout(context)
    private val closeButton: ImageView
    private val counterView: TextView
    private val infoButton: ImageView

    private val bottomContainer = FrameLayout(context)
    private val bottomBar = Zui.vbox(context)
    private val statusNoticeRow = Zui.hbox(context)
    private val statusNoticeText = Zui.text(context, ZType.META, R.color.zinc_accent_text, "", lines = 2)
    private val statusNoticeAction: TextView
    private val prevButton: ImageView
    private val nextButton: ImageView
    private val castRow = Zui.hbox(context)
    private val castPhotoButton: TextView
    private val castSlideshowButton: TextView

    private val infoPanelScrim = FrameLayout(context)
    private val infoPanel = Zui.vbox(context)
    private val infoRows = Zui.vbox(context)
    private val infoLoading = Zui.hbox(context)

    private var viewScope: CoroutineScope? = null
    private var autoHideJob: Job? = null
    private var metaJob: Job? = null
    private val pageJobs = HashMap<Long, Job>()
    private val unavailableIds = HashSet<Long>()
    private val metaCache = android.util.LruCache<String, PhotoMeta>(META_CACHE_MAX)

    private var showing = false
    private var chromeVisible = true
    private var infoOpen = false
    private var currentZoomed = false
    private var tvName: String? = null
    private var items: List<QueueItem> = emptyList()
    private var currentPosition = -1
    private var pendingEntryId: Long? = null
    private var pendingSlideshow = false
    private var lastAnnouncedEntryId = 0L
    private var lastSlideState: SlideState = PhotoSlideshow.state.value

    private var insetTop = 0
    private var insetBottom = 0
    private var insetStart = 0
    private var insetEnd = 0

    private var pausedByLifecycleStop = false
    private var ownerLifecycle: Lifecycle? = null
    private val ownerObserver = LifecycleEventObserver { _, event ->
        when (event) {
            Lifecycle.Event.ON_STOP -> pausePhoneSlideshowForStop()
            Lifecycle.Event.ON_START -> resumePhoneSlideshowIfAutoPaused()
            Lifecycle.Event.ON_DESTROY -> hideInternal(notify = false)
            else -> Unit
        }
    }

    init {
        (context.applicationContext as? ZincApplication)?.let { PhotoSlideshow.init(it) }

        setBackgroundColor(Color.BLACK)
        visibility = GONE
        isClickable = true
        isFocusable = true

        pager.layoutManager = pagerLayoutManager
        pager.adapter = adapter
        pager.setItemViewCacheSize(2)
        pager.clipToPadding = false
        snapHelper.attachToRecyclerView(pager)
        pager.addOnScrollListener(object : RecyclerView.OnScrollListener() {
            override fun onScrollStateChanged(rv: RecyclerView, newState: Int) {
                if (newState == RecyclerView.SCROLL_STATE_IDLE) {
                    onPagerSettled()
                } else if (newState == RecyclerView.SCROLL_STATE_DRAGGING) {
                    crossfadeOverlay.animate().cancel()
                    crossfadeOverlay.visibility = GONE
                    crossfadeOverlay.setImageDrawable(null)
                    if (chromeVisible) scheduleAutoHide()
                }
            }
        })

        addView(pager, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        addView(crossfadeOverlay, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))

        // Top chrome bar
        closeButton = Zui.glassIconButton(
            context,
            R.drawable.ic_zinc_x,
            "Close photo viewer",
            GlassMaterial.CLEAR,
            R.color.zinc_on_media,
        ) {
            hide()
        }
        counterView = Zui.text(context, ZType.NUMERIC, R.color.zinc_on_media, "").apply {
            background = ZincGlass.background(context, GlassMaterial.CLEAR, 16f, translucent = true)
            setPadding(Zui.dp(context, 12), Zui.dp(context, 6), Zui.dp(context, 12), Zui.dp(context, 6))
        }
        infoButton = Zui.glassIconButton(
            context,
            R.drawable.ic_zinc_info,
            "Photo details",
            GlassMaterial.CLEAR,
            R.color.zinc_on_media,
        ) {
            toggleInfoPanel()
        }

        topBar.apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = GradientDrawable(
                GradientDrawable.Orientation.TOP_BOTTOM,
                intArrayOf(0xB808080C.toInt(), 0x0008080C),
            )
            addView(closeButton)
            addView(Zui.flex(context))
            addView(counterView)
            addView(Zui.flex(context))
            addView(infoButton)
        }
        addView(topBar, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT, Gravity.TOP))

        // Bottom chrome card
        statusNoticeAction = Zui.ghostButton(context, "Stop") {
            val st = PhotoSlideshow.state.value
            if (st.error != null) {
                PhotoSlideshow.clearError()
            } else {
                PhotoSlideshow.stop()
            }
            scheduleAutoHide()
        }.apply {
            minHeight = Zui.dp(context, 48)
        }
        statusNoticeRow.apply {
            visibility = GONE
            accessibilityLiveRegion = ACCESSIBILITY_LIVE_REGION_POLITE
            background = Zui.surface(context, R.color.zinc_surface_raised, Zui.R_MD, R.color.zinc_line_field)
            setPadding(Zui.dp(context, Zui.S3), Zui.dp(context, 4), Zui.dp(context, 4), Zui.dp(context, 4))
            addView(statusNoticeText, Zui.lp(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            addView(statusNoticeAction)
        }

        prevButton = Zui.iconButton(
            context,
            R.drawable.ic_zinc_chevright,
            "Previous photo",
            R.color.zinc_on_media,
        ) {
            navigatePrevious()
        }.apply {
            rotation = 180f
        }

        nextButton = Zui.iconButton(
            context,
            R.drawable.ic_zinc_chevright,
            "Next photo",
            R.color.zinc_on_media,
        ) {
            navigateNext()
        }

        // Paging only: a slideshow runs on the TV (Photos → Cast); the phone gallery covers phone slideshows.
        val transportRow = Zui.hbox(context).apply {
            addView(prevButton)
            addView(Zui.flex(context))
            addView(nextButton)
        }

        castPhotoButton = Zui.secondaryButton(context, "Cast", R.drawable.ic_zinc_cast) {
            val item = currentItem() ?: return@secondaryButton
            scheduleAutoHide()
            onCast?.invoke(item)
        }
        castSlideshowButton = Zui.secondaryButton(context, "Cast slideshow", R.drawable.ic_zinc_tv) {
            val item = currentItem() ?: return@secondaryButton
            scheduleAutoHide()
            val callback = onCastSlideshow
            if (callback != null) {
                callback.invoke(item.entryId)
            }
        }
        castRow.apply {
            visibility = GONE
            addView(castPhotoButton, Zui.lp(0, Zui.dp(context, 48), 1f))
            addView(
                castSlideshowButton,
                Zui.lp(0, Zui.dp(context, 48), 1f).apply { marginStart = Zui.dp(context, Zui.S2) },
            )
        }

        bottomBar.apply {
            background = ZincGlass.background(context, GlassMaterial.CHROME, Zui.R_2XL)
            setPadding(Zui.dp(context, Zui.S4), Zui.dp(context, Zui.S3), Zui.dp(context, Zui.S4), Zui.dp(context, Zui.S3))
            addView(statusNoticeRow, Zui.lp().apply { bottomMargin = Zui.dp(context, Zui.S2) })
            addView(transportRow, Zui.lp())
            addView(castRow, Zui.lp().apply { topMargin = Zui.dp(context, Zui.S2) })
        }

        bottomContainer.addView(
            bottomBar,
            LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT, Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL),
        )
        addView(bottomContainer, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT, Gravity.BOTTOM))

        // Inline metadata details overlay
        val infoHeader = Zui.hbox(context).apply {
            addView(
                Zui.text(context, ZType.TITLE_S, R.color.zinc_text_primary, "Photo details").apply {
                    layoutParams = Zui.lp(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                    ViewCompat.setAccessibilityHeading(this, true)
                },
            )
            addView(
                Zui.iconButton(context, R.drawable.ic_zinc_x, "Close photo details") {
                    closeInfoPanel()
                },
            )
        }
        infoLoading.apply {
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, Zui.dp(context, Zui.S2), 0, Zui.dp(context, Zui.S2))
            visibility = GONE
            addView(Zui.spinner(context, 18))
            addView(
                Zui.text(context, ZType.META, R.color.zinc_text_secondary, "Reading photo details…").apply {
                    setPadding(Zui.dp(context, Zui.S2), 0, 0, 0)
                },
            )
        }
        infoPanel.apply {
            background = ZincGlass.background(context, GlassMaterial.SHEET, Zui.R_2XL)
            setPadding(Zui.dp(context, Zui.S5), Zui.dp(context, Zui.S3), Zui.dp(context, Zui.S4), Zui.dp(context, Zui.S5))
            isClickable = true
            isFocusable = true
            addView(infoHeader, Zui.lp())
            addView(infoLoading, Zui.lp())
            addView(infoRows, Zui.lp().apply { topMargin = Zui.dp(context, Zui.S2) })
        }
        infoPanelScrim.apply {
            setBackgroundColor(context.getColor(R.color.zinc_scrim))
            visibility = GONE
            isClickable = true
            setOnClickListener { closeInfoPanel() }
            addView(
                infoPanel,
                LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT, Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL),
            )
        }
        addView(infoPanelScrim, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))

        ViewCompat.setOnApplyWindowInsetsListener(this) { _, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout())
            insetTop = bars.top
            insetBottom = bars.bottom
            insetStart = bars.left
            insetEnd = bars.right
            applyChromeInsets()
            insets
        }
    }

    fun show(startEntryId: Long, slideshow: Boolean = false) {
        (context.applicationContext as? ZincApplication)?.let { PhotoSlideshow.init(it) }
        pendingEntryId = startEntryId
        pendingSlideshow = slideshow
        lastAnnouncedEntryId = 0L
        unavailableIds.clear()
        currentZoomed = false
        pagerLayoutManager.zoomLocked = false

        val wasShowing = showing
        showing = true
        pausedByLifecycleStop = false
        visibility = VISIBLE
        infoOpen = false
        infoPanelScrim.visibility = GONE
        setChromeVisible(visible = true, animate = false)

        if (!wasShowing) {
            startObserving()
        } else {
            val load = store?.state?.value
            if (load is QueueLoad.Ready) {
                bindQueue(load.queue)
            }
        }

        if (slideshow) {
            PhotoSlideshow.startPhone(startEntryId)
        } else if (PhotoSlideshow.state.value.target == SlideTarget.PHONE) {
            PhotoSlideshow.stop()
        }

        updateKeepScreenOn()
        scheduleAutoHide()
        ViewCompat.requestApplyInsets(this)
        requestFocus()
    }

    fun hide() {
        hideInternal(notify = true)
    }

    fun handleBack(): Boolean {
        if (!showing) return false
        hide()
        return true
    }

    fun setTvAvailable(name: String?) {
        val clean = name?.trim()?.takeIf { it.isNotEmpty() }
        if (tvName == clean) return
        tvName = clean
        updateCastButtons()
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        registerLifecycleObserver()
        if (showing) {
            startObserving()
        }
    }

    override fun onDetachedFromWindow() {
        pausedByLifecycleStop = false
        pausePhoneSlideshowIfRunning()
        stopObservingAndCancelJobs()
        unregisterLifecycleObserver()
        super.onDetachedFromWindow()
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        applyChromeInsets()
        if (showing && (w != oldw || h != oldh)) {
            refreshWindowLoading()
        }
    }

    private fun hideInternal(notify: Boolean) {
        if (!showing && visibility != VISIBLE) return
        showing = false
        pausedByLifecycleStop = false
        pendingEntryId = null
        pendingSlideshow = false
        infoOpen = false
        infoPanelScrim.visibility = GONE
        crossfadeOverlay.animate().cancel()
        crossfadeOverlay.visibility = GONE
        crossfadeOverlay.setImageDrawable(null)
        autoHideJob?.cancel()
        autoHideJob = null
        metaJob?.cancel()
        metaJob = null
        if (PhotoSlideshow.state.value.target == SlideTarget.PHONE) {
            PhotoSlideshow.stop()
        }
        keepScreenOn = false
        stopObservingAndCancelJobs()
        adapter.submitList(emptyList())
        items = emptyList()
        currentPosition = -1
        visibility = GONE
        if (notify) {
            onClosed?.invoke()
        }
    }

    private fun startObserving() {
        if (viewScope != null) return
        registerLifecycleObserver()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        viewScope = scope

        val s = store
        if (s != null) {
            scope.launch {
                s.state.collect { load ->
                    onQueueLoad(load)
                }
            }
        }
        scope.launch {
            PhotoSlideshow.state.collect { st ->
                onSlideState(st)
            }
        }
    }

    private fun stopObservingAndCancelJobs() {
        autoHideJob?.cancel()
        autoHideJob = null
        metaJob?.cancel()
        metaJob = null
        cancelAllPageJobs()
        viewScope?.cancel()
        viewScope = null
        photoLoader.clear()
        metaCache.evictAll()
    }

    private fun registerLifecycleObserver() {
        val owner = findViewTreeLifecycleOwner() ?: return
        val lifecycle = owner.lifecycle
        if (ownerLifecycle === lifecycle) return
        ownerLifecycle?.removeObserver(ownerObserver)
        ownerLifecycle = lifecycle
        if (lifecycle.currentState != Lifecycle.State.DESTROYED) {
            lifecycle.addObserver(ownerObserver)
        }
    }

    private fun unregisterLifecycleObserver() {
        ownerLifecycle?.removeObserver(ownerObserver)
        ownerLifecycle = null
    }

    private fun onQueueLoad(load: QueueLoad) {
        if (!showing) return
        when (load) {
            is QueueLoad.Loading -> Unit
            is QueueLoad.Failed -> hide()
            is QueueLoad.Ready -> bindQueue(load.queue)
        }
    }

    private fun bindQueue(q: com.zinccast.app.core.queue.MediaQueue) {
        if (!showing) return
        if (q.items.isEmpty()) {
            hide()
            return
        }

        val prevItems = items
        val prevPos = currentPosition
        val prevEntryId = prevItems.getOrNull(prevPos)?.entryId
        items = q.items

        val validIds = items.mapTo(HashSet(items.size)) { it.entryId }
        unavailableIds.retainAll(validIds)

        val targetId = pendingEntryId
            ?: PhotoSlideshow.state.value.takeIf { it.target != SlideTarget.NONE }?.entryId
            ?: prevEntryId

        val resolvedPos = when {
            targetId != null -> {
                val found = items.indexOfFirst { it.entryId == targetId }
                if (found >= 0) found else prevPos.coerceIn(0, items.lastIndex)
            }
            else -> prevPos.coerceIn(0, items.lastIndex)
        }

        val initialOpen = pendingEntryId != null
        pendingEntryId = null
        val slideshowAutoStart = pendingSlideshow
        pendingSlideshow = false

        adapter.submitList(items) {
            if (!showing || items.isEmpty()) return@submitList
            val clamped = resolvedPos.coerceIn(0, items.lastIndex)
            if (initialOpen || clamped != currentPosition || prevEntryId != items[clamped].entryId) {
                pager.scrollToPosition(clamped)
                setCurrentPosition(clamped, announce = true, crossfadeFromBitmap = null)
            } else {
                updateChromeControls()
                refreshWindowLoading()
            }
            if (slideshowAutoStart && PhotoSlideshow.state.value.target != SlideTarget.PHONE) {
                PhotoSlideshow.startPhone(items[clamped].entryId)
            }
        }
    }

    private fun onSlideState(st: SlideState) {
        val prev = lastSlideState
        lastSlideState = st
        if (st.target != SlideTarget.PHONE || st.running) {
            pausedByLifecycleStop = false
        }
        updateKeepScreenOn()
        updateChromeControls()

        if (!showing || items.isEmpty()) return

        if (st.target == SlideTarget.PHONE && st.entryId > 0L) {
            val targetIdx = items.indexOfFirst { it.entryId == st.entryId }
            if (targetIdx >= 0) {
                if (targetIdx != currentPosition) {
                    val outgoingBitmap = if (st.running) captureCurrentBitmap() else null
                    resetAllVisibleZoom()
                    pager.scrollToPosition(targetIdx)
                    setCurrentPosition(targetIdx, announce = true, crossfadeFromBitmap = outgoingBitmap)
                } else if (st.running && !prev.running && st.entryId in unavailableIds) {
                    PhotoSlideshow.reportUnavailable(st.entryId)
                }
            }
        }
    }

    private fun onPagerSettled() {
        val snapView = snapHelper.findSnapView(pagerLayoutManager) ?: return
        val pos = pagerLayoutManager.getPosition(snapView)
        if (pos == RecyclerView.NO_POSITION || pos !in items.indices) return
        if (pos != currentPosition) {
            resetAllVisibleZoom()
            setCurrentPosition(pos, announce = true, crossfadeFromBitmap = null)
            if (PhotoSlideshow.state.value.target == SlideTarget.PHONE) {
                PhotoSlideshow.syncToEntry(items[pos].entryId)
            }
        }
    }

    private fun setCurrentPosition(pos: Int, announce: Boolean, crossfadeFromBitmap: Bitmap?) {
        if (pos !in items.indices) return
        currentPosition = pos
        currentZoomed = false
        pagerLayoutManager.zoomLocked = false

        val item = items[pos]
        updateChromeControls()
        if (infoOpen) {
            loadMetadataFor(item)
        }

        if (crossfadeFromBitmap != null && !ZincMotion.reduced(context)) {
            runCrossfade(crossfadeFromBitmap)
        } else {
            crossfadeOverlay.animate().cancel()
            crossfadeOverlay.visibility = GONE
            crossfadeOverlay.setImageDrawable(null)
        }

        refreshWindowLoading()

        if (announce && item.entryId != lastAnnouncedEntryId) {
            lastAnnouncedEntryId = item.entryId
            announceForAccessibility("Photo ${pos + 1} of ${items.size}")
        }
    }

    private fun runCrossfade(outgoing: Bitmap) {
        crossfadeOverlay.animate().cancel()
        crossfadeOverlay.setImageBitmap(outgoing)
        crossfadeOverlay.alpha = 1f
        crossfadeOverlay.visibility = VISIBLE
        crossfadeOverlay.animate()
            .alpha(0f)
            .setDuration(CROSSFADE_MS)
            .setListener(object : AnimatorListenerAdapter() {
                override fun onAnimationEnd(animation: Animator) {
                    crossfadeOverlay.visibility = GONE
                    crossfadeOverlay.setImageDrawable(null)
                }

                override fun onAnimationCancel(animation: Animator) {
                    crossfadeOverlay.visibility = GONE
                    crossfadeOverlay.setImageDrawable(null)
                }
            })
            .start()
    }

    private fun captureCurrentBitmap(): Bitmap? {
        val entryId = items.getOrNull(currentPosition)?.entryId ?: return null
        val vh = findBoundHolder(entryId) ?: return null
        if (!vh.hasBitmap) return null
        return (vh.image.drawable as? BitmapDrawable)?.bitmap?.takeIf { !it.isRecycled }
    }

    private fun resetAllVisibleZoom() {
        for (i in 0 until pager.childCount) {
            val child = pager.getChildAt(i) ?: continue
            val vh = pager.getChildViewHolder(child) as? PhotoPageVH ?: continue
            vh.image.resetZoom(animate = false)
        }
        currentZoomed = false
        pagerLayoutManager.zoomLocked = false
    }

    private fun refreshWindowLoading() {
        val scope = viewScope ?: return
        if (items.isEmpty() || currentPosition !in items.indices) {
            cancelAllPageJobs()
            return
        }
        val minKeep = (currentPosition - 1).coerceAtLeast(0)
        val maxKeep = (currentPosition + 1).coerceAtMost(items.lastIndex)
        val keepIds = HashSet<Long>(3)
        for (i in minKeep..maxKeep) {
            keepIds.add(items[i].entryId)
        }

        // Cancel decode jobs outside [current - 1 .. current + 1].
        val iter = pageJobs.entries.iterator()
        while (iter.hasNext()) {
            val (entryId, job) = iter.next()
            if (entryId !in keepIds) {
                job.cancel()
                iter.remove()
            }
        }

        // Clear off-window bitmaps held by detached/recycled-adjacent view holders.
        for (i in 0 until pager.childCount) {
            val child = pager.getChildAt(i) ?: continue
            val vh = pager.getChildViewHolder(child) as? PhotoPageVH ?: continue
            if (vh.boundEntryId != 0L && vh.boundEntryId !in keepIds) {
                vh.clearImage()
            }
        }

        // Load current first, then ±1 neighbours.
        val order = buildList {
            add(currentPosition)
            if (currentPosition + 1 <= maxKeep) add(currentPosition + 1)
            if (currentPosition - 1 >= minKeep) add(currentPosition - 1)
        }
        for (idx in order) {
            loadPageItem(items[idx])
        }
    }

    private fun loadPageItem(item: QueueItem) {
        val scope = viewScope ?: return
        val attachedVh = findBoundHolder(item.entryId)
        if (attachedVh != null && attachedVh.boundUri == item.uri &&
            (attachedVh.hasBitmap || item.entryId in unavailableIds)
        ) {
            return
        }
        if (pageJobs[item.entryId]?.isActive == true) return
        val (reqW, reqH) = targetDecodeBoxPx()
        val entryId = item.entryId
        val uri = item.uri
        pageJobs[entryId] = scope.launch {
            val bmp = try {
                photoLoader.load(uri, reqW, reqH, thumbnail = false)
            } catch (ce: CancellationException) {
                throw ce
            } catch (_: Throwable) {
                null
            }
            pageJobs.remove(entryId)
            val vh = findBoundHolder(entryId)
            if (bmp != null) {
                unavailableIds.remove(entryId)
                PhotoSlideshow.reportAvailable(entryId)
                if (vh != null && vh.boundUri == uri) {
                    vh.showBitmap(bmp)
                }
            } else {
                unavailableIds.add(entryId)
                if (vh != null && vh.boundUri == uri) {
                    vh.showUnavailable(photoLoader.wasTooLarge(uri))
                }
                PhotoSlideshow.reportUnavailable(entryId)
            }
        }
    }

    private fun findBoundHolder(entryId: Long): PhotoPageVH? {
        for (i in 0 until pager.childCount) {
            val child = pager.getChildAt(i) ?: continue
            val vh = pager.getChildViewHolder(child) as? PhotoPageVH ?: continue
            if (vh.boundEntryId == entryId) return vh
        }
        return null
    }

    private fun cancelAllPageJobs() {
        for (job in pageJobs.values) {
            job.cancel()
        }
        pageJobs.clear()
    }

    private fun targetDecodeBoxPx(): Pair<Int, Int> {
        val dm = resources.displayMetrics
        val vw = (if (width > 0) width else dm.widthPixels).coerceAtLeast(1)
        val vh = (if (height > 0) height else dm.heightPixels).coerceAtLeast(1)
        return vw to vh
    }

    private fun currentItem(): QueueItem? = items.getOrNull(currentPosition)

    private fun currentLoopEnabled(): Boolean {
        val st = PhotoSlideshow.state.value
        val storeLoop = store?.queue?.repeat == RepeatMode.ALL
        return storeLoop || st.loop
    }

    private fun navigatePrevious() {
        if (items.isEmpty()) return
        val st = PhotoSlideshow.state.value
        if (st.target != SlideTarget.NONE) {
            PhotoSlideshow.previous()
        } else {
            val prevIdx = PhotoLibrary.prevIndex(currentPosition, items.size, currentLoopEnabled()) ?: return
            resetAllVisibleZoom()
            pager.scrollToPosition(prevIdx)
            setCurrentPosition(prevIdx, announce = true, crossfadeFromBitmap = null)
        }
        scheduleAutoHide()
    }

    private fun navigateNext() {
        if (items.isEmpty()) return
        val st = PhotoSlideshow.state.value
        if (st.target != SlideTarget.NONE) {
            PhotoSlideshow.next()
        } else {
            val nextIdx = PhotoLibrary.nextIndex(currentPosition, items.size, currentLoopEnabled()) ?: return
            resetAllVisibleZoom()
            pager.scrollToPosition(nextIdx)
            setCurrentPosition(nextIdx, announce = true, crossfadeFromBitmap = null)
        }
        scheduleAutoHide()
    }

    private fun pausePhoneSlideshowForStop() {
        if (!showing) {
            pausedByLifecycleStop = false
            return
        }
        val st = PhotoSlideshow.state.value
        if (st.target == SlideTarget.PHONE && st.running) {
            pausedByLifecycleStop = true
            PhotoSlideshow.pause()
        } else {
            pausedByLifecycleStop = false
        }
    }

    private fun resumePhoneSlideshowIfAutoPaused() {
        if (!pausedByLifecycleStop) return
        pausedByLifecycleStop = false
        if (!showing) return
        val st = PhotoSlideshow.state.value
        if (st.target == SlideTarget.PHONE && !st.running) {
            PhotoSlideshow.resume()
        }
    }

    private fun pausePhoneSlideshowIfRunning() {
        val st = PhotoSlideshow.state.value
        if (st.target == SlideTarget.PHONE && st.running) {
            PhotoSlideshow.pause()
        }
    }

    private fun updateKeepScreenOn() {
        val st = PhotoSlideshow.state.value
        keepScreenOn = showing && st.target == SlideTarget.PHONE && st.running
    }

    private fun updateChromeControls() {
        val total = items.size
        val pos = currentPosition
        if (total > 0 && pos in 0 until total) {
            counterView.text = "${pos + 1} / $total"
            counterView.contentDescription = "Photo ${pos + 1} of $total"
        } else {
            counterView.text = ""
            counterView.contentDescription = null
        }

        val st = PhotoSlideshow.state.value
        val loop = currentLoopEnabled()
        // During a run Prev/Next walk the run's own (possibly shuffled) order, not the queue's.
        val running = st.target != SlideTarget.NONE && st.index >= 0
        val navPos = if (running) st.index else pos
        val navTotal = if (running) st.count else total
        val navLoop = if (running) st.loop else loop
        val hasPrev = navTotal >= 2 && PhotoLibrary.prevIndex(navPos, navTotal, navLoop) != null
        val hasNext = navTotal >= 2 && PhotoLibrary.nextIndex(navPos, navTotal, navLoop) != null

        prevButton.isEnabled = hasPrev
        prevButton.alpha = if (hasPrev) 1f else 0.45f
        nextButton.isEnabled = hasNext
        nextButton.alpha = if (hasNext) 1f else 0.45f

        when {
            st.error != null -> {
                statusNoticeRow.visibility = VISIBLE
                statusNoticeText.text = st.error
                statusNoticeText.setTextColor(context.getColor(R.color.zinc_status_danger))
                statusNoticeAction.text = "Dismiss"
                statusNoticeAction.contentDescription = "Dismiss error"
            }
            st.target == SlideTarget.TV -> {
                statusNoticeRow.visibility = VISIBLE
                val targetLabel = tvName ?: "TV"
                statusNoticeText.text = "Casting slideshow to $targetLabel"
                statusNoticeText.setTextColor(context.getColor(R.color.zinc_accent_text))
                statusNoticeAction.text = "Stop"
                statusNoticeAction.contentDescription = "Stop TV slideshow"
            }
            else -> {
                statusNoticeRow.visibility = GONE
            }
        }

        updateCastButtons()
    }

    private fun updateCastButtons() {
        val showTv = tvName != null && currentItem() != null
        castRow.visibility = if (showTv) VISIBLE else GONE
        val tv = tvName
        castPhotoButton.contentDescription = if (tv != null) "Cast photo to $tv" else "Cast photo"
        castSlideshowButton.contentDescription = if (tv != null) "Cast slideshow to $tv" else "Cast slideshow"
    }

    private fun toggleChrome() {
        if (infoOpen) {
            closeInfoPanel()
            return
        }
        setChromeVisible(!chromeVisible, animate = !ZincMotion.reduced(context))
        if (chromeVisible) {
            scheduleAutoHide()
        } else {
            autoHideJob?.cancel()
            autoHideJob = null
        }
    }

    private fun setChromeVisible(visible: Boolean, animate: Boolean) {
        chromeVisible = visible
        topBar.animate().cancel()
        bottomContainer.animate().cancel()
        if (!animate) {
            topBar.alpha = if (visible) 1f else 0f
            topBar.visibility = if (visible) VISIBLE else GONE
            bottomContainer.alpha = if (visible) 1f else 0f
            bottomContainer.visibility = if (visible) VISIBLE else GONE
            return
        }

        val dur = CHROME_FADE_MS
        if (visible) {
            topBar.visibility = VISIBLE
            bottomContainer.visibility = VISIBLE
            topBar.animate().alpha(1f).setDuration(dur).setListener(null).start()
            bottomContainer.animate().alpha(1f).setDuration(dur).setListener(null).start()
        } else {
            topBar.animate().alpha(0f).setDuration(dur).setListener(object : AnimatorListenerAdapter() {
                override fun onAnimationEnd(animation: Animator) {
                    if (!chromeVisible) topBar.visibility = GONE
                }
            }).start()
            bottomContainer.animate().alpha(0f).setDuration(dur).setListener(object : AnimatorListenerAdapter() {
                override fun onAnimationEnd(animation: Animator) {
                    if (!chromeVisible) bottomContainer.visibility = GONE
                }
            }).start()
        }
    }

    private fun scheduleAutoHide() {
        autoHideJob?.cancel()
        autoHideJob = null
        if (!showing || !chromeVisible || infoOpen) return
        val a11y = context.getSystemService(AccessibilityManager::class.java)
        if (a11y?.isTouchExplorationEnabled == true) return
        val scope = viewScope ?: return
        autoHideJob = scope.launch {
            delay(AUTO_HIDE_MS)
            if (showing && chromeVisible && !infoOpen) {
                setChromeVisible(visible = false, animate = !ZincMotion.reduced(context))
            }
        }
    }

    private fun toggleInfoPanel() {
        if (infoOpen) {
            closeInfoPanel()
        } else {
            openInfoPanel()
        }
    }

    private fun openInfoPanel() {
        val item = currentItem() ?: return
        infoOpen = true
        autoHideJob?.cancel()
        autoHideJob = null
        infoPanelScrim.visibility = VISIBLE
        loadMetadataFor(item)
        infoPanel.announceForAccessibility("Photo details")
    }

    private fun closeInfoPanel() {
        if (!infoOpen) return
        infoOpen = false
        metaJob?.cancel()
        metaJob = null
        infoPanelScrim.visibility = GONE
        if (chromeVisible) {
            scheduleAutoHide()
        }
    }

    private fun loadMetadataFor(item: QueueItem) {
        metaJob?.cancel()
        metaJob = null

        val cached = metaCache.get(item.uri)
        if (cached != null) {
            infoLoading.visibility = GONE
            renderMetadataRows(item, cached)
            return
        }

        renderMetadataRows(item, null)
        infoLoading.visibility = VISIBLE

        val scope = viewScope ?: return
        val appCtx = context.applicationContext ?: context
        val targetUri = item.uri
        metaJob = scope.launch {
            val meta = try {
                val parsed = Uri.parse(targetUri)
                PhotoMedia.readMeta(appCtx, parsed)
            } catch (ce: CancellationException) {
                throw ce
            } catch (_: Throwable) {
                null
            }
            if (!showing || !infoOpen || currentItem()?.uri != targetUri) return@launch
            infoLoading.visibility = GONE
            if (meta != null) {
                metaCache.put(targetUri, meta)
            }
            renderMetadataRows(item, meta)
        }
    }

    private fun renderMetadataRows(item: QueueItem, meta: PhotoMeta?) {
        infoRows.removeAllViews()

        val name = Zui.readableName(meta?.name ?: item.title)
        val dateText = meta?.dateTakenMs?.takeIf { it > 0L }?.let { ms ->
            DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT, Locale.getDefault())
                .format(Date(ms))
        } ?: "Unavailable"

        val dimsText = if (meta != null) {
            val (ow, oh) = PhotoLibrary.orientedSize(meta.width, meta.height, meta.orientation)
            PhotoLibrary.formatDimensions(ow, oh).ifEmpty { "Unavailable" }
        } else {
            "Unavailable"
        }

        val sizeText = meta?.sizeBytes?.takeIf { it > 0L }?.let { PhotoLibrary.formatSize(it) } ?: "Unavailable"
        val typeText = Zui.formatLabel(meta?.mime ?: item.mime) ?: "Unavailable"

        addMetaRow("Name", name)
        addMetaRow("Date taken", dateText)
        addMetaRow("Dimensions", dimsText)
        addMetaRow("Size", sizeText)
        addMetaRow("Type", typeText)
    }

    private fun addMetaRow(label: String, value: String) {
        val row = Zui.hbox(context).apply {
            gravity = Gravity.TOP
            setPadding(0, Zui.dp(context, 6), 0, Zui.dp(context, 6))
            addView(
                Zui.text(context, ZType.META, R.color.zinc_text_secondary, label).apply {
                    layoutParams = Zui.lp(Zui.dp(context, 96), ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                        marginEnd = Zui.dp(context, Zui.S3)
                    }
                },
            )
            addView(
                Zui.text(context, ZType.BODY_STRONG, R.color.zinc_text_primary, value, lines = 3).apply {
                    layoutParams = Zui.lp(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                },
            )
        }
        infoRows.addView(row)
    }

    private fun applyChromeInsets() {
        val padH = Zui.dp(context, Zui.S3)
        topBar.setPadding(
            insetStart + padH,
            insetTop + Zui.dp(context, Zui.S2),
            insetEnd + padH,
            Zui.dp(context, Zui.S4),
        )
        bottomContainer.setPadding(
            insetStart + Zui.dp(context, Zui.S3),
            0,
            insetEnd + Zui.dp(context, Zui.S3),
            insetBottom + Zui.dp(context, Zui.S3),
        )

        val maxBarWidth = Zui.dp(context, MAX_PANEL_WIDTH_DP)
        val availW = (width - insetStart - insetEnd - Zui.dp(context, Zui.S6)).coerceAtLeast(0)
        val barWidth = if (availW > maxBarWidth) maxBarWidth else ViewGroup.LayoutParams.MATCH_PARENT
        (bottomBar.layoutParams as? LayoutParams)?.let { lp ->
            if (lp.width != barWidth) {
                lp.width = barWidth
                bottomBar.layoutParams = lp
            }
        }

        infoPanelScrim.setPadding(
            insetStart + Zui.dp(context, Zui.S3),
            insetTop + Zui.dp(context, Zui.S3),
            insetEnd + Zui.dp(context, Zui.S3),
            insetBottom + Zui.dp(context, Zui.S3),
        )
        (infoPanel.layoutParams as? LayoutParams)?.let { lp ->
            if (lp.width != barWidth) {
                lp.width = barWidth
                infoPanel.layoutParams = lp
            }
        }
    }

    private inner class ZoomAwareLayoutManager(ctx: Context) : LinearLayoutManager(ctx, HORIZONTAL, false) {
        var zoomLocked = false

        override fun canScrollHorizontally(): Boolean =
            !zoomLocked && super.canScrollHorizontally()
    }

    private inner class PhotoPagerAdapter : ListAdapter<QueueItem, PhotoPageVH>(PageDiff) {

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): PhotoPageVH {
            val ctx = parent.context
            val image = ZoomablePhotoView(ctx).apply {
                onSingleTap = { toggleChrome() }
                onZoomChanged = { zoomed ->
                    currentZoomed = zoomed
                    pagerLayoutManager.zoomLocked = zoomed
                }
            }
            val spinner = Zui.spinner(ctx, 28).apply {
                layoutParams = LayoutParams(Zui.dp(ctx, 28), Zui.dp(ctx, 28), Gravity.CENTER)
            }
            val unavailableBox = Zui.emptyState(
                ctx,
                R.drawable.ic_zinc_alert,
                "Photo unavailable",
                "This photo can't be opened. It may have been moved or deleted.",
                iconTint = R.color.zinc_status_warning,
            ).apply {
                visibility = GONE
                layoutParams = LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT, Gravity.CENTER)
                setOnClickListener { toggleChrome() }
            }
            val pageRoot = FrameLayout(ctx).apply {
                layoutParams = RecyclerView.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.MATCH_PARENT,
                )
                setBackgroundColor(Color.BLACK)
                addView(image, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
                addView(spinner)
                addView(unavailableBox)
            }
            return PhotoPageVH(pageRoot, image, spinner, unavailableBox)
        }

        override fun onBindViewHolder(holder: PhotoPageVH, position: Int) {
            val item = getItem(position)
            val alreadyBound = holder.boundEntryId == item.entryId && holder.boundUri == item.uri &&
                (holder.hasBitmap || item.entryId in unavailableIds)
            if (alreadyBound) {
                if (item.entryId in unavailableIds) {
                    holder.showUnavailable(photoLoader.wasTooLarge(item.uri))
                }
                return
            }

            holder.boundEntryId = item.entryId
            holder.boundUri = item.uri
            holder.clearImage()
            holder.image.contentDescription = Zui.readableName(item.title)

            if (item.entryId in unavailableIds) {
                holder.showUnavailable(photoLoader.wasTooLarge(item.uri))
                return
            }

            loadPageItem(item)
        }

        override fun onViewRecycled(holder: PhotoPageVH) {
            holder.boundEntryId = 0L
            holder.boundUri = null
            holder.clearImage()
            super.onViewRecycled(holder)
        }
    }

    private class PhotoPageVH(
        val root: FrameLayout,
        val image: ZoomablePhotoView,
        val spinner: ProgressBar,
        val unavailableBox: LinearLayout,
    ) : RecyclerView.ViewHolder(root) {
        var boundEntryId: Long = 0L
        var boundUri: String? = null
        var hasBitmap: Boolean = false

        fun clearImage() {
            hasBitmap = false
            image.resetZoom(animate = false)
            image.setImageDrawable(null)
            image.visibility = GONE
            unavailableBox.visibility = GONE
            spinner.visibility = VISIBLE
        }

        fun showBitmap(bmp: Bitmap) {
            hasBitmap = true
            spinner.visibility = GONE
            unavailableBox.visibility = GONE
            image.visibility = VISIBLE
            image.resetZoom(animate = false)
            image.setImageBitmap(bmp)
        }

        fun showUnavailable(tooLarge: Boolean = false) {
            hasBitmap = false
            spinner.visibility = GONE
            image.setImageDrawable(null)
            image.visibility = GONE
            // Zui.emptyState children: 0 icon frame, 1 title, 2 body.
            (unavailableBox.getChildAt(1) as? TextView)?.text =
                if (tooLarge) "Photo too large" else "Photo unavailable"
            (unavailableBox.getChildAt(2) as? TextView)?.text =
                if (tooLarge) "This photo is too large to show." else "This photo can't be opened. It may have been moved or deleted."
            unavailableBox.visibility = VISIBLE
        }
    }

    private object PageDiff : DiffUtil.ItemCallback<QueueItem>() {
        override fun areItemsTheSame(oldItem: QueueItem, newItem: QueueItem): Boolean =
            oldItem.entryId == newItem.entryId

        override fun areContentsTheSame(oldItem: QueueItem, newItem: QueueItem): Boolean =
            oldItem == newItem
    }

    /**
     * ImageView supporting FIT_CENTER default framing, double-tap 2x zoom, pinch zoom (1x..3x),
     * single-finger pan while zoomed, and single-tap confirmation for chrome toggling.
     */
    private class ZoomablePhotoView(context: Context) : AppCompatImageView(context) {
        var onSingleTap: (() -> Unit)? = null
        var onZoomChanged: ((Boolean) -> Unit)? = null

        private val baseMatrix = Matrix()
        private val drawMatrix = Matrix()
        private val srcRect = RectF()
        private val dstRect = RectF()
        private val baseRect = RectF()

        private var userScale = 1f
        private var transX = 0f
        private var transY = 0f
        private var zoomAnim: ValueAnimator? = null

        private val gestureDetector = GestureDetector(
            context,
            object : GestureDetector.SimpleOnGestureListener() {
                override fun onDown(e: MotionEvent): Boolean = true

                override fun onSingleTapConfirmed(e: MotionEvent): Boolean {
                    onSingleTap?.invoke()
                    return true
                }

                override fun onDoubleTap(e: MotionEvent): Boolean {
                    if (drawable == null || width <= 0 || height <= 0) return false
                    if (userScale > ZOOM_EPSILON) {
                        animateZoomTo(1f, 0f, 0f)
                    } else {
                        val targetScale = DOUBLE_TAP_SCALE
                        val cx = width / 2f
                        val cy = height / 2f
                        val targetX = (cx - e.x) * (targetScale - 1f)
                        val targetY = (cy - e.y) * (targetScale - 1f)
                        animateZoomTo(targetScale, targetX, targetY)
                    }
                    return true
                }

                override fun onScroll(
                    e1: MotionEvent?,
                    e2: MotionEvent,
                    distanceX: Float,
                    distanceY: Float,
                ): Boolean {
                    if (userScale <= ZOOM_EPSILON || scaleDetector.isInProgress) return false
                    transX -= distanceX
                    transY -= distanceY
                    clampAndApply()
                    return true
                }
            },
        )

        private val scaleDetector = ScaleGestureDetector(
            context,
            object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
                override fun onScale(detector: ScaleGestureDetector): Boolean {
                    if (drawable == null || width <= 0 || height <= 0) return false
                    zoomAnim?.cancel()
                    val prevScale = userScale
                    val nextScale = (prevScale * detector.scaleFactor).coerceIn(1f, MAX_SCALE)
                    val factor = nextScale / prevScale
                    val cx = width / 2f
                    val cy = height / 2f
                    val dx = detector.focusX - cx - transX
                    val dy = detector.focusY - cy - transY
                    transX += dx * (1f - factor)
                    transY += dy * (1f - factor)
                    userScale = nextScale
                    clampAndApply()
                    return true
                }
            },
        )

        init {
            scaleType = ScaleType.MATRIX
        }

        fun resetZoom(animate: Boolean) {
            zoomAnim?.cancel()
            zoomAnim = null
            if (!animate || userScale <= ZOOM_EPSILON) {
                userScale = 1f
                transX = 0f
                transY = 0f
                clampAndApply()
            } else {
                animateZoomTo(1f, 0f, 0f)
            }
        }

        override fun setImageBitmap(bm: Bitmap?) {
            super.setImageBitmap(bm)
            recomputeBaseMatrix()
        }

        override fun setImageDrawable(drawable: android.graphics.drawable.Drawable?) {
            super.setImageDrawable(drawable)
            recomputeBaseMatrix()
        }

        override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
            super.onSizeChanged(w, h, oldw, oldh)
            recomputeBaseMatrix()
        }

        @SuppressLint("ClickableViewAccessibility")
        override fun onTouchEvent(event: MotionEvent): Boolean {
            val shouldBlockParent = userScale > ZOOM_EPSILON || event.pointerCount > 1
            parent?.requestDisallowInterceptTouchEvent(shouldBlockParent)
            val scaleHandled = scaleDetector.onTouchEvent(event)
            val gestureHandled = gestureDetector.onTouchEvent(event)
            if (event.actionMasked == MotionEvent.ACTION_UP || event.actionMasked == MotionEvent.ACTION_CANCEL) {
                parent?.requestDisallowInterceptTouchEvent(userScale > ZOOM_EPSILON)
            }
            return scaleHandled || gestureHandled || super.onTouchEvent(event)
        }

        private fun recomputeBaseMatrix() {
            val d = drawable
            if (d == null || width <= 0 || height <= 0) {
                baseMatrix.reset()
                imageMatrix = baseMatrix
                return
            }
            val dw = d.intrinsicWidth.toFloat()
            val dh = d.intrinsicHeight.toFloat()
            if (dw <= 0f || dh <= 0f) {
                baseMatrix.reset()
                imageMatrix = baseMatrix
                return
            }
            srcRect.set(0f, 0f, dw, dh)
            dstRect.set(0f, 0f, width.toFloat(), height.toFloat())
            baseMatrix.setRectToRect(srcRect, dstRect, Matrix.ScaleToFit.CENTER)
            baseMatrix.mapRect(baseRect, srcRect)
            clampAndApply()
        }

        private fun animateZoomTo(targetScale: Float, targetX: Float, targetY: Float) {
            zoomAnim?.cancel()
            if (ZincMotion.reduced(context)) {
                userScale = targetScale
                transX = targetX
                transY = targetY
                clampAndApply()
                return
            }
            val startScale = userScale
            val startX = transX
            val startY = transY
            zoomAnim = ValueAnimator.ofFloat(0f, 1f).apply {
                duration = ZOOM_ANIM_MS
                addUpdateListener { anim ->
                    val t = anim.animatedValue as Float
                    userScale = startScale + (targetScale - startScale) * t
                    transX = startX + (targetX - startX) * t
                    transY = startY + (targetY - startY) * t
                    clampAndApply()
                }
                start()
            }
        }

        private fun clampAndApply() {
            if (width <= 0 || height <= 0 || drawable == null) {
                onZoomChanged?.invoke(false)
                return
            }
            if (userScale <= 1.001f) {
                userScale = 1f
                transX = 0f
                transY = 0f
            } else {
                val scaledW = baseRect.width() * userScale
                val scaledH = baseRect.height() * userScale
                val maxX = ((scaledW - width) / 2f).coerceAtLeast(0f)
                val maxY = ((scaledH - height) / 2f).coerceAtLeast(0f)
                transX = transX.coerceIn(-maxX, maxX)
                transY = transY.coerceIn(-maxY, maxY)
            }

            drawMatrix.set(baseMatrix)
            if (userScale > 1f) {
                drawMatrix.postScale(userScale, userScale, width / 2f, height / 2f)
                drawMatrix.postTranslate(transX, transY)
            }
            imageMatrix = drawMatrix
            onZoomChanged?.invoke(userScale > ZOOM_EPSILON)
        }

        private companion object {
            const val DOUBLE_TAP_SCALE = 2f
            const val MAX_SCALE = 3f
            const val ZOOM_EPSILON = 1.01f
            const val ZOOM_ANIM_MS = 200L
        }
    }

    private companion object {
        const val LOADER_MAX_BYTES = 48 * 1024 * 1024
        const val META_CACHE_MAX = 32
        const val AUTO_HIDE_MS = 3_000L
        const val CROSSFADE_MS = 300L
        const val CHROME_FADE_MS = 180L
        const val MAX_PANEL_WIDTH_DP = 520
    }
}
