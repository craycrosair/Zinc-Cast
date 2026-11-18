package com.zinccast.app.ui.components

import android.animation.ObjectAnimator
import android.animation.ValueAnimator
import android.content.Context
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import androidx.core.view.ViewCompat
import com.zinccast.app.R
import com.zinccast.app.core.ZincMotion
import com.zinccast.app.ui.kit.Zui
import com.zinccast.app.ui.kit.ZType

/** Everything the Dock can show. Built only from engine state; nothing is invented. */
sealed class DockState {
    data object NoTv : DockState()
    data object Looking : DockState()
    data class Connecting(val tv: String) : DockState()
    data class Connected(val tv: String) : DockState()
    data class Casting(
        val title: String,
        val tv: String,
        val playing: Boolean,
        val buffering: Boolean,
        val progress: Float?,
        val asChip: Boolean,
    ) : DockState()
    data class Lost(val tv: String) : DockState()
}

/**
 * The one persistent Cast Dock (decision 3, CastDock README): chip (idle / looking / connecting /
 * connected / disconnected) or mini-player while casting. Never blocks; no repeated scans.
 */
class CastDockView(context: Context) : FrameLayout(context) {

    var onChipClick: (() -> Unit)? = null
    var onCancelConnecting: (() -> Unit)? = null
    var onOpenRemote: (() -> Unit)? = null
    var onTogglePlay: (() -> Unit)? = null
    var onStop: (() -> Unit)? = null

    var state: DockState = DockState.NoTv
        private set

    private val chip = Zui.hbox(context)
    private val chipIcon = Zui.icon(context, R.drawable.ic_zinc_tv, 18)
    private val chipLabel = Zui.text(context, ZType.LABEL, value = "Choose a TV", lines = 1)
    private val chipSeam = Zui.text(context, ZType.LABEL, R.color.zinc_accent, "/")
    private val chipTrail = Zui.icon(context, R.drawable.ic_zinc_chevup, 16, R.color.zinc_text_secondary)
    private val chipCancel: TextView

    private val mini = Zui.vbox(context)
    private val miniTitle = Zui.text(context, ZType.BODY_STRONG, value = "", lines = 1)
    private val miniMeta = Zui.text(context, ZType.META, R.color.zinc_accent, "", 1)
    private val miniPlay: ImageView
    private val miniSpinner: ProgressBar
    private val miniProgress: ProgressBar
    private var pulse: ObjectAnimator? = null

