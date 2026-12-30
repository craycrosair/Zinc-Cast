import Foundation

/// One timed subtitle cue (plain text, markup removed).
public struct SubtitleCue: Equatable, Sendable {
    public var startMs: Int64
    public var endMs: Int64
    public var text: String

    public init(startMs: Int64, endMs: Int64, text: String) {
        self.startMs = startMs
        self.endMs = endMs
        self.text = text
    }
}

/// Subtitle formats the app parses itself (AVPlayer cannot side-load external files).
public enum SubtitleFormat: String, Sendable {
    case srt
    case webVTT
    case ass
}

public enum SubtitleParseError: Error, Equatable, Sendable {
    /// Input larger than `SubtitleParser.maxInputBytes`.
    case tooLarge
    /// Not decodable as UTF-8, UTF-16 (with BOM) or Windows-1252.
    case unreadableText
    /// Parsed, but no valid cue was found.
    case noCues
}

/// Parses SubRip (.srt) and WebVTT (.vtt) files into sorted cues.
///
/// Untrusted input: sizes are capped, parsing is linear (no regular expressions), malformed blocks are
/// skipped, and markup (`<i>`, `<font …>`, `<c.x>`, `{\an8}`) is stripped rather than interpreted.
public enum SubtitleParser {
    public static let maxInputBytes = 5 * 1024 * 1024
    public static let maxCues = 20_000
    public static let maxCueTextLength = 1_000

    /// Decodes and parses `data`. The format is WebVTT when the text starts with "WEBVTT", else SRT.
    public static func parse(_ data: Data) throws(SubtitleParseError) -> (format: SubtitleFormat, cues: [SubtitleCue]) {
        guard data.count <= maxInputBytes else { throw .tooLarge }
        guard let text = decode(data) else { throw .unreadableText }
        return try parse(text: text)
    }

    /// Parses already-decoded text.
    public static func parse(text: String) throws(SubtitleParseError) -> (format: SubtitleFormat, cues: [SubtitleCue]) {
        guard text.utf8.count <= maxInputBytes else { throw .tooLarge }
        var body = Substring(text)
        if body.first == "\u{FEFF}" { body = body.dropFirst() }
        if body.prefix(4_000).contains("[Script Info]") || body.prefix(4_000).contains("[V4") { return (.ass, try ass(body)) }
        let format: SubtitleFormat = body.hasPrefix("WEBVTT") ? .webVTT : .srt
        var cues: [SubtitleCue] = []
        forEachBlock(in: body, while: { cues.count < maxCues }) { block in
            if let cue = parseBlock(block, format: format) { cues.append(cue) }
        }
        guard !cues.isEmpty else { throw .noCues }
        cues.sort { ($0.startMs, $0.endMs) < ($1.startMs, $1.endMs) }
        return (format, cues)
    }

    /// The words of an ASS or SSA file, without their styles and places.
    private static func ass(_ body: Substring) throws(SubtitleParseError) -> [SubtitleCue] {
        func time(_ s: Substring) -> Int64? {
            let p = s.trimmingCharacters(in: .whitespaces).split(separator: ":")
            guard p.count == 3, let h = Int64(p[0]), let m = Int64(p[1]), let sec = Double(p[2]), h >= 0, h < 1_000, m >= 0, sec >= 0 else { return nil }
            return (h * 3600 + m * 60) * 1000 + Int64((sec * 1000).rounded())
        }
        var cues: [SubtitleCue] = []
        for line in body.split(whereSeparator: \.isNewline) where line.hasPrefix("Dialogue:") && cues.count < maxCues {
            // Layer, Start, End, Style, Name, MarginL, MarginR, MarginV, Effect, Text
            let f = line.dropFirst(9).split(separator: ",", maxSplits: 9, omittingEmptySubsequences: false)
            guard f.count == 10, let a = time(f[1]), let b = time(f[2]), b > a else { continue }
            let words = Film.words(Array(("0,0,,,0,0,0,," + f[9]).utf8), .ass)
            if !words.isEmpty { cues.append(SubtitleCue(startMs: a, endMs: b, text: words)) }
        }
        guard !cues.isEmpty else { throw .noCues }
        return cues.sorted { ($0.startMs, $0.endMs) < ($1.startMs, $1.endMs) }
    }

    /// Any subtitles as an SRT file, the one kind that every TV with subtitles reads.
    public static func srt(_ cues: [SubtitleCue]) -> Data {
        func time(_ ms: Int64) -> String { String(format: "%02d:%02d:%02d,%03d", Int(ms / 3_600_000), Int(ms / 60_000 % 60), Int(ms / 1000 % 60), Int(ms % 1000)) }
        return Data(cues.enumerated().map { "\($0.offset + 1)\n\(time($0.element.startMs)) --> \(time($0.element.endMs))\n\($0.element.text)\n" }.joined(separator: "\n").utf8)
    }

    // MARK: Decoding

    static func decode(_ data: Data) -> String? {
        if data.starts(with: [0xFF, 0xFE]) || data.starts(with: [0xFE, 0xFF]) {
            return String(data: data, encoding: .utf16)
        }
        if let utf8 = String(data: data, encoding: .utf8) { return utf8 }
        return String(data: data, encoding: .windowsCP1252)
    }

    // MARK: Blocks

    /// Longest line kept (before markup is stripped). Longer lines are clipped: no cue text can need more.
    static let maxLineLength = 4 * maxCueTextLength
    /// Characters kept per block; further lines of an oversized block are dropped.
    static let maxBlockLength = 8 * maxCueTextLength

