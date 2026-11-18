package com.zinccast.app.core

import android.Manifest
import android.content.ActivityNotFoundException
import android.content.ContentUris
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.MediaStore
import androidx.core.content.ContextCompat
import com.zinccast.app.model.LocalVideo
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL

/** "Play on this phone": hands the stream to the user's video player. Returns false if none exists. */
object PhonePlayback {
    fun play(context: Context, url: String, title: String?, mime: String? = null): Boolean {
        val uri = Uri.parse(url)
        val type = mime ?: when {
            url.contains(".m3u8", true) -> "application/x-mpegURL"
            Input.mediaKind(url) in listOf("MP3", "AAC", "M4A", "FLAC", "OGG") -> "audio/*"
            else -> "video/*"
        }
        val intent = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(uri, type)
            if (title != null) putExtra(Intent.EXTRA_TITLE, title)
            if (uri.scheme == "content") addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        return try {
            context.startActivity(Intent.createChooser(intent, "Play on this phone")); true
        } catch (_: ActivityNotFoundException) {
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

    suspend fun scan(context: Context): List<LocalVideo> = withContext(Dispatchers.IO) {
        val collection = if (Build.VERSION.SDK_INT >= 29) MediaStore.Video.Media.getContentUri(MediaStore.VOLUME_EXTERNAL)
        else MediaStore.Video.Media.EXTERNAL_CONTENT_URI
        val proj = arrayOf(
            MediaStore.Video.Media._ID, MediaStore.Video.Media.DISPLAY_NAME, MediaStore.Video.Media.DURATION,
            MediaStore.Video.Media.SIZE, MediaStore.Video.Media.MIME_TYPE,
        )
        val out = mutableListOf<LocalVideo>()
        context.contentResolver.query(collection, proj, null, null, "${MediaStore.Video.Media.DATE_MODIFIED} DESC")?.use { c ->
            val id = c.getColumnIndexOrThrow(proj[0]); val name = c.getColumnIndexOrThrow(proj[1])
            val dur = c.getColumnIndexOrThrow(proj[2]); val size = c.getColumnIndexOrThrow(proj[3]); val mime = c.getColumnIndexOrThrow(proj[4])
            while (c.moveToNext()) {
                val vid = c.getLong(id)
                out += LocalVideo(
                    id = vid,
                    uri = ContentUris.withAppendedId(collection, vid).toString(),
                    title = c.getString(name)?.substringBeforeLast('.') ?: "Video",
                    durationMs = c.getLong(dur), sizeBytes = c.getLong(size), mime = c.getString(mime),
                )
            }
        }
        out
    }
}

/** Downloads the user's playlist text with a size cap. Only https (network security config). */
object PlaylistFetcher {
    private const val MAX_BYTES = 8 * 1024 * 1024

    suspend fun fetch(url: String): String = withContext(Dispatchers.IO) {
        val conn = URL(url).openConnection() as HttpURLConnection
        try {
            conn.connectTimeout = 10_000; conn.readTimeout = 20_000
            conn.instanceFollowRedirects = true
            conn.setRequestProperty("User-Agent", "ZincCast")
            val code = conn.responseCode
            if (code !in 200..299) throw IOException("The server answered HTTP $code.")
            conn.inputStream.use { input ->
                val buf = java.io.ByteArrayOutputStream()
                val chunk = ByteArray(16 * 1024)
                while (true) {
                    val n = input.read(chunk); if (n < 0) break
                    buf.write(chunk, 0, n)
                    if (buf.size() > MAX_BYTES) throw IOException("The playlist is larger than 8 MB.")
                }
                buf.toString(Charsets.UTF_8.name())
            }
        } finally {
            conn.disconnect()
        }
    }
}
