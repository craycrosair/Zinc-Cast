import Foundation
import XCTest
@testable import ZincCastKit

final class ModelsTests: XCTestCase {
    func testSixDestinationsInOrderWithoutRadio() {
        XCTAssertEqual(Destination.allCases, [.home, .browser, .videos, .liveTV, .music, .photos])
        XCTAssertEqual(Destination.allCases.map(\.title), ["Home", "Browser", "Videos", "Live TV", "Music", "Photos"])
        XCTAssertFalse(Destination.allCases.contains { $0.title.lowercased().contains("radio") })
        XCTAssertEqual(Destination.initial, .home)
        XCTAssertEqual(Set(Destination.allCases.map(\.symbolName)).count, 6)
    }

    func testDestinationRoundTripsThroughRawValue() {
        for destination in Destination.allCases {
            XCTAssertEqual(Destination(rawValue: destination.id), destination)
        }
    }

    func testRemoteDisplayNameDecodesAndFallsBack() throws {
        let file = try XCTUnwrap(URL(string: "https://media.example/films/My%20Film.mp4"))
        XCTAssertEqual(MediaSource.remote(url: file).displayName, "My Film.mp4")
        let root = try XCTUnwrap(URL(string: "https://media.example/"))
        XCTAssertEqual(MediaSource.remote(url: root).displayName, "media.example")
        let bare = try XCTUnwrap(URL(string: "https://media.example"))
        XCTAssertEqual(MediaSource.remote(url: bare).displayName, "media.example")
    }

    func testLocalDisplayNameIsTheGivenName() {
        let source = MediaSource.localFile(bookmark: Data([1, 2, 3]), displayName: "Song.flac")
        XCTAssertEqual(source.displayName, "Song.flac")
    }

    func testMediaItemCodableRoundTrip() throws {
        let item = MediaItem(
            id: "a", kind: .music, title: "A",
            source: .localFile(bookmark: Data([9]), displayName: "a.mp3"),
            durationMs: 1000, artist: "X")
        let decoded = try JSONDecoder().decode(MediaItem.self, from: JSONEncoder().encode(item))
        XCTAssertEqual(decoded, item)
    }

    func testResumePolicy() {
        XCTAssertFalse(ResumePoint.shouldStore(positionMs: 9_999, durationMs: 100_000))
        XCTAssertTrue(ResumePoint.shouldStore(positionMs: 10_000, durationMs: 100_000))
        XCTAssertTrue(ResumePoint.shouldStore(positionMs: 94_999, durationMs: 100_000))
        XCTAssertFalse(ResumePoint.shouldStore(positionMs: 95_000, durationMs: 100_000))
        XCTAssertTrue(ResumePoint.shouldStore(positionMs: 50_000, durationMs: nil))
        XCTAssertTrue(ResumePoint.shouldStore(positionMs: 50_000, durationMs: 0))
        let date = Date(timeIntervalSince1970: 0)
        XCTAssertEqual(ResumePoint(itemID: "a", positionMs: 20_000, durationMs: 60_000, updatedAt: date).resumePositionMs, 20_000)
        XCTAssertNil(ResumePoint(itemID: "a", positionMs: 59_000, durationMs: 60_000, updatedAt: date).resumePositionMs)
    }

    func testDurationFormatting() {
        XCTAssertEqual(DisplayText.duration(ms: -5), "0:00")
        XCTAssertEqual(DisplayText.duration(ms: 0), "0:00")
        XCTAssertEqual(DisplayText.duration(ms: 5_000), "0:05")
        XCTAssertEqual(DisplayText.duration(ms: 247_999), "4:07")
        XCTAssertEqual(DisplayText.duration(ms: 3_723_000), "1:02:03")
        XCTAssertEqual(DisplayText.duration(ms: 36_000_000), "10:00:00")
    }

    func testFileTitle() {
        XCTAssertEqual(DisplayText.fileTitle("Movie.Night.mkv"), "Movie.Night")
        XCTAssertEqual(DisplayText.fileTitle("my_holiday__clip.MP4"), "my holiday clip")
        XCTAssertEqual(DisplayText.fileTitle("  spaced   name .mp3"), "spaced name")
        XCTAssertEqual(DisplayText.fileTitle("archive.backup2024"), "archive.backup2024")
        XCTAssertEqual(DisplayText.fileTitle(".hidden"), ".hidden")
        XCTAssertEqual(DisplayText.fileTitle("noext"), "noext")
        XCTAssertEqual(DisplayText.fileTitle("___.mp3"), "___.mp3")
        XCTAssertEqual(DisplayText.fileTitle("Ünïcode_tïtle.flac"), "Ünïcode tïtle")
    }
}
