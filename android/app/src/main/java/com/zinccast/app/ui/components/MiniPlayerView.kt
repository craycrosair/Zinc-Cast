package com.zinccast.app.ui.components

import android.content.Context
import android.content.res.ColorStateList
import android.os.Build
import android.os.SystemClock
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.accessibility.AccessibilityManager
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.ProgressBar
import android.widget.TextView
import androidx.core.view.ViewCompat
import androidx.core.view.accessibility.AccessibilityNodeInfoCompat.AccessibilityActionCompat
import com.zinccast.app.R
import com.zinccast.app.core.ArtworkLoader
import com.zinccast.app.media.MusicBarRule
import com.zinccast.app.media.MusicLogic
import com.zinccast.app.media.MusicPlayback
import com.zinccast.app.media.MusicUiState
import com.zinccast.app.ui.kit.GlassFrame
import com.zinccast.app.ui.kit.GlassMaterial
import com.zinccast.app.ui.kit.ZType
import com.zinccast.app.ui.kit.Zui
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

/**
 * Compact persistent Music mini-player bar matching [CastDockView]'s frosted-glass bottom-bar style.
 * Visible while music plays, and a moment longer ([MusicBarRule]).
 */
class MiniPlayerView(context: Context) : FrameLayout(context) {

    var onOpen: (() -> Unit)? = null
    /** The TV button (shown by [setCastButton] while the Cast Dock is hidden). */
    var onCast: (() -> Unit)? = null
    /** Called with true/false whenever this view switches between VISIBLE and GONE (state-driven). */
    var onShownChanged: ((Boolean) -> Unit)? = null

    private val artworkLoader = ArtworkLoader(context)
    private val artSizePx = Zui.dp(context, 40).coerceAtLeast(1)

    private val card = GlassFrame(context, GlassMaterial.CHROME, 22f)
    private val artImage: ImageView
    private val titleView = Zui.text(context, ZType.BODY_STRONG, R.color.zinc_text_primary, "", lines = 1)
    private val subtitleView = Zui.text(context, ZType.META, R.color.zinc_text_secondary_glass, "", lines = 1)
    private val playPauseButton: ImageView
    private val nextButton: ImageView
    private val castButton: ImageView
    private var castShown = false
    private var castTv: String? = null
    private val progressBar: ProgressBar

    private var attachScope: CoroutineScope? = null
    private var tickerJob: Job? = null
    private var artJob: Job? = null
    private var currentArtKey: String? = null
    private var currentState: MusicUiState = MusicPlayback.state.value
    private var stateObservedAtMs: Long = SystemClock.elapsedRealtime()
    private var aggregatedVisible = false
    private val rule = MusicBarRule(SystemClock::elapsedRealtime, ::readingTime)
    private val leave = Runnable { showOrLeave() }

