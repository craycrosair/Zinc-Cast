package com.zinccast.app.core

import android.Manifest
import android.content.ActivityNotFoundException
import android.content.ComponentName
import android.content.ContentUris
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.database.ContentObserver
import android.database.Cursor
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.provider.MediaStore
import androidx.core.content.ContextCompat
import androidx.core.net.toUri
import com.zinccast.app.OpenVideoActivity
import com.zinccast.app.model.LocalVideo
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** "Play on this phone": hands the stream to the user's video player. Returns false if none exists. */
object PhonePlayback {
    fun play(context: Context, url: String, title: String?, mime: String? = null, grantRead: Boolean = true): Boolean {
        val uri = Uri.parse(url)
        val type = mime ?: when {
            url.contains(".m3u8", true) -> "application/x-mpegURL"
            Input.mediaKind(url) in listOf("MP3", "AAC", "M4A", "FLAC", "OGG") -> "audio/*"
            else -> "video/*"
        }
        val intent = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(uri, type)
            if (title != null) putExtra(Intent.EXTRA_TITLE, title)
            if (grantRead && uri.scheme == "content") addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        return try {
            context.startActivity(Intent.createChooser(intent, "Play on this phone")
                // Another player: Zinc Cast itself is where the person comes from.
                .putExtra(Intent.EXTRA_EXCLUDE_COMPONENTS, arrayOf(ComponentName(context, OpenVideoActivity::class.java)))); true
        } catch (_: ActivityNotFoundException) {
            false
        } catch (_: RuntimeException) {
            false
        }
    }
}

/** MediaStore access for Library › Local media (L1–L3). */
object LocalMedia {
    val permission: String =
        if (Build.VERSION.SDK_INT >= 33) Manifest.permission.READ_MEDIA_VIDEO else Manifest.permission.READ_EXTERNAL_STORAGE

    fun hasPermission(context: Context) =
        ContextCompat.checkSelfPermission(context, permission) == PackageManager.PERMISSION_GRANTED

    private fun collectionUri(): Uri =
        if (Build.VERSION.SDK_INT >= 29) MediaStore.Video.Media.getContentUri(MediaStore.VOLUME_EXTERNAL)
        else MediaStore.Video.Media.EXTERNAL_CONTENT_URI

    suspend fun scan(context: Context): List<LocalVideo> = withContext(Dispatchers.IO) {
        val collection = collectionUri()
        val proj = arrayOf(
            MediaStore.Video.Media._ID,
            MediaStore.Video.Media.DISPLAY_NAME,
            MediaStore.Video.Media.DURATION,
            MediaStore.Video.Media.SIZE,
            MediaStore.Video.Media.MIME_TYPE,
            MediaStore.Video.Media.DATE_MODIFIED,
            MediaStore.Video.Media.BUCKET_DISPLAY_NAME,
            MediaStore.Video.Media.WIDTH,
            MediaStore.Video.Media.HEIGHT,
            MediaStore.Video.Media.BUCKET_ID,
        )
        val out = mutableListOf<LocalVideo>()
        val cursor = context.contentResolver.query(
            collection, proj, null, null, "${MediaStore.Video.Media.DATE_MODIFIED} DESC"
        ) ?: throw IllegalStateException("MediaStore unavailable")
        cursor.use { c ->
            val id = c.getColumnIndexOrThrow(proj[0])
            val name = c.getColumnIndex(proj[1])
            val dur = c.getColumnIndex(proj[2])
            val size = c.getColumnIndex(proj[3])
            val mime = c.getColumnIndex(proj[4])
            val modified = c.getColumnIndex(proj[5])
            val bucket = c.getColumnIndex(proj[6])
            val width = c.getColumnIndex(proj[7])
            val height = c.getColumnIndex(proj[8])
            val bucketId = c.getColumnIndex(proj[9])
            while (c.moveToNext()) {
                val vid = c.getLong(id)
                out += LocalVideo(
                    id = vid,
                    uri = ContentUris.withAppendedId(collection, vid).toString(),
                    title = c.optString(name)?.substringBeforeLast('.') ?: "Video",
                    durationMs = c.optLong(dur),
                    sizeBytes = c.optLong(size),
                    mime = c.optString(mime),
                    folder = c.optString(bucket) ?: "",
                    dateModifiedSec = c.optLong(modified),
                    width = c.optInt(width),
                    height = c.optInt(height),
                    bucketId = c.optString(bucketId) ?: "",
                )
            }
        }
        out
    }

