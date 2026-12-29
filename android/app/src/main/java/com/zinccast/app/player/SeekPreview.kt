package com.zinccast.app.player

import android.content.Context
import android.graphics.Bitmap
import android.graphics.SurfaceTexture
import android.os.SystemClock
import android.util.Log
import android.view.Gravity
import android.view.Surface
import android.view.TextureView
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ImageView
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
import java.lang.ref.SoftReference
import kotlin.math.abs

/**
 * Which place to show next while the time bar is dragged. A finger passes hundreds of places a
 * second, a decoder shows a few dozen: only the newest wanted place is looked up, and only when the
 * one before it has been shown (or took too long). While nobody waits, places can be looked up ahead.
 */
class PreviewQueue(private val now: () -> Long, private val limitMs: Long = 2_500) {
    private var wanted: Long? = null
    private var asked: Long? = null
    private var askedAt = 0L
    /** The place asked for is one that nobody waits for: a wanted one doesn't wait for it either. */
    private var isAhead = false

    /** The finger is at [positionMs]; returns the place to look up now, if any. */
    fun want(positionMs: Long): Long? {
        val place = positionMs / STEP_MS * STEP_MS
        if (place == asked && !isAhead) { wanted = null; return null }
        wanted = place
        return next()
    }

    /** The picture asked for is there; returns the next place, if the finger moved on. */
    fun shown(): Long? { askedAt = Long.MIN_VALUE / 2; return next() }

    /** Looks up [positionMs] ahead; false if something else is on its way. */
    fun ahead(positionMs: Long): Boolean {
        if (wanted != null || now() - askedAt < limitMs) return false
        asked = positionMs; askedAt = now(); isAhead = true
        return true
    }

    fun reset() { wanted = null; asked = null; askedAt = Long.MIN_VALUE / 2; isAhead = false }

    init { reset() }

