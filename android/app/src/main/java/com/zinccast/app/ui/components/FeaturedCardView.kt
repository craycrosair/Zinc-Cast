package com.zinccast.app.ui.components

import android.content.Context
import android.graphics.Canvas
import android.graphics.ColorFilter
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.drawable.Drawable
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.ProgressBar
import com.zinccast.app.R
import com.zinccast.app.core.Edition
import com.zinccast.app.core.MediaTitles
import com.zinccast.app.model.CastRecord
import com.zinccast.app.ui.kit.Zui
import com.zinccast.app.ui.kit.Zui.margins
import com.zinccast.app.ui.kit.ZType

/** Home's one context-aware slot (decision 6). Priority is decided by the caller from real state. */
sealed class Featured {
    data class Casting(
        val title: String, val tv: String, val positionMs: Long, val durationMs: Long?,
        val playing: Boolean, val buffering: Boolean,
    ) : Featured()
    data class Lost(val title: String, val tv: String) : Featured()
    data class Resume(val record: CastRecord) : Featured()
    data object Welcome : Featured()
}

/**
 * Featured card (reference "Home"): solid brand artwork on top (the Z-cut seam), then an info
 * panel — eyebrow with real context, title (title-l, 2 lines, full width), progress with time
 * left, and one primary (TV) plus one alternative (phone). Welcome is a compact message with no
 * artwork and no buttons (H5). Large text (≥ 1.3) stacks the buttons full width.
 */
class FeaturedCardView(context: Context) : LinearLayout(context) {

    var onOpenRemote: (() -> Unit)? = null
    var onTogglePlay: (() -> Unit)? = null
    var onReconnect: (() -> Unit)? = null
    var onStop: (() -> Unit)? = null
    var onResumeOnTv: ((CastRecord) -> Unit)? = null
    var onPlayOnPhone: ((CastRecord) -> Unit)? = null

    private val art = View(context)
    private val panel = Zui.vbox(context)
    private val eyebrowRow = Zui.hbox(context)
    private val seam = Zui.text(context, ZType.EYEBROW, R.color.zinc_accent, "/")
    private val eyebrow = Zui.text(context, ZType.EYEBROW, R.color.zinc_text_primary, "", 1)
    private val title = Zui.text(context, ZType.TITLE_L, value = "", lines = 2)
    private val meta = Zui.text(context, ZType.BODY, R.color.zinc_text_secondary, "", 6)
    private val progressRow = Zui.hbox(context)
    private val progress = ProgressBar(context, null, android.R.attr.progressBarStyleHorizontal)
    private val timeLeft = Zui.text(context, ZType.META, R.color.zinc_text_secondary).apply { fontFeatureSettings = "tnum" }
    private val actions = Zui.hbox(context)
    private val largeText = context.resources.configuration.fontScale >= 1.3f

    var state: Featured = Featured.Welcome
        private set
    private var rendered = false

    private fun resumeEyebrow(r: CastRecord) = listOf("Paused ${Zui.relativeTime(r.at)}", Zui.sourceLabel(r.url)).joinToString(" · ")

