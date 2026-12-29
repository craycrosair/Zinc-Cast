package com.zinccast.app.ui.navigation

import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Outline
import android.graphics.Paint
import android.graphics.RadialGradient
import android.graphics.Path
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.drawable.Drawable
import android.os.Build
import android.os.Bundle
import android.text.TextPaint
import android.text.TextUtils
import android.util.AttributeSet
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.ViewOutlineProvider
import android.view.ViewTreeObserver
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityManager
import android.view.animation.OvershootInterpolator
import android.view.animation.PathInterpolator
import android.widget.FrameLayout
import androidx.annotation.DrawableRes
import androidx.annotation.RequiresApi
import androidx.core.content.ContextCompat
import androidx.core.view.AccessibilityDelegateCompat
import androidx.core.view.ViewCompat
import androidx.core.view.accessibility.AccessibilityNodeInfoCompat
import androidx.core.view.accessibility.AccessibilityNodeInfoCompat.AccessibilityActionCompat
import androidx.customview.widget.ExploreByTouchHelper
import com.zinccast.app.R
import com.zinccast.app.core.ZincMotion
import com.zinccast.app.ui.kit.GlassBackdrop
import com.zinccast.app.ui.kit.GlassLens
import com.zinccast.app.ui.kit.GlassMaterial
import com.zinccast.app.ui.kit.GlassTouch
import com.zinccast.app.ui.kit.ZincGlass
import com.zinccast.app.ui.kit.Zui
import com.zinccast.app.ui.kit.ZType
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.roundToInt
import kotlin.math.sin

enum class Destination(val label: String, @DrawableRes val icon: Int) {
    HOME("Home", R.drawable.ic_zinc_home),
    BROWSER("Browser", R.drawable.ic_zinc_browser),
    VIDEOS("Videos", R.drawable.ic_zinc_videos),
    LIVE("Live TV", R.drawable.ic_zinc_live),
    MUSIC("Music", R.drawable.ic_zinc_music),
    PHOTOS("Photos", R.drawable.ic_zinc_photos),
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
    /** Called with the new state whenever the ring opens or closes (drives predictive Back). */
    var onOpenChanged: ((Boolean) -> Unit)? = null
    /** Large text or the "list navigation" setting: the trigger opens the Go-to sheet instead. */
    var onOpenList: (() -> Unit)? = null
    var onFirstUse: (() -> Unit)? = null

    var current: Destination = Destination.HOME
        set(v) { field = v; trigger.invalidate(); updateTriggerSemantics(); helper.invalidateRoot() }
    var leftHanded = false
        set(v) { field = v; cancelGesture(); positionTrigger(animate = false); invalidate() }
    var listMode = false
    /** The controls beside the trigger: they fade while the ring is open, so that no wedge lies on them. */
    var beside: View? = null
    val isOpen: Boolean get() = open

    // ------------------------------------------------------------------ geometry
    private val density = resources.displayMetrics.density
    private var ringScale = 1f
    private val unit get() = density * ringScale
    private val activatePx = RadialGeometry.ACTIVATE_DP * density
    private val sideMargin = Zui.S5 * density
    private val stackGap = Zui.S3 * density
    private val largeText get() = resources.configuration.fontScale >= 1.3f
    private val triggerR get() = (if (largeText) 34f else 28f) * density

    /** Top of the topmost bottom control, in this view's coordinates. */
    private var anchorTop = Float.NaN
    /** Trigger centre when it shares a row with the bottom controls ([setAnchorBand]); NaN = above [anchorTop]. */
    private var anchorCenter = Float.NaN
    private var cx = 0f
    private var cy = 0f
    private var moveAnimator: ValueAnimator? = null

    // ------------------------------------------------------------------ state
    var backdrop: View? = null
        set(v) { field = v; blurStale = true; ring.invalidate() }

    /**
     * False while the backdrop shows a web page: a WebView must never be recorded into the blur node
     * (its draw functor is drawn once per frame, so the page itself goes blank). Checked every frame;
     * the wedges then use the solid fill.
     */
    var blurAllowed: () -> Boolean = { true }
    /** Whether the last frame drew the blur; a switch back to blur must re-record the backdrop. */
    private var lastDrawBlurred = false

    private var behind: Any? = null       // GlassBackdrop (API 31+), typed loosely for older devices
    /**
     * The blurred backdrop is recorded once when the ring opens and again only when the content
     * behind it actually changes. Re-recording it on every animation frame made opening janky.
     */
    private var blurStale = true
    private val backdropWatcher = ViewTreeObserver.OnPreDrawListener {
        if (backdrop?.isDirty == true && blurAllowed()) {
            if (openT > 0f) { blurStale = true; ring.invalidate() }
            trigger.backdropChanged()
        }
        true
    }
    private val ringClipPath = Path()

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

    // ------------------------------------------------------------------ colours (theme changes recreate the activity)
    private val cAccent = context.getColor(R.color.zinc_accent)
    private val cAccentTint = context.getColor(R.color.zinc_accent_tint)
    private val cRim = context.getColor(R.color.zinc_glass_rim)
    private val cOnAccent = context.getColor(R.color.zinc_text_on_accent)
    private val cTextPrimary = context.getColor(R.color.zinc_text_primary)
    private val cTextSecondary = context.getColor(R.color.zinc_text_secondary_glass)
    private val cScrim = context.getColor(R.color.zinc_scrim)
    private val cFillSolid = ZincGlass.fill(context, GlassMaterial.CHROME, false)

