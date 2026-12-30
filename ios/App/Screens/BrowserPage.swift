import SwiftUI
import WebKit
import ZincCastKit

struct BrowserPage: View {
    private let web = Web.shared, stage = Stage.shared
    @State private var text = ""
    @State private var typing = false
    @FocusState private var focus: Bool

    var body: some View {
        let t = web.tab
        VStack(spacing: 0) {
            if t.isStart, !typing { start } else {
                bar(t)
                ZStack {
                    if let f = t.failure { ScrollView { Nothing(icon: f.icon, title: f.title, text: f.text, button: f.button) { if let u = f.go { t.go(u) } }.padding(.top, 60) } }
                    else if !t.isStart { Page(tab: t).id(t.id).ignoresSafeArea(edges: .bottom) } else { Color.clear }
                    if typing { suggestions }
                }
            }
        }
        .onChange(of: focus) { _, on in if !on { typing = false } }
        .onDisappear { web.tab.pause() }
    }

    private var start: some View {
        ScrollView {
            VStack(alignment: .leading, spacing: 18) {
                HStack { Text("Browser").font(.zTitle).accessibilityAddTraits(.isHeader); Spacer(); tabs; Button { stage.open(.history) } label: { Icon("clock", 23).foregroundStyle(Color.zInk).frame(width: 46, height: 48) }.accessibilityLabel("History") }
                SearchField(hint: "Search or type an address", text: $text) { go() }
                Text("Videos you find on a page can be cast to your TV.").font(.zSmall).foregroundStyle(Color.zInk2)
                Heading(text: "Shortcuts"); ShortcutGrid()
                if !web.sites.isEmpty { Heading(text: "Recently visited").padding(.top, 6); ForEach(web.sites) { v in Row(icon: "globe", title: v.title, detail: URL(string: v.url)?.host) { if let u = URL(string: v.url) { web.open(u) } } } }
            }
            .padding(.horizontal, 20).padding(.top, 10).padding(.bottom, 130).frame(maxWidth: 760).frame(maxWidth: .infinity)
        }
        .scrollDismissesKeyboard(.immediately)
    }

    private var tabs: some View {
        Button { stage.open(.tabs) } label: { Text("\(web.tabs.count)").font(.z(13, .bold)).foregroundStyle(Color.zInk).frame(width: 25, height: 25).overlay(RoundedRectangle(cornerRadius: 7).strokeBorder(Color.zInk, lineWidth: 1.8)).frame(width: 44, height: 48) }.accessibilityLabel("\(web.tabs.count) open tabs").accessibilityIdentifier("tabs")
    }

    private func bar(_ t: Tab) -> some View {
        HStack(spacing: 2) {
            if typing {
                HStack {
                    TextField("", text: $text, prompt: Text("Search or type an address").foregroundStyle(Color.zInk2)).focused($focus).font(.z(16)).keyboardType(.webSearch).submitLabel(.go).autocorrectionDisabled().textInputAutocapitalization(.never).onSubmit { go() }.accessibilityIdentifier("address")
                    if !text.isEmpty { Button { text = "" } label: { Icon("x", 17).frame(width: 34, height: 40) }.accessibilityLabel("Clear") }
                }
                .padding(.leading, 16).frame(height: 44).background(Color.zControl, in: Capsule())
                Button("Cancel") { focus = false; typing = false }.font(.z(15, .semibold)).foregroundStyle(Color.zHotText).padding(.horizontal, 10).frame(height: 48)
            } else {
                Button { Feel.tap(); t.back() } label: { Icon("back", 22).foregroundStyle(Color.zInk).frame(width: 42, height: 48) }.accessibilityLabel("Back").accessibilityIdentifier("web.back")
                Button { text = t.url?.absoluteString ?? ""; typing = true; focus = true } label: {
                    HStack(spacing: 7) { Icon("lock", 14).foregroundStyle(Color.zInk2); Text(t.url?.host?.replacingOccurrences(of: "www.", with: "") ?? "").font(.z(15.5, .semibold)).foregroundStyle(Color.zInk).lineLimit(1); Spacer(minLength: 0) }.frame(height: 48).contentShape(Rectangle())
                }
                .accessibilityLabel("Address: \(t.url?.host ?? "")")
                cast(t)
                tabs
                Button { stage.open(.page) } label: { Icon("more", 23).foregroundStyle(Color.zInk).frame(width: 42, height: 48) }.accessibilityLabel("Page menu").accessibilityIdentifier("web.menu")
            }
        }
        .padding(.horizontal, 8).padding(.vertical, 5).background(Color.zBack.opacity(0.9))
        .overlay(alignment: .bottom) { if t.loading { HowFar(part: t.progress, height: 2.5) } }
    }

