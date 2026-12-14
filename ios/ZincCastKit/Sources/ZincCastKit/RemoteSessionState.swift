import Foundation

/// Casting protocol of the connected receiver. AirPlay is intentionally absent.
public enum CastProtocolKind: String, Codable, Sendable {
    case chromecast
    case dlna
}

/// What the connected receiver can actually do. Controls without a capability are hidden, never faked.
public struct ReceiverCapabilities: OptionSet, Hashable, Sendable {
    public let rawValue: Int
    public init(rawValue: Int) { self.rawValue = rawValue }

    public static let playPause = ReceiverCapabilities(rawValue: 1 << 0)
    public static let seek = ReceiverCapabilities(rawValue: 1 << 1)
    public static let stop = ReceiverCapabilities(rawValue: 1 << 2)
    public static let volume = ReceiverCapabilities(rawValue: 1 << 3)
    public static let mute = ReceiverCapabilities(rawValue: 1 << 4)
    /// The receiver pushes state changes (Cast status listener, DLNA GENA). Without it the app polls.
    public static let events = ReceiverCapabilities(rawValue: 1 << 5)
}

/// Receiver-side playback phase, as reported by the receiver.
public enum RemotePhase: Equatable, Sendable {
    case idle
    case loading
    case playing
    case paused
    case stopped
    case unknown
}

/// One status report from the receiver. Fields the receiver did not report are nil and stay unknown in the UI.
/// (DLNA: the Rust `PlaybackStatus` has no volume/mute; the adapter fills `volume` from `ZincEngine.volume()`
/// when the receiver has RenderingControl, otherwise leaves it nil.)
public struct ReceiverStatus: Equatable, Sendable {
    public var phase: RemotePhase
    public var positionMs: Int64?
    public var durationMs: Int64?
    /// 0...100.
    public var volume: Int?
    public var muted: Bool?

    public init(phase: RemotePhase, positionMs: Int64? = nil, durationMs: Int64? = nil, volume: Int? = nil, muted: Bool? = nil) {
        self.phase = phase
        self.positionMs = positionMs
        self.durationMs = durationMs
        self.volume = volume.map { min(max($0, 0), 100) }
        self.muted = muted
    }
}

public enum RemoteConnection: Equatable, Sendable {
    case disconnected
    case connecting
    case connected
    case reconnecting
    /// The session ended unexpectedly (receiver gone, network lost).
    case lost(reason: String)
}

/// A user intent sent to the receiver.
public enum RemoteCommand: Equatable, Sendable {
    case play
    case pause
    case seek(toMs: Int64)
    case setVolume(Int)
    case setMuted(Bool)
    case stop

    /// Commands of the same control replace each other; different controls run independently.
    public var control: RemoteControl {
        switch self {
        case .play, .pause: .playPause
        case .seek: .seek
        case .setVolume: .volume
        case .setMuted: .mute
        case .stop: .stop
        }
    }

    var requiredCapability: ReceiverCapabilities {
        switch control {
        case .playPause: .playPause
        case .seek: .seek
        case .volume: .volume
        case .mute: .mute
        case .stop: .stop
        }
    }
}

public enum RemoteControl: Hashable, Sendable, CaseIterable {
    case playPause
    case seek
    case volume
    case mute
    case stop
}

/// Why a command did not take effect.
public enum RemoteCommandIssue: Equatable, Sendable {
    /// Neither an acknowledgement nor a confirming report arrived in time.
    case timedOut(RemoteControl)
    /// The protocol layer reported an error.
    case failed(RemoteControl, detail: String)
}

/// Receiver-authoritative remote session state shared by the Chromecast and DLNA adapters.
///
/// Rules:
/// - Only the receiver's reports change `status`. A user command is *in flight* until the protocol layer
///   acknowledges it (`commandAcknowledged`), a report confirms it, it fails or it times out. While in flight
///   the UI shows its target with a pending indicator, never as confirmed state.
/// - After an acknowledgement the target is still displayed until the next report arrives; that report wins
///   whatever it says (the receiver is authoritative, e.g. it clamped the volume).
/// - Incoming reports never produce commands (no echo loops). The only commands returned are user intents.
/// - One command per control is in flight; newer intents for that control wait and are coalesced to the latest
///   value, which is always sent once the control is free (never skipped against a possibly stale report).
/// - Capabilities gate every command; unsupported commands are dropped.
public struct RemoteSessionState: Equatable, Sendable {
    /// An in-flight command expires after this long without acknowledgement or confirmation.
    public static let commandTimeoutMs: Int64 = 5_000
    /// A seek is confirmed when the reported position is this close to the target.
    public static let seekToleranceMs: Int64 = 3_000
    /// Polling intervals when the receiver has no events.
    public static let playingPollMs: Int64 = 2_000
    public static let pausedPollMs: Int64 = 5_000
    /// Poll interval while a command awaits confirmation (well inside `commandTimeoutMs`).
    public static let confirmingPollMs: Int64 = 1_000
    /// With events, a slow safety poll still runs while observed.
    public static let eventSafetyPollMs: Int64 = 15_000

