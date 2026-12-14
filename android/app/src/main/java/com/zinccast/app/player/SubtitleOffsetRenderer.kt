package com.zinccast.app.player

import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ForwardingRenderer
import androidx.media3.exoplayer.Renderer
import java.util.concurrent.atomic.AtomicLong

/**
 * Live subtitle delay shared by the text renderers of one player.
 * Positive values make subtitles appear later.
 */
class SubtitleOffset {
    companion object {
        const val MAX_MS = 30_000L
    }

    private val us = AtomicLong(0)

    var ms: Long
        get() = us.get() / 1000
        set(v) {
            us.set(v.coerceIn(-MAX_MS, MAX_MS) * 1000)
        }

    val offsetUs: Long
        get() = us.get()

    fun reset() {
        us.set(0)
    }
}

/**
 * Wraps a Media3 text [Renderer] to apply a live [SubtitleOffset] without re-preparing the player.
 *
 * Media3 1.9.4 has no public subtitle-delay API, so this shifts the playback position observed by
 * the delegate renderer (`positionUs - offset.offsetUs`).
 *
 * Known limits: Media3's `TextRenderer` discards cues behind the current render position, so a
 * large *later* (positive) shift can leave recently discarded cues missing for up to the shift
 * duration; while paused, cue changes appear at ExoPlayer's paused render tick rather than every
 * frame.
 */
@OptIn(UnstableApi::class)
class SubtitleOffsetRenderer(
    delegate: Renderer,
    private val offset: SubtitleOffset,
) : ForwardingRenderer(delegate) {

    override fun render(positionUs: Long, elapsedRealtimeUs: Long) =
        super.render(positionUs - offset.offsetUs, elapsedRealtimeUs)

    override fun resetPosition(positionUs: Long, sampleStreamIsResetToKeyFrame: Boolean) =
        super.resetPosition(positionUs - offset.offsetUs, sampleStreamIsResetToKeyFrame)

    /**
     * With a positive (later) offset the delegate lags the clock and would report "ended" up to
     * [SubtitleOffset.MAX_MS] late, holding back the end of playback. Text never needs to hold
     * playback open, so it counts as ended once its stream has been read to the end.
     */
    override fun isEnded(): Boolean =
        super.isEnded() || (offset.offsetUs > 0 && hasReadStreamToEnd())
}
