package com.zinccast.app.ui.sheets

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.SeekBar
import com.zinccast.app.R
import com.zinccast.app.cast.Capability
import com.zinccast.app.cast.RemoteSessionState
import com.zinccast.app.cast.Standby
import com.zinccast.app.core.TvNames
import com.zinccast.app.core.UrlRedaction
import com.zinccast.app.ui.components.ArtDrawable
import com.zinccast.app.ui.components.VideoThumbs
import com.zinccast.app.ui.kit.Zui
import com.zinccast.app.ui.kit.Zui.margins
import com.zinccast.app.ui.kit.Zui.say
import com.zinccast.app.ui.kit.ZType
import com.zinccast.app.ui.kit.ZincSheet
import com.zinccast.app.ui.remote.DialGeometry
import com.zinccast.app.ui.remote.DialGeometry.Zone
import com.zinccast.app.ui.remote.LevelView
import com.zinccast.app.ui.remote.RemoteDialView
import com.zinccast.core.PlaybackState
import com.zinccast.core.PlaybackStatus

/** What the remote shows, derived by the activity from engine status and events. */
data class RemoteModel(
    val tv: String,
    val status: PlaybackStatus,
    val stalled: Boolean,
    val lost: Boolean,
    val fromPhone: Boolean = false,
    /** Title of the queue's next item, if a queue plays on the TV and goes on. */
    val next: String? = null,
    /** "23 min left", while a sleep timer runs. */
    val sleep: String? = null,
    /** "Hindi · 720p", where a web video can be had in several languages or qualities. */
    val stream: String? = null,
    /** "converted from DTS", for a film whose sound the TV can't play by itself. */
    val sound: String? = null,
    /** "Japanese", "Chosen by the TV": the sound of a phone film on the TV; null where there's nothing to choose. */
    val audio: String? = null,
    /** "Off", "English": the subtitles of the video on the TV; null where it can't have any. */
    val subtitles: String? = null,
    /** "Changing the subtitles", while the TV loads the video again for it. */
    val changing: String? = null,
    /** What came of the last change, if it needs saying. */
    val note: String? = null,
    /** The channel on the TV; null if something else plays. */
    val channel: OnTv? = null,
    /** The file on this phone whose picture is shown. */
    val picture: String? = null,
    /** Play (true) or pause was pressed and the TV hasn't followed yet. */
    val waitingFor: Boolean? = null,
    /** Paused, but not from this phone. */
    val pausedByTv: Boolean = false,
    /** "Videos queue", if what plays came from one. */
    val queue: String? = null,
) {
    /** What the buttons show: the press at once, then what the TV says. */
    val plays: Boolean get() = waitingFor ?: (status.state == PlaybackState.PLAYING)

    data class OnTv(val name: String, val now: String?, val canStep: Boolean, val last: String?)
}

/**
 * The remote (P1 playing, P2 connecting, P3 buffering, P4 lost, P5 limited renderer, P6 finished):
 * what is on the TV above, the round dial ([RemoteDialView]) below, within reach of one thumb.
 * Turning the dial or dragging the time bar moves through the video. What few people need is
 * behind More ([RemoteMoreSheet]). Only what the TV can do works; the rest is dimmed.
 */
