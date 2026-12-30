import Foundation

/// Compiled once; the patterns are the Android app's.
struct Pattern: @unchecked Sendable {
    private let regex: NSRegularExpression

    init(_ pattern: String, ignoreCase: Bool = true) {
        // Every pattern is a constant of this module and covered by a test.
        regex = try! NSRegularExpression(pattern: pattern, options: ignoreCase ? [.caseInsensitive] : [])
    }

    struct Match {
        let range: Range<String.Index>
        let groups: [String]
    }

    func first(in s: String) -> Match? {
        guard let m = regex.firstMatch(in: s, range: NSRange(s.startIndex..., in: s)), let r = Range(m.range, in: s) else { return nil }
        return Match(range: r, groups: (0..<m.numberOfRanges).map { Range(m.range(at: $0), in: s).map { String(s[$0]) } ?? "" })
    }

    func matches(_ s: String) -> Bool { first(in: s) != nil }

    func replacing(in s: String, with t: String) -> String {
        regex.stringByReplacingMatches(in: s, range: NSRange(s.startIndex..., in: s), withTemplate: NSRegularExpression.escapedTemplate(for: t))
    }
}

/// Readable titles for media named after their files: "Some.Film.2026.1080p" can only break in the middle of a word.
/// Never used to build paths or addresses.
public enum MediaTitles {
    static let extensions: Set<String> = [
        "mkv", "mp4", "m4v", "webm", "avi", "mov", "ts", "m2ts", "mpg", "mpeg", "wmv", "flv", "3gp",
        "mp3", "m4a", "aac", "flac", "ogg", "opus", "wav",
    ]
    private static let hostEndings: Set<String> = [
        "com", "org", "net", "in", "io", "tv", "co", "uk", "app", "dev", "me", "info", "xyz", "to", "cc",
    ]
    private static let runs = Pattern("\\s{2,}")

    public static func display(_ raw: String) -> String {
        let name = raw.trimmingCharacters(in: .whitespacesAndNewlines)
        if name.isEmpty || name.contains("://") || name.contains("/") { return name }
        var stem = name
        if let dot = name.lastIndex(of: "."), dot != name.startIndex, extensions.contains(name[name.index(after: dot)...].lowercased()) {
            stem = String(name[..<dot])
        }
        let hasSpace = stem.contains { $0.isWhitespace }
        let dots = stem.filter { $0 == "." }.count
        let last = stem.split(separator: ".").last.map { $0.lowercased() } ?? ""
        let looksLikeHost = !hasSpace && dots >= 1 && (name.lowercased().hasPrefix("www.") || hostEndings.contains(last))
        let spaced = !looksLikeHost && !hasSpace && dots >= 2 ? stem.replacingOccurrences(of: ".", with: " ") : stem
        let result = runs.replacing(in: spaced.replacingOccurrences(of: "_", with: " "), with: " ").trimmingCharacters(in: .whitespaces)
        return result.isEmpty ? name : result
    }
}

/// Text order in which numbers count as numbers: "Episode 2" comes before "Episode 10".
public enum NaturalOrder {
    public static func less(_ a: String, _ b: String) -> Bool { compare(a, b) < 0 }

    public static func compare(_ a: String, _ b: String) -> Int {
        let x = Array(a.utf16), y = Array(b.utf16)
        var i = 0, j = 0
        func digit(_ c: UInt16) -> Bool { c >= 48 && c <= 57 }
        while i < x.count, j < y.count {
            if digit(x[i]), digit(y[j]) {
                let endA = x[i...].firstIndex { !digit($0) } ?? x.count
                let endB = y[j...].firstIndex { !digit($0) } ?? y.count
                let startA = x[i..<endA].firstIndex { $0 != 48 } ?? endA
                let startB = y[j..<endB].firstIndex { $0 != 48 } ?? endB
                if endA - startA != endB - startB { return endA - startA < endB - startB ? -1 : 1 }
                for k in 0..<(endA - startA) where x[startA + k] != y[startB + k] { return x[startA + k] < y[startB + k] ? -1 : 1 }
                i = endA; j = endB
            } else {
                if x[i] != y[j] { return x[i] < y[j] ? -1 : 1 }
                i += 1; j += 1
            }
        }
        let rest = (x.count - i) - (y.count - j)
        if rest != 0 { return rest < 0 ? -1 : 1 }
        return a == b ? 0 : (a < b ? -1 : 1) // "01" and "1" keep an order all the same
    }
}
