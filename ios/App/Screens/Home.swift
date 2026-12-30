import SwiftUI
import ZincCastKit

/// The field at the top of Home and the Browser's start.
struct SearchField: View {
    let hint: String
    @Binding var text: String
    var icon = "search"
    var submit: () -> Void = {}
    @FocusState private var on: Bool
    var body: some View {
        HStack(spacing: 12) {
            Icon(icon, 20).foregroundStyle(Color.zIcon)
            TextField("", text: $text, prompt: Text(hint).foregroundStyle(Color.zInk2)).font(.z(16, .medium)).focused($on).submitLabel(.go)
                .autocorrectionDisabled().textInputAutocapitalization(.never).onSubmit(submit).accessibilityLabel(hint)
            if !text.isEmpty { Button { text = "" } label: { Icon("x", 18).foregroundStyle(Color.zInk2).frame(width: 36, height: 44) }.accessibilityLabel("Clear") }
        }
        .padding(.leading, 20).padding(.trailing, text.isEmpty ? 20 : 8).frame(minHeight: 52).contentShape(Capsule()).onTapGesture { on = true }
        .glass(Capsule())
    }
}

struct HomePage: View {
    @State private var text = ""
    private let stage = Stage.shared, shelf = Shelf.shared, library = Library.shared, live = Live.shared, casting = Casting.shared
    @Environment(\.horizontalSizeClass) private var wide

    private var items: [ContinueWatching.Item] {
        ContinueWatching.of(videos: library.videos, library: library.grouped, memory: shelf.memory, casts: shelf.casts, isChannel: { live.isChannel($0) }, max: 13).filter { $0.id != casting.item?.id }
    }

    var body: some View {
        let list = items, words = text.trimmingCharacters(in: .whitespaces)
        ScrollViewReader { reader in
            ScrollView {
                VStack(alignment: .leading, spacing: 26) {
                    if words.isEmpty {
                        if let f = list.first { Featured(item: f) } else { Welcome() }
                        if list.count > 1 {
                            VStack(alignment: .leading, spacing: 8) { Heading(text: "Continue watching"); rail { ForEach(list.dropFirst()) { ContinueCard(item: $0) } } }
                        }
                        Shortcuts()
                        if !live.favourites.isEmpty {
                            VStack(alignment: .leading, spacing: 8) {
                                Heading(text: "Favourite channels", link: "All") { stage.place = .live }
                                rail { ForEach(live.favourites.prefix(12)) { c in ChannelTile(channel: c, list: live.favourites).frame(width: 128) } }
                            }
                        }
                    } else { Found(words: words) { stage.search(text); text = "" } }
                }
                .padding(.horizontal, 20).padding(.top, 72).padding(.bottom, 130).frame(maxWidth: 760).frame(maxWidth: .infinity).id("top")
            }
            .scrollDismissesKeyboard(.immediately)
            .onChange(of: stage.tops) { withAnimation { reader.scrollTo("top", anchor: .top) } }
        }
        .overlay(alignment: .top) {
            HStack(spacing: 10) {
                SearchField(hint: "Search or type URL", text: $text) { stage.search(text); text = "" }
                RoundButton(icon: "gear", says: "Settings", size: 52) { stage.settings = true }
            }
            .padding(.horizontal, 20).padding(.top, 8).frame(maxWidth: 760)
        }
    }

    private func rail<C: View>(@ViewBuilder _ c: () -> C) -> some View {
        ScrollView(.horizontal, showsIndicators: false) { HStack(alignment: .top, spacing: 12) { c() }.padding(.horizontal, 20) }.padding(.horizontal, -20)
    }
}

/// Before there is anything to go on with.
private struct Welcome: View {
    private let casting = Casting.shared, stage = Stage.shared
    var body: some View {
        VStack(alignment: .leading, spacing: 14) {
            HStack(spacing: 14) {
                Loader(part: .round, size: 64)
                VStack(alignment: .leading, spacing: 3) {
                    Text("Play it on your TV").font(.z(21, .bold, relativeTo: .title2))
                    Text("Your videos, live TV and videos from websites.").font(.zSmall).foregroundStyle(Color.zInk2)
                }
            }
            HStack(spacing: 10) {
                if casting.tv == nil { Button { stage.open(.tvs) } label: { Label { Text("Choose a TV") } icon: { Icon("tv", 20) } }.buttonStyle(BigButton()) }
                Button { stage.place = .videos } label: { Label { Text("Your videos") } icon: { Icon("videos", 20) } }.buttonStyle(BigButton(kind: casting.tv == nil ? .quiet : .main))
            }
        }
        .padding(20).background(Color.zCard, in: RoundedRectangle(cornerRadius: 26)).overlay(RoundedRectangle(cornerRadius: 26).strokeBorder(Color.white.opacity(0.07)))
    }
}

