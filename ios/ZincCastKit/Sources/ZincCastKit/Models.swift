import Foundation

/// The six top-level destinations of Zinc Cast, in navigation order. There is no Radio destination.
public enum Destination: String, CaseIterable, Codable, Sendable, Identifiable {
    case home
    case browser
    case videos
    case liveTV
    case music
    case photos

    /// The destination shown on first launch.
    public static let initial: Destination = .home

    public var id: String { rawValue }

    /// The user-visible title.
    public var title: String {
        switch self {
        case .home: "Home"
        case .browser: "Browser"
        case .videos: "Videos"
        case .liveTV: "Live TV"
        case .music: "Music"
        case .photos: "Photos"
        }
    }

    /// SF Symbol name for the destination's icon (resolved by the app target).
    public var symbolName: String {
        switch self {
        case .home: "house.fill"
        case .browser: "globe"
        case .videos: "film.stack"
        case .liveTV: "dot.radiowaves.left.and.right"
        case .music: "music.note"
        case .photos: "photo.on.rectangle"
        }
    }
}

/// The kind of media an item holds. Each kind has its own queue.
public enum MediaKind: String, CaseIterable, Codable, Sendable {
    case music
    case video
    case photo
}

/// Where an item's bytes come from. Local files are referenced by an opaque security-scoped bookmark,
/// never by a raw filesystem path.
public enum MediaSource: Codable, Hashable, Sendable {
    case localFile(bookmark: Data, displayName: String)
    case remote(url: URL)

    /// A short, human-readable name for the source.
    public var displayName: String {
        switch self {
        case let .localFile(_, displayName):
            return displayName
        case let .remote(url):
            let last = url.lastPathComponent
            if !last.isEmpty, last != "/" {
                return last.removingPercentEncoding ?? last
            }
            if let host = url.host, !host.isEmpty {
                return host
            }
            return url.absoluteString
        }
    }
}

/// One playable or viewable item.
public struct MediaItem: Identifiable, Codable, Hashable, Sendable {
    public var id: String
    public var kind: MediaKind
    public var title: String
    public var source: MediaSource
    public var durationMs: Int64?
    public var artist: String?

    public init(
        id: String,
        kind: MediaKind,
        title: String,
        source: MediaSource,
        durationMs: Int64? = nil,
        artist: String? = nil
    ) {
        self.id = id
        self.kind = kind
        self.title = title
        self.source = source
        self.durationMs = durationMs
        self.artist = artist
    }
}

/// A remembered playback position for an item.
public struct ResumePoint: Codable, Hashable, Sendable {
    /// Positions before this are not worth resuming (ms).
    public static let minimumPositionMs: Int64 = 10_000
    /// At or beyond this fraction of the duration the item counts as finished.
    public static let completionFraction: Double = 0.95

    public var itemID: String
    public var positionMs: Int64
    public var durationMs: Int64?
    public var updatedAt: Date

    public init(itemID: String, positionMs: Int64, durationMs: Int64?, updatedAt: Date) {
        self.itemID = itemID
        self.positionMs = positionMs
        self.durationMs = durationMs
        self.updatedAt = updatedAt
    }

    /// Whether a position is worth storing: past the minimum and, when the duration is known and positive,
    /// before the completion point.
    public static func shouldStore(positionMs: Int64, durationMs: Int64?) -> Bool {
        guard positionMs >= minimumPositionMs else { return false }
        guard let durationMs, durationMs > 0 else { return true }
        return Double(positionMs) < Double(durationMs) * completionFraction
    }

    /// The position to resume from, or nil when this point should not be offered.
    public var resumePositionMs: Int64? {
        Self.shouldStore(positionMs: positionMs, durationMs: durationMs) ? positionMs : nil
    }
}

/// Text formatting shared by all screens.
public enum DisplayText {
    /// "0:05", "4:07", "1:02:03". Negative values format as "0:00".
    public static func duration(ms: Int64) -> String {
        let totalSeconds = max(ms, 0) / 1000
        let hours = totalSeconds / 3600
        let minutes = (totalSeconds % 3600) / 60
        let seconds = totalSeconds % 60
        if hours > 0 {
            return "\(hours):\(twoDigits(minutes)):\(twoDigits(seconds))"
        }
        return "\(minutes):\(twoDigits(seconds))"
    }

    /// A readable title from a file name: drops one trailing extension of 1–5 letters or digits, turns
    /// underscores into spaces and collapses whitespace. Returns `name` unchanged if nothing would remain.
    public static func fileTitle(_ name: String) -> String {
        var base = Substring(name)
        if let dot = base.lastIndex(of: ".") {
            let ext = base[base.index(after: dot)...]
            let isExtension = (1...5).contains(ext.count)
                && ext.unicodeScalars.allSatisfy { $0.isASCII && CharacterSet.alphanumerics.contains($0) }
            if isExtension, dot != base.startIndex {
                base = base[..<dot]
            }
        }
        let words = base
            .replacingOccurrences(of: "_", with: " ")
            .split(whereSeparator: { $0.isWhitespace })
        let result = words.joined(separator: " ")
        return result.isEmpty ? name : result
    }

    private static func twoDigits(_ value: Int64) -> String {
        value < 10 ? "0\(value)" : "\(value)"
    }
}
