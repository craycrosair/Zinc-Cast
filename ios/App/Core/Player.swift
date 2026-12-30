import AVFoundation
import AVKit
import CoreMedia
import MediaPlayer
import Observation
import UIKit
import VideoToolbox
import ZincCastKit

/// The phone's own player.
@MainActor @Observable final class Player {
    static let shared = Player()

    private(set) var item: Playable?
    private(set) var playing = false
    private(set) var loading = false
    private(set) var position: Int64 = 0
    private(set) var length: Int64 = 0
    private(set) var live = false
    private(set) var trouble: String?
    /// Where it went on, said for a moment: "Resumed at 12:30".
    private(set) var resumed: Int64?
    private(set) var next: Playable?
    /// The words shown now.
    private(set) var words = ""
    private(set) var previews: Previews?
    private(set) var size = CGSize(width: 16, height: 9)
    var speed: Double { didSet { Choices.shared.speed = speed; if playing { av.rate = Float(speed) } } }
    private(set) var sleepAt: Date?
    var sleepAtEnd = false

    struct Option: Identifiable, Hashable {
        enum Source: Hashable { case off, film(Int64), file(SubtitleFile), stream(Int), page(PageSubtitle) }
        var source: Source, title: String, detail: String?, on: Bool
        var id: Source { source }
    }
    private(set) var sounds: [Option] = []
    private(set) var subtitles: [Option] = []

    @ObservationIgnored let av = AVPlayer()
    @ObservationIgnored private var file: LocalFile?
    @ObservationIgnored private var bytes: FileBytes?
    @ObservationIgnored private(set) var film: Film?
    @ObservationIgnored private var packager: FilmPackager?
    @ObservationIgnored private var served: URL?
    @ObservationIgnored private var channel: LiveStream?
    @ObservationIgnored private var job: Task<Void, Never>?
    @ObservationIgnored private var wordsJob: Task<Void, Never>?
    @ObservationIgnored private var sleepJob: Task<Void, Never>?
    @ObservationIgnored private var cues = SubtitleCueList([])
    @ObservationIgnored private var watching: [NSKeyValueObservation] = []
    @ObservationIgnored private var clock: Any?
    @ObservationIgnored private var endWatch: (any NSObjectProtocol)?
    @ObservationIgnored private var seekingTo: Int64?
    @ObservationIgnored private var inSeek = false
    @ObservationIgnored private var kept = Date.distantPast
    /// What to play when this has ended; asked at the end.
    @ObservationIgnored var following: ((Playable) -> Playable?)?

    var offset: Int64 { item.flatMap { Shelf.shared.memory[$0.id]?.subtitleOffsetMs } ?? 0 }

    private init() {
        speed = Choices.shared.speed
        av.allowsExternalPlayback = true // AirPlay, chosen in the player
        clock = av.addPeriodicTimeObserver(forInterval: CMTime(value: 1, timescale: 5), queue: .main) { t in MainActor.assumeIsolated { Player.shared.tick(t) } }
        watching = [
            av.observe(\.timeControlStatus) { _, _ in Task { @MainActor in Player.shared.follow() } },
            av.observe(\.currentItem?.status) { _, _ in Task { @MainActor in Player.shared.ready() } },
            av.observe(\.currentItem?.presentationSize) { p, _ in Task { @MainActor in if let s = p.currentItem?.presentationSize, s.width > 0 { Player.shared.size = s } } },
        ]
        endWatch = NotificationCenter.default.addObserver(forName: AVPlayerItem.didPlayToEndTimeNotification, object: nil, queue: .main) { n in
            let it = n.object as? AVPlayerItem
            MainActor.assumeIsolated { if it === Player.shared.av.currentItem { Player.shared.ended() } }
        }
    }

    // MARK: Opening

