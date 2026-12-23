package com.zinccast.app.player

import android.content.Context
import android.graphics.SurfaceTexture
import android.view.Gravity
import android.view.Surface
import android.view.TextureView
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.VideoSize
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.SeekParameters
import com.zinccast.app.R
import com.zinccast.app.ui.kit.ZType
import com.zinccast.app.ui.kit.Zui
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * Which place to show next while the time bar is dragged. A finger passes hundreds of places a
 * second, a decoder shows a few: only the newest wanted place is looked up, and only when the one
 * before it has been shown (or took too long).
 */
class PreviewQueue(private val now: () -> Long, private val limitMs: Long = 2_500) {
    private var wanted: Long? = null
    private var asked: Long? = null
    private var askedAt = 0L

    /** The finger is at [positionMs]; returns the place to look up now, if any. */
    fun want(positionMs: Long): Long? {
        val place = positionMs / STEP_MS * STEP_MS
        if (place == asked) { wanted = null; return null }
        wanted = place
        return next()
    }

    /** The picture asked for is there; returns the next place, if the finger moved on. */
    fun shown(): Long? { askedAt = Long.MIN_VALUE / 2; return next() }

    fun reset() { wanted = null; asked = null; askedAt = Long.MIN_VALUE / 2 }

    init { reset() }

    private fun next(): Long? {
        val w = wanted ?: return null
        if (now() - askedAt < limitMs) return null
        wanted = null; asked = w; askedAt = now()
        return w
    }

    companion object { const val STEP_MS = 1_000L }
}

/**
 * The picture at the place the time bar is dragged to, in a small card above the finger. It comes
 * from a second, silent player that opens the same video in its smallest version and stands still;
 * so it works for whatever the player itself can open, from a file or a site. Where it can't (sound
 * only, a phone with a single decoder, a video that only the TV can reach) the card shows the time
 * and says that there is no preview.
 *
 * The second player exists only around a drag: it is made on the first one and given up
 * [KEEP_MS] after the last.
 */