    /// There once the page has a video: the best one at a tap, all of them beside it.
    @ViewBuilder private func cast(_ t: Tab) -> some View {
        if let m = t.found.main {
            HStack(spacing: 1.5) {
                Button { Feel.press(); play(t, m) } label: { HStack(spacing: 7) { Icon("cast", 19); Text("Cast").font(.z(15, .bold)) }.padding(.leading, 15).padding(.trailing, 12).frame(height: 42) }.accessibilityLabel("Cast video").accessibilityIdentifier("web.cast")
                if t.found.sources.count > 1 { Button { stage.open(.found) } label: { Text("\(t.found.sources.count)").font(.z(15, .bold)).frame(width: 34, height: 42) }.accessibilityLabel("\(t.found.sources.count) videos found. Choose one") }
            }
            .foregroundStyle(.white).background(.zButton).clipShape(Capsule()).transition(.scale(scale: 0.8).combined(with: .opacity))
        } else if t.found.provider != nil || t.found.blocked > 0 { Icon("block", 19).foregroundStyle(Color.zInk3).frame(width: 36).accessibilityLabel("This site's videos can't be cast") }
    }

    private func play(_ t: Tab, _ s: DetectedSource) { let p = t.playable(s); t.pause(); if Choices.shared.tapPlays { stage.toTV(p) } else { stage.open(.where_(p, URL(string: s.url)?.host)) } }

    private var suggestions: some View {
        let w = text.trimmingCharacters(in: .whitespaces), hits = w.isEmpty ? Array(web.sites) : Array(web.history.lazy.filter { $0.title.localizedCaseInsensitiveContains(w) || $0.url.localizedCaseInsensitiveContains(w) }.prefix(8))
        return ScrollView { VStack(spacing: 2) { ForEach(hits) { v in Row(icon: "clock", title: v.title, detail: URL(string: v.url)?.host) { focus = false; typing = false; if let u = URL(string: v.url) { web.tab.go(u) } } } }.padding(.horizontal, 8).padding(.top, 6) }.background(Color.zBack)
    }

    private func go() {
        guard let i = WebInput.classify(text) else { return }
        focus = false; typing = false
        switch i { case let .page(u), let .search(u, _): web.tab.go(u); case let .media(u): web.media = Playable(id: u.absoluteString, title: WebInput.title(u.absoluteString)) }
        text = ""
    }
}

private struct Page: UIViewRepresentable {
    let tab: Tab
    func makeUIView(context: Context) -> WKWebView {
        let w = tab.view()
        w.scrollView.contentInset.bottom = 90
        let r = UIRefreshControl(); r.addAction(UIAction { [weak tab, weak r] _ in tab?.reload(); r?.endRefreshing() }, for: .valueChanged); w.scrollView.refreshControl = r
        return w
    }
    func updateUIView(_ w: WKWebView, context: Context) {}
}

struct TabsSheet: View {
    private let web = Web.shared
    @Environment(\.dismiss) private var dismiss
    var body: some View {
        SheetPage(title: web.tabs.count == 1 ? "1 open tab" : "\(web.tabs.count) open tabs") {
            Button { web.add(); dismiss() } label: { Label { Text("New tab") } icon: { Icon("plus", 20) } }.buttonStyle(BigButton(kind: .quiet)).padding(.horizontal, 12).padding(.bottom, 8)
            ForEach(web.tabs) { t in
                HStack(spacing: 0) {
                    Row(icon: "browser", title: t.title, detail: t.url?.host ?? "Start page", on: t === web.tab) { web.select(t); dismiss() }
                    Button { withAnimation { web.close(t) } } label: { Icon("x", 20).foregroundStyle(Color.zIcon).frame(width: 46, height: 50) }.accessibilityLabel("Close \(t.title)")
                }
            }
        }
        .zincSheet()
    }
}

