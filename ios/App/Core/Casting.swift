import AVFoundation
import MediaPlayer
import Network
import Observation
import SwiftUI
import ZincCastKit
import ZincCore

/// Something that can play here or on the TV.
struct Playable: Hashable, Identifiable {
    enum Kind: Hashable { case video, song, photo, channel }
    /// A web address, or the library's id of a file on this iPhone.
    var id: String
    var title: String
    var kind = Kind.video
    var headers: StreamHeaderSet?
    /// Subtitles that the page of a web video offers.
    var subtitles: [PageSubtitle] = []
    var isLocal: Bool { Library.isLocal(id) }
}

/// The TV: finding it, sending it something, and everything the remote shows.
@MainActor @Observable final class Casting {
    static let shared = Casting()

    // TVs
    private(set) var tvs: [Renderer] = []
    private(set) var tv: Renderer?
    private(set) var searching = false
    var tvName: String? { tv.map { TVNames.short($0.name) } }

    // What plays
    private(set) var item: Playable?
    private(set) var status: PlaybackStatus?
    private(set) var volume: Int?
    private(set) var muted: Bool?
    private(set) var connecting: String?
    private(set) var lost = false
    private(set) var stalled = false
    private(set) var note: String?
    private(set) var changing: String?
    /// The sounds and subtitles inside the film on the TV.
    private(set) var film: Film?
    /// The languages and qualities a web video comes in.
    private(set) var choices: StreamChoices?
    private(set) var press = TVPress()
    private(set) var channels = TVChannels()
    private(set) var sleepAt: Date?
    private(set) var sleepAtEnd = false
    /// Said in a line at the bottom.
    var said: Said?
    /// Asked before a video that was begun earlier.
    var question: Question?

    struct Said: Equatable, Identifiable { var text: String; var action: String?; var id = UUID(); var run: (() -> Void)?; static func == (a: Said, b: Said) -> Bool { a.id == b.id } }
    struct Question: Identifiable { var item: Playable, onTV: Bool, place: Int64, length: Int64, again: Bool; var id: String { item.id } }

    @ObservationIgnored private var clock = TVClock()
    @ObservationIgnored let engine: ZincEngine?
    @ObservationIgnored private var job: Task<Void, Never>?
    @ObservationIgnored private var searchJob: Task<Void, Never>?
    @ObservationIgnored private var volumeStream: VolumeStream?
    @ObservationIgnored private var file: LocalFile?
    @ObservationIgnored private var askedVolume: (value: Int, at: Date)?
    @ObservationIgnored private var volumeJob: Task<Void, Never>?
    @ObservationIgnored private var wish = (sound: String?.none, bandwidth: UInt64?.none)
    @ObservationIgnored private var sleepJob: Task<Void, Never>?
    @ObservationIgnored private var lostSince: Date?
    @ObservationIgnored private var kept: Date = .distantPast
    @ObservationIgnored private let network = NWPathMonitor()
    @ObservationIgnored private var played = false
    /// Goes on with the next video, song or channel when one has ended by itself.
    @ObservationIgnored var onEnded: ((Playable) -> Void)?

    var isOnTV: Bool { item != nil && status.map { $0.state == .playing || $0.state == .paused || $0.state == .loading } == true }
    var plays: Bool { press.waitingFor(now: nowMs()) ?? (status?.state == .playing) }
    var waiting: Bool { press.waitingFor(now: nowMs()) != nil }
    var busy: Bool { changing != nil || connecting != nil || status?.state == .loading || status?.rawTransportState == "TRANSITIONING" }
    var finished: Bool { !lost && changing == nil && connecting == nil && item != nil && (status?.state == .stopped || status?.state == .idle) }
    var length: Int64? { status?.durationMs.map(Int64.init).flatMap { $0 > 0 ? $0 : nil } }
    func position() -> Int64 { clock.position(now: nowMs()) }

