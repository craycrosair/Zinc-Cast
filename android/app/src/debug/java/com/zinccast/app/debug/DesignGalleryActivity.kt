package com.zinccast.app.debug

import android.content.res.Configuration
import android.os.Bundle
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.app.AppCompatDelegate
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import com.zinccast.app.R
import com.zinccast.app.model.CastRecord
import com.zinccast.app.ui.components.CastDockView
import com.zinccast.app.ui.components.DockState
import com.zinccast.app.ui.components.Featured
import com.zinccast.app.ui.components.FeaturedCardView
import com.zinccast.app.ui.kit.Zui
import com.zinccast.app.ui.kit.Zui.margins
import com.zinccast.app.ui.kit.ZType
import com.zinccast.app.ui.sheets.DeviceSheet
import com.zinccast.app.ui.sheets.RemoteModel
import com.zinccast.app.ui.sheets.RemoteSheet
import com.zinccast.core.PlaybackState
import com.zinccast.core.PlaybackStatus

/**
 * Design gallery (debug builds only) — the View-system counterpart of Compose previews. Every
 * block is a real production component rendered in one state with SAMPLE data (labelled as
 * such; nothing here talks to the engine or a TV).
 *
 *   adb shell am start -n com.zinccast.app/com.zinccast.app.debug.DesignGalleryActivity \
 *       --es theme light|dark --ef font 1.5 --es open remote|cast --ez reduce true
 */
