package com.zinccast.app.ui.kit

import android.content.Context
import android.graphics.Canvas
import android.graphics.ColorFilter
import android.graphics.LinearGradient
import android.graphics.Outline
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.RectF
import android.graphics.RenderEffect
import android.graphics.RenderNode
import android.graphics.Shader
import android.graphics.drawable.Drawable
import android.os.Build
import android.provider.Settings
import android.view.View
import android.view.ViewOutlineProvider
import android.view.ViewTreeObserver
import android.widget.FrameLayout
import androidx.annotation.ColorRes
import androidx.annotation.RequiresApi
import com.zinccast.app.R
import com.zinccast.app.zinc

/**
 * Glass materials (docs/UX_AUDIT_AND_REMEDIATION.md, "Design system"): liquid (Android 13+: the rim
 * bends what is behind it, see [GlassLens]), frosted (Android 12) or solid.
 *
 * Glass is for the control layer only: Cast Dock, mini-player, Browser capsule, sheets, player
 * chrome. Content (artwork, lists, cards) stays solid. Every material has a solid fallback that
 * is used when blur is unavailable (Android < 12, software canvas), when the person turned on
 * Reduce transparency, or when Android's high-contrast text is on.
 */
enum class GlassMaterial(
    @ColorRes val tint: Int,
    @ColorRes val solid: Int,
    val blurDp: Float,
    /** Over liquid glass; thin, because [GlassLens] keeps what is behind it within reading contrast. */
    @ColorRes val liquidTint: Int = tint,
) {
    /** Navigation, Browser capsule, Cast Dock, mini-player. #14151B @ 78 %, blur 30. */
    CHROME(R.color.zinc_glass_chrome, R.color.zinc_glass_chrome_solid, 30f, R.color.zinc_glass_liquid),
    /** Sheets, menus, dialogs. #16171E @ 80 %, blur 40 (window blur). */
    SHEET(R.color.zinc_glass_sheet, R.color.zinc_glass_sheet_solid, 40f),
    /** Search and input controls. #14151B @ 80 % (proposed 70 %; raised for hint contrast), blur 24. */
    FIELD(R.color.zinc_glass_field, R.color.zinc_glass_chrome_solid, 24f, R.color.zinc_glass_liquid),
    /** Icon controls over artwork or video. #08080C @ 50 % (proposed 42 %; raised for 3:1 icons on white frames), blur 16. */
    CLEAR(R.color.zinc_glass_clear, R.color.zinc_media_scrim, 16f),
}

object ZincGlass {

    /** Reduce transparency = in-app setting OR Android's high-contrast text. Read live. */
    fun reduced(ctx: Context): Boolean {
        val highContrast = try {
            Settings.Secure.getInt(ctx.contentResolver, "high_text_contrast_enabled", 0) == 1
        } catch (_: Exception) {
            false
        }
        return ctx.zinc.prefs.reduceTransparency || highContrast
    }

    /** In-window backdrop blur needs RenderEffect (Android 12). */
    val backdropSupported: Boolean get() = Build.VERSION.SDK_INT >= Build.VERSION_CODES.S

    enum class Level { SOLID, FROSTED, LIQUID }

    /** The best glass this phone draws without losing smoothness; see [GlassBudget]. */
    fun level(ctx: Context): Level {
        if (!backdropSupported || reduced(ctx)) return Level.SOLID
        val best = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) Level.LIQUID else Level.FROSTED
        return minOf(best, GlassBudget.limit(ctx))
    }

    fun liveBlur(ctx: Context): Boolean = level(ctx) != Level.SOLID

    fun fill(ctx: Context, m: GlassMaterial, level: Level): Int = ctx.getColor(when (level) {
        Level.LIQUID -> m.liquidTint
        Level.FROSTED -> m.tint
        Level.SOLID -> m.solid
    })

    /**
     * The material's fill. [translucent] = drawn over a live blur; otherwise the solid fallback
     * (a translucent tint over unblurred content would hurt legibility).
     */
    fun fill(ctx: Context, m: GlassMaterial, translucent: Boolean): Int =
        ctx.getColor(if (translucent) m.tint else m.solid)

    /** Static glass background (no live blur): solid fill + top highlight + rim. */
    fun background(ctx: Context, m: GlassMaterial, radiusDp: Float, translucent: Boolean = false): GlassDrawable =
        GlassDrawable(ctx, fill(ctx, m, translucent), radiusDp, rim = m != GlassMaterial.CLEAR)
}

/**
 * Takes glass back a step for the rest of this run when it can't keep up: solid from the start on
 * phones Android calls low on memory, else one step whenever most of a second of pictures with moving
 * glass took too long. Android itself says how long each took ([watch]). Main thread only.
 */
