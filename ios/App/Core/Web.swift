import Foundation
import Observation
import UIKit
import WebKit
import ZincCastKit
import ZincCore

/// One page of the Browser.
@MainActor @Observable final class Tab: NSObject, Identifiable {
    let id = UUID()
    fileprivate(set) var title = "New tab"
    fileprivate(set) var url: URL?
    fileprivate(set) var loading = false
    fileprivate(set) var progress = 0.0
    fileprivate(set) var canGoBack = false, canGoForward = false
    fileprivate(set) var found = Detection()
    fileprivate(set) var failure: Failure?
    struct Failure { var icon: String, title: String, text: String, button: String, go: URL? }

    @ObservationIgnored private(set) var web: WKWebView?
    @ObservationIgnored fileprivate var reports: [String: FrameReport] = [:]
    @ObservationIgnored fileprivate var hits: [NetworkHit] = []
    @ObservationIgnored private var frames: [String: WKFrameInfo] = [:]
    @ObservationIgnored private var watching: [NSKeyValueObservation] = []
    @ObservationIgnored private var looking: Task<Void, Never>?
    var isStart: Bool { url == nil }

    static let world = WKContentWorld.world(name: "zinc")

    func view() -> WKWebView {
        if let web { return web }
        let w = make(WKWebViewConfiguration())
        return w
    }

    @discardableResult fileprivate func make(_ c: WKWebViewConfiguration) -> WKWebView {
        c.allowsInlineMediaPlayback = true
        c.allowsPictureInPictureMediaPlayback = true
        c.applicationNameForUserAgent = "Version/18.0 Mobile/15E148 Safari/604.1"
        c.upgradeKnownHostsToHTTPS = true
        let u = WKUserContentController()
        c.userContentController = u
        for s in Self.scripts { u.addUserScript(WKUserScript(source: s, injectionTime: .atDocumentStart, forMainFrameOnly: false, in: Self.world)) }
        let ears = Ears(self)
        for n in ["zincVideo", "zincHide", "zincNet"] { u.add(ears, contentWorld: Self.world, name: n) }
        let w = WKWebView(frame: .zero, configuration: c)
        w.navigationDelegate = self; w.uiDelegate = self
        w.allowsBackForwardNavigationGestures = true
        w.isOpaque = false; w.backgroundColor = .clear
        w.scrollView.contentInsetAdjustmentBehavior = .never
        w.isFindInteractionEnabled = true
        #if DEBUG
        w.isInspectable = true
        #endif
        watching = [
            w.observe(\.title) { w, _ in Task { @MainActor in if let t = w.title, !t.isEmpty { self.title = t } } },
            w.observe(\.url) { w, _ in Task { @MainActor in if let u = w.url, u.scheme != "about" { self.url = u } } },
            w.observe(\.estimatedProgress) { w, _ in Task { @MainActor in self.progress = w.estimatedProgress } },
            w.observe(\.isLoading) { w, _ in Task { @MainActor in self.loading = w.isLoading } },
            w.observe(\.canGoBack) { w, _ in Task { @MainActor in self.canGoBack = w.canGoBack } },
            w.observe(\.canGoForward) { w, _ in Task { @MainActor in self.canGoForward = w.canGoForward } },
        ]
        web = w
        return w
    }

    /// The Android app's two scripts, given the way out that they expect there, and one that tells what the page fetched.
    private static let scripts: [String] = {
        func file(_ n: String) -> String { Bundle.main.url(forResource: n, withExtension: "js").flatMap { try? String(contentsOf: $0, encoding: .utf8) } ?? "" }
        let ports = "['zincVideo','zincHide'].forEach(function(n){window[n]={postMessage:function(m){window.webkit.messageHandlers[n].postMessage(m)}}});"
        let net = """
        (function(){var n=0,re=/\\.(m3u8|mpd|mp4|m4v|webm|mkv|mov|vtt|webvtt|srt|ass|ssa)([?#]|$)/i;
        function tell(l){l.forEach(function(e){if(n<400&&re.test(e.name)){n++;window.webkit.messageHandlers.zincNet.postMessage(e.name)}})}
        try{new PerformanceObserver(function(l){tell(l.getEntries())}).observe({type:'resource',buffered:true})}catch(e){}})();
        """
        return [ports, file("zinc_video_reporter"), file("zinc_hide_ads"), net]
    }()

