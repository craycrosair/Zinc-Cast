import Foundation

/// The parts of Matroska that films use.
enum MatroskaReader {
    struct Element { var id: Int64; var from: Int64; var size: Int64? // nil: goes on until the next one of its level
        var to: Int64? { size.map { from + $0 } } }

    static func element(_ r: BoxReader, _ pos: Int64) throws -> Element? {
        guard pos >= 0, pos < r.length else { return nil }
        let b = try r.bytes(pos, Int(min(12, r.length - pos)))
        guard let (id, n) = vint(b, 0, keepMark: true), n <= 4, let (size, m) = vint(b, n, keepMark: false) else { return nil }
        return Element(id: id, from: pos + Int64(n + m), size: size < 0 ? nil : size)
    }

    /// Value and its length in bytes; -1 for "unknown size".
    static func vint(_ b: [UInt8], _ at: Int, keepMark: Bool) -> (Int64, Int)? {
        guard at < b.count, b[at] != 0 else { return nil }
        let n = b[at].leadingZeroBitCount + 1
        guard at + n <= b.count else { return nil }
        var v = Int64(keepMark ? b[at] : b[at] & UInt8(0xFF >> n)), ones = !keepMark && b[at] & UInt8(0xFF >> n) == UInt8(0xFF >> n)
        for i in 1..<max(n, 1) where n > 1 { v = v << 8 | Int64(b[at + i]); if b[at + i] != 0xFF { ones = false } }
        return (ones ? -1 : v, n)
    }

    /// The elements in b[from..<to].
    static func children(_ b: [UInt8], _ from: Int, _ to: Int, _ each: (Int64, Range<Int>) -> Void) {
        var p = from
        while p < to {
            guard let (id, n) = vint(b, p, keepMark: true), let (size, m) = vint(b, p + n, keepMark: false) else { return }
            let s = p + n + m, e = size < 0 ? to : s + Int(min(size, Int64(to)))
            guard e <= to else { return }
            each(id, s..<e)
            p = e
        }
    }

    static func uint(_ b: [UInt8], _ r: Range<Int>) -> Int64 { r.count <= 8 ? number(b, r.lowerBound, r.count) : 0 }
    static func float(_ b: [UInt8], _ r: Range<Int>) -> Double {
        let v = uint(b, r)
        return r.count == 4 ? Double(Float(bitPattern: UInt32(truncatingIfNeeded: v))) : r.count == 8 ? Double(bitPattern: UInt64(bitPattern: v)) : 0
    }

    private static func content(_ r: BoxReader, _ e: Element, _ most: Int64) throws -> [UInt8] {
        guard let n = e.size, n <= most else { throw Film.Broken() }
        return try r.bytes(e.from, Int(n))
    }

    static func film(_ r: BoxReader) throws -> Film? {
        var pos: Int64 = 0, segment: Element?
        while segment == nil {
            guard let e = try element(r, pos) else { return nil }
            if e.id == 0x18538067 { segment = e } else { guard let to = e.to else { return nil }; pos = to }
        }
        let start = segment!.from, end = min(r.length, segment!.to ?? .max)
        var m = Film.Matroska(segment: start, end: end, firstCluster: -1, cues: -1, scaleNs: 1_000_000, durationMs: 0)
        var tracksAt: Int64 = -1, duration = 0.0
        pos = start
        while pos < end, let e = try element(r, pos) {
            switch e.id {
            case 0x1F43B675: m.firstCluster = pos
            case 0x1654AE6B: tracksAt = pos
            case 0x1C53BB6B: m.cues = pos
            case 0x114D9B74:
                let b = try content(r, e, Film.mostHeader)
                children(b, 0, b.count) { id, s in
                    guard id == 0x4DBB else { return }
                    var target: Int64 = 0, at: Int64 = -1
                    children(b, s.lowerBound, s.upperBound) { i, v in if i == 0x53AB { target = uint(b, v) }; if i == 0x53AC { at = uint(b, v) } }
                    if target == 0x1C53BB6B, m.cues < 0, at >= 0 { m.cues = start + at }
                    if target == 0x1654AE6B, tracksAt < 0, at >= 0 { tracksAt = start + at }
                }
            case 0x1549A966:
                let b = try content(r, e, Film.mostHeader)
                children(b, 0, b.count) { id, v in
                    if id == 0x2AD7B1, uint(b, v) > 0 { m.scaleNs = uint(b, v) }
                    if id == 0x4489 { duration = float(b, v) }
                }
            default: break
            }
            if m.firstCluster >= 0 { break }
            guard let to = e.to else { break }
            pos = to
        }
        m.durationMs = duration.isFinite && duration > 0 && duration < 1e13 ? Int64(duration * Double(m.scaleNs) / 1e6) : 0
        guard let e = try element(r, tracksAt), e.id == 0x1654AE6B else { return nil }
        let b = try content(r, e, Film.mostHeader)
        var tracks: [Film.Track] = []
        children(b, 0, b.count) { id, s in
            if id == 0xAE, tracks.count < Film.mostTracks, let t = track(b, s, base: e.from) { tracks.append(t) }
        }
        return Film(tracks: tracks, matroska: m)
    }

