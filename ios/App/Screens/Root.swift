import SwiftUI
import ZincCastKit

/// Where the person is, and what is open over it.
@MainActor @Observable final class Stage {
    static let shared = Stage()
    var place = Place.home
    var menu = false
    var sheet: Sheet?
    var settings = false
    /// Taps on the place that is open already: the page goes to its top.
    var tops = 0
    var searchLive = ""
    /// What waits for a TV to be chosen.
    var waiting: (() -> Void)?

    enum Sheet: Identifiable {
        case tvs, remote, nowPlaying, queue, video(LocalVideo), series(Series), channel(LiveChannel, [LiveChannel]), goOn(ContinueWatching.Item), where_(Playable, String?), playlists, addPlaylist, shortcuts, tabs, history, page, found, media(Playable)
        var id: String {
            switch self {
            case .tvs: "tvs"; case .remote: "remote"; case .nowPlaying: "now"; case .queue: "queue"; case let .video(v): "v" + v.id; case let .series(s): "s" + s.id; case let .channel(c, _): "c" + c.streamURL
            case let .goOn(i): "g" + i.id; case let .where_(p, _): "w" + p.id; case .playlists: "playlists"; case .addPlaylist: "add"; case .shortcuts: "shortcuts"; case .tabs: "tabs"; case .history: "history"
            case .page: "page"; case .found: "found"; case let .media(p): "m" + p.id
            }
        }
    }

    /// Leaves one sheet before the next comes.
    func open(_ s: Sheet) {
        if sheet == nil { sheet = s } else { sheet = nil; Task { try? await Task.sleep(for: .milliseconds(380)); sheet = s } }
    }

    /// Plays: on the TV when one is chosen, else here. With "A tap plays at once" off it asks.
    func tap(_ p: Playable, detail: String? = nil) {
        if !Choices.shared.tapPlays { open(.where_(p, detail)) } else if Casting.shared.tv != nil { toTV(p) } else { here(p) }
    }
    func toTV(_ p: Playable, at: Int64? = nil) {
        needTV { Casting.shared.begin(p, at: at) }
    }
    func needTV(_ then: @escaping () -> Void) {
        if Casting.shared.tv != nil { then() } else { waiting = then; open(.tvs) }
    }
    func here(_ p: Playable, at: Int64? = nil) {
        sheet = nil
        if at == nil, p.kind == .video, let m = Shelf.shared.memory[p.id], case let .ask(place, length) = Beginning.of(m.positionMs, m.durationMs, byHand: true) {
            Casting.shared.question = .init(item: p, onTV: false, place: place, length: length, again: false)
            return
        }
        Player.shared.open(p, at: at ?? 0)
    }
    func tap(_ c: LiveChannel, in list: [LiveChannel]) {
        Live.shared.note(c)
        if Casting.shared.tv != nil, Choices.shared.tapPlays { Casting.shared.play(c, from: list, favourites: Live.shared.favourites) }
        else if Choices.shared.tapPlays { here(Casting.playable(c)) } else { open(.channel(c, list)) }
    }
    func search(_ text: String) {
        guard let i = WebInput.classify(text) else { return }
        switch i {
        case let .page(u), let .search(u, _): Web.shared.open(u, new: true); place = .browser
        case let .media(u): open(.media(Playable(id: u.absoluteString, title: WebInput.title(u.absoluteString))))
        }
    }
}

struct Root: View {
    @Bindable private var stage = Stage.shared
    private let choices = Choices.shared, casting = Casting.shared, player = Player.shared, music = Music.shared
    @State private var booting = true
    @State private var keyboard = false
    @Environment(\.scenePhase) private var phase
    @Environment(\.accessibilityReduceMotion) private var still

