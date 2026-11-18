package com.zinccast.app.ui.components

import android.content.Context
import android.graphics.Canvas
import android.graphics.ColorFilter
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.drawable.Drawable
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ProgressBar
import com.zinccast.app.R
import com.zinccast.app.model.CastRecord
import com.zinccast.app.ui.kit.Zui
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
 * Featured card: eyebrow → title (title-l, 2 lines) → meta → progress → one primary (TV) and one
 * alternative (phone). The right side carries the Z-cut: a panel whose edge is the logo's
 * diagonal with a fading seam line. Large text (≥ 1.3) stacks the buttons full width.
 */
class FeaturedCardView(context: Context) : FrameLayout(context) {

    var onOpenRemote: (() -> Unit)? = null
    var onTogglePlay: (() -> Unit)? = null
    var onReconnect: (() -> Unit)? = null
    var onStop: (() -> Unit)? = null
    var onResumeOnTv: ((CastRecord) -> Unit)? = null
    var onPlayOnPhone: ((CastRecord) -> Unit)? = null

    private val content = Zui.vbox(context)
    private val eyebrow = Zui.text(context, ZType.EYEBROW, R.color.zinc_accent, "", 1)
    private val title = Zui.text(context, ZType.TITLE_L, value = "", lines = 2)
    private val meta = Zui.text(context, ZType.META, R.color.zinc_text_secondary, "", 3)
    private val progress = ProgressBar(context, null, android.R.attr.progressBarStyleHorizontal)
    private val times = Zui.hbox(context)
    private val timeNow = Zui.text(context, ZType.NUMERIC, R.color.zinc_text_secondary)
    private val timeEnd = Zui.text(context, ZType.NUMERIC, R.color.zinc_text_secondary)
    private val actions = Zui.hbox(context)
    private val largeText = context.resources.configuration.fontScale >= 1.3f

    var state: Featured = Featured.Welcome
        private set

    init {
        background = ZCutDrawable(context)
        clipToOutline = true
        elevation = Zui.dpf(context, 2f)
        minimumHeight = Zui.dp(context, 236)
        content.apply {
            gravity = Gravity.BOTTOM
            setPadding(Zui.dp(context, 20), Zui.dp(context, 20), Zui.dp(context, 20), Zui.dp(context, 20))
            layoutParams = LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT)
            minimumHeight = Zui.dp(context, 236)
        }
        content.addView(eyebrow.apply { setPadding(0, 0, 0, Zui.dp(context, 6)) })
        content.addView(title.apply {
            layoutParams = Zui.lp().apply { marginEnd = if (largeText) 0 else Zui.dp(context, 96) }
        })
        content.addView(meta.apply { setPadding(0, Zui.dp(context, 6), Zui.dp(context, 64), 0) })
        progress.apply {
            max = 1000
            progressTintList = android.content.res.ColorStateList.valueOf(context.getColor(R.color.zinc_accent))
            progressBackgroundTintList = android.content.res.ColorStateList.valueOf(context.getColor(R.color.zinc_track))
            layoutParams = Zui.lp(h = Zui.dp(context, 3)).apply { topMargin = Zui.dp(context, 14); marginEnd = Zui.dp(context, 80) }
            importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
        }
        content.addView(progress)
        times.layoutParams = Zui.lp().apply { topMargin = Zui.dp(context, 6); marginEnd = Zui.dp(context, 80) }
        times.addView(timeNow); times.addView(Zui.flex(context)); times.addView(timeEnd)
        content.addView(times)
        actions.layoutParams = Zui.lp().apply { topMargin = Zui.dp(context, 16) }
        if (largeText) actions.orientation = LinearLayout.VERTICAL
        content.addView(actions)
        addView(content)
        render(Featured.Welcome)
    }

    fun render(s: Featured) {
        state = s
        actions.removeAllViews()
        val ctx = context
        fun show(v: View, on: Boolean) { v.visibility = if (on) VISIBLE else GONE }
        when (s) {
            is Featured.Casting -> {
                eyebrow.text = if (s.buffering) "/ Buffering on ${s.tv}" else "/ Playing on ${s.tv}"
                eyebrow.setTextColor(ctx.getColor(R.color.zinc_accent))
                title.text = s.title
                meta.text = if (s.playing || s.buffering) "On your TV" else "Paused on your TV"
                setProgress(s.positionMs, s.durationMs, frozen = false)
                addPrimary("Open remote", R.drawable.ic_zinc_remote) { onOpenRemote?.invoke() }
                if (!s.buffering) addIconAlt(if (s.playing) R.drawable.ic_zinc_pause else R.drawable.ic_zinc_play,
                    if (s.playing) "Pause" else "Play") { onTogglePlay?.invoke() }
            }
            is Featured.Lost -> {
                eyebrow.text = "Connection lost"
                eyebrow.setTextColor(ctx.getColor(R.color.zinc_status_warning))
                title.text = s.title
                meta.text = "${s.tv} stopped responding. Is it switched on and on this Wi-Fi?"
                show(progress, false); show(times, false)
                addPrimary("Reconnect", R.drawable.ic_zinc_refresh) { onReconnect?.invoke() }
                addAlt("Stop", R.drawable.ic_zinc_stop) { onStop?.invoke() }
            }
            is Featured.Resume -> {
                val r = s.record
                eyebrow.text = "Continue watching"
                eyebrow.setTextColor(ctx.getColor(R.color.zinc_accent))
                title.text = r.title
                val left = r.durationMs?.let { ((it - r.positionMs) / 60_000).coerceAtLeast(1) }
                meta.text = listOfNotNull(Zui.displayHost(r.url), left?.let { "$it min left" }).joinToString(" · ")
                setProgress(r.positionMs, r.durationMs, frozen = true)
                addPrimary("Resume on TV", R.drawable.ic_zinc_tv) { onResumeOnTv?.invoke(r) }
                addAlt("This phone", R.drawable.ic_zinc_phone) { onPlayOnPhone?.invoke(r) }
            }
            Featured.Welcome -> {
                // H5: one message, no buttons. No slogan (content fundamentals).
                eyebrow.text = ""
                show(eyebrow, false)
                title.text = "Welcome to Zinc Cast"
                meta.text = "Search above, or add sources in Library and Live."
                show(progress, false); show(times, false)
                show(actions, false)
                contentDescription = null
                return
            }
        }
        show(eyebrow, true); show(actions, true)
    }

    private fun setProgress(pos: Long, dur: Long?, frozen: Boolean) {
        val known = dur != null && dur > 0
        progress.visibility = if (known) VISIBLE else GONE
        times.visibility = if (known) VISIBLE else GONE
        if (!known) return
        progress.progress = ((pos.toDouble() / dur!!) * 1000).toInt().coerceIn(0, 1000)
        progress.progressTintList = android.content.res.ColorStateList.valueOf(
            context.getColor(if (frozen) R.color.zinc_text_tertiary else R.color.zinc_accent))
        timeNow.text = Zui.formatTime(pos); timeEnd.text = Zui.formatTime(dur)
    }

    fun updatePosition(pos: Long, dur: Long?) {
        val s = state as? Featured.Casting ?: return
        state = s.copy(positionMs = pos, durationMs = dur ?: s.durationMs)
        setProgress(pos, dur ?: s.durationMs, frozen = false)
    }

    private fun addPrimary(label: String, icon: Int, click: () -> Unit) {
        actions.addView(Zui.primaryButton(context, label, icon) { click() }.apply {
            layoutParams = if (largeText) Zui.lp(h = Zui.dp(context, 60)) else Zui.lp(ViewGroup.LayoutParams.WRAP_CONTENT, Zui.dp(context, 48))
        })
    }

    private fun addAlt(label: String, icon: Int, click: () -> Unit) {
        actions.addView(Zui.secondaryButton(context, label, icon) { click() }.apply {
            layoutParams = if (largeText) Zui.lp(h = Zui.dp(context, 60)).apply { topMargin = Zui.dp(context, 8) }
            else Zui.lp(ViewGroup.LayoutParams.WRAP_CONTENT, Zui.dp(context, 48)).apply { marginStart = Zui.dp(context, 8) }
        })
    }

    private fun addIconAlt(icon: Int, desc: String, click: () -> Unit) {
        actions.addView(Zui.iconButton(context, icon, desc, R.color.zinc_text_primary) { click() }.apply {
            background = Zui.rounded(context, context.getColor(R.color.zinc_surface_control), 24f)
            layoutParams = Zui.lp(Zui.dp(context, 48), Zui.dp(context, 48)).apply { marginStart = Zui.dp(context, 8) }
        })
    }
}