object GlassBudget {
    private const val WINDOW = 45
    private const val LATE_NS = 40_000_000L      // under 25 pictures a second
    private const val VERY_LATE_NS = 90_000_000L // under 11: soon enough seen

    private var limit: ZincGlass.Level? = null
    private var glassAt = 0L
    private var frames = 0
    private var late = 0

    /** Counts the steps, so that glass on screen notices one. */
    var steps = 0
        private set

    fun limit(ctx: Context): ZincGlass.Level = limit ?: run {
        val am = ctx.getSystemService(Context.ACTIVITY_SERVICE) as android.app.ActivityManager
        (if (am.isLowRamDevice) ZincGlass.Level.SOLID else ZincGlass.Level.LIQUID).also { limit = it }
    }

    /** Moving glass is being drawn into the picture of now. */
    fun drew() { glassAt = android.os.SystemClock.uptimeMillis() }

    /** From now on [window]'s pictures are timed; it ends with the window. */
    fun watch(ctx: Context, window: android.view.Window) {
        if (!ZincGlass.backdropSupported) return
        window.addOnFrameMetricsAvailableListener({ _, m, _ ->
            if (m.getMetric(android.view.FrameMetrics.FIRST_DRAW_FRAME) == 0L &&
                android.os.SystemClock.uptimeMillis() - glassAt < 400) took(ctx, m.getMetric(android.view.FrameMetrics.TOTAL_DURATION))
        }, android.os.Handler(android.os.Looper.getMainLooper()))
    }

    /** A picture with moving glass took [ns]. */
    fun took(ctx: Context, ns: Long) {
        val weight = if (ns > VERY_LATE_NS) 3 else 1
        frames += weight
        if (ns > LATE_NS) late += weight
        if (frames < WINDOW) return
        val slow = late * 2 > frames
        frames = 0; late = 0
        val at = limit(ctx)
        if (slow && at != ZincGlass.Level.SOLID) {
            limit = ZincGlass.Level.entries[at.ordinal - 1]
            steps++
        }
    }

    @androidx.annotation.VisibleForTesting
    fun reset(to: ZincGlass.Level? = null) { limit = to; glassAt = 0; frames = 0; late = 0; steps++ }
}

/**
 * Rounded glass fill with a hairline rim that catches light from the top left and, weaker, at the
 * bottom right.
 * Also provides the outline, so views using it clip and cast elevation correctly.
 */
class GlassDrawable(
    ctx: Context,
    fillColor: Int,
    private val radiusDp: Float,
    private val rim: Boolean = true,
) : Drawable() {
    private val density = ctx.resources.displayMetrics.density
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = fillColor }
    private val rimPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE; strokeWidth = 0.75f * density; color = ctx.getColor(R.color.zinc_glass_rim)
    }
    private val light = ctx.getColor(R.color.zinc_glass_light)
    private val lightLow = ctx.getColor(R.color.zinc_glass_light_low)
    private val highlight = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = 1f * density }
    private val rect = RectF()

    var fillColor: Int
        get() = fill.color
        set(v) { fill.color = v; invalidateSelf() }

    private fun radius(): Float = (radiusDp * density).coerceAtMost(minOf(bounds.width(), bounds.height()) / 2f)

    override fun onBoundsChange(b: android.graphics.Rect) {
        // The light crosses at a slant that stays the same however wide the glass is.
        val slant = minOf(b.width(), b.height() * 3) * 0.35f
        highlight.shader = LinearGradient(b.left.toFloat(), b.top.toFloat(), b.left + slant, b.bottom.toFloat(),
            intArrayOf(light, light and 0x00FFFFFF, lightLow and 0x00FFFFFF, lightLow), floatArrayOf(0f, 0.45f, 0.6f, 1f), Shader.TileMode.CLAMP)
    }

    override fun draw(c: Canvas) {
        val r = radius()
        rect.set(bounds)
        c.drawRoundRect(rect, r, r, fill)
        if (rim) {
            val h = rimPaint.strokeWidth / 2
            rect.inset(h, h)
            c.drawRoundRect(rect, r - h, r - h, rimPaint)
            c.drawRoundRect(rect, r - h, r - h, highlight)
        }
    }

    override fun getOutline(outline: Outline) { outline.setRoundRect(bounds, radius()) }
    override fun setAlpha(alpha: Int) { fill.alpha = alpha; invalidateSelf() }
    override fun setColorFilter(colorFilter: ColorFilter?) = Unit
    @Deprecated("Deprecated in Java")
    override fun getOpacity() = PixelFormat.TRANSLUCENT
}

/** What [src] shows behind [host], recorded small, blurred and (Android 13+) bent. */
@RequiresApi(Build.VERSION_CODES.S)
internal class GlassBackdrop(private val host: View, private val material: GlassMaterial) {
    private val node = RenderNode("ZincGlass")
    private val locHost = IntArray(2)
    private val locSrc = IntArray(2)
    private var key: Any? = null

