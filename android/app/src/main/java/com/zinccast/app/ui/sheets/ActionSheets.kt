package com.zinccast.app.ui.sheets

import android.content.Context
import android.view.View
import android.view.inputmethod.EditorInfo
import android.widget.EditText
import com.zinccast.app.R
import com.zinccast.app.core.Input
import com.zinccast.app.model.Channel
import com.zinccast.app.model.LocalVideo
import com.zinccast.app.model.Shortcut
import com.zinccast.app.model.SniffedVideo
import com.zinccast.app.ui.kit.Zui
import com.zinccast.app.ui.kit.Zui.margins
import com.zinccast.app.ui.kit.ZType
import com.zinccast.app.ui.kit.ZincSheet

/** Shared: a primary TV action and a secondary phone action, full width (TV vs phone, ZC-UX-024). */
private fun ZincSheet.tvPhoneActions(tvLabel: String, onTv: () -> Unit, phoneLabel: String?, onPhone: (() -> Unit)?) {
    body.addView(Zui.primaryButton(context, tvLabel, R.drawable.ic_zinc_tv) { dismiss(); onTv() }, Zui.lp(h = Zui.dp(context, 52)))
    if (phoneLabel != null && onPhone != null) {
        body.addView(Zui.secondaryButton(context, phoneLabel, R.drawable.ic_zinc_phone) { dismiss(); onPhone() },
            Zui.lp(h = Zui.dp(context, 52)).apply { topMargin = Zui.dp(context, 8) })
    }
}

private fun castLabel(tv: String?) = if (tv != null) "Cast to $tv" else "Cast to TV"

/** B3: videos detected on the page. Each row: Cast (TV) or play on this phone. */
class VideosSheet(
    context: Context, videos: List<SniffedVideo>, tv: String?,
    onCast: (SniffedVideo) -> Unit, onPhone: (SniffedVideo) -> Unit,
) : ZincSheet(context, "Videos on this page", "${videos.size} found. Casting needs a direct video link; protected (DRM) videos can't be cast.") {
    init {
        videos.forEach { v ->
            val phone = Zui.iconButton(context, R.drawable.ic_zinc_phone, "Play ${v.label} on this phone") { dismiss(); onPhone(v) }
            val cast = Zui.primaryButton(context, "Cast") { dismiss(); onCast(v) }.apply {
                contentDescription = "${castLabel(tv)}: ${v.label}"
                layoutParams = Zui.lp(-2, Zui.dp(context, 44)).apply { marginEnd = Zui.dp(context, 8) }
            }
            val trailing = Zui.hbox(context).apply { addView(phone); addView(cast) }
            body.addView(Zui.listRow(context, R.drawable.ic_zinc_play, v.label, "${v.kind} · ${Zui.displayHost(v.url)}", trailing, R.color.zinc_accent),
                Zui.lp().apply { bottomMargin = Zui.dp(context, 8) })
        }
    }
}

/** ZC-UX-002: page menu with back, forward, reload/stop, new tab, add shortcut, share, desktop site. */
class PageMenuSheet(
    context: Context, title: String, url: String?,
    canBack: Boolean, canForward: Boolean, loading: Boolean, desktop: Boolean,
    onBack: () -> Unit, onForward: () -> Unit, onReload: () -> Unit, onNewTab: () -> Unit,
    onAddShortcut: () -> Unit, onShare: () -> Unit, onDesktop: (Boolean) -> Unit,
) : ZincSheet(context, title.ifBlank { "Page" }, url?.let { Zui.displayHost(it) }) {
    init {
        val nav = Zui.hbox(context)
        fun navButton(icon: Int, label: String, enabled: Boolean, click: () -> Unit) =
            Zui.vbox(context).apply {
                gravity = android.view.Gravity.CENTER
                minimumHeight = Zui.dp(context, 64)
                background = Zui.surface(context, R.color.zinc_surface_raised, Zui.R_LG)
                addView(Zui.icon(context, icon, 20, R.color.zinc_text_primary))
                addView(Zui.text(context, ZType.MICRO, R.color.zinc_text_secondary, label).margins(top = 4))
                contentDescription = label
                Zui.pressable(this, Zui.R_LG)
                isEnabled = enabled
                setOnClickListener { dismiss(); click() }
            }
        nav.addView(navButton(R.drawable.ic_zinc_back, "Back", canBack, onBack), Zui.lp(0, -2, 1f))
        nav.addView(navButton(R.drawable.ic_zinc_chevright, "Forward", canForward, onForward), Zui.lp(0, -2, 1f).apply { marginStart = Zui.dp(context, 8) })
        nav.addView(navButton(if (loading) R.drawable.ic_zinc_x else R.drawable.ic_zinc_refresh, if (loading) "Stop" else "Reload", url != null, onReload),
            Zui.lp(0, -2, 1f).apply { marginStart = Zui.dp(context, 8) })
        body.addView(nav, Zui.lp().apply { bottomMargin = Zui.dp(context, 12) })
        fun row(icon: Int, label: String, meta: String? = null, enabled: Boolean = true, click: () -> Unit) =
            body.addView(Zui.listRow(context, icon, label, meta) { dismiss(); click() }.apply { background = null; isEnabled = enabled })
        row(R.drawable.ic_zinc_plus, "New tab") { onNewTab() }
        row(R.drawable.ic_zinc_star, "Add to shortcuts", enabled = url != null) { onAddShortcut() }
        row(R.drawable.ic_zinc_share, "Share link", enabled = url != null) { onShare() }
        row(R.drawable.ic_zinc_globe, "Desktop site", if (desktop) "On" else "Off") { onDesktop(!desktop) }
    }
}

