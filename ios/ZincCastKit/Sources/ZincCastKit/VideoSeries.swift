import Foundation

/// A video on this phone: from the photo library, a chosen folder or the app's own folder.
public struct LocalVideo: Identifiable, Hashable, Codable, Sendable {
    /// Stable address: "photo:<asset id>" or "file:<folder id>/<path>".
    public var id: String
    /// The file's own name, with its ending where it has one.
    public var fileName: String
    public var durationMs: Int64
    public var sizeBytes: Int64
    public var folder: String
    public var folderID: String
    public var modified: Date
    public var width: Int
    public var height: Int

    public init(id: String, fileName: String, durationMs: Int64 = 0, sizeBytes: Int64 = 0, folder: String = "", folderID: String = "",
                modified: Date = .distantPast, width: Int = 0, height: Int = 0) {
        self.id = id; self.fileName = fileName; self.durationMs = durationMs; self.sizeBytes = sizeBytes
        self.folder = folder; self.folderID = folderID; self.modified = modified; self.width = width; self.height = height
    }

    public var title: String { MediaTitles.display(fileName) }
    public var kind: String {
        let e = (fileName as NSString).pathExtension.uppercased()
        return e.isEmpty ? "Video" : e
    }
}

/// One episode on this phone. `season` is nil if its name says none.
public struct Episode: Hashable, Sendable {
    public var video: LocalVideo
    public var season: Int?
    public var number: Int
    /// "S3 E13", or "Episode 13" without a season.
    public var label: String { season.map { "S\($0) E\(number)" } ?? "Episode \(number)" }

    static func order(_ a: Episode, _ b: Episode) -> Int {
        let s = (a.season ?? 1) - (b.season ?? 1)
        return s != 0 ? s : a.number - b.number
    }
}

/// Episodes of one name, in order. The same episode can be there twice, as two files.
public struct Series: Identifiable, Hashable, Sendable {
    public var id: String
    public var title: String
    public var episodes: [Episode]

    public func episode(of video: String) -> Episode? { episodes.first { $0.video.id == video } }
    /// What comes after `e`; another copy of `e` doesn't.
    public func next(_ e: Episode) -> Episode? { episodes.first { Episode.order($0, e) > 0 } }
    /// `e` and what follows it, each episode once: the queue that plays on by itself.
    public func from(_ e: Episode) -> [Episode] { Array(sequence(first: e, next: { next($0) })) }
}

/// Series among the videos on this phone, by their file names alone. The rules are the Android app's.
public enum VideoSeries {
    public struct Library: Sendable {
        public var series: [Series] = []
        public var others: [LocalVideo] = []
        private var bySeries: [String: Int] = [:]
        init(series: [Series], others: [LocalVideo]) {
            self.series = series; self.others = others
            for (i, s) in series.enumerated() { for e in s.episodes { bySeries[e.video.id] = i } }
        }
        public init() {}
        public func series(of video: String) -> Series? { bySeries[video].map { series[$0] } }
    }

    struct Name: Equatable {
        var title: String
        var season: Int?
        var number: Int
        /// The title comes after the number, where "S01E02 Pilot" has the name of the episode.
        var follows = false
    }

    private static let seasonEpisode = [
        Pattern("(?<![\\p{L}\\p{N}])s(\\d{1,2})[\\s.\\-]*(?:episode|ep|e)[\\s.\\-]*(\\d{1,4})(?!\\d)"),
        Pattern("(?<![\\p{L}\\p{N}])season[\\s.\\-]*(\\d{1,2})[\\s.,\\-]*(?:episode|ep|e)[\\s.\\-]*(\\d{1,4})(?!\\d)"),
        Pattern("(?<![\\p{L}\\p{N}])(\\d{1,2})x(\\d{2,3})(?![\\p{L}\\p{N}])"),
    ]
    private static let episode = [
        Pattern("(?<![\\p{L}\\p{N}])(?:episode|ep)[\\s.#\\-]*(\\d{1,4})(?!\\d)"),
        Pattern("(?<![\\p{L}\\p{N}])e(\\d{2,4})(?![\\p{L}\\p{N}])"),
        Pattern("(?<=\\S)\\s+-\\s+(\\d{1,4})(?:v\\d)?(?=\\s*(?:[\\[(]|$))", ignoreCase: false),
    ]
    private static let seasonAtEnd = Pattern("(?:^|[\\s\\-(]+)(?:season\\s*|s)(\\d{1,2})\\)?$")
    private static let handle = Pattern("@[\\w.]+", ignoreCase: false)
    private static let inBrackets = Pattern("\\[[^\\]]*]|【[^】]*】", ignoreCase: false)
    private static let quality = Pattern(
        "(?<![\\p{L}\\p{N}])(?:\\d{3,4}[pi]|[248]k|uhd|hdr10|hdr|web[\\s.\\-]?dl|web[\\s.\\-]?rip|blu[\\s.\\-]?ray|" +
            "b[dr]rip|hdtv|dvdrip|x26[45]|h[\\s.]?26[45]|hevc|10bit)(?![\\p{L}\\p{N}]).*$")
    private static let spaces = Pattern("\\s+")
    private static let notLetters = Pattern("[^\\p{L}\\p{M}\\p{N}]+", ignoreCase: false)
    private static let generalFolders: Set<String> = [
        "", "download", "downloads", "telegram", "telegram video", "movies", "movie", "films", "video", "videos",
        "whatsapp video", "whatsapp", "camera", "dcim", "series", "tv", "tv shows", "shows", "anime", "recents", "favourites", "favorites",
        "zinc cast", "photos",
    ]

