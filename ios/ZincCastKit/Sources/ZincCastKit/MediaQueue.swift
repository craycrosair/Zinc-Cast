import Foundation

/// How a queue continues after its current item.
public enum RepeatMode: String, Codable, Sendable, CaseIterable {
    case off
    case one
    case all
}

/// Why the queue is moving to the next item.
public enum AdvanceReason: Sendable {
    /// The current item finished on its own: `RepeatMode.one` replays it.
    case playbackEnded
    /// The user pressed Next: always moves on (wrapping when repeat is `one` or `all`).
    case userSkip
}

/// Queue actions the UI may offer. `MediaQueue.availableActions` lists only those that can do something,
/// so the UI hides the rest instead of showing disabled controls.
public enum QueueAction: String, Sendable, CaseIterable {
    case play
    case next
    case previous
    case clear
    case repeatMode
    case reorder
    case remove
}

/// An ordered queue of one media kind.
///
/// Invariants, kept after every mutation and after decoding: all items have `kind`; item ids are unique;
/// `currentIndex` is nil when the queue is empty and otherwise nil or a valid index.
public struct MediaQueue: Codable, Equatable, Sendable {
    public private(set) var kind: MediaKind
    public private(set) var items: [MediaItem]
    public private(set) var currentIndex: Int?
    public private(set) var repeatMode: RepeatMode

    public init(kind: MediaKind) {
        self.kind = kind
        self.items = []
        self.currentIndex = nil
        self.repeatMode = .off
    }

    public var isEmpty: Bool { items.isEmpty }
    public var count: Int { items.count }

    /// The current item, if one is selected.
    public var current: MediaItem? {
        guard let currentIndex, items.indices.contains(currentIndex) else { return nil }
        return items[currentIndex]
    }

    /// Appends items of this queue's kind whose ids are not queued yet (duplicates inside `newItems` are
    /// added once). Returns the number added. The current item does not change.
    @discardableResult
    public mutating func append(_ newItems: [MediaItem]) -> Int {
        var known = Set(items.map(\.id))
        var added = 0
        for item in newItems where item.kind == kind && !known.contains(item.id) {
            items.append(item)
            known.insert(item.id)
            added += 1
        }
        return added
    }

    /// Inserts `item` right after the current item, or at the end when nothing is current.
    /// Returns false for an item of another kind or an id already queued.
    @discardableResult
    public mutating func insertNext(_ item: MediaItem) -> Bool {
        guard item.kind == kind, !items.contains(where: { $0.id == item.id }) else { return false }
        if let currentIndex {
            items.insert(item, at: currentIndex + 1)
        } else {
            items.append(item)
        }
        return true
    }

    /// Removes the item with `id`. When it was current, the following item becomes current (or the new last
    /// item when it was last).
    public mutating func remove(id: String) {
        guard let index = items.firstIndex(where: { $0.id == id }) else { return }
        items.remove(at: index)
        guard let current = currentIndex else { return }
        if items.isEmpty {
            currentIndex = nil
        } else if index < current {
            currentIndex = current - 1
        } else if index == current {
            currentIndex = min(index, items.count - 1)
        }
    }

    /// Moves the items at `source` to `destination`, with the semantics of SwiftUI's `onMove`
    /// (`destination` is an index in the array before the move). The current item stays current.
    public mutating func move(fromOffsets source: IndexSet, toOffset destination: Int) {
        let valid = source.filter { items.indices.contains($0) }
        guard !valid.isEmpty else { return }
        let currentID = current?.id
        let target = min(max(destination, 0), items.count)
        let moving = valid.map { items[$0] }
        let removedBeforeTarget = valid.filter { $0 < target }.count
        for index in valid.sorted(by: >) {
            items.remove(at: index)
        }
        items.insert(contentsOf: moving, at: target - removedBeforeTarget)
        if let currentID {
            currentIndex = items.firstIndex(where: { $0.id == currentID })
        }
    }

    /// Makes the item with `id` current. Returns false when it is not queued.
    @discardableResult
    public mutating func select(id: String) -> Bool {
        guard let index = items.firstIndex(where: { $0.id == id }) else { return false }
        currentIndex = index
        return true
    }

    /// Removes every item.
    public mutating func clear() {
        items.removeAll()
        currentIndex = nil
    }

