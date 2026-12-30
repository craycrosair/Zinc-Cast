import Foundation

/// Writes the network rules of EasyList-style lists the way WebKit wants them. What WebKit can't express is left out;
/// elements are hidden by the core's own filter, which reads the same lists.
public enum AdRules {
    /// WebKit takes at most this many in one list.
    public static let most = 145_000

    /// JSON for `WKContentRuleListStore`, and how many rules it holds.
    public static func webKit(_ lists: [String], most: Int = most) -> (json: String, rules: Int) {
        var blocks: [String] = [], allows: [String] = []
        for list in lists {
            for line in list.utf8.split(whereSeparator: { $0 == 10 || $0 == 13 }) {
                guard line.count > 3, line.count < 400, let s = String(line), let r = rule(s) else { continue }
                if r.allows { allows.append(r.json) } else { blocks.append(r.json) }
            }
        }
        let tail = allows.prefix(most / 3) + videos
        let all = blocks.prefix(most - tail.count) + tail
        return ("[" + all.joined(separator: ",\n") + "]", all.count)
    }

    /// The videos that people come for are never blocked, whatever a list says.
    private static let videos: [String] = ["\\\\.m3u8", "\\\\.mpd", "\\\\.mp4", "\\\\.m4s", "\\\\.ts\\\\?", "\\\\.ts$", "\\\\.webm", "\\\\.mkv", "\\\\.vtt", "\\\\.srt"]
        .map { "{\"trigger\":{\"url-filter\":\"\($0)\"},\"action\":{\"type\":\"ignore-previous-rules\"}}" }

    private static let types = ["script": "script", "image": "image", "stylesheet": "style-sheet", "font": "font", "xmlhttprequest": "fetch", "subdocument": "document",
                                "ping": "ping", "websocket": "websocket", "other": "other", "media": "media"]
    private static let usual = ["script", "image", "style-sheet", "font", "raw", "document", "popup"]

    static func rule(_ raw: String) -> (allows: Bool, json: String)? {
        var s = Substring(raw)
        if s.first == "!" || s.first == "[" || s.contains("##") || s.contains("#@#") || s.contains("#?#") || s.contains("#$#") { return nil }
        let allows = s.hasPrefix("@@")
        if allows { s = s.dropFirst(2) }
        var third: String?, kinds: [String] = [], without: [String] = [], onlyOn: [String] = [], notOn: [String] = [], exact = false
        if let dollar = s.lastIndex(of: "$"), dollar < s.index(before: s.endIndex), s[s.index(after: dollar)].isLetter || s[s.index(after: dollar)] == "~" {
            for option in s[s.index(after: dollar)...].split(separator: ",") {
                let not = option.hasPrefix("~"), name = not ? option.dropFirst() : option
                switch name {
                case "third-party", "3p": third = not ? "first-party" : "third-party"
                case "match-case": exact = true
                case "all", "important": break
                case _ where name.hasPrefix("domain="):
                    for d in name.dropFirst(7).split(separator: "|") {
                        let host = d.hasPrefix("~") ? d.dropFirst() : d
                        guard host.utf8.allSatisfy({ isName($0) }), !host.hasSuffix(".*") else { continue }
                        if d.hasPrefix("~") { notOn.append("*" + host.lowercased()) } else { onlyOn.append("*" + host.lowercased()) }
                    }
                    if onlyOn.isEmpty, notOn.isEmpty { return nil }
                default:
                    guard let t = types[String(name)] else { return nil } // popup, csp, redirect, document and the like
                    if not { without.append(t) } else { kinds.append(t) }
                }
            }
            s = s[..<dollar]
        }
        // A rule for whole pages or for videos isn't for a player like this one.
        kinds.removeAll { $0 == "media" }
        if kinds.isEmpty, !without.isEmpty { kinds = usual.filter { !without.contains($0) } }
        guard let filter = pattern(s) else { return nil }
        var t = "\"url-filter\":\"\(filter)\""
        if exact { t += ",\"url-filter-is-case-sensitive\":true" }
        if !kinds.isEmpty { t += ",\"resource-type\":[" + Set(kinds.map { ["fetch", "websocket", "other", "ping"].contains($0) ? "raw" : $0 }).sorted().map { "\"\($0)\"" }.joined(separator: ",") + "]" }
        if let third { t += ",\"load-type\":[\"\(third)\"]" }
        // WebKit takes one of the two.
        if !onlyOn.isEmpty { t += ",\"if-domain\":[" + onlyOn.map { "\"\($0)\"" }.joined(separator: ",") + "]" }
        else if !notOn.isEmpty { t += ",\"unless-domain\":[" + notOn.map { "\"\($0)\"" }.joined(separator: ",") + "]" }
        return (allows, "{\"trigger\":{\(t)},\"action\":{\"type\":\"\(allows ? "ignore-previous-rules" : "block")\"}}")
    }

    private static func isName(_ c: UInt8) -> Bool { (48...57).contains(c) || (65...90).contains(c) || (97...122).contains(c) || c == 45 || c == 46 || c == 95 }

    /// The address part as a JSON string holding one of WebKit's simple patterns.
    private static func pattern(_ raw: Substring) -> String? {
        var s = raw, out = ""
        if s.hasPrefix("/"), s.hasSuffix("/"), s.count > 1 { return nil } // a pattern of its own kind
        if s.hasPrefix("||") { s = s.dropFirst(2); out = "^[^:]+://+([^:/]+\\\\.)?" } else if s.hasPrefix("|") { s = s.dropFirst(); out = "^" }
        var end = ""
        if s.hasSuffix("|") { s = s.dropLast(); end = "$" }
        while s.hasPrefix("*") { s = s.dropFirst() }
        while s.hasSuffix("*") { s = s.dropLast(); end = "" }
        guard s.utf8.count >= 3 || !out.isEmpty && s.utf8.count >= 2 else { return nil }
        for c in s.utf8 {
            switch c {
            case UInt8(ascii: "*"): out += ".*"
            case UInt8(ascii: "^"): out += "[^a-zA-Z0-9_.%-]"
            case _ where isName(c) && c != 46, 47, 58, 61, 38, 37, 44, 59, 64, 33, 126, 39: out.append(Character(UnicodeScalar(c)))
            case 46, 63, 43, 40, 41, 91, 93, 36: out += "\\\\"; out.append(Character(UnicodeScalar(c)))
            default: return nil
            }
        }
        return out + end
    }
}
