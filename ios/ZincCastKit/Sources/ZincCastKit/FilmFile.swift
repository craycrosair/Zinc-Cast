import Foundation

/// Reads anywhere in a file. Fewer bytes than asked for only at its end.
public protocol FilmBytes: Sendable {
    var length: Int64 { get }
    func read(at: Int64, count: Int) throws -> [UInt8]
}

public struct FileBytes: FilmBytes, @unchecked Sendable {
    private let handle: FileHandle
    private let lock = NSLock()
    public let length: Int64

    public init(_ handle: FileHandle) throws {
        self.handle = handle
        length = Int64(try handle.seekToEnd())
    }
    public init(url: URL) throws { try self.init(FileHandle(forReadingFrom: url)) }

    public func read(at: Int64, count: Int) throws -> [UInt8] {
        lock.lock(); defer { lock.unlock() }
        try handle.seek(toOffset: UInt64(max(0, at)))
        return [UInt8](try handle.read(upToCount: count) ?? Data())
    }
}

public struct MemoryBytes: FilmBytes {
    let data: [UInt8]
    public init(_ data: [UInt8]) { self.data = data }
    public var length: Int64 { Int64(data.count) }
    public func read(at: Int64, count: Int) throws -> [UInt8] {
        guard at >= 0, at < length else { return [] }
        return Array(data[Int(at)..<min(data.count, Int(at) + count)])
    }
}

/// The pictures, sounds and subtitles inside a film file (Matroska, MP4). The file is untrusted: sizes are checked and
/// what is read into memory is capped.
public struct Film: Sendable {
    public enum Kind: Sendable { case picture, sound, subtitle }

    /// Bytes to put in place of what the file has at this position.
    public struct Patch: Equatable, Sendable {
        public var at: Int64
        public var bytes: [UInt8]
    }

    public struct Track: Identifiable, Sendable {
        /// The file's own number for it.
        public var number: Int64
        public var kind: Kind
        public var codec: Codec?
        public var language: String?
        public var name: String?
        public var channels = 0
        public var rate = 0.0
        public var width = 0, height = 0
        public var isDefault = true
        /// The decoder's setup, as the file has it.
        public var setup: [UInt8] = []
        /// Makes players pass over this track; makes them take it by themselves.
        public var hide: [Patch] = [], prefer: [Patch] = []
        /// Primaries, transfer, matrix and range, by the numbers of ISO 23091-2; 2 is "not said".
        var colour: [Int] = []
        var packing = Packing.none
        var defaultDurationNs: Int64 = 0
        var table: Range<Int64>?
        var timescale: Int64 = 0
        public var id: Int64 { number }

        /// Subtitles made of words. Others are pictures.
        public var isText: Bool { [.srt, .ass, .vtt, .timedText].contains(codec) && packing != .unknown }

        /// "Japanese", or "English · Commentary".
        public var title: String {
            let l = language.flatMap(Languages.name)
            let n = name?.trimmingCharacters(in: .whitespaces)
            guard let n, !n.isEmpty, n.lowercased() != l?.lowercased() else { return l ?? "Unknown language" }
            return kind == .subtitle || l == nil ? n : "\(l!) · \(n)"
        }
        /// "Dolby Digital · 5.1".
        public var detail: String { [codec?.label, kind == .sound ? Self.layout(channels) : nil].compactMap { $0 }.joined(separator: " · ") }

        static func layout(_ n: Int) -> String? { [1: "Mono", 2: "Stereo", 6: "5.1", 7: "6.1", 8: "7.1"][n] ?? (n > 0 ? "\(n) channels" : nil) }
    }

    public enum Codec: String, Sendable {
        case h264, hevc, av1, vp9, mpeg2, mpeg4
        case aac, ac3, eac3, dts, dtsHD, trueHD, opus, vorbis, flac, mp3, mp2, alac, pcm
        case srt, ass, vtt, timedText, pgs, vobsub, dvb

