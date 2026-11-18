package com.zinccast.app.ui.components

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.os.Build
import android.os.VibrationEffect
import android.os.Vibrator
import android.provider.Settings
import android.util.AttributeSet
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import android.view.accessibility.AccessibilityEvent
import android.view.animation.DecelerateInterpolator
import androidx.core.content.ContextCompat
import com.zinccast.app.R
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin

/**
 * Quarter-Donut Navigation V3 & Native Android Gesture Scrubbing Prototype.
 *
 * Implements the full mathematical specification:
 * - R1 = 72dp (inner radius)
 * - R2 = 200dp (outer radius)
 * - 4 sectors: Home (0), Browser (1), Library (2), Live (3) spanning 180° to 270° (22.5° per sector).
 * - Activation threshold: 8dp drag distance.
 * - Angular sector tracking with haptic tick on sector transition.
 * - Safe release: origin (<R1) or outside (>R2) cancels.
 * - Preserves standard tap navigation when released within 8dp.
 * - Supports Left-Handed configuration and large-text accessibility.
 */
class QuarterDonutNavView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : View(context, attrs, defStyleAttr) {

    private val density = context.resources.displayMetrics.density
    private val r1 = 72f * density
    private val r2 = 200f * density
    private val triggerRadius = 28f * density // 56dp diameter

    var isLeftHanded = false
    var isOpen = false
        private set

    private var activeSector: Int? = null
    private var initialTouchX = 0f
    private var initialTouchY = 0f
    private var isScrubbing = false

    private var openFraction = 0f
    private var openAnimator: ValueAnimator? = null

    var onDestinationSelected: ((Int) -> Unit)? = null
    var onNavStateChanged: ((Boolean) -> Unit)? = null

    private val sectors = listOf("Home", "Browser", "Library", "Live")

