package com.zinccast.app.player

import android.content.Context
import android.view.View
import androidx.core.view.ViewCompat
import com.zinccast.app.R
import com.zinccast.app.ui.kit.ZType
import com.zinccast.app.ui.kit.ZincSheet
import com.zinccast.app.ui.kit.Zui
import com.zinccast.app.ui.kit.Zui.margins

/*
 * Stage B sheets (Zinc glass, 48 dp targets, TalkBack labels). Each one only reports choices;
 * PlayerActivity applies them to the controller it still owns.
 */

private fun Context.chipRow(): WrapLayout = WrapLayout(this, Zui.dp(this, Zui.S2))

private fun selectedChip(ctx: Context, label: String, desc: String, selected: Boolean, onClick: () -> Unit) =
    Zui.chip(ctx, label, selected) { onClick() }.apply {
        contentDescription = desc
        if (selected) ViewCompat.setStateDescription(this, "Selected")
    }

/** Video frame: Fit / Fill / Stretch / 16:9 / 4:3 and zoom 100–200 % (pinch on the video does the same). */
class AspectSheet(
    context: Context,
    mode: AspectMode,
    zoom: Float,
    onMode: (AspectMode) -> Unit,
    onZoom: (Float) -> Float,
) : ZincSheet(context, "Picture size") {
    init {
        body.addView(Zui.sectionHeader(ctx, "Shape"))
        val modes = ctx.chipRow()
        for (m in AspectMode.entries) {
            modes.addView(selectedChip(ctx, m.label, "Picture ${m.label}", m == mode) { onMode(m); dismiss() })
        }
        body.addView(modes, Zui.lp())

        val value = Zui.text(ctx, ZType.BODY_STRONG, R.color.zinc_text_primary, pct(zoom)).apply {
            fontFeatureSettings = "tnum"
            setPaddingRelative(0, 0, Zui.dp(ctx, Zui.S3), 0)
            accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
        }
        body.addView(Zui.sectionHeader(ctx, "Zoom").apply { addView(value) ; margins(top = Zui.S4) })
        val zooms = ctx.chipRow()
        zooms.addView(Zui.chip(ctx, "−10 %", false) { value.text = pct(onZoom(-0.1f)) }.apply { contentDescription = "Zoom out" })
        zooms.addView(Zui.chip(ctx, "+10 %", false) { value.text = pct(onZoom(0.1f)) }.apply { contentDescription = "Zoom in" })
        zooms.addView(Zui.chip(ctx, "100 %", false) { value.text = pct(onZoom(Float.NaN)) }.apply { contentDescription = "Reset zoom" })
        body.addView(zooms, Zui.lp())
        body.addView(
            Zui.text(ctx, ZType.META, R.color.zinc_text_secondary, "Tip: pinch the video to zoom.").margins(top = Zui.S2),
        )
    }

    private fun pct(z: Float) = "${(VideoFrameMath.clampZoom(z) * 100f).toInt()} %"
}

/** Sleep timer: one tap pauses playback after the chosen time or at the end of the video. */
class SleepTimerSheet(
    context: Context,
    current: SleepTimer.Choice,
    status: String,
    onChoice: (SleepTimer.Choice) -> Unit,
) : ZincSheet(context, "Sleep timer") {
    init {
        if (current != SleepTimer.Choice.Off) {
            body.addView(Zui.text(ctx, ZType.META, R.color.zinc_text_secondary, status).margins(bottom = Zui.S2))
        }
        val chips = ctx.chipRow()
        for (c in SleepTimer.CHOICES) {
            chips.addView(selectedChip(ctx, c.label, "Sleep timer ${c.label}", c == current) { onChoice(c); dismiss() })
        }
        body.addView(chips, Zui.lp())
    }
}

/** Seconds one double-tap on the video skips; opened from Settings and from the player's More menu. */
class SeekIntervalSheet(
    context: Context,
    current: Int,
    onChoice: (Int) -> Unit,
) : ZincSheet(context, "Double-tap seek interval") {
    init {
        body.addView(
            Zui.text(
                ctx, ZType.META, R.color.zinc_text_secondary,
                "Double-tap the right side of a video to skip forward, the left side to skip back.",
            ).margins(bottom = Zui.S3),
        )
        val chips = ctx.chipRow()
        for (s in PlayerGestures.SeekInterval.CHOICES) {
            chips.addView(selectedChip(ctx, "$s s", PlayerGestures.SeekInterval.label(s), s == current) { onChoice(s); dismiss() })
        }
        body.addView(chips, Zui.lp())
    }
}