    var body: some View {
        ZStack(alignment: .bottom) {
            Backdrop()
            page.frame(maxWidth: .infinity, maxHeight: .infinity)
            if !keyboard { bottom }
            if !keyboard, !choices.listMenu {
                RoundMenu(place: $stage.place, open: $stage.menu, leftHanded: choices.leftHanded) { _ in stage.tops += 1 }
            }
            if let s = casting.said { Toast(said: s) }
            if booting { Boot { booting = false } }
        }
        .tint(.zHot).foregroundStyle(Color.zInk).font(.z(16))
        .preferredColorScheme(choices.appearance == "dark" ? .dark : choices.appearance == "light" ? .light : nil)
        .environment(\.solidGlass, choices.solid)
        .transaction { if choices.still { $0.animation = nil } }
        .sheet(item: $stage.sheet, onDismiss: { if case .tvs? = stage.sheet {} else if casting.tv == nil { stage.waiting = nil } }) { SheetView(sheet: $0) }
        .fullScreenCover(isPresented: Binding(get: { player.item != nil }, set: { if !$0 { player.close() } })) { PlayerPage() }
        .fullScreenCover(isPresented: $stage.settings) { SettingsPage() }
        .sheet(item: Binding(get: { casting.question }, set: { casting.question = $0 })) { ResumeSheet(question: $0) }
        .onReceive(NotificationCenter.default.publisher(for: UIResponder.keyboardWillShowNotification)) { _ in keyboard = true }
        .onReceive(NotificationCenter.default.publisher(for: UIResponder.keyboardWillHideNotification)) { _ in keyboard = false }
        .onChange(of: phase) { _, p in
            if p == .active { casting.search(); Library.shared.load() }
            if p != .active { Shelf.shared.flush(); Music.shared.queue.again = Music.shared.queue.again }
        }
        .onChange(of: casting.tv?.id) { _, id in if id != nil, let w = stage.waiting { stage.waiting = nil; w() } }
        .onChange(of: Web.shared.media) { _, m in if let m { Web.shared.media = nil; stage.open(.media(m)) } }
        .onOpenURL { u in Opener.open(u) }
        .task { casting.onEnded = Following.next; player.following = Following.after; Live.shared.load(); Library.shared.load(); casting.search(); Ads.shared.ensure() }
    }

    @ViewBuilder private var page: some View {
        switch stage.place {
        case .home: HomePage()
        case .browser: BrowserPage()
        case .videos: VideosPage()
        case .live: LivePage()
        case .music: MusicPage()
        case .photos: PhotosPage()
        }
    }

    /// The bar for what plays, or the TV to choose, beside the round button.
    private var bottom: some View {
        VStack(spacing: 10) {
            if choices.listMenu { ListMenu(place: $stage.place) }
            else {
                HStack { if choices.leftHanded { Spacer().frame(width: 78) }; Dock(); if !choices.leftHanded { Spacer().frame(width: 78) } }.padding(.horizontal, 14)
            }
        }
        .padding(.bottom, 12)
        .frame(maxWidth: 640)
    }
}

/// What comes after what has ended.
@MainActor enum Following {
    static func after(_ p: Playable) -> Playable? {
        if let v = Queue.shared.after(p.id) { return v }
        guard let s = Library.shared.grouped.series(of: p.id), let e = s.episode(of: p.id), let n = s.next(e) else { return nil }
        return Playable(id: n.video.id, title: n.video.title)
    }
    static func next(_ p: Playable) {
        if p.kind == .song { Music.shared.go(Music.shared.queue.following()); return }
        if p.kind == .video, let n = after(p) { Casting.shared.send(n, at: { let m = Shelf.shared.memory[n.id]; if let m, case let .goOn(x) = Beginning.of(m.positionMs, m.durationMs, byHand: false) { return x }; return 0 }()) }
    }
}

/// The videos that the person put one after the other.
@MainActor @Observable final class Queue {
    static let shared = Queue()
    var videos: [Playable] = []
    func after(_ id: String) -> Playable? {
        guard !videos.isEmpty else { return nil }
        if let i = videos.firstIndex(where: { $0.id == id }) { return i + 1 < videos.count ? videos[i + 1] : nil }
        return videos.first
    }
}