class DesignGalleryActivity : AppCompatActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        delegate.localNightMode = if (intent.getStringExtra("theme") == "light") AppCompatDelegate.MODE_NIGHT_NO else AppCompatDelegate.MODE_NIGHT_YES
        val font = intent.getFloatExtra("font", 0f)
        if (font > 0f) {
            val c = Configuration(resources.configuration).apply { fontScale = font }
            @Suppress("DEPRECATION") resources.updateConfiguration(c, resources.displayMetrics)
        }
        if (intent.hasExtra("reduce")) applicationContext.getSharedPreferences("zinc_prefs", MODE_PRIVATE).edit()
            .putBoolean("reduce_transparency", intent.getBooleanExtra("reduce", false)).commit()
        super.onCreate(savedInstanceState)
        WindowCompat.setDecorFitsSystemWindows(window, false)
        val ctx = this
        val col = Zui.vbox(ctx).apply { setPadding(Zui.dp(ctx, Zui.S5), Zui.dp(ctx, 16), Zui.dp(ctx, Zui.S5), Zui.dp(ctx, 48)) }
        col.addView(Zui.text(ctx, ZType.TITLE_M, value = "Design gallery"))
        col.addView(Zui.text(ctx, ZType.META, R.color.zinc_text_secondary,
            "Debug build only. Sample data, real components. Theme: ${intent.getStringExtra("theme") ?: "dark"} · font ${if (font > 0) font else resources.configuration.fontScale}×").margins(top = 4, bottom = 16))

        section(col, "Buttons — rest / disabled")
        col.addView(Zui.hbox(ctx).apply {
            addView(Zui.primaryButton(ctx, "Resume on TV", R.drawable.ic_zinc_tv) {}, Zui.lp(0, Zui.dp(ctx, 48), 1f))
            addView(Zui.primaryButton(ctx, "Disabled", R.drawable.ic_zinc_tv) {}.apply { isEnabled = false }, Zui.lp(0, Zui.dp(ctx, 48), 1f).apply { marginStart = Zui.dp(ctx, 8) })
        })
        col.addView(Zui.hbox(ctx).apply {
            addView(Zui.secondaryButton(ctx, "On phone", R.drawable.ic_zinc_phone) {}, Zui.lp(0, Zui.dp(ctx, 48), 1f))
            addView(Zui.secondaryButton(ctx, "Disabled") {}.apply { isEnabled = false }, Zui.lp(0, Zui.dp(ctx, 48), 1f).apply { marginStart = Zui.dp(ctx, 8) })
        }.margins(top = 8))
        col.addView(Zui.hbox(ctx).apply {
            addView(Zui.ghostButton(ctx, "Search again", R.drawable.ic_zinc_refresh) {})
            addView(Zui.chip(ctx, "All", true) {}.margins(start = 8))
            addView(Zui.chip(ctx, "News", false) {}.margins(start = 8))
            addView(Zui.glassIconButton(ctx, R.drawable.ic_zinc_gear, "Settings", com.zinccast.app.ui.kit.GlassMaterial.FIELD, R.color.zinc_text_icon) {}.margins(start = 8))
        }.margins(top = 8))
        // Loading control: spinner + verb on the control surface (no width jump).
        col.addView(Zui.hbox(ctx).apply {
            background = Zui.surface(ctx, R.color.zinc_surface_control, 24f)
            setPadding(Zui.dp(ctx, 18), 0, Zui.dp(ctx, 18), 0)
            minimumHeight = Zui.dp(ctx, 48)
            addView(Zui.spinner(ctx, 16).apply { (layoutParams as LinearLayout.LayoutParams).marginEnd = Zui.dp(ctx, 8) })
            addView(Zui.text(ctx, ZType.LABEL, value = "Connecting…"))
            contentDescription = "Connecting"
        }, Zui.lp(-2, Zui.dp(ctx, 48)).apply { topMargin = Zui.dp(ctx, 8) })

        section(col, "Cast Dock — every state")
        listOf(
            DockState.NoTv, DockState.Looking, DockState.Connecting("Living Room TV"), DockState.Connected("Living Room TV"),
            DockState.Casting("Sample video", "Living Room TV", playing = true, buffering = false, progress = 0.4f, asChip = false),
            DockState.Casting("Sample video", "Living Room TV", playing = false, buffering = false, progress = 0.4f, asChip = false),
            DockState.Lost("Living Room TV"),
            DockState.Failed("Living Room TV", "The TV may not support this format.", canRetry = true),
        ).forEach { st ->
            col.addView(Zui.text(ctx, ZType.META, R.color.zinc_text_tertiary, st::class.simpleName ?: "").margins(top = 10, bottom = 4))
            col.addView(CastDockView(ctx).apply { render(st) }, Zui.lp())
        }

        section(col, "Featured card")
        val now = System.currentTimeMillis()
        col.addView(FeaturedCardView(ctx).apply { render(Featured.Welcome) }, Zui.lp())
        col.addView(FeaturedCardView(ctx).apply {
            render(Featured.Resume(CastRecord("https://example.org/sample.mp4", "Sample film title", 380_000, 734_000, now - 2 * 3600_000L, "Living Room TV")))
        }, Zui.lp().apply { topMargin = Zui.dp(ctx, 12) })
        col.addView(FeaturedCardView(ctx).apply { render(Featured.Lost("Sample film title", "Living Room TV")) }, Zui.lp().apply { topMargin = Zui.dp(ctx, 12) })

        section(col, "Feedback — loading, empty, error, offline")
        col.addView(Zui.skeleton(ctx, 3, "Loading sample"))
        col.addView(Zui.notice(ctx, R.drawable.ic_zinc_wifioff, "You're offline", "Showing the saved copy from 2 h ago.", action = "Retry") {}.margins(top = 12))
        col.addView(Zui.notice(ctx, R.drawable.ic_zinc_clock, "Still loading example.org…", "The site is slow to respond.", action = "Stop") {}.margins(top = 8))
        col.addView(Zui.emptyState(ctx, R.drawable.ic_zinc_tvoff, "No TVs found", "Turn the TV on and join the same Wi-Fi.", "Search again", R.drawable.ic_zinc_refresh) {})
        col.addView(Zui.emptyState(ctx, R.drawable.ic_zinc_alert, "This page can't load", "example.org didn't respond. Check the address or try again.", "Try again", R.drawable.ic_zinc_refresh, R.color.zinc_status_warning) {})

        section(col, "Sheets")
        col.addView(Zui.secondaryButton(ctx, "Open Now Playing (sample)") { openRemote() }, Zui.lp(h = Zui.dp(ctx, 48)))
        col.addView(Zui.secondaryButton(ctx, "Open Cast to a TV (sample)") { openCast() }, Zui.lp(h = Zui.dp(ctx, 48)).apply { topMargin = Zui.dp(ctx, 8) })

        val scroll = ScrollView(ctx).apply { setBackgroundColor(getColor(R.color.zinc_surface_0)); addView(col) }
        val root = FrameLayout(ctx).apply { addView(scroll, FrameLayout.LayoutParams(-1, -1)) }
        ViewCompat.setOnApplyWindowInsetsListener(root) { v, insets ->
            val b = insets.getInsets(WindowInsetsCompat.Type.systemBars()); v.setPadding(b.left, b.top, b.right, b.bottom); insets
        }
        setContentView(root)
        when (intent.getStringExtra("open")) { "remote" -> root.post { openRemote() }; "cast" -> root.post { openCast() } }
    }

    private fun section(col: LinearLayout, title: String) {
        col.addView(Zui.text(this, ZType.TITLE_S, value = title).margins(top = 28, bottom = 10))
    }

    private fun openRemote() {
        val st = PlaybackStatus(null, PlaybackState.PLAYING, "PLAYING", "https://example.org/sample.mp4", "Sample film title",
            372_000uL, 734_000uL, null)
        RemoteSheet(this, {}, {}, {}, {}, {}, {}, {}, {}, {}, { _, _ -> }, {}).apply {
            show(); bind(RemoteModel("Living Room TV", st, stalled = false, lost = false)); bindTv(com.zinccast.app.cast.RemoteSessionState(connection = com.zinccast.app.cast.ChromecastManager.SessionState.CONNECTED, volumePercent = 35, muted = false))
        }
    }

    private fun openCast() {
        DeviceSheet(this, {}, {}, {}, media = "Sample film title" to "MP4 · example.org", onCancelConnect = {}, onPhone = {}).apply {
            show(); update(emptyList(), null, scanning = true, wifi = true)
        }
    }
}
