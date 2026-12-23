package com.zinccast.app.cast

import kotlin.math.abs

/**
 * Where the TV is right now. A TV is asked every two seconds, so between two answers the position
 * runs on by the phone's clock while it plays; the remote, the Dock and Home then move with the
 * picture instead of jumping. A skip shows its target at once: answers that still tell the place
 * before it are passed over until the TV has followed.
 */
class TvClock(private val now: () -> Long) {
    private var base = 0L
    private var at = 0L
    private var playing = false
    private var duration: Long? = null
    private var media: String? = null
    /** The last answer; the same one again (a cached status) says nothing new. */
    private var answer: Triple<Long, Boolean, String?>? = null
    private var skippedAt: Long? = null
    /** Where the TV was before the skip it has not followed yet. */
    private var skippedFrom = 0L

    /** The TV's answer. [position] and [duration] in ms; [media] is what it plays. */
    fun report(position: Long, duration: Long?, playing: Boolean, media: String?) {
        this.duration = duration?.takeIf { it > 0 }
        val new = Triple(position, playing, media)
        if (new == answer) return
        answer = new
        if (media != this.media) { this.media = media; skippedAt = null }
        val shown = position()
        skippedAt?.let {
            val old = abs(position - skippedFrom) < abs(position - shown)
            if (now() - it < FOLLOW_MS && old) {
                set(shown, playing)
                return
            }
            skippedAt = null
        }
        // An answer is rounded to a second and took its time: don't step back for that.
        set(if (playing && shown > position && shown - position <= ROUNDING_MS) shown else position, playing)
    }

    /** The user went to [position]; what the TV says follows. */
    fun skip(position: Long) {
        if (skippedAt == null) skippedFrom = position()
        set(position, playing)
        skippedAt = now()
    }

    fun position(): Long {
        val run = if (playing) (now() - at).coerceIn(0, MAX_RUN_MS) else 0
        val p = base + run
        return duration?.let { p.coerceAtMost(it) } ?: p
    }

    private fun set(position: Long, playing: Boolean) {
        base = position; at = now(); this.playing = playing
    }

    companion object {
        /** Without a new answer the clock stops: the TV may be waiting for data. */
        const val MAX_RUN_MS = 4_500L
        /** How long a TV may take to follow a skip before its answers count again. */
        const val FOLLOW_MS = 5_000L
        const val ROUNDING_MS = 1_500L
    }
}
