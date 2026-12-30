import SwiftUI
import UniformTypeIdentifiers
import ZincCastKit
import ZincCore

extension Live {
    /// Channels with these words in their names, from all playlists.
    func find(_ words: String, most: Int) async -> [LiveChannel] {
        let all = lists.compactMap { channels[$0.id] }
        return await Task.detached {
            var out: [LiveChannel] = [], seen = Set<String>()
            for l in all { for c in l where c.name.range(of: words, options: [.caseInsensitive, .diacriticInsensitive]) != nil && seen.insert(c.streamURL).inserted { out.append(c); if out.count >= most { return out } } }
            return out
        }.value
    }
}

struct LivePage: View {
    private let live = Live.shared, stage = Stage.shared
    @State private var words = ""
    @State private var found: [LiveChannel] = []
    /// "" is Favourites, else a playlist's id.
    @State private var list = ""
    @State private var group: String?

    var body: some View {
        ScrollView {
            LazyVStack(alignment: .leading, spacing: 14) {
                HStack {
                    Text("Live TV").font(.zTitle).accessibilityAddTraits(.isHeader)
                    Spacer()
                    if !live.lists.isEmpty { Button { stage.open(.playlists) } label: { Icon("more", 24).foregroundStyle(Color.zInk).frame(width: 48, height: 48) }.accessibilityLabel("Playlists").accessibilityIdentifier("playlists") }
                }
                if live.lists.isEmpty { empty } else { content }
            }
            .padding(.horizontal, 20).padding(.top, 10).padding(.bottom, 130).frame(maxWidth: 900).frame(maxWidth: .infinity)
        }
        .scrollDismissesKeyboard(.immediately)
        .task(id: words) { try? await Task.sleep(for: .milliseconds(160)); if !Task.isCancelled { found = words.isEmpty ? [] : await live.find(words, most: 200) } }
        .onAppear { live.load(); if list.isEmpty, live.favourites.isEmpty, let l = live.lists.first { list = l.id } }
        .onChange(of: live.lists.count) { old, new in if new > old, let l = live.lists.last { list = l.id; group = nil } else if !live.lists.contains(where: { $0.id == list }) { list = "" } }
    }

    private var empty: some View {
        Nothing(icon: "live", title: "Add your own playlist", text: "Zinc Cast doesn't provide TV channels. Add a playlist (M3U) you have the right to use.", button: "Add playlist") { stage.open(.addPlaylist) }.padding(.top, 60)
    }

    @ViewBuilder private var content: some View {
        SearchField(hint: "Search channels", text: $words)
        if !words.isEmpty {
            if found.isEmpty { Text("No channel has “\(words)” in its name.").foregroundStyle(Color.zInk2).padding(.vertical, 20) }
            ForEach(found) { ChannelRow(channel: $0, list: found) }
        } else {
            chips
            if list.isEmpty { favourites } else { channels }
        }
    }

    private var chips: some View {
        let chosen = live.channels[list] ?? []
        return VStack(alignment: .leading, spacing: 10) {
            strip {
                Chip(text: "Favourites", on: list.isEmpty) { list = ""; group = nil }
                ForEach(live.lists) { l in Chip(text: live.lists.count == 1 ? "All" : l.title, on: list == l.id && (live.lists.count > 1 || group == nil)) { list = l.id; group = nil } }
                if live.lists.count == 1 { groups(live.channels[live.lists[0].id] ?? []) { list = live.lists[0].id } }
            }
            if live.lists.count > 1, !list.isEmpty { strip { Chip(text: "All", on: group == nil) { group = nil }; groups(chosen) {} } }
        }
    }
    private func strip<C: View>(@ViewBuilder _ c: () -> C) -> some View { ScrollView(.horizontal, showsIndicators: false) { LazyHStack(spacing: 8) { c() }.padding(.horizontal, 20) }.frame(height: 44).padding(.horizontal, -20) }
    @ViewBuilder private func groups(_ c: [LiveChannel], _ before: @escaping () -> Void) -> some View {
        let l = GroupNames.of(c)
        if l.count > 1 { ForEach(l, id: \.self) { g in Chip(text: g, on: !list.isEmpty && group == g) { before(); group = g } } }
    }

    @ViewBuilder private var favourites: some View {
        let f = live.favourites, r = live.recents
        if f.isEmpty { Text("Channels that you give a star wait here.").foregroundStyle(Color.zInk2).padding(.vertical, 8) }
        LazyVGrid(columns: [GridItem(.adaptive(minimum: 106), spacing: 10)], alignment: .leading, spacing: 14) { ForEach(f) { ChannelTile(channel: $0, list: f) } }
        if !r.isEmpty { Heading(text: "Recent").padding(.top, 8); ForEach(r) { ChannelRow(channel: $0, list: r) } }
    }

