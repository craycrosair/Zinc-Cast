import SwiftUI
import UniformTypeIdentifiers
import ZincCastKit
import ZincCore

struct SettingsPage: View {
    @Bindable private var c = Choices.shared
    private let ads = Ads.shared
    @State private var more = false
    @State private var restoring = false
    @State private var sharing: File?
    @State private var saveFirst = false
    @State private var clearing = false
    @State private var typing = false
    @State private var about = false
    @State private var licences = false
    @State private var said: String?
    struct File: Identifiable { var url: URL; var id: URL { url } }
    @Environment(\.dismiss) private var dismiss

    var body: some View {
        ZStack {
            Backdrop()
            ScrollView {
                VStack(alignment: .leading, spacing: 10) {
                    HStack(spacing: 14) { RoundButton(icon: "back", says: "Back", size: 48) { dismiss() }.accessibilityIdentifier("settings.back"); Text("Settings").font(.z(24, .bold, relativeTo: .title)).accessibilityAddTraits(.isHeader) }.padding(.bottom, 6)
                    section("Playing")
                    card {
                        flip("A tap plays at once", "On the TV when one is chosen. Off: it asks every time.", $c.tapPlays)
                        flip("Block ads", "Ads and trackers in the Browser. A page's menu can allow them on one site.", $c.blockAds)
                        Text(lists).font(.zSmall).foregroundStyle(Color.zInk3).padding(.horizontal, 18).padding(.bottom, 14)
                    }
                    section("Appearance")
                    card {
                        VStack(alignment: .leading, spacing: 10) {
                            Text("Theme").font(.zRow)
                            HStack(spacing: 8) { ForEach(Choices.looks, id: \.self) { l in Chip(text: l.capitalized, on: c.appearance == l) { c.appearance = l } } }
                        }
                        .padding(18)
                        flip("Left-handed", "Menu button bottom left.", $c.leftHanded)
                    }
                    section("Everything else")
                    card { Row(title: "More settings", detail: "Movement, subtitles, privacy, backup, about", end: more ? "chevup" : "chevright") { withAnimation(.spring(duration: 0.3)) { more.toggle() } } }.accessibilityIdentifier("settings.more")
                    if more { rest }
                }
                .padding(.horizontal, 20).padding(.top, 10).padding(.bottom, 60).frame(maxWidth: 680).frame(maxWidth: .infinity)
            }
        }
        .foregroundStyle(Color.zInk).tint(.zHot).preferredColorScheme(c.appearance == "dark" ? .dark : c.appearance == "light" ? .light : nil).environment(\.solidGlass, c.solid)
        .fileImporter(isPresented: $restoring, allowedContentTypes: [.zip, .data]) { r in
            guard case let .success(u) = r else { return }
            Task { do { said = try await Backup.restore(u) } catch { said = (error as? Trouble)?.text ?? "This file can't be opened." } }
        }
        .sheet(item: $sharing) { Share(items: [$0.url]).presentationDetents([.medium, .large]) }
        .sheet(isPresented: $about) { About() }.sheet(isPresented: $licences) { Licences() }
        .alert("Save a backup", isPresented: $saveFirst) { Button("Save") { do { sharing = File(url: try Backup.save()) } catch { said = "The backup couldn't be made." } }; Button("Cancel", role: .cancel) {} } message: { Text("The file holds your playlist links as they are, and those can carry a password. Keep it where only you can see it.") }
        .alert("OpenSubtitles key", isPresented: $typing) { TextField("Key", text: $c.openSubtitlesKey).textInputAutocapitalization(.never); Button("Done") {} } message: { Text("A free key from opensubtitles.com, for the search in a video's subtitle menu.") }
        .confirmationDialog("Clear browsing data?", isPresented: $clearing, titleVisibility: .visible) { Button("Clear", role: .destructive) { Task { await Web.shared.clearAll(); said = "Browsing data cleared." } } } message: { Text("History, cookies and cache. You'll be signed out of websites here.") }
        .alert(said ?? "", isPresented: Binding(get: { said != nil }, set: { if !$0 { said = nil } })) { Button("OK") {} }
    }

    private var lists: String {
        !c.blockAds ? "Ad blocking is off." : ads.working ? "Getting the lists of what to block…" : ads.checkedAt.map { "EasyList and EasyPrivacy · updated \(ago($0))" } ?? (ads.failed ? "The lists of what to block couldn't be downloaded yet, so ads still show. The next page tries again." : "The lists of what to block are downloaded with the first page you open.")
    }

