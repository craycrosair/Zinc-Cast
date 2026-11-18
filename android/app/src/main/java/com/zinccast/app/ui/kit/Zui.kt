package com.zinccast.app.ui.kit

import android.animation.ObjectAnimator
import android.animation.StateListAnimator
import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Typeface
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.StateListDrawable
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.annotation.ColorRes
import androidx.annotation.DrawableRes
import androidx.core.content.ContextCompat
import androidx.core.content.res.ResourcesCompat
import androidx.core.widget.TextViewCompat
import com.zinccast.app.R
import kotlin.math.roundToInt

/** Type styles from tokens.json (size sp, line height sp, weight, tracking px). */
enum class ZType(val sp: Float, val lineSp: Float, val weight: Int, val trackingPx: Float) {
    DISPLAY(30f, 36f, 700, -0.7f),
    TITLE_L(26f, 30f, 700, -0.6f),
    TITLE_M(22f, 28f, 700, -0.4f),
    TITLE_S(19f, 24f, 700, -0.35f),
    BODY_STRONG(15f, 20f, 600, 0f),
    BODY(14f, 20f, 500, 0f),
    LABEL(14.5f, 18f, 600, 0f),
    META(12.5f, 16f, 500, 0f),
    EYEBROW(12f, 16f, 600, 0f),
    MICRO(11f, 13f, 600, 0f),
    NUMERIC(11.5f, 14f, 500, 0f),
}

/**
 * Zinc Cast view kit. Every screen builds from these so tokens (type, colour, radius, spacing,
 * pressed and focus states) are applied identically. Values mirror
 * ui-design/design-system/project/tokens.json; names are kept identical where possible.
 */
object Zui {
    // spacing tokens (dp)
    const val S1 = 4; const val S2 = 8; const val S3 = 12; const val S3H = 14; const val S4 = 16
    const val S5 = 20; const val S6 = 24; const val S8 = 32; const val S10 = 40
    // radius tokens (dp)
    const val R_XS = 6f; const val R_SM = 11f; const val R_MD = 14f; const val R_LG = 16f
    const val R_XL = 18f; const val R_2XL = 22f; const val R_3XL = 28f

    private val faces = HashMap<Int, Typeface>()

    fun dp(ctx: Context, v: Int): Int = (v * ctx.resources.displayMetrics.density).roundToInt()
    fun dpf(ctx: Context, v: Float): Float = v * ctx.resources.displayMetrics.density
    fun color(ctx: Context, @ColorRes res: Int): Int = ctx.getColor(res)

    fun typeface(ctx: Context, weight: Int): Typeface = faces.getOrPut(weight) {
        val res = when {
            weight >= 700 -> R.font.inter_bold
            weight >= 600 -> R.font.inter_semibold
            weight >= 500 -> R.font.inter_medium
            else -> R.font.inter_regular
        }
        ResourcesCompat.getFont(ctx, res) ?: Typeface.DEFAULT
    }

