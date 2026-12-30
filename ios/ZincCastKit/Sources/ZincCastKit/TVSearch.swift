import Foundation

/// Finding DLNA TVs on an iPhone. iOS lets an app send multicast only with an entitlement that Apple grants on
/// request, so the usual search (one multicast question) isn't available. The same question may be sent to one
/// address at a time (UPnP Device Architecture 1.1, 1.3.2 "unicast M-SEARCH"), which needs only the Local Network
/// permission: first to addresses that announced themselves by Bonjour or were used before, then to every address
/// of the Wi-Fi's own range.
public enum TVSearch {
    public static let port: UInt16 = 1900
    public static let target = "urn:schemas-upnp-org:device:MediaRenderer:1"
    /// Larger networks are searched only around the phone's own address.
    public static let maximumAddresses = 1022

    public static func question(to address: String) -> Data {
        Data("M-SEARCH * HTTP/1.1\r\nHOST: \(address):\(port)\r\nMAN: \"ssdp:discover\"\r\nMX: 1\r\nST: \(target)\r\n\r\n".utf8)
    }

    /// The description address in an answer from `source`. The core checks it once more before using it.
    public static func location(in datagram: Data, from source: String) -> String? {
        guard datagram.count <= 4096, let text = String(data: datagram, encoding: .utf8) else { return nil }
        var lines = text.split(omittingEmptySubsequences: false) { $0.isNewline }[...]
        guard let first = lines.popFirst(), first.hasPrefix("HTTP/1."), first.contains(" 200") else { return nil }
        for line in lines {
            guard let colon = line.firstIndex(of: ":"), line[..<colon].lowercased() == "location" else { continue }
            let value = line[line.index(after: colon)...].trimmingCharacters(in: .whitespaces)
            guard value.count <= 1024, let url = URLComponents(string: value), url.host == source else { return nil }
            return value
        }
        return nil
    }

    /// Every other address of the network that `address` with `mask` belongs to, nearest first, because home
    /// routers hand out neighbouring addresses. Empty for a public address.
    public static func neighbours(of address: UInt32, mask: UInt32) -> [UInt32] {
        guard isPrivate(address) else { return [] }
        let hosts = UInt64(~mask)
        let network = address & mask
        let first: UInt32, last: UInt32
        if hosts >= 2, hosts <= UInt64(maximumAddresses + 1) {
            first = network + 1
            last = network + UInt32(hosts) - 1
        } else if hosts > UInt64(maximumAddresses + 1) {
            // The 256 around the phone.
            first = (address & 0xFFFF_FF00) + 1
            last = first + 253
        } else {
            return []
        }
        return (first...last).filter { $0 != address }.sorted {
            let a = $0 > address ? $0 - address : address - $0
            let b = $1 > address ? $1 - address : address - $1
            return a == b ? $0 > $1 : a < b
        }
    }

    public static func isPrivate(_ a: UInt32) -> Bool {
        a >> 24 == 10 || a >> 20 == 0xAC1 || a >> 16 == 0xC0A8 || a >> 16 == 0xA9FE
    }

    public static func text(_ a: UInt32) -> String {
        "\(a >> 24).\(a >> 16 & 255).\(a >> 8 & 255).\(a & 255)"
    }
}
