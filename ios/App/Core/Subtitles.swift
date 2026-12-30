import Foundation
import Observation
import ZincCastKit

/// A subtitle file the person added to a video, kept in the app as SRT.
struct SubtitleFile: Codable, Hashable, Identifiable { var id: String, label: String, language: String? }

@MainActor @Observable final class SubtitleFiles {
    static let shared = SubtitleFiles()
    private var lists: [String: [SubtitleFile]] = [:]
    private let folder = Shelf.folder.appending(path: "subtitles", directoryHint: .isDirectory)

    private init() {
        lists = (try? Data(contentsOf: folder.appending(path: "list.json"))).flatMap { try? JSONDecoder().decode([String: [SubtitleFile]].self, from: $0) } ?? [:]
    }

    func list(_ item: String) -> [SubtitleFile] { lists[PlaybackKeys.of(item)] ?? [] }
    private func place(_ f: SubtitleFile) -> URL { folder.appending(path: f.id + ".srt") }
    func data(_ f: SubtitleFile) -> Data? { try? Data(contentsOf: place(f)) }
    func cues(_ f: SubtitleFile) -> [SubtitleCue] { data(f).flatMap { try? SubtitleParser.parse($0).cues } ?? [] }

    /// The file chosen for this video, if one is.
    func chosen(_ item: String) -> SubtitleFile? {
        guard case let .imported(id)? = Shelf.shared.memory[item]?.subtitle else { return nil }
        return list(item).first { $0.id == id }
    }

    @discardableResult func add(_ data: Data, name: String, language: String? = nil, to item: String, choose: Bool = true) throws -> SubtitleFile {
        let cues: [SubtitleCue]
        do { cues = try SubtitleParser.parse(data).cues } catch {
            throw Trouble(text: switch error { case .tooLarge: "This subtitle file is too large."; case .unreadableText: "Zinc Cast couldn't read this file."; case .noCues: "This isn't a subtitle format Zinc Cast reads (SRT, WebVTT or ASS), or it has no lines." })
        }
        let f = SubtitleFile(id: UUID().uuidString, label: String(name.prefix(64)), language: language)
        try FileManager.default.createDirectory(at: folder, withIntermediateDirectories: true)
        try SubtitleParser.srt(cues).write(to: place(f), options: .atomic)
        lists[PlaybackKeys.of(item), default: []].append(f)
        save()
        if choose { Shelf.shared.memory.change(item, now: nowMs()) { $0.subtitle = .imported(f.id) } }
        return f
    }

    func remove(_ f: SubtitleFile, from item: String) {
        try? FileManager.default.removeItem(at: place(f))
        lists[PlaybackKeys.of(item)]?.removeAll { $0 == f }
        if case .imported(f.id)? = Shelf.shared.memory[item]?.subtitle { Shelf.shared.memory.change(item, now: nowMs()) { $0.subtitle = nil } }
        save()
    }

    private func save() { try? JSONEncoder().encode(lists).write(to: folder.appending(path: "list.json"), options: .atomic) }

    /// Those that a website offers for its own video.
    func fetch(_ s: PageSubtitle, for item: String) async throws {
        guard let u = WebInput.httpURL(s.url) else { throw Trouble(text: "These subtitles can't be loaded.") }
        let (d, r) = try await URLSession.shared.data(from: u)
        guard (r as? HTTPURLResponse)?.statusCode == 200, d.count < 5 << 20 else { throw Trouble(text: "The website didn't hand over these subtitles.") }
        try add(d, name: s.label, language: s.language, to: item)
    }
}

/// The search on OpenSubtitles, with the person's own key.
struct OpenSubtitles {
    struct Found: Identifiable, Hashable { var id: Int, language: String?, name: String, downloads: Int, trusted: Bool, byMachine: Bool }
    let key: String
    private static let api = "https://api.opensubtitles.com/api/v1"
    private static let agent = "ZincCast v\(Bundle.main.infoDictionary?["CFBundleShortVersionString"] as? String ?? "1")"
    private static let unreadable = Trouble(text: "OpenSubtitles answered with something Zinc Cast can't read.")

