package com.zinccast.app.model

data class SpeedDialShortcut(
    val id: String,
    val title: String,
    val url: String,
    val domain: String,
    val isPreset: Boolean = false
)

data class LiveChannel(
    val id: String,
    val name: String,
    val streamUrl: String,
    val group: String = "All Channels",
    val logoUrl: String? = null,
    val currentProgram: String? = null,
    val nextProgram: String? = null,
    val isFavorite: Boolean = false
)

data class SniffedVideo(
    val url: String,
    val title: String,
    val quality: String,
    val mimeType: String = "video/mp4",
    val durationSeconds: Long = 0L
)