    /// Calls `body` for each blank-line-separated block of trimmed, length-bounded lines, one block at a time
    /// (memory is bounded by `maxBlockLength`, whatever the input). Handles \n, \r\n and \r. Stops as soon as
    /// `shouldContinue` returns false.
    static func forEachBlock(in text: Substring, while shouldContinue: () -> Bool, _ body: ([Substring]) -> Void) {
        var block: [Substring] = []
        var blockLength = 0
        func flush() {
            if !block.isEmpty { body(block) }
            block.removeAll(keepingCapacity: true)
            blockLength = 0
        }
        func take(_ rawLine: Substring) {
            let line = rawLine.trimmingSuffixWhitespace()
            if line.allSatisfy(\.isWhitespace) {
                flush()
            } else if blockLength < maxBlockLength {
                let clipped = line.prefix(maxLineLength)
                block.append(clipped)
                blockLength += clipped.count
            }
        }
        var lineStart = text.startIndex
        var index = text.startIndex
        while index < text.endIndex {
            let ch = text[index]
            let next = text.index(after: index)
            if ch == "\n" || ch == "\r\n" || ch == "\r" {
                take(text[lineStart..<index])
                guard shouldContinue() else { return }
                lineStart = next
            }
            index = next
        }
        take(text[lineStart...])
        if shouldContinue() { flush() }
    }

    static func parseBlock(_ lines: [Substring], format: SubtitleFormat) -> SubtitleCue? {
        // The timing line is the first line containing "-->" within the first two lines
        // (SRT: index line then timing; VTT: optional identifier then timing).
        guard let timingIndex = lines.prefix(2).firstIndex(where: { $0.contains("-->") }) else { return nil }
        guard let (start, end) = parseTiming(lines[timingIndex]), end > start else { return nil }
        let textLines = lines[(timingIndex + 1)...].map { stripMarkup($0) }.filter { !$0.isEmpty }
        guard !textLines.isEmpty else { return nil }
        var text = textLines.joined(separator: "\n")
        if text.count > maxCueTextLength { text = String(text.prefix(maxCueTextLength)) }
        return SubtitleCue(startMs: start, endMs: end, text: text)
    }

    /// "00:01:02,345 --> 00:01:04,000 align:start" → (62345, 64000).
    static func parseTiming(_ line: Substring) -> (Int64, Int64)? {
        guard let arrow = line.range(of: "-->") else { return nil }
        let left = line[..<arrow.lowerBound].trimmingWhitespace()
        let right = line[arrow.upperBound...].trimmingWhitespace()
        let rightTime = right.prefix { !$0.isWhitespace }
        guard let start = parseTimestamp(left), let end = parseTimestamp(rightTime) else { return nil }
        return (start, end)
    }

    /// Accepts "hh:mm:ss,mmm", "hh:mm:ss.mmm", "mm:ss.mmm" (hours of any length; 1–3 fraction digits).
    static func parseTimestamp(_ text: Substring) -> Int64? {
        let parts = text.split(separator: ":", omittingEmptySubsequences: false)
        guard parts.count == 2 || parts.count == 3 else { return nil }
        let secondsPart = parts[parts.count - 1]
        let fields = secondsPart.split(maxSplits: 1, omittingEmptySubsequences: false) { $0 == "," || $0 == "." }
        guard fields.count == 2,
              fields[0].count == 2, let seconds = digits(fields[0]), seconds < 60,
              (1...3).contains(fields[1].count), let fraction = digits(fields[1]) else { return nil }
        let millis = fraction * [100, 10, 1][fields[1].count - 1]
        guard parts[parts.count - 2].count == 2, let minutes = digits(parts[parts.count - 2]), minutes < 60 else {
            return nil
        }
        var hours: Int64 = 0
        if parts.count == 3 {
            guard (1...4).contains(parts[0].count), let h = digits(parts[0]) else { return nil }
            hours = h
        }
        return ((hours * 60 + minutes) * 60 + seconds) * 1000 + millis
    }

    private static func digits(_ text: Substring) -> Int64? {
        guard !text.isEmpty, text.unicodeScalars.allSatisfy({ ("0"..."9").contains($0) }) else { return nil }
        return Int64(text)
    }

    /// Removes `<…>` tags and `{\…}` override blocks; decodes the common HTML entities. A `<` or `{\` that is
    /// never closed on the line is ordinary text and is kept.
    static func stripMarkup(_ line: Substring) -> String {
        let chars = Array(line)
        var out = ""
        out.reserveCapacity(chars.count)
        // Linear time on hostile input: once a closer is known to be absent from the rest of the line,
        // later openers of that kind are not searched again.
        var closerMissing: Set<Character> = []
        var i = 0
        while i < chars.count {
            let ch = chars[i]
            let closer: Character? = switch ch {
            case "<": ">"
            case "{" where i + 1 < chars.count && chars[i + 1] == "\\": "}"
            default: nil
            }
            if let closer, !closerMissing.contains(closer) {
                if let close = chars[(i + 1)...].firstIndex(of: closer) {
                    i = close + 1
                    continue
                }
                closerMissing.insert(closer)
            }
            out.append(ch)
            i += 1
        }
        let decoded = out
            .replacingOccurrences(of: "&lt;", with: "<")
            .replacingOccurrences(of: "&gt;", with: ">")
            .replacingOccurrences(of: "&nbsp;", with: " ")
            .replacingOccurrences(of: "&amp;", with: "&")
        return decoded.trimmingCharacters(in: .whitespaces)
    }
}

extension Substring {
    fileprivate func trimmingWhitespace() -> Substring {
        trimmingSuffixWhitespace().drop(while: \.isWhitespace)
    }

    fileprivate func trimmingSuffixWhitespace() -> Substring {
        var end = endIndex
        while end > startIndex {
            let before = index(before: end)
            guard self[before].isWhitespace else { break }
            end = before
        }
        return self[startIndex..<end]
    }
}
