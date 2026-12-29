package com.zinccast.app.player

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns

/** Finds out what a file from another app goes by ([PlaybackKeys.know]): the app may give it a new address each time. */
object PhoneFileNames {
    /** Worker thread only. A file in the phone's own library has a lasting address and needs nothing. */
    fun learn(context: Context, url: String) {
        if (!url.startsWith("content://", ignoreCase = true) || PlaybackKeys.knows(url)) return
        val uri = Uri.parse(url)
        if (uri.authority == "media") return
        try {
            context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE), null, null, null)?.use { c ->
                if (!c.moveToFirst()) return
                val name = c.getColumnIndex(OpenableColumns.DISPLAY_NAME).takeIf { it >= 0 }?.let(c::getString)
                val size = c.getColumnIndex(OpenableColumns.SIZE).takeIf { it >= 0 && !c.isNull(it) }?.let(c::getLong) ?: 0
                // Without a size, two episodes that are both called "video.mp4" would pass for one.
                if (!name.isNullOrBlank() && size > 0) PlaybackKeys.know(url, name, size)
            }
        } catch (_: RuntimeException) {
            // No permission any more, or that app's own error: it goes by its address.
        }
    }
}
