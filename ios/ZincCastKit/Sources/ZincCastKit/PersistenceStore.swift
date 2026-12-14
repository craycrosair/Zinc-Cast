import Foundation

/// A storage key. Restricted to `[a-z0-9_-]{1,64}` so it can never escape the store's directory.
public struct StoreKey: Hashable, Sendable, CustomStringConvertible {
    public let name: String

    public init?(_ name: String) {
        guard (1...64).contains(name.count),
              name.unicodeScalars.allSatisfy({ ("a"..."z").contains($0) || ("0"..."9").contains($0) || $0 == "_" || $0 == "-" })
        else { return nil }
        self.name = name
    }

    private init(known name: String) { self.name = name }

    public var description: String { name }

    // Keys used by the app.
    public static let queues = StoreKey(known: "queues")
    public static let resumeHistory = StoreKey(known: "resume-history")
    public static let photoCastOptions = StoreKey(known: "photo-cast-options")
    public static let savedPlaylists = StoreKey(known: "saved-playlists")
}

public enum StoreError: Error, Equatable, Sendable {
    /// The stored file is larger than `JSONFileStore.maxBytes`.
    case tooLarge
    /// The stored data could not be decoded; the caller may reset that key.
    case corrupt(key: String)
}

/// Stores each key as one JSON file in `directory`, written atomically.
///
/// File I/O is synchronous: call it off the main actor. On iOS the files get
/// "complete until first user authentication" data protection.
public struct JSONFileStore: KeyValueStore {
    public static let maxBytes = 8 * 1024 * 1024
    public let directory: URL

    public init(directory: URL) {
        self.directory = directory
    }

    private func fileURL(_ key: StoreKey) -> URL {
        directory.appendingPathComponent(key.name + ".json", isDirectory: false)
    }

    public func load<Value: Decodable>(_ type: Value.Type, key: StoreKey) throws -> Value? {
        let url = fileURL(key)
        guard FileManager.default.fileExists(atPath: url.path) else { return nil }
        let attributes = try FileManager.default.attributesOfItem(atPath: url.path)
        if let size = attributes[.size] as? NSNumber, size.intValue > Self.maxBytes { throw StoreError.tooLarge }
        let data = try Data(contentsOf: url)
        guard data.count <= Self.maxBytes else { throw StoreError.tooLarge }
        do {
            return try JSONDecoder().decode(Value.self, from: data)
        } catch {
            throw StoreError.corrupt(key: key.name)
        }
    }

    public func save<Value: Encodable>(_ value: Value, key: StoreKey) throws {
        let data = try JSONEncoder().encode(value)
        guard data.count <= Self.maxBytes else { throw StoreError.tooLarge }
        try FileManager.default.createDirectory(at: directory, withIntermediateDirectories: true)
        var options: Data.WritingOptions = [.atomic]
        #if os(iOS)
        options.insert(.completeFileProtectionUntilFirstUserAuthentication)
        #endif
        try data.write(to: fileURL(key), options: options)
    }

    public func remove(key: StoreKey) throws {
        let url = fileURL(key)
        guard FileManager.default.fileExists(atPath: url.path) else { return }
        try FileManager.default.removeItem(at: url)
    }
}

/// A thread-safe in-memory store (SwiftUI previews, tests, and a fallback when the disk store fails).
public final class InMemoryStore: KeyValueStore, @unchecked Sendable {
    private let lock = NSLock()
    private var values: [StoreKey: Data] = [:]

    public init() {}

    public func load<Value: Decodable>(_ type: Value.Type, key: StoreKey) throws -> Value? {
        guard let data = lock.withLock({ values[key] }) else { return nil }
        do {
            return try JSONDecoder().decode(Value.self, from: data)
        } catch {
            throw StoreError.corrupt(key: key.name)
        }
    }

    public func save<Value: Encodable>(_ value: Value, key: StoreKey) throws {
        let data = try JSONEncoder().encode(value)
        lock.withLock { values[key] = data }
    }

    public func remove(key: StoreKey) throws {
        _ = lock.withLock { values.removeValue(forKey: key) }
    }
}

/// Recently played items with their resume positions (Home's "Continue" and "Recent" rows).
public struct ResumeHistory: Codable, Equatable, Sendable {
    public static let capacity = 200

    /// Newest first.
    public private(set) var entries: [ResumePoint] = []

    public init() {}

    /// Records or refreshes an item. A point not worth resuming removes the item's old position but keeps it
    /// listed as recent with position 0.
    public mutating func record(_ point: ResumePoint) {
        entries.removeAll { $0.itemID == point.itemID }
        var stored = point
        if point.resumePositionMs == nil { stored.positionMs = 0 }
        entries.insert(stored, at: 0)
        entries.sort { $0.updatedAt > $1.updatedAt }
        if entries.count > Self.capacity { entries.removeLast(entries.count - Self.capacity) }
    }

    /// The position to resume `itemID` from, or nil.
    public func resumePositionMs(for itemID: String) -> Int64? {
        entries.first { $0.itemID == itemID }?.resumePositionMs
    }

    /// Items with a resumable position, newest first.
    public func continueWatching(limit: Int) -> [ResumePoint] {
        Array(entries.lazy.filter { $0.resumePositionMs != nil }.prefix(max(limit, 0)))
    }

    /// Most recently played item ids, newest first.
    public func recentItemIDs(limit: Int) -> [String] {
        Array(entries.prefix(max(limit, 0)).map(\.itemID))
    }

    public mutating func forget(itemID: String) {
        entries.removeAll { $0.itemID == itemID }
    }

    public mutating func clear() {
        entries.removeAll()
    }

    private enum CodingKeys: String, CodingKey { case entries }

    public init(from decoder: any Decoder) throws {
        let container = try decoder.container(keyedBy: CodingKeys.self)
        self.init()
        let decoded = try container.decodeIfPresent([ResumePoint].self, forKey: .entries) ?? []
        // Oldest first so newer duplicates win, then the capacity is enforced.
        for point in decoded.sorted(by: { $0.updatedAt < $1.updatedAt }) {
            record(point)
        }
    }
}
