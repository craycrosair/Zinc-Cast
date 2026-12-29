package com.zinccast.app.player

import kotlin.math.abs
import kotlin.math.roundToLong

/**
 * Pure gesture classification, seek delta formatting and double-tap stacking for the phone player.
 * Contains no `android.*` dependencies so it runs directly in JVM unit tests.
 */
object PlayerGestures {
    enum class Zone { LEFT, CENTER, RIGHT }
    enum class Drag { NONE, BRIGHTNESS, VOLUME, SEEK }

    /** Pixel insets where gestures never start (top bar, bottom controls, system edge-swipe areas). */
    data class Area(val width: Int, val height: Int, val top: Int, val bottom: Int, val edge: Int)

    /**
     * Returns `true` when `([x], [y])` falls strictly inside the active gesture bounds defined by [a]:
     * `x` in `(edge, width - edge)` and `y` in `(top, height - bottom)`.
     */
    fun inGestureArea(x: Float, y: Float, a: Area): Boolean =
        a.width > 0 &&
            a.height > 0 &&
            x > a.edge &&
            x < (a.width - a.edge) &&
            y > a.top &&
            y < (a.height - a.bottom)

    /**
     * Maps horizontal coordinate [x] across [width] into screen thirds:
     * `< width / 3` → [Zone.LEFT], `> 2 * width / 3` → [Zone.RIGHT], else [Zone.CENTER].
     */
    fun zoneOf(x: Float, width: Int): Zone {
        if (width <= 0) return Zone.CENTER
        val w = width.toFloat()
        return when {
            x < w / 3f -> Zone.LEFT
            x > (2f * w) / 3f -> Zone.RIGHT
            else -> Zone.CENTER
        }
    }

    /**
     * Decides once per gesture after pointer movement from `downX`; returns [Drag.NONE] while
     * movement is ambiguous or below threshold.
     *
     * - Vertical: `|dy| > 2 * slop && |dy| > 2 * |dx|` → [Drag.BRIGHTNESS] if `downX < width / 2`
     *   else [Drag.VOLUME].
     * - Horizontal: `seekAllowed && |dx| > 2 * slop && |dx| > 2 * |dy|` → [Drag.SEEK].
     * - Otherwise [Drag.NONE].
     */
    fun classify(
        dx: Float,
        dy: Float,
        downX: Float,
        width: Int,
        slop: Int,
        seekAllowed: Boolean,
    ): Drag {
        val threshold = 2f * slop
        val adx = abs(dx)
        val ady = abs(dy)
        return when {
            ady > threshold && ady > 2f * adx ->
                if (downX < width / 2f) Drag.BRIGHTNESS else Drag.VOLUME
            seekAllowed && adx > threshold && adx > 2f * ady -> Drag.SEEK
            else -> Drag.NONE
        }
    }

    /**
     * Linear seek delta for horizontal drag [dx] across [width]: a full-width swipe equals
     * `min(durationMs, 120_000)` ms, or `120_000` ms when [durationMs] is unknown (`<= 0`).
     */
    fun seekDeltaMs(dx: Float, width: Int, durationMs: Long): Long {
        if (width <= 0) return 0L
        val rangeMs = if (durationMs > 0L) minOf(durationMs, MAX_SWIPE_SEEK_MS) else MAX_SWIPE_SEEK_MS
        return (dx.toDouble() / width.toDouble() * rangeMs.toDouble()).roundToLong()
    }

    /**
     * Computes the clamped target playback position for `startMs + deltaMs`:
     * clamped to `[0, durationMs]` when [durationMs] `> 0`, or `max(0, startMs + deltaMs)` otherwise.
     */
    fun seekTarget(startMs: Long, deltaMs: Long, durationMs: Long): Long {
        val raw = startMs + deltaMs
        return if (durationMs > 0L) raw.coerceIn(0L, durationMs) else raw.coerceAtLeast(0L)
    }

    /**
     * Formats a signed millisecond delta for on-screen HUD display:
     * `"+0:32"`, `"−1:05"` (using U+2212 minus), `"+1:02:03"` when `>= 1 h`, and `"+0:00"` for `0`.
     */
    fun formatDelta(ms: Long): String {
        val totalSec = abs(ms / 1000L)
        if (totalSec == 0L) return "+0:00"
        val sign = if (ms < 0L) "\u2212" else "+"
        val h = totalSec / 3600L
        val m = (totalSec % 3600L) / 60L
        val s = totalSec % 60L
        return if (h > 0L) {
            "$sign$h:${pad2(m)}:${pad2(s)}"
        } else {
            "$sign$m:${pad2(s)}"
        }
    }

    /** On-screen feedback for a double-tap seek: `"+10s"`, `"−20s"` (U+2212 minus). */
    fun seekFeedback(totalMs: Long): String =
        (if (totalMs < 0L) "\u2212" else "+") + abs(totalMs / 1000L) + "s"

    /** The speed while a finger rests on the video, or null where that would not be faster. */
    fun holdSpeed(current: Float, live: Boolean, playing: Boolean): Float? =
        HOLD_SPEED.takeIf { playing && !live && current < it }

    const val HOLD_SPEED = 2f

    private fun pad2(v: Long): String = if (v < 10L) "0$v" else v.toString()

    private const val MAX_SWIPE_SEEK_MS = 120_000L

