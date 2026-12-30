import Foundation

/// Hands a Matroska film to Apple's player, which can't open the file itself: the same pictures and sounds, untouched,
/// in the form it takes (HLS with fragmented MP4). Each part is made when it is asked for, from that place in the file.
public final class FilmPackager: @unchecked Sendable {
    public struct Sound: Sendable { public var track: Film.Track; var format: SoundFormat }

    public let film: Film
    public let picture: Film.Track
    /// The sounds the player can play as they are.
    public let sounds: [Sound]
    public var durationMs: Int64 { film.matroska!.durationMs }

    private struct Part { var ticks: Int64, cluster: Int64 }
    private let source: any FilmBytes
    private let map: Film.Matroska
    private let parts: [Part]
    private let endTicks: Int64
    /// The files' own units to a second.
    private let timescale: Int64
    private let pictureCodec: String

    /// Nil if it isn't Matroska, or its pictures are of a kind the player doesn't know. `goOn` is asked while a film
    /// without an index is gone through.
    public init?(_ film: Film, _ source: any FilmBytes, goOn: () -> Bool = { true }) {
        guard let map = film.matroska, map.firstCluster >= 0, map.scaleNs > 0, 1_000_000_000 % map.scaleNs == 0,
              let picture = film.picture, picture.packing != .unknown, let codec = Self.codecName(picture) else { return nil }
        self.film = film; self.source = source; self.map = map; self.picture = picture; pictureCodec = codec
        timescale = 1_000_000_000 / map.scaleNs
        let r = BoxReader(source)
        var keys = ((try? MatroskaReader.cues(r, map, track: picture.number)) ?? []).map { Part(ticks: $0.ticks, cluster: $0.cluster) }
        var last: Int64 = 0
        if keys.isEmpty {
            try? MatroskaReader.walk(r, map, from: map.firstCluster, wanted: [picture.number]) { b, cluster in
                if b.isKey { keys.append(Part(ticks: b.ticks, cluster: cluster)) }
                last = max(last, b.ticks)
                return goOn()
            }
            if !goOn() { return nil }
        }
        // An index may begin after the first picture.
        try? MatroskaReader.walk(r, map, from: map.firstCluster, wanted: [picture.number]) { b, cluster in
            if b.isKey, keys.first.map({ b.ticks < $0.ticks }) ?? true { keys.insert(Part(ticks: b.ticks, cluster: cluster), at: 0) }
            return false
        }
        guard !keys.isEmpty else { return nil }
        keys.sort { $0.ticks < $1.ticks }
        // Parts begin at a whole picture and in a cluster of their own.
        var chosen: [Part] = []
        for k in keys where chosen.isEmpty || (k.ticks - chosen.last!.ticks >= 3 * timescale && k.cluster > chosen.last!.cluster) { chosen.append(k) }
        parts = chosen
        endTicks = max(map.durationMs * timescale / 1000, last, chosen.last!.ticks + timescale / 10)
        sounds = film.sounds.compactMap { t in
            guard t.packing != .unknown, let first = Self.firstFrames(r, map, t), let f = SoundFormat(t, first) else { return nil }
            return Sound(track: t, format: f)
        }
    }

    private static func firstFrames(_ r: BoxReader, _ m: Film.Matroska, _ t: Film.Track) -> (ticks: Int64, data: [UInt8])? {
        var found: (Int64, [UInt8])?, blocks = 0
        // Sounds begin near the start; a file that says otherwise isn't read to its end for it.
        try? MatroskaReader.walk(r, m, from: m.firstCluster, wanted: [t.number]) { b, cluster in
            blocks += 1
            if let f = b.frames.first, let d = try MatroskaReader.data(r, f, t.packing), !d.isEmpty { found = (b.ticks, d) }
            return found == nil && blocks < 20 && cluster - m.firstCluster < 200 << 20
        }
        return found
    }

    // MARK: What the player asks for

    public enum Answer: Equatable { case playlist(String), media([UInt8]) }

