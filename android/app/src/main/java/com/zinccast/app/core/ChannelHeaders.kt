package com.zinccast.app.core

/** Finds the request headers of a channel by its stream address, in the user's saved playlists. */
object ChannelHeaders {
    /** Playlists are read one by one, and only until the channel turns up. */
    fun find(url: String, saved: Sequence<PlaylistSnapshot?>): StreamRequestHeaders? =
        saved.firstNotNullOfOrNull { p -> p?.channels?.firstNotNullOfOrNull { c -> c.requestHeaders.takeIf { c.streamUrl == url } } }
}