/**
 * Card surface with the Z-cut: a darker panel on the right whose left edge follows the logo's
 * diagonal (rising to the right), and a 1.5 dp seam along that edge fading from accent to clear.
 * One large instance per screen (design system "Shape — the Z-cut").
 */
class ZCutDrawable(private val ctx: Context) : Drawable() {
    private val d = ctx.resources.displayMetrics.density
    private val base = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = ctx.getColor(R.color.zinc_surface_card) }
    private val panel = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = ctx.getColor(R.color.zinc_surface_0) }
    private val seam = Paint(Paint.ANTI_ALIAS_FLAG).apply { strokeWidth = 1.5f * d; style = Paint.Style.STROKE }
    private val glow = Paint(Paint.ANTI_ALIAS_FLAG)
    private val path = Path()
    private val rect = RectF()

    override fun draw(c: Canvas) {
        val b = bounds; val r = 28 * d
        rect.set(b); path.reset(); path.addRoundRect(rect, r, r, Path.Direction.CW)
        c.save(); c.clipPath(path)
        c.drawRect(rect, base)
        // ambient plum glow, top-left, ≤ 55 % (one per screen)
        glow.shader = android.graphics.RadialGradient(b.left + b.width() * 0.15f, b.top.toFloat(), b.width() * 0.8f,
            (0x38963259).toInt(), 0x00963259, Shader.TileMode.CLAMP)
        c.drawRect(rect, glow)
        // Z-cut panel: edge from (x0, bottom) to (x1, top), x1 > x0
        val x0 = b.left + b.width() * 0.66f; val x1 = b.left + b.width() * 0.80f
        val p = Path().apply { moveTo(x1, b.top.toFloat()); lineTo(b.right.toFloat(), b.top.toFloat()); lineTo(b.right.toFloat(), b.bottom.toFloat()); lineTo(x0, b.bottom.toFloat()); close() }
        panel.alpha = 150
        c.drawPath(p, panel)
        seam.shader = LinearGradient(x1, b.top.toFloat(), x0, b.bottom.toFloat(),
            intArrayOf(0x00F18250, 0xCCF18250.toInt(), 0x00CE3F1E), floatArrayOf(0f, 0.55f, 1f), Shader.TileMode.CLAMP)
        c.drawLine(x1, b.top.toFloat(), x0, b.bottom.toFloat(), seam)
        c.restore()
    }

    override fun getOutline(outline: android.graphics.Outline) { outline.setRoundRect(bounds, 28 * d) }
    override fun setAlpha(alpha: Int) = Unit
    override fun setColorFilter(colorFilter: ColorFilter?) = Unit
    @Deprecated("Deprecated in Java")
    override fun getOpacity() = PixelFormat.TRANSLUCENT
}