    /// `film.m3u8`, `v.m3u8`, `v.mp4`, `v12.m4s`, and `a3…` for the sound with the number 3 in the file.
    public func answer(_ name: String, sound: Film.Track?) -> Answer? {
        if name == "film.m3u8" { return .playlist(main(sound)) }
        guard let dot = name.lastIndex(of: "."), let kind = name.first else { return nil }
        let stem = name[..<dot].dropFirst(), end = name[name.index(after: dot)...]
        let numbers = stem.split(separator: "-").compactMap { Int64($0) }
        let s = kind == "a" ? sounds.first { $0.track.number == numbers.first } : nil
        guard kind == "v" || s != nil else { return nil }
        switch end {
        case "m3u8": return .playlist(list(kind == "v" ? "v" : "a\(s!.track.number)"))
        case "mp4": return .media(s.map { Boxes.start(sound: $0.format, $0.track) } ?? Boxes.start(picture: picture, timescale: timescale))
        case "m4s":
            guard let n = numbers.last, kind == "v" || numbers.count == 2, parts.indices.contains(Int(n)) else { return nil }
            return (try? s.map { try soundPart($0, Int(n)) } ?? picturePart(Int(n))).map { .media($0) }
        default: return nil
        }
    }

    private func main(_ wanted: Film.Track?) -> String {
        var out = "#EXTM3U\n#EXT-X-VERSION:7\n#EXT-X-INDEPENDENT-SEGMENTS\n"
        let first = sounds.first { $0.track.number == wanted?.number } ?? sounds.first { $0.track.isDefault } ?? sounds.first
        for s in sounds {
            let mine = s.track.number == first?.track.number ? "YES" : "NO"
            let name = "\(s.track.title) \(s.track.number)".filter { $0 != "\"" && !$0.isNewline }
            out += "#EXT-X-MEDIA:TYPE=AUDIO,GROUP-ID=\"a\",NAME=\"\(name)\",LANGUAGE=\"\(Languages.base(s.track.language).flatMap { $0.allSatisfy { $0.isASCII && $0.isLetter } ? $0 : nil } ?? "und")\",DEFAULT=\(mine),AUTOSELECT=\(mine),CHANNELS=\"\(s.format.channels)\",URI=\"a\(s.track.number).m3u8\"\n"
        }
        var names = [pictureCodec]
        for s in sounds where !names.contains(s.format.name) { names.append(s.format.name) }
        let rate = max(100_000, source.length * 8 / max(1, endTicks / timescale))
        out += "#EXT-X-STREAM-INF:BANDWIDTH=\(rate * 2),AVERAGE-BANDWIDTH=\(rate),CODECS=\"\(names.joined(separator: ","))\""
        if picture.width > 0, picture.height > 0 { out += ",RESOLUTION=\(picture.width)x\(picture.height)" }
        if picture.colour.count == 4 { out += ",VIDEO-RANGE=" + (picture.colour[1] == 16 ? "PQ" : picture.colour[1] == 18 ? "HLG" : "SDR") }
        if !sounds.isEmpty { out += ",AUDIO=\"a\"" }
        return out + "\nv.m3u8\n"
    }

    private func seconds(_ i: Int) -> Double { Double((i + 1 < parts.count ? parts[i + 1].ticks : endTicks) - parts[i].ticks) / Double(timescale) }

    private func list(_ who: String) -> String {
        let longest = parts.indices.map(seconds).max()!
        var out = "#EXTM3U\n#EXT-X-VERSION:7\n#EXT-X-TARGETDURATION:\(Int(longest.rounded(.up)))\n#EXT-X-PLAYLIST-TYPE:VOD\n#EXT-X-INDEPENDENT-SEGMENTS\n#EXT-X-MAP:URI=\"\(who).mp4\"\n"
        for i in parts.indices { out += "#EXTINF:\(String(format: "%.5f", seconds(i))),\n\(who == "v" ? "v" : who + "-")\(i).m4s\n" }
        return out + "#EXT-X-ENDLIST\n"
    }

    /// Where the film's own clock starts, as the player counts: its first part is the player's zero.
    public var startMs: Int64 { parts[0].ticks * 1000 / timescale }