    @ViewBuilder private var channels: some View {
        if let p = live.progress[list], live.channels[list] == nil {
            VStack(spacing: 16) { Loader(size: 92); Text(p).foregroundStyle(Color.zInk2); Button("Cancel") { live.cancel(list) }.buttonStyle(BigButton(kind: .quiet)).frame(maxWidth: 180) }.frame(maxWidth: .infinity).padding(.top, 40)
        } else if let t = live.trouble[list] {
            Nothing(icon: "tvoff", title: live.channels[list] == nil ? "Playlist not loaded" : "Couldn't refresh this playlist", text: t, button: "Try again") { live.refresh(list) }
        }
        if let all = live.channels[list] {
            let shown = group == nil ? all : all.filter { ($0.group ?? GroupNames.none) == group }
            ForEach(shown) { ChannelRow(channel: $0, list: shown) }
        }
    }
}

private enum GroupNames {
    static let none = "Uncategorised"
    @MainActor private static var last: (first: String, count: Int, names: [String]) = ("", -1, [])
    @MainActor static func of(_ c: [LiveChannel]) -> [String] {
        let key = (c.first?.streamURL ?? "") + (c.last?.streamURL ?? "")
        if last.first == key, last.count == c.count { return last.names }
        var seen = Set<String>(), out: [String] = []
        for x in c { let g = x.group.flatMap { $0.isEmpty ? nil : $0 } ?? none; if seen.insert(g).inserted { out.append(g) } }
        if let i = out.firstIndex(of: none) { out.append(out.remove(at: i)) }
        last = (key, c.count, out)
        return out
    }
}

struct ChannelTile: View {
    let channel: LiveChannel, list: [LiveChannel]
    var body: some View {
        let on = Casting.shared.item?.id == channel.streamURL
        Button { Feel.tap(); Stage.shared.tap(channel, in: list) } label: {
            VStack(alignment: .leading, spacing: 5) {
                Thumb(what: channel.logoURL.map { .web($0) } ?? .none, icon: "live", fit: true)
                    .overlay(alignment: .bottomLeading) { Text(channel.name).font(.z(13.5, .bold, relativeTo: .footnote)).lineLimit(2).multilineTextAlignment(.leading).padding(8).frame(maxWidth: .infinity, alignment: .leading).background(LinearGradient(colors: [.clear, .black.opacity(0.7)], startPoint: .top, endPoint: .bottom)).foregroundStyle(.white) }
                    .aspectRatio(4 / 3, contentMode: .fit).clipShape(RoundedRectangle(cornerRadius: 16)).overlay { RoundedRectangle(cornerRadius: 16).strokeBorder(on ? Color.zHot : .white.opacity(0.08), lineWidth: on ? 2 : 0.8) }
                Text(on ? "On the TV" : Live.shared.now(channel)?.title ?? channel.group ?? " ").font(.zSmall).foregroundStyle(on ? Color.zHotText : .zInk2).lineLimit(1)
            }
        }
        .buttonStyle(Press()).simultaneousGesture(LongPressGesture().onEnded { _ in Feel.press(); Stage.shared.open(.channel(channel, list)) })
        .accessibilityAction(named: "More options") { Stage.shared.open(.channel(channel, list)) }
    }
}

struct ChannelRow: View {
    let channel: LiveChannel, list: [LiveChannel]
    private let live = Live.shared
    var body: some View {
        let on = Casting.shared.item?.id == channel.streamURL, star = live.isFavourite(channel)
        HStack(spacing: 0) {
            Button { Feel.tap(); Stage.shared.tap(channel, in: list) } label: {
                HStack(spacing: 14) {
                    Group {
                        if let l = channel.logoURL { Thumb(what: .web(l), icon: "live", fit: true) } else { Text(letters(channel.name)).font(.z(15, .bold)).frame(maxWidth: .infinity, maxHeight: .infinity).background(Color.zTile) }
                    }
                    .frame(width: 50, height: 50).clipShape(RoundedRectangle(cornerRadius: 13))
                    VStack(alignment: .leading, spacing: 2) {
                        Text(channel.name).font(.zRow).lineLimit(1).foregroundStyle(on ? Color.zHotText : .zInk)
                        Text(on ? "On the TV" : live.now(channel)?.title ?? channel.group ?? "Uncategorised").font(.zSmall).foregroundStyle(Color.zInk2).lineLimit(1)
                    }
                    Spacer(minLength: 0)
                }
                .contentShape(Rectangle())
            }
            .buttonStyle(Press()).simultaneousGesture(LongPressGesture().onEnded { _ in Feel.press(); Stage.shared.open(.channel(channel, list)) })
            .accessibilityAction(named: "More options") { Stage.shared.open(.channel(channel, list)) }.accessibilityIdentifier("channel.\(channel.name)")
            Button { Feel.tap(); live.toggle(channel) } label: { Icon(star ? "starfill" : "star", 21).foregroundStyle(star ? Color.zHot : .zIcon).frame(width: 48, height: 50) }
                .accessibilityLabel(star ? "Remove \(channel.name) from favourites" : "Add \(channel.name) to favourites")
        }
        .frame(minHeight: 60)
    }
}

