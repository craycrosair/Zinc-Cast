package com.zinccast.app.ui.sheets

import android.content.Context
import android.text.Editable
import android.text.InputFilter
import android.text.TextWatcher
import android.view.View
import android.view.inputmethod.EditorInfo
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.TextView
import android.view.ViewGroup.LayoutParams as ViewGroupLp
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.zinccast.app.R
import com.zinccast.app.core.CastReadiness
import com.zinccast.app.core.DetectedSource
import com.zinccast.app.core.Detection
import com.zinccast.app.core.Input
import com.zinccast.app.core.PageSubtitle
import com.zinccast.app.core.PlaylistKind
import com.zinccast.app.core.Readiness
import com.zinccast.app.core.SourceRole
import com.zinccast.app.core.TvGuides
import com.zinccast.app.core.UnavailableFavourite
import com.zinccast.app.core.UnavailableReason
import com.zinccast.app.core.UrlRedaction
import com.zinccast.app.player.SubtitleImport
import com.zinccast.app.model.LocalVideo
import com.zinccast.app.model.Shortcut
import com.zinccast.app.ui.kit.ZincSheet
import com.zinccast.app.ui.kit.ZType
import com.zinccast.app.ui.kit.Zui
import com.zinccast.app.ui.kit.Zui.margins

/**
 * Where the video will play, stated before the person taps (destination clarity): the chosen
 * TV, or that they'll pick one next. Never claims a connection the engine hasn't confirmed.
 */
private fun ZincSheet.destination(tv: String?) {
    // §9.3: only a chosen TV is stated; without one, "Cast to TV" already says a picker comes next.
    if (tv == null) return
    body.addView(Zui.hbox(context).apply {
        minimumHeight = Zui.dp(context, 32)
        addView(Zui.icon(context, R.drawable.ic_zinc_tv, 16, R.color.zinc_accent).apply {
            (layoutParams as android.widget.LinearLayout.LayoutParams).marginEnd = Zui.dp(context, 8)
        })
        addView(Zui.text(context, ZType.META, R.color.zinc_text_secondary, "TV: $tv", 2), Zui.lp(0, -2, 1f))
    }, Zui.lp().apply { bottomMargin = Zui.dp(context, 12) })
}

/** Shared: a primary TV action and a secondary phone action, full width (TV vs phone, ZC-UX-024). */
private fun ZincSheet.tvPhoneActions(tvLabel: String, onTv: () -> Unit, phoneLabel: String?, onPhone: (() -> Unit)?, tv: String? = null) {
    destination(tv)
    body.addView(Zui.primaryButton(context, tvLabel, R.drawable.ic_zinc_tv) { dismiss(); onTv() }, Zui.lp(h = Zui.dp(context, 52)))
    if (phoneLabel != null && onPhone != null) {
        body.addView(Zui.secondaryButton(context, phoneLabel, R.drawable.ic_zinc_phone) { dismiss(); onPhone() },
            Zui.lp(h = Zui.dp(context, 52)).apply { topMargin = Zui.dp(context, 8) })
    }
}

/** Short enough never to truncate; the full TV name is on the destination line. */
private fun castLabel(tv: String?) = if (tv != null && tv.length <= 14) "Cast to $tv" else "Cast to TV"

/**
 * B3: the video on this page. The page's selected player comes first with its own Cast and
 * phone actions; other legitimate sources (other players, the page's own media links) follow.
 * Each source shows what the Rust core found when it tried to load it the way the TV would
 * ([bind] updates rows as checks finish). Ads and hidden players are never listed.
 */
