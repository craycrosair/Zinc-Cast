package com.zinccast.app.ui.navigation

import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.drawable.Drawable
import android.os.Build
import android.os.Bundle
import android.util.AttributeSet
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityManager
import android.view.animation.PathInterpolator
import android.widget.FrameLayout
import androidx.annotation.DrawableRes
import androidx.core.content.ContextCompat
import androidx.core.view.AccessibilityDelegateCompat
import androidx.core.view.ViewCompat
import androidx.core.view.accessibility.AccessibilityNodeInfoCompat
import androidx.core.view.accessibility.AccessibilityNodeInfoCompat.AccessibilityActionCompat
import androidx.customview.widget.ExploreByTouchHelper
import com.zinccast.app.R
import com.zinccast.app.core.ZincMotion
import com.zinccast.app.ui.kit.Zui
import com.zinccast.app.ui.kit.ZType
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin

enum class Destination(val label: String, @DrawableRes val icon: Int) {
    HOME("Home", R.drawable.ic_zinc_home),
    BROWSER("Browser", R.drawable.ic_zinc_browser),
    LIBRARY("Library", R.drawable.ic_zinc_library),
    LIVE("Live", R.drawable.ic_zinc_live),
}

/**
 * Quarter-Donut V3 — Zinc Cast's primary navigation (docs/ZINC_CAST_NAVIGATION_FINAL_SPEC.md).
 *
 * A full-window overlay above the Cast Dock (z-gate/z-ring). While closed it is transparent to
 * input except for the [trigger] child. While open it is the input gate: the first pointer-down
 * outside the ring only closes navigation. Geometry comes from [RadialGeometry] only.
 */
