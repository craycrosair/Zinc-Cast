import AVFoundation
import MediaPlayer
import Observation
import UIKit
import ZincCastKit

struct Song: Identifiable, Hashable, Sendable {
    /// `song://…` for the Music library, `app://…` and `folder://…` for files.
    var id: String
    var title: String, artist: String, album: String
    var durationMs: Int64 = 0
    var added: Date = .distantPast
    var playable: Playable { Playable(id: id, title: title, kind: .song) }
}

/// Songs on this iPhone and the player for them.
@MainActor @Observable final class Music {
    static let shared = Music()

    private(set) var songs: [Song]?
    private(set) var asked = MPMediaLibrary.authorizationStatus()
    var queue = PlayQueue<Song>() { didSet { keep() } }
    private(set) var playing = false
    private(set) var position: Int64 = 0
    private(set) var onTV = false
    private(set) var trouble: String?
    /// The bar at the bottom shows while music plays or was paused a moment ago.
    private(set) var shown = false

    var song: Song? { queue.current }
    var playsHere: Bool { shown && !onTV && song != nil }
    var length: Int64 { onTV ? Casting.shared.length ?? song?.durationMs ?? 0 : song?.durationMs ?? 0 }

    @ObservationIgnored private let av = AVPlayer()
    @ObservationIgnored private var file: LocalFile?
    @ObservationIgnored private var job: Task<Void, Never>?
    @ObservationIgnored private var clock: Any?
    @ObservationIgnored private var end: (any NSObjectProtocol)?
    @ObservationIgnored private var breaks: (any NSObjectProtocol)?
    @ObservationIgnored private var hideJob: Task<Void, Never>?
    @ObservationIgnored private var sleepJob: Task<Void, Never>?
    private(set) var sleepAt: Date?

    private init() {
        clock = av.addPeriodicTimeObserver(forInterval: CMTime(value: 1, timescale: 2), queue: .main) { t in MainActor.assumeIsolated { if t.isNumeric, Music.shared.playsHere { Music.shared.position = Int64(t.seconds * 1000) } } }
        end = NotificationCenter.default.addObserver(forName: AVPlayerItem.didPlayToEndTimeNotification, object: nil, queue: .main) { n in
            let it = n.object as? AVPlayerItem
            MainActor.assumeIsolated { if let it, it === Music.shared.av.currentItem { Music.shared.go(Music.shared.queue.following()) } }
        }
        breaks = NotificationCenter.default.addObserver(forName: AVAudioSession.interruptionNotification, object: nil, queue: .main) { n in
            let began = (n.userInfo?[AVAudioSessionInterruptionTypeKey] as? UInt) == AVAudioSession.InterruptionType.began.rawValue
            let resume = AVAudioSession.InterruptionOptions(rawValue: n.userInfo?[AVAudioSessionInterruptionOptionKey] as? UInt ?? 0).contains(.shouldResume)
            MainActor.assumeIsolated {
                let m = Music.shared
                guard m.playsHere else { return }
                if began { m.playing = false } else if resume { m.set(playing: true) }
            }
        }
        restore()
    }

    // MARK: The list

    func load(ask: Bool = false) {
        Task {
            if ask, asked == .notDetermined { asked = await MPMediaLibrary.requestAuthorization() }
            var found: [Song] = []
            if asked == .authorized { found += await Task.detached { Self.library() }.value }
            found += await files()
            songs = found
        }
    }

    nonisolated private static func library() -> [Song] {
        (MPMediaQuery.songs().items ?? []).compactMap { i in
            guard i.assetURL != nil, !i.hasProtectedAsset else { return nil } // Apple Music's own songs play only in its app
            return Song(id: "song://\(i.persistentID)", title: i.title ?? "Unknown song", artist: i.artist ?? "Unknown artist", album: i.albumTitle ?? "Unknown album",
                        durationMs: Int64(i.playbackDuration * 1000), added: i.dateAdded)
        }
    }

    private func files() async -> [Song] {
        var out: [Song] = []
        for f in await Library.shared.songFiles() {
            let a = AVURLAsset(url: f.url)
            let meta = (try? await a.load(.commonMetadata)) ?? [], long = (try? await a.load(.duration))?.seconds ?? 0
            func text(_ k: AVMetadataIdentifier) async -> String? { guard let i = AVMetadataItem.metadataItems(from: meta, filteredByIdentifier: k).first else { return nil }; return try? await i.load(.stringValue) }
            out.append(Song(id: f.id, title: await text(.commonIdentifierTitle) ?? MediaTitles.display(f.url.lastPathComponent), artist: await text(.commonIdentifierArtist) ?? "Unknown artist",
                            album: await text(.commonIdentifierAlbumName) ?? f.url.deletingLastPathComponent().lastPathComponent, durationMs: long.isFinite ? Int64(long * 1000) : 0, added: f.modified))
        }
        return out
    }