        public var label: String {
            switch self {
            case .h264: "H.264"; case .hevc: "HEVC"; case .av1: "AV1"; case .vp9: "VP9"; case .mpeg2: "MPEG-2"; case .mpeg4: "MPEG-4"
            case .aac: "AAC"; case .ac3: "Dolby Digital"; case .eac3: "Dolby Digital Plus"; case .dts: "DTS"; case .dtsHD: "DTS-HD"
            case .trueHD: "Dolby TrueHD"; case .opus: "Opus"; case .vorbis: "Vorbis"; case .flac: "FLAC"; case .mp3: "MP3"; case .mp2: "MP2"
            case .alac: "Apple Lossless"; case .pcm: "PCM"; case .srt: "SRT"; case .ass: "ASS"; case .vtt: "WebVTT"; case .timedText: "Timed text"
            case .pgs: "PGS pictures"; case .vobsub: "DVD pictures"; case .dvb: "DVB pictures"
            }
        }
        /// Sounds that most TVs play as silence.
        public var isSilentOnMostTVs: Bool { [.dts, .dtsHD, .trueHD].contains(self) }
    }

    enum Packing: Equatable, Sendable { case none, zlib, prefix([UInt8]), unknown }

    /// Where the parts of a Matroska file are.
    struct Matroska: Sendable {
        var segment: Int64, end: Int64, firstCluster: Int64, cues: Int64
        var scaleNs: Int64
        var durationMs: Int64
    }

    public var tracks: [Track]
    var matroska: Matroska?

    public var isMatroska: Bool { matroska != nil }
    public var picture: Track? { tracks.first { $0.kind == .picture } }
    public var sounds: [Track] { tracks.filter { $0.kind == .sound } }
    public var subtitles: [Track] { tracks.filter { $0.kind == .subtitle } }

    /// What to change so that a TV plays only `sound` and, with `subtitles`, shows none of the file's own but `keep`.
    /// DLNA has no command for "the second sound", so the other tracks become a kind that players pass over. The file
    /// keeps its length and every other byte.
    public func patches(sound: Track?, subtitles: Bool, keep: Track?) -> [Patch] {
        var out: [Patch] = []
        if let sound, sounds.count > 1 {
            sounds.filter { $0.number != sound.number }.forEach { out += $0.hide }
            out += sound.prefer
        }
        if subtitles {
            self.subtitles.filter { $0.number != keep?.number }.forEach { out += $0.hide }
            if let keep { out += keep.prefer }
        }
        return out.sorted { $0.at < $1.at }
    }

    /// The sound that would be taken by itself: the one chosen before for this film, then the languages preferred.
    public func sound(memory: ItemMemory?, preferred: [String]) -> Track? {
        if memory?.audioID == "tv" { return nil }
        if let id = memory?.audioID, let t = sounds.first(where: { "\($0.number)" == id && (memory?.audioLanguage == nil || Languages.same($0.language, memory?.audioLanguage)) }) { return t }
        for want in [memory?.audioLanguage].compactMap({ $0 }) + preferred { if let t = sounds.first(where: { Languages.same($0.language, want) }) { return t } }
        return nil
    }

    /// The chosen one of the file's own subtitles; nil if there is none, they are off, or a file is used.
    public func subtitle(memory: ItemMemory?, preferred: String?) -> Track? {
        switch memory?.subtitle {
        case .off, .imported: return nil
        case let .embedded(language, label):
            func fits(_ t: Track) -> Bool { language == nil || Languages.same(t.language, language) }
            return subtitles.first { "\($0.number)" == memory?.textID && fits($0) } ?? subtitles.first { $0.title == label && fits($0) }
                ?? subtitles.first { Languages.same($0.language, language) }
        case nil: return preferred.flatMap { want in subtitles.first { $0.isText && Languages.same($0.language, want) } }
        }
    }

    // MARK: Reading

    struct Broken: Error {}
    static let mostTracks = 200, mostHeader: Int64 = 4 << 20, mostTable: Int64 = 64 << 20