    private static func track(_ b: [UInt8], _ range: Range<Int>, base: Int64) -> Film.Track? {
        var type: Int64 = 0, typeAt = -1, defaultAt = -1, codecAt = -1, codec = "", tag: String?, language: String?
        var t = Film.Track(number: 0, kind: .picture)
        children(b, range.lowerBound, range.upperBound) { id, v in
            switch id {
            case 0xD7: t.number = uint(b, v)
            case 0x83: type = uint(b, v); typeAt = v.upperBound - 1
            case 0x88: if !v.isEmpty { defaultAt = v.upperBound - 1; t.isDefault = uint(b, v) != 0 }
            case 0x86: codec = text(Array(b[v])) ?? ""; if !v.isEmpty { codecAt = v.lowerBound }
            case 0x22B59C: language = text(Array(b[v]))
            case 0x22B59D: tag = text(Array(b[v]))
            case 0x536E: t.name = text(Array(b[v]))
            case 0x63A2: t.setup = Array(b[v])
            case 0x23E383: t.defaultDurationNs = uint(b, v)
            case 0xE1: children(b, v.lowerBound, v.upperBound) { i, x in if i == 0x9F { t.channels = Int(uint(b, x)) }; if i == 0xB5 { t.rate = float(b, x) } }
            case 0xE0: children(b, v.lowerBound, v.upperBound) { i, x in if i == 0xB0 { t.width = Int(uint(b, x)) }; if i == 0xBA { t.height = Int(uint(b, x)) }
                if i == 0x55B0 {
                    var c = [2, 2, 2, 1]
                    children(b, x.lowerBound, x.upperBound) { k, y in if let n = [0x55BB: 0, 0x55BA: 1, 0x55B1: 2, 0x55B9: 3][k] { c[n] = Int(uint(b, y)) } }
                    t.colour = c
                } }
            case 0x6D80: t.packing = packing(b, v)
            default: break
            }
        }
        switch type { case 1: t.kind = .picture; case 2: t.kind = .sound; t.channels = max(t.channels, 1); if t.rate <= 0 { t.rate = 8_000 }; case 0x11: t.kind = .subtitle; default: return nil }
        guard t.number > 0 else { return nil }
        t.codec = self.codec(codec)
        // Without a language a Matroska track counts as English, by the format's own rule.
        t.language = tag ?? language ?? "eng"
        // The type for menus, which nobody plays, and a format that nobody knows: some players go by the one, some by the other.
        if typeAt >= 0 { t.hide.append(.init(at: base + Int64(typeAt), bytes: [0x20])) }
        if codecAt >= 0 { t.hide.append(.init(at: base + Int64(codecAt), bytes: [0x58])) }
        if defaultAt >= 0 { t.prefer = [.init(at: base + Int64(defaultAt), bytes: [1])] }
        return t
    }

    private static func packing(_ b: [UInt8], _ r: Range<Int>) -> Film.Packing {
        var found = Film.Packing.none
        children(b, r.lowerBound, r.upperBound) { id, v in
            guard id == 0x6240 else { return }
            var algorithm: Int64 = 0, settings: [UInt8] = [], compressed = false, type: Int64 = 0
            children(b, v.lowerBound, v.upperBound) { i, c in
                if i == 0x5033 { type = uint(b, c) }
                if i == 0x5034 { compressed = true; children(b, c.lowerBound, c.upperBound) { k, x in if k == 0x4254 { algorithm = uint(b, x) }; if k == 0x4255 { settings = Array(b[x]) } } }
            }
            if type != 0 || !compressed || found != .none { found = .unknown } else { found = algorithm == 0 ? .zlib : algorithm == 3 ? .prefix(settings) : .unknown }
        }
        return found
    }