    // MARK: Going

    func go(_ to: URL) {
        failure = nil
        // Pages that aren't secure are asked for in their secure form first.
        var c = URLComponents(url: to, resolvingAgainstBaseURL: false)
        if c?.scheme == "http" { c?.scheme = "https" }
        let u = c?.url ?? to
        url = u; loading = true
        view().load(URLRequest(url: u))
    }
    func reload() { failure = nil; if web?.url == nil, let url { go(url) } else { web?.reload() } }
    func stop() { web?.stopLoading() }
    func back() { failure = nil; if web?.canGoBack == true { web?.goBack() } else { home() } }
    func forward() { web?.goForward() }
    func home() { web?.stopLoading(); web = nil; watching = []; url = nil; title = "New tab"; forget(); failure = nil; loading = false; canGoBack = false; canGoForward = false }
    func close() { web?.stopLoading(); web?.configuration.userContentController.removeAllScriptMessageHandlers(); web = nil; watching = [] }

    /// Only the page in front makes sound, and none while the app's own player or the TV plays.
    func pause() { web?.pauseAllMediaPlayback() }

    // MARK: What the page tells

    private final class Ears: NSObject, WKScriptMessageHandler {
        weak var tab: Tab?
        init(_ t: Tab) { tab = t }
        func userContentController(_ c: WKUserContentController, didReceive m: WKScriptMessage) { tab?.heard(m.name, m.body, m.frameInfo) }
    }

    private func heard(_ name: String, _ body: Any, _ frame: WKFrameInfo) {
        guard let s = body as? String, s.utf8.count < 400_000 else { return }
        switch name {
        case "zincVideo":
            guard s != "zinc:alive", var r = try? JSONDecoder().decode(FrameReport.self, from: Data(s.utf8)) else { return }
            r.isMain = frame.isMainFrame
            if reports.count < 60 || reports[r.frameUrl] != nil { reports[r.frameUrl] = r }
            look()
        case "zincNet":
            guard hits.count < 400, WebInput.httpURL(s) != nil else { return }
            let o = frame.securityOrigin
            hits.append(NetworkHit(url: s, frameOrigin: "\(o.protocol)://\(o.host)" + (o.port > 0 ? ":\(o.port)" : ""), mainFrame: frame.isMainFrame, number: hits.count))
            look()
        case "zincHide": Task { await hide(s, frame) }
        default: break
        }
    }

    private func look() {
        guard looking == nil else { return }
        looking = Task {
            try? await Task.sleep(for: .milliseconds(250))
            looking = nil
            let r = Array(reports.values), h = hits
            let d = await Task.detached { VideoDetection.detect(r, hits: h) }.value
            if d != found { found = d }
        }
    }

    fileprivate func forget() { reports = [:]; hits = []; found = Detection() }

    private func hide(_ s: String, _ frame: WKFrameInfo) async {
        guard let web, let page = web.url, Ads.shared.works(on: page), let filter = Ads.shared.filter, let m = try? JSONSerialization.jsonObject(with: Data(s.utf8)) as? [String: Any] else { return }
        nonisolated(unsafe) let ask = m
        let answer: Data? = await Task.detached {
            if let u = ask["u"] as? String {
                let r = filter.pageRules(url: u)
                return try? JSONSerialization.data(withJSONObject: ["page": true, "hide": r.hide, "e": r.exceptions, "look": r.lookUp])
            }
            let l = filter.hideFor(classes: ask["c"] as? [String] ?? [], ids: ask["i"] as? [String] ?? [], exceptions: ask["e"] as? [String] ?? [])
            return l.isEmpty ? nil : try? JSONSerialization.data(withJSONObject: ["hide": l])
        }.value
        guard let answer else { return }
        _ = try? await web.callAsyncJavaScript("window.zincHide&&window.zincHide.onmessage&&window.zincHide.onmessage({data:d})", arguments: ["d": String(decoding: answer, as: UTF8.self)], in: frame, contentWorld: Self.world)
    }

    /// The headers a site expects with its video.
    func headers(for source: DetectedSource) -> StreamHeaderSet {
        let own = reports.values.first { r in r.media.contains { $0.src == source.url || $0.sources.contains(source.url) } }?.frameUrl ?? hits.last { $0.url == source.url }?.frameOrigin.map { $0 + "/" } ?? url?.absoluteString
        return StreamHeaderSet(userAgent: Web.agent, referer: own, origin: own.flatMap(VideoDetection.origin))
    }

