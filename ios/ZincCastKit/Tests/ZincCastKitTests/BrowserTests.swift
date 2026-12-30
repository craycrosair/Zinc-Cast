import XCTest
@testable import ZincCastKit

final class BrowserTests: XCTestCase {
    func testTypedText() {
        XCTAssertEqual(WebInput.classify("example.com/a"), .page(URL(string: "https://example.com/a")!))
        XCTAssertEqual(WebInput.classify("https://a.example/film.MP4?x=1"), .media(URL(string: "https://a.example/film.MP4?x=1")!))
        XCTAssertEqual(WebInput.classify("cats & dogs + birds"), .search(URL(string: "https://duckduckgo.com/?q=cats%20%26%20dogs%20%2B%20birds")!, query: "cats & dogs + birds"))
        XCTAssertNil(WebInput.classify("  "))
    }

    func testRestrictedSitesInEveryDisguise() {
        for u in ["https://www.youtube.com/watch?v=1", "HTTPS:\\\\m.youtube.com\\x", "https://user@youtu.be./a", "https://ｙoutube.com/", "https://www.youtube%2Ecom/", "https:/\tyoutube.com"] {
            XCTAssertEqual(RestrictedSites.match(u)?.provider, "YouTube", u)
        }
        for u in ["https://notyoutube.com/", "https://youtube.com.evil.example/", "file:///youtube.com"] { XCTAssertNil(RestrictedSites.match(u), u) }
    }

    private func report(_ json: String, main: Bool) throws -> FrameReport {
        var r = try JSONDecoder().decode(FrameReport.self, from: Data(json.utf8))
        r.isMain = main
        return r
    }

    func testThePlayersStreamComesBeforeAds() throws {
        let top = try report(#"{"frameUrl":"https://site.example/ep-19","media":[],"frames":[{"src":"https://player.example/e/1","w":640,"h":360,"visible":true,"fullscreen":true},{"src":"https://banner.example/x","w":300,"h":250,"visible":true,"fullscreen":false}],"drm":false,"page":{"title":"Episode 19 of the show - Site","heading":null,"videoName":null,"servers":[]},"links":[{"href":"https://site.example/ep.mp4","text":"Download"}]}"#, main: true)
        let player = try report(#"{"frameUrl":"https://player.example/e/1","media":[{"src":null,"sources":[],"tracks":[{"src":"https://player.example/hi.vtt","label":"","lang":"hi"}],"w":640,"h":360,"visible":true,"playing":true,"drm":false}],"frames":[],"drm":false}"#, main: false)
        let hits = [NetworkHit(url: "https://runative.com/ad.mp4", frameOrigin: "https://player.example", mainFrame: false, number: 1),
                    NetworkHit(url: "https://cdn.example/master.m3u8", frameOrigin: "https://player.example", mainFrame: false, number: 2),
                    NetworkHit(url: "https://cdn.example/seg1.ts", frameOrigin: "https://player.example", mainFrame: false, number: 3)]
        let d = VideoDetection.detect([top, player], hits: hits)
        XCTAssertEqual(d.main?.url, "https://cdn.example/master.m3u8")
        XCTAssertEqual(d.main?.kind, "HLS")
        XCTAssertEqual(d.title, "Episode 19 of the show")
        XCTAssertEqual(d.others.map(\.url), ["https://site.example/ep.mp4"])
        XCTAssertEqual(d.subtitles, [PageSubtitle(url: "https://player.example/hi.vtt", label: "Hindi", language: "hi")])
    }

    func testProtectedAndRestrictedPlayersAreLeftOut() throws {
        let top = try report(#"{"frameUrl":"https://site.example/","media":[{"src":"https://site.example/a.mp4","sources":[],"tracks":[],"w":640,"h":360,"visible":true,"playing":true,"drm":true}],"frames":[{"src":"https://www.youtube.com/embed/1","w":640,"h":360,"visible":true,"fullscreen":true}],"drm":false}"#, main: true)
        let d = VideoDetection.detect([top], hits: [])
        XCTAssertNil(d.main)
        XCTAssertEqual(d.blocked, 2)
    }

    func testLanguages() {
        XCTAssertTrue(Languages.same("ger", "de-AT"))
        XCTAssertFalse(Languages.same(nil, nil))
        XCTAssertFalse(Languages.same("und", "und"))
        XCTAssertEqual(Languages.name("hin"), "Hindi")
    }
}
