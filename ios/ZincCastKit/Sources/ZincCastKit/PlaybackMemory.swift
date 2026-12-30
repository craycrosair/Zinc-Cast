import Foundation

/// What a video is remembered by: a file by its address, a website's by its link without the parts that only let you
/// in for a while. The keys are the Android app's, so that a backup of either works in the other for web videos.
public enum PlaybackKeys {
    /// The first 32 hex digits of the SHA-256.
    public static func of(_ url: String) -> String { String(SHA256.hex(Array(lasting(url).utf8)).prefix(32)) }

    private static let passes: Set<String> = [
        "token", "access_token", "auth", "auth_key", "auth_token", "authorization", "jwt", "sig", "sign", "signature",
        "expires", "expire", "expiry", "exp", "expiration", "hdnts", "hdnea", "hdntl", "__token__", "policy",
        "key-pair-id", "googleaccessid", "awsaccesskeyid", "validfrom", "validto", "nonce", "session", "sessionid", "session_id",
    ]
    private static let azure: Set<String> = ["st", "se", "sp", "sv", "sr", "spr", "skoid", "sktid", "skt", "ske", "sks", "skv"]

    /// `url` without a pass that expires (a token, a signature, a time) and without "#t=12".
    public static func lasting(_ url: String) -> String {
        let lower = url.lowercased()
        guard lower.hasPrefix("http://") || lower.hasPrefix("https://") else { return url }
        let whole = url.split(separator: "#", maxSplits: 1, omittingEmptySubsequences: false)[0]
        guard let q = whole.firstIndex(of: "?") else { return String(whole) }
        let query = whole[whole.index(after: q)...]
        if query.isEmpty { return String(whole) }
        let parts = query.split(separator: "&", omittingEmptySubsequences: false)
        let names = parts.map { $0.split(separator: "=", maxSplits: 1, omittingEmptySubsequences: false)[0].lowercased() }
        // Short names mean something else on other sites; beside their partner they are a signed link's.
        let isAzure = names.contains("sig") && names.contains("se")
        let isNginx = names.contains("st") && names.contains("e")
        let kept = zip(parts, names).filter { _, n in
            !(passes.contains(n) || n.hasPrefix("x-amz-") || n.hasPrefix("x-goog-") || isAzure && azure.contains(n) || isNginx && (n == "st" || n == "e"))
        }.map { String($0.0) }
        let address = String(whole[..<q])
        return kept.isEmpty ? address : address + "?" + kept.joined(separator: "&")
    }
}

public enum SubtitleChoice: Equatable, Sendable {
    case off
    case embedded(language: String?, label: String?)
    case imported(String)

    public var encoded: String {
        switch self {
        case .off: "off"
        case let .embedded(l, t): "emb:\((l ?? "").replacingOccurrences(of: ":", with: "")):\(t ?? "")"
        case let .imported(id): "imp:\(id)"
        }
    }

    public init?(_ s: String?) {
        guard let s = s?.trimmingCharacters(in: .whitespaces), !s.isEmpty else { return nil }
        if s == "off" { self = .off; return }
        if s.hasPrefix("imp:"), s.count > 4 { self = .imported(String(s.dropFirst(4))); return }
        guard s.hasPrefix("emb:") else { return nil }
        let parts = s.dropFirst(4).split(separator: ":", maxSplits: 1, omittingEmptySubsequences: false).map(String.init)
        self = .embedded(language: parts[0].isEmpty ? nil : parts[0], label: parts.count > 1 && !parts[1].isEmpty ? parts[1] : nil)
    }
}

public struct ItemMemory: Equatable, Sendable {
    public var positionMs: Int64
    public var durationMs: Int64
    public var audioLanguage: String?
    public var subtitle: SubtitleChoice?
    public var subtitleOffsetMs: Int64
    public var updatedAt: Int64
    /// The file's own name for the sound: a film can have two in one language.
    public var audioID: String?
    public var textID: String?
    /// Watched to the end and not started since; the position is 0 then.
    public var finished: Bool

    public init(positionMs: Int64 = 0, durationMs: Int64 = 0, audioLanguage: String? = nil, subtitle: SubtitleChoice? = nil,
                subtitleOffsetMs: Int64 = 0, updatedAt: Int64, audioID: String? = nil, textID: String? = nil, finished: Bool = false) {
        self.positionMs = positionMs; self.durationMs = durationMs; self.audioLanguage = audioLanguage; self.subtitle = subtitle
        self.subtitleOffsetMs = subtitleOffsetMs; self.updatedAt = updatedAt; self.audioID = audioID; self.textID = textID; self.finished = finished
    }
}

public enum ResumePolicy {
    public static func endWindowMs(_ duration: Int64) -> Int64 { max(30_000, duration / 20) }
    public static func shouldResume(_ position: Int64, _ duration: Int64) -> Bool {
        position > 5_000 && (duration <= 0 || position < duration - endWindowMs(duration))
    }
    public static func isFinished(_ position: Int64, _ duration: Int64) -> Bool {
        duration > 0 && position >= duration - endWindowMs(duration)
    }
}