class PageVideoSheet(
    context: Context, private val detection: Detection, private val tv: String?, private val chromecast: Boolean,
    private val onCast: (DetectedSource) -> Unit, private val onPhone: (DetectedSource) -> Unit,
    /** A subtitle file of the page was tapped; null = none. Answered with [showSubtitle]. */
    private val onSubtitle: (PageSubtitle?) -> Unit = {},
    /** Asked to choose language and quality of the page's video ([showChoices]). */
    private val onChoices: () -> Unit = {},
) : ZincSheet(context, "Cast video", subtitleFor(detection)) {

    private class Row(val source: DetectedSource, val provider: String, val inPage: Boolean, val status: TextView, val cast: View, val phone: View)
    private val rows = mutableListOf<Row>()
    private val subtitles by lazy { Zui.vbox(context) }
    private val choices by lazy {
        Zui.ghostButton(context, "", R.drawable.ic_zinc_list) { onChoices() }.apply { visibility = View.GONE }
    }

    /** Offers the languages and qualities of the page's video on the TV; [summary] is the choice now. */
    fun showChoices(summary: String) {
        choices.text = "Language and quality · $summary"
        choices.visibility = View.VISIBLE
    }

    init {
        val player = detection.player
        destination(tv)
        body.addView(Zui.text(context, ZType.EYEBROW, R.color.zinc_text_secondary, "Selected player").margins(bottom = 8))
        if (player == null) {
            body.addView(Zui.text(context, ZType.BODY, R.color.zinc_text_secondary,
                "No video player is showing on this page yet."))
        } else if (player.source == null) {
            body.addView(Zui.listRow(context, R.drawable.ic_zinc_play, "${player.provider} player",
                "Start the video in the page, then tap Cast again so Zinc Cast can find its stream.", null, R.color.zinc_accent))
        } else {
            addSource(player.source, player.provider, primary = true)
            body.addView(choices, Zui.lp(-2, Zui.dp(context, 48)))
            if (detection.subtitles.isNotEmpty()) {
                body.addView(Zui.text(context, ZType.EYEBROW, R.color.zinc_text_secondary, "Subtitles from this page").margins(top = 12, bottom = 8))
                body.addView(subtitles)
                showSubtitle(null, null)
                body.addView(Zui.text(context, ZType.META, R.color.zinc_text_tertiary,
                    "They show on this phone and on a Chromecast. Of other TVs, some show them and some can't.").margins(top = 4))
            }
        }
        if (detection.others.isNotEmpty()) {
            body.addView(Zui.text(context, ZType.EYEBROW, R.color.zinc_text_secondary, "Other sources on this page").margins(top = 20, bottom = 8))
            detection.others.forEach { addSource(it, it.provider, primary = false) }
        }
        if (detection.ignored > 0) {
            val n = detection.ignored
            body.addView(Zui.text(context, ZType.META, R.color.zinc_text_tertiary,
                "$n ad${if (n == 1) "" else "s"} or hidden player${if (n == 1) " was" else "s were"} left out.").margins(top = 16))
        }
        if (detection.blocked > 0) {
            val n = detection.blocked
            body.addView(Zui.text(context, ZType.META, R.color.zinc_text_tertiary,
                "$n player${if (n == 1) "" else "s"} can't be cast: the service doesn't allow it or the video is protected (DRM).").margins(top = 16))
        }
    }

    private fun addSource(s: DetectedSource, provider: String, primary: Boolean) {
        val title = when (s.role) {
            SourceRole.PLAYER -> if (primary) provider else "Other player · $provider"
            SourceRole.LINK -> "Download link · $provider"
        }
        val status = Zui.text(context, ZType.META, R.color.zinc_text_secondary, CastReadiness.status(Readiness.Checking, provider))
        val card = Zui.vbox(context).apply {
            background = Zui.surface(context, R.color.zinc_surface_card, Zui.R_LG)
            setPadding(Zui.dp(context, Zui.S4), Zui.dp(context, 12), Zui.dp(context, Zui.S4), Zui.dp(context, 12))
            addView(Zui.text(context, ZType.BODY_STRONG, value = title))
            addView(Zui.text(context, ZType.META, R.color.zinc_text_secondary,
                "${CastReadiness.kindLabel(s.kind)} · ${UrlRedaction.playlistLabel(s.url)}").margins(top = 2))
            addView(status.margins(top = 6))
        }
        val cast = (if (primary) Zui.primaryButton(context, castLabel(tv), R.drawable.ic_zinc_tv) { dismiss(); onCast(s) }
            else Zui.secondaryButton(context, "Cast", R.drawable.ic_zinc_tv) { dismiss(); onCast(s) }).apply {
            contentDescription = "${castLabel(tv)}: $title"
        }
        val phone = Zui.iconButton(context, R.drawable.ic_zinc_phone, "Play $title on this phone") { dismiss(); onPhone(s) }
        val actions = Zui.hbox(context).apply {
            addView(cast, Zui.lp(0, Zui.dp(context, 48), 1f))
            addView(phone, Zui.lp(Zui.dp(context, 48), Zui.dp(context, 48)).apply { marginStart = Zui.dp(context, 8) })
        }
        card.addView(actions, Zui.lp().apply { topMargin = Zui.dp(context, 12) })
        body.addView(card, Zui.lp().apply { bottomMargin = Zui.dp(context, 8) })
        rows += Row(s, provider, primary, status, cast, phone)
        apply(rows.last(), Readiness.Checking)
    }

    private fun apply(row: Row, r: Readiness) {
        row.status.text = CastReadiness.status(r, row.provider, row.inPage, chromecast)
        row.status.setTextColor(context.getColor(when {
            CastReadiness.canCast(r) -> R.color.zinc_status_success
            r is Readiness.Checking -> R.color.zinc_text_secondary
            else -> R.color.zinc_status_warning
        }))
        val castOk = CastReadiness.canCast(r, chromecast)
        val phoneOk = CastReadiness.canPlayOnPhone(r)
        row.cast.isEnabled = castOk; row.cast.alpha = if (castOk) 1f else 0.4f
        row.phone.isEnabled = phoneOk; row.phone.alpha = if (phoneOk) 1f else 0.4f
    }

    /** Marks the subtitle file in use ([label], null = none) and says why the last tap failed. */
    fun showSubtitle(label: String?, problem: String?) {
        subtitles.removeAllViews()
        val current = detection.subtitles.firstOrNull { SubtitleImport.safeLabel(it.label) == label?.let(SubtitleImport::safeLabel) }
        subtitleRow("Off", current == null) { showSubtitle(null, null); onSubtitle(null) }
        for (s in detection.subtitles) subtitleRow(s.label, s == current) {
            showSubtitle(s.label, null)
            onSubtitle(s)
        }
        if (problem != null) {
            subtitles.addView(Zui.text(context, ZType.META, R.color.zinc_status_warning, problem).margins(top = 4))
        }
    }

    private fun subtitleRow(name: String, on: Boolean, choose: () -> Unit) {
        val row = Zui.listRow(context, if (on) R.drawable.ic_zinc_check else null, name, iconTint = R.color.zinc_accent) { choose() }
        row.contentDescription = if (on) "Subtitles: $name, selected" else "Subtitles: $name"
        subtitles.addView(row, Zui.lp().apply { bottomMargin = Zui.dp(context, 6) })
    }

    /** Updates the source with this URL once its check finished. */
    fun bind(url: String, r: Readiness) { rows.filter { it.source.url == url }.forEach { apply(it, r) } }

    val sources: List<DetectedSource> get() = rows.map { it.source }

    private companion object {
        fun subtitleFor(d: Detection): String? = listOfNotNull(
            d.pageTitle,
            listOfNotNull(d.player?.let { "Player: ${it.provider}" }, d.selectedServer?.let { "Server: $it" })
                .joinToString(" · ").ifEmpty { null },
        ).joinToString("\n").ifEmpty { null }
    }
}

