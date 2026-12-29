package com.zinccast.app.player

import android.content.Context
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import androidx.annotation.DrawableRes
import androidx.core.view.ViewCompat
import com.zinccast.app.R
import com.zinccast.app.player.SubtitleLibrary.ImportedSubtitle
import com.zinccast.app.ui.components.Fold
import com.zinccast.app.ui.components.TrackList
import com.zinccast.app.ui.kit.ZType
import com.zinccast.app.ui.kit.ZincSheet
import com.zinccast.app.ui.kit.Zui
import com.zinccast.app.ui.kit.Zui.margins
import kotlin.math.abs
import kotlin.math.roundToLong

/**
 * Sheet for choosing embedded or imported subtitle tracks, importing a subtitle file, and
 * adjusting live subtitle timing offset without dismissing.
 */
class SubtitleSheet(
    context: Context,
    embedded: List<TrackOption>,
    imported: List<Pair<ImportedSubtitle, TrackOption?>>,
    textOff: Boolean,
    offsetMs: Long,
    canImport: Boolean,
    onOff: () -> Unit,
    onSelect: (TrackOption) -> Unit,
    onRemoveImported: (ImportedSubtitle) -> Unit,
    onImport: () -> Unit,
    onOffset: (Long) -> Long,
    /** Stage B: opens [SubtitleStyleSheet]; null hides the button. */
    onStyle: (() -> Unit)? = null,
    /** Stage B: looks for matching files in a user-granted folder; null for items that are not phone files. */
    onFindSidecar: (() -> Unit)? = null,
    /** Opens the search on OpenSubtitles. */
    onSearchOnline: () -> Unit = {},
) : ZincSheet(context, "Subtitles") {

    init {
        val offRow = Zui.listRow(
            ctx,
            iconRes = null,
            title = "Off",
            trailing = if (textOff) checkIcon(ctx) else null,
            onClick = { onOff(); dismiss() },
        ).apply {
            markSelected(this, textOff)
            margins(bottom = Zui.S2)
        }
        body.addView(offRow)

        if (embedded.isNotEmpty()) {
            body.addView(Zui.sectionHeader(ctx, "In this video").margins(top = Zui.S3))
            fun isOn(o: TrackOption) = !textOff && o.selected && o.supported
            body.addView(TrackList(ctx, embedded, { it.title }, ::trackMeta, ::isOn) { trackRow(ctx, it, isOn(it), trackMeta(it), onSelect) })
        }

        if (imported.isNotEmpty()) body.addView(Zui.sectionHeader(ctx, "Imported").margins(top = Zui.S3))
        for ((sub, option) in imported) {
            val selected = !textOff && option != null && option.selected && option.supported
            val enabled = option != null && option.supported
            val meta = if (option == null) {
                "Loading…"
            } else {
                val lang = sub.language
                    ?.trim()
                    ?.takeIf { it.isNotEmpty() && !it.equals("und", ignoreCase = true) }
                    ?.let { TrackOptions.languageLabel(it) }
                val lines = if (sub.cues == 1) "1 line" else "${sub.cues} lines"
                listOfNotNull(sub.format.label, lang, lines).joinToString(" · ")
            }
            val removeButton = Zui.ghostButton(ctx, "Remove") {
                onRemoveImported(sub)
                dismiss()
            }.apply {
                contentDescription = "Remove subtitle ${sub.label}"
            }
            val trailing: View = if (selected) {
                Zui.hbox(ctx).apply {
                    addView(checkIcon(ctx).margins(end = Zui.S1))
                    addView(removeButton)
                }
            } else {
                removeButton
            }
            val row = Zui.listRow(
                ctx,
                iconRes = null,
                title = sub.label,
                meta = meta,
                trailing = trailing,
                onClick = if (enabled) {
                    { onSelect(option!!); dismiss() }
                } else {
                    null
                },
            ).apply {
                markSelected(this, selected)
                if (!enabled) markDisabled(this)
                margins(bottom = Zui.S2)
            }
            body.addView(row)
        }

        val help = Zui.vbox(ctx)
        if (canImport) {
            help.addView(
                Zui.secondaryButton(ctx, "Import subtitle file…", R.drawable.ic_zinc_file) {
                    onImport()
                    dismiss()
                }.apply {
                    layoutParams = Zui.lp().apply { topMargin = Zui.dp(ctx, Zui.S1) }
                },
            )
            help.addView(
                Zui.secondaryButton(ctx, "Search online…", R.drawable.ic_zinc_search) {
                    dismiss()
                    onSearchOnline()
                }.apply {
                    layoutParams = Zui.lp().apply { topMargin = Zui.dp(ctx, Zui.S2) }
                },
            )
            if (onFindSidecar != null) {
                help.addView(
                    Zui.secondaryButton(ctx, "Find matching subtitles in a folder\u2026", R.drawable.ic_zinc_folder) {
                        onFindSidecar()
                        dismiss()
                    }.apply {
                        layoutParams = Zui.lp().apply { topMargin = Zui.dp(ctx, Zui.S2) }
                    },
                )
            }
        } else {
            help.addView(
                Zui.text(
                    ctx,
                    ZType.META,
                    R.color.zinc_text_secondary,
                    "Subtitles can be imported for videos, not for live channels.",
                ).margins(top = Zui.S1),
            )
        }

        if (!textOff) {
            val valueView = Zui.text(ctx, ZType.BODY_STRONG, R.color.zinc_text_primary, formatOffset(offsetMs)).apply {
                fontFeatureSettings = "tnum"
                accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
                // B3-F2: keep the value clear of the sheet's edge and scrollbar.
                setPaddingRelative(0, 0, Zui.dp(ctx, Zui.S3), 0)
            }
            val header = Zui.sectionHeader(ctx, "Timing").apply {
                addView(valueView)
                margins(top = Zui.S4)
            }
            help.addView(header)

            val chips = WrapLayout(ctx, Zui.dp(ctx, Zui.S2))
            val steps = listOf(
                Triple("\u22120.5 s", -500L, "Subtitles 0.5 seconds earlier"),
                Triple("\u22120.1 s", -100L, "Subtitles 0.1 seconds earlier"),
                Triple("+0.1 s", 100L, "Subtitles 0.1 seconds later"),
                Triple("+0.5 s", 500L, "Subtitles 0.5 seconds later"),
                Triple("Reset", Long.MIN_VALUE, "Reset subtitle timing"),
            )
            for ((label, delta, desc) in steps) {
                chips.addView(
                    Zui.chip(ctx, label, selected = false) {
                        val updated = onOffset(delta)
                        valueView.text = formatOffset(updated)
                    }.apply {
                        contentDescription = desc
                    },
                )
            }
            help.addView(chips, Zui.lp())
            help.addView(
                Zui.text(ctx, ZType.META, R.color.zinc_text_secondary, "Positive = subtitles later.")
                    .margins(top = Zui.S2),
            )
        }

        if (onStyle != null) {
            help.addView(
                Zui.secondaryButton(ctx, "Subtitle style\u2026", R.drawable.ic_zinc_edit) {
                    onStyle()
                    dismiss()
                }.apply {
                    layoutParams = Zui.lp().apply { topMargin = Zui.dp(ctx, Zui.S4) }
                },
            )
        }
        body.addView(Fold(ctx, "Missing, or not in time?", "Add a file, search online, timing, style", help, open = embedded.isEmpty() && imported.isEmpty()))
    }

    companion object {
        /** Formats a millisecond subtitle timing offset with one decimal place (`"0.0 s"`, `"+1.5 s"`, `"−0.3 s"`). */
        fun formatOffset(ms: Long): String {
            val tenths = (ms.toDouble() / 100.0).roundToLong()
            if (tenths == 0L) return "0.0 s"
            val sign = if (tenths < 0L) "\u2212" else "+"
            val absT = abs(tenths)
            return "$sign${absT / 10L}.${absT % 10L} s"
        }
    }
}

