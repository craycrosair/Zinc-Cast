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
 * Frosted-glass materials (docs/UX_AUDIT_AND_REMEDIATION.md, "Design system").
 *
 * Glass is for the control layer only: Cast Dock, mini-player, Browser capsule, sheets, player
 * chrome. Content (artwork, lists, cards) stays solid. Every material has a solid fallback that
 * is used when blur is unavailable (Android < 12, software canvas), when the person turned on
 * Reduce transparency, or when Android's high-contrast text is on.
 */
enum class GlassMaterial(@ColorRes val tint: Int, @ColorRes val solid: Int, val blurDp: Float) {
    /** Navigation, Browser capsule, Cast Dock, mini-player. #14151B @ 78 %, blur 30. */
    CHROME(R.color.zinc_glass_chrome, R.color.zinc_glass_chrome_solid, 30f),
    /** Sheets, menus, dialogs. #14151B @ 86 %, blur 40 (window blur). */
    SHEET(R.color.zinc_glass_sheet, R.color.zinc_glass_sheet_solid, 40f),
    /** Search and input controls. #14151B @ 80 % (proposed 70 %; raised for hint contrast), blur 24. */
    FIELD(R.color.zinc_glass_field, R.color.zinc_glass_chrome_solid, 24f),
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

    fun liveBlur(ctx: Context): Boolean = backdropSupported && !reduced(ctx)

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
 * Rounded glass fill with a 1 dp top highlight that fades out by mid-height and a hairline rim.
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
    private val highlightColor = ctx.getColor(R.color.zinc_glass_highlight)
    private val highlight = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = 1f * density }
    private val rect = RectF()

    var fillColor: Int
        get() = fill.color
        set(v) { fill.color = v; invalidateSelf() }

    private fun radius(): Float = (radiusDp * density).coerceAtMost(minOf(bounds.width(), bounds.height()) / 2f)

    override fun onBoundsChange(b: android.graphics.Rect) {
        highlight.shader = LinearGradient(0f, b.top.toFloat(), 0f, b.top + b.height() * 0.5f,
            highlightColor, highlightColor and 0x00FFFFFF, Shader.TileMode.CLAMP)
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

/**
 * A container whose background is frosted glass over a live, blurred copy of [backdrop]
 * (Android 12+: the backdrop's display list is re-recorded into a [RenderNode] with a blur
 * [RenderEffect]; no bitmaps, no off-screen software rendering). Children draw on top, unblurred.
 *
 * Rules: the backdrop must not contain this view (no nested blur); never use a WebView page as
 * the backdrop; at most three of these may be visible at once. Without live blur the solid
 * fallback colour is drawn instead.
 */
class GlassFrame(context: Context, material: GlassMaterial, var radiusDp: Float) : FrameLayout(context) {

    var material: GlassMaterial = material
        set(v) { field = v; refreshMode() }

    private var backdrop: View? = null
    private val density = resources.displayMetrics.density
    private var fallback = GlassDrawable(context, ZincGlass.fill(context, material, false), radiusDp, material != GlassMaterial.CLEAR)
    private var tint = GlassDrawable(context, ZincGlass.fill(context, material, true), radiusDp, material != GlassMaterial.CLEAR)
    private var live = false
    private val clip = Path()
    private val clipRect = RectF()
    private val locSelf = IntArray(2)
    private val locSrc = IntArray(2)
    private var node: Any? = null // RenderNode (API 29+), typed loosely so older devices never load it
    private var effectRadius = Float.NaN

    private val preDraw = ViewTreeObserver.OnPreDrawListener {
        // Re-record only when something behind actually changed this frame (Android marks the
        // backdrop dirty when any descendant invalidates). Invalidating unconditionally kept an
        // idle screen redrawing at 60 fps — measured and fixed (docs/UX_AUDIT_AND_REMEDIATION.md).
        val src = backdrop
        if (live && isShown && src != null && (src.isDirty || moved())) invalidate()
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
        fallback = GlassDrawable(context, ZincGlass.fill(context, material, false), radiusDp, material != GlassMaterial.CLEAR)
        tint = GlassDrawable(context, ZincGlass.fill(context, material, true), radiusDp, material != GlassMaterial.CLEAR)
        live = backdrop != null && ZincGlass.liveBlur(context)
        invalidate()
    }

    /** True when the blurred backdrop is being drawn (for diagnostics and tests). */
    val isLiveBlur: Boolean get() = live

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        viewTreeObserver.addOnPreDrawListener(preDraw)
    }

    override fun onDetachedFromWindow() {
        viewTreeObserver.removeOnPreDrawListener(preDraw)
        super.onDetachedFromWindow()
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        fallback.setBounds(0, 0, w, h); tint.setBounds(0, 0, w, h)
        val r = (radiusDp * density).coerceAtMost(h / 2f)
        clipRect.set(0f, 0f, w.toFloat(), h.toFloat())
        clip.reset(); clip.addRoundRect(clipRect, r, r, Path.Direction.CW)
    }

    override fun draw(canvas: Canvas) {
        val src = backdrop
        if (live && src != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && canvas.isHardwareAccelerated && width > 0 && height > 0) {
            drawBlur(canvas, src)
            tint.draw(canvas)
        } else {
            fallback.draw(canvas)
        }
        super.draw(canvas)
    }

    @RequiresApi(Build.VERSION_CODES.S)
    private fun drawBlur(canvas: Canvas, src: View) {
        val n = (node as? RenderNode) ?: RenderNode("ZincGlass").also {
            node = it
        }
        // Downsampled backdrop (⅛ size, 1/64 of the pixels): at these blur radii the result is
        // indistinguishable from ¼ size, and the Dock re-blurs on every scroll frame, so this is
        // what keeps scrolling under it smooth.
        val f = DOWNSAMPLE
        val w = (width / f).toInt().coerceAtLeast(1); val h = (height / f).toInt().coerceAtLeast(1)
        val radius = (material.blurDp * density / f).coerceAtLeast(1f)
        if (radius != effectRadius) { // one effect per material, not a new one every frame
            effectRadius = radius
            n.setRenderEffect(RenderEffect.createBlurEffect(radius, radius, Shader.TileMode.CLAMP))
        }
        n.setPosition(0, 0, w, h)
        getLocationInWindow(locSelf); src.getLocationInWindow(locSrc)
        val rc = n.beginRecording(w, h)
        try {
            rc.scale(1f / f, 1f / f)
            rc.translate((locSrc[0] - locSelf[0]).toFloat(), (locSrc[1] - locSelf[1]).toFloat())
            rc.drawColor(context.getColor(R.color.zinc_surface_0))
            src.draw(rc)
        } finally {
            n.endRecording()
        }
        canvas.save()
        canvas.clipPath(clip)
        canvas.scale(f, f)
        canvas.drawRenderNode(n)
        canvas.restore()
    }

    private companion object {
        const val DOWNSAMPLE = 8f
    }
}