    /** The seconds one double-tap skips, the same in both directions (Settings → Player). */
    object SeekInterval {
        const val DEFAULT_SECONDS = 10
        val CHOICES = listOf(5, 10, 15, 30, 60)

        /** A stored value that is no longer offered falls back to the default. */
        fun sanitize(seconds: Int): Int = if (seconds in CHOICES) seconds else DEFAULT_SECONDS

        fun label(seconds: Int): String = "$seconds seconds"
    }

    /** What a finished tap on the video asks for. */
    sealed interface Tap {
        /** Move by [stepMs]; [totalMs] is the sum of this run of taps, for the feedback. */
        data class Seek(val stepMs: Long, val totalMs: Long) : Tap
        data object PlayPause : Tap
        /** A single tap: shows or hides the controls once no second tap can follow. */
        data object ToggleControls : Tap
    }

    /**
     * Double-tap seeking with stacking. Call [onTap] (or [resolve]) for every confirmed tap on the video.
     *
     * Returns the cumulative signed seek (ms) to show when this tap is a seek tap, else `null`:
     * - a double tap (second tap within [doubleTapMs] of the first, same [Zone.LEFT]/[Zone.RIGHT]
     *   zone) starts a stack: `−stepMs` or `+stepMs`;
     * - while a stack is active (last seek tap within [stackWindowMs]) every further tap on the
     *   same side adds one step;
     * - a tap on the other side or [Zone.CENTER] ends the stack (returns `null`);
     * - [Zone.CENTER] double taps are reported by [isCenterDoubleTap], never as seeks.
     */
    class TapSeeker(
        var stepMs: Long = SeekInterval.DEFAULT_SECONDS * 1_000L,
        private val doubleTapMs: Long = 300,
        private val stackWindowMs: Long = 700,
    ) {
        private var lastTapZone: Zone? = null
        private var lastTapAtMs: Long = 0L
        private var stackZone: Zone? = null
        private var stackCount: Int = 0
        private var lastSeekAtMs: Long = 0L
        private var centerDoubleTapAtMs: Long? = null

        /**
         * Records a confirmed tap in [zone], finger down at [downMs] and up at [nowMs]. As in the
         * rest of Android, the time between two taps runs from the first one's up to the second
         * one's down, so a tap that rests on the glass still counts. Returns the cumulative
         * signed seek delta in milliseconds when this tap triggers or extends a seek stack, or
         * `null` otherwise.
         */
        fun onTap(zone: Zone, nowMs: Long, downMs: Long = nowMs): Long? {
            centerDoubleTapAtMs = null

            val active = stackZone
            if (active != null && nowMs >= lastSeekAtMs && downMs - lastSeekAtMs <= stackWindowMs) {
                if (zone == active && zone != Zone.CENTER) {
                    stackCount++
                    lastSeekAtMs = nowMs
                    lastTapZone = null
                    return signedCumulative(active, stackCount)
                }
                stackZone = null
                stackCount = 0
                lastTapZone = zone
                lastTapAtMs = nowMs
                return null
            }

            stackZone = null
            stackCount = 0

            val prevZone = lastTapZone
            if (prevZone == zone && nowMs >= lastTapAtMs && downMs - lastTapAtMs <= doubleTapMs) {
                lastTapZone = null
                if (zone == Zone.CENTER) {
                    centerDoubleTapAtMs = nowMs
                    return null
                }
                stackZone = zone
                stackCount = 1
                lastSeekAtMs = nowMs
                return signedCumulative(zone, 1)
            }

            lastTapZone = zone
            lastTapAtMs = nowMs
            return null
        }

        /**
         * [onTap] turned into the one thing the player does. Side taps never play or pause; where
         * the media can't seek ([seekAllowed] false) they stay ordinary single taps.
         */
        fun resolve(zone: Zone, nowMs: Long, seekAllowed: Boolean, downMs: Long = nowMs): Tap {
            val total = onTap(zone, nowMs, downMs)
            return when {
                total != null && seekAllowed -> Tap.Seek(if (total < 0L) -stepMs else stepMs, total)
                isCenterDoubleTap(zone, nowMs) -> Tap.PlayPause
                else -> { if (total != null) reset(); Tap.ToggleControls }
            }
        }

        /**
         * Returns `true` if the immediately preceding [onTap] call for `[zone]` at `[nowMs]`
         * completed a [Zone.CENTER] double-tap.
         */
        fun isCenterDoubleTap(zone: Zone, nowMs: Long): Boolean =
            zone == Zone.CENTER && centerDoubleTapAtMs == nowMs

        /** True while a stack is active: the caller must not treat this tap as "show controls". */
        fun stacking(nowMs: Long): Boolean {
            val z = stackZone ?: return false
            return z != Zone.CENTER && nowMs >= lastSeekAtMs && nowMs - lastSeekAtMs <= stackWindowMs
        }

        /** Clears all pending double-tap and stack state. */
        fun reset() {
            lastTapZone = null
            lastTapAtMs = 0L
            stackZone = null
            stackCount = 0
            lastSeekAtMs = 0L
            centerDoubleTapAtMs = null
        }

        private fun signedCumulative(zone: Zone, count: Int): Long {
            val mag = stepMs * count
            return if (zone == Zone.LEFT) -mag else mag
        }
    }
}
