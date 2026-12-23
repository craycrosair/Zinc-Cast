package com.zinccast.app.ui.sheets

import android.content.Context
import android.content.DialogInterface
import android.text.TextUtils
import android.text.format.DateFormat
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.view.ViewCompat
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.zinccast.app.R
import com.zinccast.app.core.Edition
import com.zinccast.app.model.Visit
import com.zinccast.app.ui.kit.ZType
import com.zinccast.app.ui.kit.ZincSheet
import com.zinccast.app.ui.kit.Zui
import com.zinccast.app.ui.kit.Zui.margins
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Date
import java.util.Locale

/** One open browser tab as the switcher shows it. */
data class TabInfo(val id: Long, val title: String, val url: String?, val active: Boolean, val loading: Boolean)

/**
 * Tab switcher: every open tab (tap to switch, ✕ to close), New tab and Close all.
 * Closing rows in place keeps the sheet open, like a browser's tab grid.
 */
class TabsSheet(
    context: Context,
    tabs: List<TabInfo>,
    private val onSelect: (Long) -> Unit,
    private val onClose: (Long) -> Unit,
    onNewTab: () -> Unit,
    private val onCloseAll: () -> Unit,
) : ZincSheet(context, "Tabs", countLabel(tabs.size)) {

    private var remaining = tabs.size
    private val list = Zui.vbox(context)

    init {
        body.addView(Zui.primaryButton(context, "New tab", R.drawable.ic_zinc_plus) { dismiss(); onNewTab() },
            Zui.lp(h = Zui.dp(context, 48)).apply { bottomMargin = Zui.dp(context, 12) })
        tabs.forEach { list.addView(row(it), Zui.lp().apply { bottomMargin = Zui.dp(context, 8) }) }
        body.addView(list)
        if (tabs.size > 1) body.addView(Zui.ghostButton(context, "Close all tabs", R.drawable.ic_zinc_trash, R.color.zinc_text_primary) {
            dismiss(); onCloseAll()
        }, Zui.lp(ViewGroup.LayoutParams.WRAP_CONTENT, Zui.dp(context, 48)).apply { gravity = Gravity.CENTER_HORIZONTAL; topMargin = Zui.dp(context, 4) })
    }

    private fun row(t: TabInfo): View {
        val host = t.url?.let { Zui.displayHost(it) }
        val close = Zui.iconButton(ctx, R.drawable.ic_zinc_x, "Close ${t.title}") { }
        val r = Zui.hbox(ctx).apply {
            minimumHeight = Zui.dp(ctx, 64)
            setPadding(Zui.dp(ctx, 12), Zui.dp(ctx, 8), Zui.dp(ctx, 4), Zui.dp(ctx, 8))
            background = if (t.active) Zui.surface(ctx, R.color.zinc_accent_tint, Zui.R_LG, R.color.zinc_accent_hairline)
            else Zui.surface(ctx, R.color.zinc_surface_card, Zui.R_LG, R.color.zinc_line_field)
            addView(Zui.text(ctx, ZType.LABEL, if (t.active) R.color.zinc_accent_text else R.color.zinc_text_primary,
                (host ?: "+").take(1).uppercase()).apply {
                gravity = Gravity.CENTER
                background = Zui.surface(ctx, R.color.zinc_surface_tile, Zui.R_SM, R.color.zinc_line_field)
                layoutParams = Zui.lp(Zui.dp(ctx, 40), Zui.dp(ctx, 40)).apply { marginEnd = Zui.dp(ctx, 12) }
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            })
            addView(Zui.vbox(ctx).apply {
                layoutParams = Zui.lp(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                addView(Zui.text(ctx, ZType.BODY_STRONG, value = t.title, lines = 1))
                addView(Zui.text(ctx, ZType.META, R.color.zinc_text_secondary,
                    listOfNotNull(host, if (t.loading) "Loading…" else null, if (t.active) "Current tab" else null)
                        .joinToString(" · ").ifEmpty { "Start page" }, 1).apply { setPadding(0, Zui.dp(ctx, 2), 0, 0) })
            })
            addView(close)
            contentDescription = listOfNotNull(t.title, host, if (t.active) "current tab" else null).joinToString(", ")
            Zui.pressable(this, Zui.R_LG, scale = false)
            setOnClickListener { dismiss(); onSelect(t.id) }
        }
        close.setOnClickListener {
            list.removeView(r)
            remaining--
            onClose(t.id)
            if (remaining <= 0) dismiss() else setSubtitle(countLabel(remaining))
        }
        return r
    }

    private companion object {
        fun countLabel(n: Int) = if (n == 1) "1 open tab" else "$n open tabs"
    }
}

/** Long-press on a link or image in a page. */
class LinkSheet(
    context: Context,
    title: String?,
    url: String,
    imageUrl: String?,
    isMedia: Boolean,
    onOpenNewTab: (String) -> Unit,
    onOpenBackground: (String) -> Unit,
    onCopy: (String) -> Unit,
    onShare: (String) -> Unit,
    onCastMedia: (String) -> Unit,
) : ZincSheet(context, title?.takeIf { it.isNotBlank() } ?: Zui.displayHost(url), url) {
    init {
        fun row(icon: Int, label: String, click: () -> Unit) =
            body.addView(Zui.listRow(context, icon, label) { dismiss(); click() }.apply { background = null },
                LinearLayout.LayoutParams(-1, -2))
        if (isMedia) row(R.drawable.ic_zinc_cast, "Cast or play this video") { onCastMedia(url) }
        row(R.drawable.ic_zinc_plus, "Open in new tab") { onOpenNewTab(url) }
        row(R.drawable.ic_zinc_browser, "Open in background tab") { onOpenBackground(url) }
        row(R.drawable.ic_zinc_link, "Copy link") { onCopy(url) }
        row(R.drawable.ic_zinc_share, "Share link") { onShare(url) }
        if (imageUrl != null && imageUrl != url) row(R.drawable.ic_zinc_file, "Open image in new tab") { onOpenNewTab(imageUrl) }
    }
}

/**
 * Browser history: visits grouped by day ("Today", "Yesterday", "EEE d MMM"), newest first,
 * with a header "Clear history" action that leaves cookies, site data and cast history intact.
 */
class BrowserHistorySheet(
    context: Context,
    visits: List<Visit>,
    private val nowMs: Long,
    private val onOpen: (String) -> Unit,
    private val onClearHistory: () -> Unit,
) : ZincSheet(context, "History", fullHeight = true) {

    private val clearButton: TextView = Zui.ghostButton(context, "Clear history") {
        confirmClear()
    }.apply {
        contentDescription = "Clear history"
    }

    init {
        header.addView(
            clearButton,
            (header.childCount - 1).coerceAtLeast(0),
            Zui.lp(ViewGroup.LayoutParams.WRAP_CONTENT, Zui.dp(context, 48)),
        )
        render(visits)
    }

    private fun render(visits: List<Visit>) {
        body.removeAllViews()
        val hasVisits = visits.isNotEmpty()
        clearButton.isEnabled = hasVisits
        clearButton.visibility = if (hasVisits) View.VISIBLE else View.GONE

        if (!hasVisits) {
            body.addView(
                Zui.emptyState(
                    ctx,
                    R.drawable.ic_zinc_clock,
                    "No history yet",
                    "Sites you visit in the Browser appear here.",
                )
            )
            return
        }

        val timeFormat = DateFormat.getTimeFormat(ctx)
        val groups = historyGroups(visits, nowMs)
        groups.forEachIndexed { index, (label, groupVisits) ->
            body.addView(
                Zui.text(ctx, ZType.EYEBROW, R.color.zinc_text_secondary, label).apply {
                    ViewCompat.setAccessibilityHeading(this, true)
                }.margins(top = if (index == 0) 4 else 12, bottom = 8)
            )
            groupVisits.forEach { visit ->
                val displayTitle = visit.title.ifBlank { Zui.displayHost(visit.url) }
                val host = Zui.displayHost(visit.url)
                val time = timeFormat.format(Date(visit.at))
                val row = Zui.listRow(
                    ctx,
                    R.drawable.ic_zinc_globe,
                    displayTitle,
                    "$host · $time",
                ) {
                    dismiss()
                    onOpen(visit.url)
                }.apply {
                    contentDescription = "$displayTitle, $host, $time"
                    val textColumn = getChildAt(1) as? LinearLayout
                    (textColumn?.getChildAt(0) as? TextView)?.apply {
                        maxLines = 1
                        ellipsize = TextUtils.TruncateAt.END
                    }
                    (textColumn?.getChildAt(1) as? TextView)?.apply {
                        maxLines = 1
                        ellipsize = TextUtils.TruncateAt.END
                    }
                }
                body.addView(row, Zui.lp().apply { bottomMargin = Zui.dp(ctx, 8) })
            }
        }
    }

    private fun confirmClear() {
        val dialog = MaterialAlertDialogBuilder(ctx)
            .setTitle("Clear history?")
            .setMessage("This removes the sites you visited from ${Edition.NAME}. Cookies, site data and cast history are not affected — use Clear browsing data for those.")
            .setNegativeButton("Cancel", null)
            .setPositiveButton("Clear") { _, _ ->
                onClearHistory()
                render(emptyList())
            }
            .show()
        dialog.getButton(DialogInterface.BUTTON_POSITIVE)
            ?.setTextColor(ctx.getColor(R.color.zinc_status_danger))
    }

    companion object {
        /**
         * Groups [visits] under local day labels ("Today", "Yesterday", then "EEE d MMM") in
         * newest-first order. Visits with equal timestamps preserve their input order.
         */
        fun historyGroups(
            visits: List<Visit>,
            nowMs: Long,
            zone: ZoneId = ZoneId.systemDefault(),
        ): List<Pair<String, List<Visit>>> {
            if (visits.isEmpty()) return emptyList()
            val today = Instant.ofEpochMilli(nowMs).atZone(zone).toLocalDate()
            val yesterday = today.minusDays(1)
            val formatter = DateTimeFormatter.ofPattern("EEE d MMM", Locale.getDefault())
            return visits
                .sortedByDescending { it.at }
                .groupBy { Instant.ofEpochMilli(it.at).atZone(zone).toLocalDate() }
                .map { (date, dayVisits) ->
                    val label = when (date) {
                        today -> "Today"
                        yesterday -> "Yesterday"
                        else -> date.format(formatter)
                    }
                    label to dayVisits
                }
        }
    }
}
