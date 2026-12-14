import Foundation
import XCTest
@testable import ZincCastKit

final class PlayerStateTests: XCTestCase {
    private let video = MediaItem(id: "v1", kind: .video, title: "Clip", source: .remote(url: URL(string: "https://e.example/c.mp4")!))
    private let date = Date(timeIntervalSince1970: 0)

    private func playing(durationMs: Int64? = 100_000) -> PlayerState {
        var s = PlayerState()
        s.reduce(.load(item: video, resume: nil))
        s.reduce(.ready(durationMs: durationMs))
        return s
    }

    func testLoadThenReadyAutoplays() {
        var s = PlayerState()
        XCTAssertEqual(s.reduce(.load(item: video, resume: nil)), [])
        XCTAssertEqual(s.phase, .loading)
        XCTAssertEqual(s.reduce(.ready(durationMs: 100_000)), [.play])
        XCTAssertEqual(s.phase, .playing)
        XCTAssertTrue(s.isSeekable)
    }

    func testResumeSeeksBeforePlayingOnlyForSameItem() {
        var s = PlayerState()
        let resume = ResumePoint(itemID: "v1", positionMs: 40_000, durationMs: 100_000, updatedAt: date)
        s.reduce(.load(item: video, resume: resume))
        XCTAssertEqual(s.reduce(.ready(durationMs: 100_000)), [.seek(toMs: 40_000), .play])
        XCTAssertEqual(s.displayPositionMs, 40_000)

        var other = PlayerState()
        let foreign = ResumePoint(itemID: "x", positionMs: 40_000, durationMs: 100_000, updatedAt: date)
        other.reduce(.load(item: video, resume: foreign))
        XCTAssertEqual(other.reduce(.ready(durationMs: 100_000)), [.play])

        var finished = PlayerState()
        let done = ResumePoint(itemID: "v1", positionMs: 99_000, durationMs: 100_000, updatedAt: date)
        finished.reduce(.load(item: video, resume: done))
        XCTAssertEqual(finished.reduce(.ready(durationMs: 100_000)), [.play], "finished items start over")
    }

    func testUnknownDurationIsNotSeekable() {
        var s = playing(durationMs: nil)
        XCTAssertFalse(s.isSeekable)
        XCTAssertEqual(s.reduce(.seek(toMs: 5_000)), [])
        XCTAssertEqual(s.reduce(.markLoopPoint), [])
    }

    func testPauseAndToggle() {
        var s = playing()
        XCTAssertEqual(s.reduce(.pause), [.pause])
        XCTAssertEqual(s.phase, .paused)
        XCTAssertEqual(s.reduce(.pause), [])
        XCTAssertEqual(s.reduce(.togglePlayPause), [.play])
        XCTAssertEqual(s.reduce(.togglePlayPause), [.pause])
    }

    func testPauseWhileLoadingStartsPaused() {
        var s = PlayerState()
        s.reduce(.load(item: video, resume: nil))
        s.reduce(.pause)
        XCTAssertEqual(s.reduce(.ready(durationMs: 1_000)), [.pause])
        XCTAssertEqual(s.phase, .paused)
    }

    func testSeekIsClampedAndStaleProgressIgnored() {
        var s = playing()
        XCTAssertEqual(s.reduce(.seek(toMs: 250_000)), [.seek(toMs: 100_000)])
        XCTAssertEqual(s.reduce(.seek(toMs: -5)), [.seek(toMs: 0)])
        XCTAssertEqual(s.reduce(.seek(toMs: 60_000)), [.seek(toMs: 60_000)])
        s.reduce(.progress(positionMs: 3_000, bufferingNow: false))
        XCTAssertEqual(s.displayPositionMs, 60_000, "stale report while seeking is ignored")
        s.reduce(.seekCompleted(targetMs: 60_000, positionMs: 60_010, finished: true))
        XCTAssertNil(s.pendingSeekMs)
        XCTAssertEqual(s.positionMs, 60_010)
        XCTAssertEqual(s.reduce(.seekBy(deltaMs: 10_000)), [.seek(toMs: 70_010)])
        XCTAssertEqual(s.reduce(.seekBy(deltaMs: -10_000)), [.seek(toMs: 60_010)], "relative to the pending target")
    }

