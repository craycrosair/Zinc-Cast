import SwiftUI
import ZincCastKit

struct MusicPage: View {
    private let music = Music.shared, stage = Stage.shared, choices = Choices.shared
    @State private var words = ""
    @State private var tab = 0
    @State private var open: Group?
    struct Group: Identifiable, Hashable { var name: String, artist: String?, songs: [Song]; var id: String { name + "|" + (artist ?? "") } }

    private var songs: [Song] {
        let l = (music.songs ?? []).filter { words.isEmpty || $0.title.localizedCaseInsensitiveContains(words) || $0.artist.localizedCaseInsensitiveContains(words) || $0.album.localizedCaseInsensitiveContains(words) }
        return switch choices.musicSort { case "RECENT": l.sorted { $0.added > $1.added }; case "ARTIST": l.sorted { ($0.artist, $0.title) < ($1.artist, $1.title) }; default: l.sorted { $0.title.localizedStandardCompare($1.title) == .orderedAscending } }
    }

    var body: some View {
        let l = songs
        ScrollView {
            LazyVStack(alignment: .leading, spacing: 12) {
                Text("Music").font(.zTitle).accessibilityAddTraits(.isHeader)
                if music.songs?.isEmpty == false {
                    HStack(spacing: 10) {
                        SearchField(hint: "Songs, albums, artists", text: $words)
                        Menu { ForEach([("TITLE", "Title"), ("ARTIST", "Artist"), ("RECENT", "Newest")], id: \.0) { k, n in Button { choices.musicSort = k } label: { if choices.musicSort == k { Label(n, systemImage: "checkmark") } else { Text(n) } } } } label: { Icon("sort", 22).foregroundStyle(Color.zInk).frame(width: 52, height: 52).glass(Circle()) }.accessibilityLabel("Sort")
                    }
                    if !music.shown, let s = music.song {
                        Row(icon: "play", title: s.title, detail: "Tap to go on" + (music.position > 0 ? " at \(clock(music.position))" : "")) { music.set(playing: true) }.background(Color.zCard, in: RoundedRectangle(cornerRadius: 18))
                    }
                    HStack(spacing: 8) { ForEach(Array(["Songs", "Albums", "Artists"].enumerated()), id: \.offset) { n, t in Chip(text: t, on: tab == n) { tab = n } } }
                    if l.isEmpty { Nothing(icon: "search", title: "Nothing matches", button: "Clear search") { words = "" } }
                    switch tab {
                    case 0:
                        if !l.isEmpty { PlayButtons(songs: l) }
                        ForEach(l) { s in SongRow(song: s) { music.play(l, at: l.firstIndex(of: s) ?? 0) } }
                    case 1: grid(Dictionary(grouping: l, by: { $0.album + "|" + $0.artist }).values.map { Group(name: $0[0].album, artist: $0[0].artist, songs: $0) }, round: false)
                    default: grid(Dictionary(grouping: l, by: \.artist).map { Group(name: $0.key, artist: nil, songs: $0.value) }, round: true)
                    }
                } else { state }
            }
            .padding(.horizontal, 20).padding(.top, 10).padding(.bottom, 130).frame(maxWidth: 900).frame(maxWidth: .infinity)
        }
        .scrollDismissesKeyboard(.immediately).onAppear { if music.songs == nil { music.load() } }
        .sheet(item: $open) { g in
            SheetPage(title: g.name, under: [g.artist, "\(g.songs.count) songs", clock(g.songs.reduce(0) { $0 + $1.durationMs })].compactMap { $0 }.joined(separator: " · ")) {
                PlayButtons(songs: g.songs).padding(.horizontal, 12)
                ForEach(g.songs) { s in SongRow(song: s) { music.play(g.songs, at: g.songs.firstIndex(of: s) ?? 0) }.padding(.horizontal, 12) }
            }
            .zincSheet([.large])
        }
    }

