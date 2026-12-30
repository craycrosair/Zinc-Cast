/// The channels of an imported playlist in the form that the Android app keeps in its backups.
public enum AndroidChannels {
    private static let magic = 0x5A43504C, most = 200_000

    public static func read(_ b: [UInt8]) -> [LiveChannel]? {
        var at = 0, bad = false
        func int(_ n: Int) -> Int { guard at + n <= b.count else { bad = true; return 0 }; defer { at += n }; return Int(number(b, at, n)) }
        func word() -> String { let n = int(2); guard !bad, at + n <= b.count else { bad = true; return "" }; defer { at += n }; return String(decoding: b[at..<(at + n)], as: UTF8.self) }
        func maybe() -> String? { int(1) == 1 ? word() : nil }
        guard int(4) == magic, [2, 3].contains(int(4)) else { return nil }
        _ = word(); _ = int(1); _ = word(); _ = maybe(); _ = word(); _ = int(8); _ = int(8); _ = int(4)
        let count = int(4)
        guard !bad, count >= 0, count <= most else { return nil }
        var out: [LiveChannel] = []
        for n in 0..<count {
            var c = LiveChannel(id: "\(n)", name: word(), streamURL: word(), group: maybe(), logoURL: maybe())
            let flags = int(1)
            c.needsHeaders = flags & 1 == 1
            c.tvgID = maybe()
            if flags & 2 == 2 { c.requestHeaders = StreamHeaderSet(userAgent: maybe(), referer: maybe(), origin: maybe()) }
            if bad { return nil }
            if WebInput.httpURL(c.streamURL) != nil { out.append(c) }
        }
        return out
    }

    public static func write(_ channels: [LiveChannel], id: String, title: String, file: String, added: Int64) -> [UInt8] {
        func int(_ v: Int64, _ n: Int) -> [UInt8] { (0..<n).map { UInt8(truncatingIfNeeded: v >> (8 * (n - 1 - $0))) } }
        func word(_ s: String) -> [UInt8] { let u = Array(s.utf8.prefix(65_000)); return int(Int64(u.count), 2) + u }
        func maybe(_ s: String?) -> [UInt8] { s.map { [1] + word($0) } ?? [0] }
        var out = int(Int64(magic), 4) + int(3, 4) + word(id) + [1] + word("file-import:" + id) + maybe(file) + word(title) + int(added, 8) + int(added, 8) + int(0, 4) + int(Int64(channels.count), 4)
        for c in channels {
            out += word(c.name); out += word(c.streamURL); out += maybe(c.group); out += maybe(c.logoURL)
            out.append((c.needsHeaders ? 1 : 0) | (c.requestHeaders == nil ? 0 : 2))
            out += maybe(c.tvgID)
            if let h = c.requestHeaders { out += maybe(h.userAgent); out += maybe(h.referer); out += maybe(h.origin) }
        }
        return out
    }
}
