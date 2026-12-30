import SwiftUI
import UniformTypeIdentifiers
import ZincCastKit
import ZincCore

struct SheetView: View {
    let sheet: Stage.Sheet
    var body: some View {
        switch sheet {
        case .tvs: TVsSheet()
        case .remote: RemoteSheet()
        case .nowPlaying: NowPlayingSheet()
        case .queue: QueueSheet()
        case let .video(v): VideoSheet(video: v)
        case let .series(s): SeriesSheet(series: s)
        case let .channel(c, l): ChannelSheet(channel: c, list: l)
        case let .goOn(i): GoOnSheet(item: i)
        case let .where_(p, d): WhereSheet(item: p, detail: d)
        case .playlists: PlaylistsSheet()
        case .addPlaylist: AddPlaylistSheet()
        case .shortcuts: ShortcutsSheet()
        case .tabs: TabsSheet()
        case .history: HistorySheet()
        case .page: PageMenu()
        case .found: FoundSheet()
        case let .media(p): WhereSheet(item: p, detail: URL(string: p.id)?.host)
        }
    }
}

struct TVsSheet: View {
    private let c = Casting.shared
    @State private var busy: String?
    @State private var adding = false
    @State private var address = ""
    @State private var wrong: String?
    @Environment(\.dismiss) private var dismiss
    var body: some View {
        SheetPage(title: "Choose a TV", under: c.searching ? "Looking on your Wi-Fi…" : c.tvs.isEmpty ? nil : "On your Wi-Fi") {
            ForEach(c.tvs, id: \.id) { t in
                Row(icon: "tv", title: TVNames.short(t.name), detail: busy == t.id ? "Connecting…" : [t.manufacturer, t.model].filter { !$0.isEmpty }.joined(separator: " · "), on: c.tv?.id == t.id) {
                    busy = t.id
                    Task { let moved = c.item != nil && c.tv?.id != t.id ? c.toPhone() : nil; if await c.choose(t) { if let (p, at) = moved { c.send(p, at: at) }; dismiss() }; busy = nil }
                }
                .accessibilityIdentifier("tv.\(t.name)")
            }
            if c.tvs.isEmpty {
                if c.searching { VStack(spacing: 14) { Loader(size: 96); Text("Finding TVs…").foregroundStyle(Color.zInk2) }.frame(maxWidth: .infinity).padding(.vertical, 20) }
                else {
                    Nothing(icon: "tvoff", title: "No TV found", text: "The TV has to be on and on the same Wi-Fi as this iPhone. If iOS asked about the local network and you said no, allow it in Settings › Apps › Zinc Cast.", button: "Search again") { c.search() }
                }
            } else if !c.searching { Row(icon: "refresh", title: "Search again") { c.search() } }
            Row(icon: "plus", title: "Add a TV by its address") { adding = true }
            if c.tv != nil { Row(icon: "tvoff", title: "Use no TV") { c.forgetTV(); dismiss() } }
            if let wrong { Text(wrong).font(.zSmall).foregroundStyle(Color.zBad).padding(14) }
        }
        .zincSheet().onAppear { c.search() }
        .alert("Add a TV", isPresented: $adding) {
            TextField("192.168.1.20", text: $address).keyboardType(.decimalPad)
            Button("Add") { Task { wrong = await c.add(address: address); if wrong == nil { dismiss() } } }
            Button("Cancel", role: .cancel) {}
        } message: { Text("Its address is in the TV's network settings.") }
    }
}

/// On the TV or here?
struct WhereSheet: View {
    let item: Playable
    var detail: String?
    private let stage = Stage.shared
    var body: some View {
        SheetPage(title: item.title, under: detail) {
            VStack(spacing: 10) {
                Button { stage.sheet = nil; later { stage.toTV(item) } } label: { Label { Text("Play on \(Casting.shared.tvName ?? "TV")") } icon: { Icon("tv", 20) } }.buttonStyle(BigButton())
                Button { later { stage.here(item) }; stage.sheet = nil } label: { Label { Text("Play on this iPhone") } icon: { Icon("phone", 20) } }.buttonStyle(BigButton(kind: .quiet))
            }
            .padding(.horizontal, 12)
        }
        .zincSheet([.height(260), .medium])
    }
}

/// After a sheet has gone.
@MainActor func later(_ what: @escaping () -> Void) { Task { try? await Task.sleep(for: .milliseconds(420)); what() } }