    private func picturePart(_ n: Int) throws -> [UInt8] {
        let r = BoxReader(source), next = n + 1 < parts.count ? parts[n + 1].ticks : nil
        var started = false, shown: [Int64] = [], samples: [Boxes.Sample] = [], data: [UInt8] = []
        try MatroskaReader.walk(r, map, from: parts[n].cluster, wanted: [picture.number]) { b, _ in
            if !started { started = b.isKey && b.ticks >= parts[n].ticks }
            guard started else { return true }
            if let next, b.isKey, b.ticks >= next { return false }
            guard let f = b.frames.first, let d = try MatroskaReader.data(r, f, picture.packing) else { return true }
            shown.append(b.ticks)
            samples.append(.init(size: d.count, isKey: b.isKey))
            data += d
            return data.count < 400 << 20
        }
        guard !samples.isEmpty else { throw Film.Broken() }
        // The file says when each picture is shown, in the order they are unpacked. Unpacking times are those same times in order.
        let order = shown.sorted()
        let usual = picture.defaultDurationNs > 0 ? max(1, picture.defaultDurationNs / map.scaleNs) : order.count > 1 ? max(1, (order.last! - order[0]) / Int64(order.count - 1)) : timescale / 25
        for i in samples.indices {
            samples[i].shift = shown[i] - order[i]
            samples[i].duration = i + 1 < order.count ? order[i + 1] - order[i] : usual
        }
        return Boxes.part(n, at: order[0], samples, data)
    }

    private func soundPart(_ s: Sound, _ n: Int) throws -> [UInt8] {
        let r = BoxReader(source), next = n + 1 < parts.count ? parts[n + 1].cluster : .max, f = s.format
        var at: Int64?, now: Int64 = 0, samples: [Boxes.Sample] = [], data: [UInt8] = []
        try MatroskaReader.walk(r, map, from: n == 0 ? map.firstCluster : parts[n].cluster, wanted: [s.track.number]) { b, cluster in
            guard cluster < next else { return false }
            var time = f.exact(b.ticks, timescale)
            if at == nil { at = max(0, time); now = max(0, time) }
            // The file's times are rounded: only a real gap moves the sound.
            if abs(time - now) <= f.rate / 50 { time = now }
            if time > now, let last = samples.indices.last { samples[last].duration += time - now; now = time }
            for frame in b.frames {
                guard let d = try MatroskaReader.data(r, frame, s.track.packing), !d.isEmpty else { continue }
                let long = f.duration(d)
                samples.append(.init(size: d.count, isKey: true, duration: long))
                now += long
                data += d
            }
            return data.count < 100 << 20
        }
        return Boxes.part(n, at: at ?? f.exact(parts[n].ticks, timescale), samples, data)
    }

    /// One whole picture from the film at or before `ms`, as its decoder takes it, for a preview.
    public func wholePicture(at ms: Int64) -> (data: [UInt8], ms: Int64)? {
        let t = ms * timescale / 1000
        guard let p = parts.last(where: { $0.ticks <= t }) ?? parts.first else { return nil }
        let r = BoxReader(source)
        var out: ([UInt8], Int64)?
        try? MatroskaReader.walk(r, map, from: p.cluster, wanted: [picture.number]) { b, _ in
            guard b.isKey, b.ticks >= p.ticks, let f = b.frames.first, let d = try MatroskaReader.data(r, f, picture.packing) else { return true }
            out = (d, b.ticks * 1000 / timescale)
            return false
        }
        return out
    }

    // MARK: Names of the kinds of pictures

    static func codecName(_ t: Film.Track) -> String? {
        let c = t.setup
        func hex(_ b: UInt8) -> String { String(format: "%02X", b) }
        switch t.codec {
        case .h264: return c.count > 6 && c[0] == 1 ? "avc1." + hex(c[1]) + hex(c[2]) + hex(c[3]) : nil
        case .hevc:
            guard c.count > 22, c[0] == 1 else { return nil }
            let fits = (0..<32).reduce(UInt32(0)) { $0 | (UInt32(number(c, 2, 4)) >> UInt32($1) & 1) << UInt32(31 - $1) }
            var limits = c[6..<12].map { String($0, radix: 16, uppercase: true) }
            while limits.last == "0" { limits.removeLast() }
            return (["hvc1", ["", "A", "B", "C"][Int(c[1] >> 6)] + "\(c[1] & 31)", String(fits, radix: 16, uppercase: true), (c[1] & 32 != 0 ? "H" : "L") + "\(c[12])"] + limits).joined(separator: ".")
        case .av1:
            guard c.count >= 4, c[0] == 0x81 else { return nil }
            let depth = c[2] & 0x40 == 0 ? "08" : c[2] & 0x20 == 0 ? "10" : "12"
            return "av01.\(c[1] >> 5).\(String(format: "%02d", c[1] & 31))\(c[2] & 0x80 == 0 ? "M" : "H").\(depth)"
        default: return nil
        }
    }
}

