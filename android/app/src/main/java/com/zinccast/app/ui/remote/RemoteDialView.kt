package com.zinccast.app.ui.remote

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.drawable.Drawable
import android.os.Bundle
import android.view.HapticFeedbackConstants
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.animation.OvershootInterpolator
import androidx.annotation.DrawableRes
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.accessibility.AccessibilityNodeInfoCompat
import androidx.core.view.accessibility.AccessibilityNodeInfoCompat.AccessibilityActionCompat
import androidx.customview.widget.ExploreByTouchHelper
import com.zinccast.app.R
import com.zinccast.app.core.ZincMotion
import com.zinccast.app.ui.kit.Wedge
import com.zinccast.app.ui.kit.Zui
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * The round remote: the round menu's wedges closed into a full circle, for one thumb. The inner
 * ring holds volume (up and down, repeating while held) and skipping (left and right), the outer
 * one four more keys, the middle play and pause. Turning anywhere on the rings moves through the
 * video. What a key shows and does is set from outside ([set], [onKey]); geometry and touch are in
 * [DialGeometry].
 */
class RemoteDialView(context: Context) : View(context) {

    data class Key(
        @DrawableRes val icon: Int,
        /** What a screen reader says. */
        val says: String,
        val label: String? = null,
        val enabled: Boolean = true,
        /** In use now, like subtitles that are on. */
        val on: Boolean = false,
        val danger: Boolean = false,
    )

    /** A key was pressed; again and again while a repeating one is held. */
    var onKey: ((DialGeometry.Zone) -> Unit)? = null

    /** This press of [onKey] comes from a key that is held, not from another tap. */
    val isHolding: Boolean get() = repeated && held != null
    /** The rings are turned: it begins, moves by degrees, and ends ([Turn.end] false: given up). */
    var onTurn: Turn? = null

    interface Turn {
        /** False if there is nothing to move through. */
        fun begin(): Boolean
        fun by(degrees: Float)
        fun end(take: Boolean)
    }

    private val keys = arrayOfNulls<Key>(DialGeometry.Zone.entries.size)
    private val icons = arrayOfNulls<Drawable>(keys.size)
    private val press = FloatArray(keys.size)
    private val density = resources.displayMetrics.density
    private val wedge = Wedge()
    private val paths = Array(keys.size) { Path() }
    private val bounds = Array(keys.size) { Rect() }
    private var u = 1f
    private var c = 0f

    private val ink = context.getColor(R.color.zinc_text_primary)
    private val quiet = context.getColor(R.color.zinc_text_secondary_glass)
    private val accent = context.getColor(R.color.zinc_accent)
    private val accentText = context.getColor(R.color.zinc_accent_text)
    private val danger = context.getColor(R.color.zinc_status_danger)
    private val sheet = context.getColor(R.color.zinc_glass_sheet_solid)
    private val body = blend(sheet, ink, 0.055f)
    private val bodyOn = blend(sheet, accent, 0.14f)
    private val bodyPressed = blend(sheet, accent, 0.30f)

