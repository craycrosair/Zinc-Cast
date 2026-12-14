import Foundation

/// Request headers a playlist entry asks for (mirrors the Rust `StreamHeaders` record). Values can carry tokens,
/// so descriptions name the headers present, never their values.
public struct StreamHeaderSet: Equatable, Hashable, Codable, Sendable, CustomStringConvertible, CustomDebugStringConvertible {
    public var userAgent: String?
    public var referer: String?
    public var origin: String?

    public init(userAgent: String? = nil, referer: String? = nil, origin: String? = nil) {
        self.userAgent = userAgent
        self.referer = referer
        self.origin = origin
    }

    public var isEmpty: Bool { userAgent == nil && referer == nil && origin == nil }

    public var description: String {
        let present = [("user-agent", userAgent), ("referer", referer), ("origin", origin)]
            .filter { $0.1 != nil }.map(\.0)
        return "StreamHeaderSet(\(present.joined(separator: ", ")))"
    }

    public var debugDescription: String { description }
}

extension StreamHeaderSet: CustomReflectable {
    /// `dump()` and Mirror-based tools see only which headers are present.
    public var customMirror: Mirror {
        Mirror(self, children: ["present": description], displayStyle: .struct)
    }
}

/// One Live TV channel from a user-managed playlist (mirrors the Rust `PlaylistChannel` record).
public struct LiveChannel: Identifiable, Equatable, Hashable, Codable, Sendable, CustomStringConvertible, CustomReflectable {
    /// Stable within one playlist: position plus name.
    public var id: String
    public var name: String
    /// The stream URL exactly as listed. May contain tokens: never log it (see `description`).
    public var streamURL: String
    public var group: String?
    public var logoURL: String?
    public var tvgID: String?
    /// The entry asked for headers/DRM a TV or the platform player may not send.
    public var needsHeaders: Bool
    public var requestHeaders: StreamHeaderSet?

    public init(
        id: String, name: String, streamURL: String, group: String? = nil, logoURL: String? = nil,
        tvgID: String? = nil, needsHeaders: Bool = false, requestHeaders: StreamHeaderSet? = nil
    ) {
        self.id = id
        self.name = name
        self.streamURL = streamURL
        self.group = group
        self.logoURL = logoURL
        self.tvgID = tvgID
        self.needsHeaders = needsHeaders
        self.requestHeaders = requestHeaders
    }

    /// Redacted: name and host only.
    public var description: String {
        let host = URLComponents(string: streamURL)?.host ?? "?"
        return "LiveChannel(\(name) @ \(host))"
    }

    /// `dump()` and Mirror-based tools see the redacted description only.
    public var customMirror: Mirror {
        Mirror(self, children: ["id": id, "redacted": description, "group": group as Any], displayStyle: .struct)
    }

    /// Whether the phone can try to play it locally. iOS has no public API to send per-stream headers with
    /// AVPlayer, so header-dependent channels are offered for casting only.
    public var playableOnPhone: Bool {
        !needsHeaders && (requestHeaders?.isEmpty ?? true)
    }
}

/// A parsed playlist (mirrors the Rust `Playlist` record).
public struct LivePlaylist: Equatable, Codable, Sendable {
    public var channels: [LiveChannel]
    /// Entries the parser rejected (unsupported scheme, too long, malformed).
    public var skippedEntries: Int

    public init(channels: [LiveChannel], skippedEntries: Int = 0) {
        self.channels = channels
        self.skippedEntries = skippedEntries
    }

    /// Group names in first-seen order (channels without a group are not listed).
    public var groups: [String] {
        var seen = Set<String>()
        return channels.compactMap(\.group).filter { seen.insert($0).inserted }
    }

    /// Case- and diacritic-insensitive name filter, optionally within a group.
    public func filtered(query: String, group: String? = nil) -> [LiveChannel] {
        let needle = query.trimmingCharacters(in: .whitespacesAndNewlines)
        return channels.filter { channel in
            (group == nil || channel.group == group)
                && (needle.isEmpty || channel.name.range(of: needle, options: [.caseInsensitive, .diacriticInsensitive]) != nil)
        }
    }
}

/// HTTP cache validators stored with a downloaded playlist (mirrors `PlaylistValidators`).
public struct PlaylistCacheValidators: Equatable, Codable, Sendable {
    public var etag: String?
    public var lastModified: String?

    public init(etag: String? = nil, lastModified: String? = nil) {
        self.etag = etag
        self.lastModified = lastModified
    }
}

public enum PlaylistFetchStage: Equatable, Sendable {
    case connecting
    case downloading
    case reading
    case done
}

public struct PlaylistFetchProgress: Equatable, Sendable {
    public var stage: PlaylistFetchStage
    public var bytesReceived: Int64
    public var bytesTotal: Int64?
    public var channels: Int

    public init(stage: PlaylistFetchStage, bytesReceived: Int64 = 0, bytesTotal: Int64? = nil, channels: Int = 0) {
        self.stage = stage
        self.bytesReceived = bytesReceived
        self.bytesTotal = bytesTotal
        self.channels = channels
    }

    /// 0...1 when the total is known.
    public var fraction: Double? {
        guard let bytesTotal, bytesTotal > 0 else { return nil }
        return min(Double(bytesReceived) / Double(bytesTotal), 1)
    }
}

public enum PlaylistFetchResult: Equatable, Sendable {
    /// HTTP 304: the saved copy is current; store the refreshed validators.
    case notModified(PlaylistCacheValidators)
    case fetched(LivePlaylist, PlaylistCacheValidators)
}

/// A user-managed playlist entry in the app's list (no preloaded or bundled sources exist).
public struct SavedPlaylist: Identifiable, Equatable, Codable, Sendable {
    public enum Origin: Equatable, Codable, Sendable, CustomStringConvertible, CustomDebugStringConvertible, CustomReflectable {
        /// Downloaded from an https URL the user entered. The URL may carry credentials (e.g. `username=` and
        /// `password=` query items): it is never printed; descriptions show the host only.
        case remote(url: String)
        /// Imported from a file the user picked.
        case importedFile(displayName: String)

        public var description: String {
            switch self {
            case let .remote(url): "remote(\(URLComponents(string: url)?.host ?? "?"))"
            case let .importedFile(name): "importedFile(\(name))"
            }
        }

        public var debugDescription: String { description }

        public var customMirror: Mirror {
            Mirror(self, children: ["redacted": description], displayStyle: .enum)
        }
    }

    public var id: String
    public var title: String
    public var origin: Origin
    public var validators: PlaylistCacheValidators?
    public var updatedAt: Date?

    public init(id: String, title: String, origin: Origin, validators: PlaylistCacheValidators? = nil, updatedAt: Date? = nil) {
        self.id = id
        self.title = title
        self.origin = origin
        self.validators = validators
        self.updatedAt = updatedAt
    }
}