/// How one kind of sound is described to the player and how long its packets last.
struct SoundFormat: Sendable {
    /// As playlists name it.
    var name: String
    var rate: Int64
    var channels: Int
    /// The box for the sample entry, and what it holds.
    var entry: String, box: [UInt8]
    /// Time of the first packet, in the sound's own units, and the usual length of one.
    private var first: Int64 = 0, firstTicks: Int64 = 0, long: Int64
    private var codec: Film.Codec

    init?(_ t: Film.Track, _ start: (ticks: Int64, data: [UInt8])) {
        guard let c = t.codec else { return nil }
        let d = start.data
        codec = c; channels = t.channels; rate = Int64(t.rate.rounded())
        switch c {
        case .aac:
            var setup = t.setup
            if setup.count < 2 {
                guard let n = Self.aacRates.firstIndex(of: Int(rate)) else { return nil }
                setup = [UInt8(2 << 3 | n >> 1), UInt8((n & 1) << 7 | channels << 3)]
            }
            var b = Bits(setup)
            var kind = b.take(5); if kind == 31 { kind = 32 + b.take(6) }
            let n = b.take(4)
            rate = n == 15 ? Int64(b.take(24)) : n < Self.aacRates.count ? Int64(Self.aacRates[n]) : rate
            let ch = b.take(4)
            if ch > 0 { channels = ch == 7 ? 8 : ch }
            long = 1024; entry = "mp4a"; box = Self.esds(0x40, setup); name = "mp4a.40.\(kind)"
        case .mp3:
            guard let h = Self.mp3(d) else { return nil }
            rate = h.rate; channels = h.channels; long = h.long; entry = "mp4a"; box = Self.esds(0x6B, []); name = "mp4a.40.34"
        case .ac3:
            guard d.count > 6, d[0] == 0x0B, d[1] == 0x77, d[4] >> 6 < 3 else { return nil }
            var b = Bits(Array(d[4...]))
            let fscod = b.take(2), size = b.take(6), bsid = b.take(5), bsmod = b.take(3), acmod = b.take(3)
            guard bsid <= 10 else { return nil }
            if acmod & 1 == 1, acmod != 1 { _ = b.take(2) }
            if acmod & 4 == 4 { _ = b.take(2) }
            if acmod == 2 { _ = b.take(2) }
            let lfe = b.take(1)
            rate = [48_000, 44_100, 32_000][fscod]; channels = [2, 1, 2, 3, 3, 4, 4, 5][acmod] + lfe
            var w = BitWriter()
            w.put(fscod, 2); w.put(bsid, 5); w.put(bsmod, 3); w.put(acmod, 3); w.put(lfe, 1); w.put(size >> 1, 5); w.put(0, 5)
            long = 1536; entry = "ac-3"; box = Boxes.box("dac3", w.bytes); name = "ac-3"
        case .eac3:
            guard let h = Self.eac3(d) else { return nil }
            rate = h.rate; channels = h.channels; long = h.long; entry = "ec-3"; box = Boxes.box("dec3", h.setup); name = "ec-3"
        case .flac:
            let s = t.setup.starts(with: Array("fLaC".utf8)) ? Array(t.setup[4...]) : t.setup
            guard s.count >= 38, s[0] & 0x7F == 0 else { return nil }
            long = number(s, 4, 2)
            rate = number(s, 14, 3) >> 4
            channels = Int(s[16] >> 1 & 7) + 1
            entry = "fLaC"; box = Boxes.full("dfLa", 0, 0, [0x80] + s[1..<38]); name = "fLaC"
        case .opus:
            guard t.setup.count >= 19, t.setup.starts(with: Array("OpusHead".utf8)) else { return nil }
            let s = t.setup
            channels = Int(s[9]); rate = 48_000; long = 960; entry = "Opus"; name = "Opus"
            box = Boxes.box("dOps", [0, s[9], s[11], s[10], s[15], s[14], s[13], s[12], s[17], s[16]] + s[18...])
        case .alac:
            guard t.setup.count >= 24 else { return nil }
            let s = Array(t.setup.suffix(t.setup.count >= 48 ? 48 : 24).prefix(24))
            long = number(s, 0, 4); rate = number(s, 20, 4); channels = Int(s[9])
            entry = "alac"; box = Boxes.full("alac", 0, 0, s); name = "alac"
        default: return nil
        }
        guard rate > 0, rate <= 384_000, long > 0, channels > 0 else { return nil }
        firstTicks = start.ticks
        first = -1
    }