    func playable(_ s: DetectedSource) -> Playable {
        Playable(id: s.url, title: found.title ?? title, kind: .video, headers: headers(for: s), subtitles: found.subtitles)
    }
}

extension Tab: WKNavigationDelegate, WKUIDelegate {
    func webView(_ w: WKWebView, decidePolicyFor a: WKNavigationAction, preferences p: WKWebpagePreferences) async -> (WKNavigationActionPolicy, WKWebpagePreferences) {
        p.preferredContentMode = Choices.shared.desktopSite ? .desktop : .mobile
        guard let u = a.request.url, let s = u.scheme?.lowercased(), ["http", "https", "about", "blob", "data"].contains(s) else { return (.cancel, p) } // no other apps from a page
        if a.targetFrame?.isMainFrame == true {
            if s == "http" { go(u); return (.cancel, p) }
            await Ads.shared.dress(w.configuration.userContentController, for: u)
        }
        return (.allow, p)
    }

    func webView(_ w: WKWebView, decidePolicyFor r: WKNavigationResponse) async -> WKNavigationResponsePolicy {
        // A link to a video itself: offered for playing instead of WebKit's own page for it.
        if r.isForMainFrame, let u = r.response.url, WebInput.isMedia(u.absoluteString) || r.response.mimeType?.hasPrefix("video/") == true || r.response.mimeType?.contains("mpegurl") == true {
            Web.shared.media = Playable(id: u.absoluteString, title: WebInput.title(u.absoluteString), headers: StreamHeaderSet(userAgent: Web.agent, referer: url?.absoluteString))
            loading = false
            return .cancel
        }
        return r.canShowMIMEType ? .allow : .cancel
    }

    func webView(_ w: WKWebView, didStartProvisionalNavigation n: WKNavigation!) { failure = nil }
    func webView(_ w: WKWebView, didCommit n: WKNavigation!) { forget(); if let u = w.url { Web.shared.visited(u, w.title) } }
    func webView(_ w: WKWebView, didFinish n: WKNavigation!) { if let u = w.url { Web.shared.visited(u, w.title) } }
    func webView(_ w: WKWebView, didFail n: WKNavigation!, withError e: any Error) { fail(e) }
    func webView(_ w: WKWebView, didFailProvisionalNavigation n: WKNavigation!, withError e: any Error) { fail(e) }
    func webViewWebContentProcessDidTerminate(_ w: WKWebView) { w.reload() }

    private func fail(_ e: any Error) {
        let n = e as NSError, code = n.code
        loading = false
        if code == NSURLErrorCancelled || n.domain == "WebKitErrorDomain" && code == 102 { return }
        let to = (n.userInfo[NSURLErrorFailingURLErrorKey] as? URL) ?? url, host = to?.host?.replacingOccurrences(of: "www.", with: "") ?? "this site"
        failure = switch code {
        case NSURLErrorNotConnectedToInternet: Failure(icon: "wifioff", title: "You're offline", text: "Zinc Cast can't reach \(host). Check your Wi-Fi or mobile data, then try again.", button: "Try again", go: to)
        case NSURLErrorCannotFindHost: Failure(icon: "search", title: "Couldn't find that site", text: "There's no site at \(host). Check the address for typos.", button: "Try again", go: to)
        case NSURLErrorSecureConnectionFailed, NSURLErrorServerCertificateUntrusted, NSURLErrorServerCertificateHasBadDate, NSURLErrorServerCertificateHasUnknownRoot, NSURLErrorAppTransportSecurityRequiresSecureConnection:
            Failure(icon: "lock", title: "This page isn't secure", text: "\(host) has no valid secure connection. Zinc Cast only opens secure pages to keep your browsing private.", button: "Try again", go: to)
        default: Failure(icon: "alert", title: "This page can't load", text: "\(host) didn't respond (\(code)). Check the address or try again in a moment.", button: "Try again", go: to)
        }
    }

    /// Links that open a window get a tab; windows that open by themselves don't.
    func webView(_ w: WKWebView, createWebViewWith c: WKWebViewConfiguration, for a: WKNavigationAction, windowFeatures f: WKWindowFeatures) -> WKWebView? {
        if a.navigationType == .linkActivated, let u = a.request.url, WebInput.httpURL(u.absoluteString) != nil { Web.shared.open(u, new: true) }
        return nil
    }

