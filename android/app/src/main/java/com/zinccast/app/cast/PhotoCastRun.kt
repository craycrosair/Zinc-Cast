package com.zinccast.app.cast

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Job

/**
 * Ties the caller of a photo cast (one photo, or the slideshow) to the job that shares the photo and
 * sends it. When the caller gives up (Stop, pause, a newer photo, the TV gone), that job goes too,
 * so the TV never shows a photo after Stop; a newer cast's job is left alone. Main thread only.
 */
class PhotoCastRun {
    private var running: Pair<CompletableDeferred<Boolean>, Job>? = null

    /** The cast that will complete [result] runs as [job]. */
    fun started(result: CompletableDeferred<Boolean>, job: Job) { running = result to job }

    /** Whether the photo reached the TV. [onCancelled] gets the job this call had to stop. */
    suspend fun await(result: CompletableDeferred<Boolean>, onCancelled: (Job) -> Unit): Boolean = try {
        result.await()
    } catch (e: CancellationException) {
        running?.takeIf { it.first === result }?.second?.let { it.cancel(); onCancelled(it) }
        throw e
    } finally {
        if (running?.first === result) running = null
    }
}
