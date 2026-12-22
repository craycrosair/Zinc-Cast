package com.zinccast.app.player

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.roundToLong

/*
 * Stage B player logic (docs/PLAYER_CAST_UX_UPGRADE_PLAN.md, Batch 3). Pure Kotlin, no Android
 * types, so every rule here is covered by JVM tests (PlayerStageBTest). PlayerActivity wires it.
 */

/** Playback speed range 0.25–4.0× in 0.05 steps (roadmap PR-10). */
object SpeedSteps {
    const val MIN = 0.25f
    const val MAX = 4.0f
    const val STEP = 0.05f

    /** Speeds offered as one-tap chips. */
    val CHIPS: List<Float> = listOf(0.25f, 0.5f, 0.75f, 1.0f, 1.25f, 1.5f, 1.75f, 2.0f, 3.0f, 4.0f)

    /** [speed] clamped to the range and snapped to the nearest 0.05 step (NaN → 1×). */
    fun clamp(speed: Float): Float {
        if (speed.isNaN()) return 1f
        val steps = (speed.coerceIn(MIN, MAX) / STEP).roundToInt()
        return (steps * 5).toFloat() / 100f
    }

    /** One 0.05 step up or down from [current], clamped. */
    fun step(current: Float, up: Boolean): Float = clamp(clamp(current) + if (up) STEP else -STEP)

    /** "1×", "1.25×", "0.5×" — trailing zeros trimmed. */
    fun label(speed: Float): String {
        val hundredths = (clamp(speed) * 100f).roundToInt()
        val whole = hundredths / 100
        val frac = hundredths % 100
        val text = when {
            frac == 0 -> "$whole"
            frac % 10 == 0 -> "$whole.${frac / 10}"
            else -> "$whole.${"%02d".format(frac)}"
        }
        return "$text×"
    }

    fun same(a: Float, b: Float): Boolean = abs(clamp(a) - clamp(b)) < 0.001f
}

/** Video frame modes (roadmap PR-14). */
enum class AspectMode(val label: String) {
    FIT("Fit"),
    FILL("Fill"),
    STRETCH("Stretch"),
    RATIO_16_9("16:9"),
    RATIO_4_3("4:3"),
    ;

    fun next(): AspectMode = entries[(ordinal + 1) % entries.size]

    companion object {
        fun fromName(name: String?): AspectMode = entries.firstOrNull { it.name == name } ?: FIT
    }
}

/**
 * Scale factors applied to the video surface. The surface is always laid out by Media3 in *fit*
 * mode (frame = largest box with the video's aspect that fits the container); every other mode
 * and the pinch zoom are a scale about the centre of that frame, so Media3's own layout never
 * fights the choice.
 */
object VideoFrameMath {
    const val MIN_ZOOM = 1.0f
    const val MAX_ZOOM = 2.0f

    data class Scale(val x: Float, val y: Float)

    fun clampZoom(zoom: Float): Float = if (zoom.isNaN()) MIN_ZOOM else zoom.coerceIn(MIN_ZOOM, MAX_ZOOM)

    fun scale(
        mode: AspectMode,
        frameW: Int,
        frameH: Int,
        containerW: Int,
        containerH: Int,
        zoom: Float = 1f,
    ): Scale {
        val z = clampZoom(zoom)
        if (frameW <= 0 || frameH <= 0 || containerW <= 0 || containerH <= 0) return Scale(z, z)
        val fw = frameW.toFloat(); val fh = frameH.toFloat()
        val cw = containerW.toFloat(); val ch = containerH.toFloat()
        val base = when (mode) {
            AspectMode.FIT -> Scale(1f, 1f)
            AspectMode.FILL -> max(cw / fw, ch / fh).let { Scale(it, it) }
            AspectMode.STRETCH -> Scale(cw / fw, ch / fh)
            AspectMode.RATIO_16_9 -> ratioScale(16f / 9f, fw, fh, cw, ch)
            AspectMode.RATIO_4_3 -> ratioScale(4f / 3f, fw, fh, cw, ch)
        }
        return Scale(base.x * z, base.y * z)
    }

    private fun ratioScale(r: Float, fw: Float, fh: Float, cw: Float, ch: Float): Scale {
        val (bw, bh) = if (cw / ch > r) (ch * r) to ch else cw to (cw / r)
        return Scale(bw / fw, bh / fh)
    }

    /** "Fit", "Fill · 150 %": shown on the strip pill and the HUD. */
    fun label(mode: AspectMode, zoom: Float): String {
        val pct = (clampZoom(zoom) * 100f).roundToInt()
        return if (pct == 100) mode.label else "${mode.label} · $pct %"
    }
}

/** A-B repeat (roadmap PR-03). Times are media positions in milliseconds. */
class AbLoop {
    enum class Mark { A_SET, LOOPING, CLEARED, TOO_SHORT }