class QuarterDonutNavView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
) : FrameLayout(context, attrs) {

    // ------------------------------------------------------------------ public API
    var onNavigate: ((Destination) -> Unit)? = null
    /** Large text or the "list navigation" setting: the trigger opens the Go-to sheet instead. */
    var onOpenList: (() -> Unit)? = null
    var onFirstUse: (() -> Unit)? = null

    var current: Destination = Destination.HOME
        set(v) { field = v; trigger.invalidate(); updateTriggerSemantics(); helper.invalidateRoot() }
    var leftHanded = false
        set(v) { field = v; cancelGesture(); positionTrigger(animate = false); invalidate() }
    var listMode = false
    val isOpen: Boolean get() = open

    // ------------------------------------------------------------------ geometry
    private val density = resources.displayMetrics.density
    private val r1 = RadialGeometry.R1_DP * density
    private val r2 = RadialGeometry.R2_DP * density
    private val labelR = RadialGeometry.LABEL_R_DP * density
    private val activatePx = RadialGeometry.ACTIVATE_DP * density
    private val sideMargin = Zui.S5 * density
    private val stackGap = Zui.S3 * density
    private val largeText get() = resources.configuration.fontScale >= 1.3f
    private val triggerR get() = (if (largeText) 34f else 28f) * density

    /** Top of the topmost bottom control, in this view's coordinates. */
    private var anchorTop = Float.NaN
    private var cx = 0f
    private var cy = 0f
    private var moveAnimator: ValueAnimator? = null

    // ------------------------------------------------------------------ state
    private var open = false
    private var openT = 0f          // 0..1 eased visual progress
    private var openElapsedMs = 0f  // for the per-item stagger
    private var openAnimator: ValueAnimator? = null
    private var hot = -1            // scrub highlight
    private var kbFocus = -1        // keyboard focus outline
    private var pressed = -1        // 120 ms confirmation
    private var gatePointer = -1    // pointer consumed by the input gate

    private enum class Phase { NONE, PENDING, SCRUB }
    private var phase = Phase.NONE
    private var pointerId = -1
    private var downX = 0f
    private var downY = 0f

    // ------------------------------------------------------------------ paints
    private val pScrim = Paint().apply { color = context.getColor(R.color.zinc_scrim) }
    private val pSector = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = context.getColor(R.color.zinc_surface_overlay) }
    private val pSectorLine = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE; strokeWidth = 1f * density; color = context.getColor(R.color.zinc_line_field)
    }
    private val pHot = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = context.getColor(R.color.zinc_accent_tint) }
    private val pHotLine = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE; strokeWidth = 1.5f * density; color = context.getColor(R.color.zinc_accent_hairline)
    }
    private val pFocus = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE; strokeWidth = 2f * density; color = context.getColor(R.color.zinc_accent)
    }
    private val pLabel = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign = Paint.Align.CENTER; textSize = 12f * resources.displayMetrics.scaledDensity
        typeface = Zui.typeface(context, 600)
    }
    private val baseSectorA = pSector.alpha
    private val baseLineA = pSectorLine.alpha
    private val baseHotA = pHot.alpha
    private val baseHotLineA = pHotLine.alpha
    private fun scaled(base: Int, a: Int) = base * a / 255
    private val sectorPath = Path()
    private val rectIn = RectF()
    private val rectOut = RectF()
    private val icons: List<Drawable> = Destination.entries.map { ContextCompat.getDrawable(context, it.icon)!!.mutate() }

    private val easeOpen = PathInterpolator(0.22f, 0.9f, 0.24f, 1f)
    private val easeClose = PathInterpolator(0.4f, 0f, 1f, 1f)
    private val easeStandard = PathInterpolator(0.2f, 0f, 0f, 1f)

    /** Scrim + ring + input gate. Below the trigger; transparent to input while closed. */
    val ring: RingView = RingView(context)
    val trigger: TriggerView = TriggerView(context)
    private val helper = RingAccessibilityHelper()
    private val a11y = context.getSystemService(Context.ACCESSIBILITY_SERVICE) as AccessibilityManager

    init {
        clipChildren = false
        isFocusable = false
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
        addView(ring, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        addView(trigger, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT, Gravity.TOP or Gravity.START))
        ViewCompat.setAccessibilityDelegate(ring, helper)
        updateTriggerSemantics()
    }

    @Suppress("SENSELESS_COMPARISON", "UNNECESSARY_SAFE_CALL")
    override fun invalidate() { super.invalidate(); if (ring != null) ring.invalidate() }

    // ================================================================== layout / position

    /** Called whenever the bottom stack changes. [top] is in this view's coordinate space. */
    fun setAnchorTop(top: Float) {
        if (top == anchorTop) return
        val moved = !anchorTop.isNaN()
        anchorTop = top
        if (phase == Phase.SCRUB || (open && phase == Phase.PENDING)) cancelGesture() // geometry moved under the finger
        positionTrigger(animate = moved)
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        if (anchorTop.isNaN()) anchorTop = h.toFloat()
        cancelGesture()
        positionTrigger(animate = false)
    }

    private fun targetCx() = if (leftHanded) sideMargin + triggerR else width - sideMargin - triggerR
    private fun targetCy() = (if (anchorTop.isNaN()) height.toFloat() else anchorTop) - stackGap - triggerR

    private fun positionTrigger(animate: Boolean) {
        if (width == 0) return
        val tx = targetCx(); val ty = targetCy()
        moveAnimator?.cancel()
        // Upward moves snap in the same frame (the stack grew); downward moves animate dur-move.
        if (!animate || ty <= cy || ZincMotion.reduced(context)) {
            applyCentre(tx, ty)
        } else {
            val fromY = cy
            moveAnimator = ValueAnimator.ofFloat(0f, 1f).apply {
                duration = 220; interpolator = easeStandard
                addUpdateListener { applyCentre(tx, fromY + (ty - fromY) * (it.animatedValue as Float)) }
                start()
            }
        }
    }

    private fun applyCentre(x: Float, y: Float) {
        cx = x; cy = y
        trigger.translationX = cx - triggerR
        trigger.translationY = cy - triggerR
        coach?.let { placeCoach(it) }
        invalidate()
        helper.invalidateRoot()
    }

    fun setTriggerVisible(visible: Boolean) {
        if (!visible) { cancelGesture(); if (open) close(announce = false) }
        trigger.visibility = if (visible) VISIBLE else GONE
        coach?.visibility = if (visible) VISIBLE else GONE
    }

    // ================================================================== open / close

    fun toggle(fromKeyboard: Boolean = false) {
        if (open) close() else openNav(fromKeyboard)
    }

    fun openNav(fromKeyboard: Boolean = false) {
        if (open) return
        if (listMode || largeText) { onOpenList?.invoke(); dismissCoach(); return }
        open = true
        hot = -1; pressed = -1
        kbFocus = if (fromKeyboard) current.ordinal else -1
        animateOpen(true)
        updateTriggerSemantics()
        helper.invalidateRoot()
        ring.isFocusable = true
        if (fromKeyboard) ring.requestFocus()
        ring.importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_YES
        announceForAccessibility("Navigation, 4 destinations")
        if (a11y.isEnabled) post {
            helper.getAccessibilityNodeProvider(ring)
                ?.performAction(current.ordinal, AccessibilityNodeInfoCompat.ACTION_ACCESSIBILITY_FOCUS, null)
        }
        dismissCoach()
    }

    fun close(announce: Boolean = true) {
        if (!open) return
        open = false
        phase = Phase.NONE
        hot = -1; kbFocus = -1; pressed = -1; gatePointer = -1
        animateOpen(false)
        updateTriggerSemantics()
        helper.invalidateRoot()
        val ringHadFocus = ring.isFocused
        ring.isFocusable = false
        ring.importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
        if (announce) announceForAccessibility("Navigation closed")
        if (ringHadFocus) trigger.requestFocus()
    }

    /** Back / Esc. Returns true if it consumed the event. */
    fun handleBack(): Boolean {
        if (phase != Phase.NONE) cancelGesture()
        if (!open) return false
        close(); trigger.requestFocus(); return true
    }

    /** Pointer cancel, sheet opening, backgrounding, keyboard, anchor move: no navigation. */
    fun cancelGesture() {
        val wasScrub = phase == Phase.SCRUB
        phase = Phase.NONE; pointerId = -1; hot = -1
        if (wasScrub && open) close(announce = false) else invalidate()
    }

    private fun animateOpen(expand: Boolean) {
        openAnimator?.cancel()
        val reduced = ZincMotion.reduced(context)
        val from = openT
        val dur = when { reduced -> 150L; expand -> 320L; else -> 200L }
        openAnimator = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = dur
            addUpdateListener {
                val raw = it.animatedValue as Float
                openElapsedMs = raw * dur
                openT = if (expand) from + (1f - from) * (if (reduced) raw else easeOpen.getInterpolation(raw))
                else from * (1f - if (reduced) raw else easeClose.getInterpolation(raw))
                invalidate()
            }
            start()
        }
    }

    // ================================================================== selection

    private fun select(k: Int) {
        if (k !in 0 until RadialGeometry.COUNT) return
        pressed = k; hot = -1; phase = Phase.NONE
        if (Build.VERSION.SDK_INT >= 30) trigger.performHapticFeedback(HapticFeedbackConstants.CONFIRM)
        else trigger.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
        invalidate()
        postDelayed({
            if (!open || pressed != k) return@postDelayed
            val d = Destination.entries[k]
            close(announce = false)
            current = d
            onNavigate?.invoke(d)
            onFirstUse?.invoke()
            announceForAccessibility(d.label)
        }, 120)
    }

    private fun sectorAt(x: Float, y: Float) = RadialGeometry.sectorAt(x - cx, y - cy, r1, r2, leftHanded)

    /** Scrim, sectors, input gate, ring keyboard handling and the virtual accessibility tree. */
    inner class RingView(ctx: Context) : View(ctx) {
        init {
            importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
            isFocusable = false
        }

        @SuppressLint("ClickableViewAccessibility")
        override fun onTouchEvent(e: MotionEvent): Boolean {
            if (gatePointer >= 0) {
                // The gate keeps the whole tap that closed the ring; nothing beneath receives it.
                if (e.actionMasked == MotionEvent.ACTION_UP || e.actionMasked == MotionEvent.ACTION_CANCEL) gatePointer = -1
                return true
            }
            if (!open) return false
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    if (pressed >= 0) return true // a selection is confirming; don't cancel it
                    val k = sectorAt(e.x, e.y)
                    if (k >= 0) { hot = k; invalidate(); return true }
                    close()
                    gatePointer = e.getPointerId(0) // after close(), which resets it
                }
                MotionEvent.ACTION_MOVE -> {
                    val k = sectorAt(e.x, e.y).let { if (it >= 0) it else -1 }
                    if (k != hot) { hot = k; invalidate() }
                }
                MotionEvent.ACTION_UP -> {
                    val k = sectorAt(e.x, e.y)
                    if (k >= 0 && k == hot) { playSoundEffect(android.view.SoundEffectConstants.CLICK); select(k) }
                    else { hot = -1; invalidate() }
                }
                MotionEvent.ACTION_CANCEL -> { hot = -1; invalidate() }
            }
            return true
        }

        override fun onKeyDown(keyCode: Int, event: KeyEvent): Boolean {
            if (!open) return super.onKeyDown(keyCode, event)
            if (kbFocus < 0) kbFocus = current.ordinal
            val next = when (keyCode) {
                KeyEvent.KEYCODE_DPAD_UP, KeyEvent.KEYCODE_DPAD_LEFT -> RadialGeometry.step(kbFocus, towardLive = true)
                KeyEvent.KEYCODE_DPAD_DOWN, KeyEvent.KEYCODE_DPAD_RIGHT -> RadialGeometry.step(kbFocus, towardLive = false)
                KeyEvent.KEYCODE_MOVE_HOME -> 0
                KeyEvent.KEYCODE_MOVE_END -> RadialGeometry.COUNT - 1
                KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_SPACE, KeyEvent.KEYCODE_NUMPAD_ENTER -> {
                    select(kbFocus); return true
                }
                KeyEvent.KEYCODE_ESCAPE -> { close(); trigger.requestFocus(); return true }
                KeyEvent.KEYCODE_TAB -> { kbFocus = -1; invalidate(); trigger.requestFocus(); return true } // focus trapped ring <-> trigger
                else -> return super.onKeyDown(keyCode, event)
            }
            kbFocus = next
            helper.requestKeyboardFocusForVirtualView(next)
            invalidate()
            return true
        }

        override fun dispatchHoverEvent(event: MotionEvent): Boolean = helper.dispatchHoverEvent(event)

        override fun onFocusChanged(gainFocus: Boolean, direction: Int, previouslyFocusedRect: Rect?) {
            super.onFocusChanged(gainFocus, direction, previouslyFocusedRect)
            helper.onFocusChanged(gainFocus, direction, previouslyFocusedRect)
            if (!gainFocus) { kbFocus = -1; invalidate() }
        }

        override fun onDraw(canvas: Canvas) = drawRing(canvas)
    }

    private fun drawRing(canvas: Canvas) {
        if (openT <= 0.001f) return
        val reduced = ZincMotion.reduced(context)
        val scrimBottom = if (anchorTop.isNaN()) height.toFloat() else anchorTop
        pScrim.alpha = (0xA8 * openT).toInt()
        canvas.drawRect(0f, 0f, ring.width.toFloat(), scrimBottom, pScrim)

        canvas.save()
        if (!reduced) {
            val s = 0.6f + 0.4f * openT
            canvas.scale(s, s, cx, cy)
            canvas.rotate((if (leftHanded) -10f else 10f) * (1f - openT), cx, cy)
        }
        rectIn.set(cx - r1, cy - r1, cx + r1, cy + r1)
        rectOut.set(cx - r2, cy - r2, cx + r2, cy + r2)
        for (k in 0 until RadialGeometry.COUNT) {
            val itemAlpha = if (open && !reduced) ((openElapsedMs - 30f * k) / 230f).coerceIn(0f, 1f) * openT else openT
            drawSector(canvas, k, itemAlpha, reduced)
        }
        canvas.restore()
    }

    private fun buildSector(k: Int) {
        val start = RadialGeometry.startAngle(k, leftHanded)
        val sweep = RadialGeometry.SPAN_DEG.toFloat()
        sectorPath.reset()
        sectorPath.arcTo(rectOut, start, sweep, true)
        sectorPath.arcTo(rectIn, start + sweep, -sweep, false)
        sectorPath.close()
    }

    private fun drawSector(canvas: Canvas, k: Int, alpha: Float, reduced: Boolean) {
        buildSector(k)
        val a = (alpha * 255).toInt().coerceIn(0, 255)
        val isCurrent = k == current.ordinal
        val isHot = k == hot || k == pressed
        canvas.save()
        val mid = Math.toRadians(RadialGeometry.midAngle(k, leftHanded))
        val mx = cx + (labelR * cos(mid)).toFloat()
        val my = cy + (labelR * sin(mid)).toFloat()
        if (k == pressed) {
            if (reduced) canvas.saveLayerAlpha(null, 153) else canvas.scale(0.92f, 0.92f, mx, my)
        }
        pSector.alpha = scaled(baseSectorA, (a * 0.97f).toInt())
        canvas.drawPath(sectorPath, pSector)
        pSectorLine.alpha = scaled(baseLineA, a)
        canvas.drawPath(sectorPath, pSectorLine)
        if (isHot) {
            pHot.alpha = scaled(baseHotA, a); pHotLine.alpha = scaled(baseHotLineA, a)
            canvas.drawPath(sectorPath, pHot); canvas.drawPath(sectorPath, pHotLine)
        }
        if (k == kbFocus) { pFocus.alpha = a; canvas.drawPath(sectorPath, pFocus) }

        // icon + label at r 136
        val iconColor = when {
            isHot -> context.getColor(R.color.zinc_text_on_accent)
            isCurrent -> context.getColor(R.color.zinc_accent)
            else -> context.getColor(R.color.zinc_text_icon)
        }
        val iconSize = (22 * density * if (isHot && !reduced) 1.12f else 1f).toInt()
        val d = icons[k]
        d.setTint(iconColor); d.alpha = a
        d.setBounds((mx - iconSize / 2f).toInt(), (my - iconSize - 2 * density).toInt(), (mx + iconSize / 2f).toInt(), (my - 2 * density).toInt())
        d.draw(canvas)
        pLabel.typeface = Zui.typeface(context, if (isHot || isCurrent) 700 else 600)
        pLabel.color = when {
            isHot -> context.getColor(R.color.zinc_text_on_accent)
            isCurrent -> context.getColor(R.color.zinc_text_primary)
            else -> context.getColor(R.color.zinc_text_secondary)
        }
        pLabel.alpha = a
        canvas.drawText(Destination.entries[k].label, mx, my + 14 * density, pLabel)
        canvas.restore()
    }

    // ================================================================== coachmark (Q7)

    private var coach: View? = null

    fun showCoachmark(onDone: () -> Unit) {
        if (coach != null) return
        val c = Zui.vbox(context).apply {
            background = Zui.surface(context, R.color.zinc_surface_overlay, Zui.R_LG, R.color.zinc_line_field)
            elevation = 12 * density
            setPadding(Zui.dp(context, 16), Zui.dp(context, 14), Zui.dp(context, 8), Zui.dp(context, 6))
            addView(Zui.text(context, ZType.BODY_STRONG, value = "Navigation lives here"))
            addView(Zui.text(context, ZType.META, R.color.zinc_text_secondary,
                "Tap the corner button to switch between Home, Browser, Library and Live. Or press and slide to a destination.").apply {
                setPadding(0, Zui.dp(context, 4), Zui.dp(context, 8), 0)
            })
            addView(Zui.ghostButton(context, "Got it") { dismissCoach(); onDone() }.apply {
                layoutParams = Zui.lp(LayoutParams.WRAP_CONTENT, Zui.dp(context, 48)).apply { gravity = Gravity.END }
            })
            ViewCompat.setAccessibilityPaneTitle(this, "Navigation tip")
        }
        coachDone = onDone
        coach = c
        addView(c, LayoutParams(Zui.dp(context, 260), LayoutParams.WRAP_CONTENT))
        c.visibility = trigger.visibility
        placeCoach(c)
        c.post { placeCoach(c) }
    }

    private var coachDone: (() -> Unit)? = null

    private fun placeCoach(c: View) {
        val w = Zui.dp(context, 260).toFloat()
        c.translationX = if (leftHanded) sideMargin else width - sideMargin - w
        c.translationY = cy - triggerR - Zui.dp(context, 12) - c.height
    }

    fun dismissCoach() {
        val c = coach ?: return
        coach = null
        removeView(c)
        coachDone?.invoke(); coachDone = null
    }

    // ================================================================== trigger semantics

    private fun updateTriggerSemantics() {
        trigger.contentDescription = "Navigation: ${current.label}"
        ViewCompat.setStateDescription(trigger, if (open) "Expanded" else "Collapsed")
        ViewCompat.replaceAccessibilityAction(trigger, AccessibilityActionCompat.ACTION_CLICK,
            if (open) "Close navigation" else "Open navigation", null)
        trigger.invalidate()
    }

    /**
     * The 56 dp corner trigger (68 dp at large text): current destination icon + four-segment rim.
     * Real focusable child, so keyboard, Switch Access and TalkBack treat it as a normal button.
     * Gesture Scrubbing starts here; Android keeps delivering the pointer to this view after DOWN.
     */
    inner class TriggerView(ctx: Context) : View(ctx) {
        private val pFill = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = ctx.getColor(R.color.zinc_surface_raised)
            setShadowLayer(14 * density, 0f, 6 * density, 0xCC000000.toInt())
        }
        private val pEdge = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE; strokeWidth = 0.75f * density; color = ctx.getColor(R.color.zinc_line_field)
        }
        private val pRim = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE; strokeWidth = 2.5f * density; strokeCap = Paint.Cap.ROUND
        }
        private val pRing = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE; strokeWidth = 2f * density; color = ctx.getColor(R.color.zinc_accent)
        }
        private val rimRect = RectF()
        // Separate instances: the ring fades its own icons, which must never dim the trigger.
        private val triggerIcons = Destination.entries.map { ContextCompat.getDrawable(ctx, it.icon)!!.mutate() }

        init {
            isClickable = true
            isFocusable = true
            setLayerType(LAYER_TYPE_SOFTWARE, null) // shadow layer on all API levels
            ViewCompat.setAccessibilityDelegate(this, object : AccessibilityDelegateCompat() {
                override fun onInitializeAccessibilityNodeInfo(host: View, info: AccessibilityNodeInfoCompat) {
                    super.onInitializeAccessibilityNodeInfo(host, info)
                    info.className = "android.widget.Button"
                    info.tooltipText = "Opens Home, Browser, Library and Live."
                }
            })
            setOnClickListener { toggle(fromKeyboard = !isInTouchMode) }
            setOnKeyListener { _, keyCode, ev ->
                if (ev.action == KeyEvent.ACTION_DOWN && open && keyCode in arrayOf(
                        KeyEvent.KEYCODE_DPAD_UP, KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_DPAD_DOWN,
                        KeyEvent.KEYCODE_DPAD_RIGHT, KeyEvent.KEYCODE_TAB)
                ) {
                    ring.isFocusable = true
                    ring.requestFocus()
                    kbFocus = current.ordinal; helper.requestKeyboardFocusForVirtualView(kbFocus); invalidate()
                    true
                } else if (ev.action == KeyEvent.ACTION_DOWN && keyCode == KeyEvent.KEYCODE_ESCAPE && open) {
                    close(); true
                } else false
            }
        }

        override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
            val size = (triggerR * 2).toInt()
            setMeasuredDimension(size, size)
        }

        fun hit(x: Float, y: Float): Boolean = visibility == VISIBLE && hypot(x - cx, y - cy) <= triggerR + 4 * density

        override fun onDraw(canvas: Canvas) {
            val r = triggerR
            val c = width / 2f
            canvas.drawCircle(c, c, r - 3 * density, pFill)
            canvas.drawCircle(c, c, r - 3 * density, pEdge)
            // four-segment rim on the quadrant facing the ring
            val rr = r - 3 * density
            rimRect.set(c - rr, c - rr, c + rr, c + rr)
            for (k in 0 until RadialGeometry.COUNT) {
                pRim.color = if (k == current.ordinal) ctx().getColor(R.color.zinc_accent) else ctx().getColor(R.color.zinc_line_control)
                val start = RadialGeometry.startAngle(k, leftHanded) + 3f
                canvas.drawArc(rimRect, start, RadialGeometry.SPAN_DEG.toFloat() - 6f, false, pRim)
            }
            val d = triggerIcons[current.ordinal]
            d.alpha = 255
            val s = (if (largeText) 28 else 22) * density
            d.setTint(ctx().getColor(R.color.zinc_accent))
            d.setBounds((c - s / 2).toInt(), (c - s / 2).toInt(), (c + s / 2).toInt(), (c + s / 2).toInt())
            d.draw(canvas)
            if (isFocused) canvas.drawCircle(c, c, r - 1 * density, pRing)
        }

        private fun ctx() = context

        @SuppressLint("ClickableViewAccessibility")
        override fun onTouchEvent(e: MotionEvent): Boolean {
            val nav = this@QuarterDonutNavView
            // Coordinates in the nav overlay's space (the trigger is translated inside it).
            val x = e.getX(0) + translationX
            val y = e.getY(0) + translationY
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    if (pressed >= 0) return true
                    pointerId = e.getPointerId(0)
                    downX = x; downY = y
                    // Pressing an open trigger never starts a gesture; TalkBack explore-by-touch never scrubs.
                    phase = if (open || a11y.isTouchExplorationEnabled || listMode || largeText) Phase.NONE else Phase.PENDING
                    nav.parent?.requestDisallowInterceptTouchEvent(true)
                    isPressed = true
                    return true
                }
                MotionEvent.ACTION_POINTER_DOWN -> return true // one controlling pointer
                MotionEvent.ACTION_MOVE -> {
                    val idx = e.findPointerIndex(pointerId); if (idx < 0) return true
                    val px = e.getX(idx) + translationX; val py = e.getY(idx) + translationY
                    if (phase == Phase.PENDING && hypot(px - downX, py - downY) >= activatePx) {
                        phase = Phase.SCRUB
                        isPressed = false
                        openNav()
                        if (!open) { phase = Phase.NONE; return true }
                    }
                    if (phase == Phase.SCRUB) {
                        val k = nav.sectorAt(px, py).let { if (it >= 0) it else -1 }
                        if (k != hot) {
                            hot = k
                            if (k >= 0) performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                            nav.invalidate()
                        }
                    }
                    return true
                }
                MotionEvent.ACTION_POINTER_UP -> {
                    if (e.getPointerId(e.actionIndex) == pointerId) { cancelGesture(); isPressed = false }
                    return true
                }
                MotionEvent.ACTION_UP -> {
                    isPressed = false
                    val p = phase
                    phase = Phase.NONE
                    if (e.getPointerId(0) != pointerId) return true
                    pointerId = -1
                    when (p) {
                        Phase.SCRUB -> {
                            // Re-evaluate at the release point; the last highlight is never trusted.
                            val k = nav.sectorAt(x, y)
                            if (k >= 0) select(k) else { hot = -1; close(announce = false) }
                        }
                        else -> if (hit(x, y)) { playSoundEffect(android.view.SoundEffectConstants.CLICK); toggle() }
                    }
                    return true
                }
                MotionEvent.ACTION_CANCEL -> { isPressed = false; cancelGesture(); return true }
            }
            return true
        }
    }

    // ================================================================== accessibility (virtual sectors)

    private inner class RingAccessibilityHelper : ExploreByTouchHelper(ring) {
        private val tmp = Rect()

        override fun getVirtualViewAt(x: Float, y: Float): Int {
            if (!open) return INVALID_ID
            val k = sectorAt(x, y)
            return if (k >= 0) k else INVALID_ID
        }

        override fun getVisibleVirtualViews(ids: MutableList<Int>) {
            if (open) for (k in 0 until RadialGeometry.COUNT) ids.add(k)
        }

        override fun onPopulateNodeForHost(node: AccessibilityNodeInfoCompat) {
            super.onPopulateNodeForHost(node)
            if (open) {
                node.paneTitle = "Main navigation"
                node.setCollectionInfo(AccessibilityNodeInfoCompat.CollectionInfoCompat.obtain(4, 1, false))
            }
        }

        override fun onPopulateNodeForVirtualView(id: Int, node: AccessibilityNodeInfoCompat) {
            val d = Destination.entries[id]
            node.contentDescription = d.label
            node.className = "android.widget.Button"
            node.isClickable = true
            node.isSelected = d == current
            node.isFocusable = true
            node.setCollectionItemInfo(AccessibilityNodeInfoCompat.CollectionItemInfoCompat.obtain(id, 1, 0, 1, false, d == current))
            node.addAction(AccessibilityActionCompat.ACTION_CLICK)
            buildSector(id)
            val b = RectF(); sectorPath.computeBounds(b, true)
            b.roundOut(tmp)
            node.setBoundsInParent(tmp)
        }

        override fun onPerformActionForVirtualView(id: Int, action: Int, args: Bundle?): Boolean {
            if (action == AccessibilityNodeInfoCompat.ACTION_CLICK && open) { select(id); return true }
            return false
        }
    }

    override fun onDetachedFromWindow() {
        super.onDetachedFromWindow()
        openAnimator?.cancel(); moveAnimator?.cancel()
    }

}
