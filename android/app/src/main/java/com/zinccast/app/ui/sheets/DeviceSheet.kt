package com.zinccast.app.ui.sheets

import android.content.Context
import android.content.Intent
import android.provider.Settings
import android.view.Gravity
import android.view.View
import android.view.inputmethod.EditorInfo
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ProgressBar
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.zinccast.app.R
import com.zinccast.app.ui.kit.Zui
import com.zinccast.app.ui.kit.Zui.margins
import com.zinccast.app.ui.kit.ZType
import com.zinccast.app.ui.kit.ZincSheet
import com.zinccast.core.Renderer

/**
 * Choose a TV (D1 searching, D2 connecting, D3 couldn't connect, D5 no TVs found, D6 not on
 * Wi-Fi). Results stream in from engine events; the selected TV is marked "Connected" only after
 * the engine confirms the selection. Rows never claim a readiness the engine hasn't checked.
 */
class DeviceSheet(
    context: Context,
    private val onSelect: (Renderer) -> Unit,
    private val onRescan: () -> Unit,
    private val onAddByAddress: (String) -> Unit,
) : ZincSheet(context, "Choose a TV", "DLNA / UPnP devices on this Wi-Fi") {

    private val status = Zui.hbox(context)
    private val statusSpinner = ProgressBar(context)
    private val statusText = Zui.text(context, ZType.BODY, R.color.zinc_text_secondary, "")
    private val rows = Zui.vbox(context)
    private val extra = Zui.vbox(context)

    private var devices: List<Renderer> = emptyList()
    private var selectedId: String? = null
    private var scanning = false
    private var wifi = true
    private var connectingId: String? = null
    private val failures = mutableMapOf<String, String>()

    init {
        statusSpinner.indeterminateTintList = android.content.res.ColorStateList.valueOf(context.getColor(R.color.zinc_accent))
        status.minimumHeight = Zui.dp(context, 40)
        status.addView(statusSpinner, Zui.lp(Zui.dp(context, 16), Zui.dp(context, 16)).apply { marginEnd = Zui.dp(context, 10) })
        status.addView(statusText, Zui.lp(0, -2, 1f))
        statusText.accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
        body.addView(status)
        body.addView(rows.margins(top = 8))
        body.addView(extra)
        body.addView(Zui.ghostButton(context, "Add a TV by address", R.drawable.ic_zinc_plus, R.color.zinc_text_secondary) { askAddress() }
            .apply { layoutParams = Zui.lp(-2, Zui.dp(context, 48)).apply { topMargin = Zui.dp(context, 8) } })
    }

    fun update(devices: List<Renderer>, selectedId: String?, scanning: Boolean, wifi: Boolean) {
        this.devices = devices; this.selectedId = selectedId; this.scanning = scanning; this.wifi = wifi
        render()
    }

    fun setConnecting(id: String?) { connectingId = id; if (id != null) failures.remove(id); render() }
    fun setFailed(id: String, message: String) { connectingId = null; failures[id] = message; render() }

    private fun render() {
        val ctx = ctx
        rows.removeAllViews(); extra.removeAllViews()
        statusSpinner.visibility = if (scanning && wifi) View.VISIBLE else View.GONE
        statusText.text = when {
            !wifi -> "Not connected to Wi-Fi"
            scanning && devices.isEmpty() -> "Searching your network…"
            scanning -> "Searching… ${devices.size} found"
            else -> "${devices.size} TV${if (devices.size == 1) "" else "s"} found"
        }
        if (!wifi) {
            extra.addView(Zui.emptyState(ctx, R.drawable.ic_zinc_wifioff, "Connect to Wi-Fi",
                "Your phone and TV need to be on the same Wi-Fi network to cast.", "Open Wi-Fi settings", R.drawable.ic_zinc_wifi,
                R.color.zinc_status_warning) {
                runCatching { ctx.startActivity(Intent(Settings.ACTION_WIFI_SETTINGS)) }
            })
            return
        }
        devices.forEach { rows.addView(row(it)) }
        if (devices.isEmpty() && !scanning) noneFound()
        else if (!scanning) extra.addView(Zui.ghostButton(ctx, "Search again", R.drawable.ic_zinc_refresh) { onRescan() }
            .apply { layoutParams = Zui.lp(-2, Zui.dp(ctx, 48)) })
    }

    private fun row(r: Renderer): View {
        val ctx = ctx
        val selected = r.id == selectedId
        val connecting = r.id == connectingId
        val failure = failures[r.id]
        val trailing: View = when {
            connecting -> FrameLayout(ctx).apply {
                layoutParams = Zui.lp(Zui.dp(ctx, 48), Zui.dp(ctx, 48))
                addView(ProgressBar(ctx).apply {
                    indeterminateTintList = android.content.res.ColorStateList.valueOf(ctx.getColor(R.color.zinc_accent))
                    layoutParams = FrameLayout.LayoutParams(Zui.dp(ctx, 20), Zui.dp(ctx, 20), Gravity.CENTER)
                })
            }
            selected -> Zui.hbox(ctx).apply {
                setPadding(0, 0, Zui.dp(ctx, 12), 0)
                addView(Zui.icon(ctx, R.drawable.ic_zinc_check, 16, R.color.zinc_accent))
                addView(Zui.text(ctx, ZType.LABEL, R.color.zinc_accent, "Connected").apply { setPadding(Zui.dp(ctx, 4), 0, 0, 0) })
            }
            else -> Zui.text(ctx, ZType.LABEL, R.color.zinc_text_primary, if (failure != null) "Try again" else "Connect").apply {
                setPadding(Zui.dp(ctx, 12), 0, Zui.dp(ctx, 12), 0)
            }
        }
        val meta = failure ?: listOf(r.manufacturer.trim().trimEnd('.'), r.model).filter { it.isNotBlank() }.joinToString(" · ").ifEmpty { r.address }
        return Zui.listRow(ctx, R.drawable.ic_zinc_tv, r.name, meta, trailing,
            if (selected) R.color.zinc_accent else if (failure != null) R.color.zinc_status_danger else R.color.zinc_text_icon) {
            if (!connecting && !selected) onSelect(r)
        }.apply {
            minimumHeight = Zui.dp(ctx, 68)
            layoutParams = Zui.lp().apply { bottomMargin = Zui.dp(ctx, 8) }
            contentDescription = "${r.name}. ${when { selected -> "Connected"; connecting -> "Connecting"; failure != null -> failure; else -> "Connect" }}"
            if (failure != null) (getChildAt(1) as? LinearLayout)?.getChildAt(1)?.let { (it as android.widget.TextView).setTextColor(ctx.getColor(R.color.zinc_status_danger)) }
        }
    }

    /** D5: five checks and the honest DLNA-only note. */
    private fun noneFound() {
        val ctx = ctx
        extra.addView(Zui.text(ctx, ZType.TITLE_S, value = "No TVs found").margins(top = 4, bottom = 10))
        listOf(
            "Same Wi-Fi" to "Phone and TV on the same network, not a guest network",
            "TV ready" to "TV is on, with media sharing (DLNA) turned on",
            "Router" to "Client or AP isolation is off",
            "VPN" to "Any VPN on this phone is off",
            "Permission" to "Local network access is allowed for Zinc Cast",
        ).forEachIndexed { i, (t, d) ->
            extra.addView(Zui.hbox(ctx).apply {
                gravity = Gravity.TOP
                setPadding(0, Zui.dp(ctx, 6), 0, Zui.dp(ctx, 6))
                addView(Zui.text(ctx, ZType.MICRO, R.color.zinc_text_primary, "${i + 1}").apply {
                    gravity = Gravity.CENTER
                    background = Zui.rounded(ctx, ctx.getColor(R.color.zinc_surface_control), 11f)
                    layoutParams = Zui.lp(Zui.dp(ctx, 22), Zui.dp(ctx, 22)).apply { marginEnd = Zui.dp(ctx, 12) }
                })
                addView(Zui.vbox(ctx).apply {
                    addView(Zui.text(ctx, ZType.BODY_STRONG, value = t))
                    addView(Zui.text(ctx, ZType.META, R.color.zinc_text_secondary, d))
                })
            })
        }
        extra.addView(Zui.text(ctx, ZType.META, R.color.zinc_text_secondary,
            "Zinc Cast works with DLNA / UPnP TVs. Chromecast and AirPlay aren't supported yet.").margins(top = 10))
        extra.addView(Zui.primaryButton(ctx, "Search again", R.drawable.ic_zinc_refresh) { onRescan() }.apply {
            layoutParams = Zui.lp(h = Zui.dp(ctx, 48)).apply { topMargin = Zui.dp(ctx, 16) }
        })
    }

    private fun askAddress() {
        val ctx = ctx
        val input = EditText(ctx).apply {
            Zui.style(this, ZType.BODY)
            hint = "http://192.168.1.20:1234/description.xml"
            setHintTextColor(ctx.getColor(R.color.zinc_text_tertiary))
            setTextColor(ctx.getColor(R.color.zinc_text_primary))
            inputType = EditorInfo.TYPE_CLASS_TEXT or EditorInfo.TYPE_TEXT_VARIATION_URI
            isSingleLine = true
        }
        val box = FrameLayout(ctx).apply { setPadding(Zui.dp(ctx, 24), Zui.dp(ctx, 8), Zui.dp(ctx, 24), 0); addView(input) }
        MaterialAlertDialogBuilder(ctx)
            .setTitle("Add a TV by address")
            .setMessage("For networks that block discovery. Enter the TV's device description link (LAN address only).")
            .setView(box)
            .setNegativeButton("Cancel", null)
            .setPositiveButton("Add") { _, _ -> input.text.toString().trim().takeIf { it.isNotEmpty() }?.let(onAddByAddress) }
            .show()
    }
}
