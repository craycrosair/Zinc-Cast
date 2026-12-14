import Foundation
import XCTest
@testable import ZincCastKit

// Fakes proving the ports are implementable without Apple frameworks, and exercising the explicit-cancellation
// and receiver-authoritative contracts. These are NOT real receiver tests.

private final class FakeFetch: PlaylistFetchHandle, @unchecked Sendable {
    private let lock = NSLock()
    private var cancelled = false
    private var continuation: CheckedContinuation<PlaylistFetchResult, Error>?

    func progress() -> PlaylistFetchProgress {
        lock.withLock { PlaylistFetchProgress(stage: cancelled ? .done : .downloading, bytesReceived: 10) }
    }

    func cancel() {
        let waiting: CheckedContinuation<PlaylistFetchResult, Error>? = lock.withLock {
            cancelled = true
            defer { continuation = nil }
            return continuation
        }
        waiting?.resume(throwing: CoreFailure(code: "cancelled", message: "Download cancelled"))
    }

    var isCancelled: Bool { lock.withLock { cancelled } }

    func result() async throws -> PlaylistFetchResult {
        try await withCheckedThrowingContinuation { continuation in
            let alreadyCancelled: Bool = lock.withLock {
                if cancelled { return true }
                self.continuation = continuation
                return false
            }
            if alreadyCancelled {
                continuation.resume(throwing: CoreFailure(code: "cancelled", message: "Download cancelled"))
            }
        }
    }
}

private actor FakeCastSession: CastSession {
    nonisolated let receiver = ReceiverSummary(id: "tv", name: "Living room", protocolKind: .dlna)
    nonisolated let capabilities: ReceiverCapabilities = [.playPause, .seek, .volume]
    private(set) var sent: [RemoteCommand] = []
    private var tvVolume = 10
    private var ended = false
    private let statusPair = AsyncStream<ReceiverStatus>.makeStream()
    private let connectionPair = AsyncStream<RemoteConnection>.makeStream()

    func load(_ media: CastMedia, startPositionMs: Int64) async throws {}

    func send(_ command: RemoteCommand) async throws {
        guard !ended else { throw CoreFailure(code: "not_connected", message: "Not connected") }
        sent.append(command)
        if case let .setVolume(v) = command { tvVolume = v }
    }

    func requestStatus() async throws -> ReceiverStatus {
        ReceiverStatus(phase: .playing, positionMs: 1_000, durationMs: 60_000, volume: tvVolume)
    }

    /// Simulates the TV's own remote.
    func tvRemoteSetsVolume(_ v: Int) {
        tvVolume = v
        statusPair.continuation.yield(ReceiverStatus(phase: .playing, volume: v))
    }

    nonisolated func statusUpdates() -> AsyncStream<ReceiverStatus> { statusPair.stream }
    nonisolated func connectionUpdates() -> AsyncStream<RemoteConnection> { connectionPair.stream }

    func end() async {
        guard !ended else { return }
        ended = true
        statusPair.continuation.finish()
        connectionPair.continuation.finish()
    }
}

final class ServicePortsTests: XCTestCase {
    func testFetchStopsOnlyThroughExplicitCancel() async throws {
        let fetch = FakeFetch()
        let waiter = Task { try await fetch.result() }
        waiter.cancel() // Task cancellation alone does not stop the core operation …
        try await Task.sleep(nanoseconds: 20_000_000)
        XCTAssertFalse(fetch.isCancelled)
        fetch.cancel() // … the explicit handle does.
        do {
            _ = try await waiter.value
            XCTFail("expected cancellation")
        } catch let failure as CoreFailure {
            XCTAssertEqual(failure.code, "cancelled")
        }
        XCTAssertEqual(fetch.progress().stage, .done)
        fetch.cancel() // idempotent
    }

    func testExternalVolumeChangeIsShownAndNeverEchoed() async throws {
        let session = FakeCastSession()
        var state = RemoteSessionState(receiverName: session.receiver.name, protocolKind: .dlna,
                                       capabilities: session.capabilities)
        state.connectionChanged(.connected)
        _ = state.receiverReported(try await session.requestStatus(), nowMs: 0)
        XCTAssertEqual(state.displayVolume, 10)

        if let command = state.request(.setVolume(30), nowMs: 100) {
            try await session.send(command)
        }
        _ = state.receiverReported(try await session.requestStatus(), nowMs: 200)
        XCTAssertFalse(state.isPending(.volume))

        var updates = session.statusUpdates().makeAsyncIterator()
        await session.tvRemoteSetsVolume(55)
        let next = await updates.next()
        let report = try XCTUnwrap(next)
        let echoes = state.receiverReported(report, nowMs: 300)
        XCTAssertEqual(echoes, [])
        XCTAssertEqual(state.displayVolume, 55)
        let sent = await session.sent
        XCTAssertEqual(sent, [.setVolume(30)], "exactly one command: the user's")

        await session.end()
        await session.end()
        let afterEnd = await updates.next()
        XCTAssertNil(afterEnd, "stream finishes after end()")
        do {
            try await session.send(.play)
            XCTFail("expected not_connected")
        } catch let failure as CoreFailure {
            XCTAssertEqual(failure.code, "not_connected")
        }
    }

    func testCoreFailureCarriesOnlySafeFields() {
        let failure = CoreFailure(code: "invalid_endpoint", message: "This address is not on your home network.")
        XCTAssertEqual(failure, CoreFailure(code: "invalid_endpoint", message: "This address is not on your home network."))
    }
}