/** ZC-UX-002: browser page menu with quick tiles and grouped actions. */
class PageMenuSheet(
    context: Context,
    title: String,
    url: String?,
    canForward: Boolean,
    loading: Boolean,
    desktop: Boolean,
    onForward: () -> Unit,
    onReload: () -> Unit,
    onAddShortcut: () -> Unit,
    onShare: () -> Unit,
    onNewTab: () -> Unit,
    onHistory: () -> Unit,
    onDesktop: (Boolean) -> Unit,
    onClearBrowsingData: () -> Unit,
    onSettings: () -> Unit,
    officialAppProvider: String? = null,
    onOfficialApp: () -> Unit = {},
    /** Whether ads are blocked on this site; null when blocking is off or there is no page. */
    adsBlocked: Boolean? = null,
    onAdsBlocked: (Boolean) -> Unit = {},
) : ZincSheet(context, title.ifBlank { "Page" }, url?.let { Zui.displayHost(it) }) {
    init {
        val nav = Zui.hbox(context)
        fun navButton(icon: Int, label: String, desc: String, enabled: Boolean, click: () -> Unit) =
            Zui.vbox(context).apply {
                gravity = android.view.Gravity.CENTER
                minimumHeight = Zui.dp(context, 72)
                setPadding(Zui.dp(context, 4), Zui.dp(context, 8), Zui.dp(context, 4), Zui.dp(context, 8))
                background = Zui.surface(context, R.color.zinc_surface_card, Zui.R_LG, R.color.zinc_line_field)
                addView(Zui.icon(context, icon, 20, R.color.zinc_text_primary).apply {
                    (layoutParams as android.widget.LinearLayout.LayoutParams).gravity = android.view.Gravity.CENTER_HORIZONTAL
                })
                addView(Zui.text(context, ZType.META, R.color.zinc_text_secondary, label, lines = 1).apply {
                    gravity = android.view.Gravity.CENTER
                    layoutParams = Zui.lp(ViewGroupLp.WRAP_CONTENT, ViewGroupLp.WRAP_CONTENT).apply {
                        gravity = android.view.Gravity.CENTER_HORIZONTAL
                        topMargin = Zui.dp(context, 6)
                    }
                })
                contentDescription = desc
                Zui.pressable(this, Zui.R_LG)
                isEnabled = enabled
                isClickable = enabled
                if (enabled) {
                    setOnClickListener { dismiss(); click() }
                } else {
                    alpha = 0.45f
                }
            }
        nav.addView(navButton(R.drawable.ic_zinc_chevright, "Forward", "Forward", canForward, onForward), Zui.lp(0, -2, 1f))
        nav.addView(
            navButton(R.drawable.ic_zinc_star, "Shortcut", "Add to shortcuts", url != null, onAddShortcut),
            Zui.lp(0, -2, 1f).apply { marginStart = Zui.dp(context, 8) },
        )
        nav.addView(
            navButton(R.drawable.ic_zinc_share, "Share", "Share link", url != null, onShare),
            Zui.lp(0, -2, 1f).apply { marginStart = Zui.dp(context, 8) },
        )
        nav.addView(
            navButton(
                if (loading) R.drawable.ic_zinc_x else R.drawable.ic_zinc_refresh,
                if (loading) "Stop" else "Reload",
                if (loading) "Stop loading" else "Reload page",
                url != null,
                onReload,
            ),
            Zui.lp(0, -2, 1f).apply { marginStart = Zui.dp(context, 8) },
        )
        body.addView(nav, Zui.lp().apply { bottomMargin = Zui.dp(context, 12) })

        fun row(icon: Int, label: String, meta: String? = null, enabled: Boolean = true, click: () -> Unit) =
            body.addView(
                Zui.listRow(
                    context,
                    icon,
                    label,
                    meta,
                    onClick = if (enabled) { { dismiss(); click() } } else null,
                ).apply {
                    background = null
                    isEnabled = enabled
                    isClickable = enabled
                    if (!enabled) alpha = 0.45f
                },
            )

        fun divider() = body.addView(
            View(context).apply { setBackgroundColor(context.getColor(R.color.zinc_line_field)) },
            Zui.lp(h = Zui.dp(context, 1).coerceAtLeast(1)).apply {
                topMargin = Zui.dp(context, 8)
                bottomMargin = Zui.dp(context, 8)
            },
        )

        row(R.drawable.ic_zinc_plus, "New tab") { onNewTab() }
        row(R.drawable.ic_zinc_clock, "History") { onHistory() }
        divider()
        row(R.drawable.ic_zinc_globe, "Desktop site", if (desktop) "On" else "Off") { onDesktop(!desktop) }
        if (adsBlocked != null) row(R.drawable.ic_zinc_block, "Block ads on this site", if (adsBlocked) "On" else "Off") { onAdsBlocked(!adsBlocked) }
        if (officialAppProvider != null) {
            row(R.drawable.ic_zinc_phone, "Open in $officialAppProvider app") { onOfficialApp() }
        }
        divider()
        row(R.drawable.ic_zinc_trash, "Clear browsing data") { confirmClearBrowsingData(context, onClearBrowsingData) }
        row(R.drawable.ic_zinc_gear, "Settings") { onSettings() }
    }
}

