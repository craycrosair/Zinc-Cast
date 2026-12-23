package com.zinccast.app.ui.screens

import com.zinccast.app.core.FrameReport
import com.zinccast.app.core.MediaLink
import com.zinccast.app.core.PageMeta
import com.zinccast.app.core.ServerOption
import com.zinccast.app.core.TrackElement
import com.zinccast.app.core.VideoDetection

/**
 * Trust rules for the page reporter's messages (F-23 / DL-09).
 *
 * The reporter runs in every frame of every site, so its message channel must accept any origin
 * (`*`): the data is untrusted page input. Two rules keep it from misleading detection:
 * - a frame reports only for itself: the `frameUrl` it claims must have the origin WebView says
 *   the message came from (a page can't plant a report "from" another site's frame);
 * - everything is bounded: item counts, URL and text lengths, sizes.
 * Pure (no Android or org.json), so the JVM tests cover it.
 */
object FrameReports {
    const val MAX_MEDIA = 32
    const val MAX_SOURCES = 8
    const val MAX_TRACKS = 16
    const val MAX_FRAMES = 32
    const val MAX_LINKS = 100
    const val MAX_SERVERS = 20
    const val MAX_URL_CHARS = 4096
    const val MAX_TEXT_CHARS = 200
    const val MAX_CSS_PX = 100_000

    /** WebView's origin string for an opaque origin (a sandboxed frame, `data:` documents). */
    const val OPAQUE_ORIGIN = "null"

    private const val MAIN_KEY = "main|"
    private const val SUB_KEY = "sub|"
    private const val OPAQUE_KEY = "opaque|"

    /**
     * The tab's map key for an accepted report. Opaque-origin reports get their own keys, so one
     * can't overwrite the verified report of the frame it claims to be.
     */
    fun key(report: FrameReport, sourceOrigin: String?): String = when {
        report.isMainFrame -> MAIN_KEY
        sourceOrigin == OPAQUE_ORIGIN -> OPAQUE_KEY
        else -> SUB_KEY
    } + report.frameUrl

    /**
     * Reports for detection, verified first. An opaque report is used only when no verified frame
     * of the origin it claims has reported: it can't stand in for a real frame of that site.
     */
    fun ordered(reports: Map<String, FrameReport>): List<FrameReport> {
        val verifiedOrigins = reports.entries.asSequence()
            .filter { !it.key.startsWith(OPAQUE_KEY) }
            .mapNotNull { VideoDetection.origin(it.value.frameUrl) }
            .toSet()
        val (opaque, verified) = reports.entries.partition { it.key.startsWith(OPAQUE_KEY) }
        return verified.map { it.value } +
            opaque.map { it.value }.filter { VideoDetection.origin(it.frameUrl) !in verifiedOrigins }
    }

    /**
     * The key to evict when a tab holds too many reports: opaque first, then the subframe that
     * reported least recently (the caller re-inserts a key on each report).
     */
    fun evictable(keys: Collection<String>): String? =
        keys.firstOrNull { it.startsWith(OPAQUE_KEY) } ?: keys.firstOrNull { it.startsWith(SUB_KEY) }

    /**
     * The report, bounded, if [sourceOrigin] (WebView's origin for the sending frame; null when
     * the platform gives none, e.g. the main-frame fallback) matches the claimed frame URL's
     * origin; otherwise null (dropped). A sandboxed frame has an opaque origin that can't be
     * checked: its report is kept as a subframe report (embedded players are often sandboxed),
     * never as the main frame's.
     */
    fun accept(report: FrameReport, sourceOrigin: String?): FrameReport? {
        if (report.frameUrl.length > MAX_URL_CHARS) return null
        if (sourceOrigin == OPAQUE_ORIGIN) return if (report.isMainFrame) null else bound(report)
        if (sourceOrigin != null) {
            val claimed = VideoDetection.origin(report.frameUrl) ?: return null
            val actual = VideoDetection.origin(sourceOrigin) ?: return null
            if (claimed != actual) return null
        }
        return bound(report)
    }

    fun bound(r: FrameReport): FrameReport = r.copy(
        media = r.media.take(MAX_MEDIA).map { m ->
            m.copy(
                src = m.src?.let(::url),
                sources = m.sources.asSequence().mapNotNull(::url).take(MAX_SOURCES).toList(),
                width = px(m.width),
                height = px(m.height),
                tracks = m.tracks.asSequence().take(MAX_TRACKS)
                    .mapNotNull { t -> url(t.src)?.let { TrackElement(it, t.label?.let(::text), t.language?.let(::text)) } }
                    .toList(),
            )
        },
        frames = r.frames.asSequence().take(MAX_FRAMES)
            .mapNotNull { f -> url(f.src)?.let { f.copy(src = it, width = px(f.width), height = px(f.height)) } }
            .toList(),
        links = r.links.asSequence().take(MAX_LINKS)
            .mapNotNull { l -> url(l.href)?.let { MediaLink(it, text(l.text)) } }
            .toList(),
        page = r.page?.let { p ->
            PageMeta(
                title = p.title?.let(::text),
                heading = p.heading?.let(::text),
                videoName = p.videoName?.let(::text),
                servers = p.servers.take(MAX_SERVERS).map { ServerOption(text(it.label), it.selected) },
            )
        },
    )

    /** URLs longer than the cap are dropped, not cut (a cut URL points somewhere else). */
    private fun url(u: String): String? = u.takeIf { it.length <= MAX_URL_CHARS }

    private fun text(t: String): String = t.take(MAX_TEXT_CHARS)

    private fun px(v: Int): Int = v.coerceIn(0, MAX_CSS_PX)
}