    /// Nil for a file of another kind, or one that can't be made sense of.
    public static func read(_ bytes: any FilmBytes) -> Film? {
        let r = BoxReader(bytes)
        guard let head = try? r.bytes(0, 12) else { return nil }
        if head.starts(with: [0x1A, 0x45, 0xDF, 0xA3]) { return try? MatroskaReader.film(r) }
        if ["ftyp", "moov", "free", "skip", "wide", "mdat"].contains(String(decoding: head[4..<8], as: UTF8.self)) { return try? mp4(r) }
        return nil
    }

    private struct Box { var type: String; var at: Int64, from: Int64, to: Int64 }

    private static func boxes(_ r: BoxReader, _ from: Int64, _ to: Int64) throws -> [Box] {
        var pos = from, out: [Box] = []
        while pos + 8 <= to, out.count < 10_000 {
            let h = try r.bytes(pos, 8)
            var size = number(h, 0, 4), head: Int64 = 8
            if size == 1 { size = number(try r.bytes(pos + 8, 8), 0, 8); head = 16 }
            if size == 0 { size = to - pos }
            if size < head || size > to - pos { return out }
            out.append(Box(type: String(decoding: h[4..<8], as: UTF8.self), at: pos, from: pos + head, to: pos + size))
            pos += size
        }
        return out
    }

    private static func mp4(_ r: BoxReader) throws -> Film? {
        guard let moov = try boxes(r, 0, r.length).first(where: { $0.type == "moov" }) else { return nil }
        let tracks = try boxes(r, moov.from, moov.to).filter { $0.type == "trak" }.prefix(mostTracks).compactMap { try mp4Track(r, $0) }
        return Film(tracks: tracks, matroska: nil)
    }

    private static func mp4Track(_ r: BoxReader, _ trak: Box) throws -> Track? {
        let inside = try boxes(r, trak.from, trak.to)
        guard let tkhd = inside.first(where: { $0.type == "tkhd" }), let mdia = inside.first(where: { $0.type == "mdia" }) else { return nil }
        let media = try boxes(r, mdia.from, mdia.to)
        guard let mdhd = media.first(where: { $0.type == "mdhd" }), let hdlr = media.first(where: { $0.type == "hdlr" }), let minf = media.first(where: { $0.type == "minf" }),
              let stbl = try boxes(r, minf.from, minf.to).first(where: { $0.type == "stbl" }), let stsd = try boxes(r, stbl.from, stbl.to).first(where: { $0.type == "stsd" })
        else { return nil }
        let entry = try boxes(r, stsd.from + 8, stsd.to).first
        let kind: Kind
        switch String(decoding: try r.bytes(hdlr.from, 12)[8..<12], as: UTF8.self) {
        case "vide": kind = .picture
        case "soun": kind = .sound
        case "sbtl", "subt", "text", "clcp": kind = .subtitle
        default: return nil
        }
        let head = try r.bytes(tkhd.from, 24)
        let wide = try r.bytes(mdhd.from, 1)[0] == 1
        let times = try r.bytes(mdhd.from, wide ? 34 : 22)
        func words(_ from: Int64, _ to: Int64) throws -> String? { text(try r.bytes(from, Int(min(max(to - from, 0), 200)))) }
        var t = Track(number: head[0] == 1 ? number(head, 20, 4) : number(head, 12, 4), kind: kind)
        t.codec = entry.flatMap { mp4Codecs[$0.type] }
        let packed = Int(number(times, times.count - 2, 2))
        let letters = (0..<3).map { UInt8((packed >> ((2 - $0) * 5)) & 0x1F) + 0x60 }
        t.language = try media.first { $0.type == "elng" }.flatMap { try words($0.from + 4, $0.to) } ?? (letters.allSatisfy { (0x61...0x7A).contains($0) } ? String(decoding: letters, as: UTF8.self) : nil)
        if let udta = inside.first(where: { $0.type == "udta" }), let n = try boxes(r, udta.from, udta.to).first(where: { $0.type == "name" }) { t.name = try words(n.from, n.to) }
        if kind == .sound, let entry { t.channels = Int(number(try r.bytes(entry.from + 16, 2), 0, 2)) }
        if kind == .picture, let entry { let b = try r.bytes(entry.from + 24, 4); t.width = Int(number(b, 0, 2)); t.height = Int(number(b, 2, 2)) }
        t.isDefault = head[3] & 1 == 1
        t.hide = [Patch(at: trak.at + 4, bytes: Array("free".utf8))]
        t.prefer = [Patch(at: tkhd.from + 3, bytes: [head[3] | 1])]
        t.table = stbl.from..<stbl.to
        t.timescale = wide ? number(times, 20, 4) : number(times, 12, 4)
        return t
    }