    val isRecorded: Boolean get() = node.hasDisplayList()

    /**
     * [lens] is asked for the bending effect only when [lensKey] or the level changes; its lengths
     * are in recorded pixels, [scaleOf] of a real one.
     */
    fun record(src: View, w: Int, h: Int, level: ZincGlass.Level, lensKey: Any, lens: (scale: Float) -> RenderEffect?) {
        val f = downsample(level)
        val density = host.resources.displayMetrics.density
        val nw = (w / f).toInt().coerceAtLeast(1); val nh = (h / f).toInt().coerceAtLeast(1)
        val now = listOf(level, nw, nh, lensKey)
        if (now != key) { // one effect, not a new one every frame
            key = now
            val blurDp = if (level == ZincGlass.Level.LIQUID) LIQUID_BLUR_DP else material.blurDp
            val radius = (blurDp * density / f).coerceAtLeast(1f)
            val blur = RenderEffect.createBlurEffect(radius, radius, Shader.TileMode.CLAMP)
            val bend = if (level == ZincGlass.Level.LIQUID) lens(1f / f) else null
            node.setRenderEffect(if (bend == null) blur else RenderEffect.createChainEffect(bend, blur))
        }
        node.setPosition(0, 0, nw, nh)
        host.getLocationInWindow(locHost); src.getLocationInWindow(locSrc)
        val rc = node.beginRecording(nw, nh)
        try {
            rc.scale(1f / f, 1f / f)
            rc.translate((locSrc[0] - locHost[0]).toFloat(), (locSrc[1] - locHost[1]).toFloat())
            rc.drawColor(host.context.getColor(R.color.zinc_surface_0))
            src.draw(rc)
        } finally {
            node.endRecording()
        }
        recordedAt = f
    }

    private var recordedAt = 1f

    fun draw(canvas: Canvas, clip: Path, alpha: Float = 1f) {
        node.setAlpha(alpha)
        canvas.save()
        canvas.clipPath(clip)
        canvas.scale(recordedAt, recordedAt)
        canvas.drawRenderNode(node)
        canvas.restore()
    }

    private companion object {
        const val LIQUID_BLUR_DP = 7f
        /**
         * Frosted: ⅛ size, 1/64 of the pixels, looks the same as ¼ under a blur this wide, and keeps
         * scrolling smooth. Liquid blurs less, so it needs more of them.
         */
        fun downsample(level: ZincGlass.Level) = if (level == ZincGlass.Level.LIQUID) 3f else 8f
    }
}

/**
 * A container whose background is glass over a live copy of [backdrop] (Android 12+: its display
 * list is re-recorded into a [RenderNode] with a [RenderEffect]; no bitmaps, no off-screen software
 * rendering). Children draw on top, sharp. It lights up under the finger.
 *
 * Rules: the backdrop must not contain this view (no nested blur); never use a WebView page as
 * the backdrop; at most three of these may be visible at once. Without live blur the solid
 * fallback colour is drawn instead.
 */
class GlassFrame(context: Context, material: GlassMaterial, var radiusDp: Float) : FrameLayout(context) {

    var material: GlassMaterial = material
        set(v) { field = v; behind = null; refreshMode() }

    private var backdrop: View? = null
    private val density = resources.displayMetrics.density
    private var level = ZincGlass.Level.SOLID
    private var stepsSeen = GlassBudget.steps
    private var fallback = body(ZincGlass.Level.SOLID)
    private var tint = body(ZincGlass.Level.FROSTED)
    private val clip = Path()
    private val clipRect = RectF()
    private val locSelf = IntArray(2)
    private val locSrc = IntArray(2)
    private var behind: Any? = null // GlassBackdrop (Android 12+), typed loosely so older devices never load it
    /** The recording no longer shows what is behind; the light under a finger doesn't change that. */
    private var stale = true
    private val touch = GlassTouch(this)

    private fun body(l: ZincGlass.Level) =
        GlassDrawable(context, ZincGlass.fill(context, material, l), radiusDp, material != GlassMaterial.CLEAR)

    private val preDraw = ViewTreeObserver.OnPreDrawListener {
        // Re-record only when something behind actually changed this frame (Android marks the
        // backdrop dirty when any descendant invalidates). Invalidating unconditionally kept an
        // idle screen redrawing at 60 fps — measured and fixed (docs/UX_AUDIT_AND_REMEDIATION.md).
        val src = backdrop
        if (isLiveBlur && isShown && src != null) {
            if (stepsSeen != GlassBudget.steps) refreshMode()
            val moved = moved()
            if (src.isDirty || moved) { stale = true; invalidate(); GlassBudget.drew() }
        }
        true
    }
    private var lastX = Int.MIN_VALUE
    private var lastY = Int.MIN_VALUE