    func open(_ new: Playable, at: Int64? = nil) {
        close(leave: false)
        item = new
        loading = true; live = new.kind == .channel
        next = following?(new)
        let begin = at ?? {
            guard new.kind == .video, let m = Shelf.shared.memory[new.id] else { return 0 }
            return switch Beginning.of(m.positionMs, m.durationMs, byHand: false) { case let .goOn(p): p; default: 0 }
        }()
        if at == nil, begin > 0 { resumed = begin }
        length = Shelf.shared.memory[new.id]?.durationMs ?? 0
        position = begin
        Music.shared.set(playing: false, quiet: true)
        let s = AVAudioSession.sharedInstance()
        try? s.setCategory(.playback, mode: .moviePlayback); try? s.setActive(true)
        NowOnTV.wire()
        job = Task {
            do {
                let asset = try await self.asset(new)
                try Task.checkCancellation()
                let i = AVPlayerItem(asset: asset)
                i.audioTimePitchAlgorithm = .timeDomain
                i.preferredForwardBufferDuration = 0
                if #available(iOS 17, *) { i.allowedAudioSpatializationFormats = .monoStereoAndMultichannel }
                av.replaceCurrentItem(with: i)
                if begin > 0 { await i.seek(to: CMTime(value: begin, timescale: 1000), toleranceBefore: .zero, toleranceAfter: CMTime(value: 1, timescale: 2)) }
                set(playing: true)
                await options()
            } catch is CancellationError { } catch {
                guard !Task.isCancelled else { return }
                loading = false
                trouble = (error as? Trouble)?.text ?? "This can't be played."
            }
        }
    }

    private func asset(_ p: Playable) async throws -> AVURLAsset {
        if p.isLocal {
            let f = try await Library.shared.open(p.id)
            file = f
            let b = try FileBytes(url: f.url)
            bytes = b
            film = await Task.detached { Film.read(b) }.value
            if let film, film.isMatroska {
                guard let pack = await Task.detached(operation: { FilmPackager(film, b) }).value else {
                    throw Trouble(text: "iPhones can't play this kind of video (\(film.picture?.codec?.label ?? "unknown")). Your TV may: choose Play on TV.")
                }
                packager = pack
                previews = Previews(pack)
                let sound = film.sound(memory: Shelf.shared.memory[p.id], preferred: Shelf.shared.memory.audioLanguages)
                let base = try await LocalServer.shared.serve { name in
                    switch pack.answer(name, sound: sound) {
                    case let .playlist(s)?: .list(s)
                    case let .media(m)?: .init(type: "video/mp4", body: Data(m))
                    case nil: nil
                    }
                }
                served = base
                if pack.sounds.isEmpty, let c = film.sounds.first { Casting.shared.say("iPhones can't play this film's sound (\(c.codec?.label ?? "unknown kind")).") }
                return AVURLAsset(url: base.appending(path: "film.m3u8"))
            }
            let a = AVURLAsset(url: f.url)
            guard try await a.load(.isPlayable) else { throw Trouble(text: "iPhones can't play this kind of video. Your TV may: choose Play on TV.") }
            previews = Previews(a)
            return a
        }
        guard let u = WebInput.httpURL(p.id) else { throw Trouble(text: "This address can't be opened.") }
        var headers: [String: String] = [:]
        if let h = p.headers { headers["User-Agent"] = h.userAgent; headers["Referer"] = h.referer; headers["Origin"] = h.origin }
        if u.pathExtension.lowercased() != "m3u8", p.kind == .channel || u.pathExtension.lowercased() == "ts" {
            // A channel can be one endless stream, which Apple's player doesn't open by itself.
            let c = LiveStream(u, headers: headers)
            if try await c.isStream() {
                channel = c
                let base = try await LocalServer.shared.serve { await c.answer($0) }
                served = base
                return AVURLAsset(url: base.appending(path: "live.m3u8"))
            }
        }
        var o: [String: Any] = [:]
        if let a = headers["User-Agent"] { o[AVURLAssetHTTPUserAgentKey] = a }
        if !headers.isEmpty { o["AVURLAssetHTTPHeaderFieldsKey"] = headers }
        let a = AVURLAsset(url: u, options: o)
        if !WebInput.isMedia(p.id) || !p.id.contains(".m3u8") { previews = Previews(a) }
        return a
    }