    // ------------------------------------------------------------------ paints
    private val pScrim = Paint().apply { color = cScrim }
    /** Corner vignette: focuses the eye on the ring without a heavier full-screen scrim. */
    private val pVignette = Paint(Paint.ANTI_ALIAS_FLAG)
    private var vignetteX = Float.NaN
    private var vignetteY = Float.NaN
    private var vignetteR = Float.NaN
    private val pTrackArc = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE; strokeWidth = 1f * density; color = cRim
    }
    private val pDial = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE; strokeWidth = 3f * density; strokeCap = Paint.Cap.ROUND; color = cAccent
    }
    private val pSectorShadow = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFF000000.toInt()
        style = Paint.Style.FILL
    }
    private val pSector = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = context.getColor(R.color.zinc_glass_chrome) }
    private val pSectorLine = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE; strokeWidth = 0.85f * density; color = context.getColor(R.color.zinc_glass_rim)
    }
    private val pHighlight = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE; strokeWidth = 1.35f * density; strokeCap = Paint.Cap.ROUND
        color = context.getColor(R.color.zinc_glass_highlight)
    }
    private val pInnerHighlight = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE; strokeWidth = 0.75f * density; strokeCap = Paint.Cap.ROUND
        color = context.getColor(R.color.zinc_glass_rim)
    }
    private val pActiveFill = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = context.getColor(R.color.zinc_accent_tint) }
    private val pActiveJewel = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE; strokeWidth = 2.5f * density; strokeCap = Paint.Cap.ROUND
        color = context.getColor(R.color.zinc_accent)
    }
    private val pIconBadge = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val pIconBadgeRim = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE; strokeWidth = 0.75f * density
    }
    private val pHot = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = context.getColor(R.color.zinc_accent_tint) }
    private val pHotLine = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE; strokeWidth = 1.5f * density; color = context.getColor(R.color.zinc_accent_hairline)
    }
    private val pFocus = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE; strokeWidth = 2f * density; color = context.getColor(R.color.zinc_accent)
    }
    private val pLabel = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign = Paint.Align.CENTER; textSize = BASE_LABEL_SP * resources.displayMetrics.scaledDensity
        letterSpacing = 0.04f
        typeface = Zui.typeface(context, 600)
    }
    private val labelPaintMeasure = TextPaint(pLabel)
    private val labelSp = FloatArray(RadialGeometry.COUNT) { BASE_LABEL_SP }
    private val labelText = Array<CharSequence>(RadialGeometry.COUNT) { Destination.entries[it].label }
    private var fittedScale = -1f
    private var fittedScaledDensity = -1f
    private val baseLineA = pSectorLine.alpha
    private val baseHotA = pHot.alpha
    private val baseHotLineA = pHotLine.alpha
    private fun scaled(base: Int, a: Int) = base * a / 255
    private val sectorPath = Path()
    private val tmpPath = Path()
    private val rectIn = RectF()
    private val rectOut = RectF()
    private val rectTrack = RectF()
    private val icons: List<Drawable> = Destination.entries.map { ContextCompat.getDrawable(context, it.icon)!!.mutate() }

    // Per-wedge motion: fan-out transform, opacity and the animated hover/press emphasis (0..1).
    private val wedgeMatrix = Array(RadialGeometry.COUNT) { Matrix() }
    private val wedgeAlpha = FloatArray(RadialGeometry.COUNT)
    private val hotT = FloatArray(RadialGeometry.COUNT)
    /** Animated angle (degrees, screen space) of the accent bead on the inner dial; glides to the pointed wedge. */
    private var dialDeg = 0f

    // Snapshotted when the ring opens: these read Settings/SharedPreferences, never per frame.
    private var reducedSnap = false
    private var blurSnap = false
    private var levelSnap = ZincGlass.Level.SOLID

    private val easeOpen = PathInterpolator(0.22f, 0.9f, 0.24f, 1f)
    private val easeClose = PathInterpolator(0.4f, 0f, 1f, 1f)
    private val easeStandard = PathInterpolator(0.2f, 0f, 0f, 1f)
    private val easeSpring = OvershootInterpolator(1.5f)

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
        if (top == anchorTop && anchorCenter.isNaN()) return
        val moved = !anchorTop.isNaN()
        anchorTop = top
        anchorCenter = Float.NaN
        if (phase == Phase.SCRUB || (open && phase == Phase.PENDING)) cancelGesture() // geometry moved under the finger
        positionTrigger(animate = moved)
    }

    /**
     * Puts the trigger's centre at [centerY] (same row as the bottom controls) while the scrim still
     * ends at [bandTop]. Both in this view's coordinates. Replaces any value from [setAnchorTop].
     */
    fun setAnchorBand(bandTop: Float, centerY: Float) {
        if (bandTop == anchorTop && centerY == anchorCenter) return
        val moved = !anchorTop.isNaN()
        anchorTop = bandTop
        anchorCenter = centerY
        if (phase == Phase.SCRUB || (open && phase == Phase.PENDING)) cancelGesture() // geometry moved under the finger
        positionTrigger(animate = moved)
    }

    /** Horizontal room the trigger needs at its side of the screen: side margin + diameter + gap (px). */
    val triggerReservePx: Int get() = (sideMargin + 2f * triggerR + stackGap).roundToInt()

    /** Vertical room the trigger needs when nothing else is at the bottom: gap + diameter + gap (px). */
    val triggerBandPx: Int get() = (2f * stackGap + 2f * triggerR).roundToInt()

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        if (anchorTop.isNaN()) anchorTop = h.toFloat()
        blurStale = true
        cancelGesture()
        positionTrigger(animate = false)
    }

    private fun targetCx() = if (leftHanded) sideMargin + triggerR else width - sideMargin - triggerR
    private fun targetCy() = if (!anchorCenter.isNaN()) anchorCenter
        else (if (anchorTop.isNaN()) height.toFloat() else anchorTop) - stackGap - triggerR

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
        val horiz = if (leftHanded) width - x else x
        val availablePx = minOf(horiz, y) - 8f * density
        ringScale = RadialGeometry.scaleFor(availablePx, density)
        if (ringScale != fittedScale || resources.displayMetrics.scaledDensity != fittedScaledDensity) fitLabels()
        trigger.translationX = cx - triggerR
        trigger.translationY = cy - triggerR
        trigger.backdropChanged()
        coach?.let { placeCoach(it) }
        invalidate()
        helper.invalidateRoot()
    }

    private fun fitLabels() {
        val sd = resources.displayMetrics.scaledDensity
        fittedScale = ringScale
        fittedScaledDensity = sd
        val lensDiaDp = LENS_RADIUS_DP * 2f * ringScale
        val gapDp = LABEL_GAP_DP * ringScale
        pLabel.typeface = Zui.typeface(context, 700)

        for (k in 0 until RadialGeometry.COUNT) {
            val raw = Destination.entries[k].label
            var sp = BASE_LABEL_SP
            while (true) {
                pLabel.textSize = sp * sd * ringScale
                val wDp = pLabel.measureText(raw) / density
                val hDp = (pLabel.descent() - pLabel.ascent()) / density
                val boxW = maxOf(lensDiaDp, wDp)
                val boxH = lensDiaDp + gapDp + hDp
                if (RadialGeometry.contentSlackDp(k, boxW, boxH, ringScale) >= 0.0) {
                    labelSp[k] = sp
                    labelText[k] = raw
                    break
                }
                if (sp <= MIN_LABEL_SP) {
                    labelSp[k] = MIN_LABEL_SP
                    val availDp = maxLabelWidthDp(k, lensDiaDp, wDp, boxH)
                    labelPaintMeasure.set(pLabel)
                    labelText[k] = TextUtils.ellipsize(raw, labelPaintMeasure, availDp * density, TextUtils.TruncateAt.END)
                    break
                }
                sp = (sp - LABEL_STEP_SP).coerceAtLeast(MIN_LABEL_SP)
            }
        }
    }

    private fun maxLabelWidthDp(k: Int, lensDiaDp: Float, labelWDp: Float, boxHDp: Float): Float {
        if (RadialGeometry.contentSlackDp(k, lensDiaDp, boxHDp, ringScale) < 0.0) {
            return RadialGeometry.minArcWidthDp(k, ringScale).toFloat()
        }
        var lo = lensDiaDp
        var hi = maxOf(lensDiaDp, labelWDp)
        repeat(16) {
            val mid = (lo + hi) * 0.5f
            if (RadialGeometry.contentSlackDp(k, mid, boxHDp, ringScale) >= 0.0) lo = mid else hi = mid
        }
        return lo
    }

    private var triggerWanted = true
    private var tucked = false

    fun setTriggerVisible(visible: Boolean) {
        if (triggerWanted == visible && trigger.visibility == (if (visible && !tucked) VISIBLE else GONE)) return
        triggerWanted = visible
        applyTriggerVisibility(animate = false)
    }

    /** Temporarily tuck the trigger away (the Browser's bar slid away while reading). */
    fun setTriggerTucked(t: Boolean) {
        if (tucked == t) return
        tucked = t
        applyTriggerVisibility(animate = true)
    }

    private fun applyTriggerVisibility(animate: Boolean) {
        val show = triggerWanted && !tucked
        if (!show) { cancelGesture(); if (open) close(announce = false) }
        trigger.animate().cancel()
        coach?.visibility = if (show) VISIBLE else GONE
        if (animate && !ZincMotion.reduced(context)) {
            if (show) {
                trigger.visibility = VISIBLE
                trigger.animate().alpha(1f).scaleX(1f).scaleY(1f).setDuration(220).setInterpolator(easeOpen).start()
            } else {
                trigger.animate().alpha(0f).scaleX(0.6f).scaleY(0.6f).setDuration(160).setInterpolator(easeClose)
                    .withEndAction { if (!(triggerWanted && !tucked)) trigger.visibility = GONE }.start()
            }
        } else {
            trigger.alpha = 1f; trigger.scaleX = 1f; trigger.scaleY = 1f
            trigger.visibility = if (show) VISIBLE else GONE
        }
    }

    // ================================================================== open / close

    fun toggle(fromKeyboard: Boolean = false) {
        if (open) close() else openNav(fromKeyboard)
    }

    fun openNav(fromKeyboard: Boolean = false) {
        if (open) return
        if (listMode || largeText) { onOpenList?.invoke(); dismissCoach(); return }
        open = true
        onOpenChanged?.invoke(true)
        hot = -1; pressed = -1
        kbFocus = if (fromKeyboard) current.ordinal else -1
        reducedSnap = ZincMotion.reduced(context)
        // Latched: a ring opened over a web page stays solid until it closes, even after the
        // destination changes (the page keeps fading out, still visible, while the ring closes).
        levelSnap = if (reducedSnap) ZincGlass.Level.SOLID else ZincGlass.level(context)
        blurSnap = levelSnap != ZincGlass.Level.SOLID && blurAllowed()
        blurStale = true
        if (openT <= 0.001f) {
            hotT.fill(0f)
            dialDeg = RadialGeometry.midAngle(current.ordinal, leftHanded).toFloat()
        }
        animateOpen(true)
        updateTriggerSemantics()
        helper.invalidateRoot()
        ring.isFocusable = true
        if (fromKeyboard) ring.requestFocus()
        ring.importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_YES
        announceForAccessibility("Navigation, 6 destinations")
        if (a11y.isEnabled) post {
            helper.getAccessibilityNodeProvider(ring)
                ?.performAction(current.ordinal, AccessibilityNodeInfoCompat.ACTION_ACCESSIBILITY_FOCUS, null)
        }
        dismissCoach()
    }

    fun close(announce: Boolean = true) {
        if (!open) return
        open = false
        onOpenChanged?.invoke(false)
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
        val reduced = reducedSnap
        val from = openT
        val fanMs = STAGGER_MS * (RadialGeometry.COUNT - 1) + WEDGE_MS
        val dur = when { reduced -> 150L; expand -> fanMs.toLong(); else -> 190L }
        // Re-opening mid-close continues the fan from where it is instead of restarting it.
        val elapsedFrom = if (expand) from * fanMs else 0f
        openAnimator = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = dur
            addUpdateListener {
                val raw = it.animatedValue as Float
                openElapsedMs = elapsedFrom + raw * dur
                openT = if (expand) from + (1f - from) * (if (reduced) raw else easeOpen.getInterpolation(raw))
                else from * (1f - if (reduced) raw else easeClose.getInterpolation(raw))
                beside?.alpha = 1f - openT
                invalidate()
                trigger.invalidate() // the trigger morphs between its icon and a close glyph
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

    private fun sectorAt(x: Float, y: Float) = RadialGeometry.sectorAt(x - cx, y - cy, unit, leftHanded)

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
        if (ringScale != fittedScale || resources.displayMetrics.scaledDensity != fittedScaledDensity) fitLabels()
        val reduced = reducedSnap
        val unsettled = stepEmphasis(reduced)

        // Scrim, plus a soft vignette pooled in the trigger's corner.
        val scrimBottom = if (anchorTop.isNaN()) height.toFloat() else anchorTop
        pScrim.alpha = (0x6A * openT).toInt()
        canvas.drawRect(0f, 0f, ring.width.toFloat(), scrimBottom, pScrim)
        if (!reduced) {
            val vr = RadialGeometry.outerRadiusDp() * unit * 1.7f
            if (cx != vignetteX || cy != vignetteY || vr != vignetteR) {
                vignetteX = cx; vignetteY = cy; vignetteR = vr
                pVignette.shader = RadialGradient(cx, cy, vr, intArrayOf(cScrim, cScrim and 0x00FFFFFF),
                    floatArrayOf(0.25f, 1f), Shader.TileMode.CLAMP)
            }
            pVignette.alpha = (0x80 * openT).toInt()
            canvas.save()
            canvas.clipRect(0f, 0f, ring.width.toFloat(), scrimBottom)
            canvas.drawRect(cx - vr, cy - vr, cx + vr, cy + vr, pVignette)
            canvas.restore()
        }

        for (k in 0 until RadialGeometry.COUNT) wedgeAlpha[k] = wedgeTransform(k, wedgeMatrix[k], reduced)

        // Pass 1: contact shadows. Drawn before the glass so they only show past the wedge edges.
        if (!reduced) for (k in 0 until RadialGeometry.COUNT) {
            val a = wedgeAlpha[k]; if (a <= 0f) continue
            buildSector(k, inset = true)
            canvas.save()
            canvas.concat(wedgeMatrix[k])
            canvas.translate(0f, 2f * density)
            pSectorShadow.alpha = (0x2C * a).toInt(); canvas.drawPath(sectorPath, pSectorShadow)
            canvas.translate(0f, 4f * density)
            pSectorShadow.alpha = (0x18 * a).toInt(); canvas.drawPath(sectorPath, pSectorShadow)
            canvas.restore()
        }

        // Pass 2: live backdrop blur, in screen space and clipped to the wedges where they are now,
        // so the frosted content stays registered with what is behind it while the ring animates.
        val src = backdrop
        val blurOn = blurSnap && src != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
            canvas.isHardwareAccelerated && ring.width > 0 && ring.height > 0 && blurAllowed()
        if (blurOn && !lastDrawBlurred) blurStale = true
        lastDrawBlurred = blurOn
        if (blurOn) {
            ringClipPath.reset()
            for (k in 0 until RadialGeometry.COUNT) {
                if (wedgeAlpha[k] <= 0f) continue
                buildSector(k, inset = true)
                sectorPath.transform(wedgeMatrix[k], tmpPath)
                ringClipPath.addPath(tmpPath)
            }
            drawBlur(canvas, src!!, ringClipPath)
        }

        // Inner dial: a faint track and an accent bead that glides to whatever is being pointed at.
        if (!reduced) {
            val rTrack = RadialGeometry.r1Dp(0) * unit - 5f * density
            rectTrack.set(cx - rTrack, cy - rTrack, cx + rTrack, cy + rTrack)
            val s = 0.9f + 0.1f * openT
            canvas.save()
            canvas.scale(s, s, cx, cy)
            pTrackArc.alpha = (0x40 * openT).toInt()
            canvas.drawArc(rectTrack, if (leftHanded) 270f else 180f, 90f, false, pTrackArc)
            pDial.alpha = (0xFF * openT).toInt()
            canvas.drawArc(rectTrack, dialDeg - 6f, 12f, false, pDial)
            canvas.restore()
        }

        // Pass 3: the glass wedges.
        val fill = if (blurOn) ZincGlass.fill(context, GlassMaterial.CHROME, levelSnap) else cFillSolid
        for (k in 0 until RadialGeometry.COUNT) {
            val a = wedgeAlpha[k]; if (a <= 0f) continue
            canvas.save()
            canvas.concat(wedgeMatrix[k])
            drawSector(canvas, k, a, reduced, fill)
            canvas.restore()
        }
        if (unsettled) ring.postInvalidateOnAnimation()
    }

    /** Eases each wedge's hover/press emphasis and the dial bead. Returns true while still moving. */
    private fun stepEmphasis(reduced: Boolean): Boolean {
        var moving = false
        for (k in 0 until RadialGeometry.COUNT) {
            val target = if (k == hot || k == pressed) 1f else 0f
            val v = hotT[k] + (target - hotT[k]) * 0.32f
            hotT[k] = if (reduced || abs(target - v) < 0.01f) target else { moving = true; v }
        }
        val focus = when { hot >= 0 -> hot; pressed >= 0 -> pressed; kbFocus >= 0 -> kbFocus; else -> current.ordinal }
        val targetDeg = RadialGeometry.midAngle(focus, leftHanded).toFloat()
        val d = dialDeg + (targetDeg - dialDeg) * 0.3f
        dialDeg = if (reduced || abs(targetDeg - d) < 0.1f) targetDeg else { moving = true; d }
        return moving
    }

    /**
     * Wedge k's transform: a staggered fan-out from the Home arm with a light spring while opening,
     * a short shrink while closing, an outward lift while pointed at and a dip while confirming.
     * Returns the wedge's opacity.
     */
    private fun wedgeTransform(k: Int, m: Matrix, reduced: Boolean): Float {
        m.reset()
        if (reduced) return openT
        val alpha: Float
        if (open) {
            val p = ((openElapsedMs - STAGGER_MS * k) / WEDGE_MS).coerceIn(0f, 1f)
            val e = easeSpring.getInterpolation(p)
            val fan = (1f - e) * RadialGeometry.spanDeg(k).toFloat() * RadialGeometry.indexInTier(k) * 0.45f
            m.postRotate(if (leftHanded) fan else -fan, cx, cy)
            val s = 0.74f + 0.26f * e
            m.postScale(s, s, cx, cy)
            alpha = (p * 2.2f).coerceAtMost(1f)
        } else {
            val s = 0.9f + 0.1f * openT
            m.postScale(s, s, cx, cy)
            alpha = openT
        }
        val mid = Math.toRadians(RadialGeometry.midAngle(k, leftHanded))
        val lift = LIFT_DP * density * hotT[k] - (if (k == pressed) 3f * density else 0f)
        m.postTranslate((lift * cos(mid)).toFloat(), (lift * sin(mid)).toFloat())
        return alpha
    }

    @RequiresApi(Build.VERSION_CODES.S)
    private fun drawBlur(canvas: Canvas, src: View, clipPath: Path) {
        val b = (behind as? GlassBackdrop) ?: GlassBackdrop(ring, GlassMaterial.CHROME).also { behind = it }
        if (blurStale || !b.isRecorded) {
            b.record(src, ring.width, ring.height, levelSnap, listOf(cx, cy, unit, leftHanded)) { scale ->
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) GlassLens.wedges(context, lens(), scale, density) else null
            }
            blurStale = false
        }
        b.draw(canvas, clipPath, openT)
    }

    @RequiresApi(Build.VERSION_CODES.TIRAMISU)
    private fun lens(): GlassLens.Wedges {
        val i = INSET_DP * density
        return GlassLens.Wedges(
            cx, cy,
            RadialGeometry.INNER_R1_DP * unit + i, RadialGeometry.INNER_R2_DP * unit - i,
            RadialGeometry.OUTER_R1_DP * unit + i, RadialGeometry.OUTER_R2_DP * unit - i,
            RadialGeometry.INNER_SPAN_DEG.toFloat(), RadialGeometry.OUTER_SPAN_DEG.toFloat(),
            0f, 0f, GAP_DEG, GAP_DEG,
        )
    }

    private fun buildSector(k: Int, inset: Boolean = false) {
        val gapDeg = if (inset) GAP_DEG else 0f
        val startDeg = RadialGeometry.startAngle(k, leftHanded) + gapDeg / 2f
        val sweepDeg = RadialGeometry.spanDeg(k).toFloat() - gapDeg
        val baseR1 = RadialGeometry.r1Dp(k) * unit
        val baseR2 = RadialGeometry.r2Dp(k) * unit
        val inR = if (inset) baseR1 + INSET_DP * density else baseR1
        val outR = if (inset) baseR2 - INSET_DP * density else baseR2
        rectIn.set(cx - inR, cy - inR, cx + inR, cy + inR)
        rectOut.set(cx - outR, cy - outR, cx + outR, cy + outR)
        sectorPath.reset()

        if (!inset) {
            sectorPath.arcTo(rectOut, startDeg, sweepDeg, true)
            sectorPath.arcTo(rectIn, startDeg + sweepDeg, -sweepDeg, false)
            sectorPath.close()
            return
        }

        // Floating wedge with rounded corners on all four vertices.
        val cOut = FILLET_OUT_DP * density
        val cIn = FILLET_IN_DP * density
        val dtOutDeg = Math.toDegrees((cOut / outR).toDouble()).toFloat()
        val dtInDeg = Math.toDegrees((cIn / inR).toDouble()).toFloat()
        val endDeg = startDeg + sweepDeg
        val t1 = Math.toRadians(startDeg.toDouble())
        val t2 = Math.toRadians(endDeg.toDouble())
        fun px(r: Float, t: Double) = (cx + r * cos(t)).toFloat()
        fun py(r: Float, t: Double) = (cy + r * sin(t)).toFloat()

        sectorPath.arcTo(rectOut, startDeg + dtOutDeg, sweepDeg - 2f * dtOutDeg, true)
        sectorPath.quadTo(px(outR, t2), py(outR, t2), px(outR - cOut, t2), py(outR - cOut, t2))
        sectorPath.lineTo(px(inR + cIn, t2), py(inR + cIn, t2))
        val tIn2 = Math.toRadians((endDeg - dtInDeg).toDouble())
        sectorPath.quadTo(px(inR, t2), py(inR, t2), px(inR, tIn2), py(inR, tIn2))
        sectorPath.arcTo(rectIn, endDeg - dtInDeg, -(sweepDeg - 2f * dtInDeg), false)
        sectorPath.quadTo(px(inR, t1), py(inR, t1), px(inR + cIn, t1), py(inR + cIn, t1))
        sectorPath.lineTo(px(outR - cOut, t1), py(outR - cOut, t1))
        val tOut1 = Math.toRadians((startDeg + dtOutDeg).toDouble())
        sectorPath.quadTo(px(outR, t1), py(outR, t1), px(outR, tOut1), py(outR, tOut1))
        sectorPath.close()
    }

    private fun blend(from: Int, to: Int, t: Float): Int {
        if (t <= 0f) return from
        if (t >= 1f) return to
        val u = 1f - t
        return Color.argb(
            (Color.alpha(from) * u + Color.alpha(to) * t).toInt(),
            (Color.red(from) * u + Color.red(to) * t).toInt(),
            (Color.green(from) * u + Color.green(to) * t).toInt(),
            (Color.blue(from) * u + Color.blue(to) * t).toInt(),
        )
    }

    /** One wedge, in the wedge's own (already transformed) space. */
    private fun drawSector(canvas: Canvas, k: Int, alpha: Float, reduced: Boolean, fill: Int) {
        buildSector(k, inset = true) // also leaves rectIn/rectOut at the inset radii
        val a = (alpha * 255).toInt().coerceIn(0, 255)
        val isCurrent = k == current.ordinal
        val h = hotT[k]

        // Glass body
        pSector.color = fill
        pSector.alpha = scaled(Color.alpha(fill), a)
        canvas.drawPath(sectorPath, pSector)

        // Current destination: warm tint that gives way to the stronger hover tint.
        if (isCurrent) {
            pActiveFill.alpha = scaled(baseHotA, (a * 0.6f * (1f - h)).toInt())
            canvas.drawPath(sectorPath, pActiveFill)
        }
        if (h > 0f) {
            pHot.alpha = scaled(baseHotA, (a * h).toInt())
            canvas.drawPath(sectorPath, pHot)
        }

        // Rim: hairline glass edge, warming to an accent edge for the current or pointed wedge.
        val accentEdge = maxOf(h, if (isCurrent) 0.75f else 0f)
        pSectorLine.color = cRim
        pSectorLine.alpha = scaled(baseLineA, (a * (1f - accentEdge)).toInt())
        canvas.drawPath(sectorPath, pSectorLine)
        if (accentEdge > 0f) {
            pHotLine.alpha = scaled(baseHotLineA, (a * accentEdge).toInt())
            canvas.drawPath(sectorPath, pHotLine)
        }

        // Specular along the outer arc; the current wedge carries the accent "jewel" there instead.
        val outR = RadialGeometry.r2Dp(k) * unit - INSET_DP * density
        val inR = RadialGeometry.r1Dp(k) * unit + INSET_DP * density
        val dtOutDeg = Math.toDegrees((FILLET_OUT_DP * density / outR).toDouble()).toFloat()
        val dtInDeg = Math.toDegrees((FILLET_IN_DP * density / inR).toDouble()).toFloat()
        val startDeg = RadialGeometry.startAngle(k, leftHanded) + GAP_DEG / 2f
        val sweepDeg = RadialGeometry.spanDeg(k).toFloat() - GAP_DEG
        if (isCurrent) {
            pActiveJewel.alpha = a
            canvas.drawArc(rectOut, startDeg + dtOutDeg + 2f, sweepDeg - 2f * dtOutDeg - 4f, false, pActiveJewel)
        } else {
            pHighlight.alpha = scaled(150, a)
            canvas.drawArc(rectOut, startDeg + dtOutDeg + 1.5f, sweepDeg - 2f * dtOutDeg - 3f, false, pHighlight)
        }
        pInnerHighlight.alpha = scaled(90, a)
        canvas.drawArc(rectIn, startDeg + dtInDeg + 1.5f, sweepDeg - 2f * dtInDeg - 3f, false, pInnerHighlight)

        if (k == kbFocus) { pFocus.alpha = a; canvas.drawPath(sectorPath, pFocus) }

        // Upright icon-over-label stack centred at (contentRDp(k) * unit, midAngle).
        val mid = Math.toRadians(RadialGeometry.midAngle(k, leftHanded))
        val contentR = RadialGeometry.contentRDp(k) * unit
        val sx = cx + (contentR * cos(mid)).toFloat()
        val sy = cy + (contentR * sin(mid)).toFloat()

        pLabel.typeface = Zui.typeface(context, if (isCurrent || h > 0.5f) 700 else 600)
        pLabel.textSize = labelSp[k] * resources.displayMetrics.scaledDensity * ringScale
        pLabel.color = cTextPrimary
        pLabel.alpha = a

        val lensDia = LENS_RADIUS_DP * 2f * unit
        val gap = LABEL_GAP_DP * unit
        val labelH = pLabel.descent() - pLabel.ascent()
        val boxH = lensDia + gap + labelH
        val topY = sy - boxH / 2f
        val ix = sx
        val iy = topY + LENS_RADIUS_DP * unit
        val badgeR = (LENS_RADIUS_DP + LENS_HOVER_DP * h) * unit

        if (!reduced) {
            // Neutral lens derives from the secondary text colour so it reads in both palettes.
            pIconBadge.color = if (isCurrent) cAccentTint else cTextSecondary
            pIconBadge.alpha = ((if (isCurrent) 0x50 else 0x14) * alpha).toInt()
            canvas.drawCircle(ix, iy, badgeR, pIconBadge)
            if (h > 0f) {
                pIconBadge.color = cAccent
                pIconBadge.alpha = (0xF0 * h * alpha).toInt()
                canvas.drawCircle(ix, iy, badgeR, pIconBadge)
            }
            pIconBadgeRim.color = if (isCurrent) cAccent else cTextSecondary
            pIconBadgeRim.alpha = ((if (isCurrent) 0x70 else 0x26) * alpha * (1f - h)).toInt()
            canvas.drawCircle(ix, iy, badgeR, pIconBadgeRim)
        }

        val iconSize = ICON_DP * unit * (1f + 0.08f * h)
        val base = if (isCurrent) cAccent else cTextSecondary
        val d = icons[k]
        d.setTint(if (reduced && h > 0f) cAccent else blend(base, cOnAccent, h))
        d.alpha = a
        d.setBounds((ix - iconSize / 2f).toInt(), (iy - iconSize / 2f).toInt(), (ix + iconSize / 2f).toInt(), (iy + iconSize / 2f).toInt())
        d.draw(canvas)

        val text = labelText[k]
        val baseline = topY + lensDia + gap - pLabel.ascent()
        canvas.drawText(text, 0, text.length, sx, baseline, pLabel)
    }

    // ================================================================== coachmark (Q7)

    private var coach: View? = null

    fun showCoachmark(onDone: () -> Unit) {
        if (coach != null) return
        val c = Zui.vbox(context).apply {
            background = ZincGlass.background(context, GlassMaterial.SHEET, Zui.R_LG)
            elevation = 12 * density
            setPadding(Zui.dp(context, 16), Zui.dp(context, 14), Zui.dp(context, 8), Zui.dp(context, 6))
            addView(Zui.text(context, ZType.BODY_STRONG, value = "Navigation lives here"))
            addView(Zui.text(context, ZType.META, R.color.zinc_text_secondary,
                "Tap the corner button to switch between Home, Browser, Videos, Live TV, Music and Photos. Or press and slide to a destination.").apply {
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
     * The 56 dp corner trigger (68 dp at large text): current destination icon + six-segment rim.
     * Real focusable child, so keyboard, Switch Access and TalkBack treat it as a normal button.
     * Gesture Scrubbing starts here; Android keeps delivering the pointer to this view after DOWN.
     */
    inner class TriggerView(ctx: Context) : View(ctx) {
        private val pFill = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = ctx.getColor(R.color.zinc_glass_chrome_solid) }
        private val pClose = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE; strokeWidth = 2.25f * density; strokeCap = Paint.Cap.ROUND
            color = ctx.getColor(R.color.zinc_text_primary)
        }
        private val pressSpring = OvershootInterpolator(3f)
        private val pEdge = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE; strokeWidth = 1f * density; color = ctx.getColor(R.color.zinc_glass_rim)
        }
        private val pInnerEdge = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE; strokeWidth = 0.75f * density; color = ctx.getColor(R.color.zinc_glass_highlight)
        }
        private val pHighlight = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE; strokeWidth = 1.25f * density; color = ctx.getColor(R.color.zinc_glass_highlight)
        }
        private val pRim = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE; strokeWidth = 2.5f * density; strokeCap = Paint.Cap.ROUND
        }
        private val pRing = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE; strokeWidth = 2f * density; color = ctx.getColor(R.color.zinc_accent)
        }
        private val rimRect = RectF()
        private val disc = Path()
        private var behind: Any? = null // GlassBackdrop (Android 12+)
        private var stale = true
        private val touch = GlassTouch(this)
        private val hRect = RectF()
        // Separate instances: the ring fades its own icons, which must never dim the trigger.
        private val triggerIcons = Destination.entries.map { ContextCompat.getDrawable(ctx, it.icon)!!.mutate() }

        init {
            isClickable = true
            isFocusable = true
            // Real elevation shadow on a circular outline: rendered by the GPU and never clipped to
            // the view's square bounds (the old software-layer shadow showed as a grey square and
            // re-rasterised on the CPU on every invalidate).
            outlineProvider = object : ViewOutlineProvider() {
                override fun getOutline(view: View, outline: Outline) {
                    val i = (3 * density).toInt()
                    outline.setOval(i, i, view.width - i, view.height - i)
                }
            }
            val night = (ctx.resources.configuration.uiMode and android.content.res.Configuration.UI_MODE_NIGHT_MASK) ==
                android.content.res.Configuration.UI_MODE_NIGHT_YES
            elevation = (if (night) 10f else 6f) * density
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                outlineSpotShadowColor = Color.BLACK
                outlineAmbientShadowColor = Color.BLACK
            }
            ViewCompat.setAccessibilityDelegate(this, object : AccessibilityDelegateCompat() {
                override fun onInitializeAccessibilityNodeInfo(host: View, info: AccessibilityNodeInfoCompat) {
                    super.onInitializeAccessibilityNodeInfo(host, info)
                    info.className = "android.widget.Button"
                    info.tooltipText = "Opens Home, Browser, Videos, Live TV, Music and Photos."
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

        /** What is behind changed, or the trigger moved over it. */
        fun backdropChanged() { stale = true; if (isShown) invalidate() }

        /** The live glass; false where the solid disc has to be drawn. */
        private fun drawGlass(canvas: Canvas, r: Float, c: Float): Boolean {
            val src = backdrop ?: return false
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S || !canvas.isHardwareAccelerated || !blurAllowed()) return false
            val level = ZincGlass.level(context)
            if (level == ZincGlass.Level.SOLID) return false
            val b = (behind as? GlassBackdrop) ?: GlassBackdrop(this, GlassMaterial.CHROME).also { behind = it }
            if (stale || !b.isRecorded) {
                b.record(src, width, height, level, r) { scale ->
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                        GlassLens.roundRect(context, width * scale, height * scale, width * scale / 2f, density * scale)
                    } else null
                }
                stale = false
            }
            disc.reset(); disc.addCircle(c, c, r, Path.Direction.CW)
            b.draw(canvas, disc)
            pFill.color = ZincGlass.fill(context, GlassMaterial.CHROME, level)
            canvas.drawCircle(c, c, r, pFill)
            return true
        }

        override fun drawableHotspotChanged(x: Float, y: Float) { super.drawableHotspotChanged(x, y); touch.at(x, y) }

        fun hit(x: Float, y: Float): Boolean = visibility == VISIBLE && hypot(x - cx, y - cy) <= triggerR + 4 * density

        override fun onDraw(canvas: Canvas) {
            val r = triggerR
            val c = width / 2f
            if (!drawGlass(canvas, r - 3 * density, c)) {
                pFill.color = ZincGlass.fill(ctx(), GlassMaterial.CHROME, false)
                canvas.drawCircle(c, c, r - 3 * density, pFill)
            }
            canvas.save()
            disc.reset(); disc.addCircle(c, c, r - 3 * density, Path.Direction.CW)
            canvas.clipPath(disc)
            touch.draw(canvas)
            canvas.restore()
            canvas.drawCircle(c, c, r - 3 * density, pEdge)
            // Inner concentric glass ring
            canvas.drawCircle(c, c, r - 6.5f * density, pInnerEdge)
            // Frosted top highlight arc
            val hr = r - 3.5f * density
            hRect.set(c - hr, c - hr, c + hr, c + hr)
            val hStart = if (leftHanded) 160f else 200f
            canvas.drawArc(hRect, hStart, 140f, false, pHighlight)
            // six-segment pill dashes on the quadrant facing the ring
            val rr = r - 3 * density
            rimRect.set(c - rr, c - rr, c + rr, c + rr)
            pRim.strokeCap = Paint.Cap.ROUND
            for (k in 0 until RadialGeometry.COUNT) {
                val isSel = k == current.ordinal
                pRim.color = if (isSel) ctx().getColor(R.color.zinc_accent) else ctx().getColor(R.color.zinc_line_control)
                pRim.strokeWidth = if (isSel) 3.25f * density else 1.75f * density
                val start = RadialGeometry.rimStart(k, leftHanded) + 1.5f
                canvas.drawArc(rimRect, start, (RadialGeometry.RIM_SPAN_DEG - 3.0).toFloat(), false, pRim)
            }
            // Morph: the destination icon turns away as a close glyph turns in (crossfade only with reduced motion).
            val t = openT.coerceIn(0f, 1f)
            val spin = !reducedSnap
            if (t < 1f) {
                val d = triggerIcons[current.ordinal]
                d.alpha = ((1f - t) * 255).toInt()
                val s = (if (largeText) 28 else 22) * density
                d.setTint(ctx().getColor(R.color.zinc_accent))
                d.setBounds((c - s / 2).toInt(), (c - s / 2).toInt(), (c + s / 2).toInt(), (c + s / 2).toInt())
                canvas.save()
                if (spin) canvas.rotate(90f * t, c, c)
                d.draw(canvas)
                canvas.restore()
            }
            if (t > 0f) {
                val arm = 6.5f * density
                pClose.alpha = (t * 255).toInt()
                canvas.save()
                if (spin) canvas.rotate(-90f * (1f - t), c, c)
                canvas.drawLine(c - arm, c - arm, c + arm, c + arm, pClose)
                canvas.drawLine(c - arm, c + arm, c + arm, c - arm, pClose)
                canvas.restore()
            }
            if (isFocused) canvas.drawCircle(c, c, r - 1 * density, pRing)
        }

        override fun setPressed(p: Boolean) {
            val was = isPressed
            super.setPressed(p)
            if (was == p) return
            touch.at(width / 2f, height / 2f)
            touch.press(p)
            if (ZincMotion.reduced(context)) return
            animate().cancel()
            animate().scaleX(if (p) 0.9f else 1f).scaleY(if (p) 0.9f else 1f)
                .setDuration(if (p) 90L else 260L)
                .setInterpolator(if (p) easeStandard else pressSpring)
                .start()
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
        private val tmpF = RectF()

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
                node.setCollectionInfo(AccessibilityNodeInfoCompat.CollectionInfoCompat.obtain(RadialGeometry.COUNT, 1, false))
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
            sectorPath.computeBounds(tmpF, true)
            tmpF.roundOut(tmp)
            node.setBoundsInParent(tmp)
        }

        override fun onPerformActionForVirtualView(id: Int, action: Int, args: Bundle?): Boolean {
            if (action == AccessibilityNodeInfoCompat.ACTION_CLICK && open) { select(id); return true }
            return false
        }
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        viewTreeObserver.addOnPreDrawListener(backdropWatcher)
    }

    override fun onDetachedFromWindow() {
        viewTreeObserver.removeOnPreDrawListener(backdropWatcher)
        super.onDetachedFromWindow()
        openAnimator?.cancel(); moveAnimator?.cancel()
        behind = null
        blurStale = true
    }

    private companion object {
        /** Fan-out: each wedge starts this much after the previous one and takes [WEDGE_MS]. */
        const val STAGGER_MS = 38f
        const val WEDGE_MS = 300f
        /** How far a pointed-at wedge lifts outward along its centre ray. */
        const val LIFT_DP = 6f
        const val GAP_DEG = 2.4f
        const val INSET_DP = 2.5f
        const val FILLET_OUT_DP = 12f
        const val FILLET_IN_DP = 8f
        const val LENS_RADIUS_DP = 14f
        const val LENS_HOVER_DP = 1f
        const val ICON_DP = 18f
        const val LABEL_GAP_DP = 2f
        const val BASE_LABEL_SP = 12f
        const val MIN_LABEL_SP = 9f
        const val LABEL_STEP_SP = 0.25f
    }

}