    static func parse(_ fileName: String) -> Name? {
        // A channel's handle is no title, but the number can hang on it.
        parseReadable(readable(handle.replacing(in: fileName, with: " "))) ?? parseReadable(readable(fileName))
    }

    private static func parseReadable(_ name: String) -> Name? {
        for r in seasonEpisode { if let m = r.first(in: name) { return named(name, m, Int(m.groups[1]), Int(m.groups[2])!) } }
        for (i, r) in episode.enumerated() {
            guard let m = r.first(in: name), let number = Int(m.groups[1]) else { continue }
            // "Trip - 2024" and "Clip - 1080" are no episodes.
            if i < 2 || !((1900...2099).contains(number) || [480, 720, 1080, 1440, 2160].contains(number)) { return named(name, m, nil, number) }
        }
        return nil
    }

    private static func named(_ name: String, _ m: Pattern.Match, _ season: Int?, _ number: Int) -> Name {
        let after = String(name[m.range.upperBound...])
        var title = tidy(String(name[..<m.range.lowerBound]))
        if title.isEmpty {
            let brackets = after.hasPrefix("]")
            return Name(title: tidy(brackets ? String(after.dropFirst()) : after), season: season, number: number, follows: !brackets)
        }
        var season = season
        if season == nil, let s = seasonAtEnd.first(in: title) {
            season = Int(s.groups[1])
            title = String(title[..<s.range.lowerBound])
        }
        return Name(title: title, season: season, number: number)
    }

    private static func readable(_ s: String) -> String {
        let stem: String
        if let dot = s.lastIndex(of: "."), dot != s.startIndex, MediaTitles.extensions.contains(s[s.index(after: dot)...].lowercased()) { stem = String(s[..<dot]) } else { stem = s }
        let spaced = stem.replacingOccurrences(of: "_", with: " ")
        return spaced.trimmingCharacters(in: .whitespaces).contains(" ") ? spaced : spaced.replacingOccurrences(of: ".", with: " ")
    }

    private static func tidy(_ part: String) -> String {
        let t = spaces.replacing(in: quality.replacing(in: inBrackets.replacing(in: part, with: " "), with: " "), with: " ")
        func wordy(_ c: Character) -> Bool { c.isLetter || c.isNumber }
        guard let first = t.firstIndex(where: wordy), let last = t.lastIndex(where: { wordy($0) || ")!?".contains($0) }), first <= last else { return "" }
        return String(t[first...last])
    }

    private static func key(_ title: String) -> String {
        notLetters.replacing(in: title.precomposedStringWithCompatibilityMapping.lowercased(), with: "")
    }

    /// Two or more different episodes of one name make a series, in whatever folders they are; every other video
    /// stays as it is. Series come newest file first, the others in the order of `videos`.
    public static func group(_ videos: [LocalVideo]) -> Library {
        struct Entry { var name: Name; var episode: Episode }
        let named = videos.compactMap { v in parse(v.fileName).map { Entry(name: $0, episode: Episode(video: v, season: $0.season, number: $0.number)) } }
        func series(_ entries: [Entry], key: (Entry) -> String, title: (Entry) -> String) -> [Series] {
            Dictionary(grouping: entries, by: key).compactMap { k, of in
                let episodes = of.map(\.episode).sorted { let o = Episode.order($0, $1); return o != 0 ? o < 0 : $0.video.id > $1.video.id }
                guard !k.isEmpty, Episode.order(episodes.first!, episodes.last!) != 0 else { return nil }
                // The spelling most of the files have.
                let spelling = Dictionary(grouping: of.map(title), by: { $0 }).max { ($0.value.count, $1.key) < ($1.value.count, $0.key) }!.key
                return Series(id: k, title: spelling, episodes: episodes)
            }
        }
        func folder(_ e: Entry) -> String? {
            let f = e.episode.video.folder.trimmingCharacters(in: .whitespaces)
            return generalFolders.contains(f.lowercased()) ? nil : f
        }
        let byTitle = series(named.filter { !$0.name.title.isEmpty }, key: { key($0.name.title) }, title: { $0.name.title })
        let done = Set(byTitle.flatMap { $0.episodes.map(\.video.id) })
        // "S01E01 Pilot", "S01E02 The Trip": only the folder says which series it is.
        let byFolder = series(named.filter { !done.contains($0.episode.video.id) && ($0.name.follows || $0.name.title.isEmpty) && folder($0) != nil },
                              key: { "folder " + $0.episode.video.folderID }, title: { folder($0)! })
        let all = (byTitle + byFolder).sorted { a, b in
            let x = a.episodes.map(\.video.modified).max()!, y = b.episodes.map(\.video.modified).max()!
            return x != y ? x > y : a.id < b.id
        }
        let grouped = Set(all.flatMap { $0.episodes.map(\.video.id) })
        return Library(series: all, others: videos.filter { !grouped.contains($0.id) })
    }
}