    private static let mp4Codecs: [String: Codec] = [
        "mp4a": .aac, "ac-3": .ac3, "ec-3": .eac3, "dtsc": .dts, "dtse": .dts, "dtsh": .dtsHD, "dtsl": .dtsHD, "mlpa": .trueHD, "Opus": .opus, "fLaC": .flac,
        "alac": .alac, ".mp3": .mp3, "tx3g": .timedText, "avc1": .h264, "avc3": .h264, "hvc1": .hevc, "hev1": .hevc, "av01": .av1, "vp09": .vp9,
        "mp4v": .mpeg4, "wvtt": .vtt,
    ]

    // MARK: Subtitles out of the file

    struct Line { var startMs: Int64; var endMs: Int64?; var data: [UInt8] }

    /// The words of `track`, ready to show, or nil if it has none that can be read. Goes through the whole film if the
    /// file has no index for them; `goOn` is asked now and then.
    public func cues(of track: Track, in bytes: any FilmBytes, goOn: () -> Bool = { true }) -> [SubtitleCue]? {
        guard track.isText else { return nil }
        let r = BoxReader(bytes)
        let lines: [Line]?
        if let m = matroska { lines = (try? MatroskaReader.indexed(r, m, track)) ?? (try? MatroskaReader.scanned(r, m, track, goOn)) }
        else { lines = try? fromTable(r, track) }
        guard let sorted = lines?.sorted(by: { $0.startMs < $1.startMs }), !sorted.isEmpty else { return nil }
        // Signs are often a new line for each picture: the same words without a gap are one line.
        var running: [String: Int] = [:], out: [SubtitleCue] = []
        for (i, l) in sorted.enumerated() {
            let words = Self.words(l.data, track.codec)
            let end = l.endMs ?? min(i + 1 < sorted.count ? sorted[i + 1].startMs : .max, l.startMs + 5_000)
            if words.isEmpty || end <= l.startMs { continue }
            if let b = running[words], l.startMs - out[b].endMs <= 100 { out[b].endMs = max(out[b].endMs, end); continue }
            running[words] = out.count
            out.append(SubtitleCue(startMs: l.startMs, endMs: end, text: words))
        }
        return out.isEmpty ? nil : out
    }

    private static let marks = Pattern("<[^>]{0,200}>|\\{\\\\[^}]*\\}", ignoreCase: false)
    private static func words(_ data: [UInt8], _ codec: Codec?) -> String {
        var s = String(decoding: data, as: UTF8.self)
        if codec == .ass {
            // ReadOrder, Layer, Style, Name, MarginL, MarginR, MarginV, Effect, Text
            s = s.split(separator: ",", maxSplits: 8, omittingEmptySubsequences: false).last.map(String.init) ?? ""
            if s.contains("\\p1") { return "" } // a drawing
            s = s.replacingOccurrences(of: "\\N", with: "\n").replacingOccurrences(of: "\\n", with: "\n").replacingOccurrences(of: "\\h", with: " ")
        }
        return String(marks.replacing(in: s, with: "").replacingOccurrences(of: "\r", with: "").trimmingCharacters(in: .whitespacesAndNewlines).prefix(1_000))
    }

