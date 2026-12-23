package com.zinccast.app.core

import java.net.URI

/*
 * Browser video detection: which player on the page is the one the user is watching, and which
 * stream it is playing. Pure Kotlin (no Android types); unit-tested in VideoDetectionTest.
 *
 * Inputs:
 *  - FrameReport: what the page reporter (assets/zinc_video_reporter.js) saw in one frame. Every
 *    frame of the page reports, including cross-origin iframes (AndroidX WebKit document-start
 *    script). Reports are untrusted page data: they only nominate URLs, which are validated and
 *    checked by the Rust core before anything is cast.
 *  - NetworkHit: a media request the WebView made, with the requesting frame's origin (Referer).
 *
 * Root cause this replaces (regression page luciferdonghua.in/oriental-martial-academy-episode-19):
 * the old Browser listed every media-looking request from any frame in arrival order, so three
 * ad MP4s (runative-syndicate.com) were offered first and the real player's stream was one row
 * among them. Here, a source is offered only if it belongs to the visible main player.
 */

/** One `<video>`/`<audio>` element as the reporter saw it (sizes in CSS px). */
data class MediaElement(
    val src: String?,
    val sources: List<String> = emptyList(),
    val width: Int,
    val height: Int,
    val visible: Boolean,
    val playing: Boolean = false,
    /** The element has EME MediaKeys attached. */
    val drm: Boolean = false,
    /** The subtitle files the page gives this element (`<track>`). */
    val tracks: List<TrackElement> = emptyList(),
)

/** One `<track>` with subtitles or captions. */
data class TrackElement(val src: String, val label: String?, val language: String?)

/** A subtitle file of the page, as offered to the person. */
data class PageSubtitle(val url: String, val label: String, val language: String?)

/** One `<iframe>` element as its parent frame saw it. */
data class FrameElement(
    val src: String,
    val width: Int,
    val height: Int,
    val visible: Boolean,
    val allowFullscreen: Boolean = false,
)

/** A link on the page that points straight at a media file (e.g. the site's Download button). */
data class MediaLink(val href: String, val text: String)

/** A server/mirror choice offered by the page's own player switcher. */
data class ServerOption(val label: String, val selected: Boolean)

/** Page facts, reported by the top frame only. */
data class PageMeta(
    val title: String? = null,
    val heading: String? = null,
    val videoName: String? = null,
    val servers: List<ServerOption> = emptyList(),
)

/** Everything one frame reported. */
data class FrameReport(
    val frameUrl: String,
    val isMainFrame: Boolean,
    val media: List<MediaElement> = emptyList(),
    val frames: List<FrameElement> = emptyList(),
    val links: List<MediaLink> = emptyList(),
    val page: PageMeta? = null,
    /** The frame saw an encrypted event. */
    val drm: Boolean = false,
)

/** A media request seen by the WebView. `frameOrigin` comes from the request's Referer. */
data class NetworkHit(val url: String, val frameOrigin: String?, val mainFrame: Boolean, val seq: Long)

enum class SourceRole { PLAYER, LINK }

/** A castable candidate shown to the user. */
data class DetectedSource(
    val url: String,
    val kind: String,
    val provider: String,
    val role: SourceRole,
)

/** The page's main player. `source` is null until its stream URL is known. */
data class ActivePlayer(val provider: String, val host: String, val source: DetectedSource?)

data class Detection(
    val pageTitle: String?,
    val player: ActivePlayer?,
    /** Other legitimate sources (other visible players, the page's own media links). */
    val others: List<DetectedSource>,
    /** Ads, trackers, hidden and tiny frames/videos that were left out. */
    val ignored: Int,
    val selectedServer: String?,
    /** Players or sources left out because the service doesn't allow casting, or the video is DRM-protected. */
    val blocked: Int = 0,
    /** Subtitle files that the page has for its video. */
    val subtitles: List<PageSubtitle> = emptyList(),
) {
    val active: DetectedSource? get() = player?.source
    val hasAnything: Boolean get() = player != null || others.isNotEmpty()
    /** Stable key for "has the user already been told about this source" (no duplicate notices). */
    val noticeKey: String? get() = active?.url ?: player?.host
}