/** Sheet for selecting an audio track; unsupported tracks are shown disabled. */
class AudioSheet(
    context: Context,
    options: List<TrackOption>,
    onSelect: (TrackOption) -> Unit,
) : ZincSheet(context, "Audio") {

    init {
        if (options.isEmpty()) {
            body.addView(
                Zui.text(
                    ctx,
                    ZType.META,
                    R.color.zinc_text_secondary,
                    "This video has no separate audio tracks.",
                ),
            )
        } else {
            body.addView(TrackList(ctx, options, { it.title }, ::trackMeta, { it.selected && it.supported }) {
                trackRow(ctx, it, it.selected && it.supported, trackMeta(it), onSelect)
            })
        }
    }
}

/**
 * Playback speed 0.25\u20134.0\u00D7: one-tap chips plus 0.05\u00D7 steppers (Stage B, PR-10). [onSpeed]
 * applies a speed and returns the one actually in effect (Media3 may correct it).
 */
class SpeedSheet(
    context: Context,
    current: Float,
    onSpeed: (Float) -> Float,
) : ZincSheet(context, "Playback speed") {

    private var speed = SpeedSteps.clamp(current)

    init {
        val chips = WrapLayout(ctx, Zui.dp(ctx, Zui.S2))
        for (s in SpeedSteps.CHIPS) {
            val label = SpeedSteps.label(s)
            val selected = SpeedSteps.same(speed, s)
            chips.addView(
                Zui.chip(ctx, label, selected) {
                    onSpeed(s)
                    dismiss()
                }.apply {
                    contentDescription = "Speed ${label.removeSuffix("\u00D7")} times"
                    if (selected) ViewCompat.setStateDescription(this, "Selected")
                },
            )
        }
        body.addView(chips, Zui.lp())

        val value = Zui.text(ctx, ZType.BODY_STRONG, R.color.zinc_text_primary, SpeedSteps.label(speed)).apply {
            fontFeatureSettings = "tnum"
            setPaddingRelative(0, 0, Zui.dp(ctx, Zui.S3), 0)
            accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
        }
        body.addView(Zui.sectionHeader(ctx, "Fine tune").apply { addView(value); margins(top = Zui.S4) })
        val steps = WrapLayout(ctx, Zui.dp(ctx, Zui.S2))
        fun stepChip(label: String, desc: String, up: Boolean) = Zui.chip(ctx, label, false) {
            speed = SpeedSteps.clamp(onSpeed(SpeedSteps.step(speed, up)))
            value.text = SpeedSteps.label(speed)
        }.apply { contentDescription = desc }
        steps.addView(stepChip("\u22120.05\u00D7", "Slower by 0.05", up = false))
        steps.addView(stepChip("+0.05\u00D7", "Faster by 0.05", up = true))
        body.addView(steps, Zui.lp())
    }
}