    func testBufferingFlag() {
        var s = playing()
        s.reduce(.progress(positionMs: 1_000, bufferingNow: true))
        XCTAssertTrue(s.isBuffering)
        s.reduce(.progress(positionMs: 1_500, bufferingNow: false))
        XCTAssertFalse(s.isBuffering)
        XCTAssertEqual(s.positionMs, 1_500)
    }

    func testEndedThenPlayRestartsFromZero() {
        var s = playing()
        s.reduce(.ended)
        XCTAssertEqual(s.phase, .ended)
        XCTAssertEqual(s.positionMs, 100_000)
        XCTAssertEqual(s.reduce(.play), [.seek(toMs: 0), .play])
        XCTAssertEqual(s.phase, .playing)
    }

    func testSeekAfterEndedPausesAtTarget() {
        var s = playing()
        s.reduce(.ended)
        XCTAssertEqual(s.reduce(.seek(toMs: 30_000)), [.seek(toMs: 30_000)])
        s.reduce(.seekCompleted(targetMs: 30_000, positionMs: 30_000, finished: true))
        XCTAssertEqual(s.phase, .paused)
    }

    func testRateSnapsToSupportedValues() {
        var s = playing()
        XCTAssertEqual(s.reduce(.setRate(1.6)), [.setRate(1.5)])
        XCTAssertEqual(s.reduce(.setRate(1.5)), [], "no change, no command")
        XCTAssertEqual(s.reduce(.setRate(9)), [.setRate(2.0)])
        XCTAssertEqual(s.reduce(.setRate(0.1)), [.setRate(0.5)])
        var idle = PlayerState()
        XCTAssertEqual(idle.reduce(.setRate(2.0)), [], "nothing to command without an item")
        XCTAssertEqual(idle.rate, 2.0)
    }

    func testLoadResetsViewSettings() {
        var s = playing()
        s.reduce(.setRate(2.0))
        s.reduce(.setZoom(1.5))
        s.reduce(.load(item: video, resume: nil))
        XCTAssertEqual(s.rate, 1.0)
        XCTAssertEqual(s.zoom, 1.0)
    }

    func testAspectAndZoom() {
        var s = playing()
        s.reduce(.setAspect(.fill))
        XCTAssertEqual(s.aspect, .fill)
        s.reduce(.setZoom(5))
        XCTAssertEqual(s.zoom, 2.0)
        s.reduce(.setZoom(0.2))
        XCTAssertEqual(s.zoom, 1.0)
    }

    func testABLoop() {
        var s = playing()
        s.reduce(.progress(positionMs: 10_000, bufferingNow: false))
        s.reduce(.markLoopPoint)
        XCTAssertEqual(s.loop, .aMarked(aMs: 10_000))
        s.reduce(.progress(positionMs: 10_500, bufferingNow: false))
        s.reduce(.markLoopPoint)
        XCTAssertEqual(s.loop, .aMarked(aMs: 10_500), "too short: B becomes the new A")
        s.reduce(.progress(positionMs: 20_000, bufferingNow: false))
        s.reduce(.markLoopPoint)
        XCTAssertEqual(s.loop, .active(aMs: 10_500, bMs: 20_000))
        XCTAssertEqual(s.reduce(.progress(positionMs: 20_100, bufferingNow: false)), [.seek(toMs: 10_500)])
        XCTAssertEqual(s.reduce(.progress(positionMs: 20_300, bufferingNow: false)), [], "no repeated seek while pending")
        s.reduce(.seekCompleted(targetMs: 10_500, positionMs: 10_500, finished: true))
        s.reduce(.markLoopPoint)
        XCTAssertEqual(s.loop, .aMarked(aMs: 10_500), "marking again starts a new loop")
        s.reduce(.clearLoop)
        XCTAssertEqual(s.loop, .off)
    }

    func testLoopCatchesEndOfMedia() {
        var s = playing()
        s.reduce(.progress(positionMs: 90_000, bufferingNow: false))
        s.reduce(.markLoopPoint)
        s.reduce(.progress(positionMs: 100_000, bufferingNow: false))
        s.reduce(.markLoopPoint)
        s.reduce(.seekCompleted(targetMs: 90_000, positionMs: 90_000, finished: true))
        XCTAssertEqual(s.reduce(.ended), [.seek(toMs: 90_000), .play])
        XCTAssertNotEqual(s.phase, .ended)
    }