object VideoDetection {

    /** Ad, tracking and ad-video hosts (suffix match). Deliberately generic, not page-specific. */
    private val AD_HOSTS = listOf(
        "runative-syndicate.com", "runative.com", "doubleclick.net", "googlesyndication.com",
        "googleadservices.com", "imasdk.googleapis.com", "adnxs.com", "adsrvr.org", "exoclick.com",
        "exosrv.com", "exdynsrv.com", "juicyads.com", "popads.net", "popcash.net", "propellerads.com",
        "adsterra.com", "a-ads.com", "trafficjunky.net", "trafficstars.com", "onclickads.net",
        "hilltopads.net", "clickadu.com", "pubmatic.com", "rubiconproject.com", "taboola.com",
        "outbrain.com", "criteo.com", "adform.net", "smartadserver.com", "spotxchange.com",
        "springserve.com", "vidoomy.com", "aniview.com", "teads.tv", "innovid.com", "adcolony.com",
        "highperformanceformat.com", "effectivegatecpm.com", "profitabledisplaynetwork.com",
        "googletagmanager.com", "google-analytics.com", "scorecardresearch.com", "t.co",
    )
    private val AD_PATH = Regex("(^|[/_.-])(ads?|vast|vpaid|preroll|midroll|adserver|creatives?|banners?)([/_.-]|$)", RegexOption.IGNORE_CASE)

    /** IAB display-ad sizes (CSS px); an iframe of exactly these is a banner, not a player. */
    private val AD_SIZES = listOf(300 to 250, 336 to 280, 728 to 90, 320 to 50, 320 to 100, 160 to 600,
        300 to 600, 970 to 250, 468 to 60, 250 to 250, 200 to 200, 300 to 100)

    /** "Select Video Server" and similar switcher placeholders. */
    private val PLACEHOLDER = Regex("^\\s*(select|choose|pick)\\b", RegexOption.IGNORE_CASE)

    private const val MIN_W = 200
    private const val MIN_H = 112
    private const val MAX_DEPTH = 4

    private val PROVIDERS = listOf(
        "dailymotion.com" to "Dailymotion", "dmcdn.net" to "Dailymotion", "rumble.com" to "Rumble",
        "1a-1791.com" to "Rumble", "ok.ru" to "OK.ru", "okcdn.ru" to "OK.ru", "mycdn.me" to "OK.ru",
        "vimeo.com" to "Vimeo", "vimeocdn.com" to "Vimeo", "archive.org" to "Internet Archive",
    )

    fun host(url: String): String? = runCatching { URI(url).host?.lowercase()?.removePrefix("www.") }.getOrNull()

    fun origin(url: String): String? = runCatching {
        val u = URI(url)
        val scheme = u.scheme?.lowercase() ?: return@runCatching null
        val host = u.host?.lowercase() ?: return@runCatching null
        if (u.port == -1) "$scheme://$host" else "$scheme://$host:${u.port}"
    }.getOrNull()

    private fun hostMatches(host: String, suffix: String) = host == suffix || host.endsWith(".$suffix")

    /** Readable provider name for a host: a known service, else the bare host. */
    fun provider(url: String): String {
        RestrictedSites.match(url)?.provider?.let { return it }
        val h = host(url) ?: return "This page"
        return PROVIDERS.firstOrNull { (k, _) -> if ('.' in k) hostMatches(h, k) else h.contains(k) }?.second ?: h
    }

    /** Served by a known ad host (or by none that can be read). */
    fun isAdHost(url: String): Boolean {
        val h = host(url) ?: return true
        return AD_HOSTS.any { hostMatches(h, it) }
    }

    fun isAdUrl(url: String): Boolean {
        if (isAdHost(url)) return true
        val path = runCatching { URI(url).path }.getOrNull().orEmpty()
        return AD_PATH.containsMatchIn(path)
    }

    private fun isAdSize(w: Int, h: Int) = AD_SIZES.any { (aw, ah) -> kotlin.math.abs(aw - w) <= 2 && kotlin.math.abs(ah - h) <= 2 }

