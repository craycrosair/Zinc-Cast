import Foundation
import ZincCastKit

/// One file with the person's own setup, the same as the Android app's: playlists with their favourites, shortcuts, places in
/// videos, recent casts and settings. Restoring adds to what is there and never deletes. The file is untrusted.
@MainActor enum Backup {
    static func save() throws -> URL {
        var files: [(name: String, data: [UInt8])] = [], lists: [[String: Any]] = []
        for (n, l) in Live.shared.lists.enumerated() {
            var o: [String: Any] = ["id": l.id, "title": l.title, "at": l.added, "fav": l.favourites]
            if let g = l.guide { o["guide"] = g }
            if let u = l.url { o["url"] = u } else {
                o["file"] = l.file ?? "playlist.m3u"
                if let c = Live.shared.channels[l.id] { let name = "channels-\(n).bin"; files.append((name, AndroidChannels.write(c, id: l.id, title: l.title, file: l.file ?? "playlist.m3u", added: l.added))); o["channels"] = name }
            }
            lists.append(o)
        }
        let d = UserDefaults.standard
        var settings: [String: Any] = [:]
        for k in Choices.kept { settings[k] = d.object(forKey: k) }
        settings["appearance"] = Choices.looks.firstIndex(of: Choices.shared.appearance) ?? 0
        let root: [String: Any] = ["zincCastBackup": 1, "at": nowMs(), "playlists": lists, "ownShortcuts": true, "settings": settings, "player": [:] as [String: Any],
                                   "shortcuts": Shelf.shared.shortcuts.map { ["t": $0.title, "u": $0.url] }, "casts": try JSONSerialization.jsonObject(with: JSONEncoder().encode(Shelf.shared.casts))]
        files.append(("positions.json", [UInt8](Shelf.shared.memory.json)))
        files.append(("backup.json", [UInt8](try JSONSerialization.data(withJSONObject: root))))
        let day = Date().formatted(.iso8601.year().month().day())
        let to = URL.temporaryDirectory.appending(path: "Zinc Cast backup \(day).zip")
        try Data(Zip.write(files)).write(to: to, options: .atomic)
        return to
    }

    /// What was added, in words.
    static func restore(_ from: URL) async throws -> String {
        let scoped = from.startAccessingSecurityScopedResource()
        defer { if scoped { from.stopAccessingSecurityScopedResource() } }
        let damaged = Trouble(text: "This file is damaged or isn't a Zinc Cast backup.")
        guard let d = try? Data(contentsOf: from), d.count < 256 << 20, let files = await Task.detached(operation: { Zip.read([UInt8](d), most: 512 << 20) }).value, let main = files["backup.json"],
              let root = try? JSONSerialization.jsonObject(with: Data(main)) as? [String: Any], let version = root["zincCastBackup"] as? Int, version >= 1 else { throw damaged }
        if version > 1 { throw Trouble(text: "This backup was made by a newer version of Zinc Cast. Update the app first.") }
        var playlists = 0, favourites = 0, left: [String] = []
        for o in (root["playlists"] as? [[String: Any]] ?? []).prefix(40) {
            let title = String((o["title"] as? String ?? "Playlist").prefix(60))
            var l = ChannelList(id: UUID().uuidString.lowercased(), title: title, added: o["at"] as? Int64 ?? nowMs())
            l.favourites = (o["fav"] as? [String] ?? []).filter(FavouriteKey.isKey)
            l.guide = (o["guide"] as? String).flatMap { WebInput.httpURL($0) == nil ? nil : $0 }
            var channels: [LiveChannel]?
            if let u = o["url"] as? String { guard WebInput.httpURL(u) != nil else { left.append(title); continue }; l.url = u }
            else {
                l.file = String((o["file"] as? String ?? "playlist.m3u").prefix(200))
                channels = (o["channels"] as? String).flatMap { files[$0] }.flatMap(AndroidChannels.read)
                guard let c = channels else { left.append(title); continue }
                l.count = c.count; l.updated = l.added
            }
            let r = Live.shared.add(restored: l, channels: channels)
            if r.new { playlists += 1 }
            favourites += r.favourites
        }
        var places = 0
        if let p = files["positions.json"], let m = PlaybackMemory(json: Data(p)) { places = Shelf.shared.memory.merge(m) }
        let known = Set(Shelf.shared.shortcuts.map(\.url))
        let more = (root["shortcuts"] as? [[String: Any]] ?? []).prefix(500).compactMap { o -> Shortcut? in
            guard let u = o["u"] as? String, WebInput.httpURL(u) != nil, !known.contains(u) else { return nil }
            return Shortcut(title: String((o["t"] as? String ?? u).prefix(200)), url: u)
        }
        Shelf.shared.shortcuts += more
        if let c = root["casts"], let data = try? JSONSerialization.data(withJSONObject: c), let list = try? JSONDecoder().decode([CastRecord].self, from: data) {
            let have = Set(Shelf.shared.casts.map(\.url))
            Shelf.shared.casts = Array((Shelf.shared.casts + list.filter { WebInput.httpURL($0.url) != nil && !have.contains($0.url) }).sorted { $0.at > $1.at }.prefix(50))
        }
        Choices.shared.take(root["settings"] as? [String: Any] ?? [:])
        func n(_ c: Int, _ one: String, _ many: String) -> String? { c == 0 ? nil : c == 1 ? "1 \(one)" : "\(c) \(many)" }
        let got = [n(playlists, "playlist", "playlists"), n(favourites, "favourite", "favourites"), n(more.count, "shortcut", "shortcuts"), n(places, "place in a video", "places in videos")].compactMap { $0 }
        return (got.isEmpty ? "Everything in this backup was here already." : "Restored " + got.joined(separator: ", ") + ".") + (left.isEmpty ? "" : " Not added: " + left.joined(separator: ", ") + ".")
    }
}

extension Choices {
    /// As the Android app numbers them.
    static let looks = ["dark", "light", "system"]
    /// Only settings this version knows, and only in the form it expects.
    func take(_ s: [String: Any]) {
        func bool(_ k: String, _ p: ReferenceWritableKeyPath<Choices, Bool>) { if let n = s[k] as? NSNumber, CFGetTypeID(n) == CFBooleanGetTypeID() { self[keyPath: p] = n.boolValue } }
        bool("tapPlays", \.tapPlays); bool("block_ads", \.blockAds); bool("left_handed", \.leftHanded); bool("reduce_transparency", \.solid); bool("reduce_motion", \.still)
        bool("list_navigation", \.listMenu); bool("desktop_site", \.desktopSite); bool("photo_shuffle", \.photoShuffle); bool("dialTurned", \.dialTurned); bool("subtitle_box", \.subtitleBox)
        if let n = s["appearance"] as? Int, Self.looks.indices.contains(n) { appearance = Self.looks[n] }
        if let n = s["seek_interval"] as? Int, [5, 10, 15, 30].contains(n) { skipSeconds = n }
        if let n = s["photo_interval"] as? Int, (2...120).contains(n) { photoSeconds = n }
        if let v = s["video_sort"] as? String, v.count < 30 { videoSort = v }
        if let v = s["music_track_sort"] as? String, v.count < 30 { musicSort = v }
        if let l = s["sites_with_ads"] as? [String] { sitesWithAds.formUnion(l.prefix(1_000).map { String($0.prefix(300)) }) }
    }
}