    func close(leave: Bool = true) {
        keep(now: true)
        job?.cancel(); wordsJob?.cancel()
        av.pause(); av.replaceCurrentItem(with: nil)
        if let served { LocalServer.shared.end(served) }
        channel?.stop()
        served = nil; channel = nil; packager = nil; film = nil; bytes = nil; file = nil; previews = nil
        item = nil; playing = false; loading = false; trouble = nil; words = ""; cues = SubtitleCueList([]); sounds = []; subtitles = []; resumed = nil; next = nil; seekingTo = nil; inSeek = false
        if leave { sleep(minutes: nil); MPNowPlayingInfoCenter.default().nowPlayingInfo = nil; Awake.shared.again() }
    }

    // MARK: What it does

    func set(playing on: Bool) {
        playing = on
        if on { av.defaultRate = Float(speed); av.playImmediately(atRate: Float(speed)) } else { av.pause(); keep(now: true) }
        show()
    }
    /// Faster while a finger is held down.
    func hurry(_ on: Bool) { if playing { av.rate = on ? 2 : Float(speed) } }

    func skip(_ by: Int64) { seek(position + by) }

    /// Only the newest place counts: while the player is on its way, later wishes wait and replace one another.
    func seek(_ to: Int64, exact: Bool = true) {
        let to = max(0, length > 0 ? min(to, length - 200) : to)
        position = to; seekingTo = to; resumed = nil
        guard !inSeek else { return }
        inSeek = true
        Task {
            while let t = seekingTo {
                seekingTo = nil
                let slack = exact ? CMTime.zero : CMTime(value: 1, timescale: 1)
                await av.seek(to: CMTime(value: t, timescale: 1000), toleranceBefore: slack, toleranceAfter: slack)
            }
            inSeek = false
            show()
        }
    }

    private func tick(_ t: CMTime) {
        guard item != nil, t.isNumeric else { return }
        if !inSeek, seekingTo == nil { position = Int64(t.seconds * 1000) }
        if let d = av.currentItem?.duration, d.isNumeric, d.seconds > 0 { length = Int64(d.seconds * 1000); live = false } else if av.currentItem?.status == .readyToPlay, packager == nil { live = true }
        let now = cues.active(atMs: position - offset).map(\.text).joined(separator: "\n")
        if now != words { words = now }
        keep()
    }

    private func follow() {
        guard item != nil else { return }
        switch av.timeControlStatus {
        case .playing: playing = true; loading = false; if resumed != nil { Task { try? await Task.sleep(for: .seconds(5)); resumed = nil } }
        case .waitingToPlayAtSpecifiedRate: loading = true
        case .paused: if !inSeek, !loading || av.currentItem?.status == .readyToPlay { playing = false; loading = false }
        @unknown default: break
        }
        show()
    }

    private func ready() {
        guard let i = av.currentItem else { return }
        if i.status == .failed {
            loading = false; playing = false
            let e = i.error as NSError?, code = (e?.userInfo[NSUnderlyingErrorKey] as? NSError)?.code ?? e?.code ?? 0
            trouble = item?.isLocal == true ? "This iPhone can't play this video. Your TV may: choose Play on TV."
                : live || item?.kind == .channel ? "This channel isn't available right now. It may be offline or blocked in your region."
                : "This video can't be played here (\(code)). It may be offline, or its site only lets its own player load it."
        }
    }

    private func ended() {
        guard let was = item else { return }
        if was.kind == .video { Shelf.shared.place(was.id, max(length, 1), max(length, 1)) }
        playing = false
        if sleepAtEnd { sleepAtEnd = false; return }
        if let n = next { open(n, at: nil) }
    }

