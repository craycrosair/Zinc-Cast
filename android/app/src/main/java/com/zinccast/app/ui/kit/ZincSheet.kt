package com.zinccast.app.ui.kit

import android.content.Context
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import com.google.android.material.bottomsheet.BottomSheetBehavior
import com.google.android.material.bottomsheet.BottomSheetDialog
import com.zinccast.app.R

/**
 * One modal layer at a time (nav spec rev 3, "Sheets and navigation"): before any sheet shows,
 * [SheetCoordinator] lets the host close the navigation ring and cancel a scrub. The open-sheet
 * count is derived from dialog show/dismiss, never toggled by callers.
 */
object SheetCoordinator {
    var onSheetOpening: (() -> Unit)? = null
    /**
     * Whether a sheet may blur what is behind it. The host returns false while a web page is on
     * screen (webpages are never blurred) — the sheet then uses its solid material.
     */
    var windowBlurAllowed: () -> Boolean = { true }
    var openCount = 0
        private set

    internal fun opened() { onSheetOpening?.invoke(); openCount++ }
    internal fun closed() { openCount = (openCount - 1).coerceAtLeast(0) }
}

/**
 * Bottom-sheet scaffold: handle, title-m header with a visible 48 dp Close (ZC-UX-008), optional
 * subtitle, and a scrollable [body]. It floats just inside the screen's edges, all corners round.
 */
