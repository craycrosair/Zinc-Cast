import XCTest
@testable import ZincCastKit

final class LibraryTests: XCTestCase {
    private func video(_ name: String, folder: String = "Movies", at: TimeInterval = 0) -> LocalVideo {
        LocalVideo(id: "file:x/\(name)", fileName: name, durationMs: 1_200_000, folder: folder, folderID: folder, modified: Date(timeIntervalSince1970: at))
    }

    func testTitles() {
        XCTAssertEqual(MediaTitles.display("Some.Film.2026.1080p.mkv"), "Some Film 2026 1080p")
        XCTAssertEqual(MediaTitles.display("www.example.com"), "www.example.com")
        XCTAssertEqual(MediaTitles.display("My_trip__day 2.mp4"), "My trip day 2")
        XCTAssertEqual(MediaTitles.display("https://a.example/x_y.mp4"), "https://a.example/x_y.mp4")
        XCTAssertEqual(MediaTitles.display(".mp4"), ".mp4")
    }

    func testNumbersCountAsNumbers() {
        XCTAssertEqual(["Episode 10", "Episode 2", "Episode 01", "Episode 1"].sorted(by: NaturalOrder.less), ["Episode 01", "Episode 1", "Episode 2", "Episode 10"])
    }

    func testEpisodeNames() {
        func p(_ s: String) -> VideoSeries.Name? { VideoSeries.parse(s) }
        XCTAssertEqual(p("Harbour.Lights.S01E02.1080p.mkv"), .init(title: "Harbour Lights", season: 1, number: 2))
        XCTAssertEqual(p("Harbour Lights - 04 [1080p].mkv"), .init(title: "Harbour Lights", season: nil, number: 4))
        XCTAssertEqual(p("[S3-E13] Harbour Lights.mp4"), .init(title: "Harbour Lights", season: 3, number: 13))
        XCTAssertEqual(p("S01E02 Pilot.mkv"), .init(title: "Pilot", season: 1, number: 2, follows: true))
        XCTAssertEqual(p("Harbour Lights Season 2 Episode 5.mp4"), .init(title: "Harbour Lights", season: 2, number: 5))
        XCTAssertNil(p("Trip - 2024.mp4"))
        XCTAssertNil(p("Clip - 1080.mp4"))
        XCTAssertNil(p("Birthday.mov"))
    }

    func testSeries() {
        let videos = [video("Harbour Lights S01E10.mkv", at: 9), video("Birthday.mov"), video("Harbour.Lights.S01E02.mkv", folder: "Download"),
                      video("S01E01 Pilot.mkv", folder: "Far North"), video("S01E02 The Trip.mkv", folder: "Far North"), video("Solo S01E01.mkv")]
        let l = VideoSeries.group(videos)
        XCTAssertEqual(l.series.map(\.title), ["Harbour Lights", "Far North"])
        XCTAssertEqual(l.series[0].episodes.map(\.number), [2, 10])
        XCTAssertEqual(l.others.map(\.fileName), ["Birthday.mov", "Solo S01E01.mkv"])
        let first = l.series[0].episodes[0]
        XCTAssertEqual(l.series[0].next(first)?.label, "S1 E10")
        XCTAssertEqual(l.series[0].from(first).count, 2)
        XCTAssertEqual(l.series(of: videos[0].id)?.title, "Harbour Lights")
    }

    func testContinueWatching() {
        let a = video("Harbour Lights S01E01.mkv"), b = video("Harbour Lights S01E02.mkv"), film = video("Birthday.mov")
        var m = PlaybackMemory()
        m.place(a.id, positionMs: 1_190_000, durationMs: 1_200_000, now: 10)
        m.place(film.id, positionMs: 400_000, durationMs: 1_200_000, now: 5)
        let casts = [CastRecord(url: "https://a.example/film.mp4?token=1", title: "Web", positionMs: 60_000, durationMs: 600_000, at: 20, tvName: "TV"),
                     CastRecord(url: "https://a.example/live.m3u8", title: "Channel", positionMs: 60_000, at: 30)]
        let items = ContinueWatching.of(videos: [a, b, film], library: VideoSeries.group([a, b, film]), memory: m, casts: casts, isChannel: { $0.contains("live") })
        XCTAssertEqual(items.map(\.title), ["Web", "Harbour Lights S01E02", "Birthday"])
        XCTAssertTrue(items[1].isNext)
        XCTAssertEqual(items[1].episode, "S1 E2")
        XCTAssertEqual(items[2].leftMs, 800_000)
    }
}