    /// The file's rounded time as a whole number of packets since the first, where it is within its rounding.
    func exact(_ ticks: Int64, _ timescale: Int64) -> Int64 {
        let said = (ticks * rate + timescale / 2) / timescale, start = (firstTicks * rate + timescale / 2) / timescale
        guard codec != .opus else { return said }
        let whole = start + Int64((Double(said - start) / Double(long)).rounded()) * long
        return abs(whole - said) <= rate / 400 ? whole : said
    }

    func duration(_ d: [UInt8]) -> Int64 {
        switch codec {
        case .opus: return Self.opus(d)
        case .eac3: return Self.eac3(d)?.long ?? long
        case .flac: return Self.flac(d) ?? long
        default: return long
        }
    }

    private static let aacRates = [96_000, 88_200, 64_000, 48_000, 44_100, 32_000, 24_000, 22_050, 16_000, 12_000, 11_025, 8_000, 7_350]

    private static func esds(_ kind: UInt8, _ setup: [UInt8]) -> [UInt8] {
        func tag(_ t: UInt8, _ b: [UInt8]) -> [UInt8] { [t, 0x80, 0x80, 0x80, UInt8(b.count & 0x7F)] + b }
        let config = [kind, 0x15] + [UInt8](repeating: 0, count: 11) + (setup.isEmpty ? [] : tag(5, Array(setup.prefix(100))))
        return Boxes.full("esds", 0, 0, tag(3, [0, 0, 0] + tag(4, config) + tag(6, [2])))
    }

    private static func mp3(_ d: [UInt8]) -> (rate: Int64, channels: Int, long: Int64)? {
        guard d.count >= 4, d[0] == 0xFF, d[1] & 0xE0 == 0xE0, d[1] >> 1 & 3 == 1 else { return nil }
        let version = Int(d[1] >> 3 & 3), n = Int(d[2] >> 2 & 3)
        guard version != 1, n < 3 else { return nil }
        let base: Int64 = [44_100, 48_000, 32_000][n]
        return (base >> (version == 3 ? 0 : version == 2 ? 1 : 2), d[3] >> 6 == 3 ? 1 : 2, version == 3 ? 1152 : 576)
    }

