package com.zinccast.app.ui.sheets

import android.content.Context
import com.zinccast.app.R
import com.zinccast.app.player.ResumeQuestion
import com.zinccast.app.ui.components.VideoPicture
import com.zinccast.app.ui.components.VideoThumbs
import com.zinccast.app.ui.kit.ZType
import com.zinccast.app.ui.kit.ZincSheet
import com.zinccast.app.ui.kit.Zui

/**
 * "Resume from 12:34" or "Start over", the same on the phone and for a TV. [onAnswer] gets true to
 * resume, false to start over, and null when it was closed without an answer.
 */
class ResumeSheet(
    context: Context,
    question: ResumeQuestion,
    videoTitle: String?,
    /** The file on this phone, for its picture. */
    uri: String? = null,
    onAnswer: (Boolean?) -> Unit,
) : ZincSheet(context, question.title, videoTitle?.takeIf { it.isNotBlank() }) {
    private var answer: Boolean? = null
    private var tell: ((Boolean?) -> Unit)? = onAnswer

    init {
        // A tap beside it is mostly a slip; Close and Back are meant.
        setCanceledOnTouchOutside(false)
        subtitleView.maxLines = 2
        subtitleView.ellipsize = android.text.TextUtils.TruncateAt.END
        // On its side a phone has no room for it: both answers come first.
        if (uri?.startsWith("content://media/") == true && context.resources.configuration.screenHeightDp >= 600) {
            body.addView(VideoPicture(context).apply {
                show(0, if (question.durationMs > 0) question.positionMs.toFloat() / question.durationMs else null)
                VideoThumbs.into(art, uri)
            }, Zui.lp(h = Zui.dp(context, 168)).apply { bottomMargin = Zui.dp(context, 14) })
        }
        body.addView(Zui.text(context, ZType.BODY, value = question.stopped))
        body.addView(Zui.primaryButton(context, question.resume, R.drawable.ic_zinc_play) { answer = true; dismiss() },
            Zui.lp(h = Zui.dp(context, 52)).apply { topMargin = Zui.dp(context, 16) })
        body.addView(Zui.secondaryButton(context, question.startOver, R.drawable.ic_zinc_refresh) { answer = false; dismiss() },
            Zui.lp(h = Zui.dp(context, 52)).apply { topMargin = Zui.dp(context, 8) })
    }

    override fun onDismissed() { tell?.invoke(answer) }

    /** Closes it without an answer to anyone: the question no longer matters, or comes back later. */
    fun withdraw() { tell = null; dismiss() }
}
