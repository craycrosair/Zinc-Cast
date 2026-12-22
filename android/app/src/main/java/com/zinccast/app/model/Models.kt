package com.zinccast.app.model

/** A website shortcut (Speed Dial), shared by Home and New Tab. */
data class Shortcut(val title: String, val url: String)

/** A page the user visited in the browser (not recorded in private mode). */
data class Visit(val title: String, val url: String, val at: Long)

/** Something the user actually cast, with the last position the TV reported. */
data class CastRecord(
    val url: String,
    val title: String,
    val positionMs: Long,
    val durationMs: Long?,
    val at: Long,
    val tvName: String?,
    /**
     * A Live TV channel whose playlist asks for request headers. They can carry tokens, so they stay
     * in the saved playlist and are looked up there again ([com.zinccast.app.core.ChannelHeaders]).
     */
    val needsHeaders: Boolean = false,
) {
    /** Unfinished = has progress and more than 30 s left (or unknown length). */
    val isUnfinished: Boolean
        get() = positionMs > 5_000 && (durationMs == null || positionMs < durationMs - 30_000)
}

/** One entry of the user's own M3U playlist. */
data class Channel(
    val name: String,
    val url: String,
    val group: String?,
    val logo: String?,
    val favorite: Boolean = false,
)

data class Playlist(val sourceUrl: String, val channels: List<Channel>, val importedAt: Long)

/** A media file from MediaStore on this phone. */
data class LocalVideo(
    val id: Long,
    val uri: String,
    val title: String,
    val durationMs: Long,
    val sizeBytes: Long,
    val mime: String?,
    val folder: String = "",
    val dateModifiedSec: Long = 0,
    val width: Int = 0,
    val height: Int = 0,
    val bucketId: String = "",
)