    private func keep(now: Bool = false) {
        guard let item, item.kind == .video, !live, length > 0, position > 0, now || Date().timeIntervalSince(kept) > 5 else { return }
        kept = Date()
        Shelf.shared.place(item.id, position, length)
    }

    func sleep(minutes: Int?) {
        sleepJob?.cancel()
        sleepAt = minutes.map { Date().addingTimeInterval(Double($0) * 60) }
        guard let until = sleepAt else { return }
        sleepJob = Task { try? await Task.sleep(for: .seconds(until.timeIntervalSinceNow)); if !Task.isCancelled { set(playing: false); sleepAt = nil } }
    }

    private func show() {
        guard let item else { return }
        var i: [String: Any] = [MPMediaItemPropertyTitle: item.title, MPNowPlayingInfoPropertyElapsedPlaybackTime: Double(position) / 1000, MPNowPlayingInfoPropertyPlaybackRate: Double(av.rate), MPNowPlayingInfoPropertyIsLiveStream: live]
        if length > 0, !live { i[MPMediaItemPropertyPlaybackDuration] = Double(length) / 1000 }
        MPNowPlayingInfoCenter.default().nowPlayingInfo = i
        MPNowPlayingInfoCenter.default().playbackState = playing ? .playing : .paused
    }

    // MARK: Sound and subtitles

    /// Finds out what there is to choose, and takes what was chosen before.
    private func options() async {
        guard let item, let i = av.currentItem else { return }
        let m = Shelf.shared.memory[item.id], preferred = Shelf.shared.memory.audioLanguages
        let group = try? await i.asset.loadMediaSelectionGroup(for: .audible), text = try? await i.asset.loadMediaSelectionGroup(for: .legible)
        guard item == self.item else { return }
        if let film, packager == nil || packager?.sounds.isEmpty == false, film.sounds.count > 1 || group?.options.count ?? 0 > 1 {
            let playable = packager?.sounds.map(\.track) ?? film.sounds
            let want = film.sound(memory: m, preferred: preferred) ?? playable.first { $0.isDefault } ?? playable.first
            sounds = film.sounds.map { t in Option(source: .film(t.number), title: t.title, detail: t.detail + (playable.contains { $0.number == t.number } ? "" : " · not on iPhones"), on: t.number == want?.number) }
            if packager == nil, let want { select(sound: want.number) }
        } else if let group, group.options.count > 1 {
            let now = i.currentMediaSelection.selectedMediaOption(in: group)
            let want = ([m?.audioLanguage].compactMap { $0 } + preferred).lazy.compactMap { l in group.options.first { Languages.same($0.extendedLanguageTag, l) } }.first ?? now
            if let want, want != now { i.select(want, in: group) }
            sounds = group.options.enumerated().map { n, o in Option(source: .stream(n), title: o.displayName, detail: nil, on: o == want) }
        }
        fill(text)
        // The words chosen before, or in the language always wanted.
        if let f = SubtitleFiles.shared.chosen(item.id) { choose(subtitle: .file(f), remember: false) }
        else if m?.subtitle == .off { choose(subtitle: .off, remember: false) }
        else if let film, let t = film.subtitle(memory: m, preferred: Shelf.shared.memory.textLanguage), t.isText { choose(subtitle: .film(t.number), remember: false) }
        else if let text, film == nil, case let .embedded(l, label)? = m?.subtitle, let n = text.options.firstIndex(where: { $0.displayName == label || Languages.same($0.extendedLanguageTag, l) }) { choose(subtitle: .stream(n), remember: false) }
        else if let l = Shelf.shared.memory.textLanguage, let text, film == nil, let n = text.options.firstIndex(where: { Languages.same($0.extendedLanguageTag, l) }) { choose(subtitle: .stream(n), remember: false) }
        else if let text, film == nil { i.select(nil, in: text) }
    }

