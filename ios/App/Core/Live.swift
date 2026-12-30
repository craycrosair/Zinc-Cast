import Foundation
import Observation
import ZincCastKit
import ZincCore

/// A playlist of channels that the person added.
struct ChannelList: Codable, Identifiable, Hashable {
    var id: String, title: String
    var url: String?
    var file: String?
    var added: Int64
    var favourites: [String] = []
    /// The guide the person gave, and those the playlist names.
    var guide: String?
    var guides: [String] = []
    var count = 0
    var updated: Int64?
    var etag: String?, modified: String?
}

@MainActor @Observable final class Live {
    static let shared = Live()

    private(set) var lists: [ChannelList] { didSet { write() } }
    private(set) var channels: [String: [LiveChannel]] = [:]
    private(set) var recent: [RecentChannel] { didSet { UserDefaults.standard.set(try? JSONEncoder().encode(recent), forKey: "recent_channels") } }
    private(set) var ready = false
    /// What is being fetched now, by the playlist's id.
    private(set) var progress: [String: String] = [:]
    private(set) var trouble: [String: String] = [:]
    /// What is on now and next, by the channel's address.
    private(set) var programmes: [String: [GuideProgramme]] = [:]

    @ObservationIgnored private var fetches: [String: PlaylistFetch] = [:]
    private static let folder: URL = { let u = Shelf.folder.appending(path: "live", directoryHint: .isDirectory); try? FileManager.default.createDirectory(at: u, withIntermediateDirectories: true); return u }()

    private init() {
        lists = (try? Data(contentsOf: Self.folder.appending(path: "lists.json"))).flatMap { try? JSONDecoder().decode([ChannelList].self, from: $0) } ?? []
        recent = UserDefaults.standard.data(forKey: "recent_channels").flatMap { try? JSONDecoder().decode([RecentChannel].self, from: $0) } ?? []
    }

    private func write() { try? JSONEncoder().encode(lists).write(to: Self.folder.appending(path: "lists.json"), options: .atomic) }
    nonisolated private static func place(_ folder: URL, _ id: String) -> URL { folder.appending(path: id + ".json") }

    func load() {
        guard !ready else { return }
        let ids = lists.map(\.id), folder = Self.folder
        Task {
            let found = await Task.detached { ids.reduce(into: [String: [LiveChannel]]()) { out, id in out[id] = (try? Data(contentsOf: Self.place(folder, id))).flatMap { try? JSONDecoder().decode([LiveChannel].self, from: $0) } } }.value
            channels.merge(found) { now, _ in now }
            ready = true
            // Once a day a playlist from the web is looked at again.
            for l in lists where l.url != nil && (l.updated ?? 0) < nowMs() - 86_400_000 { refresh(l.id) }
            loadGuides()
        }
    }

    // MARK: Adding

    func add(url raw: String, title: String?) throws -> String {
        let s = raw.trimmingCharacters(in: .whitespacesAndNewlines)
        guard let u = WebInput.httpURL(s.contains("://") ? s : "https://" + s) else { throw Trouble(text: "This isn't a link. It starts with https:// and leads to an M3U playlist.") }
        if let l = lists.first(where: { $0.url == u.absoluteString }) { throw Trouble(text: "This playlist is here already: \(l.title).") }
        guard lists.count < 20 else { throw Trouble(text: "There is room for 20 playlists. Remove one first.") }
        let id = UUID().uuidString.lowercased(), name = title?.trimmingCharacters(in: .whitespaces)
        lists.append(ChannelList(id: id, title: name.flatMap { $0.isEmpty ? nil : $0 } ?? u.host ?? "Playlist", url: u.absoluteString, added: nowMs()))
        refresh(id)
        return id
    }

