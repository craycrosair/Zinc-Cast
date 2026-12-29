package com.zinccast.app.ui.sheets

import android.content.Context
import com.zinccast.app.R
import com.zinccast.app.cast.StreamWish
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

    private fun row(name: String, meta: String?, on: Boolean, group: String, choose: () -> Unit) {
        val row = Zui.listRow(context, if (on) R.drawable.ic_zinc_check else null, name, meta, iconTint = R.color.zinc_accent) { choose(); fillRows() }
        row.contentDescription = if (on) "$group: $name, selected" else "$group: $name"
        rows.addView(row, Zui.lp().apply { bottomMargin = Zui.dp(context, 6) })
    }
}
