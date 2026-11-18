package com.zinccast.app.model

enum class MediaType {
    VIDEO,
    AUDIO,
    LIVE
}

data class MediaItem(
    val id: String,
    val title: String,
    val subtitle: String? = null,
    val url: String,
    val mimeType: String = "video/mp4",
    val mediaType: MediaType = MediaType.VIDEO,
    val durationMs: Long = 0L,
    val positionMs: Long = 0L,
    val thumbnailUrl: String? = null,
    val channelNumber: Int? = null
)