    func search(_ words: String, languages: [String]) async throws -> [Found] {
        let query = words.trimmingCharacters(in: .whitespaces).lowercased().prefix(120)
        guard !query.isEmpty else { throw Trouble(text: "Type the name of the film or episode.") }
        // The service wants its parameters in alphabetical order and in lower case.
        var c = URLComponents(string: Self.api + "/subtitles")!
        let wanted = Set(languages.compactMap(Languages.base)).sorted().map { ["pt": "pt-pt", "zh": "zh-cn"][$0] ?? $0 }
        c.queryItems = (wanted.isEmpty ? [] : [URLQueryItem(name: "languages", value: wanted.joined(separator: ","))]) + [URLQueryItem(name: "query", value: String(query))]
        let json = try await ask(URLRequest(url: c.url!))
        guard let data = json["data"] as? [[String: Any]] else { throw Self.unreadable }
        return data.prefix(60).compactMap { d in
            guard let a = d["attributes"] as? [String: Any], let file = (a["files"] as? [[String: Any]])?.first, let id = file["file_id"] as? Int else { return nil }
            return Found(id: id, language: a["language"] as? String, name: a["release"] as? String ?? file["file_name"] as? String ?? "Subtitles", downloads: a["download_count"] as? Int ?? 0,
                         trusted: a["from_trusted"] as? Bool ?? false, byMachine: a["machine_translated"] as? Bool ?? a["ai_translated"] as? Bool ?? false)
        }
        .sorted { $0.downloads > $1.downloads }
    }

    func download(_ f: Found) async throws -> Data {
        var r = URLRequest(url: URL(string: Self.api + "/download")!)
        r.httpMethod = "POST"
        r.httpBody = try JSONSerialization.data(withJSONObject: ["file_id": f.id, "sub_format": "srt"])
        r.setValue("application/json", forHTTPHeaderField: "Content-Type")
        guard let link = try await ask(r)["link"] as? String, let u = URL(string: link), Self.isTheirs(u) else { throw Self.unreadable }
        // The link works by itself: the key stays out of it.
        let (d, a) = try await URLSession.shared.data(from: u)
        guard (a as? HTTPURLResponse)?.statusCode == 200 else { throw Trouble(text: "OpenSubtitles didn't hand over this file. Try another one.") }
        return d
    }

    private static func isTheirs(_ u: URL) -> Bool { u.scheme == "https" && u.user == nil && (u.host == "opensubtitles.com" || u.host?.hasSuffix(".opensubtitles.com") == true) }

    /// A key never goes on to another host.
    private final class Stay: NSObject, URLSessionTaskDelegate {
        func urlSession(_ s: URLSession, task: URLSessionTask, willPerformHTTPRedirection r: HTTPURLResponse, newRequest n: URLRequest) async -> URLRequest? { n.url?.host == "api.opensubtitles.com" && n.url?.scheme == "https" ? n : nil }
    }

    private func ask(_ request: URLRequest) async throws -> [String: Any] {
        var r = request
        r.setValue(key, forHTTPHeaderField: "Api-Key"); r.setValue(Self.agent, forHTTPHeaderField: "User-Agent"); r.setValue("application/json", forHTTPHeaderField: "Accept")
        let d: Data, a: URLResponse
        do { (d, a) = try await URLSession.shared.data(for: r, delegate: Stay()) } catch { throw Trouble(text: "OpenSubtitles can't be reached. Check your internet connection.") }
        switch (a as? HTTPURLResponse)?.statusCode ?? 0 {
        case 200: break
        case 401, 403: throw Trouble(text: "OpenSubtitles doesn't accept this key. Check it in Settings.")
        case 406: throw Trouble(text: "You've used today's downloads on OpenSubtitles. More are free again tomorrow.")
        case 429: throw Trouble(text: "OpenSubtitles asks for a short break. Try again in a moment.")
        case 500...599: throw Trouble(text: "OpenSubtitles is down right now. Try again later.")
        case let n: throw Trouble(text: "OpenSubtitles refused this (\(n)).")
        }
        guard let j = try? JSONSerialization.jsonObject(with: d) as? [String: Any] else { throw Self.unreadable }
        return j
    }
}