    /// One packet can hold several frames: the main sound, and more channels that lean on it.
    private static func eac3(_ d: [UInt8]) -> (rate: Int64, channels: Int, long: Int64, setup: [UInt8])? {
        var at = 0, long: Int64 = 0, rate: Int64 = 0, channels = 0, extra = 0, places = 0, bytes = 0
        var main: (fscod: Int, bsid: Int, acmod: Int, lfe: Int)?
        while at + 6 <= d.count, d[at] == 0x0B, d[at + 1] == 0x77 {
            var b = Bits(Array(d[(at + 2)..<min(d.count, at + 64)]))
            let kind = b.take(2), id = b.take(3), size = (b.take(11) + 1) * 2
            let fscod = b.take(2), blocks = fscod == 3 ? 3 : -1
            let second = b.take(2), acmod = b.take(3), lfe = b.take(1), bsid = b.take(5)
            guard bsid > 10, bsid <= 16, size > 4 else { return nil }
            if kind == 0 || kind == 2, id == 0 {
                rate = fscod == 3 ? [24_000, 22_050, 16_000, 0][second] : [48_000, 44_100, 32_000][fscod]
                long += Int64(256 * (blocks > 0 ? 6 : [1, 2, 3, 6][second]))
                if main == nil { main = (fscod, bsid, acmod, lfe); channels = [2, 1, 2, 3, 3, 4, 4, 5][acmod] + lfe }
            } else if kind == 1 {
                extra = max(extra, id + 1)
                _ = b.take(5); if b.take(1) == 1 { _ = b.take(8) }
                if acmod == 0 { _ = b.take(5); if b.take(1) == 1 { _ = b.take(8) } }
                if b.take(1) == 1 {
                    // Its own list of places, in the order the box wants them, without the first five.
                    let map = b.take(16)
                    places |= map >> 1 & 0x1FF
                }
            }
            bytes += size; at += size
        }
        guard let m = main, rate > 0, long > 0 else { return nil }
        for (bit, n) in [(8, 2), (7, 2), (6, 1), (5, 1), (4, 2), (3, 2), (2, 2), (1, 1), (0, 1)] where extra > 0 && places >> bit & 1 == 1 && channels < 8 { channels += n }
        var w = BitWriter()
        w.put(min(8191, Int(Int64(bytes) * 8 * rate / long / 1000)), 13); w.put(0, 3)
        w.put(m.fscod, 2); w.put(m.bsid, 5); w.put(0, 1); w.put(0, 1); w.put(0, 3); w.put(m.acmod, 3); w.put(m.lfe, 1); w.put(0, 3); w.put(extra, 4)
        if extra > 0 { w.put(places, 9) } else { w.put(0, 1) }
        return (rate, min(channels, 8), long, w.bytes)
    }

    private static func opus(_ d: [UInt8]) -> Int64 {
        let config = Int(d[0] >> 3)
        let one: Int64 = config < 12 ? [480, 960, 1920, 2880][config & 3] : config < 16 ? [480, 960][config & 1] : [120, 240, 480, 960][config & 3]
        let n = d[0] & 3 == 0 ? 1 : d[0] & 3 < 3 ? 2 : d.count > 1 ? Int64(d[1] & 63) : 1
        return one * max(1, n)
    }

    private static func flac(_ d: [UInt8]) -> Int64? {
        guard d.count > 6, d[0] == 0xFF, d[1] & 0xFC == 0xF8 else { return nil }
        let n = Int(d[2] >> 4)
        switch n {
        case 1: return 192
        case 2...5: return 576 << (n - 2)
        case 8...15: return 256 << (n - 8)
        case 6, 7:
            let long = 4 + max(1, (~d[4]).leadingZeroBitCount) // after the number of the frame
            guard long + 1 < d.count else { return nil }
            return n == 6 ? Int64(d[long]) + 1 : number(d, long, 2) + 1
        default: return nil
        }
    }
}

struct Bits {
    private let b: [UInt8]; private var at = 0
    init(_ b: [UInt8]) { self.b = b }
    /// Zeros after the end.
    mutating func take(_ n: Int) -> Int {
        var v = 0
        for _ in 0..<n { v = v << 1 | (at >> 3 < b.count ? Int(b[at >> 3] >> (7 - at & 7) & 1) : 0); at += 1 }
        return v
    }
}

struct BitWriter {
    private(set) var bytes: [UInt8] = []; private var free = 0
    mutating func put(_ v: Int, _ n: Int) {
        for i in stride(from: n - 1, through: 0, by: -1) {
            if free == 0 { bytes.append(0); free = 8 }
            free -= 1
            bytes[bytes.count - 1] |= UInt8(v >> i & 1) << UInt8(free)
        }
    }
}

/// MP4 boxes, written.
enum Boxes {
    struct Sample { var size: Int, isKey: Bool, duration: Int64 = 0, shift: Int64 = 0 }

    static func u16(_ v: Int) -> [UInt8] { [UInt8(truncatingIfNeeded: v >> 8), UInt8(truncatingIfNeeded: v)] }
    static func u32(_ v: Int64) -> [UInt8] { (0..<4).map { UInt8(truncatingIfNeeded: v >> (24 - 8 * $0)) } }
    static func u64(_ v: Int64) -> [UInt8] { u32(v >> 32) + u32(v) }
    static func box(_ type: String, _ parts: [UInt8]...) -> [UInt8] { let n = parts.reduce(8) { $0 + $1.count }; return u32(Int64(n)) + Array(type.utf8) + parts.joined() }
    static func full(_ type: String, _ version: UInt8, _ flags: Int64, _ parts: [UInt8]...) -> [UInt8] { box(type, [version] + u32(flags)[1...] + parts.joined()) }
    static func zeros(_ n: Int) -> [UInt8] { [UInt8](repeating: 0, count: n) }
    private static let square = u32(0x10000) + zeros(12) + u32(0x10000) + zeros(12) + u32(0x4000_0000)

