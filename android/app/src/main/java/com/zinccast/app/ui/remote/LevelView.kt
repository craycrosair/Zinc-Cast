package com.zinccast.app.ui.remote

import android.content.Context
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Shader
import android.view.View
import com.zinccast.app.R
import com.zinccast.app.core.ZincMotion
import com.zinccast.app.ui.kit.Zui

/** The TV's volume as a column on the picture, for a moment after it changed. */
class LevelView(context: Context) : View(context) {
    private val d = resources.displayMetrics.density
    private val back = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = context.getColor(R.color.zinc_media_scrim) }
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val words = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = context.getColor(R.color.zinc_on_media); textAlign = Paint.Align.CENTER
        typeface = Zui.typeface(context, 700); textSize = 17 * resources.displayMetrics.scaledDensity
        setShadowLayer(3 * d, 0f, d, 0xB3000000.toInt())
    }
    private val clip = Path()
    private var shown = 0f
    private var want = 0

    init { alpha = 0f }

    private val leave = Runnable { animate().alpha(0f).setDuration(if (ZincMotion.reduced(context)) 0 else 180).start() }

    fun show(percent: Int) {
        if (alpha == 0f) shown = percent.toFloat()
        want = percent
        animate().cancel(); alpha = 1f
        removeCallbacks(leave); postDelayed(leave, 1_200)
        invalidate()
    }

    override fun onSizeChanged(w: Int, h: Int, ow: Int, oh: Int) {
        clip.reset(); clip.addRoundRect(RectF(0f, 0f, w.toFloat(), h.toFloat()), 14 * d, 14 * d, Path.Direction.CW)
        fill.shader = LinearGradient(0f, 0f, 0f, h.toFloat(), context.getColor(R.color.zinc_brand_ember), context.getColor(R.color.zinc_cta_bottom), Shader.TileMode.CLAMP)
    }

    override fun onDraw(c: Canvas) {
        val step = (want - shown) * 0.4f
        shown = if (kotlin.math.abs(want - shown) < 0.5f || ZincMotion.reduced(context)) want.toFloat() else { postInvalidateOnAnimation(); shown + step }
        c.save(); c.clipPath(clip)
        c.drawRect(0f, 0f, width.toFloat(), height.toFloat(), back)
        c.drawRect(0f, height * (1f - shown / 100f), width.toFloat(), height.toFloat(), fill)
        c.restore()
        c.drawText("$want", width / 2f, height - 10 * d, words)
    }

    override fun onDetachedFromWindow() { removeCallbacks(leave); super.onDetachedFromWindow() }
}