/** Confirmation dialog shared by Settings and the browser page menu. */
fun confirmClearBrowsingData(context: Context, onConfirm: () -> Unit) {
    MaterialAlertDialogBuilder(context)
        .setTitle("Clear browsing data?")
        .setMessage("This removes your history, cookies, site data, cache, the list of what you cast and where you stopped in each video. Your shortcuts and playlist stay.")
        .setNegativeButton("Cancel", null)
        .setPositiveButton("Clear") { _, _ -> onConfirm() }
        .show()
}

/** Asks before a folder takes the place of videos that were queued by hand. */
fun confirmReplaceQueue(context: Context, queued: Int, coming: Int, onConfirm: () -> Unit) {
    MaterialAlertDialogBuilder(context)
        .setTitle("Replace your Videos queue?")
        .setMessage("The $coming videos from this folder take the place of the ${if (queued == 1) "video" else "$queued videos"} in it.")
        .setNegativeButton("Cancel", null)
        .setPositiveButton("Replace") { _, _ -> onConfirm() }
        .show()
}

/**
 * Live › playlist channel: watch on the TV (existing cast flow) or on this phone. The stream
 * URL from the playlist is passed unchanged. A channel that needs request headers says so
 * before the user tries it, so a failure is not a surprise.
 */
class LiveChannelSheet(
    context: Context, plan: com.zinccast.app.core.ChannelHandoff.Plan, group: String?, tv: String?,
    onTv: () -> Unit, onPhone: () -> Unit,
    /** What is on now and next, from the TV guide. */
    programmes: List<String> = emptyList(),
) : ZincSheet(context, plan.title, listOfNotNull(group, plan.kind, UrlRedaction.playlistLabel(plan.url)).joinToString(" · ")) {
    init {
        programmes.forEach { body.addView(Zui.text(context, ZType.BODY, value = it, lines = 2).margins(bottom = 4)) }
        if (programmes.isNotEmpty()) body.addView(View(context), Zui.lp(h = Zui.dp(context, 8)))
        tvPhoneActions(castLabel(tv), onTv, "Play on this phone", onPhone, tv)
        val note = plan.warning ?: "Channels come from your playlist. Some streams may be offline or blocked in your region."
        body.addView(Zui.text(context, ZType.META, if (plan.warning != null) R.color.zinc_status_warning else R.color.zinc_text_secondary, note)
            .apply { setPadding(0, Zui.dp(context, 14), 0, 0) })
    }
}

