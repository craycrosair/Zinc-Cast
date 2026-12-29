package com.zinccast.app.ui.screens

import android.content.Context
import android.view.View
import androidx.appcompat.widget.SwitchCompat
import androidx.core.view.ViewCompat
import androidx.core.view.accessibility.AccessibilityNodeInfoCompat
import androidx.core.widget.NestedScrollView
import androidx.lifecycle.findViewTreeLifecycleOwner
import androidx.lifecycle.lifecycleScope
import com.zinccast.app.R
import com.zinccast.app.core.PlaylistText
import com.zinccast.app.player.PlayerGestures
import com.zinccast.app.player.PlayerSettings
import com.zinccast.app.player.SeekIntervalSheet
import com.zinccast.app.ui.kit.Zui
import com.zinccast.app.ui.kit.Zui.margins
import com.zinccast.app.ui.kit.ZType
import com.zinccast.app.ui.sheets.confirmClearBrowsingData
import com.zinccast.app.zinc
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/**
 * Settings (from the gear on Home). Deliberately small (docs/ZINC_CAST_SETTINGS_SIMPLIFICATION.md):
 * what people change is on top, the rest opens under "More settings".
 */
class SettingsScreen(context: Context) : NestedScrollView(context) {

    var onClose: (() -> Unit)? = null
    var onClearBrowsingData: (() -> Unit)? = null
    var onSaveBackup: (() -> Unit)? = null
    var onRestoreBackup: (() -> Unit)? = null
    var onNavigationSettingsChanged: (() -> Unit)? = null
    var onTransparencyChanged: (() -> Unit)? = null
    var onAppearanceChanged: ((Int) -> Unit)? = null

    private val column = Zui.vbox(context)
    private val prefs = context.zinc.prefs
    // Filled after boot: reading it calls into the native library, which must not load on the main thread first.
    private val engineLine = Zui.text(context, ZType.META, R.color.zinc_text_tertiary, "").apply {
        setPadding(Zui.dp(context, 72), 0, Zui.dp(context, 16), Zui.dp(context, 12))
    }

    /** State of the ad lists, under their switch. */
    private val adLists = Zui.text(context, ZType.META, R.color.zinc_text_tertiary, "").apply {
        setPadding(Zui.dp(context, 16), Zui.dp(context, 10), Zui.dp(context, 16), Zui.dp(context, 12))
    }

    private fun showAdLists() {
        val s = context.zinc.adBlock.status.value
        adLists.text = when {
            !prefs.blockAds -> "Ad blocking is off."
            s.checkedAt != null -> "EasyList and EasyPrivacy · " + PlaylistText.updated(s.checkedAt, System.currentTimeMillis())
            s.working -> "Getting the lists of what to block…"
            s.failed -> "The lists of what to block couldn't be downloaded yet, so ads still show. The next page tries again."
            else -> "The lists of what to block are downloaded with the first page you open."
        }
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        adListsWatch = findViewTreeLifecycleOwner()?.lifecycleScope?.launch { context.zinc.adBlock.status.collect { showAdLists() } }
    }

    override fun onDetachedFromWindow() {
        adListsWatch?.cancel()
        super.onDetachedFromWindow()
    }

    private var adListsWatch: Job? = null

    private val more = Zui.vbox(context)
    private val moreArrow = Zui.icon(context, R.drawable.ic_zinc_chevup, 18, R.color.zinc_text_tertiary).apply {
        (layoutParams as MarginLayoutParams).marginEnd = Zui.dp(context, 14)
        scaleY = -1f // points down while closed
    }
    private val moreRow = Zui.listRow(context, null, "More settings", "Movement, subtitles, privacy, backup, about", trailing = moreArrow) {
        showMore(more.visibility != VISIBLE)
        if (more.visibility == VISIBLE) post { smoothScrollBy(0, Zui.dp(context, 160)) }
    }.apply { background = null }

    private val playerSettings = PlayerSettings(context)
    private val seekValue = Zui.text(context, ZType.LABEL, R.color.zinc_accent_text, "", 1).apply {
        setPadding(Zui.dp(context, 8), 0, Zui.dp(context, 12), 0)
    }

    private fun showSeekInterval() {
        seekValue.text = PlayerGestures.SeekInterval.label(playerSettings.doubleTapSeekSeconds)
    }

    private val subtitleKey = Zui.text(context, ZType.LABEL, R.color.zinc_accent_text, "", 1).apply {
        setPadding(Zui.dp(context, 8), 0, Zui.dp(context, 12), 0)
    }

    private fun showSubtitleKey() {
        subtitleKey.text = if (prefs.openSubtitlesKey == null) "Not set" else "Set"
    }