    private static func codec(_ c: String) -> Film.Codec? {
        switch c {
        case "V_MPEG4/ISO/AVC": .h264
        case "V_MPEGH/ISO/HEVC": .hevc
        case "V_AV1": .av1
        case "V_VP9": .vp9
        case "V_MPEG2": .mpeg2
        case "V_MPEG4/ISO/ASP", "V_MPEG4/ISO/SP": .mpeg4
        case "A_AC3": .ac3
        case "A_EAC3": .eac3
        case "A_DTS": .dts
        case "A_DTS/EXPRESS", "A_DTS/LOSSLESS": .dtsHD
        case "A_TRUEHD": .trueHD
        case "A_OPUS": .opus
        case "A_VORBIS": .vorbis
        case "A_FLAC": .flac
        case "A_MPEG/L3": .mp3
        case "A_MPEG/L2": .mp2
        case "A_ALAC": .alac
        case "S_TEXT/UTF8", "S_TEXT/ASCII": .srt
        case "S_TEXT/ASS", "S_TEXT/SSA", "S_ASS", "S_SSA": .ass
        case "S_TEXT/WEBVTT": .vtt
        case "S_HDMV/PGS": .pgs
        case "S_VOBSUB": .vobsub
        case "S_DVBSUB": .dvb
        default: c.hasPrefix("A_AAC") ? .aac : c.hasPrefix("A_AC3/") ? .ac3 : c.hasPrefix("A_PCM") ? .pcm : nil
        }
    }

    // MARK: Blocks

    /// One picture or packet of sound.
    struct Block {
        var track: Int64
        /// In the file's own units.
        var ticks: Int64
        var isKey: Bool
        var durationTicks: Int64?
        /// Where its frames are in the file.
        var frames: [Range<Int64>]
    }

    /// Goes through the blocks from `pos` (a cluster) until `each` says false. `wanted`: other tracks are passed over unread.
    static func walk(_ r: BoxReader, _ m: Film.Matroska, from: Int64, wanted: Set<Int64>, _ each: (Block, _ cluster: Int64) throws -> Bool) throws {
        var pos = from, cluster = from, ticks: Int64 = 0
        while pos < m.end, let e = try element(r, pos) {
            // What a cluster holds is read as if it stood by itself; that also fits clusters without a length.
            if e.id == 0x1F43B675 { cluster = pos; pos = e.from; continue }
            guard let to = e.to else { return }
            switch e.id {
            case 0xE7: let b = try r.bytes(e.from, Int(min(e.size!, 8))); ticks = number(b, 0, b.count)
            case 0xA3: if let b = try block(r, e.from, to, ticks, wanted, simple: true), try !each(b, cluster) { return }
            case 0xA0:
                var p = e.from, found: Block?, duration: Int64?, refers = false
                while p < to, let c = try element(r, p), let ct = c.to {
                    if c.id == 0xA1 { found = try block(r, c.from, ct, ticks, wanted, simple: false); if found == nil { break } }
                    if c.id == 0x9B, c.size! <= 8 { let b = try r.bytes(c.from, Int(c.size!)); duration = number(b, 0, b.count) }
                    if c.id == 0xFB { refers = true }
                    p = ct
                }
                if var f = found { f.durationTicks = duration; f.isKey = !refers; if try !each(f, cluster) { return } }
            default: break
            }
            pos = to
        }
    }

    private static func block(_ r: BoxReader, _ from: Int64, _ to: Int64, _ clusterTicks: Int64, _ wanted: Set<Int64>, simple: Bool) throws -> Block? {
        let h = try r.bytes(from, Int(min(to - from, 12)))
        guard let (track, n) = vint(h, 0, keepMark: false), wanted.contains(track), h.count >= n + 3 else { return nil }
        let relative = Int64(Int16(bitPattern: UInt16(h[n]) << 8 | UInt16(h[n + 1]))), flags = h[n + 2]
        var b = Block(track: track, ticks: clusterTicks + relative, isKey: simple && flags & 0x80 != 0, durationTicks: nil, frames: [])
        var p = from + Int64(n + 3)
        let lacing = flags >> 1 & 3
        if lacing == 0 { b.frames = [p..<to]; return b }
        let count = Int(try r.bytes(p, 1)[0]) + 1
        p += 1
        var sizes: [Int64] = []
        if lacing == 2 { // all of one size
            let each = (to - p) / Int64(count)
            sizes = Array(repeating: each, count: count - 1)
        } else if lacing == 1 { // Xiph
            for _ in 0..<(count - 1) { var s: Int64 = 0; while true { let x = try r.bytes(p, 1)[0]; p += 1; s += Int64(x); if x != 255 { break } }; sizes.append(s) }
        } else { // EBML: the first size, then differences
            for i in 0..<(count - 1) {
                let x = try r.bytes(p, Int(min(8, to - p)))
                guard let (v, k) = vint(x, 0, keepMark: false) else { throw Film.Broken() }
                p += Int64(k)
                sizes.append(i == 0 ? v : sizes[i - 1] + v - ((1 << (7 * k - 1)) - 1))
            }
        }
        for s in sizes { guard s >= 0, p + s <= to else { throw Film.Broken() }; b.frames.append(p..<(p + s)); p += s }
        b.frames.append(p..<to)
        return b
    }

