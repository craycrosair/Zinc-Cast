package com.zinccast.app.cast

import com.zinccast.app.core.LiveChannel
import com.zinccast.app.core.RestrictedSites
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * The channels that Next and Previous go through on the TV, and the one watched before. It ends as
 * soon as anything else is cast. Main thread only; the activity casts ([ChannelSwitcher]).
 */
class TvChannels {
    /** A channel and the list it is switched in. */
    private class Place(val list: List<LiveChannel>, val index: Int) {
        val channel: LiveChannel get() = list[index]
        fun step(by: Int) = Place(list, Math.floorMod(index + by, list.size))
    }

    private var chosen: Place? = null
    private var onTv: Place? = null
    private var before: Place? = null
    /** [onTv] and [before] as they were until the newest cast: a channel that can't play changes neither. */
    private var untilNow: Pair<Place?, Place?> = null to null

    /** The channel on the TV, or the one about to go there; null if no channel is. */
    val current: LiveChannel? get() = chosen?.channel

    /** The channel that was cast last and didn't fail. */
    val onTvNow: LiveChannel? get() = onTv?.channel

    /** The list [current] is in: what a channel list on the remote shows. */
    val list: List<LiveChannel> get() = chosen?.list.orEmpty()

    /** False if there is no other channel to go to. */
    val canStep: Boolean get() = list.size > 1

    /** The channel that [last] goes to. */
    val lastChannel: LiveChannel? get() = lastPlace()?.channel

    /**
     * Somebody picks [channel] in the list [from]. A favourite is switched among the [favourites]
     * wherever it was picked, any other channel in its own list.
     */
    fun picked(channel: LiveChannel, from: List<LiveChannel>, favourites: List<LiveChannel>) {
        val order = listOf(favourites, from).firstNotNullOfOrNull { list ->
            val open = list.filterNot { RestrictedSites.isRestricted(it.streamUrl) }.distinctBy { it.streamUrl }
            open.indexOfFirst { it.streamUrl == channel.streamUrl }.takeIf { it >= 0 }?.let { Place(open, it) }
        }
        chosen = order ?: Place(listOf(channel), 0)
    }

    fun next(): LiveChannel? = step(1)

    fun previous(): LiveChannel? = step(-1)

    private fun step(by: Int): LiveChannel? {
        if (!canStep) return null
        chosen = chosen?.step(by)
        return current
    }

    /** Back to the channel watched before this one; again, and it is this one once more. */
    fun last(): LiveChannel? {
        val place = lastPlace() ?: return null
        chosen = place
        return place.channel
    }

    /** While somebody goes through the channels, the last one is the one still on the TV. */
    private fun lastPlace(): Place? = onTv?.takeIf { !same(it, chosen) } ?: before

    /**
     * [url] is cast. If that is [current], it is on the TV from now on, and the one there until now
     * is the last channel; channels only passed by don't count. Anything else ends the channels.
     */
    fun casting(url: String) {
        val now = chosen
        if (now?.channel?.streamUrl != url) return clear()
        untilNow = onTv to before
        if (!same(onTv, now)) before = onTv
        onTv = now
    }

    /**
     * The cast of [url] failed and the TV goes on with what it had; returns the channel that is, if
     * one is. Next and Previous still go on from the one that failed, or a dead channel would be a wall.
     */
    fun failed(url: String): LiveChannel? {
        if (onTv?.channel?.streamUrl != url) return null
        onTv = untilNow.first; before = untilNow.second
        return onTv?.channel
    }

    fun clear() { chosen = null; onTv = null; before = null; untilNow = null to null }

    private fun same(a: Place?, b: Place?) = a?.channel?.streamUrl == b?.channel?.streamUrl
}

/**
 * Casts the channel somebody stops at. A TV takes seconds to open a channel, so those passed by
 * with quick presses are never sent to it. Main thread only.
 */
class ChannelSwitcher(
    private val scope: CoroutineScope,
    private val settleMs: Long = SETTLE_MS,
    private val cast: (LiveChannel) -> Unit,
) {
    private var job: Job? = null

    /** [channel] is chosen; null (nowhere to go) changes nothing. */
    fun to(channel: LiveChannel?) {
        if (channel == null) return
        job?.cancel()
        job = scope.launch {
            delay(settleMs)
            cast(channel)
        }
    }

    /** Something else was asked for: whatever was still to be cast is not. */
    fun cancel() { job?.cancel(); job = null }

    companion object { const val SETTLE_MS = 350L }
}
