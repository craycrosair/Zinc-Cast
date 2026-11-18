package com.zinccast.app.ui.kit

import android.content.Context
import android.graphics.drawable.GradientDrawable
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
    var openCount = 0
        private set

    internal fun opened() { onSheetOpening?.invoke(); openCount++ }
    internal fun closed() { openCount = (openCount - 1).coerceAtLeast(0) }
}

/**
 * Bottom-sheet scaffold: handle, title-m header with a visible 48 dp Close (ZC-UX-008), optional
 * subtitle, and a scrollable [body]. Top corners radius-3xl on surface-overlay.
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
    protected val titleView = Zui.text(context, ZType.TITLE_M, value = title, lines = 2)
    protected val subtitleView = Zui.text(context, ZType.META, R.color.zinc_text_secondary, subtitle ?: "")
    private val root: LinearLayout

    init {
        val r = Zui.dpf(context, Zui.R_3XL)
        root = Zui.vbox(context).apply {
            background = GradientDrawable().apply {
                setColor(context.getColor(R.color.zinc_surface_overlay))
                cornerRadii = floatArrayOf(r, r, r, r, 0f, 0f, 0f, 0f)
            }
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
            v.setPadding(v.paddingLeft, v.paddingTop, v.paddingRight, Zui.dp(context, Zui.S5) + nav.bottom)
            insets
        }
        setContentView(root)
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
        if (fullHeight) {
            findViewById<FrameLayout>(com.google.android.material.R.id.design_bottom_sheet)?.layoutParams?.height =
                ViewGroup.LayoutParams.MATCH_PARENT
        }
    }

    override fun onStart() {
        super.onStart()
        behavior.state = BottomSheetBehavior.STATE_EXPANDED
        findViewById<View>(com.google.android.material.R.id.design_bottom_sheet)?.setBackgroundColor(0)
        root.announceForAccessibility(titleView.text)
    }
}