    static func data(_ r: BoxReader, _ frame: Range<Int64>, _ packing: Film.Packing) throws -> [UInt8]? {
        guard frame.count <= 32 << 20 else { return nil }
        let b = try r.bytes(frame.lowerBound, frame.count)
        switch packing {
        case .none: return b
        case let .prefix(p): return p + b
        case .zlib: return Inflate.zlib(b, most: 1 << 20)
        case .unknown: return nil
        }
    }

    static func ms(_ ticks: Int64, _ m: Film.Matroska) -> Int64 { Int64(Double(ticks) * Double(m.scaleNs) / 1e6) }

    /// The film's index: for a track, the times and clusters of its entries.
    static func cues(_ r: BoxReader, _ m: Film.Matroska, track: Int64) throws -> [(ticks: Int64, cluster: Int64, within: Int64)] {
        guard let e = try element(r, m.cues), e.id == 0x1C53BB6B else { return [] }
        let b = try content(r, e, 32 << 20)
        var out: [(Int64, Int64, Int64)] = []
        children(b, 0, b.count) { id, p in
            guard id == 0xBB else { return }
            var time: Int64 = 0
            children(b, p.lowerBound, p.upperBound) { i, v in
                if i == 0xB3 { time = uint(b, v) }
                guard i == 0xB7 else { return }
                var n: Int64 = 0, cluster: Int64 = -1, within: Int64 = -1
                children(b, v.lowerBound, v.upperBound) { k, x in if k == 0xF7 { n = uint(b, x) }; if k == 0xF1 { cluster = uint(b, x) }; if k == 0xF0 { within = uint(b, x) } }
                if n == track, cluster >= 0 { out.append((time, m.segment + cluster, within)) }
            }
        }
        return out
    }

    // MARK: Subtitles

    /// The lines that the film's index names; nil if it doesn't name them exactly.
    static func indexed(_ r: BoxReader, _ m: Film.Matroska, _ track: Film.Track) throws -> [Film.Line]? {
        let places = try cues(r, m, track: track.number)
        guard !places.isEmpty, places.count <= 60_000, places.allSatisfy({ $0.within >= 0 }) else { throw Film.Broken() }
        var out: [Film.Line] = [], at: Int64 = -1, inside: Int64 = 0, ticks: Int64 = 0
        for p in places {
            if p.cluster != at {
                guard let c = try element(r, p.cluster), c.id == 0x1F43B675, let t = try element(r, c.from), t.id == 0xE7, let n = t.size, n <= 8 else { throw Film.Broken() }
                ticks = number(try r.bytes(t.from, Int(n)), 0, Int(n))
                at = p.cluster; inside = c.from
            }
            guard let e = try element(r, inside + p.within), let l = try line(r, m, e, ticks, track) else { throw Film.Broken() }
            out.append(l)
        }
        return out
    }

    private static func line(_ r: BoxReader, _ m: Film.Matroska, _ e: Element, _ ticks: Int64, _ track: Film.Track) throws -> Film.Line? {
        guard let to = e.to else { return nil }
        var found: Block?, duration: Int64?
        if e.id == 0xA3 { found = try block(r, e.from, to, ticks, [track.number], simple: true) }
        if e.id == 0xA0 {
            var p = e.from
            while p < to, let c = try element(r, p), let ct = c.to {
                if c.id == 0xA1 { found = try block(r, c.from, ct, ticks, [track.number], simple: false) }
                if c.id == 0x9B, c.size! <= 8 { duration = number(try r.bytes(c.from, Int(c.size!)), 0, Int(c.size!)) }
                p = ct
            }
        }
        guard let b = found, b.frames.count == 1, b.frames[0].count <= 65_536, let d = try data(r, b.frames[0], track.packing) else { return nil }
        return Film.Line(startMs: ms(b.ticks, m), endMs: duration.map { ms(b.ticks + $0, m) }, data: d)
    }

    static func scanned(_ r: BoxReader, _ m: Film.Matroska, _ track: Film.Track, _ goOn: () -> Bool) throws -> [Film.Line]? {
        guard m.firstCluster >= 0 else { return nil }
        var out: [Film.Line] = [], given = false
        try walk(r, m, from: m.firstCluster, wanted: [track.number]) { b, _ in
            if !goOn() { given = true; return false }
            if b.frames.count == 1, b.frames[0].count <= 65_536, let d = try data(r, b.frames[0], track.packing) {
                out.append(.init(startMs: ms(b.ticks, m), endMs: b.durationTicks.map { ms(b.ticks + $0, m) }, data: d))
            }
            return out.count < 60_000
        }
        return given ? nil : out
    }
}
