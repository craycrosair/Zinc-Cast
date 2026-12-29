package com.zinccast.app.ui.components

import android.content.Context
import android.graphics.drawable.ClipDrawable
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.LayerDrawable
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import com.zinccast.app.R
import com.zinccast.app.core.LiveChannel
import com.zinccast.app.ui.kit.Zui
import com.zinccast.app.ui.kit.ZType

/** A video's picture with its length and how far it was watched. */
class VideoPicture(context: Context, radiusDp: Float = Zui.R_LG) : FrameLayout(context) {
    val art = ImageView(context).apply { scaleType = ImageView.ScaleType.CENTER_CROP }
    private val length: TextView = Zui.text(context, ZType.NUMERIC, R.color.zinc_on_media).apply {
        background = Zui.rounded(context, context.getColor(R.color.zinc_media_scrim), Zui.R_XS)
        setPadding(Zui.dp(context, 6), Zui.dp(context, 2), Zui.dp(context, 6), Zui.dp(context, 2))
    }
    private val watched = ProgressBar(context, null, android.R.attr.progressBarStyleHorizontal).apply {
        max = 1_000
        progressDrawable = LayerDrawable(arrayOf(
            ColorDrawable(context.getColor(R.color.zinc_media_scrim)),
            ClipDrawable(ColorDrawable(context.getColor(R.color.zinc_accent)), Gravity.START, ClipDrawable.HORIZONTAL),
        )).apply { setId(0, android.R.id.background); setId(1, android.R.id.progress) }
    }

    init {
        background = Zui.surface(context, R.color.zinc_surface_tile, radiusDp, R.color.zinc_line_field)
        clipToOutline = true
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
        addView(Zui.icon(context, R.drawable.ic_zinc_play, 22), LayoutParams(Zui.dp(context, 22), Zui.dp(context, 22), Gravity.CENTER))
        addView(art, LayoutParams(-1, -1))
        addView(length, LayoutParams(-2, -2, Gravity.BOTTOM or Gravity.END).apply { setMargins(0, 0, Zui.dp(context, 6), Zui.dp(context, 7)) })
        addView(watched, LayoutParams(-1, Zui.dp(context, 3), Gravity.BOTTOM))
        show(0, null)
    }

    fun show(durationMs: Long, fraction: Float?) {
        length.text = Zui.formatTime(durationMs)
        length.visibility = if (durationMs > 0) VISIBLE else GONE
        watched.progress = ((fraction ?: 0f) * 1_000).toInt()
        watched.visibility = if (fraction != null && fraction > 0f) VISIBLE else GONE
    }
}

/** A channel as a tile: its letters, its name, and what is on now when the guide says so. */
class ChannelTile(context: Context) : LinearLayout(context) {
    private val letters = Zui.text(context, ZType.TITLE_S, R.color.zinc_text_primary, "", 1)
    private val name = Zui.text(context, ZType.META, R.color.zinc_text_primary, "", 2)
    private val now = Zui.text(context, ZType.MICRO, R.color.zinc_text_secondary, "", 1)

    init {
        orientation = VERTICAL
        addView(FrameLayout(context).apply {
            background = Zui.surface(context, R.color.zinc_surface_tile, Zui.R_LG, R.color.zinc_line_field)
            addView(letters, FrameLayout.LayoutParams(-2, -2, Gravity.CENTER))
            importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
        }, LayoutParams(-1, Zui.dp(context, 72)))
        addView(name.apply { setPadding(Zui.dp(context, 2), Zui.dp(context, 7), Zui.dp(context, 2), 0) })
        addView(now.apply { setPadding(Zui.dp(context, 2), Zui.dp(context, 2), Zui.dp(context, 2), 0) })
        Zui.pressable(this, Zui.R_LG)
    }

    fun bind(c: LiveChannel, onNow: String?, onTv: Boolean, click: () -> Unit) {
        letters.text = Zui.initials(c.name)
        letters.setTextColor(context.getColor(if (onTv) R.color.zinc_accent_text else R.color.zinc_text_primary))
        name.text = c.name
        now.text = if (onTv) "On the TV" else onNow.orEmpty()
        now.visibility = if (now.text.isEmpty()) View.GONE else View.VISIBLE
        contentDescription = listOfNotNull(c.name, onNow, "on the TV".takeIf { onTv }).joinToString(", ")
        setOnClickListener { click() }
    }
}