    init {
        clipToPadding = false
        // ---------------------------------------------------------- chip
        chip.apply {
            background = Zui.surface(context, R.color.zinc_surface_raised, Zui.R_2XL, R.color.zinc_line_field)
            elevation = Zui.dpf(context, 8f)
            minimumHeight = Zui.dp(context, 44)
            setPadding(Zui.dp(context, 14), 0, Zui.dp(context, 10), 0)
            layoutParams = LayoutParams(LayoutParams.WRAP_CONTENT, Zui.dp(context, 44), Gravity.CENTER_HORIZONTAL or Gravity.BOTTOM)
            addView(chipIcon.apply { (layoutParams as ViewGroup.MarginLayoutParams).marginEnd = Zui.dp(context, 8) })
            addView(chipLabel.apply { maxWidth = Zui.dp(context, 200) })
            addView(chipSeam.apply { setPadding(Zui.dp(context, 6), 0, 0, 0); visibility = GONE })
            addView(chipTrail.apply { (layoutParams as ViewGroup.MarginLayoutParams).marginStart = Zui.dp(context, 6) })
            Zui.pressable(this, Zui.R_2XL)
            setOnClickListener { onChipClick?.invoke() }
        }
        chipCancel = Zui.ghostButton(context, "Cancel", null, R.color.zinc_text_secondary) { onCancelConnecting?.invoke() }.apply {
            minHeight = Zui.dp(context, 44); visibility = GONE
        }
        chip.addView(chipCancel)
        addView(chip)

        // ---------------------------------------------------------- mini-player
        mini.apply {
            background = Zui.surface(context, R.color.zinc_surface_raised, Zui.R_2XL, R.color.zinc_line_field)
            elevation = Zui.dpf(context, 10f)
            clipToOutline = true
            layoutParams = LayoutParams(LayoutParams.MATCH_PARENT, Zui.dp(context, 64), Gravity.BOTTOM)
            visibility = GONE
        }
        val row = Zui.hbox(context).apply {
            layoutParams = Zui.lp(h = 0, weight = 1f)
            setPadding(Zui.dp(context, 10), 0, Zui.dp(context, 4), 0)
        }
        row.addView(FrameLayout(context).apply {
            background = Zui.surface(context, R.color.zinc_surface_control, Zui.R_SM)
            layoutParams = Zui.lp(Zui.dp(context, 44), Zui.dp(context, 44)).apply { marginEnd = Zui.dp(context, 12) }
            addView(Zui.icon(context, R.drawable.ic_zinc_tv, 20, R.color.zinc_accent).apply {
                layoutParams = LayoutParams(Zui.dp(context, 20), Zui.dp(context, 20), Gravity.CENTER)
            })
        })
        row.addView(Zui.vbox(context).apply {
            layoutParams = Zui.lp(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            addView(miniTitle); addView(miniMeta.apply { setPadding(0, Zui.dp(context, 2), 0, 0) })
        })
        val playFrame = FrameLayout(context).apply { layoutParams = Zui.lp(Zui.dp(context, 48), Zui.dp(context, 48)) }
        miniPlay = Zui.iconButton(context, R.drawable.ic_zinc_pause, "Pause", R.color.zinc_text_primary) { onTogglePlay?.invoke() }
        playFrame.addView(miniPlay, LayoutParams(Zui.dp(context, 48), Zui.dp(context, 48)))
        miniSpinner = ProgressBar(context).apply {
            isIndeterminate = true
            indeterminateTintList = android.content.res.ColorStateList.valueOf(context.getColor(R.color.zinc_accent))
            layoutParams = LayoutParams(Zui.dp(context, 22), Zui.dp(context, 22), Gravity.CENTER)
            visibility = GONE
            importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
        }
        playFrame.addView(miniSpinner)
        row.addView(playFrame)
        row.addView(Zui.iconButton(context, R.drawable.ic_zinc_stop, "Stop casting", R.color.zinc_text_secondary) { onStop?.invoke() })
        mini.addView(row)
        miniProgress = ProgressBar(context, null, android.R.attr.progressBarStyleHorizontal).apply {
            max = 1000
            progressTintList = android.content.res.ColorStateList.valueOf(context.getColor(R.color.zinc_accent))
            progressBackgroundTintList = android.content.res.ColorStateList.valueOf(context.getColor(R.color.zinc_track))
            layoutParams = Zui.lp(h = Zui.dp(context, 2))
            importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
        }
        mini.addView(miniProgress)
        Zui.pressable(mini, Zui.R_2XL)
        mini.setOnClickListener { onOpenRemote?.invoke() }
        addView(mini)
        render(DockState.NoTv)
    }

    fun render(s: DockState) {
        state = s
        val ctx = context
        stopPulse()
        chipCancel.visibility = GONE
        chipSeam.visibility = GONE
        chipTrail.visibility = VISIBLE
        chipLabel.setTextColor(ctx.getColor(R.color.zinc_text_primary))
        when (s) {
            is DockState.Casting -> if (!s.asChip) { showMini(s); return }
            else -> Unit
        }
        mini.visibility = GONE
        chip.visibility = VISIBLE
        when (s) {
            DockState.NoTv -> {
                chipIcon.setColorFilter(ctx.getColor(R.color.zinc_text_icon)); chipLabel.text = "Choose a TV"
                chip.contentDescription = "Cast. No TV chosen. Choose a TV"
            }
            DockState.Looking -> {
                chipIcon.setColorFilter(ctx.getColor(R.color.zinc_accent)); chipLabel.text = "Looking for TVs…"
                chip.contentDescription = "Cast. Looking for TVs"
                startPulse()
            }
            is DockState.Connecting -> {
                chipIcon.setColorFilter(ctx.getColor(R.color.zinc_accent)); chipLabel.text = "Connecting…"
                chipTrail.visibility = GONE; chipCancel.visibility = VISIBLE
                chip.contentDescription = "Cast. Connecting to ${s.tv}"
                startPulse()
            }
            is DockState.Connected -> {
                chipIcon.setColorFilter(ctx.getColor(R.color.zinc_accent)); chipLabel.text = s.tv
                chip.contentDescription = "Cast. ${s.tv}, connected. Choose or switch TV"
            }
            is DockState.Casting -> {
                chipIcon.setColorFilter(ctx.getColor(R.color.zinc_accent)); chipLabel.text = s.tv
                chipSeam.visibility = VISIBLE
                chip.contentDescription = "Cast. ${s.tv}, ${if (s.playing) "playing" else "paused"}. Open cast controls"
            }
            is DockState.Lost -> {
                chipIcon.setColorFilter(ctx.getColor(R.color.zinc_status_warning)); chipLabel.text = "Disconnected"
                chipLabel.setTextColor(ctx.getColor(R.color.zinc_status_warning))
                chip.contentDescription = "Cast. ${s.tv} disconnected. Open cast controls"
            }
        }
        ViewCompat.replaceAccessibilityAction(chip, androidx.core.view.accessibility.AccessibilityNodeInfoCompat.AccessibilityActionCompat.ACTION_CLICK,
            when (s) { DockState.NoTv, DockState.Looking, is DockState.Connected -> "Choose a TV"; else -> "Open cast controls" }, null)
    }

    private fun showMini(s: DockState.Casting) {
        chip.visibility = GONE
        mini.visibility = VISIBLE
        miniTitle.text = s.title
        miniMeta.text = when {
            s.buffering -> "Buffering on ${s.tv}…"
            s.playing -> "/ ${s.tv}"
            else -> "Paused · ${s.tv}"
        }
        miniMeta.setTextColor(context.getColor(if (s.playing || s.buffering) R.color.zinc_accent else R.color.zinc_status_warning))
        miniSpinner.visibility = if (s.buffering) VISIBLE else GONE
        miniPlay.visibility = if (s.buffering) INVISIBLE else VISIBLE
        miniPlay.setImageResource(if (s.playing) R.drawable.ic_zinc_pause else R.drawable.ic_zinc_play)
        miniPlay.contentDescription = if (s.playing) "Pause" else "Play"
        miniProgress.visibility = if (s.progress != null) VISIBLE else INVISIBLE
        s.progress?.let { miniProgress.progress = (it.coerceIn(0f, 1f) * 1000).toInt() }
        mini.contentDescription = "Now casting ${s.title} on ${s.tv}. Open remote"
    }

    /** Landscape / tablet: the chip sits at the bottom trailing corner (R1). */
    fun setTrailing(trailing: Boolean) {
        (chip.layoutParams as LayoutParams).gravity = Gravity.BOTTOM or if (trailing) Gravity.END else Gravity.CENTER_HORIZONTAL
        chip.requestLayout()
    }

    fun updateProgress(fraction: Float?) {
        if (fraction == null) return
        miniProgress.progress = (fraction.coerceIn(0f, 1f) * 1000).toInt()
        miniProgress.visibility = VISIBLE
    }

    /** Discovery pulse (2 s period). Static under reduced motion — the words carry the state. */
    private fun startPulse() {
        if (ZincMotion.reduced(context)) return
        pulse = ObjectAnimator.ofFloat(chipIcon, View.ALPHA, 1f, 0.35f, 1f).apply {
            duration = 2000; repeatCount = ValueAnimator.INFINITE; start()
        }
    }

    private fun stopPulse() { pulse?.cancel(); pulse = null; chipIcon.alpha = 1f }

    override fun onDetachedFromWindow() { super.onDetachedFromWindow(); stopPulse() }

    /** Height of what is visible, for the nav trigger anchor. */
    fun visibleTopInParent(): Float = top + if (mini.visibility == VISIBLE) mini.top.toFloat() else chip.top.toFloat()
}