/** Subtitle look: size, text colour and background. */
class SubtitleStyleSheet(
    context: Context,
    current: SubtitleStyle,
    private val onStyle: (SubtitleStyle) -> Unit,
) : ZincSheet(context, "Subtitle style") {
    private var style = current

    init { build() }

    private fun build() {
        body.removeAllViews()
        body.addView(Zui.sectionHeader(ctx, "Size"))
        body.addView(ctx.chipRow().also { row ->
            for (s in SubtitleStyle.Size.entries) {
                row.addView(selectedChip(ctx, s.label, "Subtitle size ${s.label}", s == style.size) { update(style.copy(size = s)) })
            }
        }, Zui.lp())
        body.addView(Zui.sectionHeader(ctx, "Text colour").margins(top = Zui.S3))
        body.addView(ctx.chipRow().also { row ->
            for (c in SubtitleStyle.TextColor.entries) {
                row.addView(selectedChip(ctx, c.label, "Subtitle colour ${c.label}", c == style.color) { update(style.copy(color = c)) })
            }
        }, Zui.lp())
        body.addView(Zui.sectionHeader(ctx, "Background").margins(top = Zui.S3))
        body.addView(ctx.chipRow().also { row ->
            for (b in SubtitleStyle.Background.entries) {
                row.addView(selectedChip(ctx, b.label, "Subtitle background ${b.label}", b == style.background) { update(style.copy(background = b)) })
            }
        }, Zui.lp())
    }

    private fun update(s: SubtitleStyle) {
        style = s
        onStyle(s)
        build()
    }
}

/** Manual video decoder: Automatic or one of the decoders this phone reports for the format. */
class DecoderSheet(
    context: Context,
    codecLabel: String,
    options: List<PlaybackController.DecoderOption>,
    preferred: String?,
    inUse: String?,
    onChoice: (String?) -> Unit,
) : ZincSheet(context, "Video decoder") {
    init {
        body.addView(
            Zui.text(
                ctx, ZType.META, R.color.zinc_text_secondary,
                "$codecLabel decoders on this phone. Changing it restarts the video at the same point.",
            ).margins(bottom = Zui.S2),
        )
        body.addView(row("Automatic", inUse?.let { "Now: $it" }, preferred == null) { onChoice(null) })
        if (options.isEmpty()) {
            body.addView(Zui.text(ctx, ZType.META, R.color.zinc_text_secondary, "No other decoders were found.").margins(top = Zui.S2))
        }
        for (o in options) {
            val kind = when {
                o.hardware -> "Hardware"
                o.softwareOnly -> "Software"
                else -> null
            }
            val meta = listOfNotNull(kind, if (o.name == inUse) "in use" else null).joinToString(" · ").ifEmpty { null }
            body.addView(row(o.name, meta, preferred == o.name) { onChoice(o.name) })
        }
    }

    private fun row(title: String, meta: String?, selected: Boolean, onClick: () -> Unit): View =
        Zui.listRow(
            ctx,
            iconRes = null,
            title = title,
            meta = meta,
            trailing = if (selected) android.widget.ImageView(ctx).apply {
                setImageResource(R.drawable.ic_zinc_check)
                setColorFilter(ctx.getColor(R.color.zinc_accent_text))
            } else null,
            onClick = { onClick(); dismiss() },
        ).apply {
            if (selected) ViewCompat.setStateDescription(this, "Selected")
            margins(bottom = Zui.S2)
        }
}

/** Matching subtitle files found in the folders the user granted. */
class SidecarSheet(
    context: Context,
    names: List<String>,
    onPick: (String) -> Unit,
    onOtherFolder: () -> Unit,
) : ZincSheet(context, "Subtitles in your folder") {
    init {
        if (names.isEmpty()) {
            body.addView(
                Zui.text(
                    ctx, ZType.BODY, R.color.zinc_text_secondary,
                    "No subtitle files named like this video were found in the folders you chose.",
                ).margins(bottom = Zui.S3),
            )
        }
        for (n in names) {
            body.addView(
                Zui.listRow(ctx, R.drawable.ic_zinc_file, n, SidecarMatch.extension(n).uppercase()) {
                    onPick(n); dismiss()
                }.apply { contentDescription = "Add subtitle $n" }.margins(bottom = Zui.S2),
            )
        }
        body.addView(
            Zui.secondaryButton(ctx, "Choose another folder…", R.drawable.ic_zinc_folder) {
                onOtherFolder(); dismiss()
            }.margins(top = Zui.S1),
        )
    }
}