struct ResumeSheet: View {
    let question: Casting.Question
    private var part: Double { Double(question.place) / Double(max(1, question.length)) }
    @Environment(\.dismiss) private var dismiss
    var body: some View {
        SheetPage(title: question.item.title, under: question.onTV ? "On \(Casting.shared.tvName ?? "the TV")" : "On this iPhone") {
            HStack(spacing: 12) {
                VStack(spacing: 10) { VideoPicture(what: question.item.isLocal ? .video(question.item.id) : .none, part: part).frame(height: 96); Button("Resume from \(clock(question.place))") { go(question.place) }.buttonStyle(BigButton()).accessibilityIdentifier("resume") }
                VStack(spacing: 10) { VideoPicture(what: question.item.isLocal ? .video(question.item.id) : .none).frame(height: 96); Button("Start over") { go(0) }.buttonStyle(BigButton(kind: .quiet)).accessibilityIdentifier("startOver") }
            }
            .padding(.horizontal, 12)
            Text("Subtitles and audio stay as you left them.").font(.zSmall).foregroundStyle(Color.zInk2).padding(14)
        }
        .zincSheet([.height(330), .medium])
    }
    private func go(_ at: Int64) {
        dismiss()
        if question.onTV { Casting.shared.send(question.item, at: at) } else { later { Player.shared.open(question.item, at: at) } }
    }
}

struct VideoSheet: View {
    let video: LocalVideo
    private let stage = Stage.shared
    @Environment(\.dismiss) private var dismiss
    var body: some View {
        let p = video.playable
        SheetPage(title: video.title, under: [video.kind, video.width > 0 ? "\(video.width) × \(video.height)" : nil, video.sizeBytes > 0 ? video.sizeBytes.formatted(.byteCount(style: .file)) : nil, video.folder].compactMap { $0 }.joined(separator: " · ")) {
            Row(icon: "tv", title: "Play on \(Casting.shared.tvName ?? "TV")") { dismiss(); later { stage.toTV(p) } }
            Row(icon: "phone", title: "Play on this iPhone") { dismiss(); later { stage.here(p) } }
            Row(icon: "next", title: "Play next") { Queue.shared.videos.insert(p, at: 0); done("Plays next") }
            Row(icon: "list", title: "Add to queue") { Queue.shared.videos.append(p); done("Added to the queue") }
            if Shelf.shared.memory[video.id] != nil { Row(icon: "refresh", title: "Forget the place in this video") { Shelf.shared.forget(video.id); done("Starts from the beginning next time") } }
        }
        .zincSheet()
    }
    private func done(_ s: String) { dismiss(); Casting.shared.say(s) }
}

struct SeriesSheet: View {
    let series: Series
    private let stage = Stage.shared
    var body: some View {
        let next = series.upNext
        SheetPage(title: series.title.isEmpty ? "Series" : series.title, under: "\(series.episodes.count) episodes") {
            if let next { Button { stage.sheet = nil; later { stage.tap(next.video.playable) } } label: { Label { Text("Play \(next.label)") } icon: { Icon("play", 20) } }.buttonStyle(BigButton()).padding(.horizontal, 12).padding(.bottom, 8) }
            ForEach(series.episodes, id: \.video.id) { e in
                let m = Shelf.shared.memory[e.video.id]
                Row(title: e.label, detail: m?.finished == true ? "Seen" : m.flatMap { $0.durationMs > 0 && $0.positionMs > 5_000 ? "\(clock($0.durationMs - $0.positionMs)) left" : nil } ?? (e.video.durationMs > 0 ? clock(e.video.durationMs) : e.video.title), on: e.video.id == next?.video.id) { stage.sheet = nil; later { stage.tap(e.video.playable) } }
            }
        }
        .zincSheet()
    }
}

struct GoOnSheet: View {
    let item: ContinueWatching.Item
    private let stage = Stage.shared
    @Environment(\.dismiss) private var dismiss
    var body: some View {
        SheetPage(title: item.title, under: [item.episode, item.state].compactMap { $0 }.joined(separator: " · ")) {
            Row(icon: "tv", title: "\(item.isNext ? "Play" : "Resume") on \(Casting.shared.tvName ?? "TV")") { dismiss(); later { stage.toTV(item.playable, at: item.positionMs) } }
            Row(icon: "phone", title: "\(item.isNext ? "Play" : "Resume") on this iPhone") { dismiss(); later { stage.here(item.playable, at: item.positionMs) } }
            if !item.isNext { Row(icon: "refresh", title: "Start over") { dismiss(); later { if Casting.shared.tv != nil { stage.toTV(item.playable, at: 0) } else { stage.here(item.playable, at: 0) } } } }
            Row(icon: "x", title: "Remove from Continue watching") { Shelf.shared.forget(item.id); dismiss() }
        }
        .zincSheet()
    }
}