    var a: Long? = null; private set
    var b: Long? = null; private set
    val active: Boolean get() = a != null && b != null

    /** First tap sets A, second sets B (≥ [MIN_SPAN_MS] after A), third clears. */
    fun mark(positionMs: Long): Mark {
        val pos = positionMs.coerceAtLeast(0L)
        val start = a
        return when {
            start == null -> { a = pos; b = null; Mark.A_SET }
            b == null -> if (pos - start < MIN_SPAN_MS) Mark.TOO_SHORT else { b = pos; Mark.LOOPING }
            else -> { clear(); Mark.CLEARED }
        }
    }

    fun clear() { a = null; b = null }

    /** Seek target when the loop is active and playback has reached B, else null. */
    fun check(positionMs: Long): Long? {
        val start = a ?: return null
        val end = b ?: return null
        return if (positionMs >= end) start else null
    }

    /** Seek target when the item ended inside an active loop (B set at the very end), else null. */
    fun restartAtEnd(): Long? = if (active) a else null

    companion object {
        const val MIN_SPAN_MS = 1_000L
        /** Media time between two checks: B is detected within one of them, inside the 300 ms target. */
        const val TICK_MS = 100L
        private const val MIN_TICK_MS = 25L

        /** Wall-clock wait between checks at [speed]: at 4× the video covers 100 ms in 25 ms. */
        fun tickMs(speed: Float): Long =
            if (speed.isNaN() || speed <= 1f) TICK_MS else (TICK_MS / speed).roundToLong().coerceAtLeast(MIN_TICK_MS)
    }
}

/** Sleep timer (roadmap PR-21). [nowMs] is a monotonic clock (SystemClock.elapsedRealtime). */
class SleepTimer {
    sealed class Choice(val label: String) {
        data object Off : Choice("Off")
        data class Minutes(val minutes: Int) : Choice("$minutes min")
        data object EndOfItem : Choice("End of video")
    }

    var choice: Choice = Choice.Off; private set
    private var deadlineMs = 0L

    fun set(c: Choice, nowMs: Long) {
        choice = c
        deadlineMs = if (c is Choice.Minutes) nowMs + c.minutes * 60_000L else 0L
    }

    fun cancel() = set(Choice.Off, 0L)

    /** Milliseconds left for a minutes timer, null otherwise. */
    fun remainingMs(nowMs: Long): Long? =
        if (choice is Choice.Minutes) (deadlineMs - nowMs).coerceAtLeast(0L) else null

    fun expired(nowMs: Long): Boolean = choice is Choice.Minutes && nowMs >= deadlineMs

    /** "23 min left", "End of video", "Off". */
    fun status(nowMs: Long): String = when (val c = choice) {
        Choice.Off -> "Off"
        Choice.EndOfItem -> c.label
        is Choice.Minutes -> {
            val left = remainingMs(nowMs) ?: 0L
            val minutes = ((left + 59_999L) / 60_000L).coerceAtLeast(1L)
            "$minutes min left"
        }
    }

    companion object {
        val CHOICES: List<Choice> = listOf(
            Choice.Off,
            Choice.Minutes(15),
            Choice.Minutes(30),
            Choice.Minutes(45),
            Choice.Minutes(60),
            Choice.EndOfItem,
        )
    }
}

/** Subtitle style presets (roadmap PR-11). Colours are ARGB ints. */
data class SubtitleStyle(
    val size: Size = Size.NORMAL,
    val color: TextColor = TextColor.WHITE,
    val background: Background = Background.OUTLINE,
) {
    enum class Size(val label: String, val scale: Float) {
        SMALL("Small", 0.8f), NORMAL("Normal", 1.0f), LARGE("Large", 1.3f), EXTRA_LARGE("Extra large", 1.6f)
    }

    enum class TextColor(val label: String, val argb: Int) {
        WHITE("White", 0xFFFFFFFF.toInt()), YELLOW("Yellow", 0xFFFFEB3B.toInt())
    }

    enum class Background(val label: String, val argb: Int, val outline: Boolean) {
        OUTLINE("Outline", 0x00000000, true),
        TRANSLUCENT("Box", 0x99000000.toInt(), false),
        SOLID("Solid box", 0xFF000000.toInt(), false),
    }

    fun encode(): String = "${size.name},${color.name},${background.name}"

    companion object {
        /** Unknown or damaged values fall back to the default per field. */
        fun decode(s: String?): SubtitleStyle {
            val parts = s?.split(',').orEmpty()
            return SubtitleStyle(
                size = Size.entries.firstOrNull { it.name == parts.getOrNull(0) } ?: Size.NORMAL,
                color = TextColor.entries.firstOrNull { it.name == parts.getOrNull(1) } ?: TextColor.WHITE,
                background = Background.entries.firstOrNull { it.name == parts.getOrNull(2) } ?: Background.OUTLINE,
            )
        }
    }
}

