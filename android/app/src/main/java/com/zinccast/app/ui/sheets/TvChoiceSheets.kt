package com.zinccast.app.ui.sheets

import android.content.Context
import android.widget.LinearLayout
import com.zinccast.app.R
import com.zinccast.app.cast.StreamWish
import com.zinccast.app.player.SubtitleSheet
import com.zinccast.app.player.WrapLayout
import com.zinccast.app.ui.components.Fold
import com.zinccast.app.ui.components.TrackList
import com.zinccast.app.ui.kit.ZType
import com.zinccast.app.ui.kit.ZincSheet
import com.zinccast.app.ui.kit.Zui
import com.zinccast.app.ui.kit.Zui.margins
import com.zinccast.core.StreamChoices

/** What to do with a film whose sound the TV most likely plays as silence. */
enum class SoundAnswer { CONVERT, AS_IT_IS, PHONE }

/** Asked before such a film goes to a TV for the first time, and from the remote. */
class TvSoundSheet(
    context: Context,
    sound: String,
    tv: String,
    /** This phone can convert the sound for this TV. */
    convertible: Boolean,
    /** The answer is kept for this TV; without a choice there is nothing to keep. */
    chromecast: Boolean,
    private val onAnswer: (SoundAnswer?) -> Unit,
) : ZincSheet(context, "This film's sound is $sound", "TV: $tv") {
    private var answer: SoundAnswer? = null

    init {
        val problem = if (chromecast) "A Chromecast can't play $sound, so the film would have no sound."
            else "Most TVs can't play $sound, so the film may have no sound."
        body.addView(Zui.text(context, ZType.BODY, value = if (convertible)
            "$problem Zinc Cast can convert the sound on this phone while the film plays. The picture stays as it is." else problem))
        if (convertible) button(primary = true, "Convert the sound", R.drawable.ic_zinc_music, SoundAnswer.CONVERT)
        button(primary = !convertible, "Play on this phone", R.drawable.ic_zinc_phone, SoundAnswer.PHONE)
        button(primary = false, "Send as it is", R.drawable.ic_zinc_tv, SoundAnswer.AS_IT_IS)
        if (convertible) body.addView(Zui.text(context, ZType.META, R.color.zinc_text_tertiary,
            "Your choice is kept for $tv. You can change it from the remote.").margins(top = 12))
    }

    override fun onDismissed() = onAnswer(answer)

    private fun button(primary: Boolean, label: String, icon: Int, means: SoundAnswer) {
        val choose = { answer = means; dismiss() }
        body.addView(
            if (primary) Zui.primaryButton(context, label, icon) { choose() } else Zui.secondaryButton(context, label, icon) { choose() },
            Zui.lp(h = Zui.dp(context, 52)).apply { topMargin = Zui.dp(context, if (primary) 16 else 8) },
        )
    }
}

/** Language and picture quality of a web video on the TV. */
class StreamChoiceSheet(
    context: Context,
    private val choices: StreamChoices,
    private var wish: StreamWish,
    apply: String,
    onApply: (StreamWish) -> Unit,
) : ZincSheet(context, "Language and quality") {
    private val rows = Zui.vbox(context)

    init {
        body.addView(rows)
        fillRows()
        val before = wish
        body.addView(Zui.primaryButton(context, apply, R.drawable.ic_zinc_check) { dismiss(); if (wish != before) onApply(wish) },
            Zui.lp(h = Zui.dp(context, 52)).apply { topMargin = Zui.dp(context, 16) })
    }

    private fun fillRows() {
        rows.removeAllViews()
        if (choices.sounds.size > 1) {
            heading("Language")
            val playing = choices.sounds.firstOrNull { StreamWish.matches(it, wish.sound) }
                ?: choices.sounds.firstOrNull { it.isDefault } ?: choices.sounds.first()
            for (s in choices.sounds) row(StreamWish.label(s), null, s == playing, "Language") { wish = wish.copy(sound = StreamWish.soundOf(s)) }
        }
        if (choices.qualities.size > 1) {
            heading("Picture quality")
            row("Automatic", "The best that your Wi-Fi carries well", wish.maxBandwidth == null, "Quality") { wish = wish.copy(maxBandwidth = null) }
            for (q in choices.qualities) row(StreamWish.label(q), null, q.bandwidth == wish.maxBandwidth, "Quality") { wish = wish.copy(maxBandwidth = q.bandwidth) }
        }
    }

    private fun heading(text: String) = rows.addView(Zui.text(context, ZType.EYEBROW, R.color.zinc_text_secondary, text).margins(top = 12, bottom = 8))

    private fun row(name: String, meta: String?, on: Boolean, group: String, choose: () -> Unit) =
        rows.addChoice(name, meta, on, group) { choose(); fillRows() }
}

private fun LinearLayout.addChoice(name: String, meta: String?, on: Boolean, group: String, choose: () -> Unit) = addView(choice(context, name, meta, on, group, choose))

private fun choice(context: Context, name: String, meta: String?, on: Boolean, group: String, choose: () -> Unit): android.view.View {
    val row = Zui.listRow(context, if (on) R.drawable.ic_zinc_check else null, name, meta, iconTint = R.color.zinc_accent) { choose() }
    row.contentDescription = if (on) "$group: $name, selected" else "$group: $name"
    return row.margins(bottom = 6)
}

