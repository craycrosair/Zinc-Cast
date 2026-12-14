import Foundation

/// Cues sorted by start time, with a fast lookup of the cues visible at a time.
public struct SubtitleCueList: Equatable, Sendable {
    public let cues: [SubtitleCue]
    /// Longest cue duration; bounds the backward scan in `active(atMs:)`.
    private let maxDurationMs: Int64

    public init(_ cues: [SubtitleCue]) {
        let valid = cues.filter { $0.endMs > $0.startMs }
        self.cues = valid.sorted { ($0.startMs, $0.endMs) < ($1.startMs, $1.endMs) }
        self.maxDurationMs = valid.map { $0.endMs - $0.startMs }.max() ?? 0
    }

    /// Cues with `startMs <= time < endMs`, in start order (overlapping cues are all returned).
    public func active(atMs time: Int64) -> [SubtitleCue] {
        // First index whose start is > time.
        var low = 0
        var high = cues.count
        while low < high {
            let mid = (low + high) / 2
            if cues[mid].startMs <= time { low = mid + 1 } else { high = mid }
        }
        var result: [SubtitleCue] = []
        var index = low - 1
        while index >= 0, cues[index].startMs > time - maxDurationMs - 1 {
            if cues[index].endMs > time { result.append(cues[index]) }
            index -= 1
        }
        return result.reversed()
    }
}

/// Where a subtitle track comes from.
public enum SubtitleTrackSource: Equatable, Sendable {
    /// Carried in the media and rendered by the platform player (AVPlayer legible group); no timing offset.
    case embedded(platformID: String)
    /// A file the user imported, parsed and drawn by the app; timing can be shifted.
    case external(SubtitleCueList)
}

public struct SubtitleTrack: Identifiable, Equatable, Sendable {
    public var id: String
    public var label: String
    public var languageCode: String?
    public var source: SubtitleTrackSource

    public init(id: String, label: String, languageCode: String? = nil, source: SubtitleTrackSource) {
        self.id = id
        self.label = label
        self.languageCode = languageCode
        self.source = source
    }
}

/// Subtitle tracks for the current item, the selection and the timing offset.
public struct SubtitleTrackState: Equatable, Sendable {
    /// Offset bounds and step for the timing control.
    public static let offsetRangeMs: ClosedRange<Int64> = -30_000...30_000
    public static let offsetStepMs: Int64 = 100

    public private(set) var tracks: [SubtitleTrack] = []
    public private(set) var selectedID: String?
    /// Positive values show subtitles later, negative earlier.
    public private(set) var offsetMs: Int64 = 0

    public init() {}

    public var selected: SubtitleTrack? {
        tracks.first { $0.id == selectedID }
    }

    /// The timing control is shown only when it can act: an external track is selected.
    public var canAdjustTiming: Bool {
        if case .external = selected?.source { return true }
        return false
    }

    /// The subtitle menu is shown only when there is something to choose.
    public var hasChoices: Bool { !tracks.isEmpty }

    /// Replaces the embedded tracks (reported by the player for a newly loaded item). External tracks stay.
    public mutating func setEmbeddedTracks(_ embedded: [SubtitleTrack]) {
        let external = tracks.filter { if case .external = $0.source { return true } else { return false } }
        let externalIDs = Set(external.map(\.id))
        let newEmbedded = embedded.filter {
            if case .embedded = $0.source { return !externalIDs.contains($0.id) } else { return false }
        }
        tracks = newEmbedded + external
        if let selectedID, !tracks.contains(where: { $0.id == selectedID }) { self.selectedID = nil }
    }

    /// Adds an imported track (replacing one with the same id), selects it and resets the offset.
    public mutating func addExternal(_ track: SubtitleTrack) {
        guard case .external = track.source else { return }
        tracks.removeAll { $0.id == track.id }
        tracks.append(track)
        selectedID = track.id
        offsetMs = 0
    }

    /// Selects a track by id, or turns subtitles off with nil. Unknown ids are ignored.
    public mutating func select(id: String?) {
        guard let id else { selectedID = nil; return }
        guard tracks.contains(where: { $0.id == id }) else { return }
        if id != selectedID { offsetMs = 0 }
        selectedID = id
    }

    /// Sets the offset (clamped, rounded to the step). Ignored when timing cannot be adjusted.
    public mutating func setOffset(ms: Int64) {
        guard canAdjustTiming else { return }
        let clamped = min(max(ms, Self.offsetRangeMs.lowerBound), Self.offsetRangeMs.upperBound)
        let step = Self.offsetStepMs
        let rounded = (clamped >= 0 ? clamped + step / 2 : clamped - step / 2) / step * step
        offsetMs = rounded
    }

    /// Clears everything (new item without its tracks yet).
    public mutating func reset() {
        self = SubtitleTrackState()
    }

    /// Text lines the app should draw at `positionMs`. Empty for embedded tracks (the player draws those).
    public func visibleCues(atPositionMs positionMs: Int64) -> [SubtitleCue] {
        guard case let .external(list) = selected?.source else { return [] }
        return list.active(atMs: positionMs - offsetMs)
    }
}