    private func grid(_ g: [Group], round: Bool) -> some View {
        LazyVGrid(columns: [GridItem(.adaptive(minimum: 104), spacing: 12)], alignment: .leading, spacing: 18) {
            ForEach(g.sorted { $0.name.localizedStandardCompare($1.name) == .orderedAscending }) { x in
                Button { Feel.tap(); open = x } label: {
                    VStack(alignment: .leading, spacing: 4) {
                        Thumb(what: .cover(x.songs[0]), icon: "music").aspectRatio(1, contentMode: .fit).clipShape(RoundedRectangle(cornerRadius: round ? 80 : 16))
                        Text(x.name).font(.z(14.5, .semibold)).lineLimit(1).padding(.top, 4)
                        Text(x.artist ?? "\(x.songs.count) songs").font(.zSmall).foregroundStyle(Color.zInk2).lineLimit(1)
                    }
                }
                .buttonStyle(Press())
            }
        }
    }

    @ViewBuilder private var state: some View {
        if music.songs == nil { ProgressView().frame(maxWidth: .infinity, minHeight: 200) }
        else if music.asked == .notDetermined { Nothing(icon: "music", title: "Show your music", text: "Zinc Cast lists the songs on this iPhone. Nothing leaves your phone.", button: "Allow access") { music.load(ask: true) }.padding(.top, 40) }
        else { Nothing(icon: "music", title: "No music on this iPhone", text: "Songs you bought or copied appear here. Those from an Apple Music subscription are protected and play only in Apple's app. You can also put music files into Zinc Cast's folder in Files.", button: "Search again") { music.load() }.padding(.top, 40) }
    }
}

private struct PlayButtons: View {
    let songs: [Song]
    var body: some View {
        HStack(spacing: 10) {
            Button { Music.shared.play(songs, at: 0) } label: { Label { Text("Play") } icon: { Icon("play", 20) } }.buttonStyle(BigButton())
            Button("Shuffle") { Music.shared.play(songs, at: Int.random(in: songs.indices), mixed: true) }.buttonStyle(BigButton(kind: .quiet))
        }
    }
}

private struct SongRow: View {
    let song: Song, play: () -> Void
    var body: some View {
        let on = Music.shared.shown && Music.shared.song?.id == song.id
        HStack(spacing: 0) {
            Button { Feel.tap(); play() } label: {
                HStack(spacing: 14) {
                    Thumb(what: .cover(song), icon: "music").frame(width: 50, height: 50).clipShape(RoundedRectangle(cornerRadius: 12))
                    VStack(alignment: .leading, spacing: 2) { Text(song.title).font(.zRow).foregroundStyle(on ? Color.zHotText : .zInk).lineLimit(1); Text("\(song.artist) · \(song.album)").font(.zSmall).foregroundStyle(Color.zInk2).lineLimit(1) }
                    Spacer(minLength: 0)
                    if song.durationMs > 0 { Text(clock(song.durationMs)).font(.zSmall).monospacedDigit().foregroundStyle(Color.zInk3) }
                }
                .contentShape(Rectangle())
            }
            .buttonStyle(Press())
            Menu {
                Button("Play next") { Music.shared.queue.add([song], next: true); Casting.shared.say("Plays next") }
                Button("Add to queue") { Music.shared.queue.add([song]); Casting.shared.say("Added to the queue") }
                Button("Play on TV") { Stage.shared.needTV { Music.shared.play([song], at: 0, tv: true) } }
            } label: { Icon("more", 20).foregroundStyle(Color.zIcon).frame(width: 44, height: 50) }.accessibilityLabel("Options for \(song.title)")
        }
        .frame(minHeight: 60)
    }
}

