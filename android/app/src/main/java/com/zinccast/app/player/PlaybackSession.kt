package com.zinccast.app.player

import org.json.JSONObject
import java.security.MessageDigest

/**
 * Pure state behind the phone player: diagnostics, recovery decisions, stall detection, the
 * channel queue and control levels. No Android UI, no Media3 player: unit-tested on the JVM.
 */

/** A privacy-safe source identifier: host + a short hash of the full URL. Never the path or query. */
fun sourceId(url: String): String {
    val host = runCatching { java.net.URI(url).host }.getOrNull() ?: url.substringBefore(':')
    val h = MessageDigest.getInstance("SHA-256").digest(url.toByteArray()).take(4).joinToString("") { "%02x".format(it) }
    return "$host#$h"
}

/**
 * Per-session measurements. One instance per media item; a new channel gets a new instance,
 * and events carrying an older session number are ignored (see [PlayerActivity]).
 */
class PlaybackStats(val session: Int, val sourceId: String, var protocol: String, private val startedAtMs: Long) {
    var container: String? = null
    var videoCodec: String? = null
    var audioCodec: String? = null
    var videoDecoder: String? = null
    var audioDecoder: String? = null
    var firstFrameMs = -1L; private set
    var manifestMs = -1L
    var bitrateBps = -1L
    var recoveries = 0
    var rebuffers = 0; private set
    var rebufferMs = 0L; private set
    var errorCategory: String? = null
    var errorDetail: String? = null
    var liveOffsetMs = -1L
    private val segmentMs = ArrayList<Long>()
    private val throughputKbps = ArrayList<Long>()
    private var bufferingSinceMs = -1L
    private var hasBeenReady = false

    fun onFirstFrame(nowMs: Long) { if (firstFrameMs < 0) firstFrameMs = nowMs - startedAtMs }

    /** One media chunk loaded. [mediaMs] is how much playback time it holds (-1 if unknown). */
    fun onSegment(loadMs: Long, bytes: Long, mediaMs: Long = -1) {
        if (segmentMs.size < 2_000) segmentMs += loadMs
        if (loadMs > 0 && bytes > 50_000 && throughputKbps.size < 2_000) throughputKbps += bytes * 8 / loadMs
        if (mediaMs > 0 && realTimePercent.size < 2_000) realTimePercent += loadMs * 100 / mediaMs
    }

    /** Download time as a percentage of the media duration it carries (median); 100 = real time. */
    val medianRealTimePercent: Long get() = median(realTimePercent)
    private val realTimePercent = ArrayList<Long>()

    fun onReady(nowMs: Long) {
        if (bufferingSinceMs >= 0) { rebufferMs += nowMs - bufferingSinceMs; bufferingSinceMs = -1 }
        hasBeenReady = true
    }

    fun onBuffering(nowMs: Long) {
        if (hasBeenReady && bufferingSinceMs < 0) { rebuffers++; bufferingSinceMs = nowMs }
    }

    /** How long the current rebuffer has lasted, or 0. */
    fun bufferingForMs(nowMs: Long) = if (bufferingSinceMs >= 0) nowMs - bufferingSinceMs else 0

    val medianThroughputKbps: Long get() = median(throughputKbps)
    val medianSegmentMs: Long get() = median(segmentMs)

    /**
     * True when measured segment throughput is below the stream's own bitrate: the source can't
     * deliver in real time, so buffering is upstream, not a player setting.
     */
    val sourceSlowerThanStream: Boolean
        get() = (realTimePercent.size >= 3 && medianRealTimePercent >= 80) ||
            (bitrateBps > 0 && throughputKbps.size >= 3 && medianThroughputKbps * 1000 < bitrateBps * 11 / 10)

    fun toJson(): JSONObject = JSONObject()
        .put("session", session).put("source", sourceId).put("protocol", protocol)
        .put("container", container).put("video", videoCodec).put("audio", audioCodec)
        .put("videoDecoder", videoDecoder).put("audioDecoder", audioDecoder)
        .put("ttffMs", firstFrameMs).put("manifestMs", manifestMs)
        .put("segments", segmentMs.size).put("segmentMsMedian", medianSegmentMs).put("throughputKbpsMedian", medianThroughputKbps)
        .put("bitrateKbps", if (bitrateBps > 0) bitrateBps / 1000 else -1).put("downloadVsRealTimePct", medianRealTimePercent)
        .put("rebuffers", rebuffers).put("rebufferMs", rebufferMs).put("recoveries", recoveries)
        .put("liveOffsetMs", liveOffsetMs).put("error", errorCategory).put("errorDetail", errorDetail)

    private fun median(l: List<Long>) = if (l.isEmpty()) -1 else l.sorted()[l.size / 2]
}

/** Protocol label for diagnostics. */
fun protocolOf(url: String, mime: String?): String = when {
    mime == androidx.media3.common.MimeTypes.APPLICATION_M3U8 -> "hls"
    mime == androidx.media3.common.MimeTypes.APPLICATION_MPD -> "dash"
    url.startsWith("content:") || url.startsWith("file:") -> "local-file"
    else -> "progressive-http"
}

/**
 * Automatic recovery: bounded, with backoff, and only for failures that can plausibly clear up
 * (network, timeouts, server 5xx, stalls). TLS, 4xx, codec and DRM failures are shown at once.
 */
