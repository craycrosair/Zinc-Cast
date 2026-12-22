package com.zinccast.app.core

import android.content.Context
import android.net.Uri
import android.os.CancellationSignal
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference

/**
 * Where a full-size decode reads a photo from. Only one such decode runs at a time, app-wide, so a
 * photo that the picker's cloud provider still has to download is fetched whole first: waiting for
 * the network happens before the turn is taken, and never holds up the next photo (DL-25).
 */
internal object PhotoSource {
    private const val DIR = "photo-in"
    private const val ON_DEVICE_PROVIDER = "com.android.providers.media.photopicker"
    private const val MAX_BYTES = 256L * 1024 * 1024
    private val counter = AtomicLong()
    private var emptied = false

    /** False for a picker photo of any other provider, and for anything that isn't the media store. */
    fun isOnDevice(uri: String): Boolean {
        if (uri.startsWith("file://")) return true
        val path = uri.removePrefix("content://media/")
        return path != uri && (!path.startsWith("picker") || "/$ON_DEVICE_PROVIDER/" in path)
    }

    /** Runs [block] with a way to open [uri] as often as it needs. */
    suspend fun <T> use(ctx: Context, uri: Uri, block: suspend (open: () -> InputStream?) -> T): T {
        val resolver = ctx.contentResolver
        val direct = { resolver.openInputStream(uri) }
        if (isOnDevice(uri.toString())) return block(direct)
        val file = withContext(Dispatchers.IO) { File(folder(ctx), "${counter.incrementAndGet()}") }
        try {
            val signal = CancellationSignal()
            val fetched = fetch(file, onCancel = signal::cancel) {
                resolver.openAssetFileDescriptor(uri, "r", signal)?.createInputStream()
            }
            // Too big, or no space for it: read it from where it is, as slowly as that may be.
            return block(if (fetched) ({ file.inputStream() }) else direct)
        } finally {
            withContext(NonCancellable + Dispatchers.IO) { file.delete() }
        }
    }

    /**
     * Copies what [open] gives to [file]. When the caller gives up, [onCancel] runs and the stream is
     * closed under a read that is still waiting. False when the copy failed or is over [maxBytes].
     */
    suspend fun fetch(file: File, onCancel: () -> Unit, maxBytes: Long = MAX_BYTES, open: () -> InputStream?): Boolean = coroutineScope {
        val stream = AtomicReference<InputStream?>()
        // Unconfined: its finally runs on the thread that cancels, even while the copy is blocked.
        val watcher = launch(Dispatchers.Unconfined) {
            try { awaitCancellation() } finally { onCancel(); runCatching { stream.get()?.close() } }
        }
        try {
            withContext(Dispatchers.IO) {
                try {
                    val input = open() ?: return@withContext false
                    stream.set(input)
                    input.use { from ->
                        ensureActive()
                        file.outputStream().use { to ->
                            val buffer = ByteArray(64 * 1024)
                            var total = 0L
                            while (true) {
                                val n = from.read(buffer)
                                if (n < 0) break
                                ensureActive()
                                total += n
                                if (total > maxBytes) throw IOException("too large to copy")
                                to.write(buffer, 0, n)
                            }
                        }
                    }
                    true
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    ensureActive() // the read failed because the caller gave up
                    false
                }
            }
        } finally {
            watcher.cancel()
        }
    }

    /** What an earlier run of the app left behind goes on first use. */
    @Synchronized
    private fun folder(ctx: Context): File = File(ctx.cacheDir, DIR).also { dir ->
        if (!emptied) { dir.listFiles()?.forEach { it.delete() }; emptied = true }
        dir.mkdirs()
    }
}