    private init() {
        engine = try? ZincEngine()
        guard let engine else { return }
        let events = engine.subscribe()
        Task { while let e = await events.next() { self.on(e) } }
        network.pathUpdateHandler = { p in Task { @MainActor in try? Casting.shared.engine?.notifyNetworkChanged(available: p.status == .satisfied, interfaceAddress: TVFinder.wifiAddress().map { TVSearch.text($0.address) }) } }
        network.start(queue: .global(qos: .utility))
    }

    // MARK: TVs

    func search() {
        guard let engine, !searching else { return }
        searching = true
        searchJob = Task {
            defer { searching = false }
            await TVFinder.search(first: Choices.shared.tvLocations) { location in _ = try? await engine.addRenderer(location: location) }
            refreshTVs()
            Choices.shared.tvLocations = Array(Set(tvs.map(\.address) + Choices.shared.tvLocations)).suffix(12)
            if tv == nil, let last = Choices.shared.lastTV, let found = tvs.first(where: { $0.id == last }) { await choose(found, quiet: true) }
        }
    }

    private func refreshTVs() { tvs = (engine?.renderers() ?? []).sorted { $0.name.localizedStandardCompare($1.name) == .orderedAscending } }

    @discardableResult func choose(_ r: Renderer, quiet: Bool = false) async -> Bool {
        guard let engine else { return false }
        do {
            tv = try await engine.selectRenderer(id: r.id)
            Choices.shared.lastTV = r.id
            lost = false
            follow()
            return true
        } catch { if !quiet { say(words(error, .connect, r.name)) }; return false }
    }

    func add(address: String) async -> String? {
        guard let engine else { return "Zinc Cast couldn't start its casting part." }
        let a = address.trimmingCharacters(in: .whitespaces)
        do {
            let r: Renderer
            if a.contains("://") { r = try await engine.addRenderer(location: a) } else {
                var found: Renderer?
                await TVFinder.ask(one: a) { l in if let x = try? await engine.addRenderer(location: l) { await MainActor.run { found = x } } }
                guard let found else { return "No TV answered at \(a). Is it switched on and on this Wi-Fi?" }
                r = found
            }
            refreshTVs()
            await choose(r)
            return nil
        } catch { return words(error, .add, nil) }
    }

    func forgetTV() { stop(undo: false); tv = nil; Choices.shared.lastTV = nil; volume = nil; muted = nil; volumeStream?.unsubscribe(); volumeStream = nil }

    /// The TV's own volume and mute, also when changed with its own remote.
    private func follow() {
        guard let engine else { return }
        volumeStream?.unsubscribe()
        volume = nil; muted = nil
        let s = engine.volumeChanges()
        volumeStream = s
        Task {
            if let v = try? await engine.volume(), volumeStream === s { volume = Int(v) }
            if let m = try? await engine.muted(), volumeStream === s { muted = m }
            while let v = await s.next() {
                guard volumeStream === s else { break }
                if let x = v.volume, askedVolume.map({ Date().timeIntervalSince($0.at) > 1.5 }) ?? true { volume = Int(x) }
                if let m = v.muted { muted = m }
            }
        }
    }

    // MARK: Sending

    /// Plays on the TV: from where it was left, or asks where to begin.
    func begin(_ item: Playable, at: Int64? = nil) {
        guard tv != nil else { return }
        if RestrictedSites.isRestricted(item.id) { return say(RestrictedSites.match(item.id).map(RestrictedSites.refusal) ?? "") }
        if at == nil, item.kind == .video, let m = Shelf.shared.memory[item.id] {
            switch Beginning.of(m.positionMs, m.durationMs, byHand: true) {
            case let .ask(p, l): question = Question(item: item, onTV: true, place: p, length: l, again: false); return
            default: break
            }
        }
        send(item, at: at ?? 0)
    }