    private func fill(_ text: AVMediaSelectionGroup?) {
        guard let item else { return }
        var out = [Option(source: .off, title: "Off", detail: nil, on: true)]
        out += film?.subtitles.filter(\.isText).map { Option(source: .film($0.number), title: $0.title, detail: "In the video", on: false) } ?? []
        if film == nil { out += text?.options.enumerated().filter { !$0.element.hasMediaCharacteristic(.containsOnlyForcedSubtitles) }.map { Option(source: .stream($0.offset), title: $0.element.displayName, detail: "In the video", on: false) } ?? [] }
        out += SubtitleFiles.shared.list(item.id).map { Option(source: .file($0), title: $0.label, detail: "Your file", on: false) }
        out += item.subtitles.map { Option(source: .page($0), title: $0.label, detail: "From the website", on: false) }
        subtitles = out
    }

    /// A file was added or taken away.
    func refreshSubtitles() {
        Task {
            guard let item, let i = av.currentItem else { return }
            fill(try? await i.asset.loadMediaSelectionGroup(for: .legible))
            choose(subtitle: SubtitleFiles.shared.chosen(item.id).map { .file($0) } ?? .off, remember: false)
        }
    }

    func choose(sound s: Option) {
        guard let item, let i = av.currentItem else { return }
        for n in sounds.indices { sounds[n].on = sounds[n].source == s.source }
        switch s.source {
        case let .film(number):
            guard let t = film?.sounds.first(where: { $0.number == number }) else { return }
            Shelf.shared.memory.change(item.id, now: nowMs()) { $0.audioID = "\(number)"; $0.audioLanguage = t.language }
            if let l = t.language { Shelf.shared.memory.prefer(audio: l) }
            select(sound: number)
        case let .stream(n):
            Task {
                guard let g = try? await i.asset.loadMediaSelectionGroup(for: .audible), g.options.indices.contains(n) else { return }
                i.select(g.options[n], in: g)
                if let l = g.options[n].extendedLanguageTag { Shelf.shared.memory.change(item.id, now: nowMs()) { $0.audioLanguage = l }; Shelf.shared.memory.prefer(audio: l) }
            }
        default: break
        }
    }

    private func select(sound number: Int64) {
        guard let i = av.currentItem else { return }
        Task {
            guard let g = try? await i.asset.loadMediaSelectionGroup(for: .audible) else { return }
            if let pack = packager, let n = pack.sounds.firstIndex(where: { $0.track.number == number }), g.options.indices.contains(n) { i.select(g.options[n], in: g) }
            else if packager == nil, let n = film?.sounds.firstIndex(where: { $0.number == number }), g.options.indices.contains(n) { i.select(g.options[n], in: g) }
        }
    }

    func choose(subtitle s: Option.Source, remember: Bool = true) {
        guard let item, let i = av.currentItem else { return }
        for n in subtitles.indices { subtitles[n].on = subtitles[n].source == s }
        wordsJob?.cancel(); cues = SubtitleCueList([]); words = ""
        var kept: SubtitleChoice = .off, language: String?
        var stream: Int?
        switch s {
        case .off: break
        case let .film(number):
            guard let film, let bytes, let t = film.subtitles.first(where: { $0.number == number }) else { return }
            kept = .embedded(language: t.language, label: t.title); language = t.language
            wordsJob = Task {
                let c = await Task.detached { film.cues(of: t, in: bytes, goOn: { !Task.isCancelled }) }.value
                if !Task.isCancelled { cues = SubtitleCueList(c ?? []); if c == nil { Casting.shared.say("These subtitles can't be read.") } }
            }
            if remember { Shelf.shared.memory.change(item.id, now: nowMs()) { $0.textID = "\(number)" } }
        case let .file(f): cues = SubtitleCueList(SubtitleFiles.shared.cues(f)); kept = .imported(f.id); language = f.language
        case let .stream(n): stream = n; kept = .embedded(language: nil, label: subtitles.first { $0.source == s }?.title)
        case let .page(p):
            wordsJob = Task { do { try await SubtitleFiles.shared.fetch(p, for: item.id); refreshSubtitles() } catch { Casting.shared.say((error as? Trouble)?.text ?? "These subtitles can't be loaded.") } }
            return
        }
        Task {
            guard let g = try? await i.asset.loadMediaSelectionGroup(for: .legible) else { return }
            i.select(stream.flatMap { g.options.indices.contains($0) ? g.options[$0] : nil }, in: g)
        }
        if remember {
            Shelf.shared.memory.change(item.id, now: nowMs()) { $0.subtitle = kept }
            Shelf.shared.memory.prefer(text: language)
        }
    }