class RecoveryPolicy(
    private val maxAttempts: Int = 3,
    private val delaysMs: LongArray = longArrayOf(1_000, 3_000, 6_000),
    /** Healthy playback this long resets the attempt counter. */
    private val healthyResetMs: Long = 30_000,
) {
    sealed class Decision {
        data class RetryIn(val delayMs: Long, val attempt: Int, val of: Int) : Decision()
        object WaitForNetwork : Decision()
        object GiveUp : Decision()
    }

    var attempts = 0; private set
    private var lastHealthyAtMs = -1L

    fun onHealthy(nowMs: Long) {
        if (lastHealthyAtMs < 0) lastHealthyAtMs = nowMs
        if (nowMs - lastHealthyAtMs >= healthyResetMs) attempts = 0
    }

    fun onUnhealthy() { lastHealthyAtMs = -1 }

    /**
     * [hasPlayed]: the session already rendered media. A dead link fails at once, but a 404 or
     * server error in the middle of a live broadcast is treated as a hiccup and retried (bounded).
     */
    fun decide(f: PlaybackFailure.Failure, hasPlayed: Boolean = false, live: Boolean = false): Decision {
        lastHealthyAtMs = -1
        if (f.category == PlaybackFailure.Category.BEHIND_LIVE) return Decision.RetryIn(0, 0, maxAttempts)
        if (f.category == PlaybackFailure.Category.OFFLINE) return Decision.WaitForNetwork
        val midStreamHiccup = hasPlayed && live && f.category == PlaybackFailure.Category.HTTP_NOT_FOUND
        if ((!f.retryable && !midStreamHiccup) || attempts >= maxAttempts) return Decision.GiveUp
        val d = delaysMs[minOf(attempts, delaysMs.size - 1)]
        attempts++
        return Decision.RetryIn(d, attempts, maxAttempts)
    }

    fun reset() { attempts = 0; lastHealthyAtMs = -1 }
}

/**
 * Detects "spinner forever": buffering with no media arriving. Media3 itself only fails after
 * its read timeout and retries, which a stream that trickles bytes never hits.
 */
class StallDetector(private val limitMs: Long = 30_000) {
    private var bufferingSince = -1L
    private var lastProgressAt = -1L

    fun onBuffering(nowMs: Long) { if (bufferingSince < 0) { bufferingSince = nowMs; lastProgressAt = nowMs } }
    fun onNotBuffering() { bufferingSince = -1; lastProgressAt = -1 }
    /** A media chunk finished loading. */
    fun onProgress(nowMs: Long) { if (bufferingSince >= 0) lastProgressAt = nowMs }
    /** True once buffering has lasted [limitMs] with no chunk completing in that time. */
    fun stalled(nowMs: Long) = bufferingSince >= 0 && nowMs - lastProgressAt >= limitMs
    fun bufferingMs(nowMs: Long) = if (bufferingSince >= 0) nowMs - bufferingSince else 0
}

/** Channel list the player can zap through. Holds plain data only. */
class ChannelQueue(val items: List<PlaybackRequest>, start: Int) {
    var index: Int = start.coerceIn(0, (items.size - 1).coerceAtLeast(0)); private set
    private var previousIndex = -1

    val current: PlaybackRequest? get() = items.getOrNull(index)
    val hasNext get() = items.size > 1
    val hasPrevious get() = items.size > 1

    fun next(): PlaybackRequest? = moveTo((index + 1) % items.size)
    fun previous(): PlaybackRequest? = moveTo((index - 1 + items.size) % items.size)
    /** The channel watched before the current one ("last channel"). */
    fun last(): PlaybackRequest? = if (previousIndex in items.indices) moveTo(previousIndex) else null

    private fun moveTo(i: Int): PlaybackRequest? {
        if (items.isEmpty()) return null
        if (i != index) { previousIndex = index; index = i }
        return current
    }

    companion object {
        /** Handed over in memory from the channel list (a large list can't go through an Intent). */
        @Volatile var pending: ChannelQueue? = null
    }
}

/** Slider maths for brightness and volume. */
object Levels {
    const val STEPS = 15
    /** Window brightness never goes fully to 0 (a black screen looks like a fault). */
    const val MIN_BRIGHTNESS = 0.02f

    fun clampBrightness(v: Float) = v.coerceIn(MIN_BRIGHTNESS, 1f)
    fun stepBrightness(v: Float, up: Boolean) = clampBrightness(v + (if (up) 1f else -1f) / STEPS)
    /** System brightness setting (0–255) as a starting point for the window override. */
    fun fromSystemBrightness(v: Int) = clampBrightness(v.coerceIn(0, 255) / 255f)
    fun percent(v: Float) = (v * 100).toInt().coerceIn(0, 100)

    /**
     * Volume level after a drag of [fraction] of the view height. Levels above [max] are louder
     * than the phone goes by itself; only a drag that begins at full volume gets there, so that a
     * long one doesn't by mistake.
     */
    fun volumeAfterDrag(startIndex: Int, max: Int, fraction: Float) =
        kotlin.math.round(startIndex + fraction * max).toInt().coerceIn(0, if (startIndex >= max) loudest(max) else max)

    /** The highest level: twice as loud as the phone's own full volume. */
    fun loudest(max: Int) = 2 * max

    /** What the effect has to add for a level above [max], in thousandths of a bel. */
    fun gainMb(level: Int, max: Int): Int =
        if (max <= 0 || level <= max) 0
        else kotlin.math.round(2_000 * kotlin.math.log10(level.coerceAtMost(loudest(max)) / max.toFloat())).toInt()

    fun volumePercent(index: Int, max: Int) = if (max <= 0) 0 else (index * 100 / max).coerceIn(0, 200)
}