/**
 * Sidecar subtitle matching inside a folder the user granted (OpenDocumentTree). Only file
 * *names* are compared; nothing outside the granted tree is listed and no name forms a path.
 */
object SidecarMatch {
    val EXTENSIONS = setOf("srt", "vtt", "webvtt", "ass", "ssa", "ttml", "dfxp")
    const val MAX_RESULTS = 20
    /** Children read from one folder; larger folders are cut off (the scan stays bounded). */
    const val MAX_CHILDREN = 2_000

    fun extension(name: String): String = name.substringAfterLast('.', "").lowercase()

    /** Name without its last extension ("Movie.2019.mkv" → "Movie.2019"). */
    fun baseName(displayName: String): String {
        val n = displayName.trim()
        val dot = n.lastIndexOf('.')
        return if (dot > 0) n.substring(0, dot) else n
    }

    /**
     * Candidates that belong to [videoDisplayName]: "Movie.srt" (exact) first, then
     * "Movie.en.srt", "Movie.eng.forced.srt", "Movie_en.srt", "Movie - English.srt".
     */
    fun match(videoDisplayName: String, candidates: List<String>): List<String> {
        val base = baseName(videoDisplayName).lowercase()
        if (base.isEmpty()) return emptyList()
        val exact = ArrayList<String>()
        val tagged = ArrayList<String>()
        for (name in candidates) {
            if (extension(name) !in EXTENSIONS) continue
            val stem = baseName(name).lowercase()
            when {
                stem == base -> exact += name
                stem.length > base.length && stem.startsWith(base) && stem[base.length] in SEPARATORS -> tagged += name
            }
        }
        return (exact.sortedBy { it.lowercase() } + tagged.sortedBy { it.lowercase() }).take(MAX_RESULTS)
    }

    private val SEPARATORS = setOf('.', '_', '-', ' ', '[', '(')
}

/** Manual decoder choice (roadmap PR-20): only decoders the phone reports for the format. */
object DecoderChoice {
    /**
     * [installed] in the order Media3 would use them, without [excluded] ones, with [preferred]
     * moved to the front when it is installed. An unknown preference changes nothing.
     */
    fun <T> order(installed: List<T>, nameOf: (T) -> String, preferred: String?, excluded: Set<String>): List<T> {
        val usable = installed.filter { nameOf(it) !in excluded }
        if (preferred == null) return usable
        val chosen = usable.firstOrNull { nameOf(it) == preferred } ?: return usable
        return listOf(chosen) + usable.filter { it !== chosen }
    }
}

/** Picture-in-picture rules (roadmap PR-17). */
object PipPolicy {
    /** Android accepts PiP aspect ratios between 1:2.39 and 2.39:1. */
    private const val LIMIT_NUM = 239
    private const val LIMIT_DEN = 100

    /** (numerator, denominator) for the PiP window, clamped; null when the size is unknown. */
    fun aspect(width: Int, height: Int, pixelRatio: Float = 1f): Pair<Int, Int>? {
        if (width <= 0 || height <= 0) return null
        val par = if (pixelRatio > 0f && !pixelRatio.isNaN()) pixelRatio else 1f
        val w = (width * par).roundToLong().coerceAtLeast(1L)
        val h = height.toLong()
        return when {
            w * LIMIT_DEN > h * LIMIT_NUM -> LIMIT_NUM to LIMIT_DEN
            h * LIMIT_DEN > w * LIMIT_NUM -> LIMIT_DEN to LIMIT_NUM
            else -> reduce(w, h)
        }
    }

    private fun reduce(w: Long, h: Long): Pair<Int, Int> {
        var a = w; var b = h
        while (b != 0L) { val t = a % b; a = b; b = t }
        var num = w / a; var den = h / a
        // Rational takes ints; keep both well inside the range (precision loss is invisible here).
        while (num > 10_000 || den > 10_000) { num /= 2; den /= 2 }
        return num.toInt().coerceAtLeast(1) to den.toInt().coerceAtLeast(1)
    }

    /** +10 s target for the PiP action, never past the end of a known duration. */
    fun forwardTarget(positionMs: Long, durationMs: Long, stepMs: Long = 10_000L): Long {
        val target = positionMs.coerceAtLeast(0L) + stepMs
        return if (durationMs > 0L) min(target, durationMs) else target
    }
}

/** The one rule for the player's loading ring, so no two observers can disagree about it. */
object BufferingIndicator {
    /** A buffering spell shorter than this (an ordinary seek inside loaded video) shows nothing. */
    const val SHOW_DELAY_MS = 250L

    /**
     * True while the engine reports buffering for media that is meant to play, and while the item
     * is still being opened ([opening]: the engine has nothing to report yet). A failure has its
     * own message and never spins.
     */
    fun visible(engineBuffering: Boolean, opening: Boolean, playWhenReady: Boolean, failed: Boolean): Boolean =
        !failed && playWhenReady && (engineBuffering || opening)
}