class RemoteSheet(
    context: Context,
    private val onPlay: () -> Unit,
    private val onPause: () -> Unit,
    private val onSeek: (Long) -> Unit,
    private val onSkip: (Long) -> Unit,
    private val onVolume: (Int) -> Unit,
    /** Mutes or unmutes the TV or the Chromecast (never the phone). */
    private val onMute: (Boolean) -> Unit,
    private val onStopCasting: () -> Unit,
    private val onSwitchTv: () -> Unit,
    private val onReconnect: () -> Unit,
    private val onPhone: (String, String?) -> Unit,
    private val onReplay: () -> Unit,
    /** Casts the queue's next item now. */
    private val onNext: () -> Unit = {},
    private val onSleepTimer: () -> Unit = {},
    private val onStream: () -> Unit = {},
    private val onSound: () -> Unit = {},
    private val onSubtitles: () -> Unit = {},
    private val onAudio: () -> Unit = {},
    private val onQueue: () -> Unit = {},
    /** The next (1) or previous (-1) channel, the one before (0), and the list of them. */
    private val onChannel: (Int) -> Unit = {},
    private val onChannels: () -> Unit = {},
    /** The card with the picture at the place the time bar is dragged to. */
    private val preview: com.zinccast.app.player.SeekPreview? = null,
    /** The dial was turned before: its hint isn't needed. */
    private var knowsTurning: Boolean = false,
    private val onTurned: () -> Unit = {},
) : ZincSheet(context, "Remote", " ", fullHeight = true) {

    private val density = context.resources.displayMetrics.density
    private val wide = context.resources.configuration.let { it.screenWidthDp > it.screenHeightDp && it.screenHeightDp < 600 }

    private val art = FrameLayout(context)
    private val picture = ImageView(context).apply { scaleType = ImageView.ScaleType.CENTER_CROP }
    private val bigTime = Zui.text(context, ZType.DISPLAY, R.color.zinc_on_media, "", 1).apply {
        fontFeatureSettings = "tnum"
        setShadowLayer(12 * density, 0f, 2 * density, Color.BLACK)
        visibility = View.INVISIBLE
    }
    private val level = LevelView(context)
    private val title = Zui.text(context, ZType.TITLE_S, value = "", lines = 2)
    private val meta = Zui.text(context, ZType.META, R.color.zinc_text_secondary_glass, "", 1)
    private val next = Zui.secondaryButton(context, "Next", R.drawable.ic_zinc_next) { onNext() }
    private val notice = Zui.vbox(context)
    private val seekBox = Zui.vbox(context)
    private val seek = SeekBar(context)
    private val tNow = Zui.text(context, ZType.META, R.color.zinc_text_secondary_glass).apply { fontFeatureSettings = "tnum" }
    private val tEnd = Zui.text(context, ZType.META, R.color.zinc_text_secondary_glass).apply { fontFeatureSettings = "tnum" }
    private val hint = Zui.text(context, ZType.META, R.color.zinc_text_secondary_glass, "Turn the circle to move", 1)
    private val limited = Zui.text(context, ZType.META, R.color.zinc_text_secondary_glass, "This video can't be moved on this TV.")

    /** Its keys are read out and found by what they say (tests). */
    val dial = RemoteDialView(context)

    private var model: RemoteModel? = null
    private var dragging = false
    private var scrubMs: Long? = null
    private var previewsFor: String? = null
    private var glowsFor: String? = null
    private var volumeAsked: Pair<Int, Long>? = null
    /** The sheet behind the More key, while it was opened. */
    var more: RemoteMoreSheet? = null
        private set

    /** Volume, mute and capabilities of the current target; null until it is known. */
    private var session: RemoteSessionState? = null
    private var device = "the TV"

    init {
        subtitleView.accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE

        art.background = ArtDrawable(context)
        art.addView(picture, FrameLayout.LayoutParams(-1, -1))
        art.addView(bigTime, FrameLayout.LayoutParams(-2, -2, Gravity.BOTTOM or Gravity.START).apply { setMargins(Zui.dp(context, 14), 0, 0, Zui.dp(context, 10)) })
        art.addView(level, FrameLayout.LayoutParams(Zui.dp(context, 44), -1, Gravity.END).apply { val m = Zui.dp(context, 12); setMargins(m, m, m, m) })
        art.clipToOutline = true
        art.outlineProvider = object : android.view.ViewOutlineProvider() {
            override fun getOutline(v: View, o: android.graphics.Outline) = o.setRoundRect(0, 0, v.width, v.height, 18 * density)
        }
        art.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS

        val words = Zui.hbox(context).apply {
            minimumHeight = Zui.dp(context, 52)
            addView(Zui.vbox(context).apply {
                addView(title)
                addView(meta.margins(top = 2))
            }, Zui.lp(0, -2, 1f))
            addView(next, Zui.lp(-2, Zui.dp(context, 48)).apply { marginStart = Zui.dp(context, 10) })
        }

        preview?.let { card -> (window?.decorView as? FrameLayout)?.let(card::attachTo) }
        seek.max = 1000
        val accent = android.content.res.ColorStateList.valueOf(context.getColor(R.color.zinc_accent))
        seek.progressTintList = accent; seek.thumbTintList = accent
        seek.progressBackgroundTintList = android.content.res.ColorStateList.valueOf(context.getColor(R.color.zinc_track))
        seek.contentDescription = "Playback position"
        seek.setPadding(Zui.dp(context, 10), 0, Zui.dp(context, 10), 0)
        seek.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(s: SeekBar, p: Int, fromUser: Boolean) {
                if (fromUser) length()?.let { scrubTo(it * p / 1000) }
            }
            override fun onStartTrackingTouch(s: SeekBar) { dragging = true }
            override fun onStopTrackingTouch(s: SeekBar) {
                dragging = false
                endScrub(length()?.let { it * s.progress / 1000 })
            }
        })
        seekBox.addView(seek, Zui.lp(h = Zui.dp(context, 48)))
        seekBox.addView(Zui.hbox(context).apply {
            addView(tNow); addView(Zui.flex(context)); addView(hint); addView(Zui.flex(context)); addView(tEnd)
        }, Zui.lp().apply { marginStart = Zui.dp(context, 10); marginEnd = Zui.dp(context, 10); topMargin = -Zui.dp(context, 6) })

        dial.onKey = ::key
        dial.onTurn = object : RemoteDialView.Turn {
            override fun begin(): Boolean {
                val st = model?.status ?: return false
                if (seekBox.visibility != View.VISIBLE || model?.changing != null) return false
                scrubMs = placeShown ?: st.positionMs.toLong()
                if (!knowsTurning) { knowsTurning = true; hint.visibility = View.INVISIBLE; onTurned() }
                return true
            }
            override fun by(degrees: Float) {
                val d = length() ?: return
                turned += DialGeometry.moved(degrees * 1000, d) // thousandths of a millisecond's worth: slow turns count too
                scrubTo(((scrubMs ?: return) + turned / 1000).coerceIn(0, d))
                turned %= 1000
            }
            override fun end(take: Boolean) { turned = 0; endScrub(scrubMs.takeIf { take }) }
            private var turned = 0L
        }

        if (wide) layOutWide(words) else layOut(words)
    }

    /** The dial, the time and the words take what they need; the picture gets the rest. */
    private fun layOut(words: View) {
        body.addView(art, Zui.lp(h = Zui.dp(context, 120)).apply { topMargin = -Zui.dp(context, 4) })
        body.addView(words, Zui.lp().apply { topMargin = Zui.dp(context, 10) })
        body.addView(notice, Zui.lp())
        body.addView(seekBox, Zui.lp())
        body.addView(limited.margins(top = 6))
        body.addView(dial, Zui.lp().apply { topMargin = Zui.dp(context, 10); gravity = Gravity.CENTER_HORIZONTAL })
        val c = context.resources.configuration
        val wanted = Zui.dp(context, minOf(c.screenWidthDp - 2 * 8 - 2 * Zui.S5, (c.screenHeightDp * 0.45f).toInt(), 376))
        dialSize(wanted)
        // Measured, not guessed: large text and long names change what is left. The picture takes
        // what it can use of it; the dial stays at the bottom, where the thumb is.
        val scroller = body.parent as View
        val sheet = scroller.parent as View
        val least = Zui.dp(context, when { c.screenHeightDp < 580 -> 32; c.screenHeightDp < 640 -> 56; else -> 84 })
        sheet.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ ->
            if (body.width == 0) return@addOnLayoutChangeListener
            val at = dial.layoutParams as LinearLayout.LayoutParams
            val space = Zui.dp(context, 10)
            // What the picture, the space and the dial can share.
            val room = sheet.height - sheet.paddingBottom - scroller.top - (body.height - art.height - at.topMargin - dial.height) - space
            // On a small phone the picture shrinks first, then the dial: its last key is never cut off.
            val side = wanted.coerceAtMost(maxOf(room - least, Zui.dp(context, SMALLEST_DP)))
            val h = (room - side).coerceIn(least, (body.width * 9 / 16).coerceAtLeast(least))
            val gap = space + (room - side - h).coerceAtLeast(0)
            if (kotlin.math.abs(h - art.height) > 1 || kotlin.math.abs(gap - at.topMargin) > 1 || kotlin.math.abs(side - at.width) > 1) scroller.post {
                art.layoutParams = art.layoutParams.apply { height = h }
                dial.layoutParams = at.apply { topMargin = gap; width = side; height = side }
            }
        }
    }

    /** A phone on its side: the dial at the right, under the thumb, everything else beside it. */
    private fun layOutWide(words: View) {
        (header.parent as ViewGroup).let { p -> // the space under it goes along
            val i = p.indexOfChild(header)
            p.removeViewAt(i); p.getChildAt(i).visibility = View.GONE
        }
        val left = Zui.vbox(context).apply {
            addView(header)
            addView(art, Zui.lp(h = Zui.dp(context, 84)).apply { topMargin = Zui.dp(context, 4) })
            addView(words, Zui.lp().apply { topMargin = Zui.dp(context, 6) })
            addView(notice, Zui.lp())
            addView(seekBox, Zui.lp())
            addView(limited.margins(top = 6))
        }
        body.addView(Zui.hbox(context).apply {
            gravity = Gravity.CENTER_VERTICAL
            addView(left, Zui.lp(0, -2, 1f))
            addView(dial, Zui.lp(-2, -2).apply { marginStart = Zui.dp(context, 20) })
        }, Zui.lp())
        dialSize(Zui.dp(context, SMALLEST_DP))
        // The dial takes the height there is; beside it the picture gets what the words leave.
        val scroller = body.parent as View
        val sheet = scroller.parent as View
        sheet.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ ->
            if (body.width == 0) return@addOnLayoutChangeListener
            val room = sheet.height - sheet.paddingBottom - scroller.top
            val side = room.coerceIn(Zui.dp(context, SMALLEST_DP), Zui.dp(context, 340))
            val h = (room - (left.height - art.height)).coerceIn(Zui.dp(context, 40), Zui.dp(context, 150))
            if (kotlin.math.abs(h - art.height) > 1 || kotlin.math.abs(side - dial.layoutParams.width) > 1) scroller.post {
                art.layoutParams = art.layoutParams.apply { height = h }
                dialSize(side)
            }
        }
    }

    private fun dialSize(px: Int) {
        dial.layoutParams = (dial.layoutParams as LinearLayout.LayoutParams).apply { width = px; height = px }
    }

    override fun onStart() {
        super.onStart()
        if (wide) behavior.maxWidth = Zui.dp(context, 900)
        dial.appear()
    }

    override fun onDismissed() { more?.dismiss(); preview?.release() }

    // ---------------------------------------------------------------- keys

    private fun length() = model?.status?.durationMs?.toLong()?.takeIf { it > 0 }

    private fun key(z: Zone) {
        val m = model ?: return
        when (z) {
            Zone.CORE -> when {
                isFinished(m) -> onReplay()
                m.plays -> onPause()
                else -> onPlay()
            }
            Zone.UP -> volumeBy(1)
            Zone.DOWN -> volumeBy(-1)
            Zone.LEFT -> if (m.channel != null) onChannel(-1) else if (length() != null) onSkip(-SKIP_MS)
            Zone.RIGHT -> if (m.channel != null) onChannel(1) else if (length() != null) onSkip(SKIP_MS)
            Zone.TOP_LEFT -> if (m.channel != null) onChannels() else onSubtitles()
            Zone.TOP_RIGHT -> if (m.channel != null) onChannel(0) else if (m.audio != null) onAudio() else onStream()
            Zone.BOTTOM_LEFT -> showMore()
            Zone.BOTTOM_RIGHT -> { dismiss(); onStopCasting() }
        }
    }

    /** One step a press, two while the key is held. The TV's answer comes later than the next press. */
    private fun volumeBy(sign: Int) {
        val now = android.os.SystemClock.uptimeMillis()
        val asked = volumeAsked?.takeIf { now - it.second < 1_500 }
        val from = asked?.first ?: session?.volumePercent ?: return
        val step = if (dial.isHolding) 2 else 1
        val to = (from + sign * step).coerceIn(0, 100)
        volumeAsked = to to now
        level.show(to)
        if (to != from) onVolume(to)
    }

    private fun showMore() {
        more = RemoteMoreSheet(context, device,
            onVolume = { volumeAsked = null; onVolume(it) }, onMute = onMute,
            onPhone = { val m = model; m?.status?.mediaUrl?.let { u -> dismiss(); onPhone(u, m.status.mediaTitle) } },
            onSwitchTv = { dismiss(); onSwitchTv() },
            onSleepTimer = onSleepTimer, onStream = onStream, onSound = onSound, onQueue = onQueue,
        ).also { sheet -> model?.let { sheet.bind(it, session) }; sheet.show() }
    }

    // ---------------------------------------------------------------- moving through the video

    private var placeShown: Long? = null

    private fun scrubTo(ms: Long) {
        val d = length() ?: return
        scrubMs = ms
        val f = ms.toFloat() / d
        if (!dragging) seek.progress = (f * 1000).toInt()
        tNow.text = Zui.formatTime(ms)
        bigTime.text = Zui.formatTime(ms)
        dial.progress = f
        // Over the film's picture, clear of its name; without a card the time stands on the picture itself.
        preview?.show(ms, seek, f, title)
        bigTime.visibility = if (preview?.visibility == View.VISIBLE) View.INVISIBLE else View.VISIBLE
    }

    private fun endScrub(to: Long?) {
        scrubMs = null
        bigTime.visibility = View.INVISIBLE
        preview?.hide()
        if (to != null) { showPosition(to); onSeek(to) } else placeShown?.let(::showPosition)
    }

    /** The place in the video, also between two answers of the TV. */
    fun showPosition(ms: Long) {
        val dur = length() ?: return
        if (dragging || scrubMs != null || model?.changing != null) return
        placeShown = ms
        seek.progress = ((ms.toDouble() / dur) * 1000).toInt().coerceIn(0, 1000)
        dial.progress = (ms.toFloat() / dur).coerceIn(0f, 1f)
        tNow.say(Zui.formatTime(ms))
        val left = (dur - ms).coerceAtLeast(0)
        tEnd.say("−" + Zui.formatTime(left))
        tEnd.contentDescription = "${Zui.formatTime(left)} remaining of ${Zui.formatTime(dur)}"
    }

    // ---------------------------------------------------------------- what the TV says

    /** The Chromecast's own volume, mute and standby. */
    fun bindCast(state: RemoteSessionState) = bindSession(state, "the Chromecast")

    /** A DLNA TV's own volume and mute. */
    fun bindTv(state: RemoteSessionState) = bindSession(state, "the TV")

    /** The device is gone: nothing it reported still holds. */
    fun clearSession() = bindSession(null, "the TV")

    private fun bindSession(state: RemoteSessionState?, device: String) {
        val before = session
        session = state
        this.device = device
        // Changed on the TV's own remote or with the phone's buttons: seen here too.
        val asked = volumeAsked?.takeIf { android.os.SystemClock.uptimeMillis() - it.second < 1_500 }
        val now = state?.volumePercent
        if (asked == null && before?.volumePercent != null && now != null && before.volumePercent != now && state.showsVolume) level.show(now)
        model?.let(::bind)
    }

    private fun isFinished(m: RemoteModel) = !m.lost && m.changing == null &&
        (m.status.state == PlaybackState.STOPPED || m.status.state == PlaybackState.IDLE)

    fun bind(m: RemoteModel) {
        model = m
        val st = m.status
        if (st.mediaUrl != previewsFor && (st.durationMs ?: 0uL) > 0uL) { previewsFor = st.mediaUrl; body.post { preview?.prepare() } }
        val tv = TvNames.short(m.tv)
        titleView.say(tv)
        titleView.contentDescription = m.tv
        title.say(m.channel?.name ?: st.mediaTitle?.let(Zui::readableName) ?: st.mediaUrl?.let { com.zinccast.app.core.Input.mediaTitle(it) } ?: "Nothing playing")
        meta.say(m.channel?.let { it.now ?: "Live TV" } ?: st.mediaUrl?.let { if (m.fromPhone) "From this phone" else UrlRedaction.playlistLabel(it) } ?: "")
        showPicture(m.picture)
        val finished = isFinished(m)
        val loading = m.changing != null || st.state == PlaybackState.LOADING || st.rawTransportState == "TRANSITIONING"
        val (words, color) = when {
            m.changing != null -> "${m.changing}…" to R.color.zinc_text_secondary_glass
            m.lost -> "Connection lost" to R.color.zinc_status_warning
            loading -> "Buffering…" to R.color.zinc_text_secondary_glass
            finished -> "Finished" to R.color.zinc_text_secondary_glass
            m.waitingFor != null -> (if (m.plays) "Playing" else "Paused") to R.color.zinc_text_secondary_glass
            st.state == PlaybackState.PAUSED -> (if (m.pausedByTv) "Paused on the TV itself" else "Paused") to R.color.zinc_status_warning
            st.state == PlaybackState.UNKNOWN -> "Waiting for $tv…" to R.color.zinc_text_secondary_glass
            else -> "Playing" to R.color.zinc_accent_text
        }
        if (subtitleView.text.toString() != words) setSubtitle(words)
        subtitleView.setTextColor(context.getColor(color))

        val url = st.mediaUrl
        // Called every second: the same words stay, so that they are read out once.
        val said = listOf(tv, url, m.lost, m.stalled, finished, session?.standby, m.note, st.lastError?.message, m.changing == null)
        if (said != noticeSaid) { noticeSaid = said; showNotices(m, tv, finished) }

        if (m.changing == null) {
            // While it changes, the TV starts the video anew and reports nothing worth showing.
            val seekable = length() != null && !finished && !m.lost && session?.seekControl != Capability.UNAVAILABLE
            seekBox.visibility = if (seekable) View.VISIBLE else View.GONE
            hint.visibility = if (knowsTurning) View.INVISIBLE else View.VISIBLE
            limited.visibility = if (!seekable && !finished && !m.lost && !loading && m.channel == null && url != null) View.VISIBLE else View.GONE
            if (seekable) showPosition(st.positionMs.toLong()) else dial.progress = null
        }
        next.visibility = if (m.next != null && !m.lost && m.channel == null) View.VISIBLE else View.GONE
        next.contentDescription = "Play next in the queue: ${m.next}"
        dial.busy = loading && !m.lost
        dial.waiting = m.waitingFor != null && !m.lost
        dial.playing = m.plays || m.changing != null
        dial.coreEnabled = !m.lost && !loading && url != null
        bindKeys(m, finished)
        more?.takeIf { it.isShowing }?.bind(m, session)
    }

    private var noticeSaid: List<Any?>? = null

    private fun showNotices(m: RemoteModel, tv: String, finished: Boolean) {
        val st = m.status
        val url = st.mediaUrl
        notice.removeAllViews()
        when {
            m.lost -> {
                notice(R.drawable.ic_zinc_wifioff, "$tv stopped responding. Zinc Cast keeps trying for ten minutes. Is the TV switched on and on this Wi-Fi?", R.color.zinc_status_warning)
                noticeActions("Try now" to { onReconnect() }, url?.let { "Continue on this phone" to { dismiss(); onPhone(it, st.mediaTitle) } })
            }
            m.stalled -> {
                notice(R.drawable.ic_zinc_warn, "$tv has been buffering for a while. It may not support this video.", R.color.zinc_status_warning)
                noticeActions("Try again" to { onReplay() }, url?.let { "Play on this phone" to { dismiss(); onPhone(it, st.mediaTitle) } })
            }
            finished && url != null -> noticeActions("Play again" to { onReplay() }, null)
        }
        if (session?.standby == Standby.STANDBY) notice(R.drawable.ic_zinc_tvoff, "The TV says it is on standby.", R.color.zinc_text_secondary_glass)
        m.note?.let { notice(R.drawable.ic_zinc_info, it, R.color.zinc_text_secondary_glass) }
        st.lastError?.let { if (!m.lost && m.changing == null) notice(R.drawable.ic_zinc_alert, UrlRedaction.scrub(it.message), R.color.zinc_status_danger) }
    }

    private fun bindKeys(m: RemoteModel, finished: Boolean) {
        val volume = session?.showsVolume == true && !m.lost
        val skips = seekBox.visibility == View.VISIBLE && m.changing == null
        val live = m.channel.takeIf { !m.lost }
        dial.set(Zone.UP, RemoteDialView.Key(R.drawable.ic_zinc_plus, "Volume up", "Volume", enabled = volume))
        dial.set(Zone.DOWN, RemoteDialView.Key(R.drawable.ic_zinc_minus, "Volume down", enabled = volume))
        if (live != null) {
            dial.set(Zone.LEFT, RemoteDialView.Key(R.drawable.ic_zinc_prev, "Previous channel", enabled = live.canStep))
            dial.set(Zone.RIGHT, RemoteDialView.Key(R.drawable.ic_zinc_next, "Next channel", enabled = live.canStep))
            dial.set(Zone.TOP_LEFT, RemoteDialView.Key(R.drawable.ic_zinc_list, "Channels", "Channels", enabled = live.canStep))
            dial.set(Zone.TOP_RIGHT, RemoteDialView.Key(R.drawable.ic_zinc_refresh, live.last?.let { "Back to $it" } ?: "Last channel", "Last", enabled = live.last != null))
        } else {
            dial.set(Zone.LEFT, RemoteDialView.Key(R.drawable.ic_zinc_back10, "Back 10 seconds", enabled = skips))
            dial.set(Zone.RIGHT, RemoteDialView.Key(R.drawable.ic_zinc_fwd10, "Forward 10 seconds", enabled = skips))
            val subs = m.subtitles.takeIf { !m.lost }
            val chosen = subs?.takeIf { it != "Off" && it != com.zinccast.app.cast.PhoneFilms.BY_TV }
            dial.set(Zone.TOP_LEFT, RemoteDialView.Key(R.drawable.ic_zinc_subtitles, subs?.let { "Subtitles: $it. Change" } ?: "Subtitles",
                chosen ?: "Subtitles", enabled = subs != null, on = chosen != null))
            val audio = m.audio.takeIf { !m.lost }
            val stream = m.stream.takeIf { !m.lost && audio == null }
            dial.set(Zone.TOP_RIGHT, RemoteDialView.Key(R.drawable.ic_zinc_music,
                audio?.let { "Audio: $it. Change" } ?: stream?.let { "Language and quality: $it. Change" } ?: "Audio",
                audio?.takeIf { it.length <= 12 } ?: stream?.substringBefore(" · ") ?: "Audio", enabled = audio != null || stream != null))
        }
        dial.set(Zone.BOTTOM_LEFT, RemoteDialView.Key(R.drawable.ic_zinc_more, "More", "More"))
        dial.set(Zone.BOTTOM_RIGHT, RemoteDialView.Key(R.drawable.ic_zinc_stop, "Stop casting. You can undo for 5 seconds", "Stop", danger = true))
    }

    // ---------------------------------------------------------------- picture and light

    private fun showPicture(uri: String?) {
        if (uri == glowsFor) return
        glowsFor = uri
        glow = null
        VideoThumbs.into(picture, uri) { bitmap -> if (glowsFor == uri) glow = colorOf(bitmap) }
    }

    /** The colour that a film's picture lights the sheet with. */
    private fun colorOf(b: Bitmap): Int? = runCatching {
        val small = Bitmap.createScaledBitmap(if (b.config == Bitmap.Config.HARDWARE) b.copy(Bitmap.Config.ARGB_8888, false) else b, 12, 8, true)
        var r = 0f; var g = 0f; var bl = 0f; var all = 0f
        val hsv = FloatArray(3)
        for (x in 0 until small.width) for (y in 0 until small.height) {
            val c = small.getPixel(x, y)
            Color.colorToHSV(c, hsv)
            val w = 0.05f + hsv[1] * hsv[2] // the colours, not the dark around them
            r += Color.red(c) * w; g += Color.green(c) * w; bl += Color.blue(c) * w; all += w
        }
        Color.colorToHSV(Color.rgb((r / all).toInt(), (g / all).toInt(), (bl / all).toInt()), hsv)
        // One brightness for every film, so that the words on it stay readable (4.5 : 1 also on a yellow one).
        hsv[2] = if (Zui.isDark(context)) 0.6f else 0.95f
        Color.HSVToColor(hsv)
    }.getOrNull()

    // ---------------------------------------------------------------- notices

    private fun notice(icon: Int, text: String, color: Int) {
        notice.addView(Zui.hbox(context).apply {
            background = Zui.surface(context, R.color.zinc_surface_raised, Zui.R_LG)
            setPadding(Zui.dp(context, 14), Zui.dp(context, 12), Zui.dp(context, 14), Zui.dp(context, 12))
            gravity = Gravity.TOP
            addView(Zui.icon(context, icon, 18, color).apply { (layoutParams as LinearLayout.LayoutParams).marginEnd = Zui.dp(context, 10) })
            addView(Zui.text(context, ZType.BODY, R.color.zinc_text_primary, text), Zui.lp(0, -2, 1f))
            accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
        }, Zui.lp().apply { topMargin = Zui.dp(context, 8) })
    }

    private fun noticeActions(primary: Pair<String, () -> Unit>, secondary: Pair<String, () -> Unit>?) {
        notice.addView(Zui.hbox(context).apply {
            addView(Zui.primaryButton(context, primary.first) { primary.second() }, Zui.lp(-2, Zui.dp(context, 48)))
            secondary?.let { s -> addView(Zui.secondaryButton(context, s.first, R.drawable.ic_zinc_phone) { s.second() }, Zui.lp(-2, Zui.dp(context, 48)).apply { marginStart = Zui.dp(context, 8) }) }
        }, Zui.lp().apply { topMargin = Zui.dp(context, 8) })
    }

    private companion object {
        const val SKIP_MS = 10_000L
        const val SMALLEST_DP = 230
    }
}

