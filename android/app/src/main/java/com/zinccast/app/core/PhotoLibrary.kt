package com.zinccast.app.core

import com.zinccast.app.core.queue.QueueItem
import com.zinccast.app.core.queue.QueueKind
import java.util.Locale
import kotlin.math.roundToInt

/** Metadata extracted from a user-picked photo URI. */
data class PhotoMeta(
    val name: String,
    val mime: String?,
    val sizeBytes: Long,
    val width: Int,
    val height: Int,
    val orientation: Int,
    val dateTakenMs: Long,
)

/**
 * Pixel transformation derived from an EXIF orientation tag.
 * Apply [rotationDeg] clockwise first, then [flipH] / [flipV].
 */
data class Transform(
    val rotationDeg: Int,
    val flipH: Boolean,
    val flipV: Boolean,
)

/** Configurable delay between slides in photo slideshow playback. */
enum class SlideInterval(val seconds: Int, val label: String) {
    SEC_3(3, "3 s"),
    SEC_5(5, "5 s"),
    SEC_10(10, "10 s"),
    SEC_20(20, "20 s");

    val ms: Long
        get() = seconds * 1_000L

    companion object {
        fun fromName(name: String?): SlideInterval =
            entries.firstOrNull { it.name == name } ?: SEC_5
    }
}

/** Pure model helpers for picked photos, EXIF orientation math, formatting, and slideshows. */
object PhotoLibrary {
    const val MAX_PHOTOS = 500
    const val MAX_PHOTOS_LEGACY = 120
    const val DEFAULT_CAST_MAX_EDGE = 1920
    const val MAX_DECODE_PIXELS = 16_000_000
    const val MAX_THUMB_PIXELS = 1_000_000

    private const val LEGACY_GRANT_API_CUTOFF = 30
    private const val KB_BYTES = 1024L
    private const val MB_BYTES = 1024L * 1024L
    private const val GB_BYTES = 1024L * 1024L * 1024L

    // EXIF orientation constants (mirrors android.media.ExifInterface without Android imports).
    private const val EXIF_NORMAL = 1
    private const val EXIF_FLIP_HORIZONTAL = 2
    private const val EXIF_ROTATE_180 = 3
    private const val EXIF_FLIP_VERTICAL = 4
    private const val EXIF_TRANSPOSE = 5
    private const val EXIF_ROTATE_90 = 6
    private const val EXIF_TRANSVERSE = 7
    private const val EXIF_ROTATE_270 = 8

    /**
     * Maximum photos allowed for [sdk]. API 26–29 cap persisted URI grants at 128 per app, so
     * we budget 120 to leave headroom.
     */
    fun maxPhotosFor(sdk: Int): Int =
        if (sdk >= LEGACY_GRANT_API_CUTOFF) MAX_PHOTOS else MAX_PHOTOS_LEGACY

    fun remaining(current: Int, sdk: Int): Int =
        (maxPhotosFor(sdk) - current.coerceAtLeast(0)).coerceAtLeast(0)

    fun remaining(current: Int): Int = remaining(current, LEGACY_GRANT_API_CUTOFF)

    /** Returns display `(width, height)` after applying EXIF [orientation] (swapping for 5..8). */
    fun orientedSize(w: Int, h: Int, orientation: Int): Pair<Int, Int> {
        val cw = w.coerceAtLeast(0)
        val ch = h.coerceAtLeast(0)
        return when (orientation) {
            EXIF_TRANSPOSE,
            EXIF_ROTATE_90,
            EXIF_TRANSVERSE,
            EXIF_ROTATE_270 -> ch to cw
            else -> cw to ch
        }
    }

    /**
     * Aspect-preserving dimensions for `(w, h)` fitted inside `(boxW, boxH)`. Never upscales
     * smaller images; returns `0 to 0` if any input dimension is non-positive.
     */
    fun fitSize(w: Int, h: Int, boxW: Int, boxH: Int): Pair<Int, Int> {
        if (w <= 0 || h <= 0 || boxW <= 0 || boxH <= 0) return 0 to 0
        if (w <= boxW && h <= boxH) return w to h
        return if (w.toLong() * boxH.toLong() >= boxW.toLong() * h.toLong()) {
            val targetH = (h.toDouble() * boxW.toDouble() / w.toDouble()).roundToInt().coerceIn(1, boxH)
            boxW to targetH
        } else {
            val targetW = (w.toDouble() * boxH.toDouble() / h.toDouble()).roundToInt().coerceIn(1, boxW)
            targetW to boxH
        }
    }

