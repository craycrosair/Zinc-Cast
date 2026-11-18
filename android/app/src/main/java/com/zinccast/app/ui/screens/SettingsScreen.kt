package com.zinccast.app.ui.screens

import android.content.Context
import android.view.View
import androidx.appcompat.widget.SwitchCompat
import androidx.core.view.ViewCompat
import androidx.core.view.accessibility.AccessibilityNodeInfoCompat
import androidx.core.widget.NestedScrollView
import com.zinccast.app.R
import com.zinccast.app.ui.kit.Zui
import com.zinccast.app.ui.kit.Zui.margins
import com.zinccast.app.ui.kit.ZType
import com.zinccast.app.zinc

/**
 * Settings (from the gear on Home). Deliberately small — see
 * docs/ZINC_CAST_SETTINGS_SIMPLIFICATION.md for what was removed and why.
 */
class SettingsScreen(context: Context) : NestedScrollView(context) {

    var onClose: (() -> Unit)? = null
    var onClearBrowsingData: (() -> Unit)? = null
    var onNavigationSettingsChanged: (() -> Unit)? = null

    private val column = Zui.vbox(context)
    private val prefs = context.zinc.prefs
    // Filled after boot: reading it calls into the native library, which must not load on the main thread first.
    private val engineLine = Zui.text(context, ZType.META, R.color.zinc_text_tertiary, "").apply {
        setPadding(Zui.dp(context, 72), 0, Zui.dp(context, 16), Zui.dp(context, 12))
    }

    fun showEngineVersion(v: String) { engineLine.text = "Engine $v" }

    init {
        setBackgroundColor(context.getColor(R.color.zinc_surface_0))
        isFillViewport = true
        column.setPadding(Zui.dp(context, 8), Zui.dp(context, 8), Zui.dp(context, Zui.S5), Zui.dp(context, 48))
        column.addView(Zui.hbox(context).apply {
            minimumHeight = Zui.dp(context, 56)
            addView(Zui.iconButton(context, R.drawable.ic_zinc_back, "Back") { onClose?.invoke() })
            addView(Zui.text(context, ZType.TITLE_M, value = "Settings").apply { androidx.core.view.ViewCompat.setAccessibilityHeading(this, true) })
        })
        val inner = Zui.vbox(context).apply { setPadding(Zui.dp(context, 12), 0, 0, 0) }
        column.addView(inner)

        inner.addView(section("Navigation and accessibility"))
        inner.addView(group(
            switchRow("Left-handed", "Put the navigation button in the bottom-left corner.", prefs.leftHanded) {
                prefs.leftHanded = it; onNavigationSettingsChanged?.invoke()
            },
            switchRow("List navigation", "Open a list of destinations instead of the corner ring. Useful with switch access or if dragging is hard.", prefs.listNavigation) {
                prefs.listNavigation = it; onNavigationSettingsChanged?.invoke()
            },
            switchRow("Reduce motion", "Use simple fades instead of movement. Android's “Remove animations” also turns this on.", prefs.reduceMotion) {
                prefs.reduceMotion = it
            },
        ))

        inner.addView(section("Privacy"))
        inner.addView(group(
            Zui.listRow(context, R.drawable.ic_zinc_trash, "Clear browsing data",
                "History, cookies, site data, cache and what you cast. Your shortcuts and playlist stay.") {
                com.google.android.material.dialog.MaterialAlertDialogBuilder(context)
                    .setTitle("Clear browsing data?")
                    .setMessage("This removes your history, cookies, site data, cache and the list of what you cast. Your shortcuts and playlist stay.")
                    .setNegativeButton("Cancel", null)
                    .setPositiveButton("Clear") { _, _ -> onClearBrowsingData?.invoke() }
                    .show()
            }.apply { background = null },
        ))

        inner.addView(section("About"))
        val version = runCatching { context.packageManager.getPackageInfo(context.packageName, 0).versionName }.getOrNull() ?: ""
        inner.addView(group(
            Zui.listRow(context, R.drawable.ic_zinc_info, "Zinc Cast $version",
                "Works with DLNA / UPnP TVs on your Wi-Fi. Chromecast and AirPlay aren't supported yet.").apply {
                background = null; isFocusable = true
            },
            engineLine,
        ))
        addView(column)
    }

    private fun section(title: String) = Zui.text(context, ZType.EYEBROW, R.color.zinc_text_secondary, title.uppercase()).apply {
        letterSpacing = 0.06f
        androidx.core.view.ViewCompat.setAccessibilityHeading(this, true)
        contentDescription = title
    }.margins(top = Zui.S6, bottom = 8)

    private fun group(vararg rows: View) = Zui.vbox(context).apply {
        background = Zui.surface(context, R.color.zinc_surface_card, Zui.R_LG)
        clipToOutline = true
        rows.forEachIndexed { i, r ->
            if (i > 0) addView(View(context).apply {
                setBackgroundColor(context.getColor(R.color.zinc_line_subtle))
                layoutParams = Zui.lp(h = 1).apply { marginStart = Zui.dp(context, 16) }
            })
            addView(r)
        }
    }

    /** One target per row; announced as a switch with its state (ZC-UX-007). */
    private fun switchRow(title: String, summary: String, initial: Boolean, onChange: (Boolean) -> Unit): View {
        val sw = SwitchCompat(context).apply {
            isChecked = initial; isClickable = false; isFocusable = false
            importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
            thumbTintList = android.content.res.ColorStateList(
                arrayOf(intArrayOf(android.R.attr.state_checked), intArrayOf()),
                intArrayOf(context.getColor(R.color.zinc_text_on_accent), context.getColor(R.color.zinc_text_secondary)))
            trackTintList = android.content.res.ColorStateList(
                arrayOf(intArrayOf(android.R.attr.state_checked), intArrayOf()),
                intArrayOf(context.getColor(R.color.zinc_cta_top), context.getColor(R.color.zinc_surface_selected)))
        }
        val row = Zui.hbox(context).apply {
            minimumHeight = Zui.dp(context, 64)
            setPadding(Zui.dp(context, 16), Zui.dp(context, 12), Zui.dp(context, 12), Zui.dp(context, 12))
            addView(Zui.vbox(context).apply {
                layoutParams = Zui.lp(0, -2, 1f).apply { marginEnd = Zui.dp(context, 12) }
                addView(Zui.text(context, ZType.BODY_STRONG, value = title))
                addView(Zui.text(context, ZType.META, R.color.zinc_text_secondary, summary).margins(top = 2))
            })
            addView(sw)
            Zui.pressable(this, Zui.R_LG)
            setOnClickListener {
                sw.isChecked = !sw.isChecked
                onChange(sw.isChecked)
                sendAccessibilityEvent(android.view.accessibility.AccessibilityEvent.TYPE_VIEW_CLICKED)
            }
        }
        ViewCompat.setAccessibilityDelegate(row, object : androidx.core.view.AccessibilityDelegateCompat() {
            override fun onInitializeAccessibilityNodeInfo(host: View, info: AccessibilityNodeInfoCompat) {
                super.onInitializeAccessibilityNodeInfo(host, info)
                info.className = "android.widget.Switch"
                info.isCheckable = true
                info.isChecked = sw.isChecked
            }
        })
        return row
    }
}