struct PlaylistsSheet: View {
    private let live = Live.shared
    @State private var renaming: ChannelList?
    @State private var guiding: ChannelList?
    @State private var removing: ChannelList?
    @State private var text = ""
    var body: some View {
        SheetPage(title: "Playlists") {
            Button { Stage.shared.open(.addPlaylist) } label: { Label { Text("Add playlist") } icon: { Icon("plus", 20) } }.buttonStyle(BigButton(kind: .quiet)).padding(.horizontal, 12).padding(.bottom, 10)
            ForEach(live.lists) { l in
                HStack(spacing: 0) {
                    VStack(alignment: .leading, spacing: 2) {
                        Text(l.title).font(.zRow).lineLimit(1)
                        Text(live.progress[l.id] ?? live.trouble[l.id] ?? "\(l.count.formatted()) channels · \(l.url.flatMap { URL(string: $0)?.host } ?? l.file ?? "")\(l.updated.map { " · updated \(ago($0))" } ?? "")").font(.zSmall).foregroundStyle(Color.zInk2).lineLimit(2)
                    }
                    Spacer()
                    Menu {
                        if l.url != nil { Button("Refresh") { live.refresh(l.id) } }
                        Button("Rename") { text = l.title; renaming = l }
                        Button("TV guide link") { text = l.guide ?? l.guides.first ?? ""; guiding = l }
                        if let u = l.url { Button("Copy link") { UIPasteboard.general.string = u } }
                        Button("Remove", role: .destructive) { removing = l }
                    } label: { Icon("more", 22).foregroundStyle(Color.zInk).frame(width: 48, height: 48) }.accessibilityLabel("Options for \(l.title)")
                }
                .padding(.leading, 14).frame(minHeight: 62)
            }
        }
        .zincSheet()
        .alert("Rename playlist", isPresented: Binding(get: { renaming != nil }, set: { if !$0 { renaming = nil } })) { TextField("Name", text: $text); Button("Save") { if let r = renaming, !text.trimmingCharacters(in: .whitespaces).isEmpty { live.change(r.id) { $0.title = String(text.prefix(60)) } } }; Button("Cancel", role: .cancel) {} }
        .alert("TV guide link", isPresented: Binding(get: { guiding != nil }, set: { if !$0 { guiding = nil } })) { TextField("https://…", text: $text).textInputAutocapitalization(.never); Button("Save") { if let g = guiding { live.change(g.id) { $0.guide = WebInput.httpURL(text) == nil ? nil : text }; live.loadGuides() } }; Button("Cancel", role: .cancel) {} } message: { Text("An XMLTV file that says what is on. Most playlists bring their own.") }
        .confirmationDialog("Remove \(removing?.title ?? "")?", isPresented: Binding(get: { removing != nil }, set: { if !$0 { removing = nil } }), titleVisibility: .visible) { Button("Remove", role: .destructive) { if let r = removing { live.remove(r.id) } } } message: { Text("Its channels and favourites go from Zinc Cast.") }
    }
}

struct AddPlaylistSheet: View {
    @State private var link = ""
    @State private var name = ""
    @State private var wrong: String?
    @State private var file = false
    @Environment(\.dismiss) private var dismiss
    var body: some View {
        SheetPage(title: "Add playlist", under: "A link to an M3U playlist, or a file on this iPhone.") {
            VStack(spacing: 12) {
                field("https://…", $link).keyboardType(.URL).accessibilityIdentifier("playlist.link")
                field("Name (optional)", $name)
                if let wrong { Text(wrong).font(.zSmall).foregroundStyle(Color.zBad).frame(maxWidth: .infinity, alignment: .leading) }
                Button("Add") { do { _ = try Live.shared.add(url: link, title: name); dismiss() } catch { wrong = (error as? Trouble)?.text } }.buttonStyle(BigButton()).disabled(link.isEmpty)
                Button { file = true } label: { Label { Text("Choose a file") } icon: { Icon("file", 20) } }.buttonStyle(BigButton(kind: .quiet))
            }
            .padding(.horizontal, 12)
        }
        .zincSheet([.medium, .large])
        .fileImporter(isPresented: $file, allowedContentTypes: [.m3uPlaylist, .plainText, .data]) { r in
            guard case let .success(u) = r else { return }
            let s = u.startAccessingSecurityScopedResource(); defer { if s { u.stopAccessingSecurityScopedResource() } }
            do { try Live.shared.add(file: Data(contentsOf: u), name: u.lastPathComponent, title: name.isEmpty ? nil : name); dismiss() } catch { wrong = (error as? Trouble)?.text ?? "This file can't be opened." }
        }

    }
}

func field(_ hint: String, _ text: Binding<String>) -> some View {
    TextField("", text: text, prompt: Text(hint).foregroundStyle(Color.zInk3)).font(.z(16)).autocorrectionDisabled().textInputAutocapitalization(.never)
        .padding(.horizontal, 18).frame(minHeight: 52).background(Color.zControl, in: RoundedRectangle(cornerRadius: 18)).accessibilityLabel(hint)
}
