import Darwin
import Foundation
import Network
import ZincCastKit

/// Finds DLNA TVs without multicast (see `TVSearch`). Calls `found` with each description address.
nonisolated final class TVFinder: Sendable {
    /// Addresses worth asking first: TVs used before and those that announce themselves by Bonjour (AirPlay, Cast).
    static func search(first known: [String], found: @escaping @Sendable (String) async -> Void) async {
        guard let wifi = wifiAddress() else { return }
        var asked = Set<String>()
        let own = TVSearch.text(wifi.address)
        let early = known + (await BonjourAddresses.collect(for: .milliseconds(900)))
        let first = early.filter { $0 != own && asked.insert($0).inserted }
        // The phone's own address is asked too: harmless, and it is where the tests' made-up TV lives.
        let rest = ([own] + TVSearch.neighbours(of: wifi.address, mask: wifi.mask).map(TVSearch.text)).filter { asked.insert($0).inserted }
        var seen = Set<String>()
        for round in [first, rest, first] where !Task.isCancelled && !round.isEmpty {
            for location in await ask(round) where seen.insert(location).inserted { await found(location) }
        }
    }

    /// Asks one address that the person typed.
    static func ask(one address: String, found: @escaping @Sendable (String) async -> Void) async { for l in await ask([address]) { await found(l) } }

    /// Sends the question to each address, twice, and collects the answers that arrive meanwhile.
    private static func ask(_ addresses: [String]) async -> [String] {
        await withCheckedContinuation { done in
            DispatchQueue.global(qos: .userInitiated).async { done.resume(returning: askNow(addresses)) }
        }
    }

    private static func askNow(_ addresses: [String]) -> [String] {
        let s = socket(AF_INET, SOCK_DGRAM, 0)
        guard s >= 0 else { return [] }
        defer { close(s) }
        var wait = timeval(tv_sec: 0, tv_usec: 2_000)
        setsockopt(s, SOL_SOCKET, SO_RCVTIMEO, &wait, socklen_t(MemoryLayout<timeval>.size))
        var locations: [String] = []
        for _ in 0..<2 {
            for address in addresses {
                var to = sockaddr_in()
                to.sin_len = UInt8(MemoryLayout<sockaddr_in>.size)
                to.sin_family = sa_family_t(AF_INET)
                to.sin_port = TVSearch.port.bigEndian
                guard inet_pton(AF_INET, address, &to.sin_addr) == 1 else { continue }
                let question = TVSearch.question(to: address)
                _ = question.withUnsafeBytes { bytes in
                    withUnsafePointer(to: &to) { p in
                        p.withMemoryRebound(to: sockaddr.self, capacity: 1) {
                            sendto(s, bytes.baseAddress, bytes.count, 0, $0, socklen_t(MemoryLayout<sockaddr_in>.size))
                        }
                    }
                }
                receive(s, into: &locations)
            }
        }
        wait = timeval(tv_sec: 0, tv_usec: 100_000)
        setsockopt(s, SOL_SOCKET, SO_RCVTIMEO, &wait, socklen_t(MemoryLayout<timeval>.size))
        let end = Date().addingTimeInterval(1.6)
        while Date() < end { receive(s, into: &locations) }
        return locations
    }

    private static func receive(_ s: Int32, into locations: inout [String]) {
        var buffer = [UInt8](repeating: 0, count: 4096)
        var from = sockaddr_in()
        var size = socklen_t(MemoryLayout<sockaddr_in>.size)
        let n = withUnsafeMutablePointer(to: &from) { p in
            p.withMemoryRebound(to: sockaddr.self, capacity: 1) { recvfrom(s, &buffer, buffer.count, 0, $0, &size) }
        }
        guard n > 0 else { return }
        let source = TVSearch.text(UInt32(bigEndian: from.sin_addr.s_addr))
        if let l = TVSearch.location(in: Data(buffer[0..<n]), from: source), !locations.contains(l) { locations.append(l) }
    }

    /// The Wi-Fi's (or a cable's) IPv4 address and mask, in host order.
    static func wifiAddress() -> (address: UInt32, mask: UInt32)? {
        var list: UnsafeMutablePointer<ifaddrs>?
        guard getifaddrs(&list) == 0 else { return nil }
        defer { freeifaddrs(list) }
        var best: (UInt32, UInt32)?
        for i in sequence(first: list!, next: { $0.pointee.ifa_next }) {
            let flags = Int32(i.pointee.ifa_flags)
            guard flags & (IFF_UP | IFF_RUNNING) == IFF_UP | IFF_RUNNING, flags & IFF_LOOPBACK == 0, flags & IFF_BROADCAST != 0,
                  let a = i.pointee.ifa_addr, a.pointee.sa_family == sa_family_t(AF_INET), let m = i.pointee.ifa_netmask
            else { continue }
            let address = UnsafeRawPointer(a).loadUnaligned(as: sockaddr_in.self).sin_addr.s_addr.bigEndian
            let mask = UnsafeRawPointer(m).loadUnaligned(as: sockaddr_in.self).sin_addr.s_addr.bigEndian
            guard TVSearch.isPrivate(address), address >> 16 != 0xA9FE else { continue }
            if best == nil || String(cString: i.pointee.ifa_name).hasPrefix("en") && best == nil { best = (address, mask) }
        }
        return best.map { (address: $0.0, mask: $0.1) }
    }
}

/// IPv4 addresses of TVs that announce AirPlay or Cast. Both names are in Info.plist (NSBonjourServices).
nonisolated enum BonjourAddresses {
    static func collect(for time: Duration) async -> [String] {
        let finder = Finder()
        await MainActor.run { finder.start() }
        try? await Task.sleep(for: time)
        return await MainActor.run { finder.stop() }
    }

    @MainActor private final class Finder: NSObject, NetServiceBrowserDelegate, NetServiceDelegate {
        private var browsers: [NetServiceBrowser] = []
        private var services: [NetService] = []
        private var addresses: [String] = []

        nonisolated override init() { super.init() }

        func start() {
            for type in ["_airplay._tcp.", "_googlecast._tcp."] {
                let b = NetServiceBrowser()
                b.delegate = self
                b.searchForServices(ofType: type, inDomain: "local.")
                browsers.append(b)
            }
        }

        func stop() -> [String] {
            browsers.forEach { $0.stop() }
            services.forEach { $0.stop() }
            return addresses
        }

        nonisolated func netServiceBrowser(_ browser: NetServiceBrowser, didFind service: NetService, moreComing: Bool) {
            nonisolated(unsafe) let service = service
            MainActor.assumeIsolated {
                services.append(service)
                service.delegate = self
                service.resolve(withTimeout: 2)
            }
        }

        nonisolated func netServiceDidResolveAddress(_ sender: NetService) {
            let found = (sender.addresses ?? []).compactMap { data -> String? in
                data.withUnsafeBytes { raw -> String? in
                    guard raw.count >= MemoryLayout<sockaddr_in>.size else { return nil }
                    let a = raw.loadUnaligned(as: sockaddr_in.self)
                    return a.sin_family == sa_family_t(AF_INET) ? TVSearch.text(UInt32(bigEndian: a.sin_addr.s_addr)) : nil
                }
            }
            MainActor.assumeIsolated { addresses += found }
        }
    }
}
