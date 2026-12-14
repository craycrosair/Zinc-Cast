package com.zinccast.app.core

/**
 * Display titles for media named after their files (upgrade plan R-03). Release-style names such as
 * `Colony.A.K.A.Gunche.2026.KOREAN.1080p.10bit.WEBRip` have no spaces, so a text view can only break
 * them mid-word. Separators become spaces so titles wrap and ellipsize at word boundaries.
 * Pure (JVM-tested); never used to build paths or URLs.
 */
object MediaTitles {

    private val MEDIA_EXTENSIONS = setOf(
        "mkv", "mp4", "m4v", "webm", "avi", "mov", "ts", "m2ts", "mpg", "mpeg", "wmv", "flv", "3gp",
        "mp3", "m4a", "aac", "flac", "ogg", "opus", "wav",
    )

    /** Last label of a host name: names like `www.example.com` are left alone. */
    private val HOST_ENDINGS = setOf(
        "com", "org", "net", "in", "io", "tv", "co", "uk", "app", "dev", "me", "info", "xyz", "to", "cc",
    )

    fun display(raw: String): String {
        val name = raw.trim()
        if (name.isEmpty()) return name
        if (name.contains("://") || name.contains('/')) return name
        val lower = name.lowercase()
        val dot = lower.lastIndexOf('.')
        val ext = if (dot > 0) lower.substring(dot + 1) else ""
        val stem = if (ext in MEDIA_EXTENSIONS) name.substring(0, dot) else name
        val hasSpace = stem.any { it.isWhitespace() }
        val dots = stem.count { it == '.' }
        val looksLikeHost = !hasSpace && dots >= 1 &&
            (lower.startsWith("www.") || stem.substringAfterLast('.').lowercase() in HOST_ENDINGS)
        val spaced = when {
            looksLikeHost -> stem
            !hasSpace && dots >= 2 -> stem.replace('.', ' ')
            else -> stem
        }
        return spaced.replace('_', ' ').replace(Regex("\\s{2,}"), " ").trim().ifEmpty { name }
    }
}
