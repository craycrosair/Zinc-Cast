package com.zinccast.app.cast

import com.zinccast.app.core.queue.QueueItem

/** What the user asked to cast while no TV was connected; it goes out once one is chosen. */
sealed interface PendingCast {
    /** [onPhone] opens it on the phone instead, where that needs more than the address. */
    data class Media(
        val url: String, val title: String, val startAtMs: Long?, val audio: Boolean,
        val onPhone: (() -> Unit)? = null,
    ) : PendingCast
    data class Photo(val item: QueueItem) : PendingCast
    data class Slideshow(val startEntryId: Long) : PendingCast
}

/** Holds at most one [PendingCast]: a newer ask replaces the older one, whatever its kind. */
class PendingCasts {
    var current: PendingCast? = null
        private set

    fun ask(p: PendingCast) { current = p }

    /** The picker was closed without a TV, or the ask was answered another way. */
    fun clear() { current = null }

    /** What to send to the TV that just connected; later connects send nothing. */
    fun take(): PendingCast? = current.also { current = null }
}
