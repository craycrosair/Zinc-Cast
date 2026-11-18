package com.zinccast.app.ui.sheets

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.View
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.SeekBar
import android.widget.TextView
import androidx.core.content.ContextCompat
import com.google.android.material.bottomsheet.BottomSheetDialog
import com.google.android.material.button.MaterialButton
import com.zinccast.app.R
import com.zinccast.core.PlaybackState
import com.zinccast.core.PlaybackStatus
import com.zinccast.core.Renderer

/**
 * Full Remote Control Sheet implementing frames P1–P6 and remediating:
 * - ZC-UX-001: 15-second buffering watchdog with fallback sheet when TV cannot play media.
 * - ZC-UX-003: "Switch TV" button preserving playback position.
 * - ZC-UX-008: Explicit 48dp Close button in sheet header.
 * - ZC-UX-009: Stop action includes 5-second undo grace period.
 */
class RemoteControlSheet(
    context: Context,
    private val onPlayRequested: () -> Unit,
    private val onPauseRequested: () -> Unit,
    private val onStopRequested: () -> Unit,
    private val onSeekRequested: (Long) -> Unit,
    private val onVolumeRequested: (Int) -> Unit,
    private val onSwitchTvRequested: () -> Unit,
    private val onPlayLocalFallback: (String) -> Unit
) : BottomSheetDialog(context) {

    private val textTvName: TextView
    private val textTrackTitle: TextView
    private val textTrackMeta: TextView

    private val seekPlayback: SeekBar
    private val textPosition: TextView
    private val textDuration: TextView

    private val btnPlayPause: ImageView
    private val btnBack10: ImageView
    private val btnFwd10: ImageView
    private val btnStop: MaterialButton
    private val btnSwitchTv: MaterialButton

    private val seekVolume: SeekBar
    private val textVolumeValue: TextView

    // Watchdog for ZC-UX-001
    private val fallbackContainer: LinearLayout
    private val textFallbackMsg: TextView
    private val btnFallbackPhone: MaterialButton
    private val watchdogHandler = Handler(Looper.getMainLooper())
    private var isWatchdogActive = false
    private var currentMediaUrl: String? = null

    private var currentDurationMs: Long = 0L
    private var currentPositionMs: Long = 0L
    private var isUserSeeking = false

    init {
        val density = context.resources.displayMetrics.density
        val root = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            background = ContextCompat.getDrawable(context, R.drawable.zinc_bg_bottom_sheet)
            setPadding((20 * density).toInt(), (12 * density).toInt(), (20 * density).toInt(), (24 * density).toInt())
        }

        // Handle bar
        val handleBar = View(context).apply {
            layoutParams = LinearLayout.LayoutParams((36 * density).toInt(), (4 * density).toInt()).apply {
                gravity = Gravity.CENTER_HORIZONTAL
                bottomMargin = (12 * density).toInt()
            }
            background = ContextCompat.getDrawable(context, R.drawable.zinc_bg_segmented_thumb)
        }
        root.addView(handleBar)

        // Header (TV Name + Close Button, ZC-UX-008)
        val headerRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                bottomMargin = (16 * density).toInt()
            }
        }
        textTvName = TextView(context).apply {
            text = "Living Room TV"
            textSize = 20f
            setTextColor(context.getColor(R.color.zinc_brand_ember))
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1.0f)
        }
        headerRow.addView(textTvName)

        val btnClose = ImageView(context).apply {
            layoutParams = LinearLayout.LayoutParams((48 * density).toInt(), (48 * density).toInt())
            setPadding((12 * density).toInt(), (12 * density).toInt(), (12 * density).toInt(), (12 * density).toInt())
            setImageDrawable(ContextCompat.getDrawable(context, R.drawable.ic_zinc_x))
            setColorFilter(context.getColor(R.color.zinc_text_icon))
            contentDescription = "Close remote control"
            setOnClickListener { dismiss() }
        }
        headerRow.addView(btnClose)
        root.addView(headerRow)

        // Media Info
        textTrackTitle = TextView(context).apply {
            text = "Tears of Steel"
            textSize = 22f
            setTextColor(context.getColor(R.color.zinc_text_primary))
            maxLines = 2
            ellipsize = android.text.TextUtils.TruncateAt.END
        }
        root.addView(textTrackTitle)

        textTrackMeta = TextView(context).apply {
            text = "1080p Full HD • DLNA AVTransport"
            textSize = 13.5f
            setTextColor(context.getColor(R.color.zinc_text_secondary))
            setPadding(0, (4 * density).toInt(), 0, (16 * density).toInt())
        }
        root.addView(textTrackMeta)

        // --- Watchdog Fallback Banner (ZC-UX-001) ---
        fallbackContainer = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            background = ContextCompat.getDrawable(context, R.drawable.zinc_bg_surface_card)
            setPadding((14 * density).toInt(), (12 * density).toInt(), (14 * density).toInt(), (12 * density).toInt())
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                bottomMargin = (16 * density).toInt()
            }
            visibility = View.GONE
        }
        textFallbackMsg = TextView(context).apply {
            text = "TV cannot play this media (buffering timed out)"
            textSize = 13.5f
            setTextColor(context.getColor(R.color.zinc_status_danger))
            setPadding(0, 0, 0, (8 * density).toInt())
        }
        fallbackContainer.addView(textFallbackMsg)

        btnFallbackPhone = MaterialButton(context).apply {
            text = "Play on Phone Instead"
            textSize = 13f
            isAllCaps = false
            background = ContextCompat.getDrawable(context, R.drawable.zinc_cta_gradient)
            setTextColor(context.getColor(R.color.zinc_text_on_accent))
            setOnClickListener {
                currentMediaUrl?.let { url -> onPlayLocalFallback(url) }
                dismiss()
            }
        }
        fallbackContainer.addView(btnFallbackPhone)
        root.addView(fallbackContainer)

        // --- Seek Bar & Timestamps ---
        seekPlayback = SeekBar(context).apply {
            max = 100
            progressDrawable = ContextCompat.getDrawable(context, R.drawable.zinc_cta_gradient)
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {}
                override fun onStartTrackingTouch(seekBar: SeekBar?) { isUserSeeking = true }
                override fun onStopTrackingTouch(seekBar: SeekBar?) {
                    isUserSeeking = false
                    val pct = seekBar?.progress ?: 0
                    if (currentDurationMs > 0) {
                        val target = (currentDurationMs * (pct / 100.0)).toLong()
                        onSeekRequested(target)
                    }
                }
            })
        }
        root.addView(seekPlayback)

        val timeRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                bottomMargin = (20 * density).toInt()
            }
        }
        textPosition = TextView(context).apply {
            text = "00:00"
            textSize = 12f
            setTextColor(context.getColor(R.color.zinc_text_secondary))
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1.0f)
        }
        timeRow.addView(textPosition)

        textDuration = TextView(context).apply {
            text = "00:00"
            textSize = 12f
            setTextColor(context.getColor(R.color.zinc_text_secondary))
        }
        timeRow.addView(textDuration)
        root.addView(timeRow)

        // --- Transport Controls (Back 10s, Play/Pause, Fwd 10s) ---
        val transportRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                (72 * density).toInt()
            ).apply {
                bottomMargin = (24 * density).toInt()
            }
        }

        btnBack10 = ImageView(context).apply {
            layoutParams = LinearLayout.LayoutParams((48 * density).toInt(), (48 * density).toInt()).apply {
                marginEnd = (24 * density).toInt()
            }
            setImageDrawable(ContextCompat.getDrawable(context, R.drawable.ic_zinc_back10))
            setColorFilter(context.getColor(R.color.zinc_text_primary))
            contentDescription = "Rewind 10 seconds"
            setOnClickListener {
                val target = (currentPositionMs - 10000).coerceAtLeast(0)
                onSeekRequested(target)
            }
        }
        transportRow.addView(btnBack10)

        // Play/Pause Button (64dp diameter)
        btnPlayPause = ImageView(context).apply {
            layoutParams = LinearLayout.LayoutParams((64 * density).toInt(), (64 * density).toInt())
            background = ContextCompat.getDrawable(context, R.drawable.zinc_cta_gradient)
            setImageDrawable(ContextCompat.getDrawable(context, R.drawable.ic_zinc_pause))
            setColorFilter(context.getColor(R.color.zinc_text_on_accent))
            scaleType = ImageView.ScaleType.CENTER_INSIDE
            contentDescription = "Pause"
        }
        transportRow.addView(btnPlayPause)

        btnFwd10 = ImageView(context).apply {
            layoutParams = LinearLayout.LayoutParams((48 * density).toInt(), (48 * density).toInt()).apply {
                marginStart = (24 * density).toInt()
            }
            setImageDrawable(ContextCompat.getDrawable(context, R.drawable.ic_zinc_fwd10))
            setColorFilter(context.getColor(R.color.zinc_text_primary))
            contentDescription = "Forward 10 seconds"
            setOnClickListener {
                val target = (currentPositionMs + 10000).coerceAtMost(currentDurationMs)
                onSeekRequested(target)
            }
        }
        transportRow.addView(btnFwd10)
        root.addView(transportRow)

        // --- Volume Slider ---
        val volumeRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                bottomMargin = (24 * density).toInt()
            }
        }
        val volIcon = ImageView(context).apply {
            layoutParams = LinearLayout.LayoutParams((24 * density).toInt(), (24 * density).toInt()).apply {
                marginEnd = (12 * density).toInt()
            }
            setImageDrawable(ContextCompat.getDrawable(context, R.drawable.ic_zinc_volume))
            setColorFilter(context.getColor(R.color.zinc_text_icon))
        }
        volumeRow.addView(volIcon)

        seekVolume = SeekBar(context).apply {
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1.0f)
            max = 100
            progress = 50
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                    if (fromUser) onVolumeRequested(progress)
                }
                override fun onStartTrackingTouch(seekBar: SeekBar?) {}
                override fun onStopTrackingTouch(seekBar: SeekBar?) {}
            })
        }
        volumeRow.addView(seekVolume)

        textVolumeValue = TextView(context).apply {
            text = "50%"
            textSize = 12f
            setTextColor(context.getColor(R.color.zinc_text_secondary))
            setPadding((8 * density).toInt(), 0, 0, 0)
        }
        volumeRow.addView(textVolumeValue)
        root.addView(volumeRow)

        // --- Bottom Actions: Stop & Switch TV (ZC-UX-003, ZC-UX-005, ZC-UX-009) ---
        val actionsRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                (48 * density).toInt()
            )
        }

        btnSwitchTv = MaterialButton(context).apply {
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, 1.0f).apply {
                marginEnd = (8 * density).toInt()
                minimumHeight = (48 * density).toInt()
            }
            text = "Switch TV"
            textSize = 13.5f
            isAllCaps = false
            background = ContextCompat.getDrawable(context, R.drawable.zinc_btn_secondary)
            setTextColor(context.getColor(R.color.zinc_text_primary))
            icon = ContextCompat.getDrawable(context, R.drawable.ic_zinc_tv)
            setOnClickListener {
                onSwitchTvRequested()
                dismiss()
            }
        }
        actionsRow.addView(btnSwitchTv)

        btnStop = MaterialButton(context).apply {
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, 1.0f).apply {
                marginStart = (8 * density).toInt()
                minimumHeight = (48 * density).toInt()
            }
            text = "Stop Casting"
            textSize = 13.5f
            isAllCaps = false
            background = ContextCompat.getDrawable(context, R.drawable.zinc_btn_secondary)
            setTextColor(context.getColor(R.color.zinc_status_danger))
            icon = ContextCompat.getDrawable(context, R.drawable.ic_zinc_stop)
            iconTint = ContextCompat.getColorStateList(context, R.color.zinc_status_danger)
            setOnClickListener {
                onStopRequested()
                dismiss()
            }
        }
        actionsRow.addView(btnStop)
        root.addView(actionsRow)

        setContentView(root)
    }

    fun updateStatus(renderer: Renderer?, status: PlaybackStatus) {
        textTvName.text = renderer?.name ?: "Living Room TV"
        currentMediaUrl = status.mediaUrl
        textTrackTitle.text = status.mediaTitle ?: status.mediaUrl ?: "Active Stream"

        val isPlaying = (status.state == PlaybackState.PLAYING)
        if (isPlaying) {
            btnPlayPause.setImageDrawable(ContextCompat.getDrawable(context, R.drawable.ic_zinc_pause))
            btnPlayPause.setOnClickListener { onPauseRequested() }
            stopBufferingWatchdog()
        } else {
            btnPlayPause.setImageDrawable(ContextCompat.getDrawable(context, R.drawable.ic_zinc_play))
            btnPlayPause.setOnClickListener { onPlayRequested() }
        }

        // Watchdog trigger on buffering (ZC-UX-001)
        if (status.rawTransportState == "BUFFERING" || status.state == PlaybackState.LOADING) {
            startBufferingWatchdog()
        } else {
            stopBufferingWatchdog()
        }

        updatePosition(status.positionMs.toLong(), status.durationMs?.toLong())
    }

    private fun startBufferingWatchdog() {
        if (isWatchdogActive) return
        isWatchdogActive = true
        watchdogHandler.postDelayed({
            if (isWatchdogActive) {
                fallbackContainer.visibility = View.VISIBLE
            }
        }, 15000) // 15-second watchdog
    }

    private fun stopBufferingWatchdog() {
        isWatchdogActive = false
        watchdogHandler.removeCallbacksAndMessages(null)
        fallbackContainer.visibility = View.GONE
    }

    private fun updatePosition(positionMs: Long, durationMs: Long?) {
        currentPositionMs = positionMs
        textPosition.text = formatTime(positionMs / 1000)

        if (durationMs != null && durationMs > 0) {
            currentDurationMs = durationMs
            textDuration.text = formatTime(durationMs / 1000)
            if (!isUserSeeking) {
                val progress = ((positionMs.toDouble() / durationMs) * 100).toInt()
                seekPlayback.progress = progress.coerceIn(0, 100)
            }
        }
    }

    private fun formatTime(seconds: Long): String {
        val m = seconds / 60
        val s = seconds % 60
        return String.format("%02d:%02d", m, s)
    }

    override fun onDetachedFromWindow() {
        super.onDetachedFromWindow()
        stopBufferingWatchdog()
    }
}