    /** A playable stream or file URL (not a page, poster, segment or blob). */
    fun isStreamUrl(url: String?): Boolean =
        url != null && Input.isValidHttpUrl(url) && Input.isMediaUrl(url) && !Input.isSegment(url)

    private fun usableFrame(f: FrameElement) =
        f.visible && f.width >= MIN_W && f.height >= MIN_H && !isAdSize(f.width, f.height) && !isAdUrl(f.src)

    private fun usableVideo(m: MediaElement) = m.visible && m.width >= MIN_W && m.height >= MIN_H

    private fun same(a: String, b: String) = a.substringBefore('#').trimEnd('/') == b.substringBefore('#').trimEnd('/')

    /** The report of the frame an `<iframe src>` loaded: exact URL first, then same origin. */
    private fun reportFor(src: String, reports: Collection<FrameReport>, taken: Set<FrameReport>): FrameReport? {
        val sub = reports.filter { !it.isMainFrame && it !in taken }
        return sub.firstOrNull { same(it.frameUrl, src) }
            ?: origin(src)?.let { o -> sub.firstOrNull { origin(it.frameUrl) == o } }
    }

    private data class SubtreeResult(
        val origins: Set<String>,
        val reports: List<FrameReport>,
        val restrictedInside: Boolean,
        val hasDrm: Boolean,
    )

    /** Origins and reports of an iframe and everything nested in it (bounded depth). */
    private fun subtree(src: String, reports: Collection<FrameReport>): SubtreeResult {
        val origins = mutableSetOf<String>()
        val found = mutableListOf<FrameReport>()
        var restrictedInside = false
        var hasDrm = false

        fun walk(s: String, depth: Int) {
            if (depth > MAX_DEPTH) return
            if (RestrictedSites.isRestricted(s)) {
                restrictedInside = true
                return
            }
            origin(s)?.let { origins += it }
            val r = reportFor(s, reports, found.toSet()) ?: return
            if (RestrictedSites.isRestricted(r.frameUrl)) {
                restrictedInside = true
                return
            }
            found += r
            if (r.drm || r.media.any { it.drm }) {
                hasDrm = true
            }
            origin(r.frameUrl)?.let { origins += it }
            r.frames.filter { !isAdUrl(it.src) }.forEach { child ->
                if (RestrictedSites.isRestricted(child.src)) {
                    restrictedInside = true
                } else {
                    walk(child.src, depth + 1)
                }
            }
        }
        walk(src, 0)
        return SubtreeResult(origins, found, restrictedInside, hasDrm)
    }

    private fun kindOf(url: String) = when (Input.mediaKind(url)) {
        "HLS stream" -> "HLS"
        "DASH stream" -> "DASH"
        else -> Input.mediaKind(url)
    }

    /** Best stream among a player's candidates: a playing element's own file, then the newest manifest, then the newest file. */
    private fun pick(domSources: List<Pair<String, Boolean>>, hits: List<NetworkHit>): String? {
        domSources.firstOrNull { it.second }?.first?.let { return it }
        val newest = hits.sortedByDescending { it.seq }
        newest.firstOrNull { Input.mediaKind(it.url).endsWith("stream") }?.let { return it.url }
        domSources.firstOrNull()?.first?.let { return it }
        return newest.firstOrNull()?.url
    }

    /** A subtitle file by its name. */
    fun isSubtitleUrl(url: String): Boolean {
        val path = runCatching { URI(url).path }.getOrNull()?.lowercase() ?: return false
        return SUBTITLE_EXT.any { path.endsWith(it) }
    }