/** Asks for a link to a TV guide (XMLTV); an empty one goes back to the playlist's own. */
private fun guideDialog(context: Context, link: String?, onLink: (String?) -> Unit) {
    val input = EditText(context).apply {
        Zui.style(this, ZType.BODY)
        setText(link.orEmpty())
        hint = "https://…"
        contentDescription = "Link to a TV guide"
        inputType = android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_VARIATION_URI
        filters = arrayOf(InputFilter.LengthFilter(2048))
        isSingleLine = true
        setTextColor(context.getColor(R.color.zinc_text_primary))
        setHintTextColor(context.getColor(R.color.zinc_text_secondary))
    }
    val dialog = MaterialAlertDialogBuilder(context)
        .setTitle("TV guide")
        .setMessage("A link to an XMLTV guide (.xml or .xml.gz) for these channels. Leave it empty to use the one the playlist names, if any.")
        .setView(FrameLayout(context).apply {
            val p = Zui.dp(context, Zui.S5)
            setPadding(p, Zui.dp(context, 8), p, 0)
            addView(input)
        })
        .setNegativeButton("Cancel", null)
        .setPositiveButton("Save", null)
        .show()
    dialog.getButton(android.content.DialogInterface.BUTTON_POSITIVE).setOnClickListener {
        val text = input.text.toString().trim()
        if (text.isNotEmpty() && !TvGuides.isLink(text)) { input.error = "The link must start with https://"; return@setOnClickListener }
        dialog.dismiss()
        onLink(text.ifEmpty { null })
    }
}

