package com.zinccast.app.ui.kit

import android.graphics.Path
import android.graphics.RectF
import kotlin.math.cos
import kotlin.math.sin

/** The floating wedge with rounded corners that the round menu and the remote are made of. */
internal class Wedge {
    val path = Path()
    private val rIn = RectF()
    private val rOut = RectF()

    /** From [startDeg] over [sweepDeg], between the radii [inR] and [outR]; [cIn] and [cOut] round its corners. */
    fun build(cx: Float, cy: Float, inR: Float, outR: Float, startDeg: Float, sweepDeg: Float, cIn: Float, cOut: Float): Path {
        rIn.set(cx - inR, cy - inR, cx + inR, cy + inR)
        rOut.set(cx - outR, cy - outR, cx + outR, cy + outR)
        val dtOut = Math.toDegrees((cOut / outR).toDouble()).toFloat()
        val dtIn = Math.toDegrees((cIn / inR).toDouble()).toFloat()
        val endDeg = startDeg + sweepDeg
        val t1 = Math.toRadians(startDeg.toDouble())
        val t2 = Math.toRadians(endDeg.toDouble())
        fun x(r: Float, t: Double) = (cx + r * cos(t)).toFloat()
        fun y(r: Float, t: Double) = (cy + r * sin(t)).toFloat()
        path.reset()
        path.arcTo(rOut, startDeg + dtOut, sweepDeg - 2f * dtOut, true)
        path.quadTo(x(outR, t2), y(outR, t2), x(outR - cOut, t2), y(outR - cOut, t2))
        path.lineTo(x(inR + cIn, t2), y(inR + cIn, t2))
        val in2 = Math.toRadians((endDeg - dtIn).toDouble())
        path.quadTo(x(inR, t2), y(inR, t2), x(inR, in2), y(inR, in2))
        path.arcTo(rIn, endDeg - dtIn, -(sweepDeg - 2f * dtIn), false)
        path.quadTo(x(inR, t1), y(inR, t1), x(inR + cIn, t1), y(inR + cIn, t1))
        path.lineTo(x(outR - cOut, t1), y(outR - cOut, t1))
        val out1 = Math.toRadians((startDeg + dtOut).toDouble())
        path.quadTo(x(outR, t1), y(outR, t1), x(outR, out1), y(outR, out1))
        path.close()
        return path
    }

    /** The outer edge of the last wedge without its corners, for the light on it: start and sweep. */
    fun outerEdge(outR: Float, startDeg: Float, sweepDeg: Float, cOut: Float): Pair<Float, Float> {
        val dt = Math.toDegrees((cOut / outR).toDouble()).toFloat() + 1.5f
        return startDeg + dt to sweepDeg - 2f * dt
    }
}