/** V6: channel actions. */
class ChannelSheet(
    context: Context, c: Channel, tv: String?,
    onTv: () -> Unit, onPhone: () -> Unit, onFavorite: () -> Unit,
) : ZincSheet(context, c.name, c.group) {
    init {
        tvPhoneActions(if (tv != null) "Watch on $tv" else "Watch on TV", onTv, "Watch on this phone", onPhone)
        body.addView(Zui.ghostButton(context, if (c.favorite) "Remove from favourites" else "Add to favourites",
            if (c.favorite) R.drawable.ic_zinc_starfill else R.drawable.ic_zinc_star, R.color.zinc_text_primary) { dismiss(); onFavorite() },
            Zui.lp(-2, Zui.dp(context, 48)).apply { topMargin = Zui.dp(context, 8) })
    }
}

/** N6: a direct media link was entered. Go = this phone; casting always needs this explicit tap. */
class MediaLinkSheet(
    context: Context, url: String, tv: String?,
    onCast: () -> Unit, onPhone: () -> Unit, onOpenInBrowser: () -> Unit,
) : ZincSheet(context, Input.mediaTitle(url), "${Input.mediaKind(url)} · ${Zui.displayHost(url)}") {
    init {
        tvPhoneActions(castLabel(tv), onCast, "Play on this phone", onPhone)
        body.addView(Zui.ghostButton(context, "Open in Browser", R.drawable.ic_zinc_browser, R.color.zinc_text_secondary) { dismiss(); onOpenInBrowser() },
            Zui.lp(-2, Zui.dp(context, 48)).apply { topMargin = Zui.dp(context, 8) })
    }
}

/** L7 for a file on this phone. Casting local files needs a media server the engine doesn't have yet. */
class LocalVideoSheet(context: Context, v: LocalVideo, onPhone: () -> Unit) :
    ZincSheet(context, v.title, listOfNotNull(Zui.formatTime(v.durationMs).takeIf { v.durationMs > 0 }, v.mime).joinToString(" · ")) {
    init {
        body.addView(Zui.primaryButton(context, "Play on this phone", R.drawable.ic_zinc_phone) { dismiss(); onPhone() }, Zui.lp(h = Zui.dp(context, 52)))
        body.addView(Zui.hbox(context).apply {
            setPadding(0, Zui.dp(context, 14), 0, 0)
            gravity = android.view.Gravity.TOP
            addView(Zui.icon(context, R.drawable.ic_zinc_info, 16, R.color.zinc_text_secondary).apply {
                (layoutParams as android.widget.LinearLayout.LayoutParams).marginEnd = Zui.dp(context, 8)
            })
            addView(Zui.text(context, ZType.META, R.color.zinc_text_secondary,
                "Casting videos stored on this phone isn't available yet. You can cast videos from websites and your Live playlist."), Zui.lp(0, -2, 1f))
        })
    }
}

