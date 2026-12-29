package com.zinccast.app.core

import com.zinccast.app.model.CastRecord
import com.zinccast.app.player.ItemMemory
import com.zinccast.app.player.PlaybackKeys
import com.zinccast.app.player.ResumePolicy

/** How far a video on this phone was watched, here or on a TV: the line under its picture. Pure. */
class WatchProgress(
    private val onPhone: (key: String) -> ItemMemory?,
    onTv: List<CastRecord>,
) {
    private val onTv = onTv.associateBy { it.url }

    /** Where to go on, and how much of the video that is (0 to 1); null if there is nothing to go on with. */
    data class Place(val positionMs: Long, val fraction: Float)

    /** The place in the video at [uri]: the last one, wherever it was watched. */
    fun of(uri: String, durationMs: Long): Place? {
        val phone = onPhone(PlaybackKeys.of(uri))
        val tv = onTv[uri]
        val (position, length) = when {
            tv != null && tv.at > (phone?.updatedAt ?: Long.MIN_VALUE) -> tv.positionMs to (tv.durationMs ?: durationMs)
            phone != null -> phone.positionMs to phone.durationMs.let { if (it > 0) it else durationMs }
            else -> return null
        }
        if (length <= 0 || !ResumePolicy.shouldResume(position, length)) return null
        return Place(position, (position.toFloat() / length).coerceIn(0f, 1f))
    }
}
