package com.zinccast.app.ui.components

import android.animation.ObjectAnimator
import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Color
import android.util.AttributeSet
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import androidx.core.content.ContextCompat
import com.zinccast.app.R
import com.zinccast.core.PlaybackState

enum class DockMode {
    IDLE,
    DISCOVERING,
    CONNECTING,
    MINI_PLAYER
}

/**
 * Cast Dock component implementing the approved one-persistent-dock specification.
 *
 * Transitions between:
 * - Idle Chip (44dp pill): "Choose a TV" or "X TVs found".
 * - Discovering Chip: subtle pulsing amber indicator while scanning.
 * - Connecting State: device name, spinner, and explicit Cancel button (ZC-UX-003).
 * - Mini-Player (64dp): 44dp thumbnail, title, target TV name, Play/Pause, Stop (ZC-UX-009).
 */
class CastDockView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : FrameLayout(context, attrs, defStyleAttr) {

    private val containerChip: LinearLayout
    private val containerMiniPlayer: LinearLayout

    // Chip Elements
    private val imgChipIcon: ImageView
    private val textChipLabel: TextView
    private val progressChip: ProgressBar
    private val btnChipCancel: TextView

    // Mini-Player Elements
    private val imgMiniArtwork: ImageView
    private val textMiniTitle: TextView
    private val textMiniSubtitle: TextView
    private val btnMiniPlayPause: ImageView
    private val btnMiniStop: ImageView
    private val progressMiniTrack: ProgressBar

    private var currentMode = DockMode.IDLE
    private var isPlaying = false
    private var pulseAnimator: ObjectAnimator? = null

    var onOpenDeviceDiscovery: (() -> Unit)? = null
    var onCancelConnecting: (() -> Unit)? = null
    var onExpandRemote: (() -> Unit)? = null
    var onTogglePlayback: (() -> Unit)? = null
    var onStopPlayback: (() -> Unit)? = null

    init {
        val density = context.resources.displayMetrics.density

        // --- 1. Chip Container (Idle / Discovering / Connecting) ---
        containerChip = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = ContextCompat.getDrawable(context, R.drawable.zinc_bg_dock)
            layoutParams = LayoutParams(
                LayoutParams.WRAP_CONTENT,
                (44 * density).toInt(),
                Gravity.CENTER
            ).apply {
                minimumHeight = (48 * density).toInt()
            }
            setPadding((16 * density).toInt(), 0, (16 * density).toInt(), 0)
        }

        imgChipIcon = ImageView(context).apply {
            layoutParams = LinearLayout.LayoutParams((20 * density).toInt(), (20 * density).toInt()).apply {
                marginEnd = (8 * density).toInt()
            }
            setImageDrawable(ContextCompat.getDrawable(context, R.drawable.ic_zinc_tv))
            setColorFilter(context.getColor(R.color.zinc_brand_ember))
        }
        containerChip.addView(imgChipIcon)

        textChipLabel = TextView(context).apply {
            textSize = 14.5f
            setTextColor(context.getColor(R.color.zinc_text_primary))
            text = "Choose a TV"
        }
        containerChip.addView(textChipLabel)

        progressChip = ProgressBar(context, null, android.R.attr.progressBarStyleSmall).apply {
            layoutParams = LinearLayout.LayoutParams(
                (18 * density).toInt(),
                (18 * density).toInt()
            ).apply {
                marginStart = (8 * density).toInt()
            }
            visibility = View.GONE
        }
        containerChip.addView(progressChip)

