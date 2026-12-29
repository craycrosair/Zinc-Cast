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
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ProgressBar
import com.zinccast.app.R
import com.zinccast.app.core.ContinueWatching
import com.zinccast.app.core.MediaTitles
import com.zinccast.app.model.CastRecord
import com.zinccast.app.ui.kit.Zui
import com.zinccast.app.ui.kit.Zui.say
import com.zinccast.app.ui.kit.Zui.margins
import com.zinccast.app.ui.kit.ZType

/** Home's one context-aware slot (decision 6). Priority is decided by the caller from real state. */
sealed class Featured {
    data class Casting(
        val title: String, val tv: String, val positionMs: Long, val durationMs: Long?,
        val playing: Boolean, val buffering: Boolean,
        /** What is played, for its picture. */
        val uri: String? = null,
    ) : Featured()
    data class Lost(val title: String, val tv: String) : Featured()
    data class Resume(val item: ContinueWatching.Item) : Featured() {
        constructor(record: CastRecord) : this(itemOf(record))
        val record: CastRecord? get() = item.cast
    }
    data object Welcome : Featured()

    companion object {
        /** A cast on its own, where the videos on this phone aren't known. */
        fun itemOf(r: CastRecord) = ContinueWatching.Item(
            r.url, r.title, r.positionMs,
            r.durationMs?.takeIf { it > 0 }?.let { (r.positionMs.toFloat() / it).coerceIn(0f, 1f) },
            r.at, null, cast = r,
        )

        /** "Next episode", "12 min left", or where it was left if its length isn't known. */
        fun stateOf(item: ContinueWatching.Item): String {
            val length = item.cast?.durationMs ?: item.video?.durationMs ?: 0
            return when {
                item.isNext -> "Next episode"
                length > 0 -> "${((length - item.positionMs) / 60_000).coerceAtLeast(1)} min left"
                else -> "Paused at ${Zui.formatTime(item.positionMs)}"
            }
        }
    }
}

