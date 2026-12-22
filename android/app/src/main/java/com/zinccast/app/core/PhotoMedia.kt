package com.zinccast.app.core

import android.content.ContentResolver
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.media.ExifInterface
import android.net.Uri
import android.provider.OpenableColumns
import android.util.LruCache
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import java.text.SimpleDateFormat
import java.util.Collections
import java.util.Locale
import java.util.concurrent.atomic.AtomicLong
import kotlin.coroutines.coroutineContext

/** Result of attempting to take a READ URI permission grant for a picked photo. */
enum class GrantResult {
    PERSISTED,
    SESSION_ONLY,
    FAILED,
}

/**
 * Android Photo Picker URI access, metadata reading, and sanitized cast-copy export (D-12).
 * Never logs URIs or file names.
 */
object PhotoMedia {
    private const val CAST_DIR_NAME = "cast"
    private const val CAST_JPEG_QUALITY = 90
    private val castSequence = AtomicLong(System.currentTimeMillis())

    fun takeGrant(ctx: Context, uri: Uri): GrantResult {
        val resolver = ctx.applicationContext?.contentResolver ?: ctx.contentResolver
        return try {
            resolver.takePersistableUriPermission(
                uri,
                Intent.FLAG_GRANT_READ_URI_PERMISSION,
            )
            GrantResult.PERSISTED
        } catch (se: SecurityException) {
            if (isNonPersistableGrant(se) && isUriReadable(resolver, uri)) {
                GrantResult.SESSION_ONLY
            } else {
                GrantResult.FAILED
            }
        } catch (_: Throwable) {
            GrantResult.FAILED
        }
    }

    fun releaseGrant(ctx: Context, uri: Uri) {
        try {
            val resolver = ctx.applicationContext?.contentResolver ?: ctx.contentResolver
            resolver.releasePersistableUriPermission(
                uri,
                Intent.FLAG_GRANT_READ_URI_PERMISSION,
            )
        } catch (_: Throwable) {
        }
    }

    fun hasGrant(ctx: Context, uri: Uri): Boolean {
        return try {
            val resolver = ctx.applicationContext?.contentResolver ?: ctx.contentResolver
            resolver.persistedUriPermissions.any {
                it.uri == uri && it.isReadPermission
            }
        } catch (_: Throwable) {
            false
        }
    }

    /**
     * Releases every persisted READ grant held by this app for a photo not in [keepUris].
     *
     * Photos keeps grants for single files only. The player keeps grants for whole folders
     * (subtitle folders, `PlayerSettings.sidecarTrees`): those are never released here
     * ([isStalePhotoGrant]). Any future feature that persists single-file grants must pass its
     * URIs in [keepUris] or its grants will be released.
     */
    suspend fun reconcileGrants(ctx: Context, keepUris: Set<String>) {
        val resolver = ctx.applicationContext?.contentResolver ?: ctx.contentResolver
        withContext(Dispatchers.IO) {
            ensureActive()
            val permissions = try {
                resolver.persistedUriPermissions
            } catch (ce: CancellationException) {
                throw ce
            } catch (_: Throwable) {
                return@withContext
            }
            for (perm in permissions) {
                ensureActive()
                if (!perm.isReadPermission) continue
                val uri = perm.uri ?: continue
                if (isStalePhotoGrant(uri.toString(), keepUris)) {
                    try {
                        resolver.releasePersistableUriPermission(
                            uri,
                            Intent.FLAG_GRANT_READ_URI_PERMISSION,
                        )
                    } catch (_: Throwable) {
                    }
                }
            }
        }
    }

    /** True for a single-file grant outside [keepUris]; folder grants (`content://…/tree/…`) are not Photos' own. */
    internal fun isStalePhotoGrant(uri: String, keepUris: Set<String>): Boolean =
        uri !in keepUris && uri.substringAfter("://", "").split('/').getOrNull(1) != "tree"

    private fun isNonPersistableGrant(se: SecurityException): Boolean =
        se.message?.contains("persistable", ignoreCase = true) == true

