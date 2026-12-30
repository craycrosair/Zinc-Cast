/// Small zip files: written unpacked, read packed or not. For backups. Everything read is bounded.
public enum Zip {
    public static func write(_ files: [(name: String, data: [UInt8])]) -> [UInt8] {
        func le(_ v: Int, _ n: Int) -> [UInt8] { (0..<n).map { UInt8(truncatingIfNeeded: v >> (8 * $0)) } }
        var out: [UInt8] = [], list: [UInt8] = []
        for f in files {
            let name = Array(f.name.utf8), at = out.count
            let about = le(0x0800, 2) + le(0, 2) + le(0, 2) + le(0x21, 2) + le(Int(crc(f.data)), 4) + le(f.data.count, 4) + le(f.data.count, 4) + le(name.count, 2) + le(0, 2)
            out += le(0x0403_4B50, 4) + le(20, 2) + about + name + f.data
            list += le(0x0201_4B50, 4) + le(20, 2) + le(20, 2) + about + le(0, 2) + le(0, 2) + le(0, 2) + le(0, 4) + le(at, 4) + name
        }
        return out + list + le(0x0605_4B50, 4) + le(0, 4) + le(files.count, 2) + le(files.count, 2) + le(list.count, 4) + le(out.count, 4) + le(0, 2)
    }

    /// The files by their names, or nil if this isn't a whole zip file. `most`: bytes in all once unpacked.
    public static func read(_ b: [UInt8], most: Int) -> [String: [UInt8]]? {
        func le(_ at: Int, _ n: Int) -> Int { at + n <= b.count ? (0..<n).reduce(0) { $0 | Int(b[at + $1]) << (8 * $1) } : 0 }
        guard b.count >= 22 else { return nil }
        guard let end = stride(from: b.count - 22, through: max(0, b.count - 66_000), by: -1).first(where: { le($0, 4) == 0x0605_4B50 }) else { return nil }
        var at = le(end + 16, 4), left = most, out: [String: [UInt8]] = [:]
        for _ in 0..<min(le(end + 10, 2), 2_000) {
            guard at + 46 <= b.count, le(at, 4) == 0x0201_4B50 else { return nil }
            let how = le(at + 10, 2), sum = le(at + 16, 4), packed = le(at + 20, 4), size = le(at + 24, 4), n = le(at + 28, 2), local = le(at + 42, 4)
            guard at + 46 + n <= b.count, local + 30 <= b.count, le(local, 4) == 0x0403_4B50, size <= left else { return nil }
            let name = String(decoding: b[(at + 46)..<(at + 46 + n)], as: UTF8.self), from = local + 30 + le(local + 26, 2) + le(local + 28, 2)
            guard from + packed <= b.count, let data = how == 0 ? Array(b[from..<(from + packed)]) : how == 8 ? Inflate.raw(b[from..<(from + packed)], most: size) : nil,
                  data.count == size, Int(crc(data)) == sum else { return nil }
            left -= size
            out[name] = data
            at += 46 + n + le(at + 30, 2) + le(at + 32, 2)
        }
        return out
    }

    private static let table: [UInt32] = (0..<256).map { n in (0..<8).reduce(UInt32(n)) { c, _ in c & 1 == 1 ? 0xEDB8_8320 ^ c >> 1 : c >> 1 } }
    static func crc(_ b: [UInt8]) -> UInt32 { ~b.reduce(~0) { table[Int(($0 ^ UInt32($1)) & 255)] ^ $0 >> 8 } }
}