    private val rimColor = context.getColor(R.color.zinc_glass_rim)
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val rim = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = 0.85f * density; color = context.getColor(R.color.zinc_glass_rim) }
    private val lit = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = 1.35f * density; strokeCap = Paint.Cap.ROUND }
    private val light = context.getColor(R.color.zinc_glass_light)
    private val core = Paint(Paint.ANTI_ALIAS_FLAG)
    private val track = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = 3.5f * density; color = context.getColor(R.color.zinc_track) }
    private val done = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = 3.5f * density; strokeCap = Paint.Cap.ROUND; color = accent }
    private val bead = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = 5f * density; strokeCap = Paint.Cap.ROUND; color = accent }
    private val focus = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = 2f * density; color = accent }
    private val words = Paint(Paint.ANTI_ALIAS_FLAG).apply { textAlign = Paint.Align.CENTER; typeface = Zui.typeface(context, 600) }
    private val ring = RectF()
    private val glyph = context.getColor(R.color.zinc_text_on_accent)
    private val playIcon = ContextCompat.getDrawable(context, R.drawable.ic_zinc_play)!!.mutate().apply { setTint(glyph) }
    private val pauseIcon = ContextCompat.getDrawable(context, R.drawable.ic_zinc_pause)!!.mutate().apply { setTint(glyph) }

    /** How far the video is (0 to 1), or null where that isn't known. */
    var progress: Float? = null
        set(v) { if (v != field) { field = v; invalidate() } }
    var playing = false
        set(v) { if (v != field) { field = v; describeCore() } }
    /** The TV is loading: the ring round the middle runs. */
    var busy = false
        set(v) { if (v != field) { field = v; describeCore() } }
    /** Pressed, and the TV hasn't followed yet: the ring runs, the button works on. */
    var waiting = false
        set(v) { if (v != field) { field = v; invalidate() } }
    /** Whether the middle does anything. */
    var coreEnabled = true
        set(v) { if (v != field) { field = v; describeCore() } }

    private fun describeCore() { helper.invalidateVirtualView(DialGeometry.Zone.CORE.ordinal); invalidate() }

    fun set(zone: DialGeometry.Zone, key: Key?) {
        val i = zone.ordinal
        if (keys[i] == key) return
        if (keys[i]?.icon != key?.icon) icons[i] = key?.let { ContextCompat.getDrawable(context, it.icon)!!.mutate() }
        keys[i] = key
        helper.invalidateVirtualView(i)
        invalidate()
    }

    private fun works(z: DialGeometry.Zone) = if (z == DialGeometry.Zone.CORE) coreEnabled else keys[z.ordinal]?.enabled == true

    // ---------------------------------------------------------------- size

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val w = MeasureSpec.getSize(widthMeasureSpec)
        val h = if (MeasureSpec.getMode(heightMeasureSpec) == MeasureSpec.UNSPECIFIED) w else MeasureSpec.getSize(heightMeasureSpec)
        val side = min(min(w, h), Zui.dp(context, MAX_DP))
        setMeasuredDimension(side, side)
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        c = w / 2f
        u = w / DialGeometry.SIZE
        for (z in DialGeometry.Zone.entries) {
            val i = z.ordinal
            if (z == DialGeometry.Zone.CORE) paths[i].apply { reset(); addCircle(c, c, DialGeometry.CORE_R * u, Path.Direction.CW) }
            else paths[i].set(wedge.build(c, c, z.r1 * u, z.r2 * u, z.start + z.gap / 2f, z.sweep - z.gap, z.filletIn * u, z.filletOut * u))
            val b = RectF(); paths[i].computeBounds(b, true); b.roundOut(bounds[i])
        }
        core.shader = LinearGradient(0f, c - DialGeometry.CORE_R * u, 0f, c + DialGeometry.CORE_R * u,
            context.getColor(R.color.zinc_cta_top), context.getColor(R.color.zinc_cta_bottom), Shader.TileMode.CLAMP)
        lit.shader = LinearGradient(c * 0.4f, 0f, c * 1.6f, w.toFloat(), light, light and 0x24FFFFFF, Shader.TileMode.CLAMP)
    }

    // ---------------------------------------------------------------- the way in

    private var appeared = 1f

    /** The wedges come out from the middle, one after the other. */
    fun appear() {
        if (ZincMotion.reduced(context)) return
        appeared = 0f
        android.animation.ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 420
            addUpdateListener { appeared = it.animatedValue as Float; invalidate() }
            start()
        }
    }

    // ---------------------------------------------------------------- drawing

    override fun onDraw(canvas: Canvas) {
        var moving = false
        val still = ZincMotion.reduced(context)
        for (z in DialGeometry.Zone.entries) {
            val i = z.ordinal
            val want = if (held == z || flash == z) 1f else 0f
            val v = press[i] + (want - press[i]) * 0.35f
            press[i] = if (still || abs(want - v) < 0.01f) want else { moving = true; v }
            if (z == DialGeometry.Zone.CORE) continue
            drawKey(canvas, z, i)
        }
        drawCore(canvas)
        if (turning) {
            ring.set(c - BEAD_R * u, c - BEAD_R * u, c + BEAD_R * u, c + BEAD_R * u)
            canvas.drawArc(ring, turnAt - 7f, 14f, false, bead)
        }
        if (moving || ((busy || waiting) && isShown && !still)) postInvalidateOnAnimation()
    }

    private val spring = OvershootInterpolator(1.4f)

    private fun drawKey(canvas: Canvas, z: DialGeometry.Zone, i: Int) {
        val key = keys[i] ?: return
        val p = ((appeared * 1.7f) - i * 0.09f).coerceIn(0f, 1f)
        if (p <= 0f) return
        val s = 0.8f + 0.2f * spring.getInterpolation(p) + 0.012f * press[i]
        val a = p * when { !key.enabled -> 0.4f; turning -> 0.55f; else -> 1f }
        canvas.save()
        canvas.scale(s, s, c, c)
        fill.color = blend(if (key.on) bodyOn else body, bodyPressed, press[i])
        fill.alpha = (255 * a).toInt()
        canvas.drawPath(paths[i], fill)
        rim.color = if (key.on) accent else rimColor
        rim.alpha = (Color.alpha(if (key.on) 0x52FFFFFF else rim.color) * a).toInt()
        canvas.drawPath(paths[i], rim)
        // The light on the outer edge.
        val r = z.r2 * u
        ring.set(c - r, c - r, c + r, c + r)
        val (from, over) = wedge.outerEdge(r, z.start + z.gap / 2f, z.sweep - z.gap, z.filletOut * u)
        lit.alpha = (255 * a).toInt()
        canvas.drawArc(ring, from, over, false, lit)
        if (focused == i) canvas.drawPath(paths[i], focus)

        val mid = Math.toRadians((z.start + z.sweep / 2f).toDouble())
        val x = c + (z.contentR * u * cos(mid)).toFloat()
        val y = c + (z.contentR * u * sin(mid)).toFloat()
        val d = icons[i] ?: return canvas.restore()
        val size = z.iconDp * density * (1f + 0.2f * press[i])
        words.textSize = LABEL_SP * resources.displayMetrics.scaledDensity
        // Large text stays inside the wedge.
        val room = z.labelRoom * u
        val label = key.label
        if (label != null) { val w = words.measureText(label); if (w > room) words.textSize *= (room / w * 0.98f).coerceAtLeast(0.7f) }
        val textH = if (label != null) words.descent() - words.ascent() else 0f
        val top = y - (size + (if (label != null) 2f * density + textH else 0f)) / 2f
        d.setTint(when { key.danger -> danger; key.on -> accentText; else -> ink })
        d.alpha = (255 * a).toInt()
        d.setBounds((x - size / 2).roundToInt(), top.roundToInt(), (x + size / 2).roundToInt(), (top + size).roundToInt())
        d.draw(canvas)
        if (label != null) {
            words.color = if (key.danger) danger else if (key.on) accentText else quiet
            words.alpha = (255 * a).toInt()
            var text: CharSequence = label
            if (words.measureText(label) > room) text = android.text.TextUtils.ellipsize(label, android.text.TextPaint(words), room, android.text.TextUtils.TruncateAt.END)
            canvas.drawText(text, 0, text.length, x, top + size + 2f * density - words.ascent(), words)
        }
        canvas.restore()
    }

    private fun drawCore(canvas: Canvas) {
        val i = DialGeometry.Zone.CORE.ordinal
        val r = DialGeometry.CORE_R * u
        val s = 1f - 0.07f * press[i]
        val a = if (coreEnabled) 255 else 100
        canvas.save()
        canvas.scale(s, s, c, c)
        core.alpha = a
        canvas.drawCircle(c, c, r, core)
        val d = if (playing) pauseIcon else playIcon
        val h = r * 0.36f
        d.alpha = if (busy) 120 else a
        d.setBounds((c - h).roundToInt(), (c - h).roundToInt(), (c + h).roundToInt(), (c + h).roundToInt())
        d.draw(canvas)
        canvas.restore()
        val pr = DialGeometry.PROGRESS_R * u
        ring.set(c - pr, c - pr, c + pr, c + pr)
        val f = progress
        if (busy || waiting) {
            canvas.drawCircle(c, c, pr, track)
            val t = if (ZincMotion.reduced(context)) 0f else (android.os.SystemClock.uptimeMillis() % 900) / 900f
            canvas.drawArc(ring, -90f + 360f * t, 80f, false, done)
        } else if (f != null) {
            canvas.drawCircle(c, c, pr, track)
            if (f > 0f) canvas.drawArc(ring, -90f, 360f * f.coerceIn(0.004f, 1f), false, done)
        }
        if (focused == i) canvas.drawCircle(c, c, pr + 4f * density, focus)
    }

    private fun blend(from: Int, to: Int, t: Float) = androidx.core.graphics.ColorUtils.blendARGB(from, to, t.coerceIn(0f, 1f))

    // ---------------------------------------------------------------- touch

    private var held: DialGeometry.Zone? = null
    private var flash: DialGeometry.Zone? = null
    private var pointer = -1
    private var angle = 0f
    private var turned = 0f
    private var clicks = 0
    private var turning = false
    private var turnAt = 0f
    private var repeated = false

    private val again = object : Runnable {
        override fun run() {
            val z = held ?: return
            repeated = true
            fire(z)
            postDelayed(this, REPEAT_MS)
        }
    }
    private val unflash = Runnable { flash = null; invalidate() }

    private fun fire(z: DialGeometry.Zone) {
        performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
        onKey?.invoke(z)
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(e: MotionEvent): Boolean {
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                val z = DialGeometry.zoneAt((e.x - c) / u, (e.y - c) / u) ?: return false
                parent?.requestDisallowInterceptTouchEvent(true)
                pointer = e.getPointerId(0)
                angle = DialGeometry.angle(e.x - c, e.y - c)
                turned = 0f; repeated = false
                held = z.takeIf(::works)
                if (z.repeats && held != null) postDelayed(again, HOLD_MS)
                // A key can be pressed where the rings are turned from, also one that does nothing itself.
                invalidate()
            }
            MotionEvent.ACTION_MOVE -> {
                val i = e.findPointerIndex(pointer); if (i < 0) return true
                val x = e.getX(i) - c; val y = e.getY(i) - c
                if (held == DialGeometry.Zone.CORE || repeated) return true
                val now = DialGeometry.angle(x, y)
                val by = DialGeometry.between(angle, now)
                angle = now
                turned += by
                if (!turning && abs(turned) > TURN_DEG && onTurn?.begin() == true) {
                    turning = true; clicks = 0; removeCallbacks(again); held = null
                }
                if (turning) {
                    turnAt = now
                    onTurn?.by(by)
                    val at = (turned / CLICK_DEG).toInt()
                    if (at != clicks) { clicks = at; performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK) }
                    invalidate()
                }
            }
            MotionEvent.ACTION_UP -> {
                val z = held
                val wasTurning = turning
                val x = (e.x - c) / u; val y = (e.y - c) / u
                rest()
                if (wasTurning) onTurn?.end(true)
                else if (z != null && !repeated && DialGeometry.zoneAt(x, y) == z) {
                    flash = z; postDelayed(unflash, 150)
                    playSoundEffect(android.view.SoundEffectConstants.CLICK)
                    fire(z)
                }
            }
            MotionEvent.ACTION_CANCEL -> { val t = turning; rest(); if (t) onTurn?.end(false) }
        }
        return true
    }

    private fun rest() {
        removeCallbacks(again)
        held = null; turning = false; pointer = -1
        invalidate()
    }

    override fun onDetachedFromWindow() {
        if (turning) onTurn?.end(false)
        rest(); removeCallbacks(unflash)
        super.onDetachedFromWindow()
    }

    // ---------------------------------------------------------------- keyboard and screen readers

    private var focused = -1
    private val helper = object : ExploreByTouchHelper(this) {
        override fun getVirtualViewAt(x: Float, y: Float) =
            DialGeometry.zoneAt((x - c) / u, (y - c) / u)?.takeIf(::isThere)?.ordinal ?: INVALID_ID

        override fun getVisibleVirtualViews(ids: MutableList<Int>) { READING_ORDER.filter(::isThere).forEach { ids += it.ordinal } }

        private fun isThere(z: DialGeometry.Zone) = z == DialGeometry.Zone.CORE || keys[z.ordinal] != null

        override fun onPopulateNodeForVirtualView(id: Int, node: AccessibilityNodeInfoCompat) {
            val z = DialGeometry.Zone.entries[id]
            node.contentDescription = if (z == DialGeometry.Zone.CORE) (if (busy) "Loading" else if (playing) "Pause" else "Play") else keys[id]?.says ?: ""
            node.className = "android.widget.Button"
            node.isEnabled = works(z)
            node.isFocusable = true
            node.isClickable = works(z)
            if (works(z)) node.addAction(AccessibilityActionCompat.ACTION_CLICK)
            node.setBoundsInParent(bounds[id])
        }

        override fun onPerformActionForVirtualView(id: Int, action: Int, args: Bundle?): Boolean {
            val z = DialGeometry.Zone.entries[id]
            if (action != AccessibilityNodeInfoCompat.ACTION_CLICK || !works(z)) return false
            fire(z)
            return true
        }

        override fun onVirtualViewKeyboardFocusChanged(id: Int, hasFocus: Boolean) { focused = if (hasFocus) id else -1; invalidate() }
    }

    init {
        ViewCompat.setAccessibilityDelegate(this, helper)
        isFocusable = true
        keepScreenOn = false
    }

    override fun dispatchHoverEvent(e: MotionEvent) = helper.dispatchHoverEvent(e) || super.dispatchHoverEvent(e)
    override fun dispatchKeyEvent(e: KeyEvent) = helper.dispatchKeyEvent(e) || super.dispatchKeyEvent(e)
    override fun onFocusChanged(gain: Boolean, direction: Int, previous: Rect?) {
        super.onFocusChanged(gain, direction, previous)
        helper.onFocusChanged(gain, direction, previous)
    }

    private companion object {
        const val MAX_DP = 376
        const val BEAD_R = 126.5f
        const val LABEL_SP = 12f
        const val TURN_DEG = 9f
        const val CLICK_DEG = 15f
        const val HOLD_MS = 380L
        const val REPEAT_MS = 130L
        val READING_ORDER = with(DialGeometry.Zone.entries) { listOf(DialGeometry.Zone.CORE) + filter { it != DialGeometry.Zone.CORE } }
    }
}