    private static func item(_ id: String) -> MPMediaItem? {
        guard let n = UInt64(id.dropFirst(7)) else { return nil }
        let q = MPMediaQuery.songs()
        q.addFilterPredicate(MPMediaPropertyPredicate(value: NSNumber(value: n), forProperty: MPMediaItemPropertyPersistentID))
        return q.items?.first
    }

    func cover(_ s: Song, side: CGFloat) async -> UIImage? {
        if s.id.hasPrefix("song://") { return Self.item(s.id)?.artwork?.image(at: CGSize(width: side, height: side)) }
        guard let f = try? await Library.shared.open(s.id) else { return nil }
        let meta = (try? await AVURLAsset(url: f.url).load(.commonMetadata)) ?? []
        guard let i = AVMetadataItem.metadataItems(from: meta, filteredByIdentifier: .commonIdentifierArtwork).first, let d = try? await i.load(.dataValue) else { return nil }
        return await UIImage(data: d)?.byPreparingThumbnail(ofSize: CGSize(width: side, height: side))
    }

    /// A song as a file that a TV can fetch. Those of the Music library have to be copied out first.
    func open(_ id: String) async throws -> LocalFile {
        guard id.hasPrefix("song://") else { return try await Library.shared.open(id) }
        guard let i = Self.item(id), let u = i.assetURL else { throw Trouble(text: "This song can't be opened. It may have been removed.") }
        let to = URL.temporaryDirectory.appending(path: "songs", directoryHint: .isDirectory).appending(path: "\(i.persistentID).m4a")
        if FileManager.default.fileExists(atPath: to.path) { return LocalFile(url: to, name: to.lastPathComponent) }
        try FileManager.default.createDirectory(at: to.deletingLastPathComponent(), withIntermediateDirectories: true)
        guard let e = AVAssetExportSession(asset: AVURLAsset(url: u), presetName: AVAssetExportPresetAppleM4A) else { throw Trouble(text: "This song can't be sent to the TV.") }
        e.outputURL = to; e.outputFileType = .m4a
        await e.export()
        guard e.status == .completed else { throw Trouble(text: "This song can't be sent to the TV.") }
        return LocalFile(url: to, name: to.lastPathComponent)
    }

    // MARK: Playing

    func play(_ list: [Song], at i: Int, mixed: Bool = false, tv: Bool? = nil) {
        queue.play(list, at: i, mixed: mixed)
        if let tv { onTV = tv } else { onTV = onTV && Casting.shared.tv != nil }
        start()
    }

    private func start(at: Int64 = 0) {
        guard let s = song else { return }
        job?.cancel()
        trouble = nil; shown = true; position = at
        if onTV { av.pause(); playing = true; Casting.shared.send(s.playable, at: at); return }
        if Player.shared.item != nil { Player.shared.close() }
        NowOnTV.wire()
        job = Task {
            do {
                let url: URL
                if s.id.hasPrefix("song://") { guard let u = Self.item(s.id)?.assetURL else { throw Trouble(text: "This song couldn't be played.") }; url = u; file = nil }
                else { let f = try await Library.shared.open(s.id); file = f; url = f.url }
                try Task.checkCancellation()
                let session = AVAudioSession.sharedInstance()
                try? session.setCategory(.playback, mode: .default); try? session.setActive(true)
                av.replaceCurrentItem(with: AVPlayerItem(url: url))
                if at > 0 { await av.seek(to: CMTime(value: at, timescale: 1000), toleranceBefore: .zero, toleranceAfter: .zero) }
                set(playing: true)
                show(await cover(s, side: 600))
            } catch is CancellationError { } catch { playing = false; trouble = "This song couldn't be played." }
        }
    }

    func set(playing on: Bool, quiet: Bool = false) {
        if quiet, onTV || !playing { return }
        guard song != nil else { return }
        if onTV { if Casting.shared.plays != on { Casting.shared.toggle() }; playing = on; return }
        if on, av.currentItem == nil { return start(at: position) }
        playing = on
        shown = true
        if on { av.play() } else { av.pause(); keep() }
        hideJob?.cancel()
        // Paused for long, the bar goes; the song waits in Music.
        if !on { hideJob = Task { try? await Task.sleep(for: quiet ? .zero : .seconds(300)); if !Task.isCancelled, !playing { shown = false } } }
        show(nil)
    }

    func seek(_ ms: Int64) {
        position = max(0, ms)
        if onTV { Casting.shared.seek(ms) } else { av.seek(to: CMTime(value: position, timescale: 1000), toleranceBefore: .zero, toleranceAfter: .zero) { _ in Task { @MainActor in Music.shared.show(nil) } } }
    }

    func next() { go(queue.following(byHand: true)) }
    func previous() { if position > 3_000 { seek(0) } else { go(queue.preceding() ?? queue.index) } }
    func go(_ i: Int?) {
        guard let i else { playing = false; position = 0; av.pause(); show(nil); if !onTV { hideJob = Task { try? await Task.sleep(for: .seconds(8)); if !playing { shown = false } } }; return }
        queue.select(i)
        start()
    }

