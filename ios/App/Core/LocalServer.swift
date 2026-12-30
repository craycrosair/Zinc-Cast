import Foundation
import Network

/// Serves the phone's own player from inside the app (127.0.0.1 only): films taken apart for it, and channels made fit for it.
nonisolated final class LocalServer: @unchecked Sendable {
    static let shared = LocalServer()
    struct Reply: Sendable { var type: String, body: Data; static func list(_ s: String) -> Reply { Reply(type: "application/vnd.apple.mpegurl", body: Data(s.utf8)) } }
    typealias Source = @Sendable (String) async -> Reply?

    private let queue = DispatchQueue(label: "zinc.local", attributes: .concurrent)
    private let lock = NSLock()
    private var listener: NWListener?
    private var sources: [String: Source] = [:]
    private var ready: Task<UInt16, any Error>?

    /// The address below which `source` answers. The name in it can't be guessed.
    func serve(_ source: @escaping Source) async throws -> URL {
        let port = try await start()
        let key = UUID().uuidString.lowercased()
        lock.withLock { sources[key] = source }
        return URL(string: "http://127.0.0.1:\(port)/\(key)/")!
    }

    func end(_ url: URL) { let key = url.pathComponents.dropFirst().first ?? ""; lock.withLock { _ = sources.removeValue(forKey: key) } }

    private func start() async throws -> UInt16 {
        let t: Task<UInt16, any Error> = lock.withLock {
            // While the app slept, iOS may have closed the port.
            if let ready, listener?.state == .ready || listener?.state == .setup || listener == nil { return ready }
            let new = Task { try await self.open() }
            ready = new
            return new
        }
        return try await t.value
    }

    private func open() async throws -> UInt16 {
        let p = NWParameters.tcp
        p.requiredLocalEndpoint = .hostPort(host: .ipv4(.loopback), port: .any)
        p.allowLocalEndpointReuse = true
        let l = try NWListener(using: p)
        l.newConnectionHandler = { [weak self] c in guard let self else { return c.cancel() }; c.start(queue: queue); read(c, Data()) }
        let port: UInt16 = try await withCheckedThrowingContinuation { done in
            nonisolated(unsafe) var told = false
            l.stateUpdateHandler = { s in
                switch s {
                case .ready where !told: told = true; done.resume(returning: l.port?.rawValue ?? 0)
                case let .failed(e) where !told: told = true; done.resume(throwing: e)
                default: break
                }
            }
            l.start(queue: DispatchQueue(label: "zinc.local.listener"))
        }
        lock.withLock { listener = l }
        return port
    }

    private func read(_ c: NWConnection, _ before: Data) {
        c.receive(minimumIncompleteLength: 1, maximumLength: 16 << 10) { [weak self] data, _, over, error in
            guard let self, error == nil, let data else { return c.cancel() }
            let all = before + data
            guard let end = all.range(of: Data("\r\n\r\n".utf8)) else { return all.count > 32 << 10 || over ? c.cancel() : read(c, all) }
            let head = String(decoding: all[..<end.lowerBound], as: UTF8.self).split(separator: "\r\n").map(String.init)
            let first = (head.first ?? "").split(separator: " ")
            guard first.count == 3, first[0] == "GET" || first[0] == "HEAD" else { return c.cancel() }
            let path = first[1].split(separator: "?")[0].dropFirst().split(separator: "/", maxSplits: 1).map(String.init)
            let range = head.first { $0.lowercased().hasPrefix("range:") }
            guard path.count == 2, let source = lock.withLock({ sources[path[0]] }) else { return send(c, "404 Not Found", nil, range: nil, head: false) }
            Task {
                let r = await source(path[1])
                self.send(c, r == nil ? "404 Not Found" : "200 OK", r, range: range, head: first[0] == "HEAD")
            }
        }
    }

    private func send(_ c: NWConnection, _ status: String, _ r: Reply?, range: String?, head: Bool) {
        var status = status, body = r?.body ?? Data(), more = ""
        let size = body.count
        if let range, r != nil, let bytes = range.split(separator: "=").last?.split(separator: "-", omittingEmptySubsequences: false), bytes.count == 2 {
            let from = Int(bytes[0].trimmingCharacters(in: .whitespaces)), to = Int(bytes[1].trimmingCharacters(in: .whitespaces))
            let a = from ?? max(0, size - (to ?? 0)), b = from == nil ? size - 1 : min(to ?? size - 1, size - 1)
            if a <= b, a < size { status = "206 Partial Content"; more = "Content-Range: bytes \(a)-\(b)/\(size)\r\n"; body = body.subdata(in: a..<(b + 1)) }
        }
        let text = "HTTP/1.1 \(status)\r\nContent-Type: \(r?.type ?? "text/plain")\r\nContent-Length: \(body.count)\r\nAccept-Ranges: bytes\r\nCache-Control: no-store\r\n\(more)Connection: keep-alive\r\n\r\n"
        c.send(content: Data(text.utf8) + (head ? Data() : body), completion: .contentProcessed { [weak self] e in
            if e == nil { self?.read(c, Data()) } else { c.cancel() }
        })
    }
}