    /**
     * The page's subtitle files: what its players name first, then what they fetched. Only `https`
     * ones, because the app itself fetches nothing unencrypted. A run of files that differ only in a
     * number is one track cut into pieces, which is no file to offer.
     */
    internal fun subtitles(reports: Collection<FrameReport>, fetched: Collection<NetworkHit>): List<PageSubtitle> {
        fun fits(url: String) = url.startsWith("https://", ignoreCase = true) && Input.isValidHttpUrl(url) &&
            !isAdUrl(url) && !RestrictedSites.isRestricted(url)
        val named = reports.filterNot { isAdUrl(it.frameUrl) || RestrictedSites.isRestricted(it.frameUrl) }
            .flatMap { it.media }.filter { usableVideo(it) && !it.drm }.flatMap { it.tracks }
            .filter { fits(it.src) }
            .map { t ->
                val language = t.language?.takeIf { LANGUAGE.matches(it) }
                val label = t.label?.takeIf { it.isNotBlank() } ?: language?.let(::languageName) ?: Input.mediaTitle(t.src)
                PageSubtitle(t.src, label.trim().take(MAX_SUBTITLE_LABEL), language)
            }
        val pieces = fetched.groupBy { it.url.substringBefore('?').replace(DIGITS, "#") }.filterValues { it.size >= 3 }.keys
        val seen = fetched
            .filter { fits(it.url) && it.url.substringBefore('?').replace(DIGITS, "#") !in pieces }
            .filterNot { h -> h.frameOrigin?.let { isAdUrl(it) || RestrictedSites.isRestricted(it) } == true }
            .filterNot { PICTURE_INDEX.containsMatchIn(it.url.substringBefore('?').substringAfterLast('/')) }
            .map { PageSubtitle(it.url, Input.mediaTitle(it.url).take(MAX_SUBTITLE_LABEL), null) }
        return (named + seen).distinctBy { it.url }.take(MAX_SUBTITLES)
    }

    private fun languageName(tag: String): String? =
        java.util.Locale.forLanguageTag(tag).getDisplayLanguage(java.util.Locale.ENGLISH).takeIf { it.isNotEmpty() && it != tag }

    private val SUBTITLE_EXT = listOf(".vtt", ".webvtt", ".srt", ".ass", ".ssa")
    private val LANGUAGE = Regex("[A-Za-z]{2,3}([-_][A-Za-z0-9]{2,8})?")
    private val DIGITS = Regex("\\d+")
    /** Files that list the preview pictures of a time bar. */
    private val PICTURE_INDEX = Regex("thumb|sprite|storyboard|preview", RegexOption.IGNORE_CASE)
    private const val MAX_SUBTITLES = 12
    private const val MAX_SUBTITLE_LABEL = 60

