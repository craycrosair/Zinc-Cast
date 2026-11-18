package com.zinccast.app.ui.screens

import android.content.Context
import android.util.AttributeSet
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.appcompat.widget.SwitchCompat
import androidx.core.content.ContextCompat
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.zinccast.app.R
import com.zinccast.core.coreVersion

/**
 * Settings Screen implementing frames S1–S7 and remediating:
 * - ZC-UX-007: Toggles are not nested inside links; rows expose proper switch semantics.
 * - ZC-UX-020: Approval gate toggle for Quarter-Donut V3 navigation.
 * - ZC-UX-027: Unreleased features are not presented without clear status.
 */
class SettingsScreen @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : ScrollView(context, attrs, defStyleAttr) {

    private val container: LinearLayout

    var onQuarterDonutToggled: ((Boolean) -> Unit)? = null
    var onLeftHandedToggled: ((Boolean) -> Unit)? = null
    var onReducedMotionToggled: ((Boolean) -> Unit)? = null
    var onCloseSettings: (() -> Unit)? = null
    var onOpenDeviceDiscovery: (() -> Unit)? = null

    private var isQuarterDonutEnabled = false
    private var isLeftHandedEnabled = false
    private var isReducedMotionEnabled = false

    init {
        isFillViewport = true
        val density = context.resources.displayMetrics.density

        container = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding((16 * density).toInt(), (16 * density).toInt(), (16 * density).toInt(), (140 * density).toInt())
        }

