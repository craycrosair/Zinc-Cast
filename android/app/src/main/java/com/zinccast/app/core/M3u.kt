package com.zinccast.app.core

import com.zinccast.app.model.Channel

/**
 * Extended M3U parser for the user's own IPTV playlist (V1/V2). Pure; unit-tested.
 * Reads `#EXTINF:<dur> key="value"…,<name>` followed by the stream URL, plus `#EXTGRP:`.
 * Only http(s)/rtmp/rtsp/udp entries are kept; everything else is skipped and counted.
 */
object M3u {
    data class Result(val channels: List<Channel>, val skipped: Int)

    class NotAPlaylist(message: String) : Exception(message)

    private val ATTR = Regex("([A-Za-z0-9_-]+)=\"([^\"]*)\"")
    private val SCHEMES = listOf("http://", "https://", "rtmp://", "rtsp://", "udp://", "rtp://")

    fun parse(text: String): Result {
        val lines = text.lineSequence().map { it.trim().trimStart('﻿') }.filter { it.isNotEmpty() }.toList()
        if (lines.isEmpty()) throw NotAPlaylist("The file is empty.")
        val hasHeader = lines.first().startsWith("#EXTM3U", ignoreCase = true)
        if (!hasHeader && lines.none { it.startsWith("#EXTINF", true) }) {
            if (lines.first().startsWith("<")) throw NotAPlaylist("The link returned a web page, not a playlist.")
            throw NotAPlaylist("This isn't an M3U playlist.")
        }
        val out = mutableListOf<Channel>()
        var skipped = 0
        var name: String? = null; var group: String? = null; var logo: String? = null
        for (line in lines) {
            when {
                line.startsWith("#EXTINF", true) -> {
                    val attrs = ATTR.findAll(line).associate { it.groupValues[1].lowercase() to it.groupValues[2] }
                    val title = line.substringAfterLast(',', "").trim()
                    name = title.ifEmpty { attrs["tvg-name"] }
                    group = attrs["group-title"]?.ifBlank { null }
                    logo = attrs["tvg-logo"]?.takeIf { it.startsWith("http") }
                }
                line.startsWith("#EXTGRP:", true) -> group = line.substringAfter(':').trim().ifEmpty { null }
                line.startsWith("#") -> Unit
                else -> {
                    if (SCHEMES.any { line.startsWith(it, ignoreCase = true) }) {
                        out += Channel(name?.takeIf { it.isNotBlank() } ?: line.substringAfterLast('/'), line, group, logo)
                    } else skipped++
                    name = null; group = null; logo = null
                }
            }
        }
        if (out.isEmpty()) throw NotAPlaylist("No channels were found in this playlist.")
        return Result(out, skipped)
    }
}
