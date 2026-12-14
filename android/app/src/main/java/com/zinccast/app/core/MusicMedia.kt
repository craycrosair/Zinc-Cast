package com.zinccast.app.core

import android.Manifest
import android.content.ContentUris
import android.content.Context
import android.content.pm.PackageManager
import android.database.ContentObserver
import android.database.Cursor
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.MediaMetadataRetriever
import android.os.Build
import android.os.CancellationSignal
import android.os.Handler
import android.os.Looper
import android.os.OperationCanceledException
import android.provider.MediaStore
import android.util.LruCache
import android.util.Size
import androidx.core.content.ContextCompat
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.launch
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext

/** MediaStore audio access and change observation for the Music destination (D-12). */
object MusicMedia {
    val permission: String =
        if (Build.VERSION.SDK_INT >= 33) Manifest.permission.READ_MEDIA_AUDIO
        else Manifest.permission.READ_EXTERNAL_STORAGE

    fun hasPermission(ctx: Context): Boolean =
        ContextCompat.checkSelfPermission(ctx, permission) == PackageManager.PERMISSION_GRANTED

    /** Queries MediaStore audio tracks. Caller must invoke on a background/IO thread. */
    fun scan(ctx: Context): List<LocalTrack> {
        val collection = MediaStore.Audio.Media.EXTERNAL_CONTENT_URI
        val projection = arrayOf(
            MediaStore.Audio.Media._ID,
            MediaStore.Audio.Media.TITLE,
            MediaStore.Audio.Media.ARTIST,
            MediaStore.Audio.Media.ARTIST_ID,
            MediaStore.Audio.Media.ALBUM,
            MediaStore.Audio.Media.ALBUM_ID,
            MediaStore.Audio.Media.DURATION,
            MediaStore.Audio.Media.TRACK,
            MediaStore.Audio.Media.YEAR,
            MediaStore.Audio.Media.DATE_ADDED,
            MediaStore.Audio.Media.SIZE,
            MediaStore.Audio.Media.MIME_TYPE,
        )
        val selection = "${MediaStore.Audio.Media.IS_MUSIC} != 0"
        val cursor = ctx.contentResolver.query(
            collection,
            projection,
            selection,
            null,
            "${MediaStore.Audio.Media.DATE_ADDED} DESC",
        ) ?: throw IllegalStateException("MediaStore unavailable")

        val out = ArrayList<LocalTrack>()
        cursor.use { c ->
            val idCol = c.getColumnIndexOrThrow(projection[0])
            val titleCol = c.getColumnIndex(projection[1])
            val artistCol = c.getColumnIndex(projection[2])
            val artistIdCol = c.getColumnIndex(projection[3])
            val albumCol = c.getColumnIndex(projection[4])
            val albumIdCol = c.getColumnIndex(projection[5])
            val durationCol = c.getColumnIndex(projection[6])
            val trackCol = c.getColumnIndex(projection[7])
            val yearCol = c.getColumnIndex(projection[8])
            val dateAddedCol = c.getColumnIndex(projection[9])
            val sizeCol = c.getColumnIndex(projection[10])
            val mimeCol = c.getColumnIndex(projection[11])

            while (c.moveToNext()) {
                val id = c.getLong(idCol)
                out.add(
                    LocalTrack(
                        id = id,
                        uri = ContentUris.withAppendedId(collection, id).toString(),
                        title = MusicLibrary.normalizeMeta(c.optString(titleCol), "Untitled"),
                        artist = MusicLibrary.normalizeMeta(c.optString(artistCol), MusicLibrary.UNKNOWN_ARTIST),
                        artistId = c.optLong(artistIdCol),
                        album = MusicLibrary.normalizeMeta(c.optString(albumCol), MusicLibrary.UNKNOWN_ALBUM),
                        albumId = c.optLong(albumIdCol),
                        durationMs = c.optLong(durationCol).coerceAtLeast(0L),
                        trackNumber = c.optInt(trackCol),
                        year = c.optInt(yearCol).coerceAtLeast(0),
                        dateAddedSec = c.optLong(dateAddedCol).coerceAtLeast(0L),
                        sizeBytes = c.optLong(sizeCol).coerceAtLeast(0L),
                        mime = c.optString(mimeCol)?.takeIf { it.isNotBlank() },
                    )
                )
            }
        }
        return out
    }

    fun observe(ctx: Context, onChange: () -> Unit): ContentObserver {
        val observer = object : ContentObserver(Handler(Looper.getMainLooper())) {
            override fun onChange(selfChange: Boolean) {
                onChange()
            }
        }
        ctx.contentResolver.registerContentObserver(
            MediaStore.Audio.Media.EXTERNAL_CONTENT_URI,
            true,
            observer,
        )
        return observer
    }

    fun unobserve(ctx: Context, o: ContentObserver) {
        try {
            ctx.contentResolver.unregisterContentObserver(o)
        } catch (_: IllegalArgumentException) {
        }
    }

    private fun Cursor.optString(col: Int): String? = if (col >= 0 && !isNull(col)) getString(col) else null
    private fun Cursor.optLong(col: Int): Long = if (col >= 0 && !isNull(col)) getLong(col) else 0L
    private fun Cursor.optInt(col: Int): Int = if (col >= 0 && !isNull(col)) getInt(col) else 0
}