    func send(_ new: Playable, at: Int64, change: String? = nil) {
        guard let engine, let tv else { return }
        job?.cancel()
        if new.kind != .song { Music.shared.tvLeft() }
        if new.kind != .photo { Album.shared.tvLeft() }
        if new.kind == .video, change == nil, Player.shared.item != nil { Player.shared.close() }
        connecting = change == nil ? tvName : nil
        changing = change
        note = nil; stalled = false; lost = false; lostSince = nil; played = false
        if change == nil { film = nil; choices = nil; wish = (nil, nil) }
        if new.kind == .channel { channels.casting(new.id) } else { channels.clear() }
        item = new
        press.busy(now: nowMs())
        Awake.shared.hold("tv")
        job = Task {
            do {
                var said: String?
                let memory = Shelf.shared.memory[new.id]
                let sub = new.kind == .video ? SubtitleFiles.shared.chosen(new.id) : nil
                var url = new.id, headers: StreamHeaders?
                if new.isLocal {
                    let f = new.kind == .song ? try await Music.shared.open(new.id) : try await Library.shared.open(new.id)
                    var send = f.url
                    if new.kind == .video, let bytes = try? FileBytes(url: f.url) {
                        let inside = await Task.detached { Film.read(bytes) }.value
                        film = inside
                        if let inside {
                            let sound = inside.sound(memory: memory, preferred: Shelf.shared.memory.audioLanguages) ?? inside.sounds.first
                            if let c = sound?.codec, c.isSilentOnMostTVs { said = "This film's sound is \(c.label), which most TVs play as silence." }
                            let mine = inside.subtitle(memory: memory, preferred: Shelf.shared.memory.textLanguage)
                            let chosen = inside.sound(memory: memory, preferred: Shelf.shared.memory.audioLanguages)
                            let patches = inside.patches(sound: chosen, subtitles: memory?.subtitle != nil || mine != nil || sub != nil, keep: sub == nil ? mine : nil)
                            if !patches.isEmpty { send = try await Self.copy(f, patches) }
                        }
                    }
                    try Task.checkCancellation()
                    file = f
                    let handle = try FileHandle(forReadingFrom: send)
                    // The engine closes its own copy of the handle.
                    url = try await engine.shareFile(file: OwnedFile.adopt(fd: dup(handle.fileDescriptor)), mime: f.mime, fileName: f.name)
                } else {
                    file = nil
                    engine.stopSharing()
                    headers = new.headers.map { StreamHeaders(userAgent: $0.userAgent, referer: $0.referer, origin: $0.origin) }
                    if at > 5_000, !url.contains("#") { url += "#t=\(at / 1000)" }
                }
                func cast(_ words: Data?) async throws -> Bool {
                    try await engine.castWith(url: url, title: new.title, extras: CastExtras(headers: headers, subtitles: words, subtitleOffsetMs: memory?.subtitleOffsetMs ?? 0, sound: wish.sound, maxBandwidth: wish.bandwidth))
                }
                let words = sub.flatMap { SubtitleFiles.shared.data($0) }
                do {
                    let sent = try await cast(words)
                    if words != nil, !sent { said = "This TV doesn't take subtitle files, so the video plays without them." }
                } catch ZincError.UnsupportedMedia where words != nil {
                    _ = try await cast(nil)
                    said = "The TV couldn't read that subtitle file, so the video plays without it."
                }
                try Task.checkCancellation()
                connecting = nil; changing = nil
                note = said
                if new.kind == .video || new.kind == .channel {
                    Shelf.shared.record(CastRecord(url: new.id, title: new.title, positionMs: at, at: nowMs(), tvName: tv.name, needsHeaders: headers != nil))
                }
                if new.kind == .video, !new.isLocal { choices = try? await engine.streamChoices(url: new.id, headers: headers) }
                if at > 5_000 { await go(to: at) }
            } catch is CancellationError { } catch {
                guard !Task.isCancelled else { return }
                connecting = nil; changing = nil; item = nil
                say(words(error, .cast, tv.name))
                rest()
            }
        }
    }