/** One line to choose; [id] is the caller's own. */
data class TvTrackRow<T>(val id: T, val title: String, val detail: String?, val selected: Boolean)

/** Which of a film's sounds the TV plays. A tap on another one takes effect at once. */
class TvAudioSheet<T>(context: Context, tv: String, rows: List<TvTrackRow<T>>, note: String?, onPick: (T) -> Unit) :
    ZincSheet(context, "Audio", "On $tv") {
    init {
        body.addView(TrackList(context, rows, { it.title }, { it.detail }, { it.selected }) { r ->
            choice(context, r.title, r.detail, r.selected, "Audio") { dismiss(); if (!r.selected) onPick(r.id) }
        })
        note?.let { body.addView(Zui.text(context, ZType.META, R.color.zinc_text_secondary, it).margins(top = 8)) }
    }
}

/** What the subtitle sheet shows for a video on the TV. */
class TvSubtitles<T>(
    /** Subtitles inside the video. */
    val inside: List<TvTrackRow<T>>,
    /** Subtitle files that were added to it. */
    val files: List<TvTrackRow<String>>,
    val off: Boolean,
    /** The time they are shifted by, or null where that can't be changed. */
    val offsetMs: Long?,
    val note: String?,
)

/**
 * Subtitles of the video on the TV: off, the ones inside, files, and their timing. A choice takes
 * effect at once; the timing only with its button, because each change starts the video anew.
 */
class TvSubtitleSheet<T>(
    context: Context,
    tv: String,
    private val now: TvSubtitles<T>,
    onOff: () -> Unit,
    onInside: (T) -> Unit,
    onFile: (String) -> Unit,
    onImport: () -> Unit,
    onSearch: () -> Unit,
    private val onOffset: (Long) -> Unit,
) : ZincSheet(context, "Subtitles", "On $tv") {
    init {
        body.addChoice("Off", null, now.off, "Subtitles") { dismiss(); if (!now.off) onOff() }
        if (now.inside.isNotEmpty()) heading("In this video")
        if (now.inside.isNotEmpty()) body.addView(TrackList(context, now.inside, { it.title }, { it.detail }, { it.selected }) { r ->
            choice(context, r.title, r.detail, r.selected, "Subtitles") { dismiss(); if (!r.selected) onInside(r.id) }
        })
        if (now.files.isNotEmpty()) heading("Added files")
        for (r in now.files) body.addChoice(r.title, r.detail, r.selected, "Subtitles") { dismiss(); if (!r.selected) onFile(r.id) }
        now.note?.let { body.addView(Zui.text(context, ZType.META, R.color.zinc_text_secondary, it).margins(top = 6, bottom = 6)) }
        val help = Zui.vbox(context)
        now.offsetMs?.let { timing(help, it) }
        help.addView(Zui.secondaryButton(context, "Choose a subtitle file…", R.drawable.ic_zinc_file) { dismiss(); onImport() },
            Zui.lp(h = Zui.dp(context, 48)).apply { topMargin = Zui.dp(context, 10) })
        help.addView(Zui.secondaryButton(context, "Search online…", R.drawable.ic_zinc_search) { dismiss(); onSearch() },
            Zui.lp(h = Zui.dp(context, 48)).apply { topMargin = Zui.dp(context, 8) })
        body.addView(Fold(context, "Missing, or not in time?", "Add a file, search online, move the timing", help, open = now.inside.isEmpty() && now.files.isEmpty()))
    }

    private fun heading(text: String) = body.addView(Zui.text(context, ZType.EYEBROW, R.color.zinc_text_secondary, text).margins(top = 12, bottom = 8))

    private fun timing(into: LinearLayout, before: Long) {
        var ms = before
        val value = Zui.text(context, ZType.BODY_STRONG, value = SubtitleSheet.formatOffset(ms)).apply {
            fontFeatureSettings = "tnum"
            accessibilityLiveRegion = android.view.View.ACCESSIBILITY_LIVE_REGION_POLITE
        }
        val apply = Zui.primaryButton(context, "Use this timing", R.drawable.ic_zinc_check) { dismiss(); onOffset(ms) }.apply { visibility = android.view.View.GONE }
        into.addView(Zui.sectionHeader(context, "Timing").apply { addView(value) }.margins(top = 16, bottom = 4))
        val steps = WrapLayout(context, Zui.dp(context, 8))
        for ((label, by, says) in listOf(
            Triple("\u22120.5 s", -500L, "Subtitles 0.5 seconds earlier"), Triple("\u22120.1 s", -100L, "Subtitles 0.1 seconds earlier"),
            Triple("+0.1 s", 100L, "Subtitles 0.1 seconds later"), Triple("+0.5 s", 500L, "Subtitles 0.5 seconds later"),
        )) steps.addView(Zui.chip(context, label, selected = false) {
            ms = (ms + by).coerceIn(-LONGEST_OFFSET_MS, LONGEST_OFFSET_MS)
            value.text = SubtitleSheet.formatOffset(ms)
            apply.visibility = if (ms != before) android.view.View.VISIBLE else android.view.View.GONE
        }.apply { contentDescription = says })
        into.addView(steps, Zui.lp())
        into.addView(apply, Zui.lp(h = Zui.dp(context, 52)).apply { topMargin = Zui.dp(context, 10) })
    }

    private companion object {
        const val LONGEST_OFFSET_MS = 600_000L
    }
}
