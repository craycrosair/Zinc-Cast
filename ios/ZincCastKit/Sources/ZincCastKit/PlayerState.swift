import Foundation

/// Why playback failed, in terms the UI can explain.
public enum PlayerFailure: Equatable, Sendable {
    /// The file is gone or its access grant expired.
    case fileMissing
    /// The platform player cannot play this container or codec (no transcoding is attempted).
    case unsupportedFormat(detail: String)
    /// A network stream could not be loaded.
    case network(detail: String)
    case other(detail: String)
}

/// The player's lifecycle phase.
public enum PlaybackPhase: Equatable, Sendable {
    case idle
    case loading
    case playing
    case paused
    case ended
    case failed(PlayerFailure)
}

/// How the picture fills the screen. iOS maps these to `AVLayerVideoGravity`.
public enum AspectMode: String, CaseIterable, Codable, Sendable {
    case fit
    case fill
    case stretch
}

/// A-B repeat: `a` set first, then `b`.
public enum ABLoop: Equatable, Sendable {
    case off
    case aMarked(aMs: Int64)
    case active(aMs: Int64, bMs: Int64)
}

/// Inputs to the player state machine: user intents and platform-player reports.
public enum PlayerEvent: Sendable {
    // Lifecycle (from the adapter)
    case load(item: MediaItem, resume: ResumePoint?)
    case ready(durationMs: Int64?)
    case progress(positionMs: Int64, bufferingNow: Bool)
    /// A seek finished. `targetMs` is the target the adapter was asked for (`PlayerCommand.seek`);
    /// `finished` is false when AVPlayer reports an interrupted seek (a newer seek replaced it).
    case seekCompleted(targetMs: Int64, positionMs: Int64, finished: Bool)
    case ended
    case failed(PlayerFailure)
    // User intents
    case play
    case pause
    case togglePlayPause
    case seek(toMs: Int64)
    case seekBy(deltaMs: Int64)
    case setRate(Double)
    case setAspect(AspectMode)
    case setZoom(Double)
    case markLoopPoint
    case clearLoop
    case unload
}

/// Side effects the platform adapter must perform. The state machine never touches the player itself.
public enum PlayerCommand: Equatable, Sendable {
    /// Start or resume playback at `PlayerState.rate` (on iOS set `AVPlayer.defaultRate` to it, then `play()`).
    case play
    case pause
    /// Seek; report the result with `.seekCompleted(targetMs:positionMs:finished:)` using the same target.
    case seek(toMs: Int64)
    /// Change speed only: does not start or stop playback (on iOS update `defaultRate`, and `rate` if playing).
    case setRate(Double)
}

/// Platform-independent state of the local video/music player.
///
/// Drive it with `reduce(_:)` and execute the returned commands on the platform player. Position reports that
/// arrive while a seek is pending are ignored, so the scrubber never jumps back to a stale position.
public struct PlayerState: Equatable, Sendable {
    /// Speeds offered in the UI. AVPlayer plays these with pitch correction.
    public static let supportedRates: [Double] = [0.5, 0.75, 1.0, 1.25, 1.5, 2.0]
    /// Pinch zoom bounds (1.0 = no zoom).
    public static let zoomRange: ClosedRange<Double> = 1.0...2.0
    /// B must be at least this far after A.
    public static let minimumLoopLengthMs: Int64 = 1_000

    public private(set) var item: MediaItem?
    public private(set) var phase: PlaybackPhase = .idle
    public private(set) var positionMs: Int64 = 0
    public private(set) var durationMs: Int64?
    public private(set) var isBuffering = false
    public private(set) var rate: Double = 1.0
    public private(set) var aspect: AspectMode = .fit
    public private(set) var zoom: Double = 1.0
    public private(set) var loop: ABLoop = .off
    public private(set) var pendingSeekMs: Int64?
    private var pendingResumeMs: Int64?
    private var wantsPlay = false

    public init() {}

    /// Whether seeking makes sense (known positive duration).
    public var isSeekable: Bool { (durationMs ?? 0) > 0 }

    /// The position the UI should show: a pending seek target wins over the last report.
    public var displayPositionMs: Int64 { pendingSeekMs ?? positionMs }