    /// One photo on the TV; the next one replaces it.
    func show(photo id: String) async {
        guard let engine, tv != nil else { return }
        job?.cancel(); channels.clear(); film = nil; choices = nil; note = nil; lost = false; stalled = false
        item = Playable(id: "photo://" + id, title: "Photo", kind: .photo)
        Awake.shared.hold("tv")
        do {
            let h = try FileHandle(forReadingFrom: Album.place(id))
            let url = try await engine.shareFile(file: OwnedFile.adopt(fd: dup(h.fileDescriptor)), mime: "image/jpeg", fileName: "Photo.jpg")
            try await engine.cast(url: url, title: "Photo")
        } catch { say(words(error, .cast, tv?.name)); Album.shared.tvLeft() }
    }

    /// After the TV has begun: to the place where it was left, unless it is there already.
    private func go(to at: Int64) async {
        for _ in 0..<40 {
            if Task.isCancelled { return }
            if status?.state == .playing { break }
            try? await Task.sleep(for: .milliseconds(250))
        }
        guard position() < at / 2 else { return }
        clock.skip(to: at, now: nowMs())
        try? await engine?.seek(positionMs: UInt64(at))
    }

    /// The film once more with a few bytes changed, so that the TV plays the chosen sound. On this iPhone's own storage
    /// such a copy takes no room and no time.
    nonisolated private static func copy(_ f: LocalFile, _ patches: [Film.Patch]) async throws -> URL {
        let folder = URL.temporaryDirectory.appending(path: "tv", directoryHint: .isDirectory), to = folder.appending(path: "film." + f.url.pathExtension)
        try? FileManager.default.removeItem(at: folder)
        try FileManager.default.createDirectory(at: folder, withIntermediateDirectories: true)
        try FileManager.default.copyItem(at: f.url, to: to)
        let h = try FileHandle(forWritingTo: to)
        defer { try? h.close() }
        for p in patches { try h.seek(toOffset: UInt64(p.at)); try h.write(contentsOf: p.bytes) }
        return to
    }

    /// The same video again from where it is, with another sound or other subtitles.
    func change(_ what: String, _ choose: () -> Void) {
        guard let item else { return }
        let at = position()
        choose()
        send(item, at: at, change: what)
    }

    func want(sound: String?) { change("Changing the language") { wish.sound = sound } }
    func want(bandwidth: UInt64?) { change("Changing the quality") { wish.bandwidth = bandwidth } }
    var wished: (sound: String?, bandwidth: UInt64?) { wish }

    // MARK: The remote's keys

    func toggle() {
        if finished, let item { return send(item, at: 0) }
        let on = !plays
        press.ask(play: on, now: nowMs())
        Task {
            do { if on { try await engine?.play() } else { try await engine?.pause() } } catch { press.refused(); say(words(error, .control, tv?.name)) }
        }
    }

    func seek(_ to: Int64) {
        let to = min(max(0, to), length ?? .max)
        clock.skip(to: to, now: nowMs())
        press.busy(now: nowMs())
        Task { do { try await engine?.seek(positionMs: UInt64(to)) } catch { say(words(error, .control, tv?.name)) } }
    }
    func skip(_ by: Int64) { if length != nil { seek(position() + by) } }

    func volume(by step: Int) { if let v = askedVolume.flatMap({ Date().timeIntervalSince($0.at) < 1.5 ? $0.value : nil }) ?? volume { set(volume: v + step) } }

    func set(volume v: Int) {
        let v = min(100, max(0, v))
        askedVolume = (v, Date())
        volume = v
        // One command at a time; only the newest waits.
        guard volumeJob == nil else { return }
        volumeJob = Task {
            var sent: Int?
            while let want = askedVolume?.value, want != sent { sent = want; try? await engine?.setVolume(volume: UInt8(want)) }
            volumeJob = nil
        }
    }

