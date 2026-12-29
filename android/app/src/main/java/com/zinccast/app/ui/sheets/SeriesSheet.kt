package com.zinccast.app.ui.sheets

import android.content.Context
import android.view.ViewGroup
import androidx.core.view.ViewCompat
import androidx.core.view.accessibility.AccessibilityNodeInfoCompat.AccessibilityActionCompat
import com.zinccast.app.R
import com.zinccast.app.core.Episode
import com.zinccast.app.core.Series
import com.zinccast.app.core.WatchProgress
import com.zinccast.app.ui.components.VideoPicture
import com.zinccast.app.ui.components.VideoThumbs
import com.zinccast.app.ui.kit.ZType
import com.zinccast.app.ui.kit.ZincSheet
import com.zinccast.app.ui.kit.Zui

/**
 * The episodes of a series on this phone. The one to go on with is the main button; a tap plays an
 * episode, holding it shows the rest.
 */
class SeriesSheet(
    context: Context,
    series: Series,
    next: Episode,
    progress: WatchProgress?,
    onPlay: (Episode) -> Unit,
    onMore: (Episode) -> Unit,
    /** Null where they can't be played one after the other. */
    onPlayAll: ((from: Episode) -> Unit)?,
) : ZincSheet(context, series.title.ifBlank { "Series" }, "${series.episodes.size} episodes on this phone") {
    init {
        val started = progress?.of(next.video.uri, next.video.durationMs) != null
        body.addView(Zui.primaryButton(context, (if (started) "Resume " else "Play ") + next.label, R.drawable.ic_zinc_play) {
            dismiss()
            if (onPlayAll != null) onPlayAll(next) else onPlay(next)
        }, Zui.lp(h = Zui.dp(context, 48)).apply { bottomMargin = Zui.dp(context, 10) })
        series.episodes.forEach { e ->
            val place = progress?.of(e.video.uri, e.video.durationMs)
            val state = when {
                place != null -> "${Zui.formatTime(e.video.durationMs - place.positionMs)} left"
                e.video.durationMs > 0 -> Zui.formatTime(e.video.durationMs)
                else -> null
            }
            body.addView(Zui.hbox(context).apply {
                minimumHeight = Zui.dp(context, 62)
                setPadding(0, Zui.dp(context, 7), 0, Zui.dp(context, 7))
                addView(VideoPicture(context, Zui.R_SM).apply { show(0, place?.fraction); VideoThumbs.into(art, e.video.uri) },
                    Zui.lp(Zui.dp(context, 84), Zui.dp(context, 48)).apply { marginEnd = Zui.dp(context, 14) })
                addView(Zui.vbox(context).apply {
                    addView(Zui.text(context, ZType.BODY_STRONG, if (e == next) R.color.zinc_accent_text else R.color.zinc_text_primary, e.label, 1))
                    if (state != null) addView(Zui.text(context, ZType.META, R.color.zinc_text_secondary, state, 1).apply { setPadding(0, Zui.dp(context, 2), 0, 0) })
                }, Zui.lp(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
                contentDescription = listOfNotNull(e.label, state).joinToString(", ")
                Zui.pressable(this, Zui.R_MD, scale = false)
                setOnClickListener { dismiss(); onPlay(e) }
                setOnLongClickListener { dismiss(); onMore(e); true }
                ViewCompat.replaceAccessibilityAction(this, AccessibilityActionCompat.ACTION_LONG_CLICK, "More options", null)
            }, Zui.lp())
        }
    }
}
