package com.zinccast.app.ui.sheets

import android.content.Context
import android.content.ContextWrapper
import android.content.res.ColorStateList
import android.os.Build
import android.os.SystemClock
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.SeekBar
import android.widget.TextView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.LifecycleOwner
import com.zinccast.app.R
import com.zinccast.app.core.ArtworkLoader
import com.zinccast.app.core.MusicLibrary
import com.zinccast.app.core.queue.RepeatMode
import com.zinccast.app.media.MusicLogic
import com.zinccast.app.media.MusicPlayback
import com.zinccast.app.media.MusicUiState
import com.zinccast.app.ui.kit.ZType
import com.zinccast.app.ui.kit.ZincSheet
import com.zinccast.app.ui.kit.Zui
import com.zinccast.app.ui.kit.Zui.margins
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
 * Full Now Playing bottom sheet for the Music destination.
 * Collects [MusicPlayback.state] only while showing and cancels on dismiss or owner ON_DESTROY.
 */
class NowPlayingSheet(
    context: Context,
    private val actions: Actions,
) : ZincSheet(context, "Now playing") {

    interface Actions {
        fun openQueue()
        fun castCurrent()
        fun selectedTvName(): String?
    }

    private val artworkLoader = ArtworkLoader(context)
    private val artDecodePx = Zui.dp(context, MAX_ARTWORK_DP).coerceAtLeast(256)

    private val emptyBox = Zui.vbox(context)
    private val playerBox = Zui.vbox(context)

    private val artImage = ImageView(context).apply {
        scaleType = ImageView.ScaleType.CENTER_CROP
        visibility = View.GONE
    }
    private val titleText = Zui.text(context, ZType.TITLE_L, R.color.zinc_text_primary, "", lines = 2).apply {
        gravity = Gravity.CENTER_HORIZONTAL
    }
    private val artistAlbumText = Zui.text(context, ZType.META, R.color.zinc_text_secondary, "", lines = 2).apply {
        gravity = Gravity.CENTER_HORIZONTAL
    }
    private val errorSlot = Zui.vbox(context).apply {
        visibility = View.GONE
    }

    private val seekBar = SeekBar(context)
    private val elapsedText = Zui.text(context, ZType.NUMERIC, R.color.zinc_text_secondary, "0:00")
    private val remainingText = Zui.text(context, ZType.NUMERIC, R.color.zinc_text_secondary, "−0:00")

    private val prevButton: ImageView
    private val playPauseButton: ImageView
    private val nextButton: ImageView
    private val repeatButton: TextView
    private val queueButton: TextView
    private val castButton: TextView

    private var collectScope: CoroutineScope? = null
    private var tickerJob: Job? = null
    private var artJob: Job? = null
    private var currentArtKey: String? = null
    private var lastAnnouncedTrackKey: Pair<Long, Long>? = null
    private var currentState: MusicUiState = MusicPlayback.state.value
    private var stateObservedAtMs: Long = SystemClock.elapsedRealtime()
    private var dragging = false

    private val ownerLifecycle: Lifecycle? = findLifecycleOwner(context)?.lifecycle
    private var observerRegistered = false
    private val ownerObserver = LifecycleEventObserver { _, event ->
        if (event == Lifecycle.Event.ON_DESTROY) {
            cancelCollection()
            unregisterOwnerObserver()
        }
    }

    init {
        emptyBox.addView(
            Zui.emptyState(
                context,
                R.drawable.ic_zinc_music,
                "Nothing playing",
                "Play a song from your Music library to see controls here.",
                action = "Dismiss",
            ) { dismiss() }
        )

        val artFrame = SquareArtworkFrame(context, Zui.dp(context, MAX_ARTWORK_DP)).apply {
            background = Zui.surface(context, R.color.zinc_surface_tile, Zui.R_2XL, R.color.zinc_line_field)
            clipToOutline = true
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
            addView(
                Zui.icon(context, R.drawable.ic_zinc_music, 64, R.color.zinc_text_icon).apply {
                    layoutParams = FrameLayout.LayoutParams(
                        Zui.dp(context, 64),
                        Zui.dp(context, 64),
                        Gravity.CENTER,
                    )
                }
            )
            addView(
                artImage,
                FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.MATCH_PARENT,
                ),
            )
        }
        playerBox.addView(
            artFrame,
            Zui.lp(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                gravity = Gravity.CENTER_HORIZONTAL
            },
        )

        playerBox.addView(titleText.margins(top = Zui.S5))
        playerBox.addView(artistAlbumText.margins(top = Zui.S1))
        playerBox.addView(errorSlot.margins(top = Zui.S3))

        seekBar.max = SEEK_MAX
        val accent = ColorStateList.valueOf(context.getColor(R.color.zinc_accent))
        seekBar.progressTintList = accent
        seekBar.thumbTintList = accent
        seekBar.progressBackgroundTintList = ColorStateList.valueOf(context.getColor(R.color.zinc_track))
        seekBar.contentDescription = "Playback position"
        seekBar.setPadding(Zui.dp(context, 10), 0, Zui.dp(context, 10), 0)
        seekBar.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(bar: SeekBar, progress: Int, fromUser: Boolean) {
                if (!fromUser) return
                val dur = currentState.durationMs
                if (dur <= 0L) return
                val targetMs = (dur * progress) / SEEK_MAX
                updateSeekLabels(targetMs, dur)
                if (!dragging) {
                    MusicPlayback.seekTo(targetMs)
                    bar.announceForAccessibility("Seeked to ${MusicLibrary.formatDuration(targetMs)}")
                }
            }

            override fun onStartTrackingTouch(bar: SeekBar) {
                dragging = true
            }

            override fun onStopTrackingTouch(bar: SeekBar) {
                dragging = false
                val dur = currentState.durationMs
                if (dur <= 0L) return
                val targetMs = (dur * bar.progress) / SEEK_MAX
                MusicPlayback.seekTo(targetMs)
                updateSeekLabels(targetMs, dur)
                bar.announceForAccessibility("Seeked to ${MusicLibrary.formatDuration(targetMs)}")
            }
        })

        val timeRow = Zui.hbox(context).apply {
            addView(elapsedText)
            addView(Zui.flex(context))
            addView(remainingText)
        }
        val seekBox = Zui.vbox(context).apply {
            addView(seekBar, Zui.lp(h = Zui.dp(context, 48)))
            addView(timeRow, Zui.lp().apply {
                marginStart = Zui.dp(context, 10)
                marginEnd = Zui.dp(context, 10)
            })
        }
        playerBox.addView(seekBox.margins(top = Zui.S4))

        prevButton = Zui.iconButton(
            context,
            android.R.drawable.ic_media_previous,
            "Previous song",
            R.color.zinc_text_primary,
        ) {
            MusicPlayback.previous()
        }.apply {
            background = Zui.surface(context, R.color.zinc_surface_control, 28f, R.color.zinc_line_field)
            layoutParams = Zui.lp(Zui.dp(context, 56), Zui.dp(context, 56))
            val p = Zui.dp(context, 16)
            setPadding(p, p, p, p)
        }

        playPauseButton = ImageView(context).apply {
            background = Zui.cta(context, 32f)
            setImageResource(R.drawable.ic_zinc_play)
            imageTintList = ColorStateList.valueOf(context.getColor(R.color.zinc_text_on_accent))
            contentDescription = "Play"
            val p = Zui.dp(context, 18)
            setPadding(p, p, p, p)
            Zui.pressable(this, 32f)
            setOnClickListener {
                if (currentState.phase == MusicUiState.Phase.RESTORED) {
                    MusicPlayback.playQueue(context)
                } else {
                    MusicPlayback.togglePlayPause(context)
                }
            }
        }

        nextButton = Zui.iconButton(
            context,
            android.R.drawable.ic_media_next,
            "Next song",
            R.color.zinc_text_primary,
        ) {
            MusicPlayback.next()
        }.apply {
            background = Zui.surface(context, R.color.zinc_surface_control, 28f, R.color.zinc_line_field)
            layoutParams = Zui.lp(Zui.dp(context, 56), Zui.dp(context, 56))
            val p = Zui.dp(context, 16)
            setPadding(p, p, p, p)
        }

        val transport = Zui.hbox(context).apply {
            gravity = Gravity.CENTER
            addView(prevButton)
            addView(
                playPauseButton,
                Zui.lp(Zui.dp(context, 64), Zui.dp(context, 64)).apply {
                    marginStart = Zui.dp(context, 24)
                    marginEnd = Zui.dp(context, 24)
                },
            )
            addView(nextButton)
        }
        playerBox.addView(transport.margins(top = Zui.S5))

        repeatButton = Zui.secondaryButton(context, "Repeat: Off", R.drawable.ic_zinc_refresh) {
            val nextMode = if (currentState.repeat == RepeatMode.ALL) RepeatMode.OFF else RepeatMode.ALL
            MusicPlayback.setRepeat(nextMode)
        }
        queueButton = Zui.secondaryButton(context, "Queue", R.drawable.ic_zinc_list) {
            dismiss()
            actions.openQueue()
        }
        val secondaryRow = Zui.hbox(context).apply {
            addView(repeatButton, Zui.lp(0, Zui.dp(context, 48), 1f))
            addView(queueButton, Zui.lp(0, Zui.dp(context, 48), 1f).apply { marginStart = Zui.dp(context, Zui.S2) })
        }
        playerBox.addView(secondaryRow.margins(top = Zui.S5))

        castButton = Zui.secondaryButton(context, "Cast to TV", R.drawable.ic_zinc_tv) {
            dismiss()
            actions.castCurrent()
        }.apply {
            visibility = View.GONE
        }
        playerBox.addView(castButton, Zui.lp(h = Zui.dp(context, 48)).apply { topMargin = Zui.dp(context, Zui.S2) })

        body.addView(emptyBox)
        body.addView(playerBox)

        render(MusicPlayback.state.value, announceTrackChange = false)
    }

    override fun onStart() {
        super.onStart()
        if (ownerLifecycle?.currentState == Lifecycle.State.DESTROYED) {
            cancelCollection()
            unregisterOwnerObserver()
            return
        }
        registerOwnerObserver()
        cancelCollection()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        collectScope = scope
        render(MusicPlayback.state.value, announceTrackChange = false)
        scope.launch {
            MusicPlayback.state.collect { state ->
                render(state, announceTrackChange = true)
            }
        }
    }

    override fun onStop() {
        cancelCollection()
        super.onStop()
    }

    override fun onDismissed() {
        cancelCollection()
        unregisterOwnerObserver()
        currentArtKey = null
        artworkLoader.clear()
        super.onDismissed()
    }

    private fun registerOwnerObserver() {
        val lifecycle = ownerLifecycle ?: return
        if (!observerRegistered && lifecycle.currentState != Lifecycle.State.DESTROYED) {
            lifecycle.addObserver(ownerObserver)
            observerRegistered = true
        }
    }

    private fun unregisterOwnerObserver() {
        if (observerRegistered) {
            ownerLifecycle?.removeObserver(ownerObserver)
            observerRegistered = false
        }
    }

    private fun cancelCollection() {
        tickerJob?.cancel()
        tickerJob = null
        artJob?.cancel()
        artJob = null
        collectScope?.cancel()
        collectScope = null
    }

    private fun render(state: MusicUiState, announceTrackChange: Boolean) {
        currentState = state
        stateObservedAtMs = SystemClock.elapsedRealtime()

        if (state.phase == MusicUiState.Phase.IDLE) {
            lastAnnouncedTrackKey = null
            emptyBox.visibility = View.VISIBLE
            playerBox.visibility = View.GONE
            tickerJob?.cancel()
            tickerJob = null
            clearArtwork()
            return
        }

        emptyBox.visibility = View.GONE
        playerBox.visibility = View.VISIBLE

        val item = state.item
        val displayTitle = item?.title?.let { Zui.readableName(it) } ?: "Music"
        titleText.text = displayTitle

        val trackKey = item?.let { it.entryId to it.mediaId }
        if (announceTrackChange && trackKey != null && trackKey != lastAnnouncedTrackKey) {
            playerBox.announceForAccessibility("Now playing: $displayTitle")
        }
        lastAnnouncedTrackKey = trackKey

        val metaLine = listOfNotNull(
            state.artist?.takeIf { it.isNotBlank() },
            state.album?.takeIf { it.isNotBlank() },
        ).joinToString(" · ")
        artistAlbumText.text = metaLine
        artistAlbumText.visibility = if (metaLine.isEmpty()) View.GONE else View.VISIBLE

        if (state.phase == MusicUiState.Phase.ERROR) {
            val errorMsg = state.error?.takeIf { it.isNotBlank() } ?: "This song can't be played."
            errorSlot.removeAllViews()
            errorSlot.addView(
                Zui.notice(
                    ctx,
                    R.drawable.ic_zinc_alert,
                    errorMsg,
                    tint = R.color.zinc_status_danger,
                )
            )
            errorSlot.visibility = View.VISIBLE
        } else {
            errorSlot.removeAllViews()
            errorSlot.visibility = View.GONE
        }

        val isPlayingOrPreparing = state.phase == MusicUiState.Phase.PLAYING ||
            state.phase == MusicUiState.Phase.PREPARING
        playPauseButton.setImageResource(
            if (isPlayingOrPreparing) R.drawable.ic_zinc_pause else R.drawable.ic_zinc_play
        )
        playPauseButton.contentDescription = if (isPlayingOrPreparing) "Pause" else "Play"

        val canPrev = (state.hasPrevious || state.positionMs > MusicLogic.PREVIOUS_RESTART_THRESHOLD_MS) &&
            state.phase != MusicUiState.Phase.RESTORED
        prevButton.isEnabled = canPrev
        prevButton.alpha = if (canPrev) 1f else 0.45f

        val canNext = state.hasNext && state.phase != MusicUiState.Phase.RESTORED
        nextButton.isEnabled = canNext
        nextButton.alpha = if (canNext) 1f else 0.45f

        val repeatAll = state.repeat == RepeatMode.ALL
        val repeatPad = intArrayOf(
            repeatButton.paddingLeft,
            repeatButton.paddingTop,
            repeatButton.paddingRight,
            repeatButton.paddingBottom,
        )
        repeatButton.text = if (repeatAll) "Repeat: All" else "Repeat: Off"
        repeatButton.contentDescription = if (repeatAll) "Repeat: All, tap to turn off" else "Repeat: Off, tap to repeat all"
        repeatButton.background = if (repeatAll) {
            Zui.surface(ctx, R.color.zinc_surface_selected, 24f, R.color.zinc_line_control)
        } else {
            Zui.surface(ctx, R.color.zinc_surface_control, 24f)
        }
        repeatButton.setPadding(repeatPad[0], repeatPad[1], repeatPad[2], repeatPad[3])
        val repeatFg = ctx.getColor(if (repeatAll) R.color.zinc_accent_text else R.color.zinc_text_primary)
        repeatButton.setTextColor(repeatFg)
        repeatButton.compoundDrawablesRelative[0]?.mutate()?.setTint(repeatFg)

        val tvName = actions.selectedTvName()?.takeIf { it.isNotBlank() }
        if (tvName != null && item != null) {
            castButton.text = "Cast to $tvName"
            castButton.visibility = View.VISIBLE
        } else {
            castButton.visibility = View.GONE
        }

        if (!dragging) {
            applyProgress(elapsedOffsetMs = 0L)
        }
        loadArtworkIfNeeded(state)
        syncTicker()
    }

    private fun applyProgress(elapsedOffsetMs: Long) {
        val dur = currentState.durationMs
        val rawPos = (currentState.positionMs + elapsedOffsetMs).coerceAtLeast(0L)
        val pos = if (dur > 0L) rawPos.coerceAtMost(dur) else rawPos
        if (dur > 0L) {
            seekBar.isEnabled = true
            seekBar.progress = (MusicLogic.progressFraction(pos, dur) * SEEK_MAX).roundToInt().coerceIn(0, SEEK_MAX)
        } else {
            seekBar.isEnabled = false
            seekBar.progress = 0
        }
        updateSeekLabels(pos, dur)
    }

    private fun updateSeekLabels(posMs: Long, durMs: Long) {
        val elapsedStr = MusicLibrary.formatDuration(posMs)
        elapsedText.text = elapsedStr
        if (durMs > 0L) {
            val remMs = (durMs - posMs).coerceAtLeast(0L)
            val remStr = MusicLibrary.formatDuration(remMs)
            val durStr = MusicLibrary.formatDuration(durMs)
            remainingText.text = "−$remStr"
            remainingText.contentDescription = "$remStr remaining of $durStr"
            if (Build.VERSION.SDK_INT >= 30) {
                seekBar.stateDescription = "$elapsedStr of $durStr"
            }
        } else {
            remainingText.text = ""
            remainingText.contentDescription = null
            if (Build.VERSION.SDK_INT >= 30) {
                seekBar.stateDescription = elapsedStr
            }
        }
    }

    private fun loadArtworkIfNeeded(state: MusicUiState) {
        val item = state.item
        val nextKey = item?.let { "${it.mediaId}:${state.albumId}" }
        if (nextKey == currentArtKey) return

        clearArtwork()
        currentArtKey = nextKey
        if (item == null || (item.mediaId <= 0L && state.albumId <= 0L)) return
        val scope = collectScope ?: return
        val trackId = item.mediaId
        val albumId = state.albumId
        artJob = scope.launch {
            val bmp = artworkLoader.load(trackId, albumId, artDecodePx)
            if (bmp != null && currentArtKey == nextKey) {
                artImage.setImageBitmap(bmp)
                artImage.visibility = View.VISIBLE
            }
        }
    }

    private fun clearArtwork() {
        artJob?.cancel()
        artJob = null
        currentArtKey = null
        artImage.setImageDrawable(null)
        artImage.visibility = View.GONE
    }

    private fun syncTicker() {
        val scope = collectScope
        if (scope == null || currentState.phase != MusicUiState.Phase.PLAYING) {
            tickerJob?.cancel()
            tickerJob = null
            return
        }
        if (tickerJob?.isActive == true) return
        tickerJob = scope.launch {
            while (isActive && currentState.phase == MusicUiState.Phase.PLAYING) {
                delay(PROGRESS_TICK_MS)
                if (!dragging) {
                    val offset = (SystemClock.elapsedRealtime() - stateObservedAtMs).coerceAtLeast(0L)
                    applyProgress(offset)
                }
            }
        }
    }

    private class SquareArtworkFrame(
        ctx: Context,
        private val maxSizePx: Int,
    ) : FrameLayout(ctx) {
        override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
            val availableW = MeasureSpec.getSize(widthMeasureSpec)
            val side = if (MeasureSpec.getMode(widthMeasureSpec) == MeasureSpec.UNSPECIFIED) {
                maxSizePx
            } else {
                availableW.coerceAtMost(maxSizePx)
            }
            val exact = MeasureSpec.makeMeasureSpec(side, MeasureSpec.EXACTLY)
            super.onMeasure(exact, exact)
        }
    }

    private companion object {
        const val MAX_ARTWORK_DP = 320
        const val SEEK_MAX = 1000
        const val PROGRESS_TICK_MS = 500L

        fun findLifecycleOwner(context: Context): LifecycleOwner? {
            var current: Context? = context
            while (current != null) {
                if (current is LifecycleOwner) return current
                current = (current as? ContextWrapper)?.baseContext
            }
            return null
        }
    }
}