/// Files and links that other apps hand over.
@MainActor enum Opener {
    static func open(_ u: URL) {
        if u.isFileURL {
            let ending = u.pathExtension.lowercased(), scoped = u.startAccessingSecurityScopedResource()
            defer { if scoped { u.stopAccessingSecurityScopedResource() } }
            if ["m3u", "m3u8"].contains(ending) {
                do { let d = try Data(contentsOf: u); try Live.shared.add(file: d, name: u.lastPathComponent); Stage.shared.place = .live } catch { Casting.shared.say((error as? Trouble)?.text ?? "This file can't be opened.") }
                return
            }
            // Files outside the app are readable only now: a copy on the same storage takes no room.
            let to = URL.documentsDirectory.appending(path: u.lastPathComponent)
            if u.standardizedFileURL != to.standardizedFileURL, !FileManager.default.fileExists(atPath: to.path) {
                do { try FileManager.default.copyItem(at: u, to: to) } catch { return Casting.shared.say("This file can't be opened.") }
            }
            let p = Playable(id: "app://" + u.lastPathComponent, title: MediaTitles.display(u.lastPathComponent))
            Library.shared.load()
            Stage.shared.open(.where_(p, "Opened from another app"))
        } else if u.scheme == "zinccast", let s = URLComponents(url: u, resolvingAgainstBaseURL: false)?.queryItems?.first(where: { $0.name == "url" })?.value { Stage.shared.search(s) }
    }
}

/// The loading animation on the way in: it plays its opening once, over a page that is ready behind it.
private struct Boot: View {
    let done: () -> Void
    @State private var leaving = false
    @Environment(\.accessibilityReduceMotion) private var still
    var body: some View {
        ZStack { Color(red: 8 / 255, green: 8 / 255, blue: 12 / 255).ignoresSafeArea(); Loader(part: .round, size: 230) }
            .opacity(leaving ? 0 : 1).environment(\.colorScheme, .dark)
            .task {
                try? await Task.sleep(for: .milliseconds(still || ProcessInfo.processInfo.environment["ZINC_TEST"] != nil ? 200 : 1_050))
                withAnimation(.easeOut(duration: 0.25)) { leaving = true }
                try? await Task.sleep(for: .milliseconds(260)); done()
            }
    }
}

private struct Toast: View {
    let said: Casting.Said
    var body: some View {
        HStack(spacing: 14) {
            Text(said.text).font(.z(15, .medium)).fixedSize(horizontal: false, vertical: true)
            if let a = said.action { Button(a) { said.run?(); Casting.shared.said = nil }.font(.z(15, .bold)).foregroundStyle(Color.zHotText).frame(minHeight: 44) }
        }
        .padding(.horizontal, 20).padding(.vertical, 12).glass(RoundedRectangle(cornerRadius: 24), tint: .zOver).padding(.horizontal, 18).padding(.bottom, 92)
        .transition(.move(edge: .bottom).combined(with: .opacity))
        .onTapGesture { Casting.shared.said = nil }
        .task(id: said.id) {
            UIAccessibility.post(notification: .announcement, argument: said.text)
            try? await Task.sleep(for: .seconds(said.action == nil ? 4 : 6)); if Casting.shared.said?.id == said.id { withAnimation { Casting.shared.said = nil } }
        }
    }
}

/// A list instead of the round menu, for those who want it.
private struct ListMenu: View {
    @Binding var place: Place
    var body: some View {
        VStack(spacing: 8) {
            Dock().padding(.horizontal, 14)
            HStack(spacing: 0) {
                ForEach(Place.allCases) { p in
                    Button { Feel.tap(); if p == place { Stage.shared.tops += 1 }; place = p } label: {
                        VStack(spacing: 3) { Icon(p.icon, 21); Text(p.title).font(.z(10.5, .semibold, relativeTo: .caption2)).lineLimit(1).minimumScaleFactor(0.7) }
                            .foregroundStyle(p == place ? Color.zHotText : .zInk2).frame(maxWidth: .infinity, minHeight: 52)
                    }
                    .accessibilityAddTraits(p == place ? .isSelected : [])
                }
            }
            .padding(.horizontal, 6).glass(RoundedRectangle(cornerRadius: 26)).padding(.horizontal, 10)
        }
    }
}