    func testFailureStopsEverything() {
        var s = playing()
        s.reduce(.seek(toMs: 50_000))
        s.reduce(.failed(.unsupportedFormat(detail: "mkv")))
        XCTAssertEqual(s.phase, .failed(.unsupportedFormat(detail: "mkv")))
        XCTAssertNil(s.pendingSeekMs)
        XCTAssertEqual(s.reduce(.play), [])
        XCTAssertEqual(s.reduce(.seek(toMs: 1)), [])
    }

    func testEventsWithoutItemAreIgnored() {
        var s = PlayerState()
        XCTAssertEqual(s.reduce(.ready(durationMs: 5)), [])
        XCTAssertEqual(s.reduce(.play), [])
        XCTAssertEqual(s.reduce(.ended), [])
        XCTAssertEqual(s.reduce(.failed(.fileMissing)), [])
        XCTAssertEqual(s.phase, .idle)
    }

    func testResumePointToRecord() {
        var loading = PlayerState()
        loading.reduce(.load(item: video, resume: nil))
        XCTAssertNil(loading.resumePointToRecord(now: date), "nothing recorded while loading")

        var s = playing()
        let early = s.resumePointToRecord(now: date)
        XCTAssertEqual(early?.positionMs, 0)
        XCTAssertNil(early?.resumePositionMs, "too early: recorded as recent, not resumable")
        s.reduce(.progress(positionMs: 42_000, bufferingNow: false))
        XCTAssertEqual(s.resumePointToRecord(now: date), ResumePoint(itemID: "v1", positionMs: 42_000, durationMs: 100_000, updatedAt: date))
        s.reduce(.ended)
        let finished = s.resumePointToRecord(now: date)
        XCTAssertEqual(finished?.itemID, "v1")
        XCTAssertNil(finished?.resumePositionMs, "finished: not resumable")
        s.reduce(.failed(.fileMissing))
        XCTAssertNil(s.resumePointToRecord(now: date))
        s.reduce(.unload)
        XCTAssertNil(s.resumePointToRecord(now: date))
        XCTAssertEqual(s.phase, .idle)
    }

    func testFinishingClearsAnOldResumePosition() {
        // Review finding 4: watched to 50 % earlier, then to the end.
        var history = ResumeHistory()
        history.record(ResumePoint(itemID: "v1", positionMs: 50_000, durationMs: 100_000, updatedAt: date))
        var s = playing()
        s.reduce(.ended)
        if let point = s.resumePointToRecord(now: date.addingTimeInterval(60)) { history.record(point) }
        XCTAssertNil(history.resumePositionMs(for: "v1"))
        XCTAssertEqual(history.recentItemIDs(limit: 1), ["v1"])

        var unknownLength = playing(durationMs: nil)
        unknownLength.reduce(.progress(positionMs: 70_000, bufferingNow: false))
        unknownLength.reduce(.ended)
        XCTAssertNil(unknownLength.resumePointToRecord(now: date)?.resumePositionMs)
    }

    func testInterruptedSeekDoesNotClearANewerSeek() {
        // Review finding 3: double-tap +10 s twice; AVPlayer completes the first seek with finished == false.
        var s = playing()
        s.reduce(.progress(positionMs: 20_000, bufferingNow: false))
        XCTAssertEqual(s.reduce(.seekBy(deltaMs: 10_000)), [.seek(toMs: 30_000)])
        XCTAssertEqual(s.reduce(.seekBy(deltaMs: 10_000)), [.seek(toMs: 40_000)])
        s.reduce(.seekCompleted(targetMs: 30_000, positionMs: 21_000, finished: false))
        XCTAssertEqual(s.pendingSeekMs, 40_000)
        s.reduce(.seekCompleted(targetMs: 30_000, positionMs: 30_000, finished: true))
        XCTAssertEqual(s.pendingSeekMs, 40_000, "an older target's completion is ignored")
        s.reduce(.progress(positionMs: 20_500, bufferingNow: false))
        XCTAssertEqual(s.displayPositionMs, 40_000, "no snap back")
        s.reduce(.seekCompleted(targetMs: 40_000, positionMs: 40_000, finished: true))
        XCTAssertNil(s.pendingSeekMs)
        XCTAssertEqual(s.positionMs, 40_000)
    }
}
