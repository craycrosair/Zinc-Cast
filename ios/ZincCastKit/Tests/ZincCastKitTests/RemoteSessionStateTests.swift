import XCTest
@testable import ZincCastKit

final class RemoteSessionStateTests: XCTestCase {
    private let all: ReceiverCapabilities = [.playPause, .seek, .stop, .volume, .mute]

    private func connected(_ caps: ReceiverCapabilities? = nil, kind: CastProtocolKind = .dlna) -> RemoteSessionState {
        var s = RemoteSessionState(receiverName: "TV", protocolKind: kind, capabilities: caps ?? all)
        s.connectionChanged(.connected)
        return s
    }

    func testNothingIsSentBeforeConnected() {
        var s = RemoteSessionState(receiverName: "TV", protocolKind: .chromecast, capabilities: all)
        XCTAssertNil(s.request(.play, nowMs: 0))
        XCTAssertFalse(s.isPending(.playPause))
    }

    func testUnsupportedCommandsAreDroppedAndHidden() {
        var s = connected([.playPause])
        XCTAssertNil(s.request(.setVolume(10), nowMs: 0))
        XCTAssertNil(s.request(.setMuted(true), nowMs: 0))
        XCTAssertFalse(s.shows(.volume))
        XCTAssertFalse(s.shows(.mute))
        XCTAssertFalse(s.shows(.seek))
        XCTAssertTrue(s.shows(.playPause))
    }

    func testSeekShownOnlyWithKnownDuration() {
        var s = connected()
        XCTAssertFalse(s.shows(.seek))
        _ = s.receiverReported(ReceiverStatus(phase: .playing, positionMs: 0, durationMs: 60_000), nowMs: 0)
        XCTAssertTrue(s.shows(.seek))
    }

    func testReceiverReportsNeverProduceCommands() {
        var s = connected()
        for phase in [RemotePhase.playing, .paused, .stopped, .idle] {
            XCTAssertEqual(s.receiverReported(ReceiverStatus(phase: phase, positionMs: 5, volume: 40, muted: true), nowMs: 0), [])
        }
        XCTAssertTrue(s.pending.isEmpty)
    }

    func testPendingUntilConfirmedByReceiver() {
        var s = connected()
        XCTAssertEqual(s.request(.pause, nowMs: 0), .pause)
        XCTAssertTrue(s.isPending(.playPause))
        _ = s.receiverReported(ReceiverStatus(phase: .playing), nowMs: 500)
        XCTAssertTrue(s.isPending(.playPause), "a report that does not confirm leaves it pending")
        _ = s.receiverReported(ReceiverStatus(phase: .paused), nowMs: 900)
        XCTAssertFalse(s.isPending(.playPause))
    }

    func testVolumeDragIsCoalescedToOneInFlightCommand() {
        var s = connected()
        _ = s.receiverReported(ReceiverStatus(phase: .playing, volume: 20), nowMs: 0)
        XCTAssertEqual(s.request(.setVolume(25), nowMs: 10), .setVolume(25))
        XCTAssertNil(s.request(.setVolume(30), nowMs: 20))
        XCTAssertNil(s.request(.setVolume(35), nowMs: 30))
        XCTAssertEqual(s.displayVolume, 25, "pending target shown with an indicator")
        XCTAssertEqual(s.receiverReported(ReceiverStatus(phase: .playing, volume: 25), nowMs: 200), [.setVolume(35)],
                       "only the latest queued value is sent")
        XCTAssertEqual(s.displayVolume, 35)
        XCTAssertEqual(s.receiverReported(ReceiverStatus(phase: .playing, volume: 35), nowMs: 400), [])
        XCTAssertEqual(s.displayVolume, 35)
        XCTAssertFalse(s.isPending(.volume))
    }

    func testStaleReportNeverDropsTheLatestIntent() {
        // Review finding 1: Pause in flight, Play queued, a report from before the pause says "playing".
        var s = connected()
        _ = s.receiverReported(ReceiverStatus(phase: .playing), nowMs: 0)
        XCTAssertEqual(s.request(.pause, nowMs: 10), .pause)
        XCTAssertNil(s.request(.play, nowMs: 20))
        XCTAssertEqual(s.receiverReported(ReceiverStatus(phase: .playing), nowMs: 30), [])
        XCTAssertTrue(s.isPending(.playPause), "the stale report does not resolve the in-flight pause")
        XCTAssertEqual(s.queued[.playPause], .play, "the queued play survives")
        XCTAssertEqual(s.receiverReported(ReceiverStatus(phase: .paused), nowMs: 400), [.play],
                       "once the pause is confirmed the user's last intent is sent")
    }

