import Foundation
import XCTest
@testable import ZincCastKit

final class SubtitleTrackStateTests: XCTestCase {
    private let list = SubtitleCueList([
        SubtitleCue(startMs: 5_000, endMs: 6_000, text: "C"),
        SubtitleCue(startMs: 1_000, endMs: 10_000, text: "Long"),
        SubtitleCue(startMs: 2_000, endMs: 3_000, text: "B"),
        SubtitleCue(startMs: 4_000, endMs: 4_000, text: "zero length"),
    ])

    private func external(_ id: String = "ext") -> SubtitleTrack {
        SubtitleTrack(id: id, label: "Imported", source: .external(list))
    }

    private func embedded(_ id: String) -> SubtitleTrack {
        SubtitleTrack(id: id, label: id, languageCode: "en", source: .embedded(platformID: id))
    }

    func testCueLookupIncludesOverlapsAndRespectsEnds() {
        XCTAssertEqual(list.cues.count, 3, "zero-length cue dropped")
        XCTAssertEqual(list.active(atMs: 500).map(\.text), [])
        XCTAssertEqual(list.active(atMs: 2_500).map(\.text), ["Long", "B"])
        XCTAssertEqual(list.active(atMs: 3_000).map(\.text), ["Long"], "end is exclusive")
        XCTAssertEqual(list.active(atMs: 5_000).map(\.text), ["Long", "C"])
        XCTAssertEqual(list.active(atMs: 9_999).map(\.text), ["Long"])
        XCTAssertEqual(list.active(atMs: 10_000).map(\.text), [])
        XCTAssertEqual(SubtitleCueList([]).active(atMs: 0), [])
    }

    func testLookupMatchesBruteForce() {
        var cues: [SubtitleCue] = []
        var seed: UInt64 = 42
        func next(_ bound: Int64) -> Int64 {
            seed = seed &* 6364136223846793005 &+ 1442695040888963407
            return Int64((seed >> 33) % UInt64(bound))
        }
        for i in 0..<500 {
            let start = next(100_000)
            cues.append(SubtitleCue(startMs: start, endMs: start + 1 + next(8_000), text: "\(i)"))
        }
        let sorted = SubtitleCueList(cues)
        for t in stride(from: Int64(-10), through: 110_000, by: 997) {
            let expected = sorted.cues.filter { $0.startMs <= t && t < $0.endMs }
            XCTAssertEqual(sorted.active(atMs: t), expected, "t=\(t)")
        }
    }

    func testEmbeddedTracksHaveNoTimingControlOrOverlay() {
        var s = SubtitleTrackState()
        XCTAssertFalse(s.hasChoices)
        s.setEmbeddedTracks([embedded("en")])
        XCTAssertTrue(s.hasChoices)
        s.select(id: "en")
        XCTAssertFalse(s.canAdjustTiming)
        s.setOffset(ms: 1_000)
        XCTAssertEqual(s.offsetMs, 0)
        XCTAssertEqual(s.visibleCues(atPositionMs: 2_500), [], "the platform player draws embedded tracks")
    }

    func testExternalTrackOffsetShiftsCues() {
        var s = SubtitleTrackState()
        s.addExternal(external())
        XCTAssertEqual(s.selectedID, "ext")
        XCTAssertTrue(s.canAdjustTiming)
        XCTAssertEqual(s.visibleCues(atPositionMs: 2_500).map(\.text), ["Long", "B"])
        s.setOffset(ms: 1_000) // later
        XCTAssertEqual(s.visibleCues(atPositionMs: 2_500).map(\.text), ["Long"])
        XCTAssertEqual(s.visibleCues(atPositionMs: 3_500).map(\.text), ["Long", "B"])
        s.setOffset(ms: 1_049)
        XCTAssertEqual(s.offsetMs, 1_000, "rounded to the 100 ms step")
        s.setOffset(ms: -1_051)
        XCTAssertEqual(s.offsetMs, -1_100)
        s.setOffset(ms: 99_000)
        XCTAssertEqual(s.offsetMs, 30_000)
    }

    func testSelectionAndOffsetReset() {
        var s = SubtitleTrackState()
        s.setEmbeddedTracks([embedded("en"), embedded("fr")])
        s.addExternal(external())
        s.setOffset(ms: 500)
        s.select(id: "unknown")
        XCTAssertEqual(s.selectedID, "ext")
        XCTAssertEqual(s.offsetMs, 500)
        s.select(id: "fr")
        XCTAssertEqual(s.offsetMs, 0, "offset belongs to the previous track")
        s.select(id: nil)
        XCTAssertNil(s.selected)
    }

    func testNewEmbeddedTracksKeepExternalAndDropStaleSelection() {
        var s = SubtitleTrackState()
        s.setEmbeddedTracks([embedded("en")])
        s.addExternal(external())
        s.select(id: "en")
        s.setEmbeddedTracks([embedded("de")])
        XCTAssertEqual(s.tracks.map(\.id), ["de", "ext"])
        XCTAssertNil(s.selectedID, "the selected embedded track disappeared")
        s.setEmbeddedTracks([external("sneaky")])
        XCTAssertEqual(s.tracks.map(\.id), ["ext"], "only embedded tracks are accepted here")
        s.reset()
        XCTAssertTrue(s.tracks.isEmpty)
    }

    func testAddExternalReplacesSameID() {
        var s = SubtitleTrackState()
        s.addExternal(external())
        s.addExternal(SubtitleTrack(id: "ext", label: "Second", source: .external(list)))
        XCTAssertEqual(s.tracks.count, 1)
        XCTAssertEqual(s.selected?.label, "Second")
        s.addExternal(embedded("x"))
        XCTAssertEqual(s.tracks.count, 1, "embedded tracks cannot be added as imports")
    }
}