    func set(muted on: Bool) {
        muted = on
        Task { do { try await engine?.setMuted(muted: on) } catch { muted = nil; say(words(error, .control, tv?.name)) } }
    }

    func stop(undo: Bool = true) {
        guard let was = item else { return }
        let at = position(), len = length ?? 0
        job?.cancel(); connecting = nil; changing = nil
        if was.kind == .video, len > 0 { Shelf.shared.place(was.id, at, len) }
        item = nil; film = nil; choices = nil
        channels.clear(); sleepAt = nil; sleepAtEnd = false; sleepJob?.cancel()
        Task { try? await engine?.stop(); if item == nil { engine?.stopSharing(); rest() } }
        if undo { said = Said(text: "Stopped on \(tvName ?? "the TV").", action: "Undo") { [weak self] in self?.send(was, at: at) } }
    }

    /// Goes on here on the phone from the same place.
    func toPhone() -> (Playable, Int64)? {
        guard let item else { return nil }
        let at = position()
        stop(undo: false)
        return (item, at)
    }

    func again() {
        guard let item else { return }
        if lost { Task { if let tv { await choose(tv) }; _ = try? await engine?.refreshStatus() } } else { send(item, at: finished ? 0 : position()) }
    }

    // MARK: Channels

    func play(_ c: LiveChannel, from list: [LiveChannel], favourites: [LiveChannel]) {
        channels.picked(c, from: list, favourites: favourites)
        send(Self.playable(c), at: 0)
    }
    static func playable(_ c: LiveChannel) -> Playable { Playable(id: c.streamURL, title: c.name, kind: .channel, headers: c.requestHeaders) }
    func channel(_ by: Int) { if let c = by == 0 ? channels.last() : channels.step(by) { send(Self.playable(c), at: 0) } }

    // MARK: Sleep

    func sleep(minutes: Int?) {
        sleepJob?.cancel(); sleepAtEnd = false
        sleepAt = minutes.map { Date().addingTimeInterval(Double($0) * 60) }
        guard let until = sleepAt else { return }
        sleepJob = Task {
            try? await Task.sleep(for: .seconds(until.timeIntervalSinceNow))
            if !Task.isCancelled { stop(undo: false); said = Said(text: "The sleep timer stopped the TV.") }
        }
    }
    func sleepAtTheEnd() { sleepJob?.cancel(); sleepAt = nil; sleepAtEnd = true }

    // MARK: What the TV reports

    private func on(_ e: EngineEvent) {
        switch e {
        case .rendererDiscovered, .rendererUpdated: refreshTVs()
        case let .rendererLost(r): refreshTVs(); if r.id == tv?.id, item != nil { lose() }
        case .playbackStateChanged, .positionUpdated: report()
        case .playbackStalled: stalled = true
        case let .castFailed(e): if item != nil, connecting == nil, changing == nil { say(ErrorWords.describe(e.code, .cast, tv: tv?.name, detail: e.message)) }
        case .networkChanged(let on, _): if !on, item != nil { lose() }
        default: break
        }
    }

    private func report() {
        guard let engine, item != nil else { return }
        let s = engine.playbackStatus(), before = status
        status = s
        let playing = s.state == .playing, now = nowMs()
        press.report(playing: playing, media: s.mediaUrl, now: now)
        clock.report(position: Int64(s.positionMs), duration: s.durationMs.map(Int64.init), playing: playing, media: s.mediaUrl, now: now)
        if let code = s.lastError?.code, code == "renderer_unavailable" || code == "timeout" { lose() } else if playing || s.state == .paused { lost = false; lostSince = nil; if playing { stalled = false; played = true } }
        guard changing == nil, connecting == nil, let item else { return }
        if let len = length, item.kind == .video, Date().timeIntervalSince(kept) > 5, s.positionMs > 0 {
            kept = Date(); Shelf.shared.place(item.id, Int64(s.positionMs), len)
        }
        if s.state == .stopped || s.state == .idle, played, before?.state == .playing || before?.state == .paused {
            played = false
            let last = Int64(before?.positionMs ?? 0), len = before?.durationMs.map(Int64.init) ?? 0
            let whole = len > 0 && len - last <= max(10_000, len / 50)
            if whole { Shelf.shared.place(item.id, len, len) }
            if whole || item.kind == .song, !sleepAtEnd { onEnded?(item) }
            sleepAtEnd = false
            Task { try? await Task.sleep(for: .seconds(20)); if finished { rest() } }
        }
        NowOnTV.show(self)
    }