/** N6: a direct media link was entered. Go = this phone; casting always needs this explicit tap. */
class MediaLinkSheet(
    context: Context, url: String, tv: String?,
    onCast: () -> Unit, onPhone: () -> Unit, onOpenInBrowser: () -> Unit,
) : ZincSheet(context, Input.mediaTitle(url), "${Input.mediaKind(url)} · ${UrlRedaction.playlistLabel(url)}") {
    init {
        tvPhoneActions(castLabel(tv), onCast, "Play on this phone", onPhone, tv)
        body.addView(Zui.ghostButton(context, "Open in Browser", R.drawable.ic_zinc_browser, R.color.zinc_text_secondary) { dismiss(); onOpenInBrowser() },
            Zui.lp(-2, Zui.dp(context, 48)).apply { topMargin = Zui.dp(context, 8) })
    }
}

/** L7 for a file on this phone: cast it (served to the TV from this phone) or play it here. */
class LocalVideoSheet(
    context: Context,
    v: LocalVideo,
    tv: String?,
    onCast: () -> Unit,
    onPhone: () -> Unit,
    onAddToQueue: (() -> Unit)? = null,
    onPlayNext: (() -> Unit)? = null,
    /** Videos in the folder from this one on; more than one can be played one after the other. */
    fromHere: Int = 1,
    onPlayFolder: (onTv: Boolean) -> Unit = {},
) : ZincSheet(context, Zui.readableName(v.title), listOfNotNull(Zui.formatTime(v.durationMs).takeIf { v.durationMs > 0 }, Zui.formatLabel(v.mime)).joinToString(" · ")) {
    init {
        tvPhoneActions(castLabel(tv), onCast, "Play on this phone", onPhone, tv)
        if (fromHere > 1) {
            body.addView(Zui.text(context, ZType.EYEBROW, R.color.zinc_text_secondary, "Play the folder from here · $fromHere videos").margins(top = 20, bottom = 4))
            body.addView(Zui.hbox(context).apply {
                addView(Zui.ghostButton(context, "On the TV", R.drawable.ic_zinc_tv) { dismiss(); onPlayFolder(true) }
                    .apply { contentDescription = "Play $fromHere videos from here on the TV" }, Zui.lp(-2, Zui.dp(context, 48)))
                addView(Zui.ghostButton(context, "On this phone", R.drawable.ic_zinc_phone) { dismiss(); onPlayFolder(false) }
                    .apply { contentDescription = "Play $fromHere videos from here on this phone" }, Zui.lp(-2, Zui.dp(context, 48)))
            }, Zui.lp())
        }
        onAddToQueue?.let { cb ->
            body.addView(
                Zui.ghostButton(context, "Add to Videos queue", R.drawable.ic_zinc_list) { dismiss(); cb() },
                Zui.lp(-2, Zui.dp(context, 48)).apply { topMargin = Zui.dp(context, 8) },
            )
        }
        onPlayNext?.let { cb ->
            body.addView(
                Zui.ghostButton(context, "Play next", R.drawable.ic_zinc_play) { dismiss(); cb() },
                Zui.lp(-2, Zui.dp(context, 48)).apply { topMargin = Zui.dp(context, 8) },
            )
        }
    }
}

