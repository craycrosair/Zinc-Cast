package com.zinccast.app.cast

import android.net.Uri
import android.os.ParcelFileDescriptor
import android.util.Log
import com.zinccast.app.ZincApplication
import com.zinccast.app.player.PlaybackKeys
import com.zinccast.app.player.PlaybackMemory
import com.zinccast.app.player.SoftSound
import com.zinccast.app.player.SubtitleLibrary
import com.zinccast.core.OwnedFile
import com.zinccast.core.ZincException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.util.concurrent.atomic.AtomicReference

/**
 * Hands a file on this phone to a TV: as it is, with the chosen tracks, or with its sound converted.
 * Used by the main screen, and by [TvAlone] when there is no screen.
 */
class PhoneSender(
    private val app: ZincApplication,
    private val films: PhoneFilms,
    /** Something the person should know; from any thread. */
    private val note: (String) -> Unit,
) {
    private val context get() = app

    /**
     * Opens a phone file (or sanitized cast-copy JPEG in `cacheDir/cast/`) and shares it through
     * the engine's local media server: with the selected DLNA TV, or with the receiver at
     * [peerAddress] (a Chromecast, Batch C2). The descriptor's ownership moves to the engine (it
     * closes it when the share ends). Returns the served URL and the file's MIME type, if known.
     */
    suspend fun share(
        contentUri: String,
        title: String,
        isAudio: Boolean = false,
        peerAddress: String? = null,
        /** What to change in the file on its way, so that a TV plays the chosen sound. */
        patches: List<FilmTracks.Patch> = emptyList(),
    ): Pair<String, String?> {
        val uri = Uri.parse(contentUri)
        // Owns the descriptor from detachFd on (DL-23, ADR-0002): adopted synchronously, so a
        // cancellation at any later point can't leak it. A share takes it exactly once; discard()
        // is idempotent and only closes a descriptor no share took.
        val owned = AtomicReference<OwnedFile?>(null)
        try {
            val mime = withContext(Dispatchers.IO) {
                val (pfd, resolvedMime) = if (uri.scheme.equals("file", ignoreCase = true)) {
                    val castDir = File(context.cacheDir, "cast").canonicalFile
                    val targetFile = uri.path?.let { File(it).canonicalFile }
                        ?: throw SecurityException("Invalid cast file URI")
                    val castPrefix = castDir.path.let { if (it.endsWith(File.separator)) it else it + File.separator }
                    if (!targetFile.path.startsWith(castPrefix) || !targetFile.isFile) {
                        throw SecurityException("Cast file outside cacheDir/cast")
                    }
                    ParcelFileDescriptor.open(targetFile, ParcelFileDescriptor.MODE_READ_ONLY) to PHOTO_MIME
                } else {
                    // Resolve the type first: nothing that can throw may run between open and detachFd.
                    val type = context.contentResolver.getType(uri)
                    val opened = context.contentResolver.openFileDescriptor(uri, "r")
                        ?: throw ZincException.UnsupportedMedia(if (isAudio) "This file can't be opened." else "This video can't be opened.")
                    val file = if (patches.isEmpty()) opened else try {
                        PatchedFile.open(context, opened, patches)
                    } catch (e: IOException) {
                        Log.w(TAG, "tracks not chosen: ${e.javaClass.simpleName}")
                        note(NOT_PASSED_ON)
                        context.contentResolver.openFileDescriptor(uri, "r") ?: throw ZincException.UnsupportedMedia("This video can't be opened.")
                    }
                    file to type
                }
                val detached = pfd.detachFd()
                // No suspension point between detachFd and adopt: Rust owns it from here.
                val file = try {
                    OwnedFile.adopt(detached)
                } catch (t: Throwable) {
                    runCatching { ParcelFileDescriptor.adoptFd(detached).close() }
                    throw t
                }
                if (!owned.compareAndSet(null, file)) {
                    file.discard(); file.destroy()
                    throw CancellationException("Duplicate fd in share")
                }
                resolvedMime
            }
            currentCoroutineContext().ensureActive()
            val file = owned.get() ?: throw CancellationException("Missing fd in share")
            val served = if (peerAddress == null) {
                app.engine.shareFile(file, mime, title)
            } else {
                app.engine.shareFileTo(file, mime, title, peerAddress)
            }
            app.phoneShares.record(served, contentUri)
            return served to mime
        } finally {
            // Closes the descriptor only if no share took it (refused, cancelled, failed), then
            // frees the handle; the share itself keeps the taken file open until it ends.
            owned.getAndSet(null)?.let { f -> runCatching { f.discard() }; f.destroy() }
        }
    }

    /** Opens the film at [url] to convert its sound, in the language chosen for it; null if this phone can't. */
    suspend fun openFilm(url: String): FilmConverter? {
        val memory = PlaybackMemory.shared(context)
        withContext(Dispatchers.IO) { memory.load() }
        val languages = listOfNotNull(memory.get(PlaybackKeys.of(url))?.audioLanguage) + memory.preferredAudioLanguages()
        // The same film as Media3 sees it: counted among the sounds that this phone converts.
        val nth = films.sound(url)?.let { chosen -> films.of(url)?.sounds?.filter { SoftSound.supports(it.mime) }?.indexOf(chosen) }
        return FilmConverter.open(context, url, languages, 0, nth?.takeIf { it >= 0 })
    }

    /** Casts [film]; the app goes on converting it for as long as the TV asks, also without this screen. */
    suspend fun castFilm(film: FilmConverter, url: String, title: String, startAtMs: Long, subtitles: CastSubtitleSource.ForTv?): Boolean {
        val converted = try {
            film.film()
        } catch (e: ZincException) {
            film.release()
            throw e
        }
        app.launchInApp { try { film.serve(converted) } finally { converted.destroy() } }
        var cast = false
        try {
            return app.engine.castConverted(converted, title, url, startAtMs.toULong(), subtitles?.data, subtitles?.offsetMs ?: 0).also { cast = true }
        } finally {
            if (!cast) runCatching { converted.end() }
        }
    }

    /** The subtitles last chosen for [url], to go along to a DLNA TV. */
    suspend fun subtitles(url: String): CastSubtitleSource.Result = withContext(Dispatchers.IO) {
        CastSubtitleSource(
            PlaybackMemory.shared(context).also { it.load() },
            CastSubtitleSource.Files.Of(SubtitleLibrary(File(context.filesDir, "subtitles"))),
            inside = films::inside,
            attach = { _, _, _ -> emptyList() }, // only a Chromecast fetches them by themselves
        ).prepare(url, chromecast = false, servedUrl = null)
    }

    private companion object {
        const val TAG = "ZincCast"
        const val PHOTO_MIME = "image/jpeg"
        const val NOT_PASSED_ON = "This phone couldn't pass on your choice, so the TV picks the sound and subtitles."
    }
}
