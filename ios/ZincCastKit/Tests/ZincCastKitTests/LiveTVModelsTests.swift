import Foundation
import XCTest
@testable import ZincCastKit

final class LiveTVModelsTests: XCTestCase {
    private let secretURL = "https://cdn.example/live/ch1.m3u8?token=SECRET123"

    func testHeadersNeverPrintValues() {
        let headers = StreamHeaderSet(userAgent: "UA-SECRET", referer: "https://ref.example/?k=SECRET")
        XCTAssertEqual(headers.description, "StreamHeaderSet(user-agent, referer)")
        XCTAssertFalse(String(reflecting: headers).contains("SECRET"))
        XCTAssertFalse("\(headers)".contains("SECRET"))
        XCTAssertTrue(StreamHeaderSet().isEmpty)
    }

    func testChannelDescriptionRedactsURL() {
        let channel = LiveChannel(id: "0", name: "News", streamURL: secretURL)
        XCTAssertEqual(channel.description, "LiveChannel(News @ cdn.example)")
        XCTAssertFalse("\(channel)".contains("SECRET"))
    }

    func testHeaderChannelsArePhoneUnplayable() {
        XCTAssertTrue(LiveChannel(id: "a", name: "A", streamURL: secretURL).playableOnPhone)
        XCTAssertFalse(LiveChannel(id: "b", name: "B", streamURL: secretURL, needsHeaders: true).playableOnPhone)
        XCTAssertFalse(LiveChannel(id: "c", name: "C", streamURL: secretURL,
                                   requestHeaders: StreamHeaderSet(referer: "https://r.example/")).playableOnPhone)
        XCTAssertTrue(LiveChannel(id: "d", name: "D", streamURL: secretURL, requestHeaders: StreamHeaderSet()).playableOnPhone)
    }

    func testGroupsAndFilter() {
        let playlist = LivePlaylist(channels: [
            LiveChannel(id: "1", name: "Télé Nord", streamURL: "https://a/1", group: "News"),
            LiveChannel(id: "2", name: "Sports One", streamURL: "https://a/2", group: "Sports"),
            LiveChannel(id: "3", name: "News 24", streamURL: "https://a/3", group: "News"),
            LiveChannel(id: "4", name: "Ungrouped", streamURL: "https://a/4"),
        ], skippedEntries: 2)
        XCTAssertEqual(playlist.groups, ["News", "Sports"])
        XCTAssertEqual(playlist.filtered(query: "tele").map(\.id), ["1"], "diacritic-insensitive")
        XCTAssertEqual(playlist.filtered(query: "NEWS").map(\.id), ["3"])
        XCTAssertEqual(playlist.filtered(query: "", group: "News").map(\.id), ["1", "3"])
        XCTAssertEqual(playlist.filtered(query: "  ").count, 4)
    }

    func testProgressFraction() {
        XCTAssertNil(PlaylistFetchProgress(stage: .downloading, bytesReceived: 10).fraction)
        XCTAssertEqual(PlaylistFetchProgress(stage: .downloading, bytesReceived: 25, bytesTotal: 100).fraction, 0.25)
        XCTAssertEqual(PlaylistFetchProgress(stage: .reading, bytesReceived: 150, bytesTotal: 100).fraction, 1)
        XCTAssertNil(PlaylistFetchProgress(stage: .connecting, bytesTotal: 0).fraction)
    }

    func testSavedPlaylistCodable() throws {
        let saved = SavedPlaylist(id: "p", title: "Mine", origin: .remote(url: "https://x.example/l.m3u"),
                                  validators: PlaylistCacheValidators(etag: "\"e\""), updatedAt: Date(timeIntervalSince1970: 5))
        let decoded = try JSONDecoder().decode(SavedPlaylist.self, from: JSONEncoder().encode(saved))
        XCTAssertEqual(decoded, saved)
    }

    func testReflectionAndOriginAreRedacted() {
        // Review finding 9.
        let headers = StreamHeaderSet(userAgent: "UA-SECRET")
        let channel = LiveChannel(id: "0", name: "News", streamURL: secretURL, requestHeaders: headers)
        let origin = SavedPlaylist.Origin.remote(url: "https://iptv.example/get.php?username=me&password=SECRET")
        let saved = SavedPlaylist(id: "p", title: "Mine", origin: origin)
        for value in [headers as Any, channel, origin, saved] {
            var dumped = ""
            dump(value, to: &dumped)
            XCTAssertFalse(dumped.contains("SECRET"), dumped)
            XCTAssertFalse(String(reflecting: value).contains("SECRET"))
            XCTAssertFalse(String(describing: value).contains("SECRET"))
        }
        XCTAssertEqual(origin.description, "remote(iptv.example)")
        XCTAssertEqual(SavedPlaylist.Origin.importedFile(displayName: "mine.m3u").description, "importedFile(mine.m3u)")
    }
}