/** Add a shortcut (N8): name + address, validated inline. */
class AddShortcutSheet(context: Context, prefillTitle: String?, prefillUrl: String?, onAdd: (Shortcut) -> Unit) :
    ZincSheet(context, "Add shortcut", "Shortcuts appear on Home and New Tab.") {
    init {
        fun field(label: String, value: String?, hint: String, uri: Boolean): EditText {
            body.addView(Zui.text(context, ZType.EYEBROW, R.color.zinc_text_secondary, label).margins(top = 8, bottom = 6))
            return EditText(context).apply {
                Zui.style(this, ZType.BODY)
                setText(value ?: ""); this.hint = hint
                setHintTextColor(context.getColor(R.color.zinc_text_tertiary)); setTextColor(context.getColor(R.color.zinc_text_primary))
                background = Zui.surface(context, R.color.zinc_surface_field, Zui.R_LG, R.color.zinc_line_field)
                setPadding(Zui.dp(context, 14), 0, Zui.dp(context, 14), 0)
                isSingleLine = true
                contentDescription = label
                if (uri) inputType = EditorInfo.TYPE_CLASS_TEXT or EditorInfo.TYPE_TEXT_VARIATION_URI
                body.addView(this, Zui.lp(h = Zui.dp(context, 48)))
            }
        }
        val name = field("Name", prefillTitle, "Site name", false)
        val addr = field("Address", prefillUrl, "example.com", true)
        val err = Zui.text(context, ZType.META, R.color.zinc_status_danger, "").apply { visibility = View.GONE; accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE }
        body.addView(err.margins(top = 6))
        body.addView(Zui.primaryButton(context, "Add shortcut", R.drawable.ic_zinc_plus) {
            val raw = addr.text.toString().trim()
            val url = when {
                raw.isEmpty() -> null
                raw.startsWith("http://", true) || raw.startsWith("https://", true) -> raw
                else -> "https://$raw"
            }
            if (url == null || !Input.isValidHttpUrl(url)) { err.text = "Enter a web address, like example.com"; err.visibility = View.VISIBLE; return@primaryButton }
            val title = name.text.toString().trim().ifEmpty { Zui.displayHost(url) }
            dismiss(); onAdd(Shortcut(title, url))
        }, Zui.lp(h = Zui.dp(context, 52)).apply { topMargin = Zui.dp(context, 16) })
    }
}

/** N8: remove shortcuts. */
class EditShortcutsSheet(context: Context, items: List<Shortcut>, onRemove: (Shortcut) -> Unit, onAdd: () -> Unit) :
    ZincSheet(context, "Edit shortcuts") {
    init {
        if (items.isEmpty()) body.addView(Zui.text(context, ZType.BODY, R.color.zinc_text_secondary, "No shortcuts yet."))
        items.forEach { s ->
            lateinit var row: View
            val remove = Zui.iconButton(context, R.drawable.ic_zinc_minus, "Remove ${s.title}", R.color.zinc_status_danger) {
                onRemove(s); body.removeView(row)
            }
            row = Zui.listRow(context, null, s.title, Zui.displayHost(s.url), remove)
            body.addView(row, Zui.lp().apply { bottomMargin = Zui.dp(context, 8) })
        }
        body.addView(Zui.secondaryButton(context, "Add shortcut", R.drawable.ic_zinc_plus) { dismiss(); onAdd() },
            Zui.lp(h = Zui.dp(context, 48)).apply { topMargin = Zui.dp(context, 8) })
    }
}

/** Live playlist options. Removing asks once (destructive). */
class PlaylistMenuSheet(context: Context, source: String, count: Int, onRefresh: () -> Unit, onChange: () -> Unit, onRemove: () -> Unit) :
    ZincSheet(context, "Playlist", "$count channels · ${Zui.displayHost(source)}") {
    init {
        body.addView(Zui.listRow(context, R.drawable.ic_zinc_refresh, "Refresh playlist", "Download the channel list again") { dismiss(); onRefresh() }.apply { background = null })
        body.addView(Zui.listRow(context, R.drawable.ic_zinc_edit, "Change playlist link") { dismiss(); onChange() }.apply { background = null })
        body.addView(Zui.listRow(context, R.drawable.ic_zinc_trash, "Remove playlist", "Your favourites are removed too") {
            dismiss()
            com.google.android.material.dialog.MaterialAlertDialogBuilder(context)
                .setTitle("Remove playlist?")
                .setMessage("The $count channels and your favourites are removed from Zinc Cast. You can add the link again later.")
                .setNegativeButton("Cancel", null)
                .setPositiveButton("Remove") { _, _ -> onRemove() }
                .show()
        }.apply { background = null })
    }
}
