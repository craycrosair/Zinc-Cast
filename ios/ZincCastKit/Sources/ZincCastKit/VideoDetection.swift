import Foundation

// Which player on a page is the one the person is watching, and which stream it plays. The rules are the Android
// app's (VideoDetection.kt). Reports come from the page and are untrusted: they only nominate addresses, which the
// core checks before anything is cast.

/// What the page reporter saw in one frame.
public struct FrameReport: Codable, Equatable, Sendable {
    public struct Track: Codable, Equatable, Sendable { public var src: String; public var label: String?; public var lang: String? }
    public struct Media: Codable, Equatable, Sendable {
        public var src: String?
        public var sources: [String]
        public var tracks: [Track]
        public var w: Int, h: Int
        public var visible: Bool, playing: Bool, drm: Bool
    }
    public struct Frame: Codable, Equatable, Sendable { public var src: String; public var w: Int, h: Int; public var visible: Bool, fullscreen: Bool }
    public struct Link: Codable, Equatable, Sendable { public var href: String; public var text: String }
    public struct Server: Codable, Equatable, Sendable { public var label: String; public var selected: Bool }
    public struct Page: Codable, Equatable, Sendable { public var title: String?; public var heading: String?; public var videoName: String?; public var servers: [Server] }

    public var frameUrl: String
    public var media: [Media]
    public var frames: [Frame]
    public var links: [Link]?
    public var page: Page?
    public var drm: Bool
    /// Told by WebKit, not by the page.
    public var isMain = false
    enum CodingKeys: String, CodingKey { case frameUrl, media, frames, links, page, drm }
}

/// A media request that a page made, as its own scripts saw it.
public struct NetworkHit: Equatable, Sendable {
    public var url: String
    public var frameOrigin: String?
    public var mainFrame: Bool
    public var number: Int
    public init(url: String, frameOrigin: String?, mainFrame: Bool, number: Int) {
        self.url = url; self.frameOrigin = frameOrigin; self.mainFrame = mainFrame; self.number = number
    }
}

public struct PageSubtitle: Hashable, Sendable { public var url: String; public var label: String; public var language: String? }

public struct DetectedSource: Identifiable, Hashable, Sendable {
    public var url: String
    public var kind: String
    public var provider: String
    public var isLink: Bool
    public var id: String { url }
}

public struct Detection: Equatable, Sendable {
    public var title: String?
    /// The page's main player: whose it is, and its stream once that is known.
    public var provider: String?
    public var main: DetectedSource?
    public var others: [DetectedSource] = []
    /// Players left out because the service doesn't allow casting or the video is protected.
    public var blocked = 0
    public var subtitles: [PageSubtitle] = []
    public init() {}
    public var sources: [DetectedSource] { (main.map { [$0] } ?? []) + others }
}

public enum VideoDetection {
    private static let adHosts = [
        "runative-syndicate.com", "runative.com", "doubleclick.net", "googlesyndication.com", "googleadservices.com", "imasdk.googleapis.com",
        "adnxs.com", "adsrvr.org", "exoclick.com", "exosrv.com", "exdynsrv.com", "juicyads.com", "popads.net", "popcash.net", "propellerads.com",
        "adsterra.com", "a-ads.com", "trafficjunky.net", "trafficstars.com", "onclickads.net", "hilltopads.net", "clickadu.com", "pubmatic.com",
        "rubiconproject.com", "taboola.com", "outbrain.com", "criteo.com", "adform.net", "smartadserver.com", "spotxchange.com", "springserve.com",
        "vidoomy.com", "aniview.com", "teads.tv", "innovid.com", "adcolony.com", "highperformanceformat.com", "effectivegatecpm.com",
        "profitabledisplaynetwork.com", "googletagmanager.com", "google-analytics.com", "scorecardresearch.com", "t.co",
    ]
    private static let adPath = Pattern("(^|[/_.-])(ads?|vast|vpaid|preroll|midroll|adserver|creatives?|banners?)([/_.-]|$)")
    private static let adSizes = [(300, 250), (336, 280), (728, 90), (320, 50), (320, 100), (160, 600), (300, 600), (970, 250), (468, 60), (250, 250), (200, 200), (300, 100)]
    private static let providers = [
        "dailymotion.com": "Dailymotion", "dmcdn.net": "Dailymotion", "rumble.com": "Rumble", "1a-1791.com": "Rumble", "ok.ru": "OK.ru",
        "okcdn.ru": "OK.ru", "mycdn.me": "OK.ru", "vimeo.com": "Vimeo", "vimeocdn.com": "Vimeo", "archive.org": "Internet Archive",
    ]
    private static let digits = Pattern("\\d+")
    private static let pictureIndex = Pattern("thumb|sprite|storyboard|preview")
    private static let language = Pattern("^[A-Za-z]{2,3}([-_][A-Za-z0-9]{2,8})?$")
    private static let spaces = Pattern("\\s+")

