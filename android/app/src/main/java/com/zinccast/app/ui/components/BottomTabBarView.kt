package com.zinccast.app.ui.components

import android.content.Context
import android.util.AttributeSet
import android.view.Gravity
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.content.ContextCompat
import com.zinccast.app.R

enum class NavDestination {
    HOME,
    BROWSER,
    LIBRARY,
    LIVE
}

/**
 * Production Bottom Tab Bar adhering to Decision #4:
 * Navigation Home · Browser · Library · Live as a tab bar.
 *
 * Implements:
 * - 48dp minimum hit targets (ZC-UX-005).
 * - "Live TV" TalkBack disambiguation (ZC-UX-031).
 * - High-contrast selection indicator with brand ember accent.
 */
class BottomTabBarView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : LinearLayout(context, attrs, defStyleAttr) {

    private val tabs = mutableListOf<LinearLayout>()
    private val icons = mutableListOf<ImageView>()
    private val labels = mutableListOf<TextView>()

    private var currentDestination = NavDestination.HOME
    var onTabSelected: ((NavDestination) -> Unit)? = null

    init {
        orientation = HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        setBackgroundColor(context.getColor(R.color.zinc_surface_nav))
        val density = context.resources.displayMetrics.density

        layoutParams = LayoutParams(
            LayoutParams.MATCH_PARENT,
            (64 * density).toInt()
        ).apply {
            minimumHeight = (64 * density).toInt()
        }

        setupTab(NavDestination.HOME, "Home", R.drawable.ic_zinc_home)
        setupTab(NavDestination.BROWSER, "Browser", R.drawable.ic_zinc_browser)
        setupTab(NavDestination.LIBRARY, "Library", R.drawable.ic_zinc_library)
        setupTab(NavDestination.LIVE, "Live", R.drawable.ic_zinc_live)

        setSelected(NavDestination.HOME, notify = false)
    }

    private fun setupTab(destination: NavDestination, labelText: String, iconRes: Int) {
        val density = context.resources.displayMetrics.density

        val tab = LinearLayout(context).apply {
            orientation = VERTICAL
            gravity = Gravity.CENTER
            layoutParams = LayoutParams(0, LayoutParams.MATCH_PARENT, 1.0f).apply {
                minimumWidth = (48 * density).toInt()
                minimumHeight = (48 * density).toInt()
            }
            isClickable = true
            isFocusable = true
            setOnClickListener { setSelected(destination) }
        }

        val icon = ImageView(context).apply {
            layoutParams = LayoutParams((24 * density).toInt(), (24 * density).toInt())
            setImageDrawable(ContextCompat.getDrawable(context, iconRes))
            setColorFilter(context.getColor(R.color.zinc_text_icon))
        }
        tab.addView(icon)

        val label = TextView(context).apply {
            text = labelText
            textSize = 11f
            setTextColor(context.getColor(R.color.zinc_text_secondary))
            setPadding(0, (2 * density).toInt(), 0, 0)
        }
        tab.addView(label)

        // Remediation for ZC-UX-031: "Live" misread
        val a11yName = if (destination == NavDestination.LIVE) "Live TV" else labelText
        tab.contentDescription = "$a11yName, tab ${tabs.size + 1} of 4"

        tabs.add(tab)
        icons.add(icon)
        labels.add(label)
        addView(tab)
    }

    fun setSelected(destination: NavDestination, notify: Boolean = true) {
        currentDestination = destination
        val selectedIdx = destination.ordinal

        tabs.forEachIndexed { idx, tab ->
            val isSelected = (idx == selectedIdx)
            val icon = icons[idx]
            val label = labels[idx]

            if (isSelected) {
                icon.setColorFilter(context.getColor(R.color.zinc_brand_ember))
                label.setTextColor(context.getColor(R.color.zinc_brand_ember))
                tab.isSelected = true
            } else {
                icon.setColorFilter(context.getColor(R.color.zinc_text_icon))
                label.setTextColor(context.getColor(R.color.zinc_text_secondary))
                tab.isSelected = false
            }
        }

        if (notify) {
            onTabSelected?.invoke(destination)
        }
    }

    fun getSelected(): NavDestination = currentDestination
}
