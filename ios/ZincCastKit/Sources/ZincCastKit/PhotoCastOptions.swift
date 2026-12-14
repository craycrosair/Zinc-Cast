import Foundation

/// Settings shown in the compact Cast step before a photo slideshow starts on the TV. Only settings the app
/// itself controls are modelled: transitions and fit/fill are decided by the receiver and are not offered.
public struct PhotoCastOptions: Codable, Equatable, Sendable {
    /// Seconds each photo stays on the TV.
    public static let intervalChoices: [Int] = [3, 5, 10, 15, 30]
    public static let defaultInterval = 5

    public private(set) var intervalSeconds: Int
    public var repeats: Bool
    public var shuffle: Bool

    public init(intervalSeconds: Int = PhotoCastOptions.defaultInterval, repeats: Bool = false, shuffle: Bool = false) {
        self.intervalSeconds = Self.snap(intervalSeconds)
        self.repeats = repeats
        self.shuffle = shuffle
    }

    /// Sets the interval to the nearest offered choice.
    public mutating func setInterval(seconds: Int) {
        intervalSeconds = Self.snap(seconds)
    }

    private static func snap(_ seconds: Int) -> Int {
        intervalChoices.min { abs($0 - seconds) < abs($1 - seconds) } ?? defaultInterval
    }

    private enum CodingKeys: String, CodingKey {
        case intervalSeconds, repeats, shuffle
    }

    public init(from decoder: any Decoder) throws {
        let container = try decoder.container(keyedBy: CodingKeys.self)
        self.init(
            intervalSeconds: try container.decodeIfPresent(Int.self, forKey: .intervalSeconds) ?? Self.defaultInterval,
            repeats: try container.decodeIfPresent(Bool.self, forKey: .repeats) ?? false,
            shuffle: try container.decodeIfPresent(Bool.self, forKey: .shuffle) ?? false)
    }
}

/// The order in which a slideshow shows `count` photos, and how it continues. App-side: the TV only ever
/// receives one photo at a time.
public struct SlideshowPlan: Equatable, Sendable {
    public let order: [Int]
    public let repeats: Bool
    public private(set) var position: Int = 0

    /// `order` is the identity for no shuffle; otherwise a shuffle drawn from `generator` (injectable for tests).
    public init<G: RandomNumberGenerator>(count: Int, options: PhotoCastOptions, using generator: inout G) {
        let base = Array(0..<max(count, 0))
        order = options.shuffle ? base.shuffled(using: &generator) : base
        repeats = options.repeats
    }

    public init(count: Int, options: PhotoCastOptions) {
        var generator = SystemRandomNumberGenerator()
        self.init(count: count, options: options, using: &generator)
    }

    /// Index (into the photo list) to show now, or nil for an empty slideshow.
    public var currentPhotoIndex: Int? {
        order.indices.contains(position) ? order[position] : nil
    }

    /// Moves on. Returns the next photo index, or nil when the slideshow is over (no repeat).
    public mutating func advance() -> Int? {
        guard !order.isEmpty else { return nil }
        if position + 1 < order.count {
            position += 1
        } else if repeats {
            position = 0
        } else {
            return nil
        }
        return order[position]
    }
}
