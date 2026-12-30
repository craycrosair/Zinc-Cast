/// Unpacks DEFLATE (RFC 1951) and zlib (RFC 1950): for subtitles inside films and for backup files. Written here so that
/// it runs in the tests on Linux too. Bounded by `most`; nil for damaged data.
public enum Inflate {
    public static func zlib(_ b: [UInt8], most: Int) -> [UInt8]? {
        guard b.count > 6, b[0] & 0x0F == 8, (Int(b[0]) << 8 | Int(b[1])) % 31 == 0, b[1] & 0x20 == 0 else { return nil }
        return raw(b[2...], most: most)
    }

    private struct Code { // canonical Huffman code
        var counts = [Int](repeating: 0, count: 16), symbols: [Int] = []
        init(_ lengths: ArraySlice<Int>) {
            for l in lengths { counts[l] += 1 }
            counts[0] = 0
            var at = [Int](repeating: 0, count: 17)
            for i in 1..<16 { at[i + 1] = at[i] + counts[i] }
            symbols = [Int](repeating: 0, count: lengths.count)
            for (s, l) in lengths.enumerated() where l > 0 { symbols[at[l]] = s; at[l] += 1 }
        }
    }

    private static let lengthBase = [3, 4, 5, 6, 7, 8, 9, 10, 11, 13, 15, 17, 19, 23, 27, 31, 35, 43, 51, 59, 67, 83, 99, 115, 131, 163, 195, 227, 258]
    private static let lengthBits = [0, 0, 0, 0, 0, 0, 0, 0, 1, 1, 1, 1, 2, 2, 2, 2, 3, 3, 3, 3, 4, 4, 4, 4, 5, 5, 5, 5, 0]
    private static let farBase = [1, 2, 3, 4, 5, 7, 9, 13, 17, 25, 33, 49, 65, 97, 129, 193, 257, 385, 513, 769, 1025, 1537, 2049, 3073, 4097, 6145, 8193, 12289, 16385, 24577]
    private static let farBits = [0, 0, 0, 0, 1, 1, 2, 2, 3, 3, 4, 4, 5, 5, 6, 6, 7, 7, 8, 8, 9, 9, 10, 10, 11, 11, 12, 12, 13, 13]
    private static let order = [16, 17, 18, 0, 8, 7, 9, 6, 10, 5, 11, 4, 12, 3, 13, 2, 14, 1, 15]
    private static let fixed = (Code(([Int](repeating: 8, count: 144) + [Int](repeating: 9, count: 112) + [Int](repeating: 7, count: 24) + [Int](repeating: 8, count: 8))[...]),
                                Code([Int](repeating: 5, count: 30)[...]))

    public static func raw(_ input: ArraySlice<UInt8>, most: Int) -> [UInt8]? {
        var out: [UInt8] = [], pos = input.startIndex, buffer: UInt32 = 0, held = 0
        func bits(_ n: Int) -> Int? {
            while held < n { guard pos < input.endIndex else { return nil }; buffer |= UInt32(input[pos]) << UInt32(held); pos += 1; held += 8 }
            let v = Int(buffer & (1 << UInt32(n) - 1))
            buffer >>= UInt32(n); held -= n
            return v
        }
        func symbol(_ c: Code) -> Int? {
            var code = 0, first = 0, index = 0
            for l in 1..<16 {
                guard let b = bits(1) else { return nil }
                code |= b
                let n = c.counts[l]
                if code - n < first { return c.symbols[index + code - first] }
                index += n; first = (first + n) << 1; code <<= 1
            }
            return nil
        }
        while true {
            guard let last = bits(1), let type = bits(2) else { return nil }
            if type == 0 {
                buffer = 0; held = 0
                guard pos + 4 <= input.endIndex else { return nil }
                let n = Int(input[pos]) | Int(input[pos + 1]) << 8
                pos += 4
                guard pos + n <= input.endIndex, out.count + n <= most else { return nil }
                out += input[pos..<(pos + n)]; pos += n
            } else {
                guard type < 3 else { return nil }
                var (words, far) = fixed
                if type == 2 {
                    guard let a = bits(5), let b = bits(5), let c = bits(4), a + 257 <= 286, b + 1 <= 30 else { return nil }
                    var l = [Int](repeating: 0, count: 19)
                    for i in 0..<(c + 4) { guard let v = bits(3) else { return nil }; l[order[i]] = v }
                    let small = Code(l[...])
                    var lengths: [Int] = []
                    while lengths.count < a + b + 258 {
                        guard let s = symbol(small) else { return nil }
                        if s < 16 { lengths.append(s); continue }
                        guard let n = bits([2, 3, 7][s - 16]), s != 16 || !lengths.isEmpty else { return nil }
                        lengths += [Int](repeating: s == 16 ? lengths.last! : 0, count: n + (s == 18 ? 11 : 3))
                    }
                    guard lengths.count == a + b + 258 else { return nil }
                    words = Code(lengths[..<(a + 257)]); far = Code(lengths[(a + 257)...])
                }
                while true {
                    guard let s = symbol(words) else { return nil }
                    if s < 256 { guard out.count < most else { return nil }; out.append(UInt8(s)); continue }
                    if s == 256 { break }
                    guard s <= 285, let x = bits(lengthBits[s - 257]), let d = symbol(far), d < 30, let y = bits(farBits[d]) else { return nil }
                    let n = lengthBase[s - 257] + x, back = farBase[d] + y
                    guard back <= out.count, out.count + n <= most else { return nil }
                    for _ in 0..<n { out.append(out[out.count - back]) }
                }
            }
            if last == 1 { return out }
        }
    }
}