    /// The lines of an MP4 text track, found through its sample tables.
    private func fromTable(_ r: BoxReader, _ track: Track) throws -> [Line]? {
        guard let table = track.table, track.timescale > 0 else { return nil }
        let found = Dictionary(try Self.boxes(r, table.lowerBound, table.upperBound).map { ($0.type, $0) }, uniquingKeysWith: { a, _ in a })
        func load(_ type: String) throws -> [UInt8]? {
            try found[type].flatMap { $0.to - $0.from > Self.mostTable ? nil : try r.bytes($0.from, Int($0.to - $0.from)) }
        }
        func int(_ b: [UInt8], _ at: Int, _ n: Int = 4) throws -> Int64 { guard at >= 0, at + n <= b.count else { throw Broken() }; return number(b, at, n) }
        guard let times = try load("stts"), let sizes = try load("stsz"), let runs = try load("stsc") else { return nil }
        let wide = try load("co64")
        guard let places = try wide ?? load("stco") else { return nil }
        let one = try int(sizes, 4), count = Int(try int(sizes, 8))
        guard count <= 120_000 else { return nil }
        var starts: [Int64] = [], t: Int64 = 0
        for i in 0..<Int(try int(times, 4)) {
            let many = try int(times, 8 + i * 8), each = try int(times, 12 + i * 8)
            var k: Int64 = 0
            while k < many, starts.count < count { starts.append(t); t += each; k += 1 }
            if starts.count >= count { break }
        }
        while starts.count <= count { starts.append(t) }
        var out: [Line] = [], sample = 0, run = 0
        let runCount = Int(try int(runs, 4))
        for chunk in 0..<Int(try int(places, 4)) where sample < count {
            while run + 1 < runCount, try int(runs, 8 + (run + 1) * 12) <= Int64(chunk + 1) { run += 1 }
            var at = try wide != nil ? int(places, 8 + chunk * 8, 8) : int(places, 8 + chunk * 4)
            var left = try int(runs, 12 + run * 12)
            while left > 0, sample < count {
                let size = try one > 0 ? one : int(sizes, 12 + sample * 4)
                if (3...65_536).contains(size) {
                    let b = try r.bytes(at, Int(size))
                    let n = min(Int(number(b, 0, 2)), b.count - 2)
                    if n > 0 { out.append(Line(startMs: starts[sample] * 1000 / track.timescale, endMs: starts[sample + 1] * 1000 / track.timescale, data: Array(b[2..<(2 + n)]))) }
                }
                at += size; sample += 1; left -= 1
            }
        }
        return out
    }
}

func number(_ b: [UInt8], _ at: Int, _ n: Int) -> Int64 { b[at..<(at + n)].reduce(0) { $0 << 8 | Int64($1) } }
func text(_ b: [UInt8]) -> String? {
    let s = String(decoding: b.prefix { $0 != 0 }, as: UTF8.self).trimmingCharacters(in: .whitespaces)
    return s.isEmpty ? nil : s
}

/// Small reads from a window of the file.
final class BoxReader {
    private let source: any FilmBytes
    private var window: [UInt8] = [], at: Int64 = 0
    var length: Int64 { source.length }
    init(_ source: any FilmBytes) { self.source = source }

    func bytes(_ from: Int64, _ count: Int) throws -> [UInt8] {
        guard from >= 0, count >= 0, from + Int64(count) <= length else { throw Film.Broken() }
        if from >= at, from + Int64(count) <= at + Int64(window.count) { return Array(window[Int(from - at)..<(Int(from - at) + count)]) }
        if count > 16 << 10 {
            let b = try source.read(at: from, count: count)
            guard b.count == count else { throw Film.Broken() }
            return b
        }
        window = try source.read(at: from, count: 32 << 10); at = from
        guard window.count >= count else { throw Film.Broken() }
        return Array(window[0..<count])
    }
}