    public static func origin(_ url: String) -> String? {
        guard let c = URLComponents(string: url), let s = c.scheme?.lowercased(), let h = c.host?.lowercased() else { return nil }
        return c.port.map { "\(s)://\(h):\($0)" } ?? "\(s)://\(h)"
    }

    private static func fits(_ host: String, _ suffix: String) -> Bool { host == suffix || host.hasSuffix("." + suffix) }

    public static func provider(_ url: String) -> String {
        if let r = RestrictedSites.match(url) { return r.provider }
        guard let h = WebInput.site(url) else { return "This page" }
        return providers.first { fits(h, $0.key) }?.value ?? h
    }

    public static func isAd(_ url: String) -> Bool {
        guard let h = WebInput.site(url) else { return true }
        return adHosts.contains { fits(h, $0) } || adPath.matches(URLComponents(string: url)?.path ?? "")
    }

    static func isStream(_ url: String) -> Bool { WebInput.httpURL(url) != nil && WebInput.isMedia(url) && !WebInput.isSegment(url) }
    private static func usable(_ f: FrameReport.Frame) -> Bool {
        f.visible && f.w >= 200 && f.h >= 112 && !adSizes.contains { abs($0.0 - f.w) <= 2 && abs($0.1 - f.h) <= 2 } && !isAd(f.src)
    }
    private static func usable(_ m: FrameReport.Media) -> Bool { m.visible && m.w >= 200 && m.h >= 112 }
    private static func addresses(_ m: FrameReport.Media) -> [String] { (m.src.map { [$0] } ?? []) + m.sources }

    /// A player's stream: a playing element's own file, then the newest manifest, then any file.
    private static func pick(_ own: [(String, Bool)], _ hits: [NetworkHit]) -> String? {
        let newest = hits.sorted { $0.number > $1.number }
        return own.first { $0.1 }?.0 ?? newest.first { ["HLS", "DASH"].contains(WebInput.kind($0.url)) }?.url ?? own.first?.0 ?? newest.first?.url
    }

    private struct Inside { var origins = Set<String>(); var reports: [FrameReport] = []; var restricted = false; var drm = false }

    /// An iframe and everything nested in it.
    private static func inside(_ src: String, _ reports: [FrameReport]) -> Inside {
        var r = Inside()
        func same(_ a: String, _ b: String) -> Bool {
            func bare(_ s: String) -> Substring { var t = s.prefix { $0 != "#" }; while t.hasSuffix("/") { t.removeLast() }; return t }
            return bare(a) == bare(b)
        }
        func walk(_ s: String, _ depth: Int) {
            if depth > 4 { return }
            if RestrictedSites.isRestricted(s) { r.restricted = true; return }
            if let o = origin(s) { r.origins.insert(o) }
            let left = reports.filter { !$0.isMain && !r.reports.contains($0) }
            guard let f = left.first(where: { same($0.frameUrl, s) }) ?? left.first(where: { origin($0.frameUrl) == origin(s) }) else { return }
            if RestrictedSites.isRestricted(f.frameUrl) { r.restricted = true; return }
            r.reports.append(f)
            if f.drm || f.media.contains(where: \.drm) { r.drm = true }
            if let o = origin(f.frameUrl) { r.origins.insert(o) }
            for child in f.frames where !isAd(child.src) { walk(child.src, depth + 1) }
        }
        walk(src, 0)
        return r
    }