    public struct Pending: Equatable, Sendable {
        public var command: RemoteCommand
        public var issuedAtMs: Int64
        /// The protocol layer reported success; waiting only for the next report to replace the display.
        public var acknowledged: Bool
    }

    public let receiverName: String
    public let protocolKind: CastProtocolKind
    public private(set) var capabilities: ReceiverCapabilities
    public private(set) var connection: RemoteConnection = .connecting
    public private(set) var status: ReceiverStatus?
    public private(set) var statusReceivedAtMs: Int64?
    public private(set) var pending: [RemoteControl: Pending] = [:]
    public private(set) var queued: [RemoteControl: RemoteCommand] = [:]
    public private(set) var lastIssue: RemoteCommandIssue?

    public init(receiverName: String, protocolKind: CastProtocolKind, capabilities: ReceiverCapabilities) {
        self.receiverName = receiverName
        self.protocolKind = protocolKind
        self.capabilities = capabilities
    }

    // MARK: Inputs

    /// A user intent. Returns the command to send now, or nil (unsupported, not connected, or queued behind
    /// the same control's unacknowledged command).
    public mutating func request(_ command: RemoteCommand, nowMs: Int64) -> RemoteCommand? {
        guard connection == .connected, capabilities.contains(command.requiredCapability) else { return nil }
        let control = command.control
        if let current = pending[control], !current.acknowledged {
            queued[control] = command
            return nil
        }
        queued[control] = nil
        pending[control] = Pending(command: command, issuedAtMs: nowMs, acknowledged: false)
        lastIssue = nil
        return command
    }

    /// The protocol layer reported that the command for `control` succeeded (DLNA SOAP response, Cast request
    /// completion). Frees the control and returns a queued intent to send, if any.
    public mutating func commandAcknowledged(_ control: RemoteControl, nowMs: Int64) -> [RemoteCommand] {
        guard var entry = pending[control], !entry.acknowledged else { return [] }
        entry.acknowledged = true
        pending[control] = entry
        return sendQueued(for: [control], nowMs: nowMs)
    }

    /// A status report from the receiver. Resolves in-flight commands it confirms, ends the display of
    /// acknowledged targets, and returns queued intents that may now be sent.
    public mutating func receiverReported(_ report: ReceiverStatus, nowMs: Int64) -> [RemoteCommand] {
        status = report
        statusReceivedAtMs = nowMs
        var released: [RemoteControl] = []
        for (control, entry) in pending {
            if entry.acknowledged {
                pending[control] = nil
            } else if Self.confirms(report, entry.command) {
                pending[control] = nil
                released.append(control)
            }
        }
        return sendQueued(for: released, nowMs: nowMs)
    }

    /// The protocol layer reported that a command failed. Returns a queued intent for that control, if any.
    public mutating func commandFailed(_ control: RemoteControl, detail: String, nowMs: Int64) -> [RemoteCommand] {
        guard let entry = pending[control], !entry.acknowledged else { return [] }
        pending[control] = nil
        lastIssue = .failed(control, detail: detail)
        return sendQueued(for: [control], nowMs: nowMs)
    }

    /// Expires stale entries: unacknowledged commands time out (recorded as an issue); acknowledged targets
    /// that no report replaced are dropped silently. Call on every poll/tick.
    public mutating func tick(nowMs: Int64) -> [RemoteCommand] {
        var expired: [RemoteControl] = []
        for (control, entry) in pending where nowMs - entry.issuedAtMs >= Self.commandTimeoutMs {
            pending[control] = nil
            if !entry.acknowledged { expired.append(control) }
        }
        if let first = RemoteControl.allCases.first(where: expired.contains) {
            lastIssue = .timedOut(first)
        }
        return sendQueued(for: expired, nowMs: nowMs)
    }

