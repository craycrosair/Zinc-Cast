import Foundation

/// Play and pause as the person pressed them, against what the TV says. A press shows at once and holds until the TV
/// has followed or has had its time; a pause nobody pressed here came from the TV itself. Times in ms.
public struct TVPress: Sendable {
    public static let followMs: Int64 = 3_000, quietMs: Int64 = 6_000
    private var asked: Bool?
    private var askedAt: Int64 = 0
    /// Skips, a new video or another sound can stop the picture for a moment: that's no press.
    private var quietUntil: Int64 = 0
    private var media: String?
    private var plays: Bool?
    public private(set) var pausedByTV = false
    public init() {}

    public mutating func ask(play: Bool, now: Int64) {
        asked = play; askedAt = now
        if play { pausedByTV = false; busy(now: now) }
    }
    /// The TV said no: what it does counts again.
    public mutating func refused() { asked = nil }
    public mutating func busy(now: Int64) { quietUntil = now + Self.quietMs }
    /// What to show while the TV hasn't followed yet.
    public func waitingFor(now: Int64) -> Bool? { asked.flatMap { $0 != plays && now - askedAt < Self.followMs ? $0 : nil } }

    /// Call it only while the TV plays or is paused.
    public mutating func report(playing: Bool, media: String?, now: Int64) {
        if media != self.media { self.media = media; plays = playing; asked = nil; pausedByTV = false; return }
        if playing == plays { return }
        plays = playing
        pausedByTV = !playing && asked != false && now >= quietUntil
        asked = nil
    }
}

/// Where the TV is right now. Between two answers the position runs on by the phone's clock while it plays. A skip
/// shows its target at once: answers that still tell the place before it are passed over until the TV has followed.
public struct TVClock: Sendable {
    public static let maximumRunMs: Int64 = 4_500, followMs: Int64 = 5_000, roundingMs: Int64 = 1_500
    private struct Answer: Equatable { var position: Int64; var playing: Bool; var media: String? }
    private var base: Int64 = 0, at: Int64 = 0, playing = false
    private var duration: Int64?
    private var media: String?
    private var answer: Answer?
    private var skippedAt: Int64?
    private var skippedFrom: Int64 = 0
    public init() {}

    public mutating func report(position: Int64, duration: Int64?, playing: Bool, media: String?, now: Int64) {
        self.duration = duration.flatMap { $0 > 0 ? $0 : nil }
        let new = Answer(position: position, playing: playing, media: media)
        if new == answer { return }
        answer = new
        if media != self.media { self.media = media; skippedAt = nil }
        let shown = self.position(now: now)
        if let s = skippedAt {
            if now - s < Self.followMs, abs(position - skippedFrom) < abs(position - shown) { set(shown, playing, now); return }
            skippedAt = nil
        }
        // An answer is rounded to a second and took its time: don't step back for that.
        set(playing && shown > position && shown - position <= Self.roundingMs ? shown : position, playing, now)
    }

    public mutating func skip(to position: Int64, now: Int64) {
        if skippedAt == nil { skippedFrom = self.position(now: now) }
        set(position, playing, now)
        skippedAt = now
    }

    public func position(now: Int64) -> Int64 {
        let p = base + (playing ? min(max(now - at, 0), Self.maximumRunMs) : 0)
        return duration.map { min(p, $0) } ?? p
    }

    private mutating func set(_ p: Int64, _ playing: Bool, _ now: Int64) { base = p; at = now; self.playing = playing }
}

/// The channels that Next and Previous go through on the TV, and the one watched before.
public struct TVChannels: Sendable {
    private struct Place: Sendable {
        var list: [LiveChannel]; var index: Int
        var channel: LiveChannel { list[index] }
    }
    private var chosen: Place?
    private var onTV: Place?
    private var before: Place?
    public init() {}

    public var current: LiveChannel? { chosen?.channel }
    public var list: [LiveChannel] { chosen?.list ?? [] }
    public var canStep: Bool { list.count > 1 }
    public var lastChannel: LiveChannel? { lastPlace?.channel }

    /// A favourite is switched among the favourites wherever it was picked, any other channel in its own list.
    public mutating func picked(_ channel: LiveChannel, from: [LiveChannel], favourites: [LiveChannel]) {
        for list in [favourites, from] {
            var known = Set<String>()
            let open = list.filter { !RestrictedSites.isRestricted($0.streamURL) && known.insert($0.streamURL).inserted }
            if let i = open.firstIndex(where: { $0.streamURL == channel.streamURL }) { chosen = Place(list: open, index: i); return }
        }
        chosen = Place(list: [channel], index: 0)
    }

    public mutating func step(_ by: Int) -> LiveChannel? {
        guard canStep, var p = chosen else { return nil }
        p.index = ((p.index + by) % p.list.count + p.list.count) % p.list.count
        chosen = p
        return p.channel
    }

    /// Back to the channel watched before this one; again, and it is this one once more.
    public mutating func last() -> LiveChannel? {
        guard let p = lastPlace else { return nil }
        chosen = p
        return p.channel
    }

    private var lastPlace: Place? { onTV.flatMap { $0.channel.streamURL != chosen?.channel.streamURL ? $0 : nil } ?? before }

    /// `url` is cast. Anything but the chosen channel ends the channels.
    public mutating func casting(_ url: String) {
        guard let now = chosen, now.channel.streamURL == url else { clear(); return }
        if onTV?.channel.streamURL != url { before = onTV }
        onTV = now
    }

    public mutating func clear() { chosen = nil; onTV = nil; before = nil }
}

/// The channels watched lately, newest first. A link can carry a token, so only its hash is kept.
public struct RecentChannel: Codable, Hashable, Sendable {
    public var playlist: String
    public var key: String
    public var at: Int64
    public init(playlist: String, key: String, at: Int64) { self.playlist = playlist; self.key = key; self.at = at }
}

public enum FavouriteKey {
    /// The Android app's: the first 16 bytes of the SHA-256 of the stream's address, in hex.
    public static func of(_ streamURL: String) -> String { String(SHA256.hex(Array(streamURL.utf8)).prefix(32)) }
    public static func isKey(_ s: String) -> Bool { s.count == 32 && s.allSatisfy { $0.isHexDigit } }
}