    @discardableResult func add(file: Data, name: String, title: String? = nil) throws -> String {
        guard file.count < 64 << 20, let text = String(data: file, encoding: .utf8) ?? String(data: file, encoding: .windowsCP1252) else { throw Trouble(text: "This file can't be read as a playlist.") }
        let p: Playlist
        do { p = try parsePlaylist(text: text) } catch { throw Trouble(text: "This file isn't an M3U playlist, or it lists no channels.") }
        guard !p.channels.isEmpty else { throw Trouble(text: "This playlist lists no channels.") }
        let id = UUID().uuidString.lowercased()
        lists.append(ChannelList(id: id, title: title ?? (name as NSString).deletingPathExtension, file: name, added: nowMs()))
        take(p, id)
        return id
    }

    /// From a backup.
    func add(restored l: ChannelList, channels c: [LiveChannel]?) -> (new: Bool, favourites: Int) {
        if let i = lists.firstIndex(where: { l.url != nil ? $0.url == l.url : $0.file == l.file && $0.title == l.title && $0.url == nil }) {
            let gained = Set(l.favourites).subtracting(lists[i].favourites)
            lists[i].favourites += gained.sorted()
            if lists[i].guide == nil { lists[i].guide = l.guide }
            return (false, gained.count)
        }
        lists.append(l)
        if let c { channels[l.id] = c.enumerated().map { var x = $1; x.id = "\(l.id)#\($0)"; return x }; save(l.id) } else if l.url != nil { refresh(l.id) }
        return (true, l.favourites.count)
    }

    private func take(_ p: Playlist, _ id: String) {
        let list = p.channels.enumerated().map { n, c in
            LiveChannel(id: "\(id)#\(n)", name: c.name, streamURL: c.streamUrl, group: c.group, logoURL: c.logoUrl, tvgID: c.tvgId, needsHeaders: c.needsHeaders,
                        requestHeaders: c.requestHeaders.map { StreamHeaderSet(userAgent: $0.userAgent, referer: $0.referer, origin: $0.origin) })
        }
        channels[id] = list
        if let i = lists.firstIndex(where: { $0.id == id }) { lists[i].count = list.count; lists[i].updated = nowMs(); lists[i].guides = p.guideUrls }
        save(id)
        loadGuides()
    }

    private func save(_ id: String) {
        guard let c = channels[id] else { return }
        let to = Self.place(Self.folder, id)
        Task.detached(priority: .utility) { try? JSONEncoder().encode(c).write(to: to, options: [.atomic, .completeFileProtectionUntilFirstUserAuthentication]) }
    }

    func refresh(_ id: String) {
        guard progress[id] == nil, let l = lists.first(where: { $0.id == id }), let url = l.url, let engine = Casting.shared.engine else { return }
        progress[id] = "Connecting…"; trouble[id] = nil
        Task {
            defer { progress[id] = nil; fetches[id] = nil }
            do {
                let f = try engine.startPlaylistFetch(url: url, validators: channels[id] == nil ? nil : PlaylistValidators(etag: l.etag, lastModified: l.modified))
                fetches[id] = f
                let watch = Task { while !Task.isCancelled { try? await Task.sleep(for: .milliseconds(400)); let p = f.progress(); if progress[id] != nil { progress[id] = p.channels > 0 ? "\(p.channels.formatted()) channels…" : p.bytesReceived > 0 ? "Loading \(String(format: "%.1f", Double(p.bytesReceived) / 1e6)) MB…" : "Connecting…" } } }
                defer { watch.cancel() }
                switch try await f.result() {
                case let .notModified(v): change(id) { $0.updated = nowMs(); $0.etag = v.etag; $0.modified = v.lastModified }
                case let .fetched(p, v):
                    guard lists.contains(where: { $0.id == id }) else { return }
                    take(p, id); change(id) { $0.etag = v.etag; $0.modified = v.lastModified }
                }
            } catch ZincError.OperationCancelled { trouble[id] = "The download was stopped." } catch {
                let code = (error as? ZincError).map { errorCode(error: $0) } ?? ""
                trouble[id] = switch code {
                case "invalid_playlist": "This link doesn't lead to a playlist with channels."
                case "network_unavailable": "There is no internet connection."
                case "timeout": "The server didn't answer in time."
                case "response_too_large": "This playlist is too large."
                default: "The playlist couldn't be loaded. Check the link, or try again later."
                }
            }
        }
    }