    /** This glass moved relative to the backdrop (e.g. the Dock changed size or the keyboard shifted it). */
    private fun moved(): Boolean {
        val src = backdrop ?: return false
        getLocationInWindow(locSelf); src.getLocationInWindow(locSrc)
        val x = locSelf[0] - locSrc[0]; val y = locSelf[1] - locSrc[1]
        val changed = x != lastX || y != lastY
        lastX = x; lastY = y
        return changed
    }

    init {
        setWillNotDraw(false)
        outlineProvider = object : ViewOutlineProvider() {
            override fun getOutline(view: View, outline: Outline) {
                outline.setRoundRect(0, 0, view.width, view.height, (radiusDp * density).coerceAtMost(view.height / 2f))
            }
        }
        clipToOutline = true
        refreshMode()
    }

    /** The view whose pixels appear (blurred) behind this glass. Usually the screen content. */
    fun setBackdrop(v: View?) { backdrop = v; refreshMode() }

    /** Re-reads Reduce transparency and the theme colours (call after a settings change). */
    fun refreshMode() {
        stepsSeen = GlassBudget.steps
        stale = true
        level = if (backdrop != null) ZincGlass.level(context) else ZincGlass.Level.SOLID
        fallback = body(ZincGlass.Level.SOLID).apply { setBounds(0, 0, width, height) }
        tint = body(if (level == ZincGlass.Level.LIQUID) level else ZincGlass.Level.FROSTED).apply { setBounds(0, 0, width, height) }
        invalidate()
    }

    /** True when the blurred backdrop is being drawn (for diagnostics and tests). */
    val isLiveBlur: Boolean get() = level != ZincGlass.Level.SOLID

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        viewTreeObserver.addOnPreDrawListener(preDraw)
    }

    override fun onDetachedFromWindow() {
        viewTreeObserver.removeOnPreDrawListener(preDraw)
        behind = null
        super.onDetachedFromWindow()
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        fallback.setBounds(0, 0, w, h); tint.setBounds(0, 0, w, h)
        val r = (radiusDp * density).coerceAtMost(h / 2f)
        clipRect.set(0f, 0f, w.toFloat(), h.toFloat())
        clip.reset(); clip.addRoundRect(clipRect, r, r, Path.Direction.CW)
        stale = true
    }

    override fun draw(canvas: Canvas) {
        val src = backdrop
        if (isLiveBlur && src != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && canvas.isHardwareAccelerated && width > 0 && height > 0) {
            val b = (behind as? GlassBackdrop) ?: GlassBackdrop(this, material).also { behind = it }
            if (stale || !b.isRecorded) {
                val r = (radiusDp * density).coerceAtMost(height / 2f)
                b.record(src, width, height, level, r) { scale ->
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                        GlassLens.roundRect(context, width * scale, height * scale, r * scale, density * scale)
                    } else null
                }
                stale = false
            }
            b.draw(canvas, clip)
            tint.draw(canvas)
        } else {
            fallback.draw(canvas)
        }
        touch.draw(canvas)
        super.draw(canvas)
    }

    override fun drawableHotspotChanged(x: Float, y: Float) { super.drawableHotspotChanged(x, y); touch.at(x, y) }

    override fun setPressed(pressed: Boolean) {
        val was = isPressed
        super.setPressed(pressed)
        if (was != pressed) touch.press(pressed)
    }
}

/** The soft light under a finger that presses glass. */
internal class GlassTouch(private val host: View) {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val radius = 90f * host.resources.displayMetrics.density
    private var x = Float.NaN
    private var y = 0f
    private var t = 0f
    private var run: android.animation.ValueAnimator? = null

    fun at(px: Float, py: Float) { x = px; y = py; if (t > 0f) host.invalidate() }

    fun press(on: Boolean) {
        run?.cancel()
        if (com.zinccast.app.core.ZincMotion.reduced(host.context)) { t = if (on) 1f else 0f; host.invalidate(); return }
        run = android.animation.ValueAnimator.ofFloat(t, if (on) 1f else 0f).apply {
            duration = if (on) 90L else 320L
            addUpdateListener { t = it.animatedValue as Float; host.invalidate() }
            start()
        }
    }

    fun draw(c: Canvas) {
        if (t <= 0f || x.isNaN()) return
        if (paint.shader == null) {
            val light = host.context.getColor(R.color.zinc_glass_glow)
            paint.shader = android.graphics.RadialGradient(0f, 0f, radius, light, light and 0x00FFFFFF, Shader.TileMode.CLAMP)
        }
        paint.alpha = (255 * t).toInt()
        c.save()
        c.translate(x, y)
        c.drawCircle(0f, 0f, radius, paint)
        c.restore()
    }
}