        // Header with Back / Close Button (48dp touch target)
        val header = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                (48 * density).toInt()
            ).apply {
                bottomMargin = (12 * density).toInt()
            }
        }
        val btnBack = ImageView(context).apply {
            layoutParams = LinearLayout.LayoutParams((48 * density).toInt(), (48 * density).toInt())
            setPadding((12 * density).toInt(), (12 * density).toInt(), (12 * density).toInt(), (12 * density).toInt())
            setImageDrawable(ContextCompat.getDrawable(context, R.drawable.ic_zinc_back))
            setColorFilter(context.getColor(R.color.zinc_text_primary))
            contentDescription = "Close Settings"
            setOnClickListener { onCloseSettings?.invoke() }
        }
        header.addView(btnBack)

        val headerTitle = TextView(context).apply {
            text = "Settings"
            textSize = 22f
            setTextColor(context.getColor(R.color.zinc_text_primary))
            setPadding((8 * density).toInt(), 0, 0, 0)
        }
        header.addView(headerTitle)
        container.addView(header)

        // --- Section 1: Navigation & Accessibility (Approval Gate) ---
        addSectionHeader("Navigation & Accessibility")

        // Quarter-Donut V3 Toggle (Approval Gate)
        addSwitchRow(
            title = "Quarter-Donut V3 Navigation",
            subtitle = "Experimental radial corner navigation prototype (requires review)",
            initialState = isQuarterDonutEnabled
        ) { isChecked ->
            isQuarterDonutEnabled = isChecked
            onQuarterDonutToggled?.invoke(isChecked)
        }

        // Left-Handed Mode Toggle
        addSwitchRow(
            title = "Left-Handed Corner Mode",
            subtitle = "Anchors Quarter-Donut trigger in bottom-left corner",
            initialState = isLeftHandedEnabled
        ) { isChecked ->
            isLeftHandedEnabled = isChecked
            onLeftHandedToggled?.invoke(isChecked)
        }

        // Reduced Motion Toggle
        addSwitchRow(
            title = "Reduced Motion",
            subtitle = "Disables radial scales and continuous spinners; uses calm opacity fades",
            initialState = isReducedMotionEnabled
        ) { isChecked ->
            isReducedMotionEnabled = isChecked
            onReducedMotionToggled?.invoke(isChecked)
        }

        // --- Section 2: Casting & Device Management ---
        addSectionHeader("Casting & Devices")

        addActionRow("Default Renderer", "None selected (Auto-discover)") {
            onOpenDeviceDiscovery?.invoke()
        }

        addActionRow("SSDP Discovery Window", "3 seconds (Standard battery-safe)") {
            val options = arrayOf("1 second (Fast)", "3 seconds (Standard battery-safe)", "5 seconds (Thorough)")
            MaterialAlertDialogBuilder(context)
                .setTitle("SSDP Discovery Window")
                .setItems(options) { _, which ->
                    android.widget.Toast.makeText(context, "Selected: ${options[which]}", android.widget.Toast.LENGTH_SHORT).show()
                }
                .show()
        }

        // --- Section 3: Privacy & Data ---
        addSectionHeader("Privacy & Data")

        addActionRow("Clear Search History & Cache", "Removes temporary previews and recent searches") {
            MaterialAlertDialogBuilder(context)
                .setTitle("Clear Data")
                .setMessage("Are you sure you want to clear your local search history and web cache?")
                .setPositiveButton("Clear") { _, _ ->
                    android.webkit.WebView(context).clearCache(true)
                    android.widget.Toast.makeText(context, "Search history and web cache cleared", android.widget.Toast.LENGTH_SHORT).show()
                }
                .setNegativeButton("Cancel", null)
                .show()
        }

        // --- Section 4: About Zinc Cast ---
        addSectionHeader("About Zinc Cast")

        val aboutCard = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            background = ContextCompat.getDrawable(context, R.drawable.zinc_bg_surface_card)
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                bottomMargin = (16 * density).toInt()
            }
            setPadding((16 * density).toInt(), (16 * density).toInt(), (16 * density).toInt(), (16 * density).toInt())
        }

        val appNameVer = TextView(context).apply {
            text = "Zinc Cast v0.3.0"
            textSize = 15f
            setTextColor(context.getColor(R.color.zinc_text_primary))
        }
        aboutCard.addView(appNameVer)

        val rustCoreVer = TextView(context).apply {
            text = "Rust Core Version: ${coreVersion()}\nBridge: UniFFI (libzinc_ffi.so)\nSecurity: Android System Trust Store TLS"
            textSize = 12.5f
            setTextColor(context.getColor(R.color.zinc_text_secondary))
            setPadding(0, (6 * density).toInt(), 0, 0)
        }
        aboutCard.addView(rustCoreVer)
        container.addView(aboutCard)

        addView(container)
    }

    private fun addSectionHeader(title: String) {
        val density = context.resources.displayMetrics.density
        val text = TextView(context).apply {
            this.text = title
            textSize = 15f
            setTextColor(context.getColor(R.color.zinc_brand_ember))
            setPadding(0, (16 * density).toInt(), 0, (8 * density).toInt())
        }
        container.addView(text)
    }

    private fun addSwitchRow(
        title: String,
        subtitle: String,
        initialState: Boolean,
        onToggle: (Boolean) -> Unit
    ) {
        val density = context.resources.displayMetrics.density

        // Remediates ZC-UX-007: entire row acts as a single toggle target with Switch role
        val row = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = ContextCompat.getDrawable(context, R.drawable.zinc_bg_surface_card)
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                bottomMargin = (8 * density).toInt()
                minimumHeight = (64 * density).toInt()
            }
            setPadding((16 * density).toInt(), (12 * density).toInt(), (16 * density).toInt(), (12 * density).toInt())
            isClickable = true
            isFocusable = true
        }

        val textCol = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1.0f)
        }
        val tView = TextView(context).apply {
            text = title
            textSize = 14.5f
            setTextColor(context.getColor(R.color.zinc_text_primary))
        }
        textCol.addView(tView)

        val sView = TextView(context).apply {
            text = subtitle
            textSize = 12f
            setTextColor(context.getColor(R.color.zinc_text_secondary))
            setPadding(0, (2 * density).toInt(), 0, 0)
        }
        textCol.addView(sView)
        row.addView(textCol)

        val switchWidget = SwitchCompat(context).apply {
            isChecked = initialState
            isClickable = false // Row handles click to avoid nested conflicts
            isFocusable = false
        }
        row.addView(switchWidget)

        androidx.core.view.ViewCompat.setAccessibilityDelegate(row, object : androidx.core.view.AccessibilityDelegateCompat() {
            override fun onInitializeAccessibilityNodeInfo(
                host: View,
                info: androidx.core.view.accessibility.AccessibilityNodeInfoCompat
            ) {
                super.onInitializeAccessibilityNodeInfo(host, info)
                info.className = "android.widget.Switch"
                info.isCheckable = true
                info.isChecked = switchWidget.isChecked
            }
        })

        row.setOnClickListener {
            val newState = !switchWidget.isChecked
            switchWidget.isChecked = newState
            row.sendAccessibilityEvent(android.view.accessibility.AccessibilityEvent.TYPE_VIEW_CLICKED)
            onToggle(newState)
        }

        container.addView(row)
    }

    private fun addActionRow(title: String, subtitle: String, onClick: () -> Unit) {
        val density = context.resources.displayMetrics.density

        val row = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = ContextCompat.getDrawable(context, R.drawable.zinc_bg_surface_card)
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                bottomMargin = (8 * density).toInt()
                minimumHeight = (60 * density).toInt()
            }
            setPadding((16 * density).toInt(), (10 * density).toInt(), (16 * density).toInt(), (10 * density).toInt())
            isClickable = true
            isFocusable = true
            setOnClickListener { onClick() }
        }

        val textCol = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1.0f)
        }
        val tView = TextView(context).apply {
            text = title
            textSize = 14.5f
            setTextColor(context.getColor(R.color.zinc_text_primary))
        }
        textCol.addView(tView)

        val sView = TextView(context).apply {
            text = subtitle
            textSize = 12f
            setTextColor(context.getColor(R.color.zinc_text_secondary))
        }
        textCol.addView(sView)
        row.addView(textCol)

        val chev = ImageView(context).apply {
            layoutParams = LinearLayout.LayoutParams((20 * density).toInt(), (20 * density).toInt())
            setImageDrawable(ContextCompat.getDrawable(context, R.drawable.ic_zinc_chevright))
            setColorFilter(context.getColor(R.color.zinc_text_icon))
        }
        row.addView(chev)
        container.addView(row)
    }
}