/// The bar at the bottom: what plays on the TV or as music, else the TV that is chosen.
struct Dock: View {
    private let casting = Casting.shared, music = Music.shared, stage = Stage.shared
    var body: some View {
        Group {
            if let i = casting.item, i.kind != .song { playing(i.title, i.kind == .photo ? "Photos on \(casting.tvName ?? "TV")" : casting.connecting != nil ? "Connecting to \(casting.tvName ?? "TV")…" : casting.lost ? "Connection lost" : casting.finished ? "Finished" : "\(casting.plays ? "Playing" : "Paused") on \(casting.tvName ?? "TV")",
                                                               thumb: i.isLocal ? .video(i.id) : .none, on: casting.plays, part: casting.length.map { d in { Double(casting.position()) / Double(d) } },
                                                               toggle: { i.kind == .photo ? Album.shared.toggle() : casting.toggle() }, stop: { i.kind == .photo ? Album.shared.stop() : casting.stop() }) { stage.open(.remote) } }
            else if music.shown, let s = music.song { playing(s.title, music.onTV ? "Playing on \(casting.tvName ?? "TV")" : s.artist, thumb: .cover(s), icon: "music", on: music.playing, part: music.length > 0 ? { Double(music.onTV ? casting.position() : music.position) / Double(music.length) } : nil,
                                                                 toggle: { music.set(playing: !music.playing) }, stop: { music.stop() }) { stage.open(.nowPlaying) } }
            else if stage.place != .browser { chip }
        }
        .animation(.spring(duration: 0.3), value: casting.item?.id)
    }

    private var chip: some View {
        Button { Feel.tap(); stage.open(.tvs) } label: {
            HStack(spacing: 10) {
                Icon("tv", 20).foregroundStyle(casting.tv == nil ? Color.zInk : .zHot)
                Text(casting.tvName ?? (casting.searching ? "Finding TVs…" : "Choose a TV")).font(.z(15.5, .semibold)).lineLimit(1)
                Icon("chevup", 15).foregroundStyle(Color.zInk2)
            }
            .foregroundStyle(Color.zInk).padding(.horizontal, 20).frame(height: 52).contentShape(Capsule())
        }
        .buttonStyle(Press()).glass(Capsule()).frame(maxWidth: .infinity).accessibilityIdentifier("tv").accessibilityLabel(casting.tvName.map { "TV: \($0). Change" } ?? "Choose a TV")
    }

    private func playing(_ title: String, _ line: String, thumb: Thumb.What, icon: String = "tv", on: Bool, part: (() -> Double)?, toggle: @escaping () -> Void, stop: @escaping () -> Void, open: @escaping () -> Void) -> some View {
        HStack(spacing: 4) {
            Button(action: { Feel.tap(); open() }) {
                HStack(spacing: 12) {
                    Thumb(what: thumb, icon: icon).frame(width: 58, height: 44).clipShape(RoundedRectangle(cornerRadius: 11))
                    VStack(alignment: .leading, spacing: 2) { Text(title).font(.z(15, .semibold)).lineLimit(1); Text(line).font(.z(12.5, .medium, relativeTo: .caption)).foregroundStyle(Color.zHotText).lineLimit(1) }
                    Spacer(minLength: 0)
                }
                .contentShape(Rectangle())
            }
            .buttonStyle(Press()).accessibilityIdentifier("dock")
            Button { Feel.press(); toggle() } label: { Icon(on ? "pause" : "play", 21).frame(width: 40, height: 48) }.accessibilityLabel(on ? "Pause" : "Play")
            Button { Feel.press(); stop() } label: { Icon("stop", 19).frame(width: 38, height: 48) }.accessibilityLabel("Stop")
        }
        .foregroundStyle(Color.zInk).padding(.leading, 8).padding(.trailing, 6).padding(.vertical, 7)
        .overlay(alignment: .bottom) { if let part { TimelineView(.periodic(from: .now, by: 1)) { _ in HowFar(part: part(), height: 2.5) }.padding(.horizontal, 18) } }
        .glass(RoundedRectangle(cornerRadius: 22), interactive: false)
    }
}

extension EnvironmentValues { @Entry var solidGlass = false }