/// Where a video begins, on this phone and on a TV alike.
public enum Beginning: Equatable, Sendable {
    case start
    /// Goes on without a question, and says so.
    case goOn(Int64)
    case ask(positionMs: Int64, durationMs: Int64)

    /// Someone who saw less than this only looked in.
    public static let seenMs: Int64 = 30_000

    /// `byHand`: someone opened this very video. One that comes by itself never waits for an answer.
    public static func of(_ position: Int64, _ duration: Int64, byHand: Bool) -> Beginning {
        if position < seenMs || !ResumePolicy.shouldResume(position, duration) { return .start }
        return byHand ? .ask(positionMs: position, durationMs: duration) : .goOn(position)
    }
}

/// Place, sound and subtitles of the last 1,000 videos, for phone and TV together, in the Android app's own format.
public struct PlaybackMemory: Equatable, Sendable {
    public private(set) var items: [String: ItemMemory] = [:]
    public private(set) var audioLanguages: [String] = []
    public private(set) var textLanguage: String?
    public static let maximum = 1_000

    public init() {}

    public subscript(url: String) -> ItemMemory? { items[PlaybackKeys.of(url)] }

    public mutating func change(_ url: String, now: Int64, _ change: (inout ItemMemory) -> Void) {
        let key = PlaybackKeys.of(url)
        var m = items[key] ?? ItemMemory(updatedAt: now)
        change(&m)
        m.updatedAt = now
        items[key] = m
        trim()
    }

    /// Where a video was left. What was chosen for it stays. One watched to the end begins at the start next time.
    public mutating func place(_ url: String, positionMs: Int64, durationMs: Int64, now: Int64) {
        change(url, now: now) {
            $0.finished = ResumePolicy.isFinished(positionMs, durationMs)
            $0.positionMs = $0.finished ? 0 : positionMs
            $0.durationMs = durationMs
        }
    }

    public mutating func forget(_ url: String) { items[PlaybackKeys.of(url)] = nil }
    /// The languages chosen last are a setting and stay.
    public mutating func clear() { items = [:] }

    public mutating func prefer(audio language: String) {
        guard let l = Self.normal(language) else { return }
        audioLanguages = Array(([l] + audioLanguages.filter { $0 != l }).prefix(2))
    }
    public mutating func prefer(text language: String?) { textLanguage = Self.normal(language) }

    /// Adds what a backup holds; the newer entry of a video stays. Returns how many were taken.
    public mutating func merge(_ other: PlaybackMemory) -> Int {
        var taken = 0
        for (k, var m) in other.items where k.count <= 100 && (items[k]?.updatedAt ?? .min) < m.updatedAt {
            if case .imported = m.subtitle { m.subtitle = nil } // files don't travel along
            items[k] = m
            taken += 1
        }
        trim()
        for l in other.audioLanguages where audioLanguages.count < 2 && !audioLanguages.contains(l) { audioLanguages.append(l) }
        if textLanguage == nil { textLanguage = other.textLanguage }
        return taken
    }

    private mutating func trim() {
        guard items.count > Self.maximum else { return }
        for (k, _) in items.sorted(by: { $0.value.updatedAt < $1.value.updatedAt }).prefix(items.count - Self.maximum) { items[k] = nil }
    }

    public init?(json: Data) {
        guard json.count <= 4 << 20, let root = try? JSONSerialization.jsonObject(with: json) as? [String: Any], root["v"] as? Int == 1 else { return nil }
        for case let l as String in root["audio"] as? [Any] ?? [] { if let n = Self.normal(l), audioLanguages.count < 2, !audioLanguages.contains(n) { audioLanguages.append(n) } }
        textLanguage = Self.normal(root["text"] as? String)
        for (k, v) in root["items"] as? [String: Any] ?? [:] where !k.isEmpty {
            guard let o = v as? [String: Any], let p = (o["p"] as? NSNumber)?.int64Value, let d = (o["d"] as? NSNumber)?.int64Value else { continue }
            func word(_ key: String) -> String? { (o[key] as? String).flatMap { $0.trimmingCharacters(in: .whitespaces).isEmpty ? nil : $0 } }
            items[k] = ItemMemory(positionMs: p, durationMs: d, audioLanguage: word("a"), subtitle: SubtitleChoice(o["s"] as? String),
                                  subtitleOffsetMs: (o["o"] as? NSNumber)?.int64Value ?? 0, updatedAt: (o["t"] as? NSNumber)?.int64Value ?? 0,
                                  audioID: word("ai"), textID: word("si"), finished: o["f"] as? Bool ?? false)
        }
        trim()
    }