    func cancel(_ id: String) { fetches[id]?.cancel() }
    func change(_ id: String, _ c: (inout ChannelList) -> Void) { if let i = lists.firstIndex(where: { $0.id == id }) { c(&lists[i]) } }
    func remove(_ id: String) {
        fetches[id]?.cancel()
        lists.removeAll { $0.id == id }; channels[id] = nil; recent.removeAll { $0.playlist == id }
        try? FileManager.default.removeItem(at: Self.place(Self.folder, id))
    }

    // MARK: Favourites and the last ones

    func isFavourite(_ c: LiveChannel) -> Bool { let k = FavouriteKey.of(c.streamURL); return lists.contains { $0.favourites.contains(k) } }
    func toggle(_ c: LiveChannel) {
        let k = FavouriteKey.of(c.streamURL), had = isFavourite(c)
        for i in lists.indices { if had { lists[i].favourites.removeAll { $0 == k } } else if channels[lists[i].id]?.contains(where: { $0.streamURL == c.streamURL }) == true { lists[i].favourites.append(k); break } }
    }
    var favourites: [LiveChannel] {
        var seen = Set<String>(), out: [LiveChannel] = []
        for l in lists where !l.favourites.isEmpty {
            let keys = Dictionary(l.favourites.enumerated().map { ($1, $0) }, uniquingKeysWith: { a, _ in a })
            // Hashing every address of a long list takes a while: remembered.
            let hits = keysOf(l.id).compactMap { k, c in keys[k].map { ($0, c) } }.sorted { $0.0 < $1.0 }
            for (_, c) in hits where seen.insert(c.streamURL).inserted { out.append(c) }
        }
        return out
    }
    @ObservationIgnored private var keyed: [String: (count: Int, updated: Int64?, map: [(String, LiveChannel)])] = [:]
    private func keysOf(_ id: String) -> [(String, LiveChannel)] {
        guard let c = channels[id] else { return [] }
        let at = lists.first { $0.id == id }?.updated
        if let k = keyed[id], k.count == c.count, k.updated == at { return k.map }
        let map = c.map { (FavouriteKey.of($0.streamURL), $0) }
        keyed[id] = (c.count, at, map)
        return map
    }

    func note(_ c: LiveChannel) {
        guard let l = lists.first(where: { channels[$0.id]?.contains { $0.streamURL == c.streamURL } == true }) else { return }
        let k = FavouriteKey.of(c.streamURL)
        recent = Array(([RecentChannel(playlist: l.id, key: k, at: nowMs())] + recent.filter { $0.key != k }).prefix(12))
    }
    var recents: [LiveChannel] { recent.compactMap { r in keysOf(r.playlist).first { $0.0 == r.key }?.1 } }

    func isChannel(_ url: String) -> Bool { channels.values.contains { $0.contains { $0.streamURL == url } } }

    // MARK: The guide

    func now(_ c: LiveChannel) -> GuideProgramme? { let t = nowMs(); return programmes[c.streamURL]?.first { $0.startMs <= t && t < $0.endMs } }
    func next(_ c: LiveChannel) -> GuideProgramme? { let t = nowMs(); return programmes[c.streamURL]?.first { $0.startMs > t } }

    @ObservationIgnored private var guideJob: Task<Void, Never>?
    func loadGuides() {
        guideJob?.cancel()
        guideJob = Task {
            guard let engine = Casting.shared.engine else { return }
            for l in lists {
                guard let c = channels[l.id], !c.isEmpty else { continue }
                let wanted = c.prefix(20_000).map { GuideWanted(tvgId: $0.tvgID, name: $0.name) }
                for link in (l.guide.map { [$0] } ?? l.guides).prefix(3) {
                    guard !Task.isCancelled, let found = try? await engine.fetchGuide(url: link, wanted: wanted, fromMs: nowMs() - 3 * 3_600_000, toMs: nowMs() + 24 * 3_600_000) else { continue }
                    var all = programmes
                    for g in found { for i in g.channels where c.indices.contains(Int(i)) { all[c[Int(i)].streamURL] = g.programmes } }
                    programmes = all
                }
            }
        }
    }
}