    /** The player's own menu can change the interval while this screen waits behind it. */
    override fun onVisibilityAggregated(isVisible: Boolean) {
        super.onVisibilityAggregated(isVisible)
        if (isVisible) { showSeekInterval(); showSubtitleKey(); showAdLists() }
    }

    fun showEngineVersion(v: String) { engineLine.text = "Engine $v" }

    init {
        setBackgroundColor(context.getColor(R.color.zinc_surface_0))
        isFillViewport = true
        column.setPadding(Zui.dp(context, 8), Zui.dp(context, 8), Zui.dp(context, Zui.S5), Zui.dp(context, 48))
        column.layoutParams = LayoutParams(-1, -2)
        column.addView(Zui.hbox(context).apply {
            minimumHeight = Zui.dp(context, 56)
            addView(Zui.iconButton(context, R.drawable.ic_zinc_back, "Back") { onClose?.invoke() })
            addView(Zui.text(context, ZType.TITLE_M, value = "Settings").apply { androidx.core.view.ViewCompat.setAccessibilityHeading(this, true) })
        })
        val inner = Zui.vbox(context).apply { setPadding(Zui.dp(context, 12), 0, 0, 0) }
        column.addView(inner)

        inner.addView(section("Playing"))
        inner.addView(group(
            switchRow("A tap plays at once", "On the TV when one is chosen. Off: it asks every time.", prefs.tapPlays) {
                prefs.tapPlays = it
            },
            switchRow("Block ads", "Ads and trackers in the Browser. A page's menu can allow them on one site.", prefs.blockAds) {
                prefs.blockAds = it
                context.zinc.adBlock.ensure(retry = true)
                showAdLists()
            },
        ))

        inner.addView(section("Appearance"))
        inner.addView(group(
            appearanceRow(),
            switchRow("Left-handed", "Menu button bottom left.", prefs.leftHanded) {
                prefs.leftHanded = it; onNavigationSettingsChanged?.invoke()
            },
        ))

        inner.addView(section("Everything else"))
        inner.addView(group(moreRow))
        fillMore()
        inner.addView(more)
        showMore(false)
        addView(column)
    }

    // ---------------------------------------------------------------- one level down

    /** What few people change; opened with [moreRow]. */
    private fun fillMore() {
        more.addView(section("Look and movement"))
        more.addView(group(
            switchRow("Reduce transparency", "Solid backgrounds instead of glass.", prefs.reduceTransparency) {
                prefs.reduceTransparency = it; onTransparencyChanged?.invoke()
            },
            switchRow("Reduce motion", "Simple fades instead of movement.", prefs.reduceMotion) {
                prefs.reduceMotion = it
            },
            switchRow("List navigation", "A list instead of the round menu.", prefs.listNavigation) {
                prefs.listNavigation = it; onNavigationSettingsChanged?.invoke()
            },
        ))

        more.addView(section("Player"))
        more.addView(group(
            Zui.listRow(context, R.drawable.ic_zinc_fwd10, "Double-tap seek interval",
                "How far a double-tap on a video skips.", trailing = seekValue) {
                SeekIntervalSheet(context, playerSettings.doubleTapSeekSeconds) {
                    playerSettings.doubleTapSeekSeconds = it
                    showSeekInterval()
                }.show()
            }.apply { background = null },
            Zui.listRow(context, R.drawable.ic_zinc_search, "Online subtitles",
                "Your OpenSubtitles key, for the search in a video's subtitle menu.", trailing = subtitleKey) {
                com.zinccast.app.ui.sheets.openSubtitlesKeyDialog(context, prefs) { showSubtitleKey() }
            }.apply { background = null },
        ))
        showSubtitleKey()
        showSeekInterval()

        more.addView(section("Privacy"))
        more.addView(group(
            adLists,
            Zui.listRow(context, R.drawable.ic_zinc_trash, "Clear browsing data",
                "History, cookies and cache.") {
                confirmClearBrowsingData(context) { onClearBrowsingData?.invoke() }
            }.apply { background = null },
        ))

        more.addView(section("Backup"))
        more.addView(group(
            Zui.listRow(context, R.drawable.ic_zinc_download, "Save a backup", "Playlists, favourites, shortcuts, positions and settings.") {
                onSaveBackup?.invoke()
            }.apply { background = null },
            Zui.listRow(context, R.drawable.ic_zinc_folder, "Restore a backup", "Adds what the file holds to what is here.") {
                onRestoreBackup?.invoke()
            }.apply { background = null },
        ))

        more.addView(section("About"))
        val version = runCatching { context.packageManager.getPackageInfo(context.packageName, 0).versionName }.getOrNull() ?: ""
        more.addView(group(
            // R-10: one short line; the compatibility details open on demand.
            Zui.listRow(context, R.drawable.ic_zinc_info, "Zinc Cast $version", "TVs and compatibility") {
                showAbout(version)
            }.apply { background = null },
            Zui.listRow(context, R.drawable.ic_zinc_file, "Licences", "Open-source parts of this app") { showLicences() }.apply { background = null },
            engineLine,
        ))
    }

