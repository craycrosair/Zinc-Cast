package com.zinccast.app.core

import kotlin.coroutines.cancellation.CancellationException

/** A channel of the user's own: which playlist it is in and its [FavKey]. */
data class MyChannel(val playlistId: String, val key: FavKey, val channel: LiveChannel)

/**
 * The channels Live TV opens on: the favourites of all playlists together, then the ones watched
 * lately. Favourites stay saved with their playlist; they are only shown together. Pure.
 */
object MyChannels {
    /** A saved playlist: its favourites, and its channels, read only if one of them is needed. */
    class Source(val id: String, val favourites: Collection<FavKey>, val channels: () -> List<LiveChannel>?)

    data class Found(val favourites: List<MyChannel>, val recent: List<MyChannel>)

    /**
     * Playlists in the user's order, channels in theirs, a stream that is in several of them once.
     * Playlists with neither a favourite nor a recent channel aren't opened. [onProgress] gets what
     * is known after each one, so that the first favourites don't wait for the last playlist.
     */
    fun find(
        playlists: List<Source>,
        recent: List<RecentChannel>,
        isActive: () -> Boolean = { true },
        onProgress: (Found) -> Unit = {},
    ): Found {
        val favourites = LinkedHashMap<FavKey, MyChannel>()
        val watched = HashMap<FavKey, MyChannel>()
        fun found() = Found(favourites.values.toList(), recent.mapNotNull { watched[it.key] })
        for (p in playlists) {
            if (!isActive()) throw CancellationException("MyChannels.find cancelled")
            val stars = p.favourites.filterTo(HashSet()) { it !in favourites }
            val seen = recent.filter { it.playlistId == p.id }.mapTo(HashSet()) { it.key }
            val wanted = stars + seen
            if (wanted.isEmpty()) continue
            val here = pick(p.channels() ?: continue, wanted, isActive)
            for ((key, channel) in here) {
                val mine = MyChannel(p.id, key, channel)
                if (key in stars) favourites[key] = mine
                if (key in seen) watched[key] = mine
            }
            onProgress(found())
        }
        return found()
    }

    /** The channels with the keys [wanted], in list order; stops at the last one. */
    fun pick(
        channels: List<LiveChannel>,
        wanted: Set<FavKey>,
        isActive: () -> Boolean = { true },
    ): Map<FavKey, LiveChannel> {
        val out = LinkedHashMap<FavKey, LiveChannel>()
        for ((i, c) in channels.withIndex()) {
            if (out.size == wanted.size) break
            if (i and 1023 == 0 && !isActive()) throw CancellationException("MyChannels.pick cancelled")
            val key = FavoriteHash.of(c.streamUrl)
            if (key in wanted && key !in out) out[key] = c
        }
        return out
    }
}

/** A channel that was watched. Its link can carry a token, so only its hash is kept. */
data class RecentChannel(val playlistId: String, val key: FavKey, val at: Long)

/** The channels watched lately, on the phone or a TV, newest first. Pure. */
object RecentChannels {
    const val MAX = 20

    fun add(list: List<RecentChannel>, now: RecentChannel): List<RecentChannel> =
        (listOf(now) + list.filterNot { it.key == now.key }).take(MAX)

    /** Without the channels of a playlist that was removed. */
    fun without(list: List<RecentChannel>, playlistId: String): List<RecentChannel> =
        list.filterNot { it.playlistId == playlistId }

    fun encode(list: List<RecentChannel>): String =
        list.joinToString("\n") { "${it.at} ${FavoriteHash.hex(it.key)} ${it.playlistId}" }

    /** Lines that can't be read are left out. */
    fun decode(text: String?): List<RecentChannel> = text.orEmpty().lineSequence().mapNotNull { line ->
        val (at, hex, id) = line.split(' ', limit = 3).takeIf { it.size == 3 } ?: return@mapNotNull null
        val key = keyOf(hex) ?: return@mapNotNull null
        RecentChannel(id.ifEmpty { return@mapNotNull null }, key, at.toLongOrNull() ?: return@mapNotNull null)
    }.take(MAX).toList()

    private fun keyOf(hex: String): FavKey? {
        if (hex.length != 32) return null
        return FavKey(
            hex.substring(0, 16).toULongOrNull(16)?.toLong() ?: return null,
            hex.substring(16).toULongOrNull(16)?.toLong() ?: return null,
        )
    }
}