    /// Sets the repeat mode. Photo queues have no "repeat one": it becomes `.all`.
    public mutating func setRepeatMode(_ mode: RepeatMode) {
        repeatMode = (kind == .photo && mode == .one) ? .all : mode
    }

    /// Moves to the next item and returns it, or returns nil when the queue has ended (repeat off; the last
    /// item stays current). With nothing current, the first item is selected.
    @discardableResult
    public mutating func advance(_ reason: AdvanceReason = .playbackEnded) -> MediaItem? {
        guard !items.isEmpty else { return nil }
        guard let index = currentIndex else {
            currentIndex = 0
            return items[0]
        }
        if reason == .playbackEnded, repeatMode == .one {
            return items[index]
        }
        if index + 1 < items.count {
            currentIndex = index + 1
            return items[index + 1]
        }
        if repeatMode == .off {
            return nil
        }
        currentIndex = 0
        return items[0]
    }

    /// Moves to the previous item and returns it. At the first item, repeat `all` wraps to the last item;
    /// otherwise the first item stays current and is returned. With nothing current, selects the first item.
    @discardableResult
    public mutating func goBack() -> MediaItem? {
        guard !items.isEmpty else { return nil }
        guard let index = currentIndex else {
            currentIndex = 0
            return items[0]
        }
        if index > 0 {
            currentIndex = index - 1
        } else if repeatMode == .all {
            currentIndex = items.count - 1
        }
        return current
    }

    /// The actions that can do something right now (the UI hides the others).
    /// `next` is offered when a user skip would move: nothing current yet, not at the end, or repeat is on.
    /// `previous` is offered when going back would move: past the first item, or at it with repeat `all`.
    public var availableActions: Set<QueueAction> {
        guard !items.isEmpty else { return [] }
        var actions: Set<QueueAction> = [.play, .clear, .remove, .repeatMode]
        guard items.count >= 2 else { return actions }
        actions.insert(.reorder)
        if let index = currentIndex {
            if index + 1 < items.count || repeatMode != .off { actions.insert(.next) }
            if index > 0 || repeatMode == .all { actions.insert(.previous) }
        } else {
            actions.insert(.next)
        }
        return actions
    }

    // MARK: Codable (decoding re-establishes the invariants)

    private enum CodingKeys: String, CodingKey {
        case kind, items, currentIndex, repeatMode
    }

    public init(from decoder: any Decoder) throws {
        let container = try decoder.container(keyedBy: CodingKeys.self)
        let kind = try container.decode(MediaKind.self, forKey: .kind)
        let decodedItems = try container.decodeIfPresent([MediaItem].self, forKey: .items) ?? []
        let decodedRepeat = try container.decodeIfPresent(RepeatMode.self, forKey: .repeatMode) ?? .off
        let decodedIndex = try container.decodeIfPresent(Int.self, forKey: .currentIndex)
        self.init(kind: kind)
        append(decodedItems)
        setRepeatMode(decodedRepeat)
        // Resolve the current item by id from the raw list, so dropping invalid entries cannot shift it.
        if let decodedIndex, decodedItems.indices.contains(decodedIndex), decodedItems[decodedIndex].kind == kind {
            select(id: decodedItems[decodedIndex].id)
        }
    }
}

/// The three independent queues.
public struct QueueSet: Codable, Equatable, Sendable {
    public private(set) var music: MediaQueue
    public private(set) var videos: MediaQueue
    public private(set) var photos: MediaQueue

    public init() {
        music = MediaQueue(kind: .music)
        videos = MediaQueue(kind: .video)
        photos = MediaQueue(kind: .photo)
    }

    /// The queue for `kind`. Assigning a queue of a different kind is ignored.
    public subscript(kind: MediaKind) -> MediaQueue {
        get {
            switch kind {
            case .music: music
            case .video: videos
            case .photo: photos
            }
        }
        set {
            guard newValue.kind == kind else { return }
            switch kind {
            case .music: music = newValue
            case .video: videos = newValue
            case .photo: photos = newValue
            }
        }
    }

    private enum CodingKeys: String, CodingKey {
        case music, videos, photos
    }

    public init(from decoder: any Decoder) throws {
        let container = try decoder.container(keyedBy: CodingKeys.self)
        self.init()
        for (key, kind) in [(CodingKeys.music, MediaKind.music), (.videos, .video), (.photos, .photo)] {
            if let queue = try container.decodeIfPresent(MediaQueue.self, forKey: key) {
                self[kind] = queue
            }
        }
    }
}