    private fun showMore(on: Boolean) {
        more.visibility = if (on) VISIBLE else GONE
        moreArrow.rotation = if (on) 180f else 0f
        ViewCompat.setStateDescription(moreRow, if (on) "Open" else "Closed")
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        Zui.constrainWidth(column, w, baseDp = 8)
    }

    private fun showAbout(version: String) {
        com.zinccast.app.ui.kit.ZincSheet(context, "Zinc Cast $version", engineLine.text?.toString()?.takeIf { it.isNotBlank() }).apply {
            listOf(
                "Casts to DLNA / UPnP TVs and Chromecast on your Wi-Fi.",
                "Chromecast needs Google Play services.",
                "AirPlay isn't supported. Fire TV works through a DLNA receiver app.",
            ).forEach { body.addView(Zui.text(context, ZType.BODY, R.color.zinc_text_secondary, it).margins(bottom = 8)) }
        }.show()
    }

    /** Notices that FFmpeg's, the ad blocker's and the block lists' licences ask for. */
    private fun showLicences() {
        com.zinccast.app.ui.kit.ZincSheet(context, "Licences").apply {
            Licences.NOTICES.forEach { (name, text) ->
                body.addView(Zui.text(context, ZType.BODY_STRONG, value = name).margins(top = 8, bottom = 2))
                body.addView(Zui.text(context, ZType.META, R.color.zinc_text_secondary, text).apply { setTextIsSelectable(true) }.margins(bottom = 8))
            }
        }.show()
    }

    private fun section(title: String) = Zui.text(context, ZType.BODY_STRONG, R.color.zinc_text_secondary, title).apply {
        androidx.core.view.ViewCompat.setAccessibilityHeading(this, true)
        setPadding(Zui.dp(context, 4), 0, 0, 0)
    }.margins(top = Zui.S6, bottom = 8)

    /** Dark (default) / Light / Match system as a three-way segmented control. */
    private fun appearanceRow(): View {
        val options = listOf(com.zinccast.app.core.ZincPrefs.APPEARANCE_DARK to "Dark",
            com.zinccast.app.core.ZincPrefs.APPEARANCE_LIGHT to "Light",
            com.zinccast.app.core.ZincPrefs.APPEARANCE_SYSTEM to "System")
        val seg = Zui.hbox(context).apply {
            background = Zui.surface(context, R.color.zinc_surface_control, 24f)
            setPadding(Zui.dp(context, 4), Zui.dp(context, 4), Zui.dp(context, 4), Zui.dp(context, 4))
        }
        options.forEach { (value, label) ->
            val on = prefs.appearance == value
            seg.addView(Zui.text(context, ZType.LABEL, if (on) R.color.zinc_text_primary else R.color.zinc_text_secondary, label, 1).apply {
                gravity = android.view.Gravity.CENTER
                minHeight = Zui.dp(context, 48)
                background = if (on) Zui.surface(context, R.color.zinc_surface_raised, 20f, R.color.zinc_line_field) else null
                isSelected = on
                contentDescription = if (label == "System") "Match system theme" else "$label theme"
                Zui.pressable(this, 20f)
                ViewCompat.setAccessibilityDelegate(this, object : androidx.core.view.AccessibilityDelegateCompat() {
                    override fun onInitializeAccessibilityNodeInfo(host: View, info: AccessibilityNodeInfoCompat) {
                        super.onInitializeAccessibilityNodeInfo(host, info)
                        info.className = "android.widget.RadioButton"; info.isCheckable = true; info.isChecked = on
                    }
                })
                setOnClickListener { if (!on) { prefs.appearance = value; onAppearanceChanged?.invoke(value) } }
            }, Zui.lp(0, -2, 1f))
        }
        return Zui.vbox(context).apply {
            setPadding(Zui.dp(context, 16), Zui.dp(context, 12), Zui.dp(context, 12), Zui.dp(context, 14))
            addView(Zui.text(context, ZType.BODY_STRONG, value = "Theme"))
            addView(Zui.text(context, ZType.META, R.color.zinc_text_secondary, "Dark is designed for watching in low light.").margins(top = 2, bottom = 10))
            addView(seg, Zui.lp())
        }
    }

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
                intArrayOf(context.getColor(R.color.zinc_text_on_accent), context.getColor(R.color.zinc_text_primary)))
            trackTintList = android.content.res.ColorStateList(
                arrayOf(intArrayOf(android.R.attr.state_checked), intArrayOf()),
                intArrayOf(context.getColor(R.color.zinc_cta_top), context.getColor(R.color.zinc_line_control)))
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
            Zui.pressable(this, Zui.R_LG, scale = false)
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