/** What few people need from the remote: exact volume, mute, another screen, sleep timer, quality, sound. */
class RemoteMoreSheet(
    context: Context,
    private val device: String,
    private val onVolume: (Int) -> Unit,
    private val onMute: (Boolean) -> Unit,
    onPhone: () -> Unit,
    onSwitchTv: () -> Unit,
    onSleepTimer: () -> Unit,
    onStream: () -> Unit,
    onSound: () -> Unit,
    onQueue: () -> Unit,
) : ZincSheet(context, "More") {
    private val volumeLabel = Zui.text(context, ZType.META, R.color.zinc_text_secondary, if (device == "the TV") "TV volume" else "Cast volume")
    private val volumeRow = Zui.hbox(context)
    private val volumeIcon = Zui.iconButton(context, R.drawable.ic_zinc_volume, "Mute", R.color.zinc_text_secondary) { muted?.let { onMute(!it) } }
    private val volume = SeekBar(context)
    private val volumeValue = Zui.text(context, ZType.META, R.color.zinc_text_secondary).apply { fontFeatureSettings = "tnum"; gravity = Gravity.END }
    private var volumeDragging = false
    private var muted: Boolean? = null

    private val phone = row(R.drawable.ic_zinc_phone) { dismiss(); onPhone() }
    private val switch = row(R.drawable.ic_zinc_tv) { dismiss(); onSwitchTv() }
    private val queue = row(R.drawable.ic_zinc_list) { onQueue() }
    private val sleep = row(R.drawable.ic_zinc_clock) { onSleepTimer() }
    private val stream = row(R.drawable.ic_zinc_list) { onStream() }
    private val sound = row(R.drawable.ic_zinc_music) { onSound() }

    init {
        val accent = android.content.res.ColorStateList.valueOf(context.getColor(R.color.zinc_accent))
        volume.max = 100
        volume.progressTintList = accent; volume.thumbTintList = accent
        volume.progressBackgroundTintList = android.content.res.ColorStateList.valueOf(context.getColor(R.color.zinc_track))
        volume.contentDescription = volumeLabel.text
        volume.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(s: SeekBar, p: Int, fromUser: Boolean) { volumeValue.text = "$p" }
            override fun onStartTrackingTouch(s: SeekBar) { volumeDragging = true }
            override fun onStopTrackingTouch(s: SeekBar) { volumeDragging = false; onVolume(s.progress) } // one SetVolume per gesture
        })
        volumeRow.background = Zui.surface(context, R.color.zinc_surface_control, 26f, R.color.zinc_line_field)
        volumeRow.setPadding(Zui.dp(context, 4), 0, Zui.dp(context, 16), 0)
        volumeRow.minimumHeight = Zui.dp(context, 52)
        volumeRow.addView(volumeIcon)
        volumeRow.addView(volume, Zui.lp(0, Zui.dp(context, 48), 1f))
        volumeRow.addView(volumeValue, Zui.lp(Zui.dp(context, 30), -2))
        body.addView(volumeLabel)
        body.addView(volumeRow.margins(top = 6, bottom = 10))
        listOf(phone, switch, queue, sleep, stream, sound).forEach { body.addView(it, Zui.lp(h = Zui.dp(context, 52))) }
    }

    private fun row(icon: Int, click: () -> Unit) = Zui.ghostButton(context, "", icon, R.color.zinc_text_primary) { click() }.apply {
        gravity = Gravity.CENTER_VERTICAL or Gravity.START
        compoundDrawablePadding = Zui.dp(context, 14)
        setPadding(Zui.dp(context, 8), 0, Zui.dp(context, 8), 0)
    }

    fun bind(m: RemoteModel, session: RemoteSessionState?) {
        fun show(v: View, on: Boolean) { v.visibility = if (on) View.VISIBLE else View.GONE }
        val level = session?.volumePercent.takeIf { session?.showsVolume == true && !m.lost }
        show(volumeLabel, level != null); show(volumeRow, level != null)
        if (level != null && !volumeDragging) { volume.progress = level; volumeValue.text = "$level" }
        // Without a mute control the icon is only a picture.
        muted = session?.muted.takeIf { session?.showsMute == true }
        volumeIcon.setImageResource(if (muted == true) R.drawable.ic_zinc_mute else R.drawable.ic_zinc_volume)
        volumeIcon.isClickable = muted != null
        volumeIcon.isFocusable = muted != null
        volumeIcon.importantForAccessibility = if (muted != null) View.IMPORTANT_FOR_ACCESSIBILITY_YES else View.IMPORTANT_FOR_ACCESSIBILITY_NO
        volumeIcon.contentDescription = if (muted == true) "Unmute $device" else "Mute $device"
        phone.text = "Continue on this phone"
        show(phone, m.status.mediaUrl != null)
        switch.text = "Switch TV"
        queue.text = m.queue ?: ""
        show(queue, m.queue != null)
        sleep.text = m.sleep?.let { "Sleep timer · $it" } ?: "Sleep timer"
        show(sleep, !m.lost && m.status.state != PlaybackState.STOPPED && m.status.state != PlaybackState.IDLE)
        stream.text = "Language and quality · ${m.stream}"
        show(stream, m.stream != null && !m.lost)
        sound.text = "Sound · ${m.sound}"
        show(sound, m.sound != null && !m.lost)
    }
}
