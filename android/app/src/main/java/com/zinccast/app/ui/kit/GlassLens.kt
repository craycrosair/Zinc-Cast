package com.zinccast.app.ui.kit

import android.content.Context
import android.content.res.Configuration
import android.graphics.RenderEffect
import android.graphics.RuntimeShader
import android.os.Build
import androidx.annotation.RequiresApi

/**
 * What makes glass liquid: near its rim it bends what is behind it, as the edge of a thick lens
 * does, and it keeps the brightness of what shows through within a range that the text on it can be
 * read against, whatever a film or a photo puts there. All lengths are in the pixels of the
 * recorded backdrop.
 */
@RequiresApi(Build.VERSION_CODES.TIRAMISU)
internal object GlassLens {
    private const val RIM_DP = 18f
    private const val BEND_DP = 24f

    /** Brightest backdrop under the dark tint, darkest under the light one: 4.5:1 for secondary text. */
    private const val DARK_LIMIT = 0.42f
    private const val LIGHT_LIMIT = 0.64f

    /** `bend(t)`: how far a point is moved, 0 inside the rim to 1 at the edge. */
    private const val COMMON = """
        uniform shader content;
        uniform float rim;
        uniform float strength;
        uniform float limit;
        uniform float light;
        float bend(float d) {
            float t = clamp(1.0 - d / rim, 0.0, 1.0);
            return 1.0 - sqrt(1.0 - t * t);
        }
        half4 glass(float2 at) {
            half3 c = content.eval(at).rgb;
            float y = dot(c, half3(0.2126, 0.7152, 0.0722));
            c = clamp(mix(half3(y), c, 1.5), 0.0, 1.0);
            y = dot(c, half3(0.2126, 0.7152, 0.0722));
            if (light < 0.5) { c *= min(1.0, limit / max(y, 0.001)); }
            else if (y < limit) { c = mix(c, half3(1.0), (limit - y) / (1.0 - y)); }
            return half4(c, 1.0);
        }
    """

    private const val ROUND_RECT = COMMON + """
        uniform float2 size;
        uniform float radius;
        float edge(float2 p) {
            float2 q = abs(p) - size * 0.5 + radius;
            return radius - length(max(q, float2(0.0))) - min(max(q.x, q.y), 0.0);
        }
        half4 main(float2 xy) {
            float2 p = xy - size * 0.5;
            float f = bend(edge(p));
            if (f <= 0.0) { return glass(xy); }
            float2 n = float2(edge(p - float2(0.5, 0.0)) - edge(p + float2(0.5, 0.0)),
                              edge(p - float2(0.0, 0.5)) - edge(p + float2(0.0, 0.5)));
            return glass(xy - n / max(length(n), 0.001) * f * strength);
        }
    """

    /** Two rings of wedges round a centre: the round menu, and the remote. */
    private const val WEDGES = COMMON + """
        uniform float2 center;
        uniform float4 tiers;
        uniform float2 spans;
        uniform float2 starts;
        uniform float2 gaps;
        half4 main(float2 xy) {
            float2 v = xy - center;
            float r = max(length(v), 0.001);
            bool inner = r < (tiers.y + tiers.z) * 0.5;
            float r1 = inner ? tiers.x : tiers.z;
            float r2 = inner ? tiers.y : tiers.w;
            float span = inner ? spans.x : spans.y;
            float gap = inner ? gaps.x : gaps.y;
            float a = degrees(atan(v.y, v.x)) - (inner ? starts.x : starts.y) + 720.0;
            float off = mod(a, span) - span * 0.5;
            float2 out_ = v / r;
            float2 side = float2(-out_.y, out_.x) * sign(off);
            float2 move = out_ * (bend(r2 - r) - bend(r - r1));
            if (span < 359.0) { move += side * bend(radians((span - gap) * 0.5 - abs(off)) * r); }
            return glass(xy - move * strength);
        }
    """

    fun roundRect(ctx: Context, w: Float, h: Float, radius: Float, density: Float): RenderEffect {
        val s = RuntimeShader(ROUND_RECT)
        s.setFloatUniform("size", w, h)
        s.setFloatUniform("radius", radius)
        // A thin bar keeps a part that isn't bent.
        return effect(ctx, s, minOf(RIM_DP * density, minOf(w, h) * 0.4f), density)
    }

    class Wedges(
        val cx: Float, val cy: Float,
        val innerR1: Float, val innerR2: Float, val outerR1: Float, val outerR2: Float,
        val innerSpan: Float, val outerSpan: Float,
        val innerStart: Float, val outerStart: Float,
        val innerGap: Float, val outerGap: Float,
    )

    fun wedges(ctx: Context, g: Wedges, scale: Float, density: Float): RenderEffect {
        val s = RuntimeShader(WEDGES)
        s.setFloatUniform("center", g.cx * scale, g.cy * scale)
        s.setFloatUniform("tiers", g.innerR1 * scale, g.innerR2 * scale, g.outerR1 * scale, g.outerR2 * scale)
        s.setFloatUniform("spans", g.innerSpan, g.outerSpan)
        s.setFloatUniform("starts", g.innerStart, g.outerStart)
        s.setFloatUniform("gaps", g.innerGap, g.outerGap)
        return effect(ctx, s, RIM_DP * density * scale, density * scale)
    }

    private fun effect(ctx: Context, s: RuntimeShader, rim: Float, density: Float): RenderEffect {
        val night = ctx.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK == Configuration.UI_MODE_NIGHT_YES
        s.setFloatUniform("rim", rim)
        s.setFloatUniform("strength", BEND_DP * density)
        s.setFloatUniform("light", if (night) 0f else 1f)
        s.setFloatUniform("limit", if (night) DARK_LIMIT else LIGHT_LIMIT)
        return RenderEffect.createRuntimeShaderEffect(s, "content")
    }
}