/**
 * Memory-bounded loader for album and embedded track artwork.
 * Decodes off the main thread, caches hits by byte size, and remembers missing artwork for the session.
 */
class ArtworkLoader(
    ctx: Context,
    maxBytes: Int = DEFAULT_MAX_BYTES,
) {
    private val appContext: Context = ctx.applicationContext ?: ctx
    private val cache = object : LruCache<String, Bitmap>(maxBytes.coerceAtLeast(1)) {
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

    private val missingLock = Any()
    private val missing = object : LinkedHashMap<String, Boolean>(MAX_MISSING_ENTRIES, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Boolean>?): Boolean =
            size > MAX_MISSING_ENTRIES
    }

    suspend fun load(trackId: Long, albumId: Long, sizePx: Int): Bitmap? {
        if (sizePx <= 0 || (trackId <= 0L && albumId <= 0L)) return null
        val key = cacheKey(trackId, albumId, sizePx)
        cache.get(key)?.let { return it }
        if (isMissing(key)) return null

        return withContext(artworkDispatcher) {
            cache.get(key)?.let { return@withContext it }
            if (isMissing(key)) return@withContext null

            val signal = CancellationSignal()
            // Cancel the platform load as soon as this coroutine is cancelled (not only on completion): the watcher
            // runs Unconfined, so its finally executes on the cancelling thread even while this thread is blocked.
            val watcher = launch(Dispatchers.Unconfined) {
                try { awaitCancellation() } finally { signal.cancel() }
            }
            try {
                ensureActive()
                val bitmap = try {
                    loadBitmap(trackId, albumId, sizePx, signal)
                } catch (ce: CancellationException) {
                    throw ce
                } catch (oce: OperationCanceledException) {
                    if (!isActive || signal.isCanceled) {
                        throw CancellationException("Artwork load cancelled", oce)
                    }
                    null
                } catch (_: Throwable) {
                    null
                }

                if (bitmap != null) {
                    cache.put(key, bitmap)
                }
                if (!isActive || signal.isCanceled) {
                    throw CancellationException("Artwork load cancelled")
                }
                if (bitmap == null) {
                    markMissing(key)
                }
                bitmap
            } finally {
                watcher.cancel()
            }
        }
    }

    fun clear() {
        cache.evictAll()
        synchronized(missingLock) {
            missing.clear()
        }
    }

    private fun loadBitmap(
        trackId: Long,
        albumId: Long,
        sizePx: Int,
        signal: CancellationSignal,
    ): Bitmap? {
        if (signal.isCanceled) return null
        if (Build.VERSION.SDK_INT >= 29) {
            val resolver = appContext.contentResolver
            val target = Size(sizePx, sizePx)
            if (albumId > 0L) {
                val albumUri = ContentUris.withAppendedId(MediaStore.Audio.Albums.EXTERNAL_CONTENT_URI, albumId)
                val albumBmp = try {
                    resolver.loadThumbnail(albumUri, target, signal)
                } catch (oce: OperationCanceledException) {
                    throw oce
                } catch (_: Throwable) {
                    null
                }
                if (albumBmp != null) return albumBmp
                if (signal.isCanceled) return null
            }
            if (trackId > 0L) {
                val trackUri = ContentUris.withAppendedId(MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, trackId)
                val trackBmp = try {
                    resolver.loadThumbnail(trackUri, target, signal)
                } catch (oce: OperationCanceledException) {
                    throw oce
                } catch (_: Throwable) {
                    null
                }
                if (trackBmp != null) return trackBmp
            }
            return null
        }

        if (trackId <= 0L || signal.isCanceled) return null
        val trackUri = ContentUris.withAppendedId(MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, trackId)
        val retriever = MediaMetadataRetriever()
        return try {
            retriever.setDataSource(appContext, trackUri)
            if (signal.isCanceled) return null
            val embedded = retriever.embeddedPicture ?: return null
            if (signal.isCanceled) return null
            decodeSampledBitmap(embedded, sizePx)
        } catch (_: Throwable) {
            null
        } finally {
            try {
                retriever.release()
            } catch (_: Throwable) {
            }
        }
    }

    private fun decodeSampledBitmap(bytes: ByteArray, sizePx: Int): Bitmap? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null

        var sampleSize = 1
        while (bounds.outWidth / sampleSize > sizePx || bounds.outHeight / sampleSize > sizePx) {
            sampleSize *= 2
        }
        val opts = BitmapFactory.Options().apply { inSampleSize = sampleSize }
        return BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts)
    }

    private fun cacheKey(trackId: Long, albumId: Long, sizePx: Int): String =
        if (albumId > 0L) "$albumId:$sizePx" else "track:$trackId:$sizePx"

    private fun isMissing(key: String): Boolean = synchronized(missingLock) {
        missing.containsKey(key)
    }

    private fun markMissing(key: String) {
        synchronized(missingLock) {
            missing[key] = true
        }
    }

    companion object {
        const val DEFAULT_MAX_BYTES = 8 * 1024 * 1024
        private const val MAX_MISSING_ENTRIES = 1024
        private const val MAX_CONCURRENT_LOADS = 4
        private val artworkDispatcher = Dispatchers.IO.limitedParallelism(MAX_CONCURRENT_LOADS)
    }
}