    /// Applies `event` and returns the commands the adapter must run, in order.
    @discardableResult
    public mutating func reduce(_ event: PlayerEvent) -> [PlayerCommand] {
        switch event {
        case let .load(item, resume):
            self = PlayerState()
            self.item = item
            phase = .loading
            wantsPlay = true
            pendingResumeMs = resume?.itemID == item.id ? resume?.resumePositionMs : nil
            return []

        case let .ready(duration):
            guard phase == .loading else { return [] }
            durationMs = duration.flatMap { $0 > 0 ? $0 : nil }
            var commands: [PlayerCommand] = []
            if let resume = pendingResumeMs, isSeekable {
                let target = clamp(resume)
                pendingSeekMs = target
                commands.append(.seek(toMs: target))
            }
            pendingResumeMs = nil
            phase = wantsPlay ? .playing : .paused
            commands.append(wantsPlay ? .play : .pause)
            return commands

        case let .progress(position, bufferingNow):
            guard isActive else { return [] }
            isBuffering = bufferingNow
            guard pendingSeekMs == nil else { return [] }
            positionMs = clamp(position)
            if case let .active(a, b) = loop, positionMs >= b {
                pendingSeekMs = a
                return [.seek(toMs: a)]
            }
            return []

        case let .seekCompleted(target, position, finished):
            // Only the completion of the latest requested seek clears it; an interrupted or superseded seek's
            // completion is ignored so the scrubber never snaps back.
            guard item != nil, finished, target == pendingSeekMs else { return [] }
            pendingSeekMs = nil
            positionMs = clamp(position)
            if phase == .ended { phase = .paused }
            return []

        case .ended:
            guard isActive else { return [] }
            if case let .active(a, _) = loop {
                pendingSeekMs = a
                return [.seek(toMs: a), .play]
            }
            phase = .ended
            wantsPlay = false
            if let durationMs { positionMs = durationMs }
            return []

        case let .failed(failure):
            guard item != nil else { return [] }
            phase = .failed(failure)
            isBuffering = false
            pendingSeekMs = nil
            wantsPlay = false
            return []

        case .play:
            return startPlaying()

        case .pause:
            wantsPlay = false
            guard phase == .playing else { return [] }
            phase = .paused
            return [.pause]

        case .togglePlayPause:
            return phase == .playing ? reduce(.pause) : startPlaying()

        case let .seek(target):
            return seek(to: target)

        case let .seekBy(delta):
            return seek(to: displayPositionMs + delta)

        case let .setRate(requested):
            guard let nearest = Self.supportedRates.min(by: { abs($0 - requested) < abs($1 - requested) }),
                  nearest != rate else { return [] }
            rate = nearest
            return item == nil ? [] : [.setRate(nearest)]

        case let .setAspect(mode):
            aspect = mode
            return []

        case let .setZoom(value):
            zoom = min(max(value, Self.zoomRange.lowerBound), Self.zoomRange.upperBound)
            return []

        case .markLoopPoint:
            guard isSeekable, isActive else { return [] }
            let here = displayPositionMs
            switch loop {
            case .off, .active:
                loop = .aMarked(aMs: here)
            case let .aMarked(a):
                if here >= a + Self.minimumLoopLengthMs {
                    loop = .active(aMs: a, bMs: here)
                } else {
                    loop = .aMarked(aMs: here)
                }
            }
            return []

        case .clearLoop:
            loop = .off
            return []

        case .unload:
            self = PlayerState()
            return []
        }
    }

    /// The point to record in `ResumeHistory` now, or nil when nothing should be recorded (nothing loaded, still
    /// loading, or failed). A finished item, or one stopped before `ResumePoint.minimumPositionMs`, yields a
    /// point that is not resumable, so `ResumeHistory.record` clears its old position and keeps it as recent.
    public func resumePointToRecord(now: Date) -> ResumePoint? {
        guard let item else { return nil }
        let position: Int64
        switch phase {
        case .playing, .paused: position = displayPositionMs
        case .ended: position = durationMs ?? displayPositionMs
        default: return nil
        }
        var point = ResumePoint(itemID: item.id, positionMs: position, durationMs: durationMs, updatedAt: now)
        if phase == .ended, durationMs == nil {
            point.positionMs = 0 // finished but length unknown: make sure it is not offered as resumable
        }
        return point
    }

    // MARK: Private

    private var isActive: Bool {
        switch phase {
        case .playing, .paused: true
        default: false
        }
    }

    private mutating func startPlaying() -> [PlayerCommand] {
        guard item != nil else { return [] }
        wantsPlay = true
        switch phase {
        case .paused:
            phase = .playing
            return [.play]
        case .ended:
            phase = .playing
            pendingSeekMs = 0
            positionMs = 0
            return [.seek(toMs: 0), .play]
        default:
            return []
        }
    }

    private mutating func seek(to target: Int64) -> [PlayerCommand] {
        guard isSeekable, isActive || phase == .ended else { return [] }
        let clamped = clamp(target)
        pendingSeekMs = clamped
        return [.seek(toMs: clamped)]
    }

    private func clamp(_ value: Int64) -> Int64 {
        let lower = max(value, 0)
        guard let durationMs, durationMs > 0 else { return lower }
        return min(lower, durationMs)
    }
}