    private func lose() {
        lost = true
        if lostSince == nil {
            lostSince = Date()
            Task { // Keeps trying for ten minutes.
                while lost, item != nil, let s = lostSince, Date().timeIntervalSince(s) < 600 { try? await Task.sleep(for: .seconds(8)); _ = try? await engine?.refreshStatus() }
            }
        }
    }

    private func rest() { file = nil; Awake.shared.release("tv"); NowOnTV.clear() }

    func say(_ text: String) { if !text.isEmpty { said = Said(text: text) } }

    private func words(_ e: any Error, _ action: ErrorWords.Action, _ tv: String?) -> String {
        guard let z = e as? ZincError else { return (e as? Trouble)?.text ?? "Something went wrong. Try again." }
        let detail: String? = switch z {
        case let .UnsupportedMedia(d), let .PlaybackFailed(d), let .SourceUnavailable(d, _): d
        case let .SoapFault(_, code, d): code.map { "upnpCode=\($0)" } ?? d
        case let .Timeout(operation, _): operation
        default: nil
        }
        return ErrorWords.describe(errorCode(error: z), action, tv: tv.map(TVNames.short), detail: detail)
    }
}

/// Keeps the app running while the TV is fed from this phone, also with the screen off: it plays silence. iOS stops an
/// app that does nothing it can hear.
@MainActor final class Awake: NSObject {
    static let shared = Awake()
    private var reasons: Set<String> = []
    private var player: AVAudioPlayer?
    private var alone = true

    func hold(_ why: String) {
        reasons.insert(why)
        if player == nil { start() }
    }

    func release(_ why: String) {
        reasons.remove(why)
        guard reasons.isEmpty else { return }
        player?.stop(); player = nil
        try? AVAudioSession.sharedInstance().setActive(false, options: .notifyOthersOnDeactivation)
    }

    var isHeld: Bool { !reasons.isEmpty }
    func restart() { start() }

    override init() {
        super.init()
        NotificationCenter.default.addObserver(self, selector: #selector(interrupted), name: AVAudioSession.interruptionNotification, object: nil)
    }

    private func start() {
        // Alone it can show the TV's buttons on the lock screen; beside another app's sound it gives way and only stays awake.
        let s = AVAudioSession.sharedInstance()
        try? s.setCategory(.playback, options: alone ? [] : [.mixWithOthers])
        do { try s.setActive(true) } catch {
            alone = false
            try? s.setCategory(.playback, options: [.mixWithOthers]); try? s.setActive(true)
        }
        let p = try? AVAudioPlayer(data: Self.silence)
        p?.numberOfLoops = -1
        p?.play()
        player = p
    }

    @objc nonisolated private func interrupted(_ n: Notification) {
        let began = (n.userInfo?[AVAudioSessionInterruptionTypeKey] as? UInt) == AVAudioSession.InterruptionType.began.rawValue
        Task { @MainActor in
            guard !reasons.isEmpty, player != nil else { return }
            let t = UIApplication.shared.beginBackgroundTask()
            alone = !began
            for _ in 0..<5 { start(); if player?.isPlaying == true { break }; try? await Task.sleep(for: .seconds(1)) }
            UIApplication.shared.endBackgroundTask(t)
        }
    }

    /// One second of nothing, as a WAV file.
    private static let silence: Data = {
        func le(_ v: Int, _ n: Int) -> [UInt8] { (0..<n).map { UInt8(v >> (8 * $0) & 255) } }
        let n = 16_000
        let head = Array("RIFF".utf8) + le(36 + n, 4) + Array("WAVEfmt ".utf8) + le(16, 4) + le(1, 2) + le(1, 2) + le(8_000, 4) + le(16_000, 4) + le(2, 2) + le(16, 2) + Array("data".utf8) + le(n, 4)
        return Data(head) + Data(count: n)
    }()
}

/// The TV's buttons on the lock screen and in the Control Centre.
@MainActor enum NowOnTV {
    private static var wired = false

