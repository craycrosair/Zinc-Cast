package com.zinccast.app.core

import com.zinccast.app.model.Visit
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import kotlin.coroutines.CoroutineContext

/** "Clear history": gone from the screen at once, and back again if it couldn't be removed for good. */
object HistoryClear {
    /**
     * True once the history is off the disk. Otherwise [restore] got back what [clear] took. Leaving
     * the screen midway doesn't stop it, so the list and the disk can't end up saying different things.
     */
    suspend fun run(
        io: CoroutineContext,
        clear: () -> List<Visit>,
        commit: () -> Boolean,
        restore: (List<Visit>) -> Unit,
        onError: (Exception) -> Unit = {},
    ): Boolean = withContext(NonCancellable) {
        val previous = clear()
        val done = try {
            withContext(io) { commit() }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            onError(e)
            false
        }
        if (!done) restore(previous)
        done
    }

    /** Pages visited since stay in front of the restored ones; each page once. */
    fun merge(newer: List<Visit>, previous: List<Visit>, max: Int): List<Visit> =
        (newer + previous).distinctBy { it.url }.take(max)
}