    func testQueuedValueIsSentEvenIfAReportAlreadyShowsIt() {
        // Pending 25, queued 50, the TV remote set 50 meanwhile: 50 is still sent (idempotent, and the report
        // could be stale), but only after the in-flight command resolves.
        var s = connected()
        _ = s.request(.setVolume(25), nowMs: 0)
        _ = s.request(.setVolume(50), nowMs: 1)
        XCTAssertEqual(s.receiverReported(ReceiverStatus(phase: .playing, volume: 50), nowMs: 100), [])
        XCTAssertTrue(s.isPending(.volume))
        XCTAssertEqual(s.commandAcknowledged(.volume, nowMs: 150), [.setVolume(50)])
    }

    func testAcknowledgementFreesControlAndKeepsTargetUntilNextReport() {
        var s = connected()
        _ = s.receiverReported(ReceiverStatus(phase: .playing, volume: 20), nowMs: 0)
        XCTAssertEqual(s.request(.setVolume(40), nowMs: 10), .setVolume(40))
        XCTAssertEqual(s.commandAcknowledged(.volume, nowMs: 50), [])
        XCTAssertFalse(s.isPending(.volume), "acknowledged: no pending indicator")
        XCTAssertEqual(s.displayVolume, 40, "target shown until the receiver reports")
        XCTAssertEqual(s.request(.setVolume(45), nowMs: 60), .setVolume(45), "control is free again")
        XCTAssertEqual(s.commandAcknowledged(.volume, nowMs: 70), [])
        XCTAssertEqual(s.commandAcknowledged(.volume, nowMs: 71), [], "duplicate ack ignored")
        _ = s.receiverReported(ReceiverStatus(phase: .playing, volume: 44), nowMs: 500)
        XCTAssertEqual(s.displayVolume, 44, "the receiver's value wins (e.g. it clamped)")
        XCTAssertTrue(s.pending.isEmpty)
    }

    func testAcknowledgedTargetExpiresSilently() {
        var s = connected()
        _ = s.request(.setMuted(true), nowMs: 0)
        _ = s.commandAcknowledged(.mute, nowMs: 10)
        XCTAssertEqual(s.tick(nowMs: 5_000), [])
        XCTAssertNil(s.lastIssue, "an acknowledged command is not a timeout")
        XCTAssertTrue(s.pending.isEmpty)
        XCTAssertEqual(s.commandFailed(.mute, detail: "late", nowMs: 5_001), [])
    }

    func testPollingIsFastWhileConfirming() {
        var s = connected()
        _ = s.receiverReported(ReceiverStatus(phase: .paused), nowMs: 0)
        XCTAssertEqual(s.pollIntervalMs(isObserved: true), RemoteSessionState.pausedPollMs)
        _ = s.request(.play, nowMs: 10)
        XCTAssertEqual(s.pollIntervalMs(isObserved: true), RemoteSessionState.confirmingPollMs)
        XCTAssertLessThan(RemoteSessionState.confirmingPollMs * 2, RemoteSessionState.commandTimeoutMs)
    }

    func testExternalChangeWinsOverStaleDisplay() {
        var s = connected()
        _ = s.receiverReported(ReceiverStatus(phase: .playing, volume: 20, muted: false), nowMs: 0)
        _ = s.receiverReported(ReceiverStatus(phase: .paused, volume: 70, muted: true), nowMs: 1_000)
        XCTAssertEqual(s.displayVolume, 70)
        XCTAssertEqual(s.displayMuted, true)
        XCTAssertEqual(s.status?.phase, .paused)
    }

    func testTimeoutReleasesQueuedCommandAndRecordsIssue() {
        var s = connected()
        _ = s.request(.setMuted(true), nowMs: 0)
        _ = s.request(.setMuted(false), nowMs: 100)
        XCTAssertEqual(s.tick(nowMs: 4_999), [])
        XCTAssertEqual(s.tick(nowMs: 5_000), [.setMuted(false)])
        XCTAssertEqual(s.lastIssue, .timedOut(.mute))
        XCTAssertEqual(s.request(.play, nowMs: 5_001), .play)
        XCTAssertNil(s.lastIssue, "a new command clears the old issue")
    }

    func testCommandFailure() {
        var s = connected()
        _ = s.request(.seek(toMs: 10_000), nowMs: 0)
        XCTAssertEqual(s.commandFailed(.seek, detail: "UPnP 711", nowMs: 10), [])
        XCTAssertEqual(s.lastIssue, .failed(.seek, detail: "UPnP 711"))
        XCTAssertFalse(s.isPending(.seek))
        XCTAssertEqual(s.commandFailed(.seek, detail: "late", nowMs: 20), [], "unknown failure ignored")
        XCTAssertEqual(s.lastIssue, .failed(.seek, detail: "UPnP 711"))
    }

