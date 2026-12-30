import Foundation

/// What a search field should do with typed text.
public enum InputIntent: Equatable, Sendable {
    case page(URL)
    case media(URL)
    case search(URL, query: String)
}

public enum WebInput {
    private static let mediaEndings = [".mp4", ".m4v", ".mkv", ".webm", ".mov", ".m3u8", ".mpd", ".ts", ".mp3", ".aac", ".m4a", ".flac", ".ogg"]
    private static let host = Pattern("^[a-z0-9]([a-z0-9-]*[a-z0-9])?(\\.[a-z0-9]([a-z0-9-]*[a-z0-9])?)+(:\\d{1,5})?(/.*)?$")

    public static func classify(_ raw: String) -> InputIntent? {
        let text = raw.trimmingCharacters(in: .whitespacesAndNewlines)
        if text.isEmpty { return nil }
        let lower = text.lowercased()
        let address = lower.hasPrefix("http://") || lower.hasPrefix("https://") ? text : !text.contains(" ") && host.matches(text) ? "https://" + text : nil
        if let address, let url = httpURL(address) { return isMedia(address) ? .media(url) : .page(url) }
        var c = URLComponents(string: "https://duckduckgo.com/")!
        c.queryItems = [URLQueryItem(name: "q", value: text)]
        // "+" in a query means a space there.
        c.percentEncodedQuery = c.percentEncodedQuery?.replacingOccurrences(of: "+", with: "%2B")
        return .search(c.url!, query: text)
    }

    public static func httpURL(_ s: String) -> URL? {
        guard let u = URL(string: s), let scheme = u.scheme?.lowercased(), scheme == "http" || scheme == "https", let h = u.host, !h.isEmpty else { return nil }
        return u
    }

    static func path(_ s: String) -> String? { URLComponents(string: s)?.path.lowercased() }

    /// By the path's ending; query and fragment don't count.
    public static func isMedia(_ url: String) -> Bool { path(url).map { p in mediaEndings.contains { p.hasSuffix($0) } } ?? false }

    /// Pieces of a stream, which are no videos of their own.
    public static func isSegment(_ url: String) -> Bool {
        guard let p = path(url) else { return false }
        return p.hasSuffix(".ts") || p.hasSuffix(".m4s") || p.hasSuffix(".aac") && p.contains("seg")
    }

    public static func kind(_ url: String) -> String {
        let p = path(url) ?? ""
        if p.hasSuffix(".m3u8") { return "HLS" }
        if p.hasSuffix(".mpd") { return "DASH" }
        let e = (p as NSString).pathExtension.uppercased()
        return e.isEmpty ? "Video" : e
    }

    /// Readable name for a media address: the last part of its path, or the host. Never the address itself.
    public static func title(_ url: String) -> String {
        guard let c = URLComponents(string: url) else { return "Video" }
        let last = (c.path as NSString).lastPathComponent
        let name = (last as NSString).deletingPathExtension.replacingOccurrences(of: "_", with: " ").replacingOccurrences(of: "-", with: " ").trimmingCharacters(in: .whitespaces)
        return name.isEmpty || name == "/" ? site(url) ?? "Video" : name
    }

    /// The host without "www.".
    public static func site(_ url: String) -> String? {
        guard let h = URLComponents(string: url)?.host?.lowercased(), !h.isEmpty else { return nil }
        return h.hasPrefix("www.") ? String(h.dropFirst(4)) : h
    }
}

/// Services whose videos the app doesn't find, cast or play. Browsing them is never blocked.
public enum RestrictedSites {
    public struct Site: Equatable, Sendable {
        public let provider: String
        let suffixes: [String]
    }

    static let sites = [
        Site(provider: "YouTube", suffixes: ["youtube.com", "youtu.be", "youtube-nocookie.com", "googlevideo.com", "youtubekids.com"]),
        Site(provider: "Netflix", suffixes: ["netflix.com", "nflxvideo.net"]),
        Site(provider: "JioHotstar", suffixes: ["hotstar.com", "jiohotstar.com"]),
        Site(provider: "Prime Video", suffixes: ["primevideo.com", "aiv-cdn.net"]),
        Site(provider: "Disney+", suffixes: ["disneyplus.com", "dssott.com"]),
    ]

    /// The host as WebKit and the core read it: control characters dropped, backslashes as slashes, escapes undone.
    static func host(_ url: String?) -> String? {
        guard let url else { return nil }
        let s = String(url.unicodeScalars.filter { !["\t", "\r", "\n"].contains($0) }).trimmingCharacters(in: CharacterSet(charactersIn: "\u{0}"..."\u{20}"))
        guard let colon = s.firstIndex(of: ":"), ["http", "https"].contains(s[..<colon].lowercased()) else { return nil }
        let rest = s[s.index(after: colon)...].replacingOccurrences(of: "\\", with: "/").drop { $0 == "/" }
        var authority = rest.prefix { !"/?#".contains($0) }
        if let at = authority.lastIndex(of: "@") { authority = authority[authority.index(after: at)...] }
        if authority.hasPrefix("[") { return authority.firstIndex(of: "]").map { authority[...$0].lowercased() } }
        let raw = String(authority.prefix { $0 != ":" })
        guard let plain = raw.removingPercentEncoding else { return nil }
        // Fullwidth and circled letters mean the plain ones to a browser, and so do the three other full stops.
        var h = plain.precomposedStringWithCompatibilityMapping.lowercased()
        for dot in ["\u{3002}", "\u{FF0E}", "\u{FF61}"] { h = h.replacingOccurrences(of: dot, with: ".") }
        h = h.replacingOccurrences(of: "\u{AD}", with: "").replacingOccurrences(of: "\u{200B}", with: "")
        while h.hasSuffix(".") { h.removeLast() }
        if h.isEmpty || h.unicodeScalars.contains(where: { $0.value <= 0x20 || "<>^|\"{}\\#%/:?@[]".unicodeScalars.contains($0) }) { return nil }
        return h
    }

    public static func match(_ url: String?) -> Site? {
        guard let h = host(url) else { return nil }
        return sites.first { $0.suffixes.contains { h == $0 || h.hasSuffix("." + $0) } }
    }

    public static func isRestricted(_ url: String?) -> Bool { match(url) != nil }

    public static func refusal(_ site: Site) -> String {
        "Zinc Cast can't cast or play \(site.provider) videos. Watch them in the Browser or the \(site.provider) app."
    }
}
