/// What plays one after the other: songs, videos or photos.
public struct PlayQueue<Item: Hashable & Sendable>: Sendable {
    public enum Again: String, Codable, Sendable, CaseIterable { case off, all, one }
    public private(set) var items: [Item] = []
    public private(set) var index: Int?
    public var again = Again.off
    /// The order before it was mixed.
    private var before: [Item]?
    public init() {}

    public var current: Item? { index.map { items[$0] } }
    public var isMixed: Bool { before != nil }

    public mutating func play(_ list: [Item], at start: Int, mixed: Bool = false) {
        guard list.indices.contains(start) else { clear(); return }
        items = list; index = start; before = nil
        if mixed { mix(true) }
    }
    public mutating func mix(_ on: Bool) {
        guard on != isMixed, let now = current else { return }
        if on {
            before = items
            var rest = items; rest.remove(at: index!)
            items = [now] + rest.shuffled(); index = 0
        } else { items = before!; before = nil; index = items.firstIndex(of: now) ?? 0 }
    }
    public mutating func add(_ list: [Item], next: Bool = false) {
        before = nil
        if next, let i = index { items.insert(contentsOf: list, at: i + 1) } else { items += list }
        if index == nil, !items.isEmpty { index = 0 }
    }
    public mutating func remove(at i: Int) {
        guard items.indices.contains(i), let now = index else { return }
        items.remove(at: i); before = nil
        index = items.isEmpty ? nil : i < now ? now - 1 : min(now, items.count - 1)
    }
    public mutating func move(from: Int, to: Int) {
        guard items.indices.contains(from), to >= 0, to < items.count, let now = index else { return }
        let x = items.remove(at: from); items.insert(x, at: to); before = nil
        index = now == from ? to : now - (from < now ? 1 : 0) + (to <= now - (from < now ? 1 : 0) ? 1 : 0)
    }
    public mutating func select(_ i: Int) { if items.indices.contains(i) { index = i } }
    public mutating func clear() { items = []; index = nil; before = nil }

    /// What comes after this; nil at the end. `byHand`: somebody pressed Next, so repeating one doesn't hold.
    public func following(byHand: Bool = false) -> Int? {
        guard let i = index else { return nil }
        if again == .one, !byHand { return i }
        return i + 1 < items.count ? i + 1 : again == .all || byHand && again == .one ? 0 : nil
    }
    public func preceding() -> Int? { index.flatMap { $0 > 0 ? $0 - 1 : again == .all ? items.count - 1 : nil } }
}