    static func show(_ c: Casting) {
        guard let item = c.item, Player.shared.item == nil, !Music.shared.playsHere else { return }
        wire()
        var i: [String: Any] = [MPMediaItemPropertyTitle: item.title, MPMediaItemPropertyArtist: "On \(c.tvName ?? "the TV")", MPNowPlayingInfoPropertyElapsedPlaybackTime: Double(c.position()) / 1000,
                                MPNowPlayingInfoPropertyPlaybackRate: c.plays ? 1.0 : 0.0, MPNowPlayingInfoPropertyIsLiveStream: item.kind == .channel]
        if let l = c.length { i[MPMediaItemPropertyPlaybackDuration] = Double(l) / 1000 }
        MPNowPlayingInfoCenter.default().nowPlayingInfo = i
        MPNowPlayingInfoCenter.default().playbackState = c.plays ? .playing : .paused
    }

    static func clear() { if Player.shared.item == nil, !Music.shared.playsHere { MPNowPlayingInfoCenter.default().nowPlayingInfo = nil } }

    /// One set of buttons for whatever plays: the phone's player, its music, or the TV.
    static func wire() {
        guard !wired else { return }
        wired = true
        let c = MPRemoteCommandCenter.shared()
        func add(_ command: MPRemoteCommand, _ run: @escaping @MainActor (MPRemoteCommandEvent) -> Void) {
            command.addTarget { e in nonisolated(unsafe) let e = e; MainActor.assumeIsolated { run(e) }; return .success }
        }
        func play(_ on: Bool?) {
            if Player.shared.item != nil { Player.shared.set(playing: on ?? !Player.shared.playing) }
            else if Music.shared.playsHere { Music.shared.set(playing: on ?? !Music.shared.playing) }
            else if on == nil || on != Casting.shared.plays { Casting.shared.toggle() }
        }
        add(c.playCommand) { _ in play(true) }
        add(c.pauseCommand) { _ in play(false) }
        add(c.togglePlayPauseCommand) { _ in play(nil) }
        c.skipForwardCommand.preferredIntervals = [10]; c.skipBackwardCommand.preferredIntervals = [10]
        func skip(_ ms: Int64) { if Player.shared.item != nil { Player.shared.skip(ms) } else { Casting.shared.skip(ms) } }
        add(c.skipForwardCommand) { _ in skip(10_000) }
        add(c.skipBackwardCommand) { _ in skip(-10_000) }
        add(c.nextTrackCommand) { _ in if Music.shared.playsHere { Music.shared.next() } else { Casting.shared.channel(1) } }
        add(c.previousTrackCommand) { _ in if Music.shared.playsHere { Music.shared.previous() } else { Casting.shared.channel(-1) } }
        add(c.changePlaybackPositionCommand) { e in
            guard let t = (e as? MPChangePlaybackPositionCommandEvent)?.positionTime else { return }
            let ms = Int64(t * 1000)
            if Player.shared.item != nil { Player.shared.seek(ms) } else if Music.shared.playsHere { Music.shared.seek(ms) } else { Casting.shared.seek(ms) }
        }
    }
}