    @ViewBuilder private var rest: some View {
        section("Look and movement")
        card {
            flip("Reduce transparency", "Solid backgrounds instead of glass.", $c.solid)
            flip("Reduce motion", "Simple fades instead of movement.", $c.still)
            flip("List navigation", "A list instead of the round menu.", $c.listMenu)
        }
        section("Player")
        card {
            VStack(alignment: .leading, spacing: 10) {
                Text("Double-tap skips").font(.zRow)
                HStack(spacing: 8) { ForEach([5, 10, 15, 30], id: \.self) { n in Chip(text: "\(n) s", on: c.skipSeconds == n) { c.skipSeconds = n } } }
            }
            .padding(18)
            Row(icon: "search", title: "Online subtitles", detail: c.openSubtitlesKey.isEmpty ? "Your OpenSubtitles key: not set" : "Your OpenSubtitles key: set", end: "chevright") { typing = true }
        }
        section("Privacy")
        card { Row(icon: "trash", title: "Clear browsing data", detail: "History, cookies and cache.") { clearing = true }; if !Library.shared.folders.isEmpty { Row(icon: "folder", title: "Forget the chosen folders", detail: Library.shared.folders.joined(separator: ", ")) { Library.shared.removeFolders() } } }
        section("Backup")
        card {
            Row(icon: "download", title: "Save a backup", detail: "Playlists, favourites, shortcuts, positions and settings.") { saveFirst = true }
            Row(icon: "folder", title: "Restore a backup", detail: "Also one from the Android app. Adds to what is here.") { restoring = true }
        }
        section("About")
        card {
            Row(icon: "info", title: "Zinc Cast \(About.version)", detail: "TVs and compatibility", end: "chevright") { about = true }
            Row(icon: "file", title: "Licences", detail: "Open-source parts of this app", end: "chevright") { licences = true }
        }
    }

    private func section(_ t: String) -> some View { Text(t).font(.z(14, .semibold, relativeTo: .footnote)).foregroundStyle(Color.zInk2).padding(.top, 14).padding(.leading, 6).accessibilityAddTraits(.isHeader) }
    private func card<V: View>(@ViewBuilder _ v: () -> V) -> some View { VStack(alignment: .leading, spacing: 0) { v() }.padding(.vertical, 4).background(Color.zCard, in: RoundedRectangle(cornerRadius: 22)).overlay(RoundedRectangle(cornerRadius: 22).strokeBorder(Color.white.opacity(0.07), lineWidth: 0.8)) }
    private func flip(_ t: String, _ d: String, _ b: Binding<Bool>) -> some View {
        Toggle(isOn: b) { VStack(alignment: .leading, spacing: 2) { Text(t).font(.zRow); Text(d).font(.zSmall).foregroundStyle(Color.zInk2) } }.tint(.zButtonTop).padding(.horizontal, 18).padding(.vertical, 10)
    }
}

private struct Share: UIViewControllerRepresentable {
    let items: [Any]
    func makeUIViewController(context: Context) -> UIActivityViewController { UIActivityViewController(activityItems: items, applicationActivities: nil) }
    func updateUIViewController(_ v: UIActivityViewController, context: Context) {}
}

private struct About: View {
    static let version = Bundle.main.infoDictionary?["CFBundleShortVersionString"] as? String ?? ""
    var body: some View {
        SheetPage(title: "Zinc Cast \(Self.version)", under: "Engine \(coreVersion())") {
            VStack(alignment: .leading, spacing: 12) {
                Text("Casts to DLNA / UPnP TVs on your Wi-Fi, and to AirPlay TVs from the player.")
                Text("To keep feeding the TV with the screen off or another app in front, Zinc Cast plays silence. If you swipe the app away, videos from this iPhone stop on the TV.")
                Text("Fire TV works through a DLNA receiver app.")
            }
            .padding(.horizontal, 14)
        }
        .zincSheet()
    }
}

private struct Licences: View {
    var body: some View {
        SheetPage(title: "Licences") {
            Text(Bundle.main.url(forResource: "licences", withExtension: "txt").flatMap { try? String(contentsOf: $0, encoding: .utf8) } ?? "").font(.zSmall).padding(.horizontal, 14).textSelection(.enabled)
        }
        .zincSheet([.large])
    }
}