open class ZincSheet(
    context: Context,
    title: String,
    subtitle: String? = null,
    private val fullHeight: Boolean = false,
) : BottomSheetDialog(context) {

    protected val ctx: Context = context
    val body: LinearLayout = Zui.vbox(context)
    protected val header: LinearLayout
    protected val titleView = Zui.text(context, ZType.TITLE_S, value = title, lines = 2)
    protected val subtitleView = Zui.text(context, ZType.META, R.color.zinc_text_secondary, subtitle ?: "")
    private val root: LinearLayout

    init {
        root = Zui.vbox(context).apply {
            background = sheetBackground(context, translucent = false)
            setPadding(Zui.dp(context, Zui.S5), Zui.dp(context, 10), Zui.dp(context, Zui.S5), Zui.dp(context, Zui.S5))
        }
        root.addView(View(context).apply {
            background = Zui.rounded(context, context.getColor(R.color.zinc_line_control), 2f)
            layoutParams = LinearLayout.LayoutParams(Zui.dp(context, 36), Zui.dp(context, 4)).apply {
                gravity = Gravity.CENTER_HORIZONTAL; bottomMargin = Zui.dp(context, Zui.S3)
            }
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        })
        header = Zui.hbox(context).apply {
            addView(Zui.vbox(context).apply {
                layoutParams = Zui.lp(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                androidx.core.view.ViewCompat.setAccessibilityHeading(titleView, true)
                addView(titleView)
                if (subtitle != null) addView(subtitleView.apply { setPadding(0, Zui.dp(context, 4), 0, 0) })
            })
            addView(Zui.iconButton(context, R.drawable.ic_zinc_x, "Close") { dismiss() })
        }
        root.addView(header)
        root.addView(Zui.spacer(context, Zui.S4))
        root.addView(ScrollView(context).apply {
            isFillViewport = false
            layoutParams = Zui.lp(h = ViewGroup.LayoutParams.WRAP_CONTENT)
            addView(body)
        })
        ViewCompat.setOnApplyWindowInsetsListener(root) { v, insets ->
            val nav = insets.getInsets(WindowInsetsCompat.Type.navigationBars() or WindowInsetsCompat.Type.ime())
            v.setPadding(v.paddingLeft, v.paddingTop, v.paddingRight, maxOf(Zui.dp(context, Zui.S5), nav.bottom + Zui.dp(context, 12) - Zui.dp(context, FLOAT_DP)))
            insets
        }
        setContentView(FrameLayout(context).apply {
            val gap = Zui.dp(context, FLOAT_DP)
            setPadding(gap, 0, gap, gap)
            addView(root, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        })
        setOnShowListener { SheetCoordinator.opened() }
        setOnDismissListener { SheetCoordinator.closed(); onDismissed(); afterDismiss?.invoke() }
    }

    protected open fun onDismissed() = Unit

    /** Runs after any dismissal (Close, Back, outside tap, programmatic). */
    var afterDismiss: (() -> Unit)? = null

    fun setSubtitle(text: String?) {
        subtitleView.text = text ?: ""
        subtitleView.visibility = if (text.isNullOrEmpty()) View.GONE else View.VISIBLE
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window?.setDimAmount(0.66f)
        behavior.state = BottomSheetBehavior.STATE_EXPANDED
        behavior.skipCollapsed = true
        // Tablets and landscape: a centred sheet, not a phone sheet stretched edge to edge.
        behavior.maxWidth = Zui.dp(ctx, 640)
        if (fullHeight) {
            findViewById<FrameLayout>(com.google.android.material.R.id.design_bottom_sheet)?.layoutParams?.height =
                ViewGroup.LayoutParams.MATCH_PARENT
        }
    }

    override fun onStart() {
        super.onStart()
        behavior.state = BottomSheetBehavior.STATE_EXPANDED
        findViewById<View>(com.google.android.material.R.id.design_bottom_sheet)?.setBackgroundColor(0)
        applyMaterial()
        root.announceForAccessibility(titleView.text)
    }

    /**
     * Glass Sheet: translucent #16171E @ 80 % over a native window blur (radius 40) on Android
     * 12+ when the system has cross-window blur on, Reduce transparency is off, and no web page
     * is behind. Otherwise the solid #1C1D25 sheet with the normal dim. One blur layer.
     */
    private fun applyMaterial() {
        val w = window ?: return
        val night = (ctx.resources.configuration.uiMode and android.content.res.Configuration.UI_MODE_NIGHT_MASK) ==
            android.content.res.Configuration.UI_MODE_NIGHT_YES
        androidx.core.view.WindowCompat.getInsetsController(w, w.decorView).apply {
            isAppearanceLightNavigationBars = !night
            isAppearanceLightStatusBars = !night
        }
        // Android 15+ (API 35) ignores the navigation bar colour (edge-to-edge); it still applies on API 26–34.
        if (android.os.Build.VERSION.SDK_INT < android.os.Build.VERSION_CODES.VANILLA_ICE_CREAM) {
            @Suppress("DEPRECATION")
            w.navigationBarColor = ctx.getColor(R.color.zinc_glass_sheet_solid)
        }
        val blur = android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.S &&
            !ZincGlass.reduced(ctx) && SheetCoordinator.windowBlurAllowed() &&
            (ctx.getSystemService(android.content.Context.WINDOW_SERVICE) as android.view.WindowManager).isCrossWindowBlurEnabled
        if (blur && android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.S) {
            w.addFlags(android.view.WindowManager.LayoutParams.FLAG_BLUR_BEHIND)
            w.attributes = w.attributes.apply { blurBehindRadius = Zui.dp(ctx, GlassMaterial.SHEET.blurDp.toInt()) }
            w.setDimAmount(0.4f)
        }
        usingBlur = blur
        light()
    }

    /** Android blurs behind the topmost window only: under another one the sheet is solid, or the page would show through. */
    private var covered = false

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (covered == hasFocus && isShowing) { covered = !hasFocus; if (usingBlur) light() }
    }

    /** The colour that lights the sheet from behind its picture (the film on the TV); null for none. */
    protected var glow: Int? = null
        set(value) { if (field != value) { field = value; light() } }

    private fun light() {
        val color = glow
        val reach = Zui.dp(ctx, 330).toFloat()
        val glass = usingBlur && !covered
        root.background = (if (color == null) sheetBackground(ctx, glass) else android.graphics.drawable.LayerDrawable(arrayOf(
            sheetBackground(ctx, glass),
            android.graphics.drawable.GradientDrawable().apply {
                gradientType = android.graphics.drawable.GradientDrawable.RADIAL_GRADIENT
                gradientRadius = reach
                setGradientCenter(0.5f, 0.16f)
                colors = intArrayOf((color and 0xFFFFFF) or ((if (Zui.isDark(ctx)) GLOW_DARK else GLOW_LIGHT) shl 24), color and 0xFFFFFF)
                cornerRadius = Zui.dp(ctx, 1) * Zui.R_SHEET
            },
        )))
    }

    /** True when this sheet is drawn over a live window blur (diagnostics). */
    var usingBlur = false
        private set

    private companion object {
        const val FLOAT_DP = 8
        // Text on it keeps its contrast.
        const val GLOW_DARK = 0x4D // 30 %
        const val GLOW_LIGHT = 0x24 // 14 %
        fun sheetBackground(c: Context, translucent: Boolean) =
            ZincGlass.background(c, GlassMaterial.SHEET, Zui.R_SHEET, translucent)
    }
}
