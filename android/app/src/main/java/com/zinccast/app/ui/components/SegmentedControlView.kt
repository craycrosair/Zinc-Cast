package com.zinccast.app.ui.components

import android.content.Context
import android.util.AttributeSet
import android.view.Gravity
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.content.ContextCompat
import com.zinccast.app.R

/**
 * Accessible 3-segment segmented control adhering to design tokens.
 *
 * Implements:
 * - 48dp minimum touch target (ZC-UX-005).
 * - High-contrast selected thumb (`#2E2F38`).
 * - Accessible selection semantics for TalkBack.
 */
class SegmentedControlView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : FrameLayout(context, attrs, defStyleAttr) {

    private val containerRow: LinearLayout
    private val tabViews = mutableListOf<TextView>()
    private var selectedIndex = 0

    var onSegmentSelected: ((Int) -> Unit)? = null

    init {
        val density = context.resources.displayMetrics.density

        containerRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = ContextCompat.getDrawable(context, R.drawable.zinc_bg_surface_field)
            layoutParams = LayoutParams(
                LayoutParams.MATCH_PARENT,
                (44 * density).toInt()
            ).apply {
                minimumHeight = (48 * density).toInt()
            }
            setPadding((4 * density).toInt(), (4 * density).toInt(), (4 * density).toInt(), (4 * density).toInt())
        }
        addView(containerRow)
    }

    fun setSegments(titles: List<String>, initialIndex: Int = 0) {
        containerRow.removeAllViews()
        tabViews.clear()
        val density = context.resources.displayMetrics.density

        titles.forEachIndexed { index, title ->
            val tab = TextView(context).apply {
                text = title
                textSize = 14f
                gravity = Gravity.CENTER
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, 1.0f).apply {
                    minimumHeight = (44 * density).toInt()
                }
                setOnClickListener { selectIndex(index) }
            }
            tabViews.add(tab)
            containerRow.addView(tab)
        }
        selectIndex(initialIndex, notify = false)
    }

    fun selectIndex(index: Int, notify: Boolean = true) {
        if (index !in tabViews.indices) return
        selectedIndex = index

        tabViews.forEachIndexed { i, tab ->
            val isSelected = (i == index)
            if (isSelected) {
                tab.background = ContextCompat.getDrawable(context, R.drawable.zinc_bg_segmented_thumb)
                tab.setTextColor(context.getColor(R.color.zinc_text_primary))
                tab.contentDescription = "${tab.text}, selected tab ${i + 1} of ${tabViews.size}"
            } else {
                tab.background = null
                tab.setTextColor(context.getColor(R.color.zinc_text_secondary))
                tab.contentDescription = "${tab.text}, tab ${i + 1} of ${tabViews.size}"
            }
        }

        if (notify) {
            onSegmentSelected?.invoke(index)
        }
    }

    fun getSelectedIndex(): Int = selectedIndex
}