    public mutating func connectionChanged(_ newValue: RemoteConnection) {
        connection = newValue
        if newValue != .connected {
            pending.removeAll()
            queued.removeAll()
        }
    }

    /// A capability turned out to be unavailable at runtime (e.g. repeated DLNA RenderingControl faults).
    public mutating func removeCapabilities(_ removed: ReceiverCapabilities) {
        capabilities.subtract(removed)
        for control in RemoteControl.allCases {
            if let command = pending[control]?.command ?? queued[control],
               !capabilities.contains(command.requiredCapability) {
                pending[control] = nil
                queued[control] = nil
            }
        }
    }

    // MARK: Outputs

    /// Whether a control should be shown at all.
    public func shows(_ control: RemoteControl) -> Bool {
        switch control {
        case .playPause: capabilities.contains(.playPause)
        case .seek: capabilities.contains(.seek) && (status?.durationMs ?? 0) > 0
        case .volume: capabilities.contains(.volume)
        case .mute: capabilities.contains(.mute)
        case .stop: capabilities.contains(.stop)
        }
    }

    /// True while a command for `control` is in flight (not yet acknowledged or confirmed).
    public func isPending(_ control: RemoteControl) -> Bool {
        guard let entry = pending[control] else { return false }
        return !entry.acknowledged
    }

    /// Position to display: a pending seek target, else the last report advanced by elapsed time while
    /// playing (capped at the duration). Nil when the receiver never reported one.
    public func displayPositionMs(nowMs: Int64) -> Int64? {
        if case let .seek(target)? = pending[.seek]?.command { return target }
        guard let status, let position = status.positionMs, let receivedAt = statusReceivedAtMs else { return nil }
        guard status.phase == .playing else { return position }
        let estimate = position + max(nowMs - receivedAt, 0)
        if let duration = status.durationMs, duration > 0 { return min(estimate, duration) }
        return estimate
    }

    /// The receiver's volume, or the pending target. Nil when unknown.
    public var displayVolume: Int? {
        if case let .setVolume(target)? = pending[.volume]?.command { return target }
        return status?.volume
    }

    /// The receiver's mute state, or the pending target. Nil when unknown.
    public var displayMuted: Bool? {
        if case let .setMuted(target)? = pending[.mute]?.command { return target }
        return status?.muted
    }

    /// How long to wait before the next status poll; nil means do not poll (not observed, or not connected).
    public func pollIntervalMs(isObserved: Bool) -> Int64? {
        guard isObserved, connection == .connected else { return nil }
        if !pending.isEmpty { return Self.confirmingPollMs }
        if capabilities.contains(.events) { return Self.eventSafetyPollMs }
        return status?.phase == .playing || status?.phase == .loading ? Self.playingPollMs : Self.pausedPollMs
    }

    /// True when connected but no report arrived for three regular poll intervals: the UI marks it stale.
    public func isStale(nowMs: Int64) -> Bool {
        guard connection == .connected else { return false }
        guard let receivedAt = statusReceivedAtMs else { return false }
        let interval = capabilities.contains(.events) ? Self.eventSafetyPollMs : Self.pausedPollMs
        return nowMs - receivedAt > interval * 3
    }

    // MARK: Private

    private mutating func sendQueued(for controls: [RemoteControl], nowMs: Int64) -> [RemoteCommand] {
        var out: [RemoteCommand] = []
        for control in controls {
            guard let next = queued.removeValue(forKey: control),
                  connection == .connected,
                  capabilities.contains(next.requiredCapability) else { continue }
            pending[control] = Pending(command: next, issuedAtMs: nowMs, acknowledged: false)
            out.append(next)
        }
        return out
    }

    static func confirms(_ report: ReceiverStatus, _ command: RemoteCommand) -> Bool {
        switch command {
        case .play: [.playing, .loading].contains(report.phase)
        case .pause: report.phase == .paused
        case .stop: [.stopped, .idle].contains(report.phase)
        case let .seek(target):
            report.positionMs.map { abs($0 - target) <= seekToleranceMs } ?? false
        case let .setVolume(target): report.volume == target
        case let .setMuted(target): report.muted == target
        }
    }
}
