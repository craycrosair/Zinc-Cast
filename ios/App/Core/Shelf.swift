import Foundation
import Observation
import ZincCastKit

nonisolated func nowMs() -> Int64 { Int64(Date().timeIntervalSince1970 * 1000) }

/// The person's choices. The names are the Android app's, so that a backup fits both.
@MainActor @Observable final class Choices {
    static let shared = Choices()
    private let d = UserDefaults.standard

    var tapPlays: Bool { didSet { d.set(tapPlays, forKey: "tapPlays") } }
    var blockAds: Bool { didSet { d.set(blockAds, forKey: "block_ads") } }
    var sitesWithAds: Set<String> { didSet { d.set(Array(sitesWithAds), forKey: "sites_with_ads") } }
    var appearance: String { didSet { d.set(appearance, forKey: "appearance") } }
    var leftHanded: Bool { didSet { d.set(leftHanded, forKey: "left_handed") } }
    var solid: Bool { didSet { d.set(solid, forKey: "reduce_transparency") } }
    var still: Bool { didSet { d.set(still, forKey: "reduce_motion") } }
    var listMenu: Bool { didSet { d.set(listMenu, forKey: "list_navigation") } }
    var skipSeconds: Int { didSet { d.set(skipSeconds, forKey: "seek_interval") } }
    var speed: Double { didSet { d.set(speed, forKey: "speed") } }
    var subtitleSize: Double { didSet { d.set(subtitleSize, forKey: "subtitle_size") } }
    var subtitleBox: Bool { didSet { d.set(subtitleBox, forKey: "subtitle_box") } }
    var subtitleHeight: Double { didSet { d.set(subtitleHeight, forKey: "subtitle_height") } }
    var openSubtitlesKey: String { didSet { d.set(openSubtitlesKey, forKey: "opensubtitles_key") } }
    var videoSort: String { didSet { d.set(videoSort, forKey: "video_sort") } }
    var musicSort: String { didSet { d.set(musicSort, forKey: "music_track_sort") } }
    var desktopSite: Bool { didSet { d.set(desktopSite, forKey: "desktop_site") } }
    var photoSeconds: Int { didSet { d.set(photoSeconds, forKey: "photo_interval") } }
    var photoShuffle: Bool { didSet { d.set(photoShuffle, forKey: "photo_shuffle") } }
    var dialTurned: Bool { didSet { d.set(dialTurned, forKey: "dialTurned") } }
    /// The TV used last and addresses where TVs were found.
    var lastTV: String? { didSet { d.set(lastTV, forKey: "last_tv") } }
    var tvLocations: [String] { didSet { d.set(tvLocations, forKey: "tv_locations") } }

    private init() {
        let d = UserDefaults.standard
        d.register(defaults: ["tapPlays": true, "block_ads": true, "appearance": "dark", "seek_interval": 10, "speed": 1.0, "subtitle_size": 1.0, "subtitle_height": 0.0,
                              "video_sort": "RECENT", "music_track_sort": "TITLE", "photo_interval": 5])
        tapPlays = d.bool(forKey: "tapPlays"); blockAds = d.bool(forKey: "block_ads"); sitesWithAds = Set(d.stringArray(forKey: "sites_with_ads") ?? [])
        appearance = d.string(forKey: "appearance") ?? "dark"; leftHanded = d.bool(forKey: "left_handed"); solid = d.bool(forKey: "reduce_transparency")
        still = d.bool(forKey: "reduce_motion"); listMenu = d.bool(forKey: "list_navigation"); skipSeconds = d.integer(forKey: "seek_interval")
        speed = d.double(forKey: "speed"); subtitleSize = d.double(forKey: "subtitle_size"); subtitleBox = d.bool(forKey: "subtitle_box"); subtitleHeight = d.double(forKey: "subtitle_height")
        openSubtitlesKey = d.string(forKey: "opensubtitles_key") ?? ""; videoSort = d.string(forKey: "video_sort") ?? "RECENT"; musicSort = d.string(forKey: "music_track_sort") ?? "TITLE"
        desktopSite = d.bool(forKey: "desktop_site"); photoSeconds = d.integer(forKey: "photo_interval"); photoShuffle = d.bool(forKey: "photo_shuffle")
        dialTurned = d.bool(forKey: "dialTurned"); lastTV = d.string(forKey: "last_tv"); tvLocations = d.stringArray(forKey: "tv_locations") ?? []
    }

    /// What goes into a backup.
    static let kept = ["tapPlays", "block_ads", "sites_with_ads", "appearance", "left_handed", "reduce_transparency", "reduce_motion", "list_navigation", "seek_interval",
                       "speed", "subtitle_size", "subtitle_box", "subtitle_height", "video_sort", "music_track_sort", "desktop_site", "photo_interval", "photo_shuffle", "dialTurned"]
}

struct Shortcut: Codable, Hashable, Identifiable {
    var title: String, url: String
    var id: String { url }
    enum CodingKeys: String, CodingKey { case title = "t", url = "u" }
}

/// What the app remembers, in files of its own. Written a moment after the last change.
@MainActor @Observable final class Shelf {
    static let shared = Shelf()
    static let folder: URL = {
        let u = URL.applicationSupportDirectory.appending(path: "ZincCast", directoryHint: .isDirectory)
        try? FileManager.default.createDirectory(at: u, withIntermediateDirectories: true)
        return u
    }()

    var memory: PlaybackMemory { didSet { save("positions") { self.memory.json } } }
    var casts: [CastRecord] { didSet { save("casts") { try? JSONEncoder().encode(self.casts) } } }
    var shortcuts: [Shortcut] { didSet { save("shortcuts") { try? JSONEncoder().encode(self.shortcuts) } } }

    @ObservationIgnored private var waiting: [String: Task<Void, Never>] = [:]
    @ObservationIgnored private var last: [String: () -> Data?] = [:]

    private init() {
        func read(_ n: String) -> Data? { try? Data(contentsOf: Self.folder.appending(path: n + ".json")) }
        memory = read("positions").flatMap(PlaybackMemory.init(json:)) ?? PlaybackMemory()
        casts = read("casts").flatMap { try? JSONDecoder().decode([CastRecord].self, from: $0) } ?? []
        shortcuts = read("shortcuts").flatMap { try? JSONDecoder().decode([Shortcut].self, from: $0) } ?? []
    }

    private func save(_ name: String, _ data: @escaping () -> Data?) {
        last[name] = data
        waiting[name]?.cancel()
        waiting[name] = Task {
            try? await Task.sleep(for: .milliseconds(700))
            if !Task.isCancelled { write(name) }
        }
    }

    private func write(_ name: String) {
        guard let data = last.removeValue(forKey: name)?() else { return }
        try? data.write(to: Self.folder.appending(path: name + ".json"), options: [.atomic, .completeFileProtectionUntilFirstUserAuthentication])
    }

    /// Before the app leaves the screen.
    func flush() { for n in Array(last.keys) { write(n) } }

    func record(_ r: CastRecord) {
        var list = casts.filter { $0.url != r.url }
        list.insert(r, at: 0)
        casts = Array(list.prefix(50))
    }

    func place(_ id: String, _ position: Int64, _ duration: Int64) {
        memory.place(id, positionMs: position, durationMs: duration, now: nowMs())
        if let i = casts.firstIndex(where: { $0.url == id }) { casts[i].positionMs = position; casts[i].durationMs = duration > 0 ? duration : nil; casts[i].at = nowMs() }
    }

    func forget(_ id: String) {
        memory.forget(id)
        casts.removeAll { $0.url == id }
    }
}