    fun detect(
        reports: Collection<FrameReport>,
        hits: Collection<NetworkHit>,
        texts: Collection<NetworkHit> = emptyList(),
    ): Detection {
        val main = reports.firstOrNull { it.isMainFrame }
        val page = main?.page
        var ignored = 0
        var blocked = 0

        val cleanHits = hits.filter { isStreamUrl(it.url) }
            .filterNot { RestrictedSites.isRestricted(it.url) || (it.frameOrigin?.let { o -> RestrictedSites.isRestricted(o) } == true) }
            .let { all ->
                val (ads, ok) = all.partition { isAdUrl(it.url) || (it.frameOrigin?.let { o -> isAdUrl(o) } == true) }
                ignored += ads.map { it.url }.distinct().size
                ok
            }

        // --- Candidate players in the top frame: visible iframes and <video> elements.
        data class Slot(val provider: String, val host: String, val score: Double, val source: String?)
        val slots = mutableListOf<Slot>()
        val usedOrigins = mutableSetOf<String>()
        main?.frames?.forEach { f ->
            if (!usableFrame(f)) { ignored++; return@forEach }
            else if (RestrictedSites.isRestricted(f.src)) { blocked++; return@forEach }
            val sub = subtree(f.src, reports)
            if (sub.hasDrm) { blocked++; return@forEach }
            val dom = sub.reports.flatMap { r -> r.media.filter(::usableVideo).flatMap { m ->
                (listOfNotNull(m.src) + m.sources)
                    .filter { isStreamUrl(it) && !isAdUrl(it) && !RestrictedSites.isRestricted(it) }
                    .map { it to m.playing } } }
            val frameHits = cleanHits.filter { h -> !h.mainFrame && h.frameOrigin != null && h.frameOrigin in sub.origins && !RestrictedSites.isRestricted(h.url) }
            val src = pick(dom, frameHits)
            val evidence = dom.isNotEmpty() || frameHits.isNotEmpty() ||
                sub.reports.any { r -> r.media.any { m -> usableVideo(m) && (listOfNotNull(m.src) + m.sources).let { s -> s.isEmpty() || s.any { u -> !RestrictedSites.isRestricted(u) } } } }
            if (sub.restrictedInside && src == null && !evidence) { blocked++; return@forEach }
            usedOrigins += sub.origins
            val ratio = f.width.toDouble() / f.height
            val score = f.width.toDouble() * f.height / 10_000 +
                (if (evidence) 50 else 0) + (if (f.allowFullscreen) 20 else 0) + (if (ratio in 1.3..2.4) 10 else 0)
            slots += Slot(provider(f.src), host(f.src).orEmpty(), score, src)
        }
        main?.media?.forEach { m ->
            val ownAll = (listOfNotNull(m.src) + m.sources).filter { isStreamUrl(it) }
            if (!usableVideo(m) || ownAll.any(::isAdUrl)) { ignored++; return@forEach }
            // Only real (visible, non-ad) players count as blocked for DRM.
            if (m.drm || main.drm) { blocked++; return@forEach }
            if (ownAll.isNotEmpty() && ownAll.all(RestrictedSites::isRestricted)) { blocked++; return@forEach }
            val own = ownAll.filterNot(RestrictedSites::isRestricted)
            val pageHits = cleanHits.filter { it.mainFrame || it.frameOrigin == main.frameUrl.let(::origin) }
            val src = pick(own.map { it to m.playing }, pageHits)
            val score = m.width.toDouble() * m.height / 10_000 + 50 + (if (m.playing) 30 else 0)
            slots += Slot(src?.let(::provider) ?: provider(main.frameUrl), src?.let(::host) ?: host(main.frameUrl).orEmpty(), score, src)
        }

        val (restrictedSlots, validSlots) = slots.partition { s ->
            s.source != null && RestrictedSites.isRestricted(s.source)
        }
        blocked += restrictedSlots.size

        val best = validSlots.maxByOrNull { it.score }
        val player = best?.let { b ->
            ActivePlayer(b.provider, b.host, b.source?.let { DetectedSource(it, kindOf(it), provider(it).let { p -> if (p == host(it)) b.provider else p }, SourceRole.PLAYER) })
        }

        // --- Other legitimate sources: other players' streams and the page's own media links.
        val others = mutableListOf<DetectedSource>()
        validSlots.filter { it !== best && it.source != null }.forEach { s ->
            others += DetectedSource(s.source!!, kindOf(s.source), s.provider, SourceRole.PLAYER)
        }
        main?.links?.forEach { l ->
            if (RestrictedSites.isRestricted(l.href)) {
                blocked++
            } else if (isStreamUrl(l.href) && !isAdUrl(l.href)) {
                others += DetectedSource(l.href, kindOf(l.href), provider(l.href), SourceRole.LINK)
            }
        }

        // Defensive final filters
        val (_, allowedOthers) = others.partition { RestrictedSites.isRestricted(it.url) }

        val title = listOfNotNull(page?.heading, page?.videoName, page?.title).firstOrNull { it.isNotBlank() }
            ?.let { cleanTitle(it) }
        return Detection(
            pageTitle = title,
            player = player,
            others = allowedOthers.distinctBy { it.url }.filter { it.url != player?.source?.url },
            ignored = ignored,
            selectedServer = page?.servers?.firstOrNull { it.selected && !PLACEHOLDER.containsMatchIn(it.label) }
                ?.label?.let { cleanTitle(it) },
            blocked = blocked,
            subtitles = if (player == null) emptyList() else subtitles(reports, texts),
        )
    }

    /** Collapses whitespace; drops a trailing " - Site name" from document titles. */
    fun cleanTitle(t: String): String = t.replace(Regex("\\s+"), " ").trim().let {
        val cut = it.indexOf(" - ")
        if (cut > 10) it.substring(0, cut).trim() else it
    }
}
