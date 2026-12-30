/// Cuts an endless transport stream (a channel that is one long .ts) into pieces that Apple's player takes as HLS.
public struct StreamCutter: Sendable {
    public struct Piece: Sendable { public var number: Int; public var seconds: Double; public var data: [UInt8] }
    /// The newest pieces, in order.
    public private(set) var pieces: [Piece] = []
    private let keep: Int, least: Double
    private var rest: [UInt8] = [], now: [UInt8] = []
    private var tables: [Int: [UInt8]] = [:] // the programme's tables by their number, put before each piece
    private var pmt = -1, picture = -1, number = 0
    private var began: Double?, last: Double?
    private static let size = 188

    public init(keep: Int = 8, least: Double = 2.5) { self.keep = keep; self.least = least }

    /// Whether these are the first bytes of a transport stream.
    public static func fits(_ b: [UInt8]) -> Bool { b.count >= 2 * size + 1 && b[0] == 0x47 && b[size] == 0x47 && b[2 * size] == 0x47 }

    public mutating func add(_ bytes: [UInt8]) {
        rest += bytes
        var p = 0
        while p + Self.size <= rest.count {
            if rest[p] != 0x47 { p += 1; continue } // lost its step
            packet(p)
            p += Self.size
        }
        rest.removeFirst(p)
    }

    private mutating func packet(_ p: Int) {
        let pid = Int(rest[p + 1] & 0x1F) << 8 | Int(rest[p + 2]), begins = rest[p + 1] & 0x40 != 0, adapts = rest[p + 3] & 0x20 != 0
        var at = p + 4
        if adapts { at += 1 + Int(rest[at]) }
        let end = p + Self.size
        if pid == 0, begins, at < end { // which programmes there are
            let t = at + 1 + Int(rest[at])
            if t + 12 <= end { pmt = Int(rest[t + 10] & 0x1F) << 8 | Int(rest[t + 11]) }
            tables[0] = Array(rest[p..<end])
        } else if pid == pmt {
            if begins, at < end {
                let t = at + 1 + Int(rest[at])
                if t + 12 <= end {
                    var q = t + 12 + (Int(rest[t + 10] & 0x0F) << 8 | Int(rest[t + 11]))
                    while q + 5 <= end {
                        if [0x01, 0x02, 0x1B, 0x24].contains(rest[q]) { picture = Int(rest[q + 1] & 0x1F) << 8 | Int(rest[q + 2]); break }
                        q += 5 + (Int(rest[q + 3] & 0x0F) << 8 | Int(rest[q + 4]))
                    }
                }
                tables[1] = Array(rest[p..<end])
            }
        } else if pid == picture || picture < 0 && pid != 0x1FFF, begins, at + 14 <= end, rest[at] == 0, rest[at + 1] == 0, rest[at + 2] == 1, rest[at + 7] & 0x80 != 0 {
            let b = rest[(at + 9)..<(at + 14)].map(Int.init)
            let time = Double((b[0] >> 1 & 7) << 30 | b[1] << 22 | (b[2] >> 1) << 15 | b[3] << 7 | b[4] >> 1) / 90_000
            let whole = adapts && rest[p + 4] > 0 && rest[p + 5] & 0x40 != 0
            if let a = began {
                let long = time - a
                // Pictures come out of order: a small step back is one of those, a big one a new clock.
                if long < -10 || long > 60 { cut(last.map { max(0.1, $0 - a) } ?? least); began = time }
                else if whole && long >= least || long >= 12 { cut(long); began = time }
            } else { began = time }
            last = time
        }
        now += rest[p..<end]
        if now.count > 40 << 20 { cut(least); began = nil }
    }

    private mutating func cut(_ seconds: Double) {
        guard !now.isEmpty else { return }
        pieces.append(Piece(number: number, seconds: seconds, data: (tables[0] ?? []) + (tables[1] ?? []) + now))
        number += 1
        now = []
        if pieces.count > keep { pieces.removeFirst(pieces.count - keep) }
    }

    public var playlist: String {
        let long = Int(pieces.map(\.seconds).max()?.rounded(.up) ?? 4)
        return "#EXTM3U\n#EXT-X-VERSION:3\n#EXT-X-TARGETDURATION:\(long)\n#EXT-X-MEDIA-SEQUENCE:\(pieces.first?.number ?? 0)\n"
            + pieces.map { "#EXTINF:\(Double(Int($0.seconds * 1000)) / 1000),\n\($0.number).ts\n" }.joined()
    }
}