func ago(_ ms: Int64) -> String {
    let m = max(0, nowMs() - ms) / 60_000
    return m < 2 ? "just now" : m < 60 ? "\(m) min ago" : m < 1440 ? "\(m / 60) h ago" : m < 2880 ? "yesterday" : "\(m / 1440) days ago"
}

extension ContinueWatching.Item {
    var playable: Playable { Playable(id: id, title: title) }
    @MainActor var state: String { isNext ? "Next episode" : leftMs.map { "\(clock($0)) left" } ?? "" }
}

private struct Featured: View {
    let item: ContinueWatching.Item
    private let stage = Stage.shared, casting = Casting.shared
    var body: some View {
        VStack(alignment: .leading, spacing: 0) {
            Button { Feel.tap(); stage.open(.goOn(item)) } label: {
                VStack(alignment: .leading, spacing: 0) {
                    Thumb(what: item.video.map { .video($0.id) } ?? .none).frame(height: 176)
                    VStack(alignment: .leading, spacing: 7) {
                        HStack(spacing: 7) { Text("/").foregroundStyle(Color.zHot); Text(item.isNext ? "Next episode" : "Paused \(ago(item.at)) · \(item.tvName.map { "On " + TVNames.short($0) } ?? "On this iPhone")") }.font(.z(13, .semibold, relativeTo: .footnote))
                        Text([item.title, item.episode].compactMap { $0 }.joined(separator: " ")).font(.z(22, .bold, relativeTo: .title2)).lineLimit(2).multilineTextAlignment(.leading)
                        if let f = item.fraction { HStack(spacing: 12) { HowFar(part: f); Text(item.state).font(.z(13.5, .medium, relativeTo: .footnote)).foregroundStyle(Color.zInk2).monospacedDigit() } }
                    }
                    .padding(.horizontal, 20).padding(.top, 16)
                }
                .contentShape(Rectangle())
            }
            .buttonStyle(.plain)
            HStack(spacing: 10) {
                Button { stage.toTV(item.playable, at: item.positionMs) } label: { Label { Text(item.isNext ? "Play on TV" : "Resume on TV") } icon: { Icon("tv", 20) } }.buttonStyle(BigButton()).layoutPriority(1).accessibilityIdentifier("resumeTV")
                Button { stage.here(item.playable, at: item.positionMs) } label: { Label { Text("On iPhone") } icon: { Icon("phone", 20) } }.buttonStyle(BigButton(kind: .quiet)).accessibilityIdentifier("resumeHere")
            }
            .padding(20)
        }
        .background(Color.zCard).clipShape(RoundedRectangle(cornerRadius: 26))
        .overlay(RoundedRectangle(cornerRadius: 26).strokeBorder(LinearGradient(colors: [.white.opacity(0.2), .white.opacity(0.05)], startPoint: .top, endPoint: .bottom), lineWidth: 0.8))
    }
}

private struct ContinueCard: View {
    let item: ContinueWatching.Item
    var body: some View {
        Button { Feel.tap(); if Choices.shared.tapPlays { if Casting.shared.tv != nil { Stage.shared.toTV(item.playable, at: item.positionMs) } else { Stage.shared.here(item.playable, at: item.positionMs) } } else { Stage.shared.open(.goOn(item)) } } label: {
            VStack(alignment: .leading, spacing: 3) {
                VideoPicture(what: item.video.map { .video($0.id) } ?? .none, length: item.durationMs, part: item.fraction).frame(width: 172, height: 97)
                Text(item.title).font(.z(15, .semibold)).lineLimit(1).padding(.top, 5)
                Text([item.episode, item.state].compactMap { $0 }.joined(separator: " · ")).font(.zSmall).foregroundStyle(Color.zInk2).lineLimit(1)
            }
            .frame(width: 172)
        }
        .buttonStyle(Press()).simultaneousGesture(LongPressGesture().onEnded { _ in Feel.press(); Stage.shared.open(.goOn(item)) })
        .accessibilityAction(named: "More options") { Stage.shared.open(.goOn(item)) }
    }
}

