package com.zinccast.app.ui.components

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
import com.zinccast.app.ui.kit.GlassFrame
import com.zinccast.app.ui.kit.GlassMaterial
import com.zinccast.app.ui.kit.Zui
import com.zinccast.app.ui.kit.ZType

/** Everything the Dock can show. Built only from engine state and engine events; nothing is invented. */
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
        /** The file on this phone whose picture is shown. */
        val picture: String? = null,
        /** A channel plays and there are others to step to: previous and next in place of pause and stop. */
        val channel: Boolean = false,
    ) : DockState()
    data class Lost(val tv: String) : DockState()
    /** The engine reported that a cast failed (CastFailed or a failed cast call). */
    data class Failed(val tv: String, val message: String, val canRetry: Boolean) : DockState()
}

/**
 * The one persistent Cast Dock (decision 3): a frosted chip (idle / looking / connecting /
 * connected / disconnected), an error card, or the mini-player while casting. Glass Chrome over
 * a live blur of the screen behind it (solid when Reduce transparency is on or blur is
 * unavailable). Never blocks; no repeated scans.
 */
class CastDockView(context: Context) : FrameLayout(context) {

    var onChipClick: (() -> Unit)? = null
    var onCancelConnecting: (() -> Unit)? = null
    var onOpenRemote: (() -> Unit)? = null
    var onTogglePlay: (() -> Unit)? = null
    var onStop: (() -> Unit)? = null
    /** The next (1) or previous (-1) channel. */
    var onChannel: ((Int) -> Unit)? = null
    var onRetry: (() -> Unit)? = null
    var onDismissError: (() -> Unit)? = null

    var state: DockState = DockState.NoTv
        private set

    /** ≥ 1.3× text: state-first short labels and a stacked error card, so nothing truncates. */
    private val largeText = context.resources.configuration.fontScale >= 1.3f

    // ---------------------------------------------------------- chip
    private val chip = GlassFrame(context, GlassMaterial.CHROME, 24f)
    private val chipRow = Zui.hbox(context)
    private val chipIcon = Zui.icon(context, R.drawable.ic_zinc_tv, 18)
    private val chipSpinner = Zui.spinner(context, 16)
    private val chipLabel = Zui.text(context, ZType.LABEL, value = "Choose a TV", lines = 1)
    private val chipState = Zui.text(context, ZType.LABEL, R.color.zinc_status_warning, "", 1).apply { maxWidth = Zui.dp(context, 120) }
    private val chipTrail = Zui.icon(context, R.drawable.ic_zinc_chevup, 16, R.color.zinc_text_secondary_glass)
    private val chipCancel: TextView

    // ---------------------------------------------------------- error card
    private val error = GlassFrame(context, GlassMaterial.CHROME, 22f)
    private val errorTitle = Zui.text(context, ZType.BODY_STRONG, value = "", lines = 2)
    private val errorBody = Zui.text(context, ZType.META, R.color.zinc_text_secondary_glass, "", 2)
    private val errorRetry: TextView

    // ---------------------------------------------------------- mini-player
    private val mini = GlassFrame(context, GlassMaterial.CHROME, 22f)
    private val miniTitle = Zui.text(context, ZType.BODY_STRONG, value = "", lines = 1)
    private val miniMeta = Zui.text(context, ZType.META, R.color.zinc_text_secondary_glass, "", 1)
    private val miniDot = View(context)
    private val miniArt = ImageView(context).apply { scaleType = ImageView.ScaleType.CENTER_CROP }
    private var artOf: String? = null
    private val miniPlay: ImageView
    private val miniStop: ImageView
    private val miniPrev: ImageView
    private val miniNext: ImageView
    private val miniSpinner: ProgressBar
    private val miniProgress: ProgressBar

    private val playFrame: View

