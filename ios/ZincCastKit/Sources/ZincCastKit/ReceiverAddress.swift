import Foundation

/// What the user typed to add a DLNA receiver by hand (fallback when SSDP discovery is unavailable on iOS,
/// e.g. without the multicast entitlement).
public enum ManualReceiverInput: Equatable, Sendable {
    /// A full device-description URL (`http://192.168.1.20:9197/dmr`). Passed to the Rust engine's
    /// `addRenderer(location:)`, which validates it again and is the authority.
    case descriptionURL(String)
    /// Only an address (and maybe a port). The description path is still unknown, so this cannot be paired
    /// with today's engine API; the UI asks for the full URL. See docs/IOS_DEVELOPMENT_PLAN.md §6.3.
    case address(ip: String, port: Int?)
}

public enum ManualReceiverError: Error, Equatable, Sendable {
    case empty
    case malformed
    case unsupportedScheme
    case credentialsNotAllowed
    /// Host names are refused (DNS rebinding); only IPv4 literals.
    case hostNameNotAllowed
    case ipv6NotSupported
    /// Not a private (10/8, 172.16/12, 192.168/16) or link-local (169.254/16) unicast address.
    case notLocalNetwork
    /// Allowed: 80, 443 and 1024–65535.
    case portNotAllowed
}

/// Validates manual receiver input with the same rules as the Rust `EndpointPolicy::strict()` (so the user gets
/// an immediate, specific message). This is a convenience check only: it never widens what Rust accepts.
public enum ManualReceiverAddress {
    public static func parse(_ raw: String) -> Result<ManualReceiverInput, ManualReceiverError> {
        let input = raw.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !input.isEmpty else { return .failure(.empty) }
        guard input.contains("://") else { return parseBare(input) }

        guard let components = URLComponents(string: input), let scheme = components.scheme?.lowercased() else {
            return .failure(.malformed)
        }
        guard scheme == "http" || scheme == "https" else { return .failure(.unsupportedScheme) }
        guard components.user == nil, components.password == nil else { return .failure(.credentialsNotAllowed) }
        guard let host = components.host, !host.isEmpty else { return .failure(.malformed) }
        let ip: String
        switch checkHost(host) {
        case let .success(value): ip = value
        case let .failure(error): return .failure(error)
        }
        let port = components.port
        if let port, !isAllowedPort(port) { return .failure(.portNotAllowed) }
        let path = components.percentEncodedPath
        if path.isEmpty || path == "/" {
            return .success(.address(ip: ip, port: port))
        }
        var normalized = URLComponents()
        normalized.scheme = scheme
        normalized.host = ip
        normalized.port = port
        normalized.percentEncodedPath = path
        normalized.percentEncodedQuery = components.percentEncodedQuery
        guard let url = normalized.string else { return .failure(.malformed) }
        return .success(.descriptionURL(url))
    }

    /// "192.168.1.20" or "192.168.1.20:9197".
    private static func parseBare(_ input: String) -> Result<ManualReceiverInput, ManualReceiverError> {
        if input.hasPrefix("[") || input.filter({ $0 == ":" }).count > 1 { return .failure(.ipv6NotSupported) }
        if input.contains("@") { return .failure(.credentialsNotAllowed) }
        if input.contains("/") { return .failure(.malformed) }
        let parts = input.split(separator: ":", omittingEmptySubsequences: false)
        var port: Int?
        if parts.count == 2 {
            guard let value = Int(parts[1]), (1...65_535).contains(value) else { return .failure(.malformed) }
            guard isAllowedPort(value) else { return .failure(.portNotAllowed) }
            port = value
        }
        switch checkHost(String(parts[0])) {
        case let .success(ip): return .success(.address(ip: ip, port: port))
        case let .failure(error): return .failure(error)
        }
    }

    private static func checkHost(_ host: String) -> Result<String, ManualReceiverError> {
        if host.hasPrefix("[") || host.contains(":") { return .failure(.ipv6NotSupported) }
        guard let octets = ipv4Octets(host) else {
            // Digits and dots only, but not a valid dotted quad (e.g. "192.168.1", "300.1.1.1").
            if host.allSatisfy({ $0.isNumber || $0 == "." }) { return .failure(.malformed) }
            return .failure(.hostNameNotAllowed)
        }
        guard isLocalUnicast(octets) else { return .failure(.notLocalNetwork) }
        return .success(octets.map(String.init).joined(separator: "."))
    }

    /// Strict dotted quad: four decimal parts 0–255, no leading zeros (avoids octal ambiguity).
    static func ipv4Octets(_ text: String) -> [Int]? {
        let parts = text.split(separator: ".", omittingEmptySubsequences: false)
        guard parts.count == 4 else { return nil }
        var octets: [Int] = []
        for part in parts {
            guard (1...3).contains(part.count),
                  part.unicodeScalars.allSatisfy({ ("0"..."9").contains($0) }),
                  !(part.count > 1 && part.hasPrefix("0")),
                  let value = Int(part), value <= 255 else { return nil }
            octets.append(value)
        }
        return octets
    }

    /// Same classes as Rust `check_peer_ip`: private or link-local unicast only.
    static func isLocalUnicast(_ o: [Int]) -> Bool {
        guard o.count == 4 else { return false }
        switch (o[0], o[1]) {
        case (10, _): return true
        case (172, 16...31): return true
        case (192, 168): return true
        case (169, 254): return true
        default: return false
        }
    }

    static func isAllowedPort(_ port: Int) -> Bool {
        port == 80 || port == 443 || (1_024...65_535).contains(port)
    }
}