struct VideoPicture: View {
    let what: Thumb.What
    var length: Int64 = 0
    var part: Double?
    var body: some View {
        Thumb(what: what)
            .overlay(alignment: .bottomTrailing) { if length > 0 { Text(clock(length)).font(.z(12, .semibold, relativeTo: .caption)).monospacedDigit().foregroundStyle(.white).padding(.horizontal, 7).padding(.vertical, 3).background(.black.opacity(0.62), in: RoundedRectangle(cornerRadius: 7)).padding(7).padding(.bottom, part == nil ? 0 : 3) } }
            .overlay(alignment: .bottom) { if let part { HowFar(part: part, height: 3.5) } }
            .clipShape(RoundedRectangle(cornerRadius: 16))
    }
}

private struct Shortcuts: View {
    private let shelf = Shelf.shared, stage = Stage.shared
    var body: some View {
        VStack(alignment: .leading, spacing: 10) {
            Heading(text: "Shortcuts", link: shelf.shortcuts.isEmpty ? nil : "Edit") { stage.open(.shortcuts) }
            ShortcutGrid()
        }
    }
}

struct ShortcutGrid: View {
    private let shelf = Shelf.shared, stage = Stage.shared
    var body: some View {
        LazyVGrid(columns: [GridItem(.adaptive(minimum: 76), spacing: 8)], spacing: 16) {
            ForEach(shelf.shortcuts) { s in
                Button { Feel.tap(); if let u = URL(string: s.url) { Web.shared.open(u, new: true); stage.place = .browser } } label: { tile(s.title) { Text(letters(s.title)).font(.z(18, .bold)) } }
            }
            Button { Feel.tap(); stage.open(.shortcuts) } label: { tile("Add") { Icon("plus", 24) } }.accessibilityLabel("Add a shortcut")
        }
        .buttonStyle(Press())
    }
    private func tile<C: View>(_ name: String, @ViewBuilder _ c: () -> C) -> some View {
        VStack(spacing: 8) {
            c().foregroundStyle(Color.zInk).frame(width: 60, height: 60).background(Color.zTile, in: RoundedRectangle(cornerRadius: 18)).overlay(RoundedRectangle(cornerRadius: 18).strokeBorder(Color.white.opacity(0.1), lineWidth: 0.8))
            Text(name).font(.zSmall).foregroundStyle(Color.zInk2).lineLimit(1)
        }
    }
}

/// "OR" for "Open Reel".
func letters(_ s: String) -> String {
    let w = s.split { !$0.isLetter && !$0.isNumber }
    return (w.count > 1 ? w.prefix(2).compactMap(\.first).map(String.init).joined() : String(s.prefix(1))).uppercased()
}

/// What the app itself has for the words typed at the top; the web comes last.
private struct Found: View {
    let words: String, web: () -> Void
    @State private var channels: [LiveChannel] = []
    private let stage = Stage.shared
    var body: some View {
        let videos = (Library.shared.videos ?? []).filter { $0.title.localizedCaseInsensitiveContains(words) }.prefix(6), songs = (Music.shared.songs ?? []).filter { $0.title.localizedCaseInsensitiveContains(words) || $0.artist.localizedCaseInsensitiveContains(words) }.prefix(5)
        VStack(alignment: .leading, spacing: 4) {
            Row(icon: "browser", title: "Search the web for “\(words)”", end: "chevright", action: web)
            if !videos.isEmpty { Heading(text: "Videos").padding(.top, 10); ForEach(videos) { v in Row(icon: "videos", title: v.title, detail: v.durationMs > 0 ? clock(v.durationMs) : v.kind) { stage.tap(v.playable) } } }
            if !channels.isEmpty { Heading(text: "Channels").padding(.top, 10); ForEach(channels) { c in ChannelRow(channel: c, list: channels) } }
            if !songs.isEmpty { Heading(text: "Music").padding(.top, 10); ForEach(songs) { s in Row(icon: "music", title: s.title, detail: s.artist) { Music.shared.play(Array(songs), at: songs.firstIndex(of: s) ?? 0); stage.open(.nowPlaying) } } }
        }
        .task(id: words) {
            try? await Task.sleep(for: .milliseconds(150))
            if !Task.isCancelled { channels = await Live.shared.find(words, most: 8) }
        }
    }
}

extension LocalVideo { var playable: Playable { Playable(id: id, title: title) } }