    public static func detect(_ reports: [FrameReport], hits: [NetworkHit]) -> Detection {
        var out = Detection()
        guard let main = reports.first(where: \.isMain) else { return out }
        let clean = hits.filter { h in
            isStream(h.url) && !RestrictedSites.isRestricted(h.url) && !isAd(h.url)
                && !(h.frameOrigin.map { RestrictedSites.isRestricted($0) || isAd($0) } ?? false)
        }
        struct Slot { var provider: String; var score: Double; var source: String? }
        var slots: [Slot] = []
        for f in main.frames where usable(f) {
            if RestrictedSites.isRestricted(f.src) { out.blocked += 1; continue }
            let sub = inside(f.src, reports)
            if sub.drm { out.blocked += 1; continue }
            let videos = sub.reports.flatMap(\.media).filter(usable)
            let own = videos.flatMap { m in addresses(m).filter { isStream($0) && !isAd($0) && !RestrictedSites.isRestricted($0) }.map { ($0, m.playing) } }
            let theirs = clean.filter { !$0.mainFrame && $0.frameOrigin.map(sub.origins.contains) ?? false }
            let src = pick(own, theirs)
            let evidence = !own.isEmpty || !theirs.isEmpty || videos.contains { m in addresses(m).isEmpty || addresses(m).contains { !RestrictedSites.isRestricted($0) } }
            if sub.restricted, src == nil, !evidence { out.blocked += 1; continue }
            let ratio = Double(f.w) / Double(f.h)
            slots.append(Slot(provider: provider(f.src), score: Double(f.w * f.h) / 10_000 + (evidence ? 50 : 0) + (f.fullscreen ? 20 : 0) + ((1.3...2.4).contains(ratio) ? 10 : 0), source: src))
        }
        for m in main.media where usable(m) {
            let all = addresses(m).filter(isStream)
            if all.contains(where: isAd) { continue }
            if m.drm || main.drm || !all.isEmpty && all.allSatisfy({ RestrictedSites.isRestricted($0) }) { out.blocked += 1; continue }
            let own = all.filter { !RestrictedSites.isRestricted($0) }.map { ($0, m.playing) }
            let src = pick(own, clean.filter { $0.mainFrame || $0.frameOrigin == origin(main.frameUrl) })
            slots.append(Slot(provider: provider(src ?? main.frameUrl), score: Double(m.w * m.h) / 10_000 + 50 + (m.playing ? 30 : 0), source: src))
        }
        if RestrictedSites.isRestricted(main.frameUrl) { slots = []; out.blocked += 1 }
        let best = slots.indices.max { slots[$0].score < slots[$1].score }
        if let best {
            out.provider = slots[best].provider
            out.main = slots[best].source.map { DetectedSource(url: $0, kind: WebInput.kind($0), provider: slots[best].provider, isLink: false) }
        }
        var others = slots.indices.filter { $0 != best }.compactMap { i in slots[i].source.map { DetectedSource(url: $0, kind: WebInput.kind($0), provider: slots[i].provider, isLink: false) } }
        for l in main.links ?? [] {
            if RestrictedSites.isRestricted(l.href) { out.blocked += 1 }
            else if isStream(l.href), !isAd(l.href) { others.append(DetectedSource(url: l.href, kind: WebInput.kind(l.href), provider: provider(l.href), isLink: true)) }
        }
        var known: Set<String> = out.main.map { [$0.url] } ?? []
        out.others = others.filter { known.insert($0.url).inserted }
        out.title = [main.page?.heading, main.page?.videoName, main.page?.title].compactMap { $0 }.first { !$0.trimmingCharacters(in: .whitespaces).isEmpty }.map(cleanTitle)
        if out.provider != nil { out.subtitles = subtitles(reports, hits) }
        return out
    }