    func set(offset ms: Int64) { if let item { Shelf.shared.memory.change(item.id, now: nowMs()) { $0.subtitleOffsetMs = min(30_000, max(-30_000, ms)) } } }
}

extension Awake {
    /// The player took the sound for itself; the TV may still need the app awake.
    func again() { if isHeld { restart() } }
}

/// Small pictures of a place in a film, for the time bar.
actor Previews {
    private enum Source { case film(FilmPackager), asset(AVAssetImageGenerator) }
    private let source: Source
    private var shown: [Int64: UIImage] = [:]
    private var format: CMFormatDescription?

    init(_ p: FilmPackager) { source = .film(p) }
    init(_ a: AVAsset) {
        let g = AVAssetImageGenerator(asset: a)
        g.appliesPreferredTrackTransform = true
        g.maximumSize = CGSize(width: 480, height: 480)
        g.requestedTimeToleranceBefore = CMTime(value: 3, timescale: 1); g.requestedTimeToleranceAfter = CMTime(value: 3, timescale: 1)
        source = .asset(g)
    }

    func picture(at ms: Int64) async -> UIImage? {
        switch source {
        case let .asset(g):
            let key = ms / 2000
            if let i = shown[key] { return i }
            guard let i = try? await g.image(at: CMTime(value: ms, timescale: 1000)).image else { return nil }
            return keep(UIImage(cgImage: i), key)
        case let .film(p):
            guard let w = p.wholePicture(at: ms) else { return nil }
            if let i = shown[w.ms] { return i }
            guard let i = decode(w.data, p.picture) else { return nil }
            return keep(i, w.ms)
        }
    }

    private func keep(_ i: UIImage, _ key: Int64) -> UIImage { if shown.count > 60 { shown.removeAll() }; shown[key] = i; return i }

    /// One whole picture, unpacked by the phone's own video decoder.
    private func decode(_ data: [UInt8], _ t: Film.Track) -> UIImage? {
        if format == nil {
            let (type, box): (CMVideoCodecType, String) = switch t.codec { case .h264: (kCMVideoCodecType_H264, "avcC"); case .hevc: (kCMVideoCodecType_HEVC, "hvcC"); default: (kCMVideoCodecType_AV1, "av1C") }
            CMVideoFormatDescriptionCreate(allocator: nil, codecType: type, width: Int32(t.width), height: Int32(t.height),
                                           extensions: [kCMFormatDescriptionExtension_SampleDescriptionExtensionAtoms: [box: Data(t.setup)]] as CFDictionary, formatDescriptionOut: &format)
        }
        guard let format else { return nil }
        var session: VTDecompressionSession?
        let want: [CFString: Any] = [kCVPixelBufferWidthKey: 480, kCVPixelBufferHeightKey: max(2, 480 * t.height / max(1, t.width)) & ~1, kCVPixelBufferPixelFormatTypeKey: kCVPixelFormatType_32BGRA]
        guard VTDecompressionSessionCreate(allocator: nil, formatDescription: format, decoderSpecification: nil, imageBufferAttributes: want as CFDictionary, outputCallback: nil, decompressionSessionOut: &session) == noErr, let session else { return nil }
        defer { VTDecompressionSessionInvalidate(session) }
        var block: CMBlockBuffer?, sample: CMSampleBuffer?, size = data.count
        guard CMBlockBufferCreateWithMemoryBlock(allocator: nil, memoryBlock: nil, blockLength: size, blockAllocator: nil, customBlockSource: nil, offsetToData: 0, dataLength: size, flags: 0, blockBufferOut: &block) == noErr, let block,
              data.withUnsafeBytes({ CMBlockBufferReplaceDataBytes(with: $0.baseAddress!, blockBuffer: block, offsetIntoDestination: 0, dataLength: size) }) == noErr,
              CMSampleBufferCreateReady(allocator: nil, dataBuffer: block, formatDescription: format, sampleCount: 1, sampleTimingEntryCount: 0, sampleTimingArray: nil, sampleSizeEntryCount: 1, sampleSizeArray: &size, sampleBufferOut: &sample) == noErr, let sample else { return nil }
        nonisolated(unsafe) var out: UIImage?
        VTDecompressionSessionDecodeFrame(session, sampleBuffer: sample, flags: [], infoFlagsOut: nil) { _, _, buffer, _, _ in
            guard let buffer else { return }
            var i: CGImage?
            VTCreateCGImageFromCVPixelBuffer(buffer, options: nil, imageOut: &i)
            out = i.map(UIImage.init(cgImage:))
        }
        VTDecompressionSessionWaitForAsynchronousFrames(session)
        return out
    }
}