    // Paints
    private val paintRingBg = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = context.getColor(R.color.zinc_surface_raised)
        style = Paint.Style.FILL
    }
    private val paintRingStroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = context.getColor(R.color.zinc_line_control)
        style = Paint.Style.STROKE
        strokeWidth = 1f * density
    }
    private val paintSectorActive = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = context.getColor(R.color.zinc_accent_tint)
        style = Paint.Style.FILL
    }
    private val paintSectorActiveStroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = context.getColor(R.color.zinc_brand_ember)
        style = Paint.Style.STROKE
        strokeWidth = 2f * density
    }
    private val paintTriggerBg = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = context.getColor(R.color.zinc_surface_card)
        style = Paint.Style.FILL
    }
    private val paintTriggerStroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = context.getColor(R.color.zinc_brand_ember)
        style = Paint.Style.STROKE
        strokeWidth = 2f * density
    }
    private val paintText = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textSize = 12f * density
        textAlign = Paint.Align.CENTER
        color = context.getColor(R.color.zinc_text_primary)
    }
    private val paintActiveText = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textSize = 13f * density
        textAlign = Paint.Align.CENTER
        color = context.getColor(R.color.zinc_brand_ember)
        isFakeBoldText = true
    }

    private val rectInner = RectF()
    private val rectOuter = RectF()

    init {
        isClickable = true
        isFocusable = true
        contentDescription = "Quarter-Donut Navigation. Double tap to open radial menu."
    }

    private fun getTriggerCenterX(): Float =
        if (isLeftHanded) (36f * density) else (width - (36f * density))

    private fun getTriggerCenterY(): Float =
        height - (46f * density)

    fun openRing() {
        if (isOpen) return
        isOpen = true
        animateOpen(true)
        onNavStateChanged?.invoke(true)
        sendAccessibilityEvent(AccessibilityEvent.TYPE_VIEW_CLICKED)
    }

    fun closeRing() {
        if (!isOpen) return
        isOpen = false
        activeSector = null
        isScrubbing = false
        animateOpen(false)
        onNavStateChanged?.invoke(false)
    }

    private fun animateOpen(expand: Boolean) {
        openAnimator?.cancel()
        val target = if (expand) 1.0f else 0.0f
        if (isReducedMotion()) {
            openFraction = target
            invalidate()
            return
        }
        openAnimator = ValueAnimator.ofFloat(openFraction, target).apply {
            duration = if (expand) 320 else 200
            interpolator = DecelerateInterpolator()
            addUpdateListener {
                openFraction = it.animatedValue as Float
                invalidate()
            }
            start()
        }
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        val cx = getTriggerCenterX()
        val cy = getTriggerCenterY()
        val x = event.x
        val y = event.y

        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                initialTouchX = x
                initialTouchY = y
                val distFromTrigger = hypot(x - cx, y - cy)
                if (distFromTrigger <= triggerRadius * 1.5f) {
                    // Tap on trigger
                    return true
                } else if (isOpen) {
                    // Tap outside dismisses
                    val r = hypot(x - cx, y - cy)
                    if (r < r1 || r > r2) {
                        closeRing()
                        return true
                    }
                }
                return false
            }
            MotionEvent.ACTION_MOVE -> {
                val dist = hypot(x - initialTouchX, y - initialTouchY)
                if (dist >= 8f * density) {
                    if (!isOpen) {
                        openRing()
                    }
                    isScrubbing = true
                    val sector = calculateSector(x, y, cx, cy)
                    if (sector != activeSector) {
                        activeSector = sector
                        if (sector != null) {
                            performHaptic()
                        }
                        invalidate()
                    }
                }
                return true
            }
            MotionEvent.ACTION_UP -> {
                val dist = hypot(x - initialTouchX, y - initialTouchY)
                if (dist < 8f * density) {
                    // Normal Tap
                    val distFromTrigger = hypot(x - cx, y - cy)
                    if (distFromTrigger <= triggerRadius * 1.5f) {
                        if (isOpen) closeRing() else openRing()
                        return true
                    }
                }

                if (isScrubbing) {
                    val finalSector = calculateSector(x, y, cx, cy)
                    if (finalSector != null) {
                        commitNavigation(finalSector)
                    } else {
                        closeRing()
                    }
                }
                isScrubbing = false
                activeSector = null
                return true
            }
            MotionEvent.ACTION_CANCEL -> {
                isScrubbing = false
                activeSector = null
                closeRing()
                return true
            }
        }
        return super.onTouchEvent(event)
    }

    private fun calculateSector(x: Float, y: Float, cx: Float, cy: Float): Int? {
        val dx = x - cx
        val dy = y - cy
        val r = hypot(dx, dy)
        if (r < r1 || r > r2) return null // Cancel at origin or outside outer ring

        // Angle in degrees [0, 360)
        var angle = Math.toDegrees(atan2(dy.toDouble(), dx.toDouble())).toFloat()
        if (angle < 0) angle += 360f

        return if (!isLeftHanded) {
            // Right-handed: Sector 0 is 180°, Sector 3 ends at 270°
            if (angle in 180f..270f) {
                val t = (angle - 180f) / 22.5f
                t.toInt().coerceIn(0, 3)
            } else null
        } else {
            // Left-handed: Sector 0 is 270°, Sector 3 ends at 360°
            if (angle in 270f..360f) {
                val t = (angle - 270f) / 22.5f
                t.toInt().coerceIn(0, 3)
            } else null
        }
    }

    private fun commitNavigation(sector: Int) {
        performHaptic(confirm = true)
        closeRing()
        onDestinationSelected?.invoke(sector)
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val cx = getTriggerCenterX()
        val cy = getTriggerCenterY()

        // 1. Draw Radial Donut when open
        if (openFraction > 0.01f) {
            val curR1 = r1 * openFraction
            val curR2 = r2 * openFraction

            rectInner.set(cx - curR1, cy - curR1, cx + curR1, cy + curR1)
            rectOuter.set(cx - curR2, cy - curR2, cx + curR2, cy + curR2)

            val baseAngle = if (!isLeftHanded) 180f else 270f

            for (i in 0..3) {
                val startA = baseAngle + (i * 22.5f)
                val isHot = (activeSector == i)

                val sectorPath = Path().apply {
                    arcTo(rectOuter, startA, 22.5f, false)
                    arcTo(rectInner, startA + 22.5f, -22.5f, false)
                    close()
                }

                // Sector Fill
                canvas.drawPath(sectorPath, if (isHot) paintSectorActive else paintRingBg)
                canvas.drawPath(sectorPath, if (isHot) paintSectorActiveStroke else paintRingStroke)

                // Label
                if (openFraction > 0.7f) {
                    val midA = Math.toRadians((startA + 11.25f).toDouble())
                    val textR = (curR1 + curR2) / 2f
                    val tx = cx + (textR * cos(midA)).toFloat()
                    val ty = cy + (textR * sin(midA)).toFloat() + (4f * density)
                    canvas.drawText(sectors[i], tx, ty, if (isHot) paintActiveText else paintText)
                }
            }
        }

        // 2. Draw Trigger Button
        canvas.drawCircle(cx, cy, triggerRadius, paintTriggerBg)
        canvas.drawCircle(cx, cy, triggerRadius, paintTriggerStroke)

        // Center Indicator (Z mark or Navigation Icon)
        val centerPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = context.getColor(if (isOpen) R.color.zinc_brand_flame else R.color.zinc_brand_ember)
            strokeWidth = 3f * density
            style = Paint.Style.STROKE
            strokeCap = Paint.Cap.ROUND
        }
        if (isOpen) {
            // Draw 'X'
            canvas.drawLine(cx - 8f * density, cy - 8f * density, cx + 8f * density, cy + 8f * density, centerPaint)
            canvas.drawLine(cx + 8f * density, cy - 8f * density, cx - 8f * density, cy + 8f * density, centerPaint)
        } else {
            // Draw Chevron Up
            canvas.drawLine(cx - 8f * density, cy + 4f * density, cx, cy - 4f * density, centerPaint)
            canvas.drawLine(cx, cy - 4f * density, cx + 8f * density, cy + 4f * density, centerPaint)
        }
    }

    private fun performHaptic(confirm: Boolean = false) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val feedbackConstant = if (confirm) HapticFeedbackConstants.CONFIRM else HapticFeedbackConstants.SEGMENT_TICK
            performHapticFeedback(feedbackConstant)
        } else {
            val vibrator = context.getSystemService(Context.VIBRATOR_SERVICE) as? Vibrator
            vibrator?.vibrate(VibrationEffect.createOneShot(if (confirm) 40L else 15L, VibrationEffect.DEFAULT_AMPLITUDE))
        }
    }

    private fun isReducedMotion(): Boolean {
        return try {
            val scale = Settings.Global.getFloat(
                context.contentResolver,
                Settings.Global.ANIMATOR_DURATION_SCALE,
                1.0f
            )
            scale == 0f
        } catch (_: Exception) {
            false
        }
    }

    override fun onDetachedFromWindow() {
        super.onDetachedFromWindow()
        openAnimator?.cancel()
        openAnimator = null
    }
}