struct HistorySheet: View {
    private let web = Web.shared
    @State private var clear = false
    @Environment(\.dismiss) private var dismiss
    var body: some View {
        let days = Dictionary(grouping: web.history.prefix(600), by: { Calendar.current.startOfDay(for: Date(timeIntervalSince1970: Double($0.at) / 1000)) }).sorted { $0.key > $1.key }
        VStack(spacing: 0) {
            SheetHead(title: "History")
            ScrollView {
                LazyVStack(alignment: .leading, spacing: 2) {
                    if days.isEmpty { Nothing(icon: "clock", title: "No history yet", text: "Sites you visit in the Browser appear here.") } else { Button("Clear history") { clear = true }.font(.z(15, .semibold)).foregroundStyle(Color.zHotText).padding(.horizontal, 14).frame(minHeight: 44) }
                    ForEach(days, id: \.key) { d, l in
                        Heading(text: Calendar.current.isDateInToday(d) ? "Today" : Calendar.current.isDateInYesterday(d) ? "Yesterday" : d.formatted(.dateTime.weekday().day().month())).padding(.horizontal, 14).padding(.top, 8)
                        ForEach(l) { v in Row(title: v.title, detail: "\(URL(string: v.url)?.host ?? "") · \(Date(timeIntervalSince1970: Double(v.at) / 1000).formatted(date: .omitted, time: .shortened))") { dismiss(); if let u = URL(string: v.url) { web.open(u); Stage.shared.place = .browser } } }
                    }
                }
                .padding(.horizontal, 10).padding(.bottom, 24)
            }
        }
        .zincSheet([.large]).confirmationDialog("Clear history?", isPresented: $clear, titleVisibility: .visible) { Button("Clear", role: .destructive) { web.clearHistory() } } message: { Text("Cookies and site data stay.") }
    }
}

struct PageMenu: View {
    private let web = Web.shared, c = Choices.shared
    @Environment(\.dismiss) private var dismiss
    var body: some View {
        let t = web.tab, site = t.url.map(Ads.site) ?? ""
        SheetPage(title: t.title, under: t.url?.host) {
            HStack(spacing: 8) {
                tool("chevright", "Forward", t.canGoForward) { t.forward() }
                tool(t.loading ? "x" : "refresh", t.loading ? "Stop" : "Reload", true) { t.loading ? t.stop() : t.reload() }
                if let u = t.url { ShareLink(item: u) { face("share", "Share") }.buttonStyle(Press()) }
                tool("home", "Start", true) { t.home() }
            }
            .padding(.horizontal, 12).padding(.bottom, 8)
            Row(icon: "plus", title: "New tab") { web.add(); dismiss() }
            Row(icon: "clock", title: "History") { Stage.shared.open(.history) }
            if let u = t.url { Row(icon: "star", title: "Add to shortcuts") { if !Shelf.shared.shortcuts.contains(where: { $0.url == u.absoluteString }) { Shelf.shared.shortcuts.append(Shortcut(title: t.title, url: u.absoluteString)) }; dismiss(); Casting.shared.say("Added to shortcuts") } }
            Row(icon: "search", title: "Find on this page") { dismiss(); later { t.web?.findInteraction?.presentFindNavigator(showingReplace: false) } }
            Row(icon: "globe", title: "Desktop site", on: c.desktopSite) { c.desktopSite.toggle(); dismiss(); t.reload() }
            if c.blockAds, !site.isEmpty { Row(icon: "block", title: c.sitesWithAds.contains(site) ? "Ads allowed on \(site)" : "Block ads on \(site)", detail: "Tap to change, if this page doesn't work", on: !c.sitesWithAds.contains(site)) { if c.sitesWithAds.remove(site) == nil { c.sitesWithAds.insert(site) }; dismiss(); t.reload() } }
        }
        .zincSheet()
    }
    private func tool(_ icon: String, _ text: String, _ on: Bool, _ run: @escaping () -> Void) -> some View { Button { Feel.tap(); run(); dismiss() } label: { face(icon, text) }.buttonStyle(Press()).disabled(!on).opacity(on ? 1 : 0.4) }
    private func face(_ icon: String, _ text: String) -> some View { VStack(spacing: 5) { Icon(icon, 22); Text(text).font(.zTiny) }.foregroundStyle(Color.zInk).frame(maxWidth: .infinity, minHeight: 60).background(Color.zControl, in: RoundedRectangle(cornerRadius: 16)) }
}

struct FoundSheet: View {
    var body: some View {
        let t = Web.shared.tab
        SheetPage(title: "Videos on this page", under: t.found.title) {
            ForEach(t.found.sources) { s in
                Row(icon: "videos", title: t.found.main?.url == s.url ? t.found.title ?? "Main video" : WebInput.title(s.url), detail: [s.kind, s.provider, t.found.main?.url == s.url ? "best match" : s.isLink ? "a link" : nil].compactMap { $0 }.joined(separator: " · ")) {
                    let p = t.playable(s); t.pause()
                    Stage.shared.open(.where_(p, URL(string: s.url)?.host))
                }
            }
            if t.found.blocked > 0 { Text("\(t.found.blocked) more are protected and can't be cast.").font(.zSmall).foregroundStyle(Color.zInk2).padding(14) }
        }
        .zincSheet()
    }
}