    fun observe(context: Context, onChange: () -> Unit): ContentObserver {
        val observer = object : ContentObserver(Handler(Looper.getMainLooper())) {
            override fun onChange(selfChange: Boolean) {
                onChange()
            }
        }
        context.contentResolver.registerContentObserver(collectionUri(), true, observer)
        return observer
    }

    fun unobserve(context: Context, o: ContentObserver) {
        try {
            context.contentResolver.unregisterContentObserver(o)
        } catch (_: IllegalArgumentException) {
        }
    }

    private fun Cursor.optString(col: Int): String? = if (col >= 0 && !isNull(col)) getString(col) else null
    private fun Cursor.optLong(col: Int): Long = if (col >= 0 && !isNull(col)) getLong(col) else 0L
    private fun Cursor.optInt(col: Int): Int = if (col >= 0 && !isNull(col)) getInt(col) else 0
}

/** Whether the phone currently has a network that claims internet access (offline state). */
object Connectivity {
    fun isOnline(context: Context): Boolean {
        val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? android.net.ConnectivityManager ?: return true
        val caps = cm.getNetworkCapabilities(cm.activeNetwork ?: return false) ?: return false
        return caps.hasCapability(android.net.NetworkCapabilities.NET_CAPABILITY_INTERNET)
    }
}

/** "Open in official app" for restricted services: an ACTION_VIEW hand-off to a non-browser app, never to a browser. */
object OfficialApp {
    fun open(context: Context, pageUrl: String): Boolean {
        val url = RestrictedSites.officialAppUrl(pageUrl) ?: return false
        val intent = Intent(Intent.ACTION_VIEW, url.toUri()).addCategory(Intent.CATEGORY_BROWSABLE)
        return try {
            if (Build.VERSION.SDK_INT >= 30) {
                intent.addFlags(Intent.FLAG_ACTIVITY_REQUIRE_NON_BROWSER)
                context.startActivity(intent)
                true
            } else {
                val pm = context.packageManager
                val browserIntent = Intent(Intent.ACTION_VIEW, "https://example.com/".toUri()).addCategory(Intent.CATEGORY_BROWSABLE)
                val browserComponents = pm.queryIntentActivities(browserIntent, PackageManager.MATCH_DEFAULT_ONLY)
                    .mapNotNull { it.activityInfo?.let { ai -> ComponentName(ai.packageName, ai.name) } }
                    .toMutableSet()
                val targetResolves = pm.queryIntentActivities(intent, PackageManager.MATCH_DEFAULT_ONLY)
                targetResolves.forEach { res ->
                    val ai = res.activityInfo
                    if (ai != null && ai.packageName == context.packageName) {
                        browserComponents.add(ComponentName(ai.packageName, ai.name))
                    }
                }
                val hasOutside = targetResolves.any { res ->
                    val ai = res.activityInfo
                    ai != null && ComponentName(ai.packageName, ai.name) !in browserComponents
                }
                if (!hasOutside) return false
                context.startActivity(
                    Intent.createChooser(intent, "Open in app")
                        .putExtra(Intent.EXTRA_EXCLUDE_COMPONENTS, browserComponents.toTypedArray())
                )
                true
            }
        } catch (_: ActivityNotFoundException) {
            false
        } catch (_: RuntimeException) {
            false
        }
    }
}