        btnChipCancel = TextView(context).apply {
            text = "Cancel"
            textSize = 13f
            setTextColor(context.getColor(R.color.zinc_status_danger))
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                (48 * density).toInt()
            ).apply {
                marginStart = (12 * density).toInt()
                minimumHeight = (48 * density).toInt()
                minimumWidth = (48 * density).toInt()
            }
            gravity = Gravity.CENTER
            visibility = View.GONE
            setOnClickListener { onCancelConnecting?.invoke() }
        }
        containerChip.addView(btnChipCancel)

        containerChip.setOnClickListener {
            if (currentMode == DockMode.IDLE || currentMode == DockMode.DISCOVERING) {
                onOpenDeviceDiscovery?.invoke()
            }
        }
        addView(containerChip)

        // --- 2. Mini-Player Container (Active Casting) ---
        containerMiniPlayer = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            background = ContextCompat.getDrawable(context, R.drawable.zinc_bg_mini_player)
            layoutParams = LayoutParams(
                LayoutParams.MATCH_PARENT,
                (64 * density).toInt(),
                Gravity.CENTER
            )
            visibility = View.GONE
        }

        val rowContent = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                0,
                1.0f
            )
            setPadding((12 * density).toInt(), (6 * density).toInt(), (12 * density).toInt(), (6 * density).toInt())
        }

        imgMiniArtwork = ImageView(context).apply {
            layoutParams = LinearLayout.LayoutParams((44 * density).toInt(), (44 * density).toInt()).apply {
                marginEnd = (12 * density).toInt()
            }
            background = ContextCompat.getDrawable(context, R.drawable.zinc_control_well)
            setImageDrawable(ContextCompat.getDrawable(context, R.drawable.ic_zinc_tv))
            setColorFilter(context.getColor(R.color.zinc_brand_ember))
            scaleType = ImageView.ScaleType.CENTER_INSIDE
        }
        rowContent.addView(imgMiniArtwork)

        val colText = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1.0f)
        }
        textMiniTitle = TextView(context).apply {
            textSize = 14.5f
            setTextColor(context.getColor(R.color.zinc_text_primary))
            maxLines = 1
            ellipsize = android.text.TextUtils.TruncateAt.END
            text = "Big Buck Bunny"
        }
        colText.addView(textMiniTitle)

        textMiniSubtitle = TextView(context).apply {
            textSize = 12f
            setTextColor(context.getColor(R.color.zinc_brand_ember))
            maxLines = 1
            ellipsize = android.text.TextUtils.TruncateAt.END
            text = "Casting to Living Room TV"
        }
        colText.addView(textMiniSubtitle)
        rowContent.addView(colText)

        // Play/Pause Action Button (min 48dp touch target)
        btnMiniPlayPause = ImageView(context).apply {
            layoutParams = LinearLayout.LayoutParams((48 * density).toInt(), (48 * density).toInt())
            setPadding((12 * density).toInt(), (12 * density).toInt(), (12 * density).toInt(), (12 * density).toInt())
            setImageDrawable(ContextCompat.getDrawable(context, R.drawable.ic_zinc_pause))
            setColorFilter(context.getColor(R.color.zinc_text_primary))
            contentDescription = "Pause"
            setOnClickListener { onTogglePlayback?.invoke() }
        }
        rowContent.addView(btnMiniPlayPause)

        // Stop Action Button (min 48dp touch target)
        btnMiniStop = ImageView(context).apply {
            layoutParams = LinearLayout.LayoutParams((48 * density).toInt(), (48 * density).toInt())
            setPadding((12 * density).toInt(), (12 * density).toInt(), (12 * density).toInt(), (12 * density).toInt())
            setImageDrawable(ContextCompat.getDrawable(context, R.drawable.ic_zinc_stop))
            setColorFilter(context.getColor(R.color.zinc_text_secondary))
            contentDescription = "Stop casting"
            setOnClickListener { onStopPlayback?.invoke() }
        }
        rowContent.addView(btnMiniStop)

        containerMiniPlayer.addView(rowContent)

        // Progress Bar Track at bottom of MiniPlayer
        progressMiniTrack = ProgressBar(context, null, android.R.attr.progressBarStyleHorizontal).apply {
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                (3 * density).toInt()
            )
            progressDrawable = ContextCompat.getDrawable(context, R.drawable.zinc_cta_gradient)
            max = 100
            progress = 35
        }
        containerMiniPlayer.addView(progressMiniTrack)

        containerMiniPlayer.setOnClickListener {
            onExpandRemote?.invoke()
        }

        addView(containerMiniPlayer)
    }

    fun showIdle(deviceCount: Int) {
        currentMode = DockMode.IDLE
        stopPulse()
        containerMiniPlayer.visibility = View.GONE
        containerChip.visibility = View.VISIBLE
        progressChip.visibility = View.GONE
        btnChipCancel.visibility = View.GONE
        imgChipIcon.visibility = View.VISIBLE

        if (deviceCount > 0) {
            textChipLabel.text = "$deviceCount TV${if (deviceCount > 1) "s" else ""} found"
            imgChipIcon.setColorFilter(context.getColor(R.color.zinc_brand_ember))
        } else {
            textChipLabel.text = "Choose a TV"
            imgChipIcon.setColorFilter(context.getColor(R.color.zinc_text_icon))
        }
        contentDescription = "Cast Dock: ${textChipLabel.text}. Double tap to open TV selection."
    }

    fun showDiscovering() {
        currentMode = DockMode.DISCOVERING
        containerMiniPlayer.visibility = View.GONE
        containerChip.visibility = View.VISIBLE
        progressChip.visibility = View.VISIBLE
        btnChipCancel.visibility = View.GONE
        imgChipIcon.visibility = View.VISIBLE
        textChipLabel.text = "Searching for TVs..."
        startPulse()
        contentDescription = "Searching for DLNA TVs on Wi-Fi."
    }

    fun showConnecting(deviceName: String) {
        currentMode = DockMode.CONNECTING
        stopPulse()
        containerMiniPlayer.visibility = View.GONE
        containerChip.visibility = View.VISIBLE
        progressChip.visibility = View.VISIBLE
        btnChipCancel.visibility = View.VISIBLE
        imgChipIcon.visibility = View.VISIBLE
        textChipLabel.text = "Connecting to $deviceName..."
        contentDescription = "Connecting to $deviceName. Tap cancel to abort."
    }

    fun showMiniPlayer(title: String, tvName: String, state: PlaybackState, progressPercent: Int) {
        currentMode = DockMode.MINI_PLAYER
        stopPulse()
        containerChip.visibility = View.GONE
        containerMiniPlayer.visibility = View.VISIBLE

        textMiniTitle.text = title
        textMiniSubtitle.text = "Casting to $tvName"
        progressMiniTrack.progress = progressPercent

        isPlaying = (state == PlaybackState.PLAYING)
        if (isPlaying) {
            btnMiniPlayPause.setImageDrawable(ContextCompat.getDrawable(context, R.drawable.ic_zinc_pause))
            btnMiniPlayPause.contentDescription = "Pause playback"
        } else {
            btnMiniPlayPause.setImageDrawable(ContextCompat.getDrawable(context, R.drawable.ic_zinc_play))
            btnMiniPlayPause.contentDescription = "Resume playback"
        }

        contentDescription = "Now casting $title to $tvName. State: $state. Double tap to open remote."
    }

    fun updatePosition(positionMs: Long, durationMs: Long?) {
        if (durationMs != null && durationMs > 0) {
            val progress = ((positionMs.toDouble() / durationMs) * 100).toInt()
            progressMiniTrack.progress = progress.coerceIn(0, 100)
        }
    }

    private fun startPulse() {
        if (pulseAnimator != null) return
        pulseAnimator = ObjectAnimator.ofFloat(containerChip, "alpha", 1.0f, 0.65f, 1.0f).apply {
            duration = 1500
            repeatCount = ValueAnimator.INFINITE
            start()
        }
    }

    private fun stopPulse() {
        pulseAnimator?.cancel()
        pulseAnimator = null
        containerChip.alpha = 1.0f
    }

    override fun onDetachedFromWindow() {
        super.onDetachedFromWindow()
        stopPulse()
    }
}