    /**
     * Returns the smallest power-of-two `inSampleSize` (>= 1) such that the decoded image fits
     * within `2 ×` of `(boxW, boxH)` (long side ≤ 2 × box long side and short side ≤ 2 × box short
     * side) and `(w / s) * (h / s) <= maxPixels` when [maxPixels] > 0.
     */
    fun sampleSizeFor(
        w: Int,
        h: Int,
        boxW: Int,
        boxH: Int,
        maxPixels: Int = MAX_DECODE_PIXELS,
    ): Int {
        if (w <= 0 || h <= 0 || boxW <= 0 || boxH <= 0) return 1
        val imgLong = maxOf(w, h).toLong()
        val imgShort = minOf(w, h).toLong()
        val limitLong = maxOf(boxW, boxH).toLong() * 2L
        val limitShort = minOf(boxW, boxH).toLong() * 2L
        val budget = maxPixels.toLong()

        var sampleSize = 1
        while (sampleSize <= Int.MAX_VALUE / 2) {
            val dw = imgLong / sampleSize
            val dh = imgShort / sampleSize
            val fitsBox = dw <= limitLong && dh <= limitShort
            val fitsBudget = budget <= 0L || dw * dh <= budget
            if (fitsBox && fitsBudget) return sampleSize
            sampleSize *= 2
        }
        return sampleSize
    }

    /**
     * Scales `(w, h)` down to fit within [maxEdge] on its longest side while preserving aspect
     * ratio. Never upscales smaller images.
     */
    fun castTargetSize(w: Int, h: Int, maxEdge: Int = DEFAULT_CAST_MAX_EDGE): Pair<Int, Int> {
        if (w <= 0 || h <= 0 || maxEdge <= 0) return 0 to 0
        if (w <= maxEdge && h <= maxEdge) return w to h
        return if (w >= h) {
            val targetH = (h.toDouble() * maxEdge / w.toDouble()).roundToInt().coerceAtLeast(1)
            maxEdge to targetH
        } else {
            val targetW = (w.toDouble() * maxEdge / h.toDouble()).roundToInt().coerceAtLeast(1)
            targetW to maxEdge
        }
    }

    /** Maps EXIF orientation values 1..8 to a [Transform]; any other value yields identity. */
    fun transform(orientation: Int): Transform = when (orientation) {
        EXIF_NORMAL -> Transform(0, flipH = false, flipV = false)
        EXIF_FLIP_HORIZONTAL -> Transform(0, flipH = true, flipV = false)
        EXIF_ROTATE_180 -> Transform(180, flipH = false, flipV = false)
        EXIF_FLIP_VERTICAL -> Transform(0, flipH = false, flipV = true)
        EXIF_TRANSPOSE -> Transform(90, flipH = true, flipV = false)
        EXIF_ROTATE_90 -> Transform(90, flipH = false, flipV = false)
        EXIF_TRANSVERSE -> Transform(270, flipH = true, flipV = false)
        EXIF_ROTATE_270 -> Transform(270, flipH = false, flipV = false)
        else -> Transform(0, flipH = false, flipV = false)
    }

    fun toQueueItem(uri: String, meta: PhotoMeta): QueueItem = QueueItem(
        entryId = 0L,
        kind = QueueKind.PHOTOS,
        uri = uri,
        title = meta.name.trim().ifEmpty { "Photo" },
        mime = meta.mime?.trim()?.ifEmpty { null },
        durationMs = 0L,
        mediaId = 0L,
    )

    /** Preserves order of [picked] while dropping URIs already in [existingUris] or duplicated. */
    fun dedupe(existingUris: Set<String>, picked: List<String>): List<String> {
        if (picked.isEmpty()) return emptyList()
        val seen = HashSet<String>(existingUris.size + picked.size)
        seen.addAll(existingUris)
        val out = ArrayList<String>(picked.size)
        for (uri in picked) {
            if (seen.add(uri)) {
                out.add(uri)
            }
        }
        return out
    }

    fun formatSize(bytes: Long): String {
        if (bytes <= 0L) return "0 B"
        return when {
            bytes < KB_BYTES -> "$bytes B"
            bytes < MB_BYTES -> "${((bytes.toDouble() / KB_BYTES).roundToInt()).coerceAtLeast(1)} KB"
            bytes < GB_BYTES -> String.format(Locale.ROOT, "%.1f MB", bytes.toDouble() / MB_BYTES)
            else -> String.format(Locale.ROOT, "%.1f GB", bytes.toDouble() / GB_BYTES)
        }
    }

    fun formatDimensions(w: Int, h: Int): String =
        if (w > 0 && h > 0) "$w × $h" else ""

    fun captionFor(meta: PhotoMeta): String {
        val (ow, oh) = orientedSize(meta.width, meta.height, meta.orientation)
        val dims = formatDimensions(ow, oh)
        val size = if (meta.sizeBytes > 0L) formatSize(meta.sizeBytes) else ""
        return when {
            dims.isNotEmpty() && size.isNotEmpty() -> "$dims · $size"
            dims.isNotEmpty() -> dims
            else -> size
        }
    }

    fun nextIndex(i: Int, size: Int, loop: Boolean): Int? {
        if (size <= 0 || i !in 0 until size) return null
        return when {
            i + 1 < size -> i + 1
            loop -> 0
            else -> null
        }
    }

    fun prevIndex(i: Int, size: Int, loop: Boolean): Int? {
        if (size <= 0 || i !in 0 until size) return null
        return when {
            i - 1 >= 0 -> i - 1
            loop -> size - 1
            else -> null
        }
    }
}