    func webView(_ w: WKWebView, contextMenuConfigurationFor e: WKContextMenuElementInfo) async -> UIContextMenuConfiguration? {
        guard let u = e.linkURL, WebInput.httpURL(u.absoluteString) != nil else { return nil }
        return UIContextMenuConfiguration(actionProvider: { _ in
            var l: [UIAction] = []
            if WebInput.isMedia(u.absoluteString) { l.append(UIAction(title: "Cast or play this video", image: UIImage(named: "cast")) { _ in Web.shared.media = Playable(id: u.absoluteString, title: WebInput.title(u.absoluteString)) }) }
            l += [UIAction(title: "Open in new tab", image: UIImage(named: "plus")) { _ in Web.shared.open(u, new: true) },
                  UIAction(title: "Open in background tab", image: UIImage(named: "browser")) { _ in Web.shared.background(u) },
                  UIAction(title: "Copy link", image: UIImage(named: "link")) { _ in UIPasteboard.general.url = u; Casting.shared.say("Link copied") }]
            return UIMenu(children: l)
        })
    }
}

struct Visit: Codable, Hashable, Identifiable { var url: String, title: String, at: Int64; var id: String { url + "\(at)" } }

/// The Browser's tabs and history.
@MainActor @Observable final class Web {
    static let shared = Web()
    static let agent = "Mozilla/5.0 (iPhone; CPU iPhone OS 18_0 like Mac OS X) AppleWebKit/605.1.15 (KHTML, like Gecko) Version/18.0 Mobile/15E148 Safari/604.1"
    private(set) var tabs: [Tab] = [Tab()]
    private(set) var tab: Tab
    private(set) var history: [Visit] = []
    /// A link that leads to a video itself, to be played.
    var media: Playable?
    private static let place = Shelf.folder.appending(path: "history.json")

    private init() {
        tab = Tab()
        tabs = [tab]
        history = (try? Data(contentsOf: Self.place)).flatMap { try? JSONDecoder().decode([Visit].self, from: $0) } ?? []
    }

    func open(_ u: URL, new: Bool = false) {
        if new, !tab.isStart { tab.pause(); add() }
        tab.go(u)
    }
    func background(_ u: URL) { let t = Tab(); tabs.append(t); t.go(u); Casting.shared.say("Opened in a background tab") }
    func add() { let t = Tab(); tabs.append(t); tab = t }
    func select(_ t: Tab) { tab.pause(); tab = t }
    func close(_ t: Tab) {
        guard let i = tabs.firstIndex(where: { $0 === t }) else { return }
        t.close()
        tabs.remove(at: i)
        if tabs.isEmpty { tabs = [Tab()] }
        if tab === t { tab = tabs[min(i, tabs.count - 1)] }
    }

    fileprivate func visited(_ u: URL, _ title: String?) {
        guard let s = u.scheme, s.hasPrefix("http") else { return }
        let t = title.flatMap { $0.isEmpty ? nil : $0 } ?? u.host ?? u.absoluteString
        if history.first?.url == u.absoluteString { history[0].title = t } else { history.insert(Visit(url: u.absoluteString, title: t, at: nowMs()), at: 0) }
        if history.count > 2_000 { history.removeLast(history.count - 2_000) }
        keep()
    }
    private func keep() { try? JSONEncoder().encode(history).write(to: Self.place, options: [.atomic, .completeFileProtectionUntilFirstUserAuthentication]) }
    func clearHistory() { history = []; keep() }
    func remove(_ v: Visit) { history.removeAll { $0 == v }; keep() }
    /// History, cookies and cache; the open pages start anew.
    func clearAll() async {
        clearHistory()
        await WKWebsiteDataStore.default().removeData(ofTypes: WKWebsiteDataStore.allWebsiteDataTypes(), modifiedSince: .distantPast)
        tabs.forEach { $0.close() }
        let t = Tab(); tabs = [t]; tab = t
    }
    /// Sites visited lately, each once.
    var sites: [Visit] { var seen = Set<String>(); return Array(history.lazy.filter { v in URL(string: v.url)?.host.map { seen.insert($0).inserted } ?? false }.prefix(6)) }
}