    func testSeekConfirmationAndDisplayedPosition() {
        var s = connected()
        _ = s.receiverReported(ReceiverStatus(phase: .playing, positionMs: 1_000, durationMs: 60_000), nowMs: 0)
        XCTAssertEqual(s.displayPositionMs(nowMs: 2_000), 3_000, "advances while playing")
        XCTAssertEqual(s.displayPositionMs(nowMs: 100_000), 60_000, "capped at the duration")
        _ = s.request(.seek(toMs: 30_000), nowMs: 2_000)
        XCTAssertEqual(s.displayPositionMs(nowMs: 2_500), 30_000)
        _ = s.receiverReported(ReceiverStatus(phase: .playing, positionMs: 3_200, durationMs: 60_000), nowMs: 2_600)
        XCTAssertTrue(s.isPending(.seek), "old position does not confirm")
        _ = s.receiverReported(ReceiverStatus(phase: .playing, positionMs: 31_500, durationMs: 60_000), nowMs: 3_000)
        XCTAssertFalse(s.isPending(.seek))
        _ = s.receiverReported(ReceiverStatus(phase: .paused, positionMs: 31_500, durationMs: 60_000), nowMs: 4_000)
        XCTAssertEqual(s.displayPositionMs(nowMs: 9_000), 31_500, "frozen while paused")
    }

    func testUnknownFieldsStayUnknown() {
        var s = connected()
        XCTAssertNil(s.displayPositionMs(nowMs: 0))
        _ = s.receiverReported(ReceiverStatus(phase: .playing), nowMs: 0)
        XCTAssertNil(s.displayVolume)
        XCTAssertNil(s.displayMuted)
        XCTAssertNil(s.displayPositionMs(nowMs: 10))
        XCTAssertEqual(ReceiverStatus(phase: .idle, volume: 140).volume, 100)
    }

    func testDisconnectClearsPendingAndQueued() {
        var s = connected()
        _ = s.request(.setVolume(5), nowMs: 0)
        _ = s.request(.setVolume(6), nowMs: 1)
        s.connectionChanged(.lost(reason: "Wi-Fi off"))
        XCTAssertTrue(s.pending.isEmpty)
        XCTAssertTrue(s.queued.isEmpty)
        XCTAssertNil(s.request(.play, nowMs: 2))
        XCTAssertNil(s.pollIntervalMs(isObserved: true))
    }

    func testCapabilityRemovalDropsCommands() {
        var s = connected()
        _ = s.request(.setVolume(5), nowMs: 0)
        _ = s.request(.setVolume(6), nowMs: 1)
        s.removeCapabilities(.volume)
        XCTAssertFalse(s.isPending(.volume))
        XCTAssertFalse(s.shows(.volume))
        XCTAssertEqual(s.tick(nowMs: 10_000), [])
    }

    func testAdaptivePolling() {
        var s = connected()
        XCTAssertNil(s.pollIntervalMs(isObserved: false), "no polling when nobody is looking")
        XCTAssertEqual(s.pollIntervalMs(isObserved: true), RemoteSessionState.pausedPollMs)
        _ = s.receiverReported(ReceiverStatus(phase: .playing), nowMs: 0)
        XCTAssertEqual(s.pollIntervalMs(isObserved: true), RemoteSessionState.playingPollMs)
        var eventing = connected(all.union(.events))
        _ = eventing.receiverReported(ReceiverStatus(phase: .playing), nowMs: 0)
        XCTAssertEqual(eventing.pollIntervalMs(isObserved: true), RemoteSessionState.eventSafetyPollMs)
    }

    func testStaleness() {
        var s = connected()
        XCTAssertFalse(s.isStale(nowMs: 1_000_000), "no report yet is 'unknown', not stale")
        _ = s.receiverReported(ReceiverStatus(phase: .playing), nowMs: 0)
        XCTAssertFalse(s.isStale(nowMs: 15_000))
        XCTAssertTrue(s.isStale(nowMs: 15_001))
        s.connectionChanged(.reconnecting)
        XCTAssertFalse(s.isStale(nowMs: 99_000), "reconnecting has its own indicator")
    }

    func testIndependentControlsRunInParallel() {
        var s = connected()
        XCTAssertEqual(s.request(.pause, nowMs: 0), .pause)
        XCTAssertEqual(s.request(.setVolume(10), nowMs: 0), .setVolume(10))
        XCTAssertEqual(s.request(.seek(toMs: 5), nowMs: 0), .seek(toMs: 5))
        XCTAssertEqual(s.pending.count, 3)
    }
}