@OptIn(UnstableApi::class)
class SeekPreview(
    context: Context,
    private val scope: CoroutineScope,
    /** What plays now; null if there is nothing to look at. */
    private val source: () -> PlaybackRequest?,
) : LinearLayout(context) {
    private val picture = TextureView(context)
    private val frame = FrameLayout(context)
    /** Hides the last picture until there is a new one. */
    private val cover = View(context).apply { setBackgroundColor(android.graphics.Color.BLACK) }
    private val time = Zui.text(context, ZType.LABEL, R.color.zinc_on_media, "").apply { fontFeatureSettings = "tnum" }
    private val note = Zui.text(context, ZType.META, R.color.zinc_on_media, "No preview for this video")
    private val queue = PreviewQueue(android.os.SystemClock::elapsedRealtime)
    private val headers = ZincPlayers.HeaderHolder()

    private var player: ExoPlayer? = null
    private var opened: PlaybackRequest? = null
    private var failed = false
    private var surface: Surface? = null
    private var opening: Job? = null
    private var giveUp: Job? = null

    /** A picture of the current drag is on the card (tests). */
    var hasPicture = false; private set

    init {
        orientation = VERTICAL
        gravity = Gravity.CENTER_HORIZONTAL
        background = Zui.surface(context, R.color.zinc_media_scrim, Zui.R_MD, R.color.zinc_line_field)
        val pad = Zui.dp(context, 4)
        setPadding(pad, pad, pad, pad)
        elevation = Zui.dpf(context, 8f)
        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS // the bar says the time
        frame.outlineProvider = object : android.view.ViewOutlineProvider() {
            override fun getOutline(v: View, o: android.graphics.Outline) =
                o.setRoundRect(0, 0, v.width, v.height, Zui.dpf(context, Zui.R_SM))
        }
        frame.clipToOutline = true
        frame.addView(picture, FrameLayout.LayoutParams(-1, -1))
        frame.addView(cover, FrameLayout.LayoutParams(-1, -1))
        addView(frame, LayoutParams(Zui.dp(context, WIDTH), Zui.dp(context, WIDTH * 9 / 16)))
        listOf(note, time).forEach {
            (it as TextView).gravity = Gravity.CENTER
            it.setPadding(Zui.dp(context, 8), Zui.dp(context, 2), Zui.dp(context, 8), Zui.dp(context, 2))
            addView(it, LayoutParams(-2, -2))
        }
        picture.surfaceTextureListener = object : TextureView.SurfaceTextureListener {
            override fun onSurfaceTextureAvailable(s: SurfaceTexture, w: Int, h: Int) {
                surface = Surface(s)
                player?.setVideoSurface(surface)
            }
            override fun onSurfaceTextureSizeChanged(s: SurfaceTexture, w: Int, h: Int) = Unit
            override fun onSurfaceTextureDestroyed(s: SurfaceTexture): Boolean {
                player?.setVideoSurface(null)
                surface?.release(); surface = null
                return true
            }
            override fun onSurfaceTextureUpdated(s: SurfaceTexture) {
                if (player == null) return
                hasPicture = true
                showCard()
                queue.shown()?.let(::lookUp)
            }
        }
        visibility = View.GONE
    }

    /** Adds the card to [host], over everything in it. */
    fun attachTo(host: FrameLayout) {
        host.addView(this, FrameLayout.LayoutParams(-2, -2, Gravity.TOP or Gravity.START))
    }

    /** The finger is at [positionMs], [fraction] of the way along [bar]; the card stands above [above]. */
    fun show(positionMs: Long, bar: View, fraction: Float, above: View = bar) {
        giveUp?.cancel()
        time.text = Zui.formatTime(positionMs)
        val request = source()
        if (request == null || request.url != opened?.url) open(request)
        showCard()
        visibility = View.VISIBLE
        if (!failed) queue.want(positionMs)?.let(::lookUp)
        place(bar, fraction, above)
    }

    /** The finger was lifted. */
    fun hide() {
        visibility = View.GONE
        hasPicture = false
        queue.reset()
        giveUp?.cancel()
        giveUp = scope.launch { delay(KEEP_MS); release() }
    }

    fun release() {
        opening?.cancel(); giveUp?.cancel()
        player?.release(); player = null
        opened = null
        failed = false
        hasPicture = false
        queue.reset()
    }

    private fun showCard() {
        cover.visibility = if (hasPicture) View.GONE else View.VISIBLE
        frame.visibility = if (failed) View.GONE else View.VISIBLE
        note.visibility = if (failed) View.VISIBLE else View.GONE
    }

    private fun lookUp(positionMs: Long) { player?.seekTo(positionMs) }

    private fun open(request: PlaybackRequest?) {
        release()
        opened = request
        failed = request == null
        if (request == null) return
        headers.headers = request.headers
        headers.picked.set(request.url)
        val p = ZincPlayers.build(context, ZincPlayers.Options(handleAudioFocus = false), headers, configure = {
            // One picture at a time: don't load minutes of video for it.
            setLoadControl(DefaultLoadControl.Builder().setBufferDurationsMs(1_000, 1_000, 100, 100).build())
        })
        player = p
        p.setSeekParameters(SeekParameters.CLOSEST_SYNC)
        p.volume = 0f
        p.trackSelectionParameters = p.trackSelectionParameters.buildUpon()
            .setTrackTypeDisabled(C.TRACK_TYPE_AUDIO, true)
            .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, true)
            .setMaxVideoSize(640, 360)
            .build()
        p.addListener(object : Player.Listener {
            override fun onPlayerError(error: PlaybackException) = fail(p)
            override fun onTracksChanged(tracks: androidx.media3.common.Tracks) {
                if (!tracks.isEmpty && !tracks.isTypeSupported(C.TRACK_TYPE_VIDEO)) fail(p)
            }
            override fun onVideoSizeChanged(size: VideoSize) = fit(size)
        })
        p.setVideoSurface(surface)
        opening = scope.launch {
            try {
                p.setMediaItem(ZincPlayers.prepareItem(context, request.copy(subtitles = emptyList())), /* resetPosition = */ false)
                p.prepare()
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                fail(p)
            }
        }
    }

    private fun fail(p: ExoPlayer) {
        if (p !== player) return
        failed = true
        hasPicture = false
        player = null
        p.release()
        showCard()
    }

    private fun fit(size: VideoSize) {
        if (size.width <= 0 || size.height <= 0) return
        val ratio = size.width * size.pixelWidthHeightRatio / size.height
        val long = Zui.dp(context, WIDTH)
        val (w, h) = if (ratio >= 1f) long to (long / ratio).toInt() else (long * 0.75f * ratio).toInt() to (long * 0.75f).toInt()
        val lp = frame.layoutParams
        if (lp.width != w || lp.height != h) { lp.width = w; lp.height = h; frame.layoutParams = lp }
    }

    private fun place(bar: View, fraction: Float, above: View) {
        val host = parent as? ViewGroup ?: return
        measure(MeasureSpec.UNSPECIFIED, MeasureSpec.UNSPECIFIED)
        val at = IntArray(2); val origin = IntArray(2)
        host.getLocationInWindow(origin)
        bar.getLocationInWindow(at)
        val inner = (bar.width - bar.paddingLeft - bar.paddingRight).coerceAtLeast(0)
        val x = at[0] - origin[0] + bar.paddingLeft + inner * fraction.coerceIn(0f, 1f) - measuredWidth / 2f
        above.getLocationInWindow(at)
        val y = at[1] - origin[1] - measuredHeight - Zui.dpf(context, 8f)
        val edge = Zui.dpf(context, 8f)
        translationX = x.coerceIn(edge, (host.width - measuredWidth - edge).coerceAtLeast(edge))
        translationY = y.coerceAtLeast(edge)
    }

    private companion object {
        const val WIDTH = 168
        const val KEEP_MS = 10_000L
    }
}
