import Foundation

/// Something that was cast, with the last position the TV reported.
public struct CastRecord: Codable, Hashable, Sendable {
    public var url: String
    public var title: String
    public var positionMs: Int64
    public var durationMs: Int64?
    /// Milliseconds since 1970.
    public var at: Int64
    public var tvName: String?
    /// A channel whose playlist asks for headers: they stay in the playlist and are looked up there again.
    public var needsHeaders: Bool

    public init(url: String, title: String, positionMs: Int64 = 0, durationMs: Int64? = nil, at: Int64, tvName: String? = nil, needsHeaders: Bool = false) {
        self.url = url; self.title = title; self.positionMs = positionMs; self.durationMs = durationMs
        self.at = at; self.tvName = tvName; self.needsHeaders = needsHeaders
    }

    public var isUnfinished: Bool { positionMs > 5_000 && (durationMs.map { positionMs < $0 - 30_000 } ?? true) }

    // The Android app's names, so that a backup fits both.
    enum CodingKeys: String, CodingKey { case url = "u", title = "t", positionMs = "p", durationMs = "d", at = "a", tvName = "tv", needsHeaders = "h" }
    public init(from d: any Decoder) throws {
        let c = try d.container(keyedBy: CodingKeys.self)
        url = try c.decode(String.self, forKey: .url)
        title = try c.decode(String.self, forKey: .title)
        positionMs = try c.decodeIfPresent(Int64.self, forKey: .positionMs) ?? 0
        durationMs = try c.decodeIfPresent(Int64.self, forKey: .durationMs)
        at = try c.decode(Int64.self, forKey: .at)
        tvName = try c.decodeIfPresent(String.self, forKey: .tvName)
        needsHeaders = try c.decodeIfPresent(Bool.self, forKey: .needsHeaders) ?? false
    }
}

/// One "Continue watching" for what was watched on this phone and on a TV.
public enum ContinueWatching {
    public struct Item: Identifiable, Hashable, Sendable {
        /// The video's id, or a web address.
        public var id: String
        public var title: String
        /// Where to go on; 0 for the next episode.
        public var positionMs: Int64
        public var durationMs: Int64
        /// How much of it was watched (0 to 1), nil if its length isn't known.
        public var fraction: Double?
        public var at: Int64
        /// The file on this phone, or nil for something from the web.
        public var video: LocalVideo?
        /// "S3 E13" for an episode of a series.
        public var episode: String?
        /// The episode before was watched to its end, and this one is next.
        public var isNext = false
        public var tvName: String?
        public var needsHeaders = false

        public var leftMs: Int64? { durationMs > 0 && !isNext ? max(0, durationMs - positionMs) : nil }
    }

    /// The newest first, each series once. Live channels have no place to go on from.
    public static func of(videos: [LocalVideo]?, library: VideoSeries.Library, memory: PlaybackMemory, casts: [CastRecord],
                          isChannel: (String) -> Bool = { _ in false }, max: Int = 20) -> [Item] {
        var out: [Item] = []
        var inSeries: [String: (Episode, ItemMemory)] = [:]
        for v in videos ?? [] {
            guard var seen = memory[v.id] else { continue }
            if seen.durationMs <= 0 { seen.durationMs = v.durationMs }
            guard seen.finished || goesOn(seen) else { continue }
            if let s = library.series(of: v.id), let e = s.episode(of: v.id) {
                if inSeries[s.id].map({ $0.1.updatedAt < seen.updatedAt }) ?? true { inSeries[s.id] = (e, seen) }
            } else if goesOn(seen) { out.append(item(v, seen, nil)) }
        }
        for s in library.series {
            guard let (e, seen) = inSeries[s.id] else { continue }
            if goesOn(seen) { out.append(item(e.video, seen, e.label)) }
            else if seen.finished, let n = s.next(e) {
                out.append(Item(id: n.video.id, title: n.video.title, positionMs: 0, durationMs: n.video.durationMs, fraction: nil,
                                at: seen.updatedAt, video: n.video, episode: n.label, isNext: true))
            }
        }
        for c in casts where c.isUnfinished && (c.url.hasPrefix("http://") || c.url.hasPrefix("https://")) && !c.needsHeaders && !isChannel(c.url) {
            let d = c.durationMs ?? 0
            out.append(Item(id: c.url, title: c.title, positionMs: c.positionMs, durationMs: d, fraction: d > 0 ? Swift.min(1, Double(c.positionMs) / Double(d)) : nil,
                            at: c.at, video: nil, tvName: c.tvName))
        }
        var known = Set<String>()
        return Array(out.sorted { $0.at > $1.at }.filter { known.insert(PlaybackKeys.of($0.id)).inserted }.prefix(max))
    }

    private static func goesOn(_ m: ItemMemory) -> Bool { !m.finished && m.durationMs > 0 && ResumePolicy.shouldResume(m.positionMs, m.durationMs) }
    private static func item(_ v: LocalVideo, _ m: ItemMemory, _ episode: String?) -> Item {
        Item(id: v.id, title: v.title, positionMs: m.positionMs, durationMs: m.durationMs, fraction: Swift.min(1, Double(m.positionMs) / Double(m.durationMs)),
             at: m.updatedAt, video: v, episode: episode)
    }
}