    static func start(picture t: Film.Track, timescale: Int64) -> [UInt8] {
        let (kind, setup) = t.codec == .h264 ? ("avc1", "avcC") : t.codec == .hevc ? ("hvc1", "hvcC") : ("av01", "av1C")
        var inside = box(setup, t.setup)
        if t.colour.count == 4 { inside += box("colr", Array("nclx".utf8), u16(t.colour[0]), u16(t.colour[1]), u16(t.colour[2]), [t.colour[3] == 2 ? 0x80 : 0]) }
        let entry = box(kind, zeros(6), u16(1), zeros(16), u16(t.width), u16(t.height), u32(0x480000), u32(0x480000), zeros(4), u16(1), zeros(32), u16(24), u16(0xFFFF), inside)
        return start("vide", timescale, full("vmhd", 0, 1, zeros(8)), entry, wide: t.width, high: t.height)
    }

    static func start(sound f: SoundFormat, _ t: Film.Track) -> [UInt8] {
        let entry = box(f.entry, zeros(6), u16(1), zeros(8), u16(f.channels), u16(16), zeros(4), u32(f.rate < 65_536 ? f.rate << 16 : 0), f.box)
        return start("soun", f.rate, full("smhd", 0, 0, zeros(4)), entry, wide: 0, high: 0)
    }

    private static func start(_ kind: String, _ timescale: Int64, _ media: [UInt8], _ entry: [UInt8], wide: Int, high: Int) -> [UInt8] {
        let none = zeros(4)
        let table = box("stbl", full("stsd", 0, 0, u32(1), entry), full("stts", 0, 0, none), full("stsc", 0, 0, none), full("stsz", 0, 0, none, none), full("stco", 0, 0, none))
        let info = box("minf", media, box("dinf", full("dref", 0, 0, u32(1), full("url ", 0, 1))), table)
        let mdia = box("mdia", full("mdhd", 0, 0, zeros(8), u32(timescale), none, u16(0x55C4), u16(0)), full("hdlr", 0, 0, none, Array(kind.utf8), zeros(13)), info)
        let tkhd = full("tkhd", 0, 3, zeros(8), u32(1), none, none, zeros(8), u16(0), u16(0), u16(kind == "soun" ? 0x100 : 0), u16(0), square, u32(Int64(wide) << 16), u32(Int64(high) << 16))
        return box("ftyp", Array("iso6".utf8), none, Array("iso6cmfcmp41".utf8))
            + box("moov", full("mvhd", 0, 0, zeros(8), u32(1000), none, u32(0x10000), u16(0x100), zeros(10), square, zeros(24), u32(2)), box("trak", tkhd, mdia),
                  box("mvex", full("trex", 0, 0, u32(1), u32(1), none, none, none)))
    }

    static func part(_ n: Int, at: Int64, _ samples: [Sample], _ data: [UInt8]) -> [UInt8] {
        func moof(_ offset: Int64) -> [UInt8] {
            var run = u32(Int64(samples.count)) + u32(offset)
            run.reserveCapacity(samples.count * 16 + 8)
            for s in samples { run += u32(s.duration); run += u32(Int64(s.size)); run += u32(s.isKey ? 0x0200_0000 : 0x0101_0000); run += u32(s.shift) }
            return box("moof", full("mfhd", 0, 0, u32(Int64(n + 1))),
                       box("traf", full("tfhd", 0, 0x020000, u32(1)), full("tfdt", 1, 0, u64(at)), full("trun", 1, 0xF01, run)))
        }
        var out = moof(0)
        out = moof(Int64(out.count + 8))
        out.reserveCapacity(out.count + data.count + 8)
        out += u32(Int64(data.count + 8)); out += Array("mdat".utf8); out += data
        return out
    }
}