    fun style(tv: TextView, type: ZType) {
        val ctx = tv.context
        tv.typeface = typeface(ctx, type.weight)
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, type.sp)
        tv.includeFontPadding = false
        val linePx = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, type.lineSp, ctx.resources.displayMetrics)
        TextViewCompat.setLineHeight(tv, linePx.roundToInt())
        tv.letterSpacing = if (type.trackingPx == 0f) 0f else type.trackingPx / type.sp
        if (type == ZType.NUMERIC) tv.fontFeatureSettings = "tnum"
    }

    fun text(ctx: Context, type: ZType, @ColorRes color: Int = R.color.zinc_text_primary, value: CharSequence = "", lines: Int = 0): TextView =
        TextView(ctx).apply {
            style(this, type)
            setTextColor(ctx.getColor(color))
            text = value
            if (lines > 0) { maxLines = lines; ellipsize = TextUtils.TruncateAt.END }
        }

    fun rounded(ctx: Context, fill: Int, radiusDp: Float, stroke: Int? = null, strokeDp: Float = 1f): GradientDrawable =
        GradientDrawable().apply {
            setColor(fill)
            cornerRadius = dpf(ctx, radiusDp)
            if (stroke != null) setStroke(dpf(ctx, strokeDp).roundToInt().coerceAtLeast(1), stroke)
        }

    fun surface(ctx: Context, @ColorRes fill: Int, radiusDp: Float, @ColorRes stroke: Int? = null) =
        rounded(ctx, ctx.getColor(fill), radiusDp, stroke?.let { ctx.getColor(it) })

    fun cta(ctx: Context, radiusDp: Float): GradientDrawable = GradientDrawable(
        GradientDrawable.Orientation.TOP_BOTTOM,
        intArrayOf(ctx.getColor(R.color.zinc_cta_top), ctx.getColor(R.color.zinc_cta_bottom)),
    ).apply { cornerRadius = dpf(ctx, radiusDp) }

    /** Pressed = opacity 0.85 (valid with and without reduced motion); focused = 2 dp accent ring. */
    fun pressable(v: View, radiusDp: Float = R_LG) {
        val ctx = v.context
        v.isClickable = true
        v.isFocusable = true
        v.stateListAnimator = StateListAnimator().apply {
            addState(intArrayOf(android.R.attr.state_pressed), ObjectAnimator.ofFloat(v, View.ALPHA, 0.85f).setDuration(60))
            addState(intArrayOf(android.R.attr.state_enabled), ObjectAnimator.ofFloat(v, View.ALPHA, 1f).setDuration(90))
            addState(intArrayOf(), ObjectAnimator.ofFloat(v, View.ALPHA, 0.45f).setDuration(0))
        }
        v.foreground = focusRing(ctx, radiusDp)
    }

    fun focusRing(ctx: Context, radiusDp: Float): Drawable = StateListDrawable().apply {
        addState(intArrayOf(android.R.attr.state_focused),
            rounded(ctx, 0, radiusDp, ctx.getColor(R.color.zinc_accent), 2f))
    }

    fun icon(ctx: Context, @DrawableRes res: Int, sizeDp: Int, @ColorRes tint: Int = R.color.zinc_text_icon): ImageView =
        ImageView(ctx).apply {
            setImageResource(res)
            imageTintList = ColorStateList.valueOf(ctx.getColor(tint))
            layoutParams = LinearLayout.LayoutParams(dp(ctx, sizeDp), dp(ctx, sizeDp))
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }

    fun iconButton(ctx: Context, @DrawableRes res: Int, desc: String, @ColorRes tint: Int = R.color.zinc_text_icon, onClick: (View) -> Unit): ImageView =
        ImageView(ctx).apply {
            setImageResource(res)
            imageTintList = ColorStateList.valueOf(ctx.getColor(tint))
            val p = dp(ctx, 12); setPadding(p, p, p, p)
            layoutParams = LinearLayout.LayoutParams(dp(ctx, 48), dp(ctx, 48))
            contentDescription = desc
            pressable(this, 24f)
            setOnClickListener(onClick)
        }

    private fun button(ctx: Context, label: String, @DrawableRes iconRes: Int?, bg: Drawable, @ColorRes fg: Int, onClick: (View) -> Unit): TextView =
        TextView(ctx).apply {
            style(this, ZType.LABEL)
            text = label
            setTextColor(ctx.getColor(fg))
            gravity = Gravity.CENTER
            background = bg
            minHeight = dp(ctx, 48)
            minimumHeight = dp(ctx, 48)
            setPadding(dp(ctx, 18), 0, dp(ctx, 18), 0)
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            if (iconRes != null) {
                val d = ContextCompat.getDrawable(ctx, iconRes)!!.mutate()
                val s = dp(ctx, 18); d.setBounds(0, 0, s, s); d.setTint(ctx.getColor(fg))
                setCompoundDrawablesRelative(d, null, null, null)
                compoundDrawablePadding = dp(ctx, 8)
            }
            pressable(this, 24f)
            setOnClickListener(onClick)
        }

    fun primaryButton(ctx: Context, label: String, @DrawableRes icon: Int? = null, onClick: (View) -> Unit) =
        button(ctx, label, icon, cta(ctx, 24f), R.color.zinc_text_on_accent, onClick)

    fun secondaryButton(ctx: Context, label: String, @DrawableRes icon: Int? = null, onClick: (View) -> Unit) =
        button(ctx, label, icon, surface(ctx, R.color.zinc_surface_control, 24f), R.color.zinc_text_primary, onClick)

    fun ghostButton(ctx: Context, label: String, @DrawableRes icon: Int? = null, @ColorRes fg: Int = R.color.zinc_accent, onClick: (View) -> Unit) =
        button(ctx, label, icon, rounded(ctx, 0, 24f), fg, onClick).apply { setPadding(dp(ctx, 12), 0, dp(ctx, 12), 0) }

    fun chip(ctx: Context, label: String, selected: Boolean, onClick: (View) -> Unit): TextView = TextView(ctx).apply {
        style(this, ZType.LABEL)
        text = label
        gravity = Gravity.CENTER
        minHeight = dp(ctx, 40)
        setPadding(dp(ctx, 16), 0, dp(ctx, 16), 0)
        setChipSelected(this, selected)
        pressable(this, 20f)
        setOnClickListener(onClick)
    }

    fun setChipSelected(chip: TextView, selected: Boolean) {
        val ctx = chip.context
        chip.isSelected = selected
        chip.background = if (selected) surface(ctx, R.color.zinc_surface_selected, 20f)
        else surface(ctx, R.color.zinc_surface_control, 20f)
        chip.setTextColor(ctx.getColor(if (selected) R.color.zinc_text_primary else R.color.zinc_text_secondary))
    }

    fun vbox(ctx: Context) = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
    fun hbox(ctx: Context) = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }

    fun lp(w: Int = ViewGroup.LayoutParams.MATCH_PARENT, h: Int = ViewGroup.LayoutParams.WRAP_CONTENT, weight: Float = 0f) =
        LinearLayout.LayoutParams(w, h, weight)

    fun View.margins(top: Int = 0, bottom: Int = 0, start: Int = 0, end: Int = 0): View {
        val ctx = context
        val p = (layoutParams as? ViewGroup.MarginLayoutParams) ?: lp()
        p.topMargin = dp(ctx, top); p.bottomMargin = dp(ctx, bottom)
        p.marginStart = dp(ctx, start); p.marginEnd = dp(ctx, end)
        layoutParams = p
        return this
    }

    fun spacer(ctx: Context, hDp: Int) = View(ctx).apply { layoutParams = lp(h = dp(ctx, hDp)) }
    fun flex(ctx: Context) = View(ctx).apply { layoutParams = lp(0, 1, 1f) }

    /** Section header: title-s on the left, optional text action on the right. */
    fun sectionHeader(ctx: Context, title: String, action: String? = null, onAction: ((View) -> Unit)? = null): LinearLayout =
        hbox(ctx).apply {
            layoutParams = lp().apply { bottomMargin = dp(ctx, S3) }
            minimumHeight = dp(ctx, 40)
            addView(text(ctx, ZType.TITLE_S, value = title).apply {
                layoutParams = lp(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                isFocusable = false
                androidx.core.view.ViewCompat.setAccessibilityHeading(this, true)
            })
            if (action != null && onAction != null) {
                addView(ghostButton(ctx, action, null, R.color.zinc_text_secondary, onAction).apply { minHeight = dp(ctx, 40) })
            }
        }

    /**
     * Two-line list row (row-h 60): optional 40 dp icon well, title, meta and a trailing view.
     * The whole row is one target.
     */
    fun listRow(
        ctx: Context,
        @DrawableRes iconRes: Int?,
        title: String,
        meta: String? = null,
        trailing: View? = null,
        @ColorRes iconTint: Int = R.color.zinc_text_icon,
        onClick: ((View) -> Unit)? = null,
    ): LinearLayout = hbox(ctx).apply {
        minimumHeight = dp(ctx, 60)
        setPadding(dp(ctx, S4), dp(ctx, 10), dp(ctx, if (trailing != null) 4 else S4), dp(ctx, 10))
        background = surface(ctx, R.color.zinc_surface_card, R_LG)
        if (iconRes != null) {
            addView(FrameLayout(ctx).apply {
                background = surface(ctx, R.color.zinc_surface_control, R_SM)
                layoutParams = lp(dp(ctx, 40), dp(ctx, 40)).apply { marginEnd = dp(ctx, S3) }
                addView(icon(ctx, iconRes, 20, iconTint).apply {
                    layoutParams = FrameLayout.LayoutParams(dp(ctx, 20), dp(ctx, 20), Gravity.CENTER)
                })
            })
        }
        addView(vbox(ctx).apply {
            layoutParams = lp(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            addView(text(ctx, ZType.BODY_STRONG, value = title, lines = 2))
            if (!meta.isNullOrEmpty()) addView(text(ctx, ZType.META, R.color.zinc_text_secondary, meta, 4).apply {
                setPadding(0, dp(ctx, 2), 0, 0)
            })
        })
        if (trailing != null) addView(trailing)
        if (onClick != null) { pressable(this, R_LG); setOnClickListener(onClick) }
    }

    /** Empty / error state: icon in a well, title, body, optional primary action. */
    fun emptyState(
        ctx: Context,
        @DrawableRes iconRes: Int,
        title: String,
        body: String,
        action: String? = null,
        @DrawableRes actionIcon: Int? = null,
        @ColorRes iconTint: Int = R.color.zinc_text_icon,
        onAction: ((View) -> Unit)? = null,
    ): LinearLayout = vbox(ctx).apply {
        gravity = Gravity.CENTER_HORIZONTAL
        setPadding(dp(ctx, S6), dp(ctx, S8), dp(ctx, S6), dp(ctx, S8))
        addView(FrameLayout(ctx).apply {
            background = rounded(ctx, ctx.getColor(R.color.zinc_surface_control), 32f)
            layoutParams = lp(dp(ctx, 64), dp(ctx, 64)).apply { bottomMargin = dp(ctx, S4) }
            addView(icon(ctx, iconRes, 28, iconTint).apply {
                layoutParams = FrameLayout.LayoutParams(dp(ctx, 28), dp(ctx, 28), Gravity.CENTER)
            })
        })
        addView(text(ctx, ZType.TITLE_S, value = title).apply { gravity = Gravity.CENTER; androidx.core.view.ViewCompat.setAccessibilityHeading(this, true) })
        addView(text(ctx, ZType.BODY, R.color.zinc_text_secondary, body).apply {
            gravity = Gravity.CENTER
            setPadding(0, dp(ctx, S2), 0, 0)
        })
        if (action != null && onAction != null) {
            addView(primaryButton(ctx, action, actionIcon, onAction).apply {
                layoutParams = lp(ViewGroup.LayoutParams.WRAP_CONTENT, dp(ctx, 48)).apply { topMargin = dp(ctx, S5) }
            })
        }
    }

    /** Domain without "www." for display. */
    fun displayHost(url: String): String =
        runCatching { java.net.URI(url).host?.removePrefix("www.") }.getOrNull() ?: url

    /** Letter tile text: first letters of up to two words ("Internet Archive" → "IA"). */
    fun initials(title: String): String {
        val words = title.split(' ', '-', '.', '(', ')', '/', '&').map { w -> w.filter { it.isLetterOrDigit() } }.filter { it.isNotEmpty() }
        return when {
            words.size >= 2 -> "${words[0][0]}${words[1][0]}".uppercase()
            words.isNotEmpty() -> words[0].take(1).uppercase()
            else -> "?"
        }
    }

    fun formatTime(ms: Long): String {
        val s = (ms / 1000).coerceAtLeast(0)
        val h = s / 3600; val m = (s % 3600) / 60; val sec = s % 60
        return if (h > 0) "%d:%02d:%02d".format(h, m, sec) else "%d:%02d".format(m, sec)
    }
}