final class PlaybackMemoryTests: XCTestCase {
    func testSHA256() {
        XCTAssertEqual(SHA256.hex(Array("abc".utf8)), "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad")
        XCTAssertEqual(SHA256.hex([]), "e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855")
        XCTAssertEqual(SHA256.hex([UInt8](repeating: 0x61, count: 1_000)), "41edece42d63e8d9bf515a9ba6932e1c20cbc9f5a5d134645adb5db1b9737ea3")
    }

    func testPassesDontChangeAVideosName() {
        XCTAssertEqual(PlaybackKeys.lasting("https://a.example/f.mp4?id=3&token=abc&expires=1#t=12"), "https://a.example/f.mp4?id=3")
        XCTAssertEqual(PlaybackKeys.lasting("https://a.example/f.mp4?st=x&e=9"), "https://a.example/f.mp4")
        XCTAssertEqual(PlaybackKeys.lasting("https://a.example/f.mp4?e=9"), "https://a.example/f.mp4?e=9")
        XCTAssertEqual(PlaybackKeys.lasting("photo:ABC?token=1"), "photo:ABC?token=1")
    }

    func testReadsTheAndroidAppsFile() throws {
        let json = #"{"v":1,"audio":["ja","en-US","x"],"text":"en","items":{"k1":{"p":60000,"d":1200000,"a":"ja","s":"emb:en:Full: all","o":-250,"t":5,"ai":"2","f":true},"bad":{"p":"x"}}}"#
        let m = try XCTUnwrap(PlaybackMemory(json: Data(json.utf8)))
        XCTAssertEqual(m.audioLanguages, ["ja", "en-US"])
        XCTAssertEqual(m.items, ["k1": ItemMemory(positionMs: 60_000, durationMs: 1_200_000, audioLanguage: "ja", subtitle: .embedded(language: "en", label: "Full: all"),
                                                  subtitleOffsetMs: -250, updatedAt: 5, audioID: "2", finished: true)])
        XCTAssertEqual(PlaybackMemory(json: m.json), m)
        XCTAssertNil(PlaybackMemory(json: Data(#"{"v":2}"#.utf8)))
    }

    func testAFinishedVideoStartsAgainWithItsChoices() {
        var m = PlaybackMemory()
        m.change("https://a.example/f.mp4", now: 1) { $0.subtitle = .off }
        m.place("https://a.example/f.mp4?token=9", positionMs: 1_190_000, durationMs: 1_200_000, now: 2)
        XCTAssertEqual(m["https://a.example/f.mp4"], ItemMemory(positionMs: 0, durationMs: 1_200_000, subtitle: .off, updatedAt: 2, finished: true))
    }

    func testMergeKeepsTheNewerAndDropsFiles() {
        var a = PlaybackMemory(), b = PlaybackMemory()
        a.place("https://x.example/1.mp4", positionMs: 60_000, durationMs: 600_000, now: 9)
        b.place("https://x.example/1.mp4", positionMs: 90_000, durationMs: 600_000, now: 3)
        b.change("https://x.example/2.mp4", now: 3) { $0.subtitle = .imported("a.srt") }
        XCTAssertEqual(a.merge(b), 1)
        XCTAssertEqual(a["https://x.example/1.mp4"]?.positionMs, 60_000)
        XCTAssertNil(a["https://x.example/2.mp4"]?.subtitle)
    }

    func testBeginning() {
        XCTAssertEqual(Beginning.of(20_000, 600_000, byHand: true), .start)
        XCTAssertEqual(Beginning.of(120_000, 600_000, byHand: true), .ask(positionMs: 120_000, durationMs: 600_000))
        XCTAssertEqual(Beginning.of(120_000, 600_000, byHand: false), .goOn(120_000))
        XCTAssertEqual(Beginning.of(590_000, 600_000, byHand: true), .start)
    }
}

final class DialTests: XCTestCase {
    func testMenuWedges() {
        XCTAssertEqual(MenuGeometry.hit(x: -100, y: -5, leftHanded: false), .place(0))
        XCTAssertEqual(MenuGeometry.hit(x: -5, y: -100, leftHanded: false), .place(1))
        XCTAssertEqual(MenuGeometry.hit(x: -180, y: -5, leftHanded: false), .place(2))
        XCTAssertEqual(MenuGeometry.hit(x: -5, y: -180, leftHanded: false), .place(5))
        XCTAssertEqual(MenuGeometry.hit(x: 180, y: -5, leftHanded: true), .place(2))
        XCTAssertEqual(MenuGeometry.hit(x: 10, y: 10, leftHanded: false), .middle)
        XCTAssertEqual(MenuGeometry.hit(x: 100, y: 5, leftHanded: false), .outside)
        for k in 0..<6 { for left in [false, true] {
            let w = MenuGeometry.wedge(k, leftHanded: left), a = w.mid * .pi / 180
            XCTAssertEqual(MenuGeometry.hit(x: w.contentRadius * cos(a), y: w.contentRadius * sin(a), leftHanded: left), .place(k))
        } }
    }

    func testDialKeysAreWhereTheyAreDrawn() {
        for k in DialGeometry.Key.allCases where k != .core {
            let a = (k.start + 45) * .pi / 180
            XCTAssertEqual(DialGeometry.key(x: k.contentRadius * cos(a), y: k.contentRadius * sin(a)), k)
        }
        XCTAssertEqual(DialGeometry.key(x: 0, y: 0), .core)
        XCTAssertNil(DialGeometry.key(x: 210, y: 0))
        XCTAssertEqual(DialGeometry.between(170, -170), 20, accuracy: 0.001)
        XCTAssertEqual(DialGeometry.moved(degrees: 360, durationMs: 7_200_000), 600_000)
        XCTAssertEqual(DialGeometry.moved(degrees: -360, durationMs: 30_000), -60_000)
    }
}

final class TVStateTests: XCTestCase {
    func testAPressShowsAtOnceAndEndsWhenTheTVFollows() {
        var p = TVPress()
        p.report(playing: true, media: "a", now: 0)
        p.ask(play: false, now: 10_000)
        XCTAssertEqual(p.waitingFor(now: 10_100), false)
        p.report(playing: false, media: "a", now: 10_500)
        XCTAssertNil(p.waitingFor(now: 10_600))
        XCTAssertFalse(p.pausedByTV)
        p.ask(play: true, now: 20_000)
        p.report(playing: true, media: "a", now: 20_500)
        p.report(playing: false, media: "a", now: 40_000)
        XCTAssertTrue(p.pausedByTV)
    }

    func testTheClockRunsOnAndASkipHolds() {
        var c = TVClock()
        c.report(position: 10_000, duration: 100_000, playing: true, media: "a", now: 0)
        XCTAssertEqual(c.position(now: 2_000), 12_000)
        XCTAssertEqual(c.position(now: 60_000), 14_500, "without an answer the clock stops")
        c.skip(to: 50_000, now: 2_000)
        c.report(position: 13_000, duration: 100_000, playing: true, media: "a", now: 3_000)
        XCTAssertEqual(c.position(now: 3_000), 51_000, "an answer from before the skip")
        c.report(position: 51_000, duration: 100_000, playing: true, media: "a", now: 4_000)
        XCTAssertEqual(c.position(now: 5_000), 53_000)
    }

    func testChannels() {
        func ch(_ n: Int) -> LiveChannel { LiveChannel(id: "\(n)", name: "C\(n)", streamURL: "https://a.example/\(n).m3u8") }
        var t = TVChannels()
        let all = (0..<5).map(ch)
        t.picked(all[1], from: all, favourites: [])
        t.casting(all[1].streamURL)
        XCTAssertEqual(t.step(1)?.name, "C2")
        XCTAssertEqual(t.step(1)?.name, "C3")
        t.casting(all[3].streamURL)
        XCTAssertEqual(t.lastChannel?.name, "C1", "channels only passed by don't count")
        XCTAssertEqual(t.last()?.name, "C1")
        t.casting(all[1].streamURL)
        XCTAssertEqual(t.last()?.name, "C3")
        t.picked(all[4], from: all, favourites: [all[0], all[4]])
        XCTAssertEqual(t.step(1)?.name, "C0")
        t.casting("https://a.example/film.mp4")
        XCTAssertNil(t.current)
    }
}
