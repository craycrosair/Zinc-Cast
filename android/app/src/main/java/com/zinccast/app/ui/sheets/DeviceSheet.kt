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
import com.zinccast.app.cast.ChromecastManager
import com.zinccast.app.ui.kit.Zui
import com.zinccast.app.ui.kit.Zui.margins
import com.zinccast.app.ui.kit.ZType
import com.zinccast.app.ui.kit.ZincSheet
import com.zinccast.core.Renderer

/**
 * Choose a TV (D1 searching, D2 connecting, D3 couldn't connect, D5 no TVs found, D6 not on
 * Wi-Fi). DLNA results stream in from engine events; Chromecasts from the Cast SDK (Batch C).
 * A device is marked "Connected" only after the engine (DLNA) or the Cast session (Chromecast)
 * confirms it. Rows never claim a readiness that hasn't been checked.
 */
class DeviceSheet(
    context: Context,
    private val onSelect: (Renderer) -> Unit,
    private val onRescan: () -> Unit,
    private val onAddByAddress: (String) -> Unit,
    /** What will be cast once a TV is chosen (title, detail), when the sheet was opened by a cast. */
    media: Pair<String, String?>? = null,
    /** Stops waiting for the TV being connected. */
    private val onCancelConnect: (() -> Unit)? = null,
    /** Plays the pending media on this phone instead (only offered when there is pending media). */
    onPhone: (() -> Unit)? = null,
    /** Secondary line of the phone row; callers pass a listening variant for audio. */
    phoneSubtitle: String = "Watch here instead of on a TV",
    /** Connects to a Chromecast by its route id (null when Chromecast isn't available on this phone). */
    private val onSelectChromecast: ((ChromecastManager.Device) -> Unit)? = null,
) : ZincSheet(context, "Cast to a TV", if (media == null) "TVs and media players on this Wi-Fi (DLNA / UPnP and Chromecast)" else null) {

    private val status = Zui.hbox(context)
    private val addressNote = Zui.text(context, ZType.META, R.color.zinc_status_danger, "").apply {
        visibility = View.GONE
        accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
    }
    private val statusText = Zui.text(context, ZType.EYEBROW, R.color.zinc_text_secondary, "")
    private val rows = Zui.vbox(context)
    private val extra = Zui.vbox(context)

    private var devices: List<Renderer> = emptyList()
    private var chromecasts: List<ChromecastManager.Device> = emptyList()
    private var castAvailable = true
    private var selectedId: String? = null
    private var scanning = false
    private var wifi = true
    private var connectingId: String? = null
    private val failures = mutableMapOf<String, String>()

    init {
        if (media != null) {
            // Destination information: what goes to the TV.
            body.addView(Zui.hbox(context).apply {
                background = Zui.surface(context, R.color.zinc_surface_card, Zui.R_LG)
                setPadding(Zui.dp(context, 12), Zui.dp(context, 10), Zui.dp(context, 14), Zui.dp(context, 10))
                addView(FrameLayout(context).apply {
                    background = Zui.surface(context, R.color.zinc_surface_control, Zui.R_SM)
                    layoutParams = Zui.lp(Zui.dp(context, 44), Zui.dp(context, 44)).apply { marginEnd = Zui.dp(context, 12) }
                    addView(Zui.icon(context, R.drawable.ic_zinc_play, 20, R.color.zinc_accent).apply {
                        layoutParams = FrameLayout.LayoutParams(Zui.dp(context, 20), Zui.dp(context, 20), Gravity.CENTER)
                    })
                })
                addView(Zui.vbox(context).apply {
                    layoutParams = Zui.lp(0, -2, 1f)
                    addView(Zui.text(context, ZType.BODY_STRONG, value = media.first, lines = 2))
                    media.second?.let { addView(Zui.text(context, ZType.META, R.color.zinc_text_secondary, it, 1).margins(top = 2)) }
                })
                contentDescription = "Ready to cast: ${media.first}"
            }, Zui.lp().apply { bottomMargin = Zui.dp(context, Zui.S4) })
        }
        status.minimumHeight = Zui.dp(context, 32)
        status.addView(statusText, Zui.lp(0, -2, 1f))
        statusText.accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
        body.addView(status)
        body.addView(rows.margins(top = 4))
        body.addView(extra)
        if (media != null && onPhone != null) {
            body.addView(Zui.listRow(context, R.drawable.ic_zinc_phone, "Play on this phone", phoneSubtitle) { dismiss(); onPhone() }
                .apply { background = null; setPadding(Zui.dp(context, 4), paddingTop, paddingRight, paddingBottom) }, Zui.lp().apply { topMargin = Zui.dp(context, 4) })
        }
        body.addView(Zui.ghostButton(context, "TV not listed? Add it by address", R.drawable.ic_zinc_plus, R.color.zinc_text_secondary) { askAddress() }
            .apply { layoutParams = Zui.lp(-2, Zui.dp(context, 48)).apply { topMargin = Zui.dp(context, 4) } })
        body.addView(addressNote.margins(top = 4))
    }

    /**
     * [selectedId] is a DLNA renderer id, or [ChromecastManager.ID_PREFIX] + route id for a
     * connected Chromecast (one active target at a time).
     */
    fun update(
        devices: List<Renderer>,
        selectedId: String?,
        scanning: Boolean,
        wifi: Boolean,
        chromecasts: List<ChromecastManager.Device> = emptyList(),
        /** False when the Cast framework can't run on this phone (no Google Play services). */
        castAvailable: Boolean = true,
    ) {
        this.devices = devices; this.selectedId = selectedId; this.scanning = scanning; this.wifi = wifi
        this.castAvailable = castAvailable && onSelectChromecast != null
        this.chromecasts = if (this.castAvailable) chromecasts else emptyList()
        render()
    }

    fun setConnecting(id: String?) { connectingId = id; if (id != null) failures.remove(id); render() }
    /** The TV typed in by its address didn't answer. Said here: a message on the page would be behind this sheet. */
    fun setAddressFailed(message: String) {
        addressNote.text = message; addressNote.visibility = View.VISIBLE
        addressNote.post { addressNote.requestRectangleOnScreen(android.graphics.Rect(0, 0, addressNote.width, addressNote.height)) }
    }

    fun setFailed(id: String, message: String) { connectingId = null; failures[id] = message; render() }

    private fun render() {
        val ctx = ctx
        rows.removeAllViews(); extra.removeAllViews()
        statusText.text = when {
            !wifi -> "Not connected to Wi-Fi"
            devices.isEmpty() && chromecasts.isEmpty() && scanning -> "Searching your network…"
            else -> "TVs on this Wi-Fi"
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
        chromecasts.forEach { rows.addView(castRow(it)) }
        if (scanning) rows.addView(lookingRow())
        if (devices.isEmpty() && chromecasts.isEmpty() && !scanning) noneFound()
        else if (!scanning) extra.addView(Zui.ghostButton(ctx, "Search again", R.drawable.ic_zinc_refresh) { onRescan() }
            .apply { layoutParams = Zui.lp(-2, Zui.dp(ctx, 48)) })
    }

    /** "Looking for more TVs…" while discovery runs (reference D1). */
    private fun lookingRow(): View = Zui.hbox(ctx).apply {
        minimumHeight = Zui.dp(ctx, 60)
        setPadding(Zui.dp(ctx, Zui.S4), Zui.dp(ctx, 8), Zui.dp(ctx, Zui.S4), Zui.dp(ctx, 8))
        addView(FrameLayout(ctx).apply {
            layoutParams = Zui.lp(Zui.dp(ctx, 40), Zui.dp(ctx, 40)).apply { marginEnd = Zui.dp(ctx, 12) }
            addView(Zui.spinner(ctx, 20).apply { layoutParams = FrameLayout.LayoutParams(Zui.dp(ctx, 20), Zui.dp(ctx, 20), Gravity.CENTER) })
        })
        addView(Zui.vbox(ctx).apply {
            layoutParams = Zui.lp(0, -2, 1f)
            addView(Zui.text(ctx, ZType.BODY_STRONG, value = if (devices.isEmpty() && chromecasts.isEmpty()) "Looking for TVs…" else "Looking for more TVs…"))
            addView(Zui.text(ctx, ZType.META, R.color.zinc_text_secondary, "Keep the TV on and on the same Wi-Fi.").margins(top = 2))
        })
        accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
    }

    private fun row(r: Renderer): View {
        val meta = listOf(r.manufacturer.trim().trimEnd('.'), r.model).filter { it.isNotBlank() }.joinToString(" · ").ifEmpty { r.address }
        return deviceRow(r.id, r.name, meta, R.drawable.ic_zinc_tv) { onSelect(r) }
    }

    private fun castRow(d: ChromecastManager.Device): View {
        val meta = listOfNotNull("Chromecast", d.description?.trim()?.takeIf { it.isNotEmpty() && !it.equals(d.name, true) })
            .joinToString(" · ")
        return deviceRow(ChromecastManager.ID_PREFIX + d.routeId, d.name, meta, R.drawable.ic_zinc_cast) { onSelectChromecast?.invoke(d) }
    }

    private fun deviceRow(id: String, name: String, baseMeta: String, icon: Int, select: () -> Unit): View {
        val ctx = ctx
        val selected = id == selectedId
        val connecting = id == connectingId
        val failure = failures[id]
        val trailing: View = when {
            connecting -> Zui.hbox(ctx).apply {
                addView(Zui.spinner(ctx, 18).apply { (layoutParams as LinearLayout.LayoutParams).marginEnd = Zui.dp(ctx, 4) })
                if (onCancelConnect != null) addView(Zui.ghostButton(ctx, "Cancel", null, R.color.zinc_text_primary) {
                    connectingId = null; onCancelConnect.invoke(); render()
                }.apply { minHeight = Zui.dp(ctx, 48); contentDescription = "Cancel connecting to $name" })
                else addView(View(ctx), Zui.lp(Zui.dp(ctx, 12), 1))
            }
            selected -> Zui.hbox(ctx).apply {
                setPadding(0, 0, Zui.dp(ctx, 12), 0)
                addView(Zui.icon(ctx, R.drawable.ic_zinc_check, 16, R.color.zinc_accent))
                addView(Zui.text(ctx, ZType.LABEL, R.color.zinc_accent_text, "Connected").apply { setPadding(Zui.dp(ctx, 4), 0, 0, 0) })
            }
            else -> Zui.text(ctx, ZType.LABEL, if (failure != null) R.color.zinc_accent_text else R.color.zinc_text_secondary, if (failure != null) "Try again" else "Connect").apply {
                setPadding(Zui.dp(ctx, 12), 0, Zui.dp(ctx, 12), 0)
            }
        }
        val meta = failure ?: if (connecting) "Connecting…" else baseMeta
        return Zui.listRow(ctx, icon, name, meta, trailing,
            if (selected) R.color.zinc_accent else if (failure != null) R.color.zinc_status_danger else R.color.zinc_text_icon) {
            if (!connecting && !selected) select()
        }.apply {
            minimumHeight = Zui.dp(ctx, 68)
            layoutParams = Zui.lp().apply { bottomMargin = Zui.dp(ctx, 8) }
            contentDescription = "$name. ${when { selected -> "Connected"; connecting -> "Connecting"; failure != null -> failure; else -> "Connect" }}"
            if (failure != null) (getChildAt(1) as? LinearLayout)?.getChildAt(1)?.let { (it as android.widget.TextView).setTextColor(ctx.getColor(R.color.zinc_status_danger)) }
        }
    }

    /** D5: five checks and the honest DLNA-only note. */
    private fun noneFound() {
        val ctx = ctx
        extra.addView(Zui.text(ctx, ZType.TITLE_S, value = "No TVs found").margins(top = 4, bottom = 10))
        listOf(
            "Same Wi-Fi" to "Phone and TV on the same network, not a guest network",
            "TV ready" to "TV is on, with media sharing (DLNA) turned on, or the Chromecast is set up",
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
            if (castAvailable) "Zinc Cast works with DLNA / UPnP TVs and Chromecast. AirPlay isn't supported."
            else "Zinc Cast works with DLNA / UPnP TVs here. Chromecast needs Google Play services on this phone. AirPlay isn't supported.").margins(top = 10))
        extra.addView(Zui.primaryButton(ctx, "Search again", R.drawable.ic_zinc_refresh) { onRescan() }.apply {
            layoutParams = Zui.lp(h = Zui.dp(ctx, 48)).apply { topMargin = Zui.dp(ctx, 16) }
        })
    }

    private fun askAddress() {
        val ctx = ctx
        val input = EditText(ctx).apply {
            Zui.style(this, ZType.BODY)
            hint = "192.168.1.20"
            setHintTextColor(ctx.getColor(R.color.zinc_text_tertiary))
            setTextColor(ctx.getColor(R.color.zinc_text_primary))
            inputType = EditorInfo.TYPE_CLASS_TEXT or EditorInfo.TYPE_TEXT_VARIATION_URI
            isSingleLine = true
        }
        val box = FrameLayout(ctx).apply { setPadding(Zui.dp(ctx, 24), Zui.dp(ctx, 8), Zui.dp(ctx, 24), 0); addView(input) }
        MaterialAlertDialogBuilder(ctx)
            .setTitle("Add a TV by address")
            .setMessage("For networks that block discovery. The TV shows its address in its network settings. The link of its device description works too.")
            .setView(box)
            .setNegativeButton("Cancel", null)
            .setPositiveButton("Add") { _, _ -> input.text.toString().trim().takeIf { it.isNotEmpty() }?.let { addressNote.visibility = View.GONE; onAddByAddress(it) } }
            .show()
    }
}