    public var json: Data {
        var all: [String: Any] = [:]
        for (k, m) in items {
            var o: [String: Any] = ["p": m.positionMs, "d": m.durationMs, "a": m.audioLanguage ?? NSNull(), "s": m.subtitle?.encoded ?? NSNull(),
                                    "o": m.subtitleOffsetMs, "t": m.updatedAt]
            if let a = m.audioID { o["ai"] = a }
            if let s = m.textID { o["si"] = s }
            if m.finished { o["f"] = true }
            all[k] = o
        }
        let root: [String: Any] = ["v": 1, "audio": audioLanguages, "text": textLanguage ?? NSNull(), "items": all]
        return (try? JSONSerialization.data(withJSONObject: root, options: [.sortedKeys])) ?? Data()
    }

    static func normal(_ language: String?) -> String? {
        guard let t = language?.trimmingCharacters(in: .whitespaces), !t.isEmpty, t.lowercased() != "und" else { return nil }
        let parts = t.replacingOccurrences(of: "_", with: "-").split(separator: "-", omittingEmptySubsequences: false).map(String.init)
        guard !parts[0].isEmpty else { return nil }
        return ([parts[0].lowercased()] + parts.dropFirst().filter { !$0.isEmpty }.map {
            $0.count == 2 ? $0.uppercased() : $0.count == 4 ? $0.prefix(1).uppercased() + $0.dropFirst().lowercased() : $0.lowercased()
        }).joined(separator: "-")
    }
}

/// SHA-256 for names of remembered things. Not for secrets: the app has no other use for it on Linux.
public enum SHA256 {
    private static let k: [UInt32] = {
        // The first 32 bits of the fractional parts of the cube roots of the first 64 primes.
        var primes: [UInt64] = [], n: UInt64 = 2
        while primes.count < 64 { if !primes.contains(where: { n % $0 == 0 }) { primes.append(n) }; n += 1 }
        return primes.map { p in root(p, 3) }
    }()
    private static let start: [UInt32] = [2, 3, 5, 7, 11, 13, 17, 19].map { root($0, 2) }

    /// The first 32 bits after the point of the `degree`-th root of `p`, in whole numbers.
    private static func root(_ p: UInt64, _ degree: Int) -> UInt32 {
        // Largest r with r^degree <= p * 2^(32*degree).
        func small(_ r: UInt64) -> Bool {
            let sq = r.multipliedFullWidth(by: r) // r^2 as (high, low)
            if degree == 2 { return sq.high < p || (sq.high == p && sq.low == 0) }
            let lowPart = sq.low.multipliedFullWidth(by: r)
            let highPart = sq.high.multipliedFullWidth(by: r)
            let mid = highPart.low.addingReportingOverflow(lowPart.high)
            let top = highPart.high + (mid.overflow ? 1 : 0)
            // p * 2^96 = p<<32 in the middle word
            return top == 0 && (mid.partialValue < p << 32 || (mid.partialValue == p << 32 && lowPart.low == 0))
        }
        var r: UInt64 = 0
        for bit in stride(from: 36, through: 0, by: -1) where small(r | 1 << UInt64(bit)) { r |= 1 << UInt64(bit) }
        return UInt32(truncatingIfNeeded: r)
    }

    public static func digest(_ message: [UInt8]) -> [UInt8] {
        var m = message
        m.append(0x80)
        while m.count % 64 != 56 { m.append(0) }
        let bits = UInt64(message.count) * 8
        for i in stride(from: 56, through: 0, by: -8) { m.append(UInt8(truncatingIfNeeded: bits >> UInt64(i))) }
        var h = start
        func rotate(_ x: UInt32, _ n: UInt32) -> UInt32 { x >> n | x << (32 - n) }
        var w = [UInt32](repeating: 0, count: 64)
        for block in stride(from: 0, to: m.count, by: 64) {
            for i in 0..<16 { w[i] = (0..<4).reduce(0) { $0 << 8 | UInt32(m[block + i * 4 + $1]) } }
            for i in 16..<64 {
                let a = w[i - 15], b = w[i - 2]
                w[i] = w[i - 16] &+ (rotate(a, 7) ^ rotate(a, 18) ^ a >> 3) &+ w[i - 7] &+ (rotate(b, 17) ^ rotate(b, 19) ^ b >> 10)
            }
            var v = h
            for i in 0..<64 {
                let s1 = rotate(v[4], 6) ^ rotate(v[4], 11) ^ rotate(v[4], 25)
                let t1 = v[7] &+ s1 &+ (v[4] & v[5] ^ ~v[4] & v[6]) &+ k[i] &+ w[i]
                let s0 = rotate(v[0], 2) ^ rotate(v[0], 13) ^ rotate(v[0], 22)
                let t2 = s0 &+ (v[0] & v[1] ^ v[0] & v[2] ^ v[1] & v[2])
                v = [t1 &+ t2, v[0], v[1], v[2], v[3] &+ t1, v[4], v[5], v[6]]
            }
            for i in 0..<8 { h[i] = h[i] &+ v[i] }
        }
        return h.flatMap { x in (0..<4).map { UInt8(truncatingIfNeeded: x >> UInt32(24 - $0 * 8)) } }
    }

    public static func hex(_ message: [UInt8]) -> String { digest(message).map { ($0 < 16 ? "0" : "") + String($0, radix: 16) }.joined() }
}