struct ChannelSheet: View {
    let channel: LiveChannel, list: [LiveChannel]
    private let live = Live.shared
    @Environment(\.dismiss) private var dismiss
    var body: some View {
        let t = nowMs(), p = (live.programmes[channel.streamURL] ?? []).filter { $0.endMs > t }
        SheetPage(title: channel.name, under: channel.group) {
            Row(icon: "tv", title: "Play on \(Casting.shared.tvName ?? "TV")") { dismiss(); live.note(channel); later { Stage.shared.needTV { Casting.shared.play(channel, from: list, favourites: live.favourites) } } }
            Row(icon: "phone", title: "Play on this iPhone") { dismiss(); live.note(channel); later { Player.shared.open(Casting.playable(channel)) } }
            Row(icon: live.isFavourite(channel) ? "starfill" : "star", title: live.isFavourite(channel) ? "Remove from favourites" : "Add to favourites") { live.toggle(channel) }
            if !p.isEmpty {
                Heading(text: "On this channel").padding(.horizontal, 14).padding(.top, 12)
                ForEach(p.prefix(12), id: \.startMs) { g in
                    HStack(alignment: .firstTextBaseline, spacing: 14) {
                        Text(Date(timeIntervalSince1970: Double(g.startMs) / 1000), style: .time).monospacedDigit().foregroundStyle(g.startMs <= t ? Color.zHotText : .zInk2).frame(width: 72, alignment: .leading)
                        Text(g.title).lineLimit(2)
                    }
                    .font(.z(15, g.startMs <= t ? .semibold : .regular)).padding(.horizontal, 14).padding(.vertical, 5)
                }
            }
        }
        .zincSheet()
    }
}

struct ShortcutsSheet: View {
    private let shelf = Shelf.shared
    @State private var name = ""
    @State private var link = ""
    @State private var wrong = false
    var body: some View {
        SheetPage(title: "Shortcuts", under: "Sites that you open often.") {
            VStack(spacing: 10) {
                field("Address, like example.com", $link).keyboardType(.URL)
                field("Name (optional)", $name)
                if wrong { Text("This isn't a web address.").font(.zSmall).foregroundStyle(Color.zBad).frame(maxWidth: .infinity, alignment: .leading) }
                Button("Add") {
                    guard case let .page(u)? = WebInput.classify(link) else { wrong = true; return }
                    wrong = false
                    let n = name.trimmingCharacters(in: .whitespaces)
                    shelf.shortcuts.removeAll { $0.url == u.absoluteString }
                    shelf.shortcuts.append(Shortcut(title: n.isEmpty ? WebInput.site(u.absoluteString) ?? u.host ?? link : n, url: u.absoluteString))
                    name = ""; link = ""
                }
                .buttonStyle(BigButton()).disabled(link.isEmpty)
            }
            .padding(.horizontal, 12).padding(.bottom, 10)
            ForEach(shelf.shortcuts) { s in
                HStack {
                    VStack(alignment: .leading) { Text(s.title).font(.zRow); Text(URL(string: s.url)?.host ?? s.url).font(.zSmall).foregroundStyle(Color.zInk2) }
                    Spacer()
                    Button { move(s) } label: { Icon("chevup", 18).foregroundStyle(Color.zIcon).frame(width: 44, height: 48) }.disabled(shelf.shortcuts.first == s).accessibilityLabel("Move \(s.title) up")
                    Button { shelf.shortcuts.removeAll { $0 == s } } label: { Icon("trash", 20).foregroundStyle(Color.zIcon).frame(width: 44, height: 48) }.accessibilityLabel("Remove \(s.title)")
                }
                .padding(.horizontal, 14).frame(minHeight: 56)
            }
        }
        .zincSheet()
    }
    private func move(_ s: Shortcut) { if let i = shelf.shortcuts.firstIndex(of: s), i > 0 { shelf.shortcuts.swapAt(i, i - 1) } }
}

struct QueueSheet: View {
    private let q = Queue.shared
    var body: some View {
        VStack(spacing: 0) {
            SheetHead(title: "Videos queue", under: "\(q.videos.count) videos")
            List {
                ForEach(q.videos) { v in
                    Button { Stage.shared.sheet = nil; later { Stage.shared.tap(v) } } label: { HStack { VideoPicture(what: v.isLocal ? .video(v.id) : .none).frame(width: 84, height: 48); Text(v.title).font(.zRow).lineLimit(2) } }.listRowBackground(Color.clear)
                }
                .onDelete { q.videos.remove(atOffsets: $0) }.onMove { q.videos.move(fromOffsets: $0, toOffset: $1) }
            }
            .listStyle(.plain).scrollContentBackground(.hidden).environment(\.editMode, .constant(.active))
        }
        .zincSheet()
    }
}