    init {
        clipToPadding = false

        artImage = ImageView(context).apply {
            scaleType = ImageView.ScaleType.CENTER_CROP
            visibility = GONE
        }
        val artBox = FrameLayout(context).apply {
            background = Zui.surface(context, R.color.zinc_surface_control, Zui.R_SM, R.color.zinc_line_field)
            clipToOutline = true
            layoutParams = Zui.lp(Zui.dp(context, 40), Zui.dp(context, 40)).apply {
                marginEnd = Zui.dp(context, 12)
            }
            addView(
                Zui.icon(context, R.drawable.ic_zinc_music, 20, R.color.zinc_text_icon).apply {
                    layoutParams = LayoutParams(Zui.dp(context, 20), Zui.dp(context, 20), Gravity.CENTER)
                }
            )
            addView(artImage, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
            importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
        }

        val textCol = Zui.vbox(context).apply {
            layoutParams = Zui.lp(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            addView(titleView)
            addView(subtitleView.apply { setPadding(0, Zui.dp(context, 2), 0, 0) })
        }

        playPauseButton = Zui.iconButton(
            context,
            R.drawable.ic_zinc_play,
            "Play",
            R.color.zinc_text_primary,
        ) {
            if (currentState.phase == MusicUiState.Phase.RESTORED) {
                MusicPlayback.playQueue(context)
            } else {
                MusicPlayback.togglePlayPause(context)
            }
        }

        nextButton = Zui.iconButton(
            context,
            android.R.drawable.ic_media_next,
            "Next song",
            R.color.zinc_text_secondary_glass,
        ) {
            MusicPlayback.next()
        }

        castButton = Zui.iconButton(
            context,
            R.drawable.ic_zinc_tv,
            "Choose a TV",
            R.color.zinc_text_secondary_glass,
        ) {
            onCast?.invoke()
        }.apply { visibility = GONE }

        val row = Zui.hbox(context).apply {
            minimumHeight = Zui.dp(context, 64)
            setPadding(Zui.dp(context, 12), Zui.dp(context, 8), Zui.dp(context, 4), Zui.dp(context, 8))
            addView(artBox)
            addView(textCol)
            addView(playPauseButton)
            addView(nextButton)
            addView(castButton)
        }

        progressBar = ProgressBar(context, null, android.R.attr.progressBarStyleHorizontal).apply {
            max = PROGRESS_MAX
            progressTintList = ColorStateList.valueOf(context.getColor(R.color.zinc_accent))
            progressBackgroundTintList = ColorStateList.valueOf(context.getColor(R.color.zinc_track))
            layoutParams = Zui.lp(h = Zui.dp(context, 2)).apply {
                marginStart = Zui.dp(context, 14)
                marginEnd = Zui.dp(context, 14)
                bottomMargin = Zui.dp(context, 2)
            }
            importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
        }

        val col = Zui.vbox(context).apply {
            addView(row, Zui.lp())
            addView(progressBar)
        }

        card.addView(col, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        card.elevation = Zui.dpf(context, 8f)
        card.layoutParams = LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT, Gravity.BOTTOM)
        Zui.pressable(card, 22f, scale = false)
        card.setOnClickListener { onOpen?.invoke() }
        ViewCompat.replaceAccessibilityAction(
            card,
            AccessibilityActionCompat.ACTION_CLICK,
            "Open now playing",
            null,
        )
        addView(card)

        applyState(MusicPlayback.state.value)
    }

    /** Sets the view whose pixels are frosted behind this mini-player. */
    fun setBackdrop(v: View?) {
        card.setBackdrop(v)
    }

    /** Re-reads Reduce transparency and theme colours. */
    fun refreshGlass() {
        card.refreshMode()
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        aggregatedVisible = isShown
        cancelAttachScope()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        attachScope = scope
        applyState(MusicPlayback.state.value)
        scope.launch {
            MusicPlayback.state.collect { state ->
                applyState(state)
            }
        }
    }

    override fun onDetachedFromWindow() {
        removeCallbacks(leave)
        tickerJob?.cancel()
        tickerJob = null
        artJob?.cancel()
        artJob = null
        cancelAttachScope()
        currentArtKey = null
        artworkLoader.clear()
        super.onDetachedFromWindow()
    }

    override fun onVisibilityAggregated(isVisible: Boolean) {
        super.onVisibilityAggregated(isVisible)
        aggregatedVisible = isVisible
        syncTicker()
    }

    private fun cancelAttachScope() {
        attachScope?.cancel()
        attachScope = null
    }

    /**
     * Shows the TV button while the Cast Dock is hidden. [tvName] = the connected TV (accent tint,
     * "Cast: <tv>"); null = no TV ("Choose a TV").
     */
    fun setCastButton(visible: Boolean, tvName: String?) {
        if (castShown == visible && castTv == tvName) return
        castShown = visible
        castTv = tvName
        castButton.visibility = if (visible) VISIBLE else GONE
        val tint = if (tvName != null) R.color.zinc_accent else R.color.zinc_text_secondary_glass
        castButton.imageTintList = ColorStateList.valueOf(context.getColor(tint))
        castButton.contentDescription = if (tvName != null) "Cast: $tvName" else "Choose a TV"
    }

    /** Drops Next while the nav trigger shares this row (Next stays in Now playing and the notification). */
    fun setNextHidden(hidden: Boolean) {
        val target = if (hidden) GONE else VISIBLE
        if (nextButton.visibility != target) nextButton.visibility = target
    }

    /** Longer for people who asked Android for more time to act. */
    private fun readingTime(ms: Long): Long = if (Build.VERSION.SDK_INT < 29) ms else
        context.getSystemService(AccessibilityManager::class.java)
            ?.getRecommendedTimeoutMillis(ms.toInt(), AccessibilityManager.FLAG_CONTENT_CONTROLS)?.toLong() ?: ms

    private fun showOrLeave() {
        removeCallbacks(leave)
        setShown(rule.shows(currentState.phase))
        rule.leavesAt?.let { postDelayed(leave, (it - SystemClock.elapsedRealtime()).coerceAtLeast(0) + 1) }
    }

    private fun setShown(shown: Boolean) {
        val target = if (shown) VISIBLE else GONE
        if (visibility == target) return
        visibility = target
        onShownChanged?.invoke(shown)
    }

    private fun applyState(state: MusicUiState) {
        currentState = state
        stateObservedAtMs = SystemClock.elapsedRealtime()

        if (state.phase == MusicUiState.Phase.IDLE) {
            showOrLeave()
            tickerJob?.cancel()
            tickerJob = null
            artJob?.cancel()
            artJob = null
            currentArtKey = null
            artImage.setImageDrawable(null)
            artImage.visibility = GONE
            return
        }

        showOrLeave()

        val displayTitle = state.item?.title?.let { Zui.readableName(it) } ?: "Music"
        titleView.text = displayTitle

        val subtitle = when (state.phase) {
            MusicUiState.Phase.ERROR -> state.error?.takeIf { it.isNotBlank() } ?: "This song can't be played."
            MusicUiState.Phase.RESTORED -> "Tap to resume"
            MusicUiState.Phase.PREPARING -> state.artist?.takeIf { it.isNotBlank() } ?: "Loading…"
            else -> state.artist?.takeIf { it.isNotBlank() }.orEmpty()
        }
        subtitleView.text = subtitle
        subtitleView.visibility = if (subtitle.isEmpty()) GONE else VISIBLE
        subtitleView.setTextColor(
            context.getColor(
                if (state.phase == MusicUiState.Phase.ERROR) R.color.zinc_status_danger
                else R.color.zinc_text_secondary_glass
            )
        )

        val isPlayingOrPreparing = state.phase == MusicUiState.Phase.PLAYING ||
            state.phase == MusicUiState.Phase.PREPARING
        playPauseButton.setImageResource(
            if (isPlayingOrPreparing) R.drawable.ic_zinc_pause else R.drawable.ic_zinc_play
        )
        playPauseButton.contentDescription = if (isPlayingOrPreparing) "Pause" else "Play"

        val canNext = state.hasNext && state.phase != MusicUiState.Phase.RESTORED
        nextButton.isEnabled = canNext
        nextButton.alpha = if (canNext) 1f else 0.45f

        card.contentDescription = listOfNotNull(
            displayTitle,
            subtitle.takeIf { it.isNotEmpty() },
            "Open now playing",
        ).joinToString(". ")

        updateProgressBar(elapsedOffsetMs = 0L)
        loadArtworkIfNeeded(state)
        syncTicker()
    }

    private fun loadArtworkIfNeeded(state: MusicUiState) {
        val item = state.item
        val nextKey = item?.let { "${it.mediaId}:${state.albumId}" }
        if (nextKey == currentArtKey) return

        currentArtKey = nextKey
        artJob?.cancel()
        artJob = null
        artImage.setImageDrawable(null)
        artImage.visibility = GONE

        if (item == null || (item.mediaId <= 0L && state.albumId <= 0L)) return
        val scope = attachScope ?: return
        val trackId = item.mediaId
        val albumId = state.albumId
        artJob = scope.launch {
            val bmp = artworkLoader.load(trackId, albumId, artSizePx)
            if (bmp != null && currentArtKey == nextKey) {
                artImage.setImageBitmap(bmp)
                artImage.visibility = VISIBLE
            }
        }
    }

    private fun syncTicker() {
        val shouldTick = isAttachedToWindow &&
            aggregatedVisible &&
            currentState.phase == MusicUiState.Phase.PLAYING
        if (!shouldTick) {
            tickerJob?.cancel()
            tickerJob = null
            return
        }
        updateProgressBar(elapsedOffsetMs = (SystemClock.elapsedRealtime() - stateObservedAtMs).coerceAtLeast(0L))
        if (tickerJob?.isActive == true) return
        val scope = attachScope ?: return
        tickerJob = scope.launch {
            while (isActive && isAttachedToWindow && aggregatedVisible && currentState.phase == MusicUiState.Phase.PLAYING) {
                delay(PROGRESS_TICK_MS)
                val offset = (SystemClock.elapsedRealtime() - stateObservedAtMs).coerceAtLeast(0L)
                updateProgressBar(offset)
            }
        }
    }

    private fun updateProgressBar(elapsedOffsetMs: Long) {
        val dur = currentState.durationMs
        val rawPos = (currentState.positionMs + elapsedOffsetMs).coerceAtLeast(0L)
        val pos = if (dur > 0L) rawPos.coerceAtMost(dur) else rawPos
        val fraction = MusicLogic.progressFraction(pos, dur)
        progressBar.progress = (fraction * PROGRESS_MAX).roundToInt().coerceIn(0, PROGRESS_MAX)
    }

    private companion object {
        const val PROGRESS_MAX = 1000
        const val PROGRESS_TICK_MS = 500L
    }
}