/** Phone or TV choice for a local song, with optional queue actions. */
class MusicTrackSheet(
    context: Context,
    title: String,
    subtitle: String?,
    tv: String?,
    onCast: () -> Unit,
    onPhone: () -> Unit,
    onPlayNext: (() -> Unit)? = null,
    onAddToQueue: (() -> Unit)? = null,
) : ZincSheet(context, title, subtitle) {
    init {
        tvPhoneActions(castLabel(tv), onCast, "Play on this phone", onPhone, tv)
        onPlayNext?.let { cb ->
            body.addView(
                Zui.ghostButton(context, "Play next", R.drawable.ic_zinc_play) { dismiss(); cb() },
                Zui.lp(-2, Zui.dp(context, 48)).apply { topMargin = Zui.dp(context, 8) },
            )
        }
        onAddToQueue?.let { cb ->
            body.addView(
                Zui.ghostButton(context, "Add to Music queue", R.drawable.ic_zinc_list) { dismiss(); cb() },
                Zui.lp(-2, Zui.dp(context, 48)).apply { topMargin = Zui.dp(context, 8) },
            )
        }
    }
}

/** Phone or TV choice for a single picked photo (slideshows run on the TV: Photos → Cast). */
class PhotoSheet(
    context: Context,
    title: String,
    subtitle: String?,
    tv: String?,
    onCast: () -> Unit,
    onView: () -> Unit,
) : ZincSheet(context, title, subtitle) {
    init {
        tvPhoneActions(castLabel(tv), onCast, "View on this phone", onView, tv)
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
                background = Zui.surface(context, R.color.zinc_surface_field, 12f, R.color.zinc_line_control)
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
            val title = name.text.toString().trim().ifEmpty { UrlRedaction.playlistLabel(url) }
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
            row = Zui.listRow(context, null, UrlRedaction.safeTitle(s.title), UrlRedaction.playlistLabel(s.url), remove)
            body.addView(row, Zui.lp().apply { bottomMargin = Zui.dp(context, 8) })
        }
        body.addView(Zui.secondaryButton(context, "Add shortcut", R.drawable.ic_zinc_plus) { dismiss(); onAdd() },
            Zui.lp(h = Zui.dp(context, 48)).apply { topMargin = Zui.dp(context, 8) })
    }
}

/**
 * Live playlist options: rename, refresh/import again, copy link, and remove playlist.
 */