/// Subtitles from a file or from OpenSubtitles, and their timing.
struct MissingSubtitles: View {
    let item: Playable
    var onTV = false
    @State private var file = false
    @State private var words = ""
    @State private var found: [OpenSubtitles.Found]?
    @State private var busy = false
    @State private var wrong: String?
    @State private var offset: Int64 = 0
    @Environment(\.dismiss) private var dismiss
    private let choices = Choices.shared
    var body: some View {
        SheetPage(title: "Subtitles", under: item.title) {
            Heading(text: "Timing").padding(.horizontal, 14)
            HStack(spacing: 10) {
                Button("−0.5 s") { set(offset - 500) }.buttonStyle(BigButton(kind: .quiet)).accessibilityLabel("Half a second earlier")
                Text(String(format: "%+.1f s", Double(offset) / 1000)).font(.z(17, .bold)).monospacedDigit().frame(minWidth: 78)
                Button("+0.5 s") { set(offset + 500) }.buttonStyle(BigButton(kind: .quiet)).accessibilityLabel("Half a second later")
            }
            .padding(.horizontal, 12)
            if onTV { Text("On a TV this works with your own files. The video loads again once you close this.").font(.zSmall).foregroundStyle(Color.zInk2).padding(.horizontal, 14) }
            Row(icon: "file", title: "Add a file", detail: "SRT, WebVTT or ASS") { file = true }.padding(.top, 8)
            Heading(text: "Search online").padding(.horizontal, 14).padding(.top, 8)
            if choices.openSubtitlesKey.isEmpty { Text("Add your free OpenSubtitles key in Settings › More settings first.").font(.zSmall).foregroundStyle(Color.zInk2).padding(.horizontal, 14) }
            else {
                HStack(spacing: 8) { field("Film or episode", $words).onSubmit(search); Button { search() } label: { Icon("search", 22).foregroundStyle(.white).frame(width: 52, height: 52).background(.zButton, in: Circle()) }.accessibilityLabel("Search") }.padding(.horizontal, 12)
                if busy { ProgressView().frame(maxWidth: .infinity).padding() }
                if let found, !busy {
                    if found.isEmpty { Text("Nothing found. Try the film's original name.").foregroundStyle(Color.zInk2).padding(14) }
                    ForEach(found) { f in Row(title: f.name, detail: [f.language.flatMap(Languages.name), "\(f.downloads.formatted()) downloads", f.trusted ? "trusted" : nil, f.byMachine ? "translated by machine" : nil].compactMap { $0 }.joined(separator: " · ")) { get(f) } }
                }
            }
            if let wrong { Text(wrong).font(.zSmall).foregroundStyle(Color.zBad).padding(14) }
        }
        .zincSheet([.large])
        .onAppear { offset = Shelf.shared.memory[item.id]?.subtitleOffsetMs ?? 0; words = item.title }
        .onDisappear { if changed { onTV ? Casting.shared.change("Changing the subtitles") {} : Player.shared.refreshSubtitles() } }
        .fileImporter(isPresented: $file, allowedContentTypes: [.text, .data]) { r in
            guard case let .success(u) = r else { return }
            let s = u.startAccessingSecurityScopedResource(); defer { if s { u.stopAccessingSecurityScopedResource() } }
            do { try SubtitleFiles.shared.add(Data(contentsOf: u), name: u.deletingPathExtension().lastPathComponent, to: item.id); changed = true; dismiss() } catch { wrong = (error as? Trouble)?.text ?? "This file can't be opened." }
        }
    }
    @State private var changed = false
    private func set(_ ms: Int64) {
        offset = min(30_000, max(-30_000, ms)); Feel.click()
        Shelf.shared.memory.change(item.id, now: nowMs()) { $0.subtitleOffsetMs = offset }
        if onTV { changed = SubtitleFiles.shared.chosen(item.id) != nil }
    }
    private func search() {
        busy = true; wrong = nil
        Task { defer { busy = false }; do { found = try await OpenSubtitles(key: choices.openSubtitlesKey).search(words, languages: [Shelf.shared.memory.textLanguage, "en"].compactMap { $0 }) } catch { wrong = (error as? Trouble)?.text } }
    }
    private func get(_ f: OpenSubtitles.Found) {
        busy = true; wrong = nil
        Task { defer { busy = false }; do { let d = try await OpenSubtitles(key: choices.openSubtitlesKey).download(f); try SubtitleFiles.shared.add(d, name: f.name, language: f.language, to: item.id); changed = true; dismiss() } catch { wrong = (error as? Trouble)?.text } }
    }
}
