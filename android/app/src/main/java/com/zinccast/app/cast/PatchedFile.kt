package com.zinccast.app.cast

import android.content.Context
import android.os.Handler
import android.os.HandlerThread
import android.os.ParcelFileDescriptor
import android.os.ProxyFileDescriptorCallback
import android.os.storage.StorageManager
import android.system.ErrnoException
import android.system.Os
import android.system.OsConstants
import java.io.IOException
import java.io.InterruptedIOException

/**
 * A file on this phone as a TV should get it: the same bytes but for a few [FilmTracks.Patch]es, put
 * in while it is read. Nothing is copied, and whoever reads it can jump about as in the file itself.
 */
object PatchedFile {
    private val handler by lazy { Handler(HandlerThread("patched-file").apply { start() }.looper) }

    /** Takes [file] over: it is closed with the returned descriptor, or right away if this fails. */
    @Throws(IOException::class)
    fun open(context: Context, file: ParcelFileDescriptor, patches: List<FilmTracks.Patch>): ParcelFileDescriptor = try {
        val length = file.statSize
        if (length <= 0) throw IOException("no length")
        val source = object : ProxyFileDescriptorCallback() {
            override fun onGetSize(): Long = length

            override fun onRead(offset: Long, size: Int, data: ByteArray): Int {
                var n = 0
                try {
                    while (n < size) {
                        val k = Os.pread(file.fileDescriptor, data, n, size - n, offset + n)
                        if (k <= 0) break
                        n += k
                    }
                } catch (_: InterruptedIOException) {
                    throw ErrnoException("pread", OsConstants.EIO)
                }
                FilmTracks.apply(patches, offset, data, n)
                return n
            }

            override fun onRelease() { runCatching { file.close() } }
        }
        context.getSystemService(StorageManager::class.java).openProxyFileDescriptor(ParcelFileDescriptor.MODE_READ_ONLY, source, handler)
    } catch (e: IOException) {
        runCatching { file.close() }
        throw e
    }
}