class PlaylistActionsSheet(
    context: Context,
    title: String,
    meta: String,
    kind: PlaylistKind,
    url: String?,
    onRename: (String) -> Unit,
    onRefresh: () -> Unit,
    onImportAgain: () -> Unit,
    onCopy: (String) -> Unit,
    onRemove: () -> Unit,
    /** The TV guide's state in words, the person's own link to one, and what to do with a new one. */
    guide: String? = null,
    guideLink: String? = null,
    onGuideLink: (String?) -> Unit = {},
) : ZincSheet(context, title, meta) {
    init {
        body.addView(Zui.listRow(context, R.drawable.ic_zinc_edit, "Rename") {
            dismiss()
            val input = EditText(context).apply {
                Zui.style(this, ZType.BODY)
                setText(title)
                setSelection(title.length)
                filters = arrayOf(InputFilter.LengthFilter(60))
                isSingleLine = true
                setTextColor(context.getColor(R.color.zinc_text_primary))
            }
            val container = FrameLayout(context).apply {
                val p = Zui.dp(context, Zui.S5)
                setPadding(p, Zui.dp(context, 8), p, 0)
                addView(input)
            }
            val dialog = MaterialAlertDialogBuilder(context)
                .setTitle("Rename playlist")
                .setView(container)
                .setNegativeButton("Cancel", null)
                .setPositiveButton("Save") { _, _ ->
                    val trimmed = input.text.toString().trim()
                    if (trimmed.isNotEmpty()) {
                        onRename(trimmed)
                    }
                }
                .create()
            dialog.show()
            val saveBtn = dialog.getButton(android.content.DialogInterface.BUTTON_POSITIVE)
            saveBtn.isEnabled = input.text.toString().trim().isNotEmpty()
            input.addTextChangedListener(object : TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) = Unit
                override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {
                    saveBtn.isEnabled = s?.toString()?.trim()?.isNotEmpty() == true
                }
                override fun afterTextChanged(s: Editable?) = Unit
            })
        }.apply { background = null })

        if (kind == PlaylistKind.URL) {
            body.addView(Zui.listRow(context, R.drawable.ic_zinc_refresh, "Refresh now") {
                dismiss()
                onRefresh()
            }.apply { background = null })
            if (url != null) {
                body.addView(Zui.listRow(context, R.drawable.ic_zinc_link, "Copy playlist link") {
                    dismiss()
                    onCopy(url)
                }.apply { background = null })
            }
        } else {
            body.addView(Zui.listRow(context, R.drawable.ic_zinc_download, "Import again") {
                dismiss()
                onImportAgain()
            }.apply { background = null })
        }

        if (guide != null) body.addView(Zui.listRow(context, R.drawable.ic_zinc_clock, "TV guide", guide) {
            dismiss()
            guideDialog(context, guideLink, onGuideLink)
        }.apply { background = null })

        body.addView(Zui.listRow(
            context,
            R.drawable.ic_zinc_trash,
            "Remove playlist",
            iconTint = R.color.zinc_status_danger,
        ) {
            dismiss()
            MaterialAlertDialogBuilder(context)
                .setTitle("Remove ‘$title’?")
                .setMessage("Its channels and favourites are deleted from this phone. The playlist itself isn't affected.")
                .setNegativeButton("Cancel", null)
                .setPositiveButton("Remove") { _, _ -> onRemove() }
                .show()
        }.apply { background = null })
    }
}

/**
 * Details and actions for an unavailable legacy favourite channel.
 */
class UnavailableFavouriteSheet(
    context: Context,
    entry: UnavailableFavourite,
    onOpen: () -> Unit,
    onCopy: () -> Unit,
    onRemove: () -> Unit,
) : ZincSheet(
    context,
    entry.name,
    when (entry.reason) {
        UnavailableReason.UNSUPPORTED_SCHEME -> "rtmp/rtsp/udp/rtp link · Zinc Cast can't play this link"
        UnavailableReason.URL_TOO_LONG -> "link too long · Zinc Cast can't play this link"
        UnavailableReason.MALFORMED -> "link isn't valid · Zinc Cast can't play this link"
    },
) {
    init {
        val explanation = when (entry.reason) {
            UnavailableReason.UNSUPPORTED_SCHEME -> "Zinc Cast plays http and https links only."
            UnavailableReason.URL_TOO_LONG -> "This link is longer than Zinc Cast accepts."
            UnavailableReason.MALFORMED -> "This link isn't a valid web address."
        }
        body.addView(Zui.text(context, ZType.BODY, R.color.zinc_text_secondary, explanation).apply {
            setPadding(0, 0, 0, Zui.dp(context, 16))
        })
        body.addView(Zui.listRow(context, R.drawable.ic_zinc_phone, "Open in another app") {
            dismiss()
            onOpen()
        }.apply { background = null })
        body.addView(Zui.listRow(context, R.drawable.ic_zinc_link, "Copy link") {
            dismiss()
            onCopy()
        }.apply { background = null })
        body.addView(Zui.listRow(
            context,
            R.drawable.ic_zinc_trash,
            "Remove from favourites",
            iconTint = R.color.zinc_status_danger,
        ) {
            dismiss()
            onRemove()
        }.apply { background = null })
    }
}