    private fun isUriReadable(resolver: ContentResolver, uri: Uri): Boolean {
        return try {
            resolver.openInputStream(uri)?.use { true } ?: false
        } catch (_: Throwable) {
            false
        }
    }

    suspend fun readMeta(ctx: Context, uri: Uri): PhotoMeta? {
        val resolver = ctx.applicationContext?.contentResolver ?: ctx.contentResolver
        return withContext(Dispatchers.IO) {
            ensureActive()

            var displayName: String? = null
            var sizeBytes = 0L
            try {
                resolver.query(
                    uri,
                    arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE),
                    null,
                    null,
                    null,
                )?.use { cursor ->
                    if (cursor.moveToFirst()) {
                        val nameCol = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                        if (nameCol >= 0 && !cursor.isNull(nameCol)) {
                            displayName = cursor.getString(nameCol)
                        }
                        val sizeCol = cursor.getColumnIndex(OpenableColumns.SIZE)
                        if (sizeCol >= 0 && !cursor.isNull(sizeCol)) {
                            sizeBytes = cursor.getLong(sizeCol).coerceAtLeast(0L)
                        }
                    }
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (_: Throwable) {
            }

            ensureActive()

            val mime = try {
                resolver.getType(uri)?.takeIf { it.isNotBlank() }
            } catch (ce: CancellationException) {
                throw ce
            } catch (_: Throwable) {
                null
            }

            val bounds = try {
                val opts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                val stream = resolver.openInputStream(uri) ?: return@withContext null
                stream.use { BitmapFactory.decodeStream(it, null, opts) }
                opts
            } catch (ce: CancellationException) {
                throw ce
            } catch (_: Throwable) {
                return@withContext null
            }

            if (bounds.outWidth <= 0 || bounds.outHeight <= 0) {
                return@withContext null
            }

            ensureActive()

            var orientation = ExifInterface.ORIENTATION_NORMAL
            var dateTakenMs = 0L
            try {
                resolver.openInputStream(uri)?.use { stream ->
                    val exif = ExifInterface(stream)
                    orientation = exif.getAttributeInt(
                        ExifInterface.TAG_ORIENTATION,
                        ExifInterface.ORIENTATION_NORMAL,
                    )
                    dateTakenMs = parseExifDateMs(exif.getAttribute(ExifInterface.TAG_DATETIME_ORIGINAL))
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (_: Throwable) {
            }

            PhotoMeta(
                name = displayName?.trim()?.takeIf { it.isNotEmpty() } ?: "Photo",
                mime = mime,
                sizeBytes = sizeBytes,
                width = bounds.outWidth,
                height = bounds.outHeight,
                orientation = orientation,
                dateTakenMs = dateTakenMs,
            )
        }
    }

    /**
     * Full-size decodes can need up to 64 MiB each before downscaling: one at a time app-wide
     * (viewer pages and cast copies alike, DL-22). FIFO; a slow source delays the next (DL-25).
     */
    internal val fullDecodeGate = Semaphore(1)

    /**
     * Decodes [uri] down to [PhotoLibrary.castTargetSize], applies EXIF orientation, and writes a
     * metadata-free JPEG (quality 90) into `cacheDir/cast/cast-<n>.jpg` after clearing older files.
     * Runs under [fullDecodeGate].
     */
    suspend fun writeCastCopy(ctx: Context, uri: Uri): File? {
        val appCtx = ctx.applicationContext ?: ctx
        val resolver = appCtx.contentResolver
        return fullDecodeGate.withPermit { writeCastCopyGated(appCtx, resolver, uri) }
    }

    private suspend fun writeCastCopyGated(appCtx: Context, resolver: android.content.ContentResolver, uri: Uri): File? {
        return withContext(Dispatchers.IO) {
            var decoded: Bitmap? = null
            var oriented: Bitmap? = null
            var finalBitmap: Bitmap? = null
            try {
                ensureActive()

                val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                val boundsStream = resolver.openInputStream(uri) ?: return@withContext null
                boundsStream.use { BitmapFactory.decodeStream(it, null, bounds) }
                if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return@withContext null

                ensureActive()
                val orientation = readExifOrientation(resolver, uri)

                val (dispW, dispH) = PhotoLibrary.orientedSize(bounds.outWidth, bounds.outHeight, orientation)
                val (targetW, targetH) = PhotoLibrary.castTargetSize(dispW, dispH)
                if (targetW <= 0 || targetH <= 0) return@withContext null

                ensureActive()
                val decodeOpts = BitmapFactory.Options().apply {
                    inSampleSize = PhotoLibrary.sampleSizeFor(dispW, dispH, targetW, targetH)
                    inPreferredConfig = Bitmap.Config.ARGB_8888
                }
                val decodeStream = resolver.openInputStream(uri) ?: return@withContext null
                decoded = decodeStream.use { BitmapFactory.decodeStream(it, null, decodeOpts) }
                    ?: return@withContext null

                ensureActive()
                oriented = applyTransform(decoded, orientation)
                if (oriented !== decoded) {
                    decoded.recycle()
                }
                decoded = null

                ensureActive()
                val cur = oriented
                finalBitmap = if (cur.width > targetW || cur.height > targetH) {
                    val scaled = Bitmap.createScaledBitmap(cur, targetW, targetH, true)
                    if (scaled !== cur) {
                        cur.recycle()
                    }
                    oriented = null
                    scaled
                } else {
                    oriented = null
                    cur
                }

                ensureActive()
                val outFile = castCopyFile(appCtx, castSequence.incrementAndGet())
                val castDir = outFile.parentFile ?: File(appCtx.cacheDir, CAST_DIR_NAME)
                if (!castDir.exists() && !castDir.mkdirs()) {
                    return@withContext null
                }
                val wrote = FileOutputStream(outFile).buffered().use { out ->
                    finalBitmap.compress(Bitmap.CompressFormat.JPEG, CAST_JPEG_QUALITY, out)
                }
                if (wrote) {
                    clearCastCopies(appCtx, keep = outFile)
                    outFile
                } else {
                    runCatching { outFile.delete() }
                    null
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (_: Throwable) {
                null
            } finally {
                decoded?.recycle()
                oriented?.recycle()
                finalBitmap?.recycle()
            }
        }
    }

    fun castCopyFile(ctx: Context, n: Long): File {
        val appCtx = ctx.applicationContext ?: ctx
        return File(File(appCtx.cacheDir, CAST_DIR_NAME), "cast-$n.jpg")
    }

    suspend fun clearCastCopies(ctx: Context, keep: File? = null) {
        val appCtx = ctx.applicationContext ?: ctx
        withContext(Dispatchers.IO) {
            try {
                ensureActive()
                val castDir = File(appCtx.cacheDir, CAST_DIR_NAME)
                val files = castDir.listFiles() ?: return@withContext
                val keepPath = keep?.let {
                    runCatching { it.canonicalPath }.getOrNull() ?: it.absolutePath
                }
                for (file in files) {
                    ensureActive()
                    try {
                        if (!file.isFile) continue
                        if (keepPath != null) {
                            val filePath = runCatching { file.canonicalPath }.getOrNull() ?: file.absolutePath
                            if (filePath == keepPath) continue
                        }
                        file.delete()
                    } catch (_: Throwable) {
                    }
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (_: Throwable) {
            }
        }
    }

    internal fun readExifOrientation(
        resolver: android.content.ContentResolver,
        uri: Uri,
    ): Int {
        return try {
            resolver.openInputStream(uri)?.use { stream ->
                ExifInterface(stream).getAttributeInt(
                    ExifInterface.TAG_ORIENTATION,
                    ExifInterface.ORIENTATION_NORMAL,
                )
            } ?: ExifInterface.ORIENTATION_NORMAL
        } catch (ce: CancellationException) {
            throw ce
        } catch (_: Throwable) {
            ExifInterface.ORIENTATION_NORMAL
        }
    }

    internal fun applyTransform(src: Bitmap, orientation: Int): Bitmap {
        val t = PhotoLibrary.transform(orientation)
        if (t.rotationDeg == 0 && !t.flipH && !t.flipV) return src
        val matrix = Matrix().apply {
            if (t.rotationDeg != 0) postRotate(t.rotationDeg.toFloat())
            if (t.flipH || t.flipV) {
                postScale(if (t.flipH) -1f else 1f, if (t.flipV) -1f else 1f)
            }
        }
        return Bitmap.createBitmap(src, 0, 0, src.width, src.height, matrix, true)
    }

    private fun parseExifDateMs(raw: String?): Long {
        val trimmed = raw?.trim()?.takeIf { it.isNotEmpty() } ?: return 0L
        if (trimmed.startsWith("0000")) return 0L
        val candidates = if (trimmed.length > 19) listOf(trimmed, trimmed.take(19)) else listOf(trimmed)
        for (pattern in EXIF_DATE_PATTERNS) {
            val fmt = SimpleDateFormat(pattern, Locale.US).apply { isLenient = false }
            for (text in candidates) {
                try {
                    val parsed = fmt.parse(text)?.time
                    if (parsed != null && parsed >= 0L) return parsed
                } catch (_: Throwable) {
                }
            }
        }
        return 0L
    }

    private val EXIF_DATE_PATTERNS = arrayOf(
        "yyyy:MM:dd HH:mm:ss",
        "yyyy-MM-dd HH:mm:ss",
    )
}

/**
 * Memory-bounded, cancellable bitmap loader for Photo Picker URIs.
 * Decodes off the main thread with bounded parallelism, applies EXIF orientation, and caches by byte size.
 */
class PhotoLoader(
    ctx: Context,
    private val maxBytes: Int = DEFAULT_MAX_BYTES,
) {
    private val appContext: Context = ctx.applicationContext ?: ctx
    private val cacheLimitBytes = maxBytes.coerceAtLeast(1)
    private val tooLargeUris: MutableSet<String> = Collections.synchronizedSet(HashSet())
    private val cache = object : LruCache<String, Bitmap>(cacheLimitBytes) {
        override fun sizeOf(key: String, value: Bitmap): Int =
            value.allocationByteCount.coerceAtLeast(1)
    }

    /** Gives memory back under pressure (DL-12); held here, registered weakly. */
    private val trimmer = com.zinccast.app.core.MemoryTrim.Trimmable { level ->
        if (level == com.zinccast.app.core.MemoryTrim.Level.CLEAR) {
            cache.evictAll()
        } else {
            cache.trimToSize(cache.maxSize() / 2)
        }
    }

    init {
        com.zinccast.app.core.MemoryTrim.register(trimmer)
    }

    suspend fun load(uri: String, reqW: Int, reqH: Int, thumbnail: Boolean): Bitmap? {
        if (uri.isBlank() || reqW <= 0 || reqH <= 0) return null
        val key = cacheKey(uri, reqW, reqH, thumbnail)
        cache.get(key)?.let { return it }
        if (thumbnail) return decode(uri, reqW, reqH, thumbnail, key)
        // Full-size decodes can need up to 64 MiB each before downscaling: one at a time app-wide.
        return PhotoMedia.fullDecodeGate.withPermit {
            cache.get(key) ?: decode(uri, reqW, reqH, thumbnail = false, key = key)
        }
    }

    /** True when the last failed full load of [uri] failed because the photo is too large to show. */
    fun wasTooLarge(uri: String): Boolean = uri in tooLargeUris

    private suspend fun decode(uri: String, reqW: Int, reqH: Int, thumbnail: Boolean, key: String): Bitmap? {
        return withContext(loaderDispatcher) {
            cache.get(key)?.let { return@withContext it }
            if (!thumbnail) tooLargeUris.remove(uri)

            var decoded: Bitmap? = null
            var result: Bitmap? = null
            try {
                coroutineContext.ensureActive()
                val parsedUri = Uri.parse(uri)
                val resolver = appContext.contentResolver

                val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                val boundsStream = resolver.openInputStream(parsedUri) ?: return@withContext null
                boundsStream.use { BitmapFactory.decodeStream(it, null, bounds) }
                if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return@withContext null

                coroutineContext.ensureActive()
                val orientation = PhotoMedia.readExifOrientation(resolver, parsedUri)
                val (dispW, dispH) = PhotoLibrary.orientedSize(bounds.outWidth, bounds.outHeight, orientation)
                val maxPixels = if (thumbnail) PhotoLibrary.MAX_THUMB_PIXELS else PhotoLibrary.MAX_DECODE_PIXELS
                val sampleSize = PhotoLibrary.sampleSizeFor(dispW, dispH, reqW, reqH, maxPixels)

                coroutineContext.ensureActive()
                val decodeOpts = BitmapFactory.Options().apply {
                    inSampleSize = sampleSize
                    inPreferredConfig = if (thumbnail) Bitmap.Config.RGB_565 else Bitmap.Config.ARGB_8888
                }
                val decodeStream = resolver.openInputStream(parsedUri) ?: return@withContext null
                decoded = decodeStream.use { BitmapFactory.decodeStream(it, null, decodeOpts) }
                    ?: return@withContext null

                coroutineContext.ensureActive()
                val (decodedDispW, decodedDispH) = PhotoLibrary.orientedSize(
                    decoded.width,
                    decoded.height,
                    orientation,
                )
                val (fitDispW, fitDispH) = PhotoLibrary.fitSize(decodedDispW, decodedDispH, reqW, reqH)
                val fitLong = maxOf(fitDispW, fitDispH)
                val decodedLong = maxOf(decoded.width, decoded.height)
                if (fitLong > 0 && decodedLong > fitLong * DOWNSCALE_TRIGGER_RATIO) {
                    val (targetRawW, targetRawH) = PhotoLibrary.orientedSize(fitDispW, fitDispH, orientation)
                    if (targetRawW > 0 && targetRawH > 0 &&
                        (targetRawW < decoded.width || targetRawH < decoded.height)
                    ) {
                        val scaled = Bitmap.createScaledBitmap(decoded, targetRawW, targetRawH, true)
                        if (scaled !== decoded) {
                            decoded.recycle()
                        }
                        decoded = scaled
                    }
                }

                if (exceedsBitmapCap(decoded)) {
                    if (!thumbnail) tooLargeUris.add(uri)
                    return@withContext null
                }

                coroutineContext.ensureActive()
                val transformed = PhotoMedia.applyTransform(decoded, orientation)
                if (transformed !== decoded) {
                    decoded.recycle()
                }
                decoded = null
                result = transformed

                if (exceedsBitmapCap(transformed)) {
                    if (!thumbnail) tooLargeUris.add(uri)
                    return@withContext null
                }

                coroutineContext.ensureActive()
                if (transformed.allocationByteCount <= cacheLimitBytes) {
                    cache.put(key, transformed)
                }
                result = null
                transformed
            } catch (ce: CancellationException) {
                throw ce
            } catch (_: OutOfMemoryError) {
                if (!thumbnail) tooLargeUris.add(uri)
                null
            } catch (_: Throwable) {
                null
            } finally {
                decoded?.recycle()
                result?.recycle()
            }
        }
    }

    fun clear() {
        cache.evictAll()
        tooLargeUris.clear()
    }

    private fun exceedsBitmapCap(bitmap: Bitmap): Boolean =
        bitmap.byteCount > MAX_BITMAP_BYTES || bitmap.allocationByteCount > MAX_BITMAP_BYTES

    private fun cacheKey(uri: String, reqW: Int, reqH: Int, thumbnail: Boolean): String =
        "$uri|$reqW|$reqH|${if (thumbnail) 1 else 0}"

    companion object {
        const val DEFAULT_MAX_BYTES = 24 * 1024 * 1024
        const val MAX_BITMAP_BYTES = 64 * 1024 * 1024
        private const val DOWNSCALE_TRIGGER_RATIO = 1.5
        private const val MAX_CONCURRENT_LOADS = 3

        @OptIn(ExperimentalCoroutinesApi::class)
        private val loaderDispatcher = Dispatchers.IO.limitedParallelism(MAX_CONCURRENT_LOADS)
    }
}
