import Foundation
import XCTest
@testable import ZincCastKit

/// The films in Films/ were made with FFmpeg: a test picture, tones and two lines of words.
final class FilmTests: XCTestCase {
    private func open(_ name: String) throws -> (Film, FileBytes) {
        let url = try XCTUnwrap(Bundle.module.url(forResource: name, withExtension: "mkv", subdirectory: "Films"))
        let b = try FileBytes(url: url)
        return (try XCTUnwrap(Film.read(b)), b)
    }

    func testReadsWhatIsInside() throws {
        let (film, _) = try open("sounds")
        XCTAssertEqual(film.picture?.codec, .h264)
        XCTAssertEqual(film.picture?.width, 320)
        XCTAssertEqual(film.sounds.map(\.codec), [.aac, .mp3, .eac3, .flac, .opus, .ac3])
        XCTAssertEqual(film.sounds[0].title, "Japanese")
        XCTAssertEqual(film.sounds[1].title, "English · Commentary")
        XCTAssertEqual(film.sounds[2].detail, "Dolby Digital Plus · Stereo")
        XCTAssertEqual(film.subtitles.map(\.codec), [.srt, .ass])
        XCTAssertEqual(film.matroska?.durationMs ?? 0, 12_000, accuracy: 100)
    }

    func testWordsOutOfTheFile() throws {
        for name in ["sounds"] {
            let (film, b) = try open(name)
            for t in film.subtitles {
                XCTAssertEqual(film.cues(of: t, in: b), [SubtitleCue(startMs: 1000, endMs: 2500, text: "Hello there"), SubtitleCue(startMs: 9000, endMs: 10_000, text: "The end")])
                let m = film.matroska!, r = BoxReader(b)
                XCTAssertEqual(try MatroskaReader.scanned(r, m, t) { true }?.map(\.startMs), [1000, 9000])
            }
        }
    }

    func testPatchesLeaveOneSoundAndKeepTheLength() throws {
        let (film, b) = try open("sounds")
        var bytes = try b.read(at: 0, count: Int(b.length))
        for p in film.patches(sound: film.sounds[2], subtitles: true, keep: film.subtitles[1]) { bytes.replaceSubrange(Int(p.at)..<(Int(p.at) + p.bytes.count), with: p.bytes) }
        let after = try XCTUnwrap(Film.read(MemoryBytes(bytes)))
        XCTAssertEqual(after.sounds.map(\.language), ["hin"])
        XCTAssertEqual(after.subtitles.map(\.language), ["spa"])
        XCTAssertEqual(Int64(bytes.count), b.length)
    }

    func testPackagesEveryPart() throws {
        for name in ["sounds", "hevc", "cut"] {
            let (film, b) = try open(name)
            let p = try XCTUnwrap(FilmPackager(film, b))
            XCTAssertEqual(p.sounds.count, film.sounds.count)
            guard case let .playlist(main)? = p.answer("film.m3u8", sound: film.sounds.last) else { return XCTFail() }
            XCTAssertTrue(main.contains(name == "sounds" ? "avc1.64000C,mp4a.40.2,mp4a.40.34,ec-3,fLaC,Opus,ac-3" : "CODECS=\"hvc1.2.4.L60.90,alac\""), main)
            if name != "sounds" { XCTAssertTrue(main.contains("VIDEO-RANGE=PQ")) }
            let out = ProcessInfo.processInfo.environment["ZINC_OUT"]
            for who in ["v"] + p.sounds.map({ "a\($0.track.number)" }) {
                guard case let .playlist(list)? = p.answer(who + ".m3u8", sound: nil), case let .media(start)? = p.answer(who + ".mp4", sound: nil) else { return XCTFail() }
                var all = start, long = 0.0
                for line in list.split(separator: "\n") {
                    if line.hasPrefix("#EXTINF:") { long += Double(line.dropFirst(8).dropLast())! }
                    if line.hasSuffix(".m4s") { guard case let .media(d)? = p.answer(String(line), sound: nil) else { return XCTFail("\(line)") }; all += d }
                }
                XCTAssertEqual(long, name == "sounds" ? 12 : 9, accuracy: 0.2)
                if let out { try Data(all).write(to: URL(fileURLWithPath: "\(out)/\(name)-\(who).mp4")) }
            }
            XCTAssertNil(p.answer("v999.m4s", sound: nil))
            XCTAssertNil(p.answer("a99.m3u8", sound: nil))
            XCTAssertNil(p.answer("../x.mp4", sound: nil))
            XCTAssertNotNil(p.wholePicture(at: 5_000))
        }
    }

    func testDamagedFilmsNeverCrash() throws {
        let (_, b) = try open("sounds")
        let whole = try b.read(at: 0, count: 200_000)
        var seed: UInt64 = 7
        func roll(_ n: Int) -> Int { seed = seed &* 6364136223846793005 &+ 1442695040888963407; return Int(seed >> 33) % n }
        for round in 0..<300 {
            var d = Array(whole.prefix(round % 3 == 0 ? roll(whole.count) : whole.count))
            for _ in 0..<(1 + roll(30)) where !d.isEmpty { d[roll(min(d.count, round % 2 == 0 ? 6_000 : d.count))] = UInt8(roll(256)) }
            let m = MemoryBytes(d)
            guard let f = Film.read(m) else { continue }
            _ = f.patches(sound: f.sounds.last, subtitles: true, keep: nil)
            f.subtitles.prefix(2).forEach { _ = f.cues(of: $0, in: m) }
            guard let p = FilmPackager(f, m) else { continue }
            for n in ["film.m3u8", "v.m3u8", "v.mp4", "v0.m4s", "v1.m4s"] { _ = p.answer(n, sound: nil) }
            for s in p.sounds { _ = p.answer("a\(s.track.number).mp4", sound: nil); _ = p.answer("a\(s.track.number)-0.m4s", sound: nil) }
        }
    }

    func testInflate() {
        func hex(_ s: String) -> [UInt8] { stride(from: 0, to: s.count, by: 2).map { let i = s.index(s.startIndex, offsetBy: $0); return UInt8(s[i..<s.index(i, offsetBy: 2)], radix: 16)! } }
        XCTAssertEqual(Inflate.zlib(hex("789cHELLO".replacingOccurrences(of: "HELLO", with: Self.hello)), most: 1000), Array((String(repeating: "Hello there, ", count: 20) + "end").utf8))
        XCTAssertEqual(Inflate.zlib(hex("7801010300fcff616263024d0127"), most: 10), Array("abc".utf8))
        XCTAssertNil(Inflate.zlib(hex("7801010300fcff616263024d0127"), most: 2))
        XCTAssertNil(Inflate.zlib(hex("789cffffffffffffff"), most: 100))
    }
    private static let hello = "f348cdc9c95728c9482d4ad551f018999cd4bc1400c7745a98"
}