    private fun next(): Long? {
        val w = wanted ?: return null
        if (!isAhead && now() - askedAt < limitMs) return null
        wanted = null; asked = w; askedAt = now(); isAhead = false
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
 * Every picture it shows is kept small in a [PictureStrip], so the nearest one is there at once and
 * the exact one follows. Of a video on this phone some are fetched ahead, all over the film
 * ([prepare]); not of a website's, which would cost data.
 *
 * The second player exists only around a drag: it is made on the first one, or by [prepare], and
 * given up a moment after the last.
 */
@OptIn(UnstableApi::class)
class SeekPreview(
    context: Context,
    private val scope: CoroutineScope,
    /** What plays now; null if there is nothing to look at. */
    private val source: () -> PlaybackRequest?,
) : LinearLayout(context) {
    private val picture = TextureView(context)
    /** A kept picture, over [picture] while that shows another place. */
    private val still = ImageView(context).apply { scaleType = ImageView.ScaleType.FIT_XY; visibility = View.GONE }
    private val frame = FrameLayout(context)
    /** Hides the last picture until there is a new one. */
    private val cover = View(context).apply { setBackgroundColor(android.graphics.Color.BLACK) }
    private val time = Zui.text(context, ZType.LABEL, R.color.zinc_on_media, "").apply { fontFeatureSettings = "tnum" }
    private val note = Zui.text(context, ZType.META, R.color.zinc_on_media, "No preview for this video")
    private val queue = PreviewQueue(SystemClock::elapsedRealtime)
    private val headers = ZincPlayers.HeaderHolder()

    private var player: ExoPlayer? = null
    private var opened: PlaybackRequest? = null
    private var strip = PictureStrip<Bitmap>(KEPT)
    /** Places whose picture was looked up already (the finger's, to the second). */
    private val seen = HashSet<Long>()
    private var asking: Long? = null
    private var askedNs = 0L
    private var failed = false
    private var surface: Surface? = null
    private var opening: Job? = null
    private var giveUp: Job? = null
    private var watch: Job? = null
    /** How often this video's player had to begin anew. */
    private var anew = 0

    /** Where the finger is, or was last. */
    private var fingerMs = 0L
    /** Where the picture in [picture] is from. */
    private var liveMs: Long? = null
    /** What the second player shows: the time each frame is drawn at, and its place. Written on its thread. */
    private val frames = LongArray(8)
    private var ahead: ArrayDeque<Long>? = null
    /** Nobody drags: the card is there, but can't be seen, because a picture is only drawn in one that is. */
    private var quiet = false

    /** A picture of this video is on the card (tests). */
    var hasPicture = false; private set
    /** How many pictures there are to show at once (tests). */
    val kept: Int get() = strip.size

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
        frame.addView(still, FrameLayout.LayoutParams(-1, -1))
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
            override fun onSurfaceTextureUpdated(s: SurfaceTexture) = drawn(s)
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
        fingerMs = positionMs
        time.text = Zui.formatTime(positionMs)
        val request = source()
        if (request == null || request.url != opened?.url || (player == null && !failed)) open(request)
        beSeen(true)
        choose()
        visibility = View.VISIBLE
        if (!failed) {
            if (positionMs / PreviewQueue.STEP_MS !in seen) queue.want(positionMs)?.let(::lookUp)
            else fetchAhead()
        }
        place(bar, fraction, above)
    }

    /** The finger was lifted. */
    fun hide() {
        visibility = View.GONE
        watch?.cancel()
        queue.reset()
        giveUpLater()
    }

    /**
     * Someone may drag soon: opens a video on this phone and fetches pictures from all over it, unseen.
     * Does nothing for a website's video, and nothing twice.
     */
    fun prepare() {
        val request = source() ?: return
        if (visibility == View.VISIBLE || !PlayerLinks.isPhoneFile(request.url)) return
        if (request.url != opened?.url || player == null) {
            if (failed && request.url == opened?.url) return
            open(request)
        }
        if (failed || ahead?.isEmpty() == true) return
        giveUp?.cancel()
        beSeen(false)
        visibility = View.VISIBLE
        fetchAhead()
        giveUpLater(LONGEST_AHEAD_MS)
    }

    /** The screen goes away. The pictures are kept for the next one that shows this video. */
    fun release() {
        closePlayer()
        opened?.let { if (strip.size > 0) last = SoftReference(it.url to strip) }
        strip = PictureStrip(KEPT)
        opened = null
        failed = false
        hasPicture = false
        visibility = View.GONE
    }

    private fun closePlayer() {
        opening?.cancel(); giveUp?.cancel(); watch?.cancel()
        player?.release(); player = null
        liveMs = null
        asking = null
        queue.reset()
    }

    private fun giveUpLater(after: Long = if (opened?.url?.let(PlayerLinks::isPhoneFile) == true) KEEP_MS else KEEP_SITE_MS) {
        giveUp?.cancel()
        giveUp = scope.launch {
            delay(after)
            if (quiet) visibility = View.GONE
            giveUp = null
            closePlayer()
        }
    }

    private fun beSeen(on: Boolean) {
        quiet = !on
        alpha = if (on) 1f else UNSEEN
        time.visibility = if (on) View.VISIBLE else View.GONE
    }

    // ------------------------------------------------------------------ pictures

    private fun drawn(s: SurfaceTexture) {
        if (player == null) return
        // First the picture: only that makes the texture take the new frame, whose time is asked for next.
        val shot = copy()
        val time = s.timestamp
        val known = placeOf(time)
        val at = known ?: player?.currentPosition ?: 0
        liveMs = at
        if (shot != null && !strip.has(at, SAME_MS)) strip.put(at, shot)
        // A late picture of the place before is no answer: the one asked for is still on its way.
        if (known != null && time < askedNs) { choose(); return }
        watch?.cancel()
        asking?.let { if (seen.size > SEEN_MOST) seen.clear(); seen += it }
        asking = null
        choose()
        queue.shown()?.let(::lookUp) ?: fetchAhead()
    }

    /** Where the frame that is drawn at [time] is from, if that is known. */
    private fun placeOf(time: Long): Long? {
        synchronized(frames) {
            for (i in frames.indices step 2) if (frames[i] == time && time != 0L) return frames[i + 1] / 1_000
        }
        return null
    }

    private fun copy(): Bitmap? {
        if (picture.width <= 0 || picture.height <= 0) return null
        val small = minOf(1f, MOST_WIDTH.toFloat() / maxOf(picture.width, picture.height))
        val b = Bitmap.createBitmap((picture.width * small).toInt().coerceAtLeast(1), (picture.height * small).toInt().coerceAtLeast(1), Bitmap.Config.RGB_565)
        return picture.getBitmap(b)
    }

    /** Shows the picture that is nearest to the finger. */
    private fun choose() {
        val near = strip.near(fingerMs)
        val live = liveMs
        if (near == null || (live != null && abs(live - fingerMs) <= abs(near.first - fingerMs))) still.visibility = View.GONE
        else { still.setImageBitmap(near.second); still.visibility = View.VISIBLE }
        hasPicture = near != null || live != null
        val none = failed && !hasPicture
        cover.visibility = if (hasPicture) View.GONE else View.VISIBLE
        frame.visibility = if (none) View.GONE else View.VISIBLE
        note.visibility = if (none && !quiet) View.VISIBLE else View.GONE
    }

    private fun lookUp(positionMs: Long) {
        asking = positionMs / PreviewQueue.STEP_MS
        askedNs = System.nanoTime()
        player?.seekTo(positionMs)
        if (watch?.isActive != true) watch = scope.launch { helpIfNoneComes() }
    }

    /** Some decoders swallow a picture now and then: asks once more, and at last begins anew. */
    private suspend fun helpIfNoneComes() {
        val since = SystemClock.elapsedRealtime()
        fun waited() = SystemClock.elapsedRealtime() - since
        val p = player ?: return
        delay(1_500)
        while (p === player && p.playbackState != Player.STATE_READY && waited() < STUCK_MS) delay(250)
        if (p !== player) return
        Log.i(TAG, "no picture after ${waited()} ms, state ${p.playbackState}")
        // While scrubbing, a place is only looked up once the one before it was shown.
        p.setScrubbingModeEnabled(false)
        p.seekTo(fingerMs)
        p.setScrubbingModeEnabled(true)
        delay(3_000)
        while (p === player && p.playbackState != Player.STATE_READY && waited() < 2 * STUCK_MS) delay(250)
        if (p !== player || anew >= 2) return
        anew++
        Log.i(TAG, "no picture after ${waited()} ms: a new player")
        val request = opened
        closePlayer()
        open(request)
        queue.want(fingerMs)?.let(::lookUp)
    }

    /** With nothing else to do: the next place of a phone film that has no picture yet. */
    private fun fetchAhead() {
        val p = player ?: return
        if (failed || opened?.url?.let(PlayerLinks::isPhoneFile) != true) return
        val length = p.duration.takeIf { it > 0 } ?: return
        val places = ahead ?: ArrayDeque(PictureStrip.plan(length, AHEAD, APART_MS)).also { ahead = it }
        val apart = maxOf(length / AHEAD / 4, SAME_MS)
        while (places.isNotEmpty() && strip.has(places.first(), apart)) places.removeFirst()
        val next = places.firstOrNull()
        if (next == null) {
            if (quiet && visibility == View.VISIBLE) { visibility = View.GONE; giveUpLater() }
            return
        }
        if (!queue.ahead(next)) return
        places.removeFirst()
        asking = null
        askedNs = System.nanoTime()
        // The picture at the finger stays while [picture] turns to another place.
        strip.near(fingerMs)?.let { still.setImageBitmap(it.second); still.visibility = View.VISIBLE }
        p.seekTo(next)
    }

    // ------------------------------------------------------------------ the second player

    private fun open(request: PlaybackRequest?) {
        closePlayer()
        if (request?.url != opened?.url) {
            strip = last?.get()?.takeIf { it.first == request?.url }?.second ?: PictureStrip(KEPT)
            seen.clear()
            ahead = null
            anew = 0
        }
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
        // Made for this: the decoder isn't started anew for every place.
        p.setScrubbingModeEnabled(true)
        p.setVideoFrameMetadataListener { placeUs, drawnAtNs, _, _ ->
            synchronized(frames) {
                frames.copyInto(frames, 2, 0, frames.size - 2)
                frames[0] = drawnAtNs; frames[1] = placeUs
            }
        }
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
        liveMs = null
        player = null
        p.release()
        choose()
        if (quiet) visibility = View.GONE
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
        const val TAG = "ZincPreview"
        const val WIDTH = 168
        const val STUCK_MS = 9_000L
        /** How long the second player waits for another drag: opening a site's video again takes longer. */
        const val KEEP_MS = 10_000L
        const val KEEP_SITE_MS = 45_000L
        const val LONGEST_AHEAD_MS = 60_000L

        /** Pictures kept, about 140 KB each. */
        const val KEPT = 96
        const val MOST_WIDTH = 360
        const val AHEAD = 48
        const val APART_MS = 4_000L
        /** Two pictures this near to each other are the same one. */
        const val SAME_MS = 40L
        const val SEEN_MOST = 600
        /** Just enough for the card to be drawn; nobody can see it. */
        const val UNSEEN = 0.004f

        /** The pictures of the video shown last: the remote is closed and opened again all the time. */
        var last: SoftReference<Pair<String, PictureStrip<Bitmap>>>? = null
    }
}