/// A channel that is one endless stream: cut into pieces while it comes in.
actor LiveStream {
    private let request: URLRequest
    private var cutter = StreamCutter()
    private var job: Task<Void, Never>?
    private var first: [UInt8] = []
    private var over = false

    init(_ u: URL, headers: [String: String]) {
        var r = URLRequest(url: u, timeoutInterval: 20)
        headers.forEach { r.setValue($0.value, forHTTPHeaderField: $0.key) }
        request = r
    }

    /// Looks at the first bytes; false if Apple's player should try the address itself.
    func isStream() async throws -> Bool {
        let (bytes, answer) = try await URLSession.shared.bytes(for: request)
        guard ((answer as? HTTPURLResponse)?.statusCode ?? 0) / 100 == 2 else { throw Trouble(text: "This channel isn't available right now. It may be offline or blocked in your region.") }
        var i = bytes.makeAsyncIterator()
        while first.count < 600, let b = try await i.next() { first.append(b) }
        guard StreamCutter.fits(first) else { bytes.task.cancel(); return false }
        cutter.add(first)
        nonisolated(unsafe) var rest = i
        job = Task {
            var part: [UInt8] = []
            part.reserveCapacity(1 << 16)
            while !Task.isCancelled {
                guard let b = try? await rest.next() else { break }
                part.append(b)
                if part.count >= 1 << 16 { take(part); part.removeAll(keepingCapacity: true) }
            }
            over = true
            bytes.task.cancel()
        }
        return true
    }

    private func take(_ b: [UInt8]) { cutter.add(b) }

    func answer(_ name: String) async -> LocalServer.Reply? {
        if name == "live.m3u8" {
            for _ in 0..<120 where cutter.pieces.count < 3 && !over { try? await Task.sleep(for: .milliseconds(250)) }
            return cutter.pieces.isEmpty ? nil : .list(cutter.playlist + (over ? "#EXT-X-ENDLIST\n" : ""))
        }
        guard name.hasSuffix(".ts"), let n = Int(name.dropLast(3)), let p = cutter.pieces.first(where: { $0.number == n }) else { return nil }
        return .init(type: "video/mp2t", body: Data(p.data))
    }

    nonisolated func stop() { Task { await end() } }
    private func end() { job?.cancel() }
}