/** Sheet displaying read-only technical media details in two-column rows. */
class MediaInfoSheet(
    context: Context,
    rows: List<Pair<String, String>>,
) : ZincSheet(context, "Media info") {

    init {
        if (rows.isEmpty()) {
            body.addView(
                Zui.text(
                    ctx,
                    ZType.META,
                    R.color.zinc_text_secondary,
                    "No details available yet.",
                ),
            )
        } else {
            val card = Zui.vbox(ctx).apply {
                background = Zui.surface(ctx, R.color.zinc_surface_card, Zui.R_LG)
                setPadding(Zui.dp(ctx, Zui.S4), Zui.dp(ctx, Zui.S1), Zui.dp(ctx, Zui.S4), Zui.dp(ctx, Zui.S1))
            }
            for ((index, pair) in rows.withIndex()) {
                if (index > 0) {
                    card.addView(
                        View(ctx).apply {
                            setBackgroundColor(ctx.getColor(R.color.zinc_line_subtle))
                            layoutParams = Zui.lp(h = 1)
                        },
                    )
                }
                val (label, value) = pair
                card.addView(
                    Zui.hbox(ctx).apply {
                        gravity = Gravity.TOP
                        setPadding(0, Zui.dp(ctx, 10), 0, Zui.dp(ctx, 10))
                        addView(
                            Zui.text(ctx, ZType.META, R.color.zinc_text_secondary, label).apply {
                                setTextIsSelectable(false)
                            },
                            Zui.lp(0, ViewGroup.LayoutParams.WRAP_CONTENT, 0.4f).apply {
                                marginEnd = Zui.dp(ctx, Zui.S3)
                            },
                        )
                        addView(
                            Zui.text(ctx, ZType.BODY, R.color.zinc_text_primary, value).apply {
                                setTextIsSelectable(false)
                            },
                            Zui.lp(0, ViewGroup.LayoutParams.WRAP_CONTENT, 0.6f),
                        )
                    },
                )
            }
            body.addView(card, Zui.lp())
        }
    }
}