/// EasyList and EasyPrivacy: WebKit blocks what they name, and Brave's engine in the core says what to hide.
@MainActor @Observable final class Ads {
    static let shared = Ads()
    private(set) var checkedAt: Int64?
    private(set) var working = false
    private(set) var failed = false
    @ObservationIgnored private(set) var filter: AdFilter?
    @ObservationIgnored private var rules: WKContentRuleList?
    @ObservationIgnored private var job: Task<Void, Never>?
    @ObservationIgnored private var lastTry: Date?
    private static let sources = [("easylist.txt", "https://easylist.to/easylist/easylist.txt"), ("easyprivacy.txt", "https://easylist.to/easylist/easyprivacy.txt")]
    private static let folder = Shelf.folder.appending(path: "ads", directoryHint: .isDirectory)
    private static let version = 1

    private init() { checkedAt = UserDefaults.standard.object(forKey: "ads_checked") as? Int64 }

    func works(on page: URL) -> Bool { Choices.shared.blockAds && !Choices.shared.sitesWithAds.contains(Self.site(page)) }
    static func site(_ u: URL) -> String { let h = u.host?.lowercased() ?? ""; return h.hasPrefix("www.") ? String(h.dropFirst(4)) : h }

    /// Puts the rules on a page that is about to load, or takes them off where the person allows ads.
    func dress(_ c: WKUserContentController, for page: URL) async {
        ensure()
        c.removeAllContentRuleLists()
        if let rules, works(on: page) { c.add(rules) }
    }

    func ensure() {
        guard Choices.shared.blockAds, job == nil else { return }
        let fresh = checkedAt.map { nowMs() - $0 < 4 * 86_400_000 } ?? false
        if rules != nil, filter != nil, fresh { return }
        if let lastTry, Date().timeIntervalSince(lastTry) < 900, rules != nil || failed { return }
        lastTry = Date()
        job = Task {
            defer { job = nil; working = false }
            if filter == nil || rules == nil { await read(new: false) }
            if filter == nil || !fresh { await fetch() }
        }
    }

    private func read(new: Bool) async {
        let folder = Self.folder
        let texts = await Task.detached { Self.sources.compactMap { try? String(contentsOf: folder.appending(path: $0.0), encoding: .utf8) } }.value
        guard !texts.isEmpty else { return }
        filter = await Task.detached {
            let saved = folder.appending(path: "filter.bin")
            if !new, let d = try? Data(contentsOf: saved), let f = try? AdFilter.fromSaved(data: d) { return f }
            let f = try? AdFilter.fromLists(lists: texts)
            if let f { try? f.save().write(to: saved, options: .atomic) }
            return f
        }.value
        let store = WKContentRuleListStore.default()!, id = "ads-\(Self.version)"
        if !new, let r = try? await store.contentRuleList(forIdentifier: id) { rules = r; return }
        let json = await Task.detached { AdRules.webKit(texts).json }.value
        do { rules = try await store.compileContentRuleList(forIdentifier: id, encodedContentRuleList: json) } catch { NSLog("ad rules: %@", "\(error)") }
    }

    private func fetch() async {
        guard let engine = Casting.shared.engine else { return }
        working = true; failed = false
        try? FileManager.default.createDirectory(at: Self.folder, withIntermediateDirectories: true)
        var changed = false, bad = false
        for (name, url) in Self.sources {
            let to = Self.folder.appending(path: name), key = "ads_\(name)"
            let old = FileManager.default.fileExists(atPath: to.path) ? UserDefaults.standard.stringArray(forKey: key) : nil
            do {
                let got = try await engine.fetchFilterList(url: url, validators: old.map { PlaylistValidators(etag: $0[0].isEmpty ? nil : $0[0], lastModified: $0[1].isEmpty ? nil : $0[1]) })
                if let t = got.text { try t.write(to: to, atomically: true, encoding: .utf8); changed = true }
                UserDefaults.standard.set([got.validators.etag ?? "", got.validators.lastModified ?? ""], forKey: key)
            } catch { bad = true }
        }
        if changed || filter == nil || rules == nil { await read(new: changed) }
        failed = bad && filter == nil
        if !bad { checkedAt = nowMs(); UserDefaults.standard.set(checkedAt, forKey: "ads_checked") }
    }
}