/**
 * Featured card (reference "Home"): the video's own picture under the Z-cut seam on top (brand
 * artwork where Android has no picture), then an info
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
    /** Go on with it on the TV or on this phone. */
    var onResume: ((ContinueWatching.Item, onTv: Boolean) -> Unit)? = null
    /** The picture was tapped: go on or start over? */
    var onAsk: ((ContinueWatching.Item) -> Unit)? = null

    /** How tall the picture is when there is one. */
    var pictureHeight = Zui.dp(context, 120)
        set(v) { if (v != field) { field = v; sizeArt() } }

    private val art = FrameLayout(context)
    private val picture = ImageView(context).apply { scaleType = ImageView.ScaleType.CENTER_CROP }
    private var hasPicture = false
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

    private fun resumeEyebrow(i: ContinueWatching.Item) = listOfNotNull(
        if (i.isNext) "Next episode" else "Paused ${Zui.relativeTime(i.at)}", i.episode, Zui.sourceLabel(i.uri),
    ).joinToString(" · ")

    /** The file on this phone whose picture is shown; null for the brand artwork. */
    private fun showPicture(uri: String?) {
        hasPicture = uri != null && android.os.Build.VERSION.SDK_INT >= 29
        art.getChildAt(1).visibility = if (hasPicture) VISIBLE else GONE
        VideoThumbs.into(picture, uri)
        sizeArt()
    }

    private fun sizeArt() {
        // Decoration alone stays a narrow band: it keeps the card short (R-03).
        val h = if (hasPicture) pictureHeight else Zui.dp(context, BAND_DP)
        val lp = art.layoutParams ?: return
        if (lp.height != h) { lp.height = h; art.requestLayout() }
    }

    init {
        orientation = VERTICAL
        background = Zui.surface(context, R.color.zinc_surface_card, 24f, R.color.zinc_line_subtle)
        clipToOutline = true
        art.background = ArtDrawable(context)
        art.addView(picture, FrameLayout.LayoutParams(-1, -1))
        art.addView(View(context).apply { background = ArtDrawable(context, overPicture = true) }, FrameLayout.LayoutParams(-1, -1))
        art.setOnClickListener {
            when (val s = state) {
                is Featured.Casting -> onOpenRemote?.invoke()
                is Featured.Resume -> onAsk?.invoke(s.item)
                else -> Unit
            }
        }
        addView(art, Zui.lp(h = Zui.dp(context, BAND_DP)))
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
        if (rendered && s == state && (s !is Featured.Resume || eyebrow.text.toString() == resumeEyebrow(s.item))) return
        rendered = true
        state = s
        actions.removeAllViews()
        val ctx = context
        fun show(v: View, on: Boolean) { v.visibility = if (on) VISIBLE else GONE }
        show(art, s !is Featured.Welcome)
        showPicture(when (s) {
            is Featured.Resume -> s.item.uri
            is Featured.Casting -> s.uri
            else -> null
        }?.takeIf { it.startsWith("content://media/") })
        val asks = s is Featured.Casting || (s is Featured.Resume && onAsk != null)
        art.isClickable = asks
        art.isFocusable = asks
        art.contentDescription = if (s is Featured.Casting) "Open remote" else "Resume or start over"
        art.importantForAccessibility = if (asks) IMPORTANT_FOR_ACCESSIBILITY_YES else IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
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
                val i = s.item
                eyebrow.text = resumeEyebrow(i)
                title.text = MediaTitles.display(i.title)
                show(meta, false)
                setProgress(i.positionMs, i.cast?.durationMs ?: i.video?.durationMs, remainingOnly = true)
                if (i.isNext) show(progressRow, false)
                addPrimary(if (i.isNext) "Play on TV" else "Resume on TV", R.drawable.ic_zinc_tv) {
                    onResume?.invoke(i, true) ?: i.cast?.let { onResumeOnTv?.invoke(it) }
                }
                addAlt("On phone", R.drawable.ic_zinc_phone) {
                    onResume?.invoke(i, false) ?: i.cast?.let { onPlayOnPhone?.invoke(it) }
                }
            }
            Featured.Welcome -> {
                // H5: one message, no buttons, no artwork. No slogan (content fundamentals).
                Zui.style(title, ZType.TITLE_M)
                title.text = "Welcome to Zinc Cast"
                meta.text = "Search for a video, or open Videos, Music, Photos or Live TV."
                show(meta, true); show(progressRow, false)
                contentDescription = null
            }
        }
        panel.contentDescription = null
    }

    private companion object { const val BAND_DP = 56 }

    private fun setProgress(pos: Long, dur: Long?, remainingOnly: Boolean = false) {
        val known = dur != null && dur > 0
        progressRow.visibility = if (known) VISIBLE else GONE
        if (!known) return
        progress.progress = ((pos.toDouble() / dur!!) * 1000).toInt().coerceIn(0, 1000)
        val left = (dur - pos).coerceAtLeast(0)
        timeLeft.say(if (remainingOnly) "${(left / 60_000).coerceAtLeast(1)} min left" else "${Zui.formatTime(pos)} / ${Zui.formatTime(dur)}")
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
 * Featured artwork (cast links have no picture, so nothing is faked): ink base, one
 * ember glow and the Z-cut seam — the logo's rising diagonal — fading from accent to clear.
 * Same in both themes (it is artwork, not a surface).
 */
class ArtDrawable(
    ctx: Context,
    /** Only the seam and its panel, to lie on a picture. */
    private val overPicture: Boolean = false,
) : Drawable() {
    private val d = ctx.resources.displayMetrics.density
    private val base = Paint().apply { color = ctx.getColor(R.color.zinc_boot_bg) }
    private val glow = Paint(Paint.ANTI_ALIAS_FLAG)
    private val plum = Paint(Paint.ANTI_ALIAS_FLAG)
    private val panel = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0x66000000 }
    private val seam = Paint(Paint.ANTI_ALIAS_FLAG).apply { strokeWidth = 1.5f * d; style = Paint.Style.STROKE }
    private val path = Path()

    override fun draw(c: Canvas) {
        val b = RectF(bounds)
        if (!overPicture) drawBase(c, b)
        val x0 = b.left + b.width() * 0.70f; val x1 = b.left + b.width() * 0.84f
        path.reset()
        path.moveTo(x1, b.top); path.lineTo(b.right, b.top); path.lineTo(b.right, b.bottom); path.lineTo(x0, b.bottom); path.close()
        c.drawPath(path, panel)
        seam.shader = LinearGradient(x1, b.top, x0, b.bottom,
            intArrayOf(0x00F18250, 0xCCF18250.toInt(), 0x00CE3F1E), floatArrayOf(0f, 0.55f, 1f), Shader.TileMode.CLAMP)
        c.drawLine(x1, b.top, x0, b.bottom, seam)
    }

    private fun drawBase(c: Canvas, b: RectF) {
        c.drawRect(b, base)
        glow.shader = RadialGradient(b.left + b.width() * 0.62f, b.top + b.height() * 0.35f, b.width() * 0.5f,
            0x66CE3F1E, 0x00CE3F1E, Shader.TileMode.CLAMP)
        c.drawRect(b, glow)
        plum.shader = RadialGradient(b.left + b.width() * 0.12f, b.top, b.width() * 0.6f, 0x44963259, 0x00963259, Shader.TileMode.CLAMP)
        c.drawRect(b, plum)
    }

    override fun setAlpha(alpha: Int) = Unit
    override fun setColorFilter(colorFilter: ColorFilter?) = Unit
    @Deprecated("Deprecated in Java")
    override fun getOpacity() = if (overPicture) PixelFormat.TRANSLUCENT else PixelFormat.OPAQUE
}