    /// From here to the TV, or back.
    func move(toTV tv: Bool) {
        guard tv != onTV, song != nil else { return }
        let at = onTV ? Casting.shared.position() : position
        if onTV { Casting.shared.stop(undo: false) }
        onTV = tv
        start(at: at)
    }

    func stop() { set(playing: false); if onTV { Casting.shared.stop(undo: false); onTV = false }; shown = false; av.replaceCurrentItem(with: nil) }
    /// The TV has something else to do.
    func tvLeft() { if onTV { onTV = false; playing = false; shown = false } }

    func sleep(minutes: Int?) {
        sleepJob?.cancel()
        sleepAt = minutes.map { Date().addingTimeInterval(Double($0) * 60) }
        guard let until = sleepAt else { return }
        sleepJob = Task { try? await Task.sleep(for: .seconds(until.timeIntervalSinceNow)); if !Task.isCancelled { set(playing: false); sleepAt = nil } }
    }

    private func show(_ cover: UIImage?) {
        guard playsHere, let s = song else { return }
        var i = MPNowPlayingInfoCenter.default().nowPlayingInfo ?? [:]
        if i[MPMediaItemPropertyTitle] as? String != s.title { i = [:] }
        i[MPMediaItemPropertyTitle] = s.title; i[MPMediaItemPropertyArtist] = s.artist; i[MPMediaItemPropertyAlbumTitle] = s.album
        i[MPMediaItemPropertyPlaybackDuration] = Double(s.durationMs) / 1000; i[MPNowPlayingInfoPropertyElapsedPlaybackTime] = Double(position) / 1000; i[MPNowPlayingInfoPropertyPlaybackRate] = playing ? 1.0 : 0.0
        if let cover { nonisolated(unsafe) let c = cover; i[MPMediaItemPropertyArtwork] = MPMediaItemArtwork(boundsSize: cover.size) { @Sendable _ in c } }
        MPNowPlayingInfoCenter.default().nowPlayingInfo = i
        MPNowPlayingInfoCenter.default().playbackState = playing ? .playing : .paused
    }

    // MARK: Kept for next time

    private struct Kept: Codable { var ids: [String], titles: [String], artists: [String], albums: [String], lengths: [Int64], index: Int, position: Int64, again: String }
    private static let place = Shelf.folder.appending(path: "music.json")

    private func keep() {
        guard let i = queue.index else { try? FileManager.default.removeItem(at: Self.place); return }
        let l = queue.items.prefix(2_000)
        let k = Kept(ids: l.map(\.id), titles: l.map(\.title), artists: l.map(\.artist), albums: l.map(\.album), lengths: l.map(\.durationMs), index: min(i, l.count - 1), position: position, again: queue.again.rawValue)
        try? JSONEncoder().encode(k).write(to: Self.place, options: .atomic)
    }

    private func restore() {
        guard let d = try? Data(contentsOf: Self.place), let k = try? JSONDecoder().decode(Kept.self, from: d), k.ids.count == k.lengths.count, k.titles.count == k.ids.count, k.artists.count == k.ids.count, k.albums.count == k.ids.count else { return }
        var q = PlayQueue<Song>()
        q.play(k.ids.indices.map { Song(id: k.ids[$0], title: k.titles[$0], artist: k.artists[$0], album: k.albums[$0], durationMs: k.lengths[$0]) }, at: k.index)
        q.again = .init(rawValue: k.again) ?? .off
        queue = q; position = k.position
    }
}

extension Library {
    nonisolated static let songEndings: Set<String> = ["mp3", "m4a", "aac", "flac", "wav", "aif", "aiff", "opus", "ogg"]
    struct SongFile: Sendable { var id: String, url: URL, modified: Date }
    func songFiles() async -> [SongFile] {
        var out: [SongFile] = []
        for (prefix, root) in [("app://", URL.documentsDirectory)] + roots().map({ ("folder://\($0.0)/", $0.1) }) {
            out += await Task.detached {
                let base = root.standardizedFileURL.path(percentEncoded: false)
                guard let all = FileManager.default.enumerator(at: root, includingPropertiesForKeys: [.contentModificationDateKey], options: [.skipsHiddenFiles]) else { return [] }
                var list: [SongFile] = []
                while let u = all.nextObject() as? URL, list.count < 3_000 {
                    let p = u.standardizedFileURL.path(percentEncoded: false)
                    guard Library.songEndings.contains(u.pathExtension.lowercased()), p.hasPrefix(base) else { continue }
                    list.append(SongFile(id: prefix + p.dropFirst(base.count).trimmingCharacters(in: ["/"]), url: u, modified: (try? u.resourceValues(forKeys: [.contentModificationDateKey]).contentModificationDate) ?? .distantPast))
                }
                return list
            }.value
        }
        return out
    }
}
