package com.zinccast.app.ui.sheets

import android.content.Context
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.SeekBar
import com.zinccast.app.R
import com.zinccast.app.cast.Capability
import com.zinccast.app.cast.RemoteControl
import com.zinccast.app.cast.RemoteSessionState
import com.zinccast.app.cast.Standby
import com.zinccast.app.core.UrlRedaction
import com.zinccast.app.ui.kit.Zui
import com.zinccast.app.ui.kit.Zui.margins
import com.zinccast.app.ui.kit.ZType
import com.zinccast.app.ui.kit.ZincSheet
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
)

/**
 * Remote (P1 playing, P2 connecting, P3 buffering, P4 lost, P5 limited renderer, P6 finished).
 * Shows only controls the TV supports: seeking needs a reported duration; volume appears only
 * after the TV reported it, mute only on a TV with a mute control.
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
    /** The card with the picture at the place the time bar is dragged to. */
    private val preview: com.zinccast.app.player.SeekPreview? = null,
) : ZincSheet(context, "Remote") {

    private val eyebrow = Zui.text(context, ZType.EYEBROW, R.color.zinc_accent_text, "")
    private val eyebrowDot = View(context)
    private val title = Zui.text(context, ZType.TITLE_L, value = "", lines = 2)
    private val meta = Zui.text(context, ZType.META, R.color.zinc_text_secondary, "", 1)
    private val notice = Zui.vbox(context)
    private val seekBox = Zui.vbox(context)
    private val seek = SeekBar(context)
    private val tNow = Zui.text(context, ZType.META, R.color.zinc_text_secondary).apply { fontFeatureSettings = "tnum" }
    private val tEnd = Zui.text(context, ZType.META, R.color.zinc_text_secondary).apply { fontFeatureSettings = "tnum" }
    private val limited = Zui.text(context, ZType.META, R.color.zinc_text_secondary,
        "Seeking isn't available for this video on this TV.")
    private val transport = Zui.hbox(context)
    private val back10: ImageView
    private val fwd10: ImageView
    private val play: ImageView
    private val buffering = ProgressBar(context)
    private val standby = Zui.text(context, ZType.META, R.color.zinc_text_secondary, "The TV says it is on standby.")
    private val volumeLabel = Zui.text(context, ZType.META, R.color.zinc_text_secondary, "TV volume")
    private val volumeRow = Zui.hbox(context)
    private val volumeIcon = Zui.iconButton(context, R.drawable.ic_zinc_volume, "Mute", R.color.zinc_text_secondary) {
        session?.muted?.let { onMute(!it) }
    }
    private val volume = SeekBar(context)
    private val volumeValue = Zui.text(context, ZType.META, R.color.zinc_text_secondary).apply { fontFeatureSettings = "tnum"; gravity = android.view.Gravity.END }
    private val next = Zui.ghostButton(context, "", R.drawable.ic_zinc_play) { onNext() }.apply {
        maxLines = 1; ellipsize = android.text.TextUtils.TruncateAt.END
    }
    private val sleep = Zui.ghostButton(context, "Sleep timer", R.drawable.ic_zinc_clock, R.color.zinc_text_secondary) { onSleepTimer() }
    private val stream = Zui.ghostButton(context, "", R.drawable.ic_zinc_list, R.color.zinc_text_secondary) { onStream() }.apply {
        maxLines = 1; ellipsize = android.text.TextUtils.TruncateAt.END
    }
    private val sound = Zui.ghostButton(context, "", R.drawable.ic_zinc_music, R.color.zinc_text_secondary) { onSound() }
    private val subtitles = Tile("Subtitles", R.drawable.ic_zinc_subtitles) { onSubtitles() }
    private val audio = Tile("Audio", R.drawable.ic_zinc_music) { onAudio() }
    private val tracks = Zui.hbox(context)
    private val actions = Zui.hbox(context)
    private var model: RemoteModel? = null
    private var dragging = false
    private var volumeDragging = false
    private var previewsFor: String? = null
    /** Volume, mute and capabilities of the current target; null until it is known. */
    private var session: RemoteSessionState? = null

    init {
        body.addView(Zui.hbox(context).apply {
            addView(eyebrowDot, Zui.lp(Zui.dp(context, 8), Zui.dp(context, 8)).apply { marginEnd = Zui.dp(context, 8) })
            addView(eyebrow, Zui.lp(0, -2, 1f))
            accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
        })
        body.addView(title.margins(top = 6))
        body.addView(meta.margins(top = 4))
        body.addView(notice.margins(top = 12))

        preview?.let { card -> (window?.decorView as? FrameLayout)?.let(card::attachTo) }
        seek.max = 1000
        tint(seek)
        seek.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(s: SeekBar, p: Int, fromUser: Boolean) {
                if (!fromUser) return
                val ms = (model?.status?.durationMs?.toLong() ?: return) * p / 1000
                tNow.text = Zui.formatTime(ms)
                if (dragging) preview?.show(ms, s, p / 1000f)
            }
            override fun onStartTrackingTouch(s: SeekBar) { dragging = true }
            override fun onStopTrackingTouch(s: SeekBar) {
                dragging = false
                preview?.hide()
                val d = model?.status?.durationMs?.toLong() ?: return
                onSeek(d * s.progress / 1000)
            }
        })
        seek.contentDescription = "Playback position"
        seek.setPadding(Zui.dp(context, 10), 0, Zui.dp(context, 10), 0)
        seekBox.addView(seek, Zui.lp(h = Zui.dp(context, 48)))
        seekBox.addView(Zui.hbox(context).apply { addView(tNow); addView(Zui.flex(context)); addView(tEnd) }, Zui.lp().apply {
            marginStart = Zui.dp(context, 10); marginEnd = Zui.dp(context, 10)
        })
        body.addView(seekBox.margins(top = 12))
        body.addView(limited.margins(top = 16))

        transport.gravity = Gravity.CENTER
        back10 = Zui.iconButton(context, R.drawable.ic_zinc_back10, "Back 10 seconds", R.color.zinc_text_primary) { skip(-10_000) }.apply {
            background = Zui.surface(context, R.color.zinc_surface_control, 28f, R.color.zinc_line_field)
            layoutParams = Zui.lp(Zui.dp(context, 56), Zui.dp(context, 56)); val p = Zui.dp(context, 16); setPadding(p, p, p, p)
        }
        fwd10 = Zui.iconButton(context, R.drawable.ic_zinc_fwd10, "Forward 10 seconds", R.color.zinc_text_primary) { skip(10_000) }.apply {
            background = Zui.surface(context, R.color.zinc_surface_control, 28f, R.color.zinc_line_field)
            layoutParams = Zui.lp(Zui.dp(context, 56), Zui.dp(context, 56)); val p = Zui.dp(context, 16); setPadding(p, p, p, p)
        }
        play = ImageView(context).apply {
            background = Zui.cta(context, 36f)
            setImageResource(R.drawable.ic_zinc_pause)
            imageTintList = android.content.res.ColorStateList.valueOf(context.getColor(R.color.zinc_text_on_accent))
            val p = Zui.dp(context, 22); setPadding(p, p, p, p)
            Zui.pressable(this, 36f)
            setOnClickListener { if (model?.status?.state == PlaybackState.PLAYING) onPause() else onPlay() }
        }
        buffering.indeterminateTintList = android.content.res.ColorStateList.valueOf(context.getColor(R.color.zinc_text_on_accent))
        val playFrame = FrameLayout(context).apply {
            addView(play, FrameLayout.LayoutParams(Zui.dp(context, 72), Zui.dp(context, 72)))
            addView(buffering, FrameLayout.LayoutParams(Zui.dp(context, 28), Zui.dp(context, 28), Gravity.CENTER))
        }
        transport.addView(back10)
        transport.addView(playFrame, Zui.lp(Zui.dp(context, 72), Zui.dp(context, 72)).apply { marginStart = Zui.dp(context, 28); marginEnd = Zui.dp(context, 28) })
        transport.addView(fwd10)
        body.addView(transport.margins(top = 20))

        standby.visibility = View.GONE
        body.addView(standby.margins(top = 12))
        volumeLabel.visibility = View.GONE
        volumeRow.visibility = View.GONE
        volume.max = 100
        tint(volume)
        volume.contentDescription = "TV volume"
        volume.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(s: SeekBar, p: Int, fromUser: Boolean) { volumeValue.text = "$p" }
            override fun onStartTrackingTouch(s: SeekBar) { volumeDragging = true }
            override fun onStopTrackingTouch(s: SeekBar) { volumeDragging = false; onVolume(s.progress) } // one SetVolume per gesture
        })
        // Volume capsule: only after the target reported a volume (bindSession).
        volumeRow.background = Zui.surface(context, R.color.zinc_surface_control, 26f, R.color.zinc_line_field)
        volumeRow.setPadding(Zui.dp(context, 4), 0, Zui.dp(context, 16), 0)
        volumeRow.minimumHeight = Zui.dp(context, 52)
        volumeRow.addView(volumeIcon)
        volumeRow.addView(volume, Zui.lp(0, Zui.dp(context, 48), 1f))
        volumeRow.addView(volumeValue, Zui.lp(Zui.dp(context, 30), -2))
        body.addView(volumeLabel.margins(top = 24))
        body.addView(volumeRow.margins(top = 6))
        showMuteButton(null, "the TV")

        tracks.addView(subtitles.view, Zui.lp(0, -2, 1f))
        tracks.addView(audio.view, Zui.lp(0, -2, 1f))
        body.addView(tracks.margins(top = 8))
        body.addView(next, Zui.lp(-1, Zui.dp(context, 48)).apply { topMargin = Zui.dp(context, 12) })
        for (b in listOf(stream, sound)) body.addView(b, Zui.lp(-1, Zui.dp(context, 48)).apply { topMargin = Zui.dp(context, 4) })
        body.addView(sleep, Zui.lp(-1, Zui.dp(context, 48)).apply { topMargin = Zui.dp(context, 4) })
        actions.addView(Zui.secondaryButton(context, "Switch TV", R.drawable.ic_zinc_tv) { dismiss(); onSwitchTv() }, Zui.lp(0, Zui.dp(context, 48), 1f))
        actions.addView(Zui.secondaryButton(context, "Stop casting", R.drawable.ic_zinc_stop) { dismiss(); onStopCasting() }.apply {
            setTextColor(context.getColor(R.color.zinc_status_danger))
            compoundDrawablesRelative[0]?.setTint(context.getColor(R.color.zinc_status_danger))
            contentDescription = "Stop casting. You can undo for 5 seconds"
        }, Zui.lp(0, Zui.dp(context, 48), 1f).apply { marginStart = Zui.dp(context, 8) })
        body.addView(actions.margins(top = 16))
    }

    override fun onDismissed() { preview?.release() }

    private fun tint(s: SeekBar) {
        val accent = android.content.res.ColorStateList.valueOf(context.getColor(R.color.zinc_accent))
        s.progressTintList = accent; s.thumbTintList = accent
        s.progressBackgroundTintList = android.content.res.ColorStateList.valueOf(context.getColor(R.color.zinc_track))
    }

    /** A button that says what it is for and what is set now, in the look of the volume capsule. */
    private inner class Tile(private val label: String, icon: Int, onTap: () -> Unit) {
        private val value = Zui.text(context, ZType.LABEL, lines = 1)
        val view: LinearLayout = Zui.hbox(context).apply {
            background = Zui.surface(context, R.color.zinc_surface_control, 26f, R.color.zinc_line_field)
            minimumHeight = Zui.dp(context, 52)
            setPadding(Zui.dp(context, 16), Zui.dp(context, 6), Zui.dp(context, 14), Zui.dp(context, 6))
            addView(Zui.icon(context, icon, 20, R.color.zinc_text_secondary).apply { (layoutParams as LinearLayout.LayoutParams).marginEnd = Zui.dp(context, 12) })
            addView(Zui.vbox(context).apply {
                addView(Zui.text(context, ZType.META, R.color.zinc_text_secondary, label, 1))
                addView(value)
            }, Zui.lp(0, -2, 1f))
            Zui.pressable(this, 26f)
            setOnClickListener { onTap() }
        }

        fun show(now: String?) {
            view.visibility = if (now == null) View.GONE else View.VISIBLE
            value.text = now
            view.contentDescription = "$label: $now. Change"
        }
    }

    private fun skip(delta: Long) {
        if ((model?.status?.durationMs?.toLong() ?: 0L) > 0) onSkip(delta)
    }

    private fun showVolume(label: String, level: Int?) {
        volumeLabel.text = label
        volume.contentDescription = label
        val visible = if (level == null) View.GONE else View.VISIBLE
        volumeLabel.visibility = visible
        volumeRow.visibility = visible
        if (level != null && !volumeDragging) { volume.progress = level; volumeValue.text = "$level" }
    }

    /** With [muted] null the icon is only a picture (no mute control for this TV). */
    private fun showMuteButton(muted: Boolean?, device: String) {
        volumeIcon.setImageResource(if (muted == true) R.drawable.ic_zinc_mute else R.drawable.ic_zinc_volume)
        volumeIcon.isClickable = muted != null
        volumeIcon.isFocusable = muted != null
        volumeIcon.importantForAccessibility = if (muted != null) View.IMPORTANT_FOR_ACCESSIBILITY_YES else View.IMPORTANT_FOR_ACCESSIBILITY_NO
        volumeIcon.contentDescription = if (muted == true) "Unmute $device" else "Mute $device"
    }

    /** The Chromecast's own volume, mute and standby. */
    fun bindCast(state: RemoteSessionState) = bindSession(state, "Cast volume", "the Chromecast")

    /** A DLNA TV's own volume and mute. */
    fun bindTv(state: RemoteSessionState) = bindSession(state, "TV volume", "the TV")

    /** The device is gone: nothing it reported still holds. */
    fun clearSession() = bindSession(null, "TV volume", "the TV")

    private fun bindSession(state: RemoteSessionState?, label: String, device: String) {
        session = state
        showVolume(label, state?.volumePercent.takeIf { state?.showsVolume == true })
        showMuteButton(state?.muted.takeIf { state?.showsMute == true }, device)
        if (state != null) {
            volumeValue.alpha = if (RemoteControl.VOLUME in state.pending) 0.5f else 1f
            volumeIcon.alpha = if (RemoteControl.MUTE in state.pending) 0.5f else 1f
            play.alpha = if (RemoteControl.PLAY_PAUSE in state.pending) 0.6f else 1f
        }
        standby.visibility = if (state?.standby == Standby.STANDBY) View.VISIBLE else View.GONE
        model?.let(::bind)
    }

    fun bind(m: RemoteModel) {
        model = m
        val st = m.status
        if (st.mediaUrl != previewsFor && (st.durationMs ?: 0uL) > 0uL) { previewsFor = st.mediaUrl; body.post { preview?.prepare() } }
        titleView.text = m.tv
        title.text = st.mediaTitle ?: st.mediaUrl?.let { com.zinccast.app.core.Input.mediaTitle(it) } ?: "Nothing playing"
        meta.text = st.mediaUrl?.let {
            val source = if (m.fromPhone) "From this phone" else UrlRedaction.playlistLabel(it)
            "$source · ${com.zinccast.app.core.Input.mediaKind(it)}"
        } ?: ""
        notice.removeAllViews()
        subtitles.show(m.subtitles.takeIf { !m.lost })
        audio.show(m.audio.takeIf { !m.lost })
        (audio.view.layoutParams as LinearLayout.LayoutParams).marginStart = if (m.subtitles != null) Zui.dp(context, 8) else 0
        if (m.changing != null) {
            // The TV starts the video anew: for a moment it reports nothing worth showing.
            eyebrow.text = "${m.changing}…"
            eyebrow.setTextColor(context.getColor(R.color.zinc_text_secondary))
            eyebrowDot.background = Zui.rounded(context, eyebrow.currentTextColor, 4f)
            limited.visibility = View.GONE
            transport.visibility = View.VISIBLE
            this.buffering.visibility = View.VISIBLE
            play.imageAlpha = 0
            play.contentDescription = "Loading"
            return
        }
        val buffering = st.state == PlaybackState.LOADING || st.rawTransportState == "TRANSITIONING"
        val finished = !m.lost && (st.state == PlaybackState.STOPPED || st.state == PlaybackState.IDLE)
        eyebrow.setTextColor(context.getColor(R.color.zinc_accent_text))
        eyebrow.text = when {
            m.lost -> "Connection lost · ${m.tv}"
            buffering -> "Buffering on ${m.tv}…"
            finished -> "Finished on ${m.tv}"
            st.state == PlaybackState.PAUSED -> "Paused on ${m.tv}"
            st.state == PlaybackState.UNKNOWN -> "Waiting for ${m.tv}…"
            else -> "Playing on ${m.tv}"
        }
        if (m.lost || st.state == PlaybackState.PAUSED) eyebrow.setTextColor(context.getColor(R.color.zinc_status_warning))
        if (finished || buffering || st.state == PlaybackState.UNKNOWN) eyebrow.setTextColor(context.getColor(R.color.zinc_text_secondary))
        eyebrowDot.background = Zui.rounded(context, eyebrow.currentTextColor, 4f)
        val url = st.mediaUrl
        when {
            m.lost -> {
                notice(R.drawable.ic_zinc_wifioff, "${m.tv} stopped responding. Zinc Cast keeps trying for ten minutes. Is the TV switched on and on this Wi-Fi?", R.color.zinc_status_warning)
                noticeActions("Try now" to { onReconnect() }, url?.let { "Continue on this phone" to { dismiss(); onPhone(it, st.mediaTitle) } })
            }
            m.stalled -> {
                notice(R.drawable.ic_zinc_warn, "${m.tv} has been buffering for a while. It may not support this video.", R.color.zinc_status_warning)
                noticeActions("Try again" to { onReplay() }, url?.let { "Play on this phone" to { dismiss(); onPhone(it, st.mediaTitle) } })
            }
            finished && url != null -> noticeActions("Play again" to { onReplay() }, null)
        }
        m.note?.let { notice(R.drawable.ic_zinc_info, it, R.color.zinc_text_secondary) }
        st.lastError?.let { if (!m.lost) notice(R.drawable.ic_zinc_alert, UrlRedaction.scrub(it.message), R.color.zinc_status_danger) }

        val dur = st.durationMs?.toLong() ?: 0L
        val seekable = dur > 0 && !finished && !m.lost && session?.seekControl != Capability.UNAVAILABLE
        seekBox.visibility = if (seekable) View.VISIBLE else View.GONE
        limited.visibility = if (!seekable && !finished && !m.lost && !buffering) View.VISIBLE else View.GONE
        back10.visibility = if (seekable) View.VISIBLE else View.INVISIBLE
        fwd10.visibility = if (seekable) View.VISIBLE else View.INVISIBLE
        if (seekable) showPosition(st.positionMs.toLong())
        next.visibility = if (m.next != null && !m.lost) View.VISIBLE else View.GONE
        next.text = "Next: ${m.next}"
        next.contentDescription = "Play next in the queue: ${m.next}"
        stream.visibility = if (m.stream != null && !m.lost) View.VISIBLE else View.GONE
        stream.text = "Language and quality · ${m.stream}"
        sound.visibility = if (m.sound != null && !m.lost) View.VISIBLE else View.GONE
        sound.text = "Sound · ${m.sound}"
        sleep.visibility = if (finished || m.lost) View.GONE else View.VISIBLE
        sleep.text = m.sleep?.let { "Sleep timer · $it" } ?: "Sleep timer"
        transport.visibility = if (finished || m.lost) View.GONE else View.VISIBLE
        this.buffering.visibility = if (buffering) View.VISIBLE else View.GONE
        play.setImageResource(if (st.state == PlaybackState.PLAYING) R.drawable.ic_zinc_pause else R.drawable.ic_zinc_play)
        play.imageAlpha = if (buffering) 0 else 255
        play.contentDescription = if (buffering) "Loading" else if (st.state == PlaybackState.PLAYING) "Pause" else "Play"
    }

    /** The place in the video, also between two answers of the TV. */
    fun showPosition(ms: Long) {
        val dur = model?.status?.durationMs?.toLong()?.takeIf { it > 0 } ?: return
        if (dragging || model?.changing != null) return
        seek.progress = ((ms.toDouble() / dur) * 1000).toInt().coerceIn(0, 1000)
        tNow.text = Zui.formatTime(ms)
        val left = (dur - ms).coerceAtLeast(0)
        tEnd.text = "−" + Zui.formatTime(left)
        tEnd.contentDescription = "${Zui.formatTime(left)} remaining of ${Zui.formatTime(dur)}"
    }

    private fun notice(icon: Int, text: String, color: Int) {
        notice.addView(Zui.hbox(context).apply {
            background = Zui.surface(context, R.color.zinc_surface_raised, Zui.R_LG)
            setPadding(Zui.dp(context, 14), Zui.dp(context, 12), Zui.dp(context, 14), Zui.dp(context, 12))
            gravity = Gravity.TOP
            addView(Zui.icon(context, icon, 18, color).apply { (layoutParams as LinearLayout.LayoutParams).marginEnd = Zui.dp(context, 10) })
            addView(Zui.text(context, ZType.BODY, R.color.zinc_text_primary, text), Zui.lp(0, -2, 1f))
            accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
        }, Zui.lp().apply { bottomMargin = Zui.dp(context, 8) })
    }

    private fun noticeActions(primary: Pair<String, () -> Unit>, secondary: Pair<String, () -> Unit>?) {
        notice.addView(Zui.hbox(context).apply {
            addView(Zui.primaryButton(context, primary.first) { primary.second() }, Zui.lp(-2, Zui.dp(context, 48)))
            secondary?.let { s -> addView(Zui.secondaryButton(context, s.first, R.drawable.ic_zinc_phone) { s.second() }, Zui.lp(-2, Zui.dp(context, 48)).apply { marginStart = Zui.dp(context, 8) }) }
        })
    }
}