    init {
        clipToPadding = false
        val elev = Zui.dpf(context, 8f)

        // ---------------------------------------------------------- chip
        chipRow.apply {
            setPadding(Zui.dp(context, 16), 0, Zui.dp(context, 8), 0)
            addView(FrameLayout(context).apply {
                addView(chipIcon, LayoutParams(Zui.dp(context, 18), Zui.dp(context, 18), Gravity.CENTER))
                addView(chipSpinner.apply { visibility = GONE }, LayoutParams(Zui.dp(context, 16), Zui.dp(context, 16), Gravity.CENTER))
                layoutParams = Zui.lp(Zui.dp(context, 20), Zui.dp(context, 20)).apply { marginEnd = Zui.dp(context, 10) }
            })
            addView(chipLabel.apply { maxWidth = Zui.dp(context, 220) })
            addView(chipState.apply { setPadding(Zui.dp(context, 6), 0, 0, 0); visibility = GONE })
            addView(chipTrail.apply { (layoutParams as ViewGroup.MarginLayoutParams).marginStart = Zui.dp(context, 8); (layoutParams as ViewGroup.MarginLayoutParams).marginEnd = Zui.dp(context, 8) })
        }
        chipCancel = Zui.secondaryButton(context, "Cancel") { onCancelConnecting?.invoke() }.apply {
            minHeight = Zui.dp(context, 36); minimumHeight = Zui.dp(context, 36)
            setPadding(Zui.dp(context, 14), 0, Zui.dp(context, 14), 0)
            visibility = GONE
            contentDescription = "Cancel connecting"
        }
        chipRow.addView(chipCancel, Zui.lp(ViewGroup.LayoutParams.WRAP_CONTENT, Zui.dp(context, 36)).apply { marginStart = Zui.dp(context, 8) })
        chip.addView(chipRow, LayoutParams(-2, -1))
        chip.elevation = elev
        chip.layoutParams = LayoutParams(LayoutParams.WRAP_CONTENT, Zui.dp(context, 48), Gravity.CENTER_HORIZONTAL or Gravity.BOTTOM)
        Zui.glassPressable(chip, 24f)
        chip.setOnClickListener { onChipClick?.invoke() }
        addView(chip)

        // ---------------------------------------------------------- error card (engine-reported cast failure)
        errorRetry = Zui.secondaryButton(context, "Try again") { onRetry?.invoke() }.apply {
            minHeight = Zui.dp(context, 40); minimumHeight = Zui.dp(context, 40)
            setPadding(Zui.dp(context, 14), 0, Zui.dp(context, 14), 0)
        }
        val dismiss = Zui.iconButton(context, R.drawable.ic_zinc_x, "Dismiss", R.color.zinc_text_secondary_glass) { onDismissError?.invoke() }
        val textCol = Zui.vbox(context).apply {
            addView(errorTitle); addView(errorBody.apply { setPadding(0, Zui.dp(context, 2), 0, 0) })
        }
        val icon = Zui.icon(context, R.drawable.ic_zinc_alert, 20, R.color.zinc_status_danger).apply {
            (layoutParams as LinearLayout.LayoutParams).marginEnd = Zui.dp(context, 12)
        }
        if (!largeText) {
            error.addView(Zui.hbox(context).apply {
                setPadding(Zui.dp(context, 14), Zui.dp(context, 10), Zui.dp(context, 4), Zui.dp(context, 10))
                addView(icon)
                addView(textCol, Zui.lp(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
                addView(errorRetry, Zui.lp(ViewGroup.LayoutParams.WRAP_CONTENT, Zui.dp(context, 40)).apply { marginStart = Zui.dp(context, 8) })
                addView(dismiss)
            }, LayoutParams(-1, -2))
        } else {
            errorTitle.maxLines = 3; errorBody.maxLines = 4
            error.addView(Zui.vbox(context).apply {
                setPadding(Zui.dp(context, 14), Zui.dp(context, 12), Zui.dp(context, 8), Zui.dp(context, 8))
                addView(Zui.hbox(context).apply { gravity = android.view.Gravity.TOP; addView(icon); addView(textCol, Zui.lp(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)) })
                addView(Zui.hbox(context).apply {
                    gravity = android.view.Gravity.END or android.view.Gravity.CENTER_VERTICAL
                    addView(errorRetry, Zui.lp(ViewGroup.LayoutParams.WRAP_CONTENT, Zui.dp(context, 48)))
                    addView(dismiss)
                }, Zui.lp().apply { topMargin = Zui.dp(context, 8) })
            }, LayoutParams(-1, -2))
        }
        error.elevation = elev
        error.layoutParams = LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT, Gravity.BOTTOM)
        error.accessibilityLiveRegion = ACCESSIBILITY_LIVE_REGION_ASSERTIVE
        error.visibility = GONE
        addView(error)

        // ---------------------------------------------------------- mini-player
        val col = Zui.vbox(context)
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
            addView(miniArt, LayoutParams(-1, -1))
            clipToOutline = true
            importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
        })
        row.addView(Zui.vbox(context).apply {
            layoutParams = Zui.lp(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            addView(miniTitle)
            addView(Zui.hbox(context).apply {
                setPadding(0, Zui.dp(context, 2), 0, 0)
                addView(miniDot.apply { layoutParams = Zui.lp(Zui.dp(context, 6), Zui.dp(context, 6)).apply { marginEnd = Zui.dp(context, 6) } })
                addView(miniMeta, Zui.lp(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            })
        })
        val playFrame = FrameLayout(context).apply { layoutParams = Zui.lp(Zui.dp(context, 48), Zui.dp(context, 48)) }
        miniPlay = Zui.iconButton(context, R.drawable.ic_zinc_pause, "Pause", R.color.zinc_text_primary) { onTogglePlay?.invoke() }
        playFrame.addView(miniPlay, LayoutParams(Zui.dp(context, 48), Zui.dp(context, 48)))
        miniSpinner = Zui.spinner(context, 22).apply { layoutParams = LayoutParams(Zui.dp(context, 22), Zui.dp(context, 22), Gravity.CENTER); visibility = GONE }
        playFrame.addView(miniSpinner)
        row.addView(playFrame)
        miniStop = Zui.iconButton(context, R.drawable.ic_zinc_stop, "Stop casting", R.color.zinc_text_secondary_glass) { onStop?.invoke() }
        row.addView(miniStop)
        miniPrev = Zui.iconButton(context, R.drawable.ic_zinc_prev, "Previous channel", R.color.zinc_text_primary) { onChannel?.invoke(-1) }
        miniNext = Zui.iconButton(context, R.drawable.ic_zinc_next, "Next channel", R.color.zinc_text_primary) { onChannel?.invoke(1) }
        row.addView(miniPrev); row.addView(miniNext)
        this.playFrame = playFrame
        col.addView(row)
        miniProgress = ProgressBar(context, null, android.R.attr.progressBarStyleHorizontal).apply {
            max = 1000
            progressTintList = android.content.res.ColorStateList.valueOf(context.getColor(R.color.zinc_accent))
            progressBackgroundTintList = android.content.res.ColorStateList.valueOf(context.getColor(R.color.zinc_track))
            layoutParams = Zui.lp(h = Zui.dp(context, 2)).apply { marginStart = Zui.dp(context, 14); marginEnd = Zui.dp(context, 14); bottomMargin = Zui.dp(context, 2) }
            importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
        }
        col.addView(miniProgress)
        mini.addView(col, LayoutParams(-1, -1))
        mini.elevation = elev
        mini.layoutParams = LayoutParams(LayoutParams.MATCH_PARENT, Zui.dp(context, 68), Gravity.BOTTOM)
        mini.visibility = GONE
        Zui.glassPressable(mini, 22f, swell = 1.012f)
        mini.setOnClickListener { onOpenRemote?.invoke() }
        addView(mini)
        render(DockState.NoTv)
    }

    /** The view whose pixels are frosted behind the Dock (the screen content). */
    fun setBackdrop(v: View?) { chip.setBackdrop(v); mini.setBackdrop(v); error.setBackdrop(v) }

    fun refreshGlass() { chip.refreshMode(); mini.refreshMode(); error.refreshMode() }

    fun render(s: DockState) {
        state = s
        val ctx = context
        chipCancel.visibility = GONE
        chipState.visibility = GONE
        chipTrail.visibility = VISIBLE
        chipSpinner.visibility = GONE
        chipIcon.visibility = VISIBLE
        chipIcon.setImageResource(R.drawable.ic_zinc_tv)
        chipLabel.setTextColor(ctx.getColor(R.color.zinc_text_primary))
        chipLabel.maxWidth = Zui.dp(ctx, 220)
        if (s is DockState.Casting && !s.asChip) { show(mini); showMini(s); return }
        if (s is DockState.Failed) { show(error); showError(s); return }
        show(chip)
        when (s) {
            DockState.NoTv -> {
                chipIcon.setColorFilter(ctx.getColor(R.color.zinc_text_icon)); chipLabel.text = "Choose a TV"
                chip.contentDescription = "Cast. No TV chosen. Choose a TV"
            }
            DockState.Looking -> {
                spin(); chipLabel.text = "Looking for TVs…"
                chip.contentDescription = "Cast. Looking for TVs"
            }
            is DockState.Connecting -> {
                // Cancel must always fit: one label ("Connecting to …", ellipsised) + Cancel.
                spin(); chipLabel.text = if (largeText) "Connecting…" else "Connecting to ${s.tv}"
                chipLabel.maxWidth = Zui.dp(ctx, 170)
                chipTrail.visibility = GONE; chipCancel.visibility = VISIBLE
                chip.contentDescription = "Cast. Connecting to ${s.tv}"
            }
            is DockState.Connected -> {
                chipIcon.setColorFilter(ctx.getColor(R.color.zinc_accent)); chipLabel.text = s.tv
                chip.contentDescription = "Cast. ${s.tv}, connected. Choose or switch TV"
            }
            is DockState.Casting -> {
                chipIcon.setColorFilter(ctx.getColor(R.color.zinc_accent)); chipLabel.text = s.tv
                chipState.text = if (s.playing) "Playing" else "Paused"
                chipState.setTextColor(ctx.getColor(R.color.zinc_text_secondary_glass)); chipState.visibility = VISIBLE
                chip.contentDescription = "Cast. ${s.tv}, ${if (s.playing) "playing" else "paused"}. Open cast controls"
            }
            is DockState.Lost -> {
                // State first (it's what matters), the TV name after it and ellipsised if needed.
                chipIcon.setImageResource(R.drawable.ic_zinc_wifioff)
                chipIcon.setColorFilter(ctx.getColor(R.color.zinc_status_warning))
                chipLabel.text = "Disconnected"; chipLabel.setTextColor(ctx.getColor(R.color.zinc_status_warning))
                chipState.text = s.tv; chipState.setTextColor(ctx.getColor(R.color.zinc_text_secondary_glass))
                chipState.visibility = if (largeText) GONE else VISIBLE
                chip.contentDescription = "Cast. ${s.tv} disconnected. Open cast controls"
            }
            is DockState.Casting, is DockState.Failed -> Unit
        }
        ViewCompat.replaceAccessibilityAction(chip, androidx.core.view.accessibility.AccessibilityNodeInfoCompat.AccessibilityActionCompat.ACTION_CLICK,
            when (s) { DockState.NoTv, DockState.Looking, is DockState.Connected -> "Choose a TV"; else -> "Open cast controls" }, null)
    }

    private fun show(v: View) {
        chip.visibility = if (v === chip) VISIBLE else GONE
        mini.visibility = if (v === mini) VISIBLE else GONE
        error.visibility = if (v === error) VISIBLE else GONE
    }

    /** Looking / connecting: a small spinner; under reduced motion the static icon (the words carry the state). */
    private fun spin() {
        if (ZincMotion.reduced(context)) { chipIcon.setColorFilter(context.getColor(R.color.zinc_accent)); return }
        chipIcon.visibility = INVISIBLE; chipSpinner.visibility = VISIBLE
    }

    private fun showError(s: DockState.Failed) {
        errorTitle.text = "Couldn't play on ${s.tv}"
        errorBody.text = s.message
        errorRetry.visibility = if (s.canRetry) VISIBLE else GONE
        error.contentDescription = "Couldn't play on ${s.tv}. ${s.message}"
    }

    private fun showMini(s: DockState.Casting) {
        miniTitle.text = s.title
        if (s.picture != artOf) { artOf = s.picture; VideoThumbs.into(miniArt, s.picture) }
        playFrame.visibility = if (s.channel) GONE else VISIBLE
        miniStop.visibility = playFrame.visibility
        miniPrev.visibility = if (s.channel) VISIBLE else GONE
        miniNext.visibility = miniPrev.visibility
        val ctx = context
        miniMeta.text = when {
            s.buffering -> "Buffering on ${s.tv}…"
            s.playing -> "Playing on ${s.tv}"
            else -> "Paused on ${s.tv}"
        }
        miniDot.background = Zui.rounded(ctx, ctx.getColor(when {
            s.buffering -> R.color.zinc_text_secondary_glass
            s.playing -> R.color.zinc_accent
            else -> R.color.zinc_status_warning
        }), 3f)
        miniSpinner.visibility = if (s.buffering) VISIBLE else GONE
        miniPlay.visibility = if (s.buffering) INVISIBLE else VISIBLE
        miniPlay.setImageResource(if (s.playing) R.drawable.ic_zinc_pause else R.drawable.ic_zinc_play)
        miniPlay.contentDescription = if (s.playing) "Pause" else "Play"
        miniProgress.visibility = if (s.progress != null) VISIBLE else INVISIBLE
        s.progress?.let { miniProgress.progress = (it.coerceIn(0f, 1f) * 1000).toInt() }
        mini.contentDescription = "Now casting ${s.title}. ${miniMeta.text}. Open remote"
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

    /** Height of what is visible, for the nav trigger anchor. */
    fun visibleTopInParent(): Float = top + when {
        mini.visibility == VISIBLE -> mini.top.toFloat()
        error.visibility == VISIBLE -> error.top.toFloat()
        else -> chip.top.toFloat()
    }
}