/** Item rendered by [PlayerMoreSheet]. */
data class MoreItem(
    @DrawableRes val icon: Int,
    val title: String,
    val meta: String? = null,
    val onClick: () -> Unit,
)

/** Sheet for secondary player actions (lock, rotation, media info, open elsewhere, etc.). */
class PlayerMoreSheet(
    context: Context,
    items: List<MoreItem>,
) : ZincSheet(context, "More") {

    init {
        for (item in items) {
            body.addView(
                Zui.listRow(ctx, item.icon, item.title, item.meta) {
                    item.onClick()
                    dismiss()
                }.margins(bottom = Zui.S2),
            )
        }
    }
}

private fun trackMeta(option: TrackOption): String? =
    if (option.supported) {
        option.detail.ifEmpty { null }
    } else if ("Not supported on this phone" in option.detail) {
        option.detail
    } else {
        listOfNotNull(
            option.detail.takeIf { it.isNotEmpty() },
            "Not supported on this phone",
        ).joinToString(" · ")
    }

private fun ZincSheet.trackRow(
    ctx: Context,
    option: TrackOption,
    selected: Boolean,
    meta: String?,
    onSelect: (TrackOption) -> Unit,
): View = Zui.listRow(
    ctx,
    iconRes = null,
    title = option.title,
    meta = meta,
    trailing = if (selected) checkIcon(ctx) else null,
    onClick = if (option.supported) {
        { onSelect(option); dismiss() }
    } else {
        null
    },
).apply {
    markSelected(this, selected)
    if (!option.supported) markDisabled(this)
    margins(bottom = Zui.S2)
}

private fun checkIcon(ctx: Context): ImageView =
    Zui.icon(ctx, R.drawable.ic_zinc_check, 20, R.color.zinc_accent).apply {
        margins(end = Zui.S3)
    }

private fun markSelected(row: View, selected: Boolean) {
    row.isSelected = selected
    if (selected) ViewCompat.setStateDescription(row, "Selected")
}

private fun markDisabled(row: View) {
    row.isEnabled = false
    row.alpha = 0.5f
}

/** Simple horizontal wrapping flow container for chip groups. */
internal class WrapLayout(context: Context, private val gapPx: Int) : ViewGroup(context) {
    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val maxWidth = if (MeasureSpec.getMode(widthMeasureSpec) == MeasureSpec.UNSPECIFIED) {
            Int.MAX_VALUE
        } else {
            (MeasureSpec.getSize(widthMeasureSpec) - paddingLeft - paddingRight).coerceAtLeast(0)
        }
        var totalWidth = 0
        var totalHeight = 0
        var lineWidth = 0
        var lineHeight = 0
        for (i in 0 until childCount) {
            val child = getChildAt(i)
            if (child.visibility == GONE) continue
            measureChild(child, widthMeasureSpec, heightMeasureSpec)
            val cw = child.measuredWidth
            val ch = child.measuredHeight
            if (lineWidth > 0 && lineWidth + gapPx + cw > maxWidth) {
                totalWidth = maxOf(totalWidth, lineWidth)
                totalHeight += lineHeight + gapPx
                lineWidth = cw
                lineHeight = ch
            } else {
                lineWidth = if (lineWidth == 0) cw else lineWidth + gapPx + cw
                lineHeight = maxOf(lineHeight, ch)
            }
        }
        if (lineWidth > 0 || lineHeight > 0) {
            totalWidth = maxOf(totalWidth, lineWidth)
            totalHeight += lineHeight
        }
        setMeasuredDimension(
            resolveSize(totalWidth + paddingLeft + paddingRight, widthMeasureSpec),
            resolveSize(totalHeight + paddingTop + paddingBottom, heightMeasureSpec),
        )
    }

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        val maxWidth = r - l - paddingLeft - paddingRight
        var x = paddingLeft
        var y = paddingTop
        var lineHeight = 0
        for (i in 0 until childCount) {
            val child = getChildAt(i)
            if (child.visibility == GONE) continue
            val cw = child.measuredWidth
            val ch = child.measuredHeight
            if (x > paddingLeft && (x - paddingLeft) + cw > maxWidth) {
                x = paddingLeft
                y += lineHeight + gapPx
                lineHeight = 0
            }
            child.layout(x, y, x + cw, y + ch)
            x += cw + gapPx
            lineHeight = maxOf(lineHeight, ch)
        }
    }
}