    init {
        orientation = VERTICAL
        background = Zui.surface(context, R.color.zinc_surface_card, 24f, R.color.zinc_line_subtle)
        clipToOutline = true
        art.background = ArtDrawable(context)
        art.importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
        addView(art, Zui.lp(h = Zui.dp(context, 56))) // decorative band only: keeps the card short (R-03)
        panel.setPadding(Zui.dp(context, 20), Zui.dp(context, 16), Zui.dp(context, 20), Zui.dp(context, 20))
        eyebrowRow.addView(seam.apply { setPadding(0, 0, Zui.dp(context, 6), 0); importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO })
        eyebrowRow.addView(eyebrow, Zui.lp(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        panel.addView(eyebrowRow)
        panel.addView(title.margins(top = 6))
        panel.addView(meta.margins(top = 6))
        progress.apply {
            max = 1000
            progressTintList = android.content.res.ColorStateList.valueOf(context.getColor(R.color.zinc_accent))
            progressBackgroundTintList = android.content.res.ColorStateList.valueOf(context.getColor(R.color.zinc_track))
            importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
        }
        progressRow.addView(progress, Zui.lp(0, Zui.dp(context, 4), 1f).apply { marginEnd = Zui.dp(context, 12) })
        progressRow.addView(timeLeft)
        panel.addView(progressRow, Zui.lp().apply { topMargin = Zui.dp(context, 14) })
        actions.layoutParams = Zui.lp().apply { topMargin = Zui.dp(context, 16) }
        if (largeText) actions.orientation = VERTICAL
        panel.addView(actions)
        addView(panel, Zui.lp())
        render(Featured.Welcome)
    }

    fun render(s: Featured) {
        // Rendered on every engine event. Everything below is a pure function of the state except
        // the Resume eyebrow's relative time, so an identical state keeps the existing views (and
        // TalkBack focus on the buttons) unless that text would change.
        if (rendered && s == state && (s !is Featured.Resume || eyebrow.text.toString() == resumeEyebrow(s.record))) return
        rendered = true
        state = s
        actions.removeAllViews()
        val ctx = context
        fun show(v: View, on: Boolean) { v.visibility = if (on) VISIBLE else GONE }
        show(art, s !is Featured.Welcome)
        show(eyebrowRow, s !is Featured.Welcome)
        show(actions, s !is Featured.Welcome)
        seam.setTextColor(ctx.getColor(R.color.zinc_accent))
        eyebrow.setTextColor(ctx.getColor(R.color.zinc_text_primary))
        // File names stay two lines, break at words and end with an ellipsis (R-03).
        Zui.style(title, ZType.TITLE_M)
        when (s) {
            is Featured.Casting -> {
                eyebrow.text = if (s.buffering) "Buffering on ${s.tv}…" else if (s.playing) "Playing on ${s.tv}" else "Paused on ${s.tv}"
                title.text = MediaTitles.display(s.title)
                show(meta, false)
                setProgress(s.positionMs, s.durationMs)
                addPrimary("Open remote", R.drawable.ic_zinc_remote) { onOpenRemote?.invoke() }
                if (!s.buffering) addIconAlt(if (s.playing) R.drawable.ic_zinc_pause else R.drawable.ic_zinc_play,
                    if (s.playing) "Pause" else "Play") { onTogglePlay?.invoke() }
            }
            is Featured.Lost -> {
                seam.setTextColor(ctx.getColor(R.color.zinc_status_warning))
                eyebrow.text = "Connection lost · ${s.tv}"
                eyebrow.setTextColor(ctx.getColor(R.color.zinc_status_warning))
                title.text = MediaTitles.display(s.title)
                meta.text = "${s.tv} stopped responding. Is it switched on and on this Wi-Fi?"
                show(meta, true); show(progressRow, false)
                addPrimary("Reconnect", R.drawable.ic_zinc_refresh) { onReconnect?.invoke() }
                addAlt("Stop", R.drawable.ic_zinc_stop) { onStop?.invoke() }
            }
            is Featured.Resume -> {
                val r = s.record
                eyebrow.text = resumeEyebrow(r)
                title.text = MediaTitles.display(r.title)
                show(meta, false)
                setProgress(r.positionMs, r.durationMs, remainingOnly = true)
                addPrimary("Resume on TV", R.drawable.ic_zinc_tv) { onResumeOnTv?.invoke(r) }
                addAlt("On phone", R.drawable.ic_zinc_phone) { onPlayOnPhone?.invoke(r) }
            }
            Featured.Welcome -> {
                // H5: one message, no buttons, no artwork. No slogan (content fundamentals).
                Zui.style(title, ZType.TITLE_M)
                title.text = "Welcome to ${Edition.NAME}"
                meta.text = "Search for a video, or open Videos, Music, Photos or Live TV."
                show(meta, true); show(progressRow, false)
                contentDescription = null
            }
        }
        panel.contentDescription = null
    }

    private fun setProgress(pos: Long, dur: Long?, remainingOnly: Boolean = false) {
        val known = dur != null && dur > 0
        progressRow.visibility = if (known) VISIBLE else GONE
        if (!known) return
        progress.progress = ((pos.toDouble() / dur!!) * 1000).toInt().coerceIn(0, 1000)
        val left = (dur - pos).coerceAtLeast(0)
        timeLeft.text = if (remainingOnly) "${(left / 60_000).coerceAtLeast(1)} min left" else "${Zui.formatTime(pos)} / ${Zui.formatTime(dur)}"
        progressRow.contentDescription = "${Zui.formatTime(pos)} of ${Zui.formatTime(dur)}"
    }

    fun updatePosition(pos: Long, dur: Long?) {
        val s = state as? Featured.Casting ?: return
        state = s.copy(positionMs = pos, durationMs = dur ?: s.durationMs)
        setProgress(pos, dur ?: s.durationMs)
    }

    private fun addPrimary(label: String, icon: Int, click: () -> Unit) {
        actions.addView(Zui.primaryButton(context, label, icon) { click() }.apply {
            layoutParams = if (largeText) Zui.lp(h = Zui.dp(context, 60)) else Zui.lp(0, Zui.dp(context, 48), 1f)
        })
    }

    private fun addAlt(label: String, icon: Int, click: () -> Unit) {
        val alt = Zui.secondaryButton(context, label, icon) { click() }.apply {
            layoutParams = if (largeText) Zui.lp(h = Zui.dp(context, 60)).apply { topMargin = Zui.dp(context, 8) }
            else Zui.lp(ViewGroup.LayoutParams.WRAP_CONTENT, Zui.dp(context, 48)).apply { marginStart = Zui.dp(context, 8) }
        }
        actions.addView(alt)
        if (largeText) return
        // Narrow phones: if the primary label would be cut ("Resume …"), the alternative becomes a
        // 48 dp icon button so the primary action always reads in full.
        actions.post {
            val primary = actions.getChildAt(0) as? android.widget.TextView ?: return@post
            if ((primary.layout?.getEllipsisCount(0) ?: 0) > 0 && alt.text.isNotEmpty()) {
                alt.contentDescription = when (label) { "On phone" -> "Play on this phone"; else -> label }
                alt.text = ""
                alt.compoundDrawablePadding = 0
                alt.setPadding(Zui.dp(context, 15), 0, Zui.dp(context, 15), 0)
                alt.layoutParams = Zui.lp(Zui.dp(context, 48), Zui.dp(context, 48)).apply { marginStart = Zui.dp(context, 8) }
            }
        }
    }

    private fun addIconAlt(icon: Int, desc: String, click: () -> Unit) {
        actions.addView(Zui.iconButton(context, icon, desc, R.color.zinc_text_primary) { click() }.apply {
            background = Zui.rounded(context, context.getColor(R.color.zinc_surface_control), 24f)
            layoutParams = Zui.lp(Zui.dp(context, 48), Zui.dp(context, 48)).apply { marginStart = Zui.dp(context, 8) }
        })
    }
}

/**
 * Featured artwork (no real thumbnails exist for cast links, so nothing is faked): ink base, one
 * ember glow and the Z-cut seam — the logo's rising diagonal — fading from accent to clear.
 * Same in both themes (it is artwork, not a surface).
 */
class ArtDrawable(ctx: Context) : Drawable() {
    private val d = ctx.resources.displayMetrics.density
    private val base = Paint().apply { color = ctx.getColor(R.color.zinc_boot_bg) }
    private val glow = Paint(Paint.ANTI_ALIAS_FLAG)
    private val plum = Paint(Paint.ANTI_ALIAS_FLAG)
    private val panel = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0x66000000 }
    private val seam = Paint(Paint.ANTI_ALIAS_FLAG).apply { strokeWidth = 1.5f * d; style = Paint.Style.STROKE }
    private val path = Path()

    override fun draw(c: Canvas) {
        val b = RectF(bounds)
        c.drawRect(b, base)
        glow.shader = RadialGradient(b.left + b.width() * 0.62f, b.top + b.height() * 0.35f, b.width() * 0.5f,
            0x66CE3F1E, 0x00CE3F1E, Shader.TileMode.CLAMP)
        c.drawRect(b, glow)
        plum.shader = RadialGradient(b.left + b.width() * 0.12f, b.top, b.width() * 0.6f, 0x44963259, 0x00963259, Shader.TileMode.CLAMP)
        c.drawRect(b, plum)
        val x0 = b.left + b.width() * 0.70f; val x1 = b.left + b.width() * 0.84f
        path.reset()
        path.moveTo(x1, b.top); path.lineTo(b.right, b.top); path.lineTo(b.right, b.bottom); path.lineTo(x0, b.bottom); path.close()
        c.drawPath(path, panel)
        seam.shader = LinearGradient(x1, b.top, x0, b.bottom,
            intArrayOf(0x00F18250, 0xCCF18250.toInt(), 0x00CE3F1E), floatArrayOf(0f, 0.55f, 1f), Shader.TileMode.CLAMP)
        c.drawLine(x1, b.top, x0, b.bottom, seam)
    }

    override fun setAlpha(alpha: Int) = Unit
    override fun setColorFilter(colorFilter: ColorFilter?) = Unit
    @Deprecated("Deprecated in Java")
    override fun getOpacity() = PixelFormat.OPAQUE
}