    /// The page's subtitle files: what its players name first, then what they fetched. Only https. Files that differ
    /// only in a number are one track cut into pieces, which is no file to offer.
    static func subtitles(_ reports: [FrameReport], _ hits: [NetworkHit]) -> [PageSubtitle] {
        func fits(_ u: String) -> Bool { u.lowercased().hasPrefix("https://") && WebInput.httpURL(u) != nil && !isAd(u) && !RestrictedSites.isRestricted(u) }
        let named = reports.filter { !isAd($0.frameUrl) && !RestrictedSites.isRestricted($0.frameUrl) }.flatMap(\.media).filter { usable($0) && !$0.drm }.flatMap(\.tracks)
            .filter { fits($0.src) }.map { t in
                let l = t.lang.flatMap { language.matches($0) ? $0 : nil }
                let label = t.label.flatMap { $0.trimmingCharacters(in: .whitespaces).isEmpty ? nil : $0 } ?? l.flatMap(Languages.name) ?? WebInput.title(t.src)
                return PageSubtitle(url: t.src, label: String(label.trimmingCharacters(in: .whitespaces).prefix(60)), language: l)
            }
        let endings = [".vtt", ".webvtt", ".srt", ".ass", ".ssa"]
        let files = hits.filter { h in WebInput.path(h.url).map { p in endings.contains { p.hasSuffix($0) } } ?? false }
        func shape(_ u: String) -> String { digits.replacing(in: String(u.prefix { $0 != "?" }), with: "#") }
        let counts = Dictionary(grouping: files, by: { shape($0.url) }).mapValues(\.count)
        let seen = files.filter { fits($0.url) && (counts[shape($0.url)] ?? 0) < 3 && !pictureIndex.matches((WebInput.path($0.url)! as NSString).lastPathComponent) }
            .map { PageSubtitle(url: $0.url, label: String(WebInput.title($0.url).prefix(60)), language: nil) }
        var known = Set<String>()
        return Array((named + seen).filter { known.insert($0.url).inserted }.prefix(12))
    }

    /// Without the site's name at the end.
    static func cleanTitle(_ t: String) -> String {
        let s = spaces.replacing(in: t, with: " ").trimmingCharacters(in: .whitespaces)
        if let r = s.range(of: " - "), s.distance(from: s.startIndex, to: r.lowerBound) > 10 { return String(s[..<r.lowerBound]).trimmingCharacters(in: .whitespaces) }
        return s
    }
}

public enum Languages {
    /// Files name languages in three ways: "de", "deu" and "ger".
    private static let short = [
        "eng": "en", "hin": "hi", "mal": "ml", "tam": "ta", "tel": "te", "kan": "kn", "ben": "bn", "mar": "mr", "pan": "pa", "guj": "gu", "urd": "ur",
        "jpn": "ja", "kor": "ko", "zho": "zh", "chi": "zh", "spa": "es", "fra": "fr", "fre": "fr", "deu": "de", "ger": "de", "ita": "it", "por": "pt",
        "rus": "ru", "ara": "ar", "tur": "tr", "pol": "pl", "nld": "nl", "dut": "nl", "swe": "sv", "nor": "no", "nob": "nb", "dan": "da", "fin": "fi",
        "ces": "cs", "cze": "cs", "slk": "sk", "slo": "sk", "hun": "hu", "ron": "ro", "rum": "ro", "ell": "el", "gre": "el", "heb": "he", "tha": "th",
        "vie": "vi", "ind": "id", "may": "ms", "msa": "ms", "ukr": "uk", "bul": "bg", "hrv": "hr", "srp": "sr", "slv": "sl", "fas": "fa", "per": "fa",
        "cat": "ca", "est": "et", "lav": "lv", "lit": "lt", "fil": "tl", "tgl": "tl", "sin": "si", "nep": "ne",
    ]

    /// "hin" and "hi-IN" are both "hi".
    public static func base(_ tag: String?) -> String? {
        guard let t = tag?.lowercased().replacingOccurrences(of: "_", with: "-").split(separator: "-").first.map(String.init), !t.isEmpty, t != "und" else { return nil }
        return short[t] ?? t
    }

    public static func same(_ a: String?, _ b: String?) -> Bool { base(a).map { $0 == base(b) } ?? false }

    public static func name(_ tag: String) -> String? {
        guard let b = base(tag) else { return nil }
        let n = Locale(identifier: "en").localizedString(forLanguageCode: b)
        return n.flatMap { $0.isEmpty || $0 == b ? nil : $0 }
    }
}
