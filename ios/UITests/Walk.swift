import XCTest

/// Walks through the app as a person would, against the made-up TV and site, and takes pictures.
final class Walk: XCTestCase {
    private let app = XCUIApplication()
    private let env = ProcessInfo.processInfo.environment
    private var out: URL { URL(fileURLWithPath: env["ZINC_OUT"] ?? NSTemporaryDirectory()) }

    override func setUp() {
        continueAfterFailure = true
        app.launchEnvironment = ["ZINC_SAMPLES": env["ZINC_SAMPLES"] ?? "", "ZINC_TEST": "1"]
        addUIInterruptionMonitor(withDescription: "ask") { a in
            for n in ["Allow", "OK", "Allow Full Access"] where a.buttons[n].exists { a.buttons[n].tap(); return true }
            return false
        }
        app.launch()
    }

    private func shot(_ name: String, after: Double = 0.7) {
        Thread.sleep(forTimeInterval: after)
        try? XCUIScreen.main.screenshot().image.jpegData(compressionQuality: 0.8)?.write(to: out.appending(path: name + ".jpg"))
    }
    private func find(_ id: String) -> XCUIElement { app.descendants(matching: .any).matching(NSPredicate(format: "identifier == %@ OR label == %@", id, id)).firstMatch }
    @discardableResult private func tap(_ id: String, _ wait: Double = 10, line: UInt = #line) -> Bool {
        let e = find(id)
        guard e.waitForExistence(timeout: wait) else {
            XCTFail("not there: \(id)", line: line); shot("missing-\(id.replacingOccurrences(of: "/", with: "-"))", after: 0)
            try? app.debugDescription.write(to: out.appending(path: "missing.txt"), atomically: true, encoding: .utf8)
            return false
        }
        if e.isHittable { e.tap() } else { e.coordinate(withNormalizedOffset: CGVector(dx: 0.5, dy: 0.5)).tap() }
        return true
    }
    private func expect(_ id: String, _ wait: Double = 10, line: UInt = #line) { if !find(id).waitForExistence(timeout: wait) { XCTFail("not there: \(id)", line: line); shot("missing-\(id)", after: 0) } }
    private func go(_ place: String) { tap("menu"); tap("menu." + place) }
    private func close() { tap("Close") }
    private func wait(_ what: String, _ seconds: Double, line: UInt = #line, _ ok: () -> Bool) {
        let end = Date().addingTimeInterval(seconds)
        while Date() < end { if ok() { return }; Thread.sleep(forTimeInterval: 0.4) }
        XCTFail("didn't happen: \(what)", line: line)
    }

    func test1Videos() {
        shot("01-home", after: 1.5)
        tap("menu"); shot("02-menu"); tap("menu.Videos")
        app.tap() // lets the photo question be answered
        expect("video.Harbour Lights (2024).mp4", 20); shot("03-videos", after: 3)
        tap("tv"); expect("tv.Pretend TV", 30); shot("04-tvs"); tap("tv.Pretend TV")
        wait("chosen TV", 15) { !self.find("tv.Pretend TV").exists }
        tap("video.Harbour Lights (2024).mp4")
        wait("dock", 20) { self.find("dock").exists }
        tap("dock"); wait("playing", 25) { self.find("remote.state").label.contains("Playing") }
        shot("05-remote", after: 3)
        tap("dial.right"); tap("dial.up"); shot("06-remote-volume", after: 0.4)
        tap("dial.bottomLeft"); shot("07-remote-more"); close()
        tap("dial.core"); wait("paused", 12) { self.find("remote.state").label.contains("Paused") }
        tap("dial.bottomRight"); wait("stopped", 12) { !self.find("dial.core").exists }
        shot("08-after-stop", after: 1.5)
        go("Home"); shot("09-home-continue", after: 1.5)
    }

    func test2Player() {
        go("Videos")
        let e = find("Tidewater"); if e.waitForExistence(timeout: 20) { e.tap() } else { XCTFail("no series") }
        shot("10-series"); tap("Close")
        tap("video.Balcony.mov"); shot("11-player", after: 3)
        if find("player.play").exists == false { app.coordinate(withNormalizedOffset: CGVector(dx: 0.5, dy: 0.3)).tap() }
        shot("12-player-controls", after: 0.3)
        tap("player.close")
    }

    func test3Series() {
        go("Videos"); find("Tidewater").tap(); tap("Play S1 E1", 5)
        shot("13-mkv", after: 5)
        app.coordinate(withNormalizedOffset: CGVector(dx: 0.5, dy: 0.25)).tap()
        shot("14-mkv-controls", after: 0.4)
        tap("Subtitles"); shot("15-subtitles"); if find("Hindi").exists { find("Hindi").tap() }; close()
        shot("16-hindi", after: 2)
    }

    func test4Live() {
        go("Live TV"); shot("20-live-empty"); tap("playlists"); shot("21-playlists")
        tap("Add a playlist"); let f = find("playlist.link"); if f.waitForExistence(timeout: 5) { f.tap(); f.typeText("\(env["ZINC_SITE"] ?? "")/list.m3u") }
        shot("22-add"); tap("Add")
        expect("channel.News One", 25); shot("23-live", after: 3)
        tap("channel.News One"); shot("24-channel", after: 6)
        if !find("player.close").exists { app.coordinate(withNormalizedOffset: CGVector(dx: 0.5, dy: 0.25)).tap() }
        tap("player.close")
        tap("channel.Off Air"); wait("said why", 25) { self.find("Try again").exists }; shot("25-off-air"); tap("Close")
    }

    func test5Browser() {
        go("Browser"); shot("30-browser")
        let f = find("Search or type an address"); if f.waitForExistence(timeout: 5) { f.tap(); f.typeText("\(env["ZINC_SITE"] ?? "")/page\n") }
        expect("web.cast", 20); shot("31-page", after: 1); tap("web.menu"); shot("32-page-menu"); close()
        tap("tabs"); shot("33-tabs"); close()
    }

    func test6Rest() {
        go("Music"); shot("40-music"); app.tap(); shot("41-music", after: 2)
        go("Photos"); shot("42-photos")
        go("Home"); tap("Settings"); shot("43-settings"); tap("settings.more"); shot("44-settings-more"); app.swipeUp(); shot("45-settings-end")
        tap("Light"); shot("46-settings-light"); app.swipeDown(); tap("settings.back"); shot("47-home-light", after: 1); go("Videos"); shot("48-videos-light", after: 1.5)
    }
}