struct NowPlayingSheet: View {
    private let m = Music.shared, c = Casting.shared
    @State private var scrub: Int64?
    @State private var queue = false
    @State private var sleep = false
    @State private var glow = Color.zGlow
    var body: some View {
        if let s = m.song {
            TimelineView(.periodic(from: .now, by: 0.5)) { _ in
                let at = scrub ?? (m.onTV ? c.position() : m.position)
                VStack(spacing: 18) {
                    SheetHead(title: m.onTV ? c.tvName ?? "TV" : "This iPhone")
                    Thumb(what: .cover(s), icon: "music").aspectRatio(1, contentMode: .fit).frame(maxWidth: 340).clipShape(RoundedRectangle(cornerRadius: 24)).shadow(color: .black.opacity(0.4), radius: 24, y: 10).padding(.horizontal, 30)
                    VStack(spacing: 4) { Text(s.title).font(.z(21, .bold)).lineLimit(2).multilineTextAlignment(.center); Text("\(s.artist) · \(s.album)").foregroundStyle(Color.zInk2).lineLimit(1); if let t = m.trouble { Text(t).font(.zSmall).foregroundStyle(Color.zBad) } }.padding(.horizontal, 24)
                    VStack(spacing: 0) {
                        Bar(part: m.length > 0 ? Double(at) / Double(m.length) : 0) { scrub = Int64($0 * Double(m.length)) } done: { if let x = scrub { m.seek(x) }; scrub = nil }
                        HStack { Text(clock(at)); Spacer(); Text("−" + clock(max(0, m.length - at))) }.font(.zSmall).monospacedDigit().foregroundStyle(Color.zInk2)
                    }
                    .padding(.horizontal, 28)
                    HStack(spacing: 30) {
                        RoundButton(icon: "prev", says: "Previous", size: 60) { m.previous() }
                        Button { Feel.press(); m.set(playing: !m.playing) } label: { Icon(m.playing ? "pause" : "play", 34).foregroundStyle(.white).frame(width: 82, height: 82).background(.zButton, in: Circle()) }.buttonStyle(Press()).accessibilityLabel(m.playing ? "Pause" : "Play")
                        RoundButton(icon: "next", says: "Next", size: 60) { m.next() }
                    }
                    HStack(spacing: 6) {
                        tool("rotate", m.queue.isMixed ? "Shuffled" : "Shuffle", m.queue.isMixed) { m.queue.mix(!m.queue.isMixed) }
                        tool("refresh", m.queue.again == .off ? "Repeat" : m.queue.again == .all ? "All" : "One", m.queue.again != .off) { m.queue.again = m.queue.again == .off ? .all : m.queue.again == .all ? .one : .off }
                        tool(m.onTV ? "phone" : "tv", m.onTV ? "iPhone" : "TV", false) { if m.onTV { m.move(toTV: false) } else { Stage.shared.needTV { m.move(toTV: true) } } }
                        tool("list", "Queue", false) { queue = true }
                        tool("clock", m.sleepAt == nil ? "Sleep" : "\(max(1, Int((m.sleepAt?.timeIntervalSinceNow ?? 0) / 60))) min", m.sleepAt != nil) { sleep = true }
                    }
                    .padding(.horizontal, 14)
                    Spacer(minLength: 0)
                }
            }
            .background(LinearGradient(colors: [glow.opacity(0.35), glow.opacity(0.1)], startPoint: .top, endPoint: .bottom).ignoresSafeArea())
            .zincSheet([.large])
            .task(id: s.id) { glow = await Thumbs.shared.picture(s.id) { await m.cover(s, side: 400) }?.mood ?? .zGlow }
            .sheet(isPresented: $queue) { MusicQueue() }
            .sheet(isPresented: $sleep) { SleepSheet(now: m.sleepAt) { m.sleep(minutes: $0) } }
        }
    }
    private func tool(_ icon: String, _ text: String, _ on: Bool, _ run: @escaping () -> Void) -> some View {
        Button { Feel.tap(); run() } label: { VStack(spacing: 5) { Icon(icon, 21); Text(text).font(.zTiny).lineLimit(1).minimumScaleFactor(0.7) }.foregroundStyle(on ? Color.zHotText : .zInk).frame(maxWidth: .infinity, minHeight: 56) }.buttonStyle(Press())
    }
}

private struct MusicQueue: View {
    private let m = Music.shared
    var body: some View {
        VStack(spacing: 0) {
            SheetHead(title: "Queue", under: "\(m.queue.items.count) songs")
            List {
                ForEach(Array(m.queue.items.enumerated()), id: \.offset) { n, s in
                    Button { m.go(n) } label: { VStack(alignment: .leading) { Text(s.title).font(.zRow).foregroundStyle(n == m.queue.index ? Color.zHotText : .zInk); Text(s.artist).font(.zSmall).foregroundStyle(Color.zInk2) } }.listRowBackground(Color.clear)
                }
                .onDelete { for i in $0.sorted(by: >) { m.queue.remove(at: i) } }
                .onMove { from, to in if let f = from.first { m.queue.move(from: f, to: to > f ? to - 1 : to) } }
            }
            .listStyle(.plain).scrollContentBackground(.hidden).environment(\.editMode, .constant(.active))
        }
        .zincSheet()
    }
}
