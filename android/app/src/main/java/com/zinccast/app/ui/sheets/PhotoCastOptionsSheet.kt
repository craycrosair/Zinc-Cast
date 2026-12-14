package com.zinccast.app.ui.sheets

import android.content.Context
import android.view.ViewGroup
import android.widget.HorizontalScrollView
import android.widget.TextView
import com.zinccast.app.R
import com.zinccast.app.core.SlideInterval
import com.zinccast.app.media.PhotoSlideshow
import com.zinccast.app.ui.kit.ZType
import com.zinccast.app.ui.kit.ZincSheet
import com.zinccast.app.ui.kit.Zui

/**
 * Photos → Cast (upgrade plan §9.2): confirm or adjust the TV slideshow, then start it. Nothing is
 * cast before Start. Only settings Zinc Cast controls are offered (time per photo, repeat, shuffle);
 * every choice is remembered at once. Transitions and fit/fill are the TV's (Default Media Receiver
 * and DLNA renderers draw images themselves), so they are named in one line, never offered as controls.
 */
class PhotoCastOptionsSheet(
    context: Context,
    photoCount: Int,
    tv: String?,
    onStart: () -> Unit,
) : ZincSheet(
    context,
    "Cast slideshow",
    "${countText(photoCount)} · " + (tv?.let { "to $it" } ?: "you'll choose a TV next"),
) {
    private val intervalChips = LinkedHashMap<SlideInterval, TextView>()

    init {
        val st = PhotoSlideshow.state.value

        body.addView(Zui.text(context, ZType.META, R.color.zinc_text_secondary, "Time per photo"))
        val intervals = Zui.hbox(context)
        for ((i, interval) in SlideInterval.entries.withIndex()) {
            val chip = Zui.chip(context, interval.label, selected = st.interval == interval) {
                PhotoSlideshow.setInterval(interval)
                for ((k, c) in intervalChips) Zui.setChipSelected(c, k == interval)
            }.apply { contentDescription = "${interval.seconds} seconds per photo" }
            intervalChips[interval] = chip
            intervals.addView(chip, Zui.lp(ViewGroup.LayoutParams.WRAP_CONTENT, Zui.dp(context, 48)).apply {
                if (i > 0) marginStart = Zui.dp(context, 6)
            })
        }
        body.addView(HorizontalScrollView(context).apply {
            isHorizontalScrollBarEnabled = false
            addView(intervals)
        }, Zui.lp().apply { topMargin = Zui.dp(context, 6) })

        val toggles = Zui.hbox(context)
        toggles.addView(toggleChip("Repeat", st.loop) { PhotoSlideshow.setLoop(it) })
        toggles.addView(toggleChip("Shuffle", st.shuffle) { PhotoSlideshow.setShuffle(it) },
            Zui.lp(ViewGroup.LayoutParams.WRAP_CONTENT, Zui.dp(context, 48)).apply { marginStart = Zui.dp(context, 6) })
        body.addView(toggles, Zui.lp().apply { topMargin = Zui.dp(context, Zui.S3) })

        body.addView(
            Zui.text(context, ZType.META, R.color.zinc_text_secondary,
                "Your TV decides transitions and how photos fit the screen."),
            Zui.lp().apply { topMargin = Zui.dp(context, Zui.S3) },
        )

        body.addView(
            Zui.primaryButton(context, "Start slideshow", R.drawable.ic_zinc_tv) { dismiss(); onStart() },
            Zui.lp(h = Zui.dp(context, 48)).apply { topMargin = Zui.dp(context, Zui.S4) },
        )
    }

    private fun toggleChip(label: String, initial: Boolean, onChange: (Boolean) -> Unit): TextView {
        var on = initial
        lateinit var chip: TextView
        chip = Zui.chip(context, label, selected = on) {
            on = !on
            Zui.setChipSelected(chip, on)
            chip.contentDescription = "$label, ${if (on) "on" else "off"}"
            onChange(on)
        }
        chip.contentDescription = "$label, ${if (on) "on" else "off"}"
        return chip
    }

    private companion object {
        fun countText(n: Int) = if (n == 1) "1 photo" else "$n photos"
    }
}
