package com.zinccast.app.ui.components

import android.content.Context
import android.graphics.Bitmap
import android.net.Uri
import android.os.Build
import android.os.CancellationSignal
import android.util.LruCache
import android.util.Size
import android.view.View
import android.widget.ImageView
import androidx.annotation.RequiresApi
import androidx.lifecycle.findViewTreeLifecycleOwner
import androidx.lifecycle.lifecycleScope
import com.zinccast.app.core.MemoryTrim
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Pictures of the videos on this phone, made by Android and kept for a while (Android 10+). */
object VideoThumbs {
    private val kept = LruCache<String, Bitmap>(60)
    /** Few at a time: a fast scroll would otherwise decode dozens of videos at once. */
    @OptIn(ExperimentalCoroutinesApi::class)
    private val loads = Dispatchers.IO.limitedParallelism(4)

    /** Gives memory back under pressure (DL-12); held here, registered weakly. */
    private val trimmer = MemoryTrim.Trimmable { level ->
        if (level == MemoryTrim.Level.CLEAR) kept.evictAll() else kept.trimToSize(kept.maxSize() / 2)
    }

    init { MemoryTrim.register(trimmer) }

    /**
     * Shows the picture of [uri] in [view] now or when it is ready, unless the view shows another
     * by then. [uri] null clears it. The job ends with the view's lifecycle; cancel it when the view
     * is used for something else. [onShown] gets the picture once it shows.
     */
    fun into(view: ImageView, uri: String?, onShown: ((Bitmap) -> Unit)? = null): Job? {
        val known = uri?.let(kept::get)
        view.tag = uri
        view.setImageBitmap(known)
        if (known != null) onShown?.invoke(known)
        if (known != null || uri == null || !uri.startsWith("content://media/") || Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return null
        val owner = view.findViewTreeLifecycleOwner()
        if (owner == null) { // not on screen yet
            view.addOnAttachStateChangeListener(object : View.OnAttachStateChangeListener {
                override fun onViewAttachedToWindow(v: View) {
                    v.removeOnAttachStateChangeListener(this)
                    if (view.tag == uri && view.findViewTreeLifecycleOwner() != null) into(view, uri, onShown)
                }
                override fun onViewDetachedFromWindow(v: View) = Unit
            })
            return null
        }
        return owner.lifecycleScope.launch {
            val picture = load(view.context, uri) ?: return@launch
            kept.put(uri, picture)
            if (view.tag == uri) { view.setImageBitmap(picture); onShown?.invoke(picture) }
        }
    }

    @RequiresApi(Build.VERSION_CODES.Q)
    private suspend fun load(context: Context, uri: String): Bitmap? = withContext(loads) {
        val signal = CancellationSignal()
        // Runs at once when the row scrolls away, so that the phone stops decoding for it (as ArtworkLoader).
        val watcher = launch(Dispatchers.Unconfined) { try { awaitCancellation() } finally { signal.cancel() } }
        try {
            runCatching { context.contentResolver.loadThumbnail(Uri.parse(uri), Size(480, 270), signal) }.getOrNull()
        } finally {
            watcher.cancel()
        }
    }
}
