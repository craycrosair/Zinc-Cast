import AVFoundation
import Observation
import Photos
import UIKit
import UniformTypeIdentifiers
import ZincCastKit

/// A file on this iPhone, open for as long as this object is held.
nonisolated final class LocalFile: @unchecked Sendable {
    let url: URL, name: String, mime: String
    private let kept: AnyObject?, scope: URL?
    init(url: URL, name: String, kept: AnyObject? = nil, scope: URL? = nil) {
        self.url = url; self.name = name; self.kept = kept; self.scope = scope
        mime = UTType(filenameExtension: (name as NSString).pathExtension)?.preferredMIMEType ?? "video/mp4"
    }
    deinit { scope?.stopAccessingSecurityScopedResource() }
}

struct Trouble: LocalizedError { var text: String; var errorDescription: String? { text } }

/// The videos on this iPhone: those in Photos, those copied into the app's own folder, and those in folders the person chose.
/// Ids: `ph://…` for Photos, `app://…` for the app's folder, `folder://<n>/…` for a chosen one.
@MainActor @Observable final class Library: NSObject {
    static let shared = Library()
    enum Access { case unknown, all, some, none }

    private(set) var videos: [LocalVideo]?
    private(set) var grouped = VideoSeries.Library()
    private(set) var access = Access.unknown
    /// The chosen folders, by their names.
    private(set) var folders: [String] = []
    @ObservationIgnored private var bookmarks: [Data] = UserDefaults.standard.array(forKey: "folders") as? [Data] ?? []
    @ObservationIgnored private var loading: Task<Void, Never>?
    @ObservationIgnored private var assets: [String: PHAsset] = [:]
    @ObservationIgnored private var watching = false

    var hasSources: Bool { access == .all || access == .some || !bookmarks.isEmpty }

    /// Reads the list; asks for the photo library only when `ask` (a press by the person).
    func load(ask: Bool = false) {
        loading?.cancel()
        loading = Task {
            var status = PHPhotoLibrary.authorizationStatus(for: .readWrite)
            if ask, status == .notDetermined { status = await PHPhotoLibrary.requestAuthorization(for: .readWrite) }
            access = switch status { case .authorized: .all; case .limited: .some; case .notDetermined: .unknown; default: .none }
            var found: [LocalVideo] = []
            if access == .all || access == .some {
                if !watching { watching = true; PHPhotoLibrary.shared().register(self) }
                let (list, map) = await Task.detached { Self.photos() }.value
                found += list; assets = map
            }
            let roots = self.roots()
            folders = roots.map { $0.1.lastPathComponent }
            found += await Task.detached { Self.files(URL.documentsDirectory, "app://", folder: "Zinc Cast") }.value
            for (n, url) in roots { found += await Task.detached { Self.files(url, "folder://\(n)/", folder: url.lastPathComponent) }.value }
            if Task.isCancelled { return }
            videos = found
            grouped = VideoSeries.group(found)
        }
    }

    func roots() -> [(Int, URL)] {
        bookmarks.enumerated().compactMap { n, b in
            var stale = false
            guard let u = try? URL(resolvingBookmarkData: b, bookmarkDataIsStale: &stale), u.startAccessingSecurityScopedResource() else { return nil }
            return (n, u)
        }
    }

    func add(folder: URL) {
        guard folder.startAccessingSecurityScopedResource() else { return }
        defer { folder.stopAccessingSecurityScopedResource() }
        guard let b = try? folder.bookmarkData() else { return }
        bookmarks.append(b)
        UserDefaults.standard.set(bookmarks, forKey: "folders")
        load()
    }

    func removeFolders() { bookmarks = []; UserDefaults.standard.removeObject(forKey: "folders"); load() }

    nonisolated private static func photos() -> ([LocalVideo], [String: PHAsset]) {
        let o = PHFetchOptions()
        o.sortDescriptors = [NSSortDescriptor(key: "creationDate", ascending: false)]
        let all = PHAsset.fetchAssets(with: .video, options: o)
        var out: [LocalVideo] = [], map: [String: PHAsset] = [:]
        out.reserveCapacity(all.count)
        all.enumerateObjects { a, _, _ in
            let id = "ph://" + a.localIdentifier, name = PHAssetResource.assetResources(for: a).first?.originalFilename ?? "Video.mov"
            map[id] = a
            out.append(LocalVideo(id: id, fileName: name, durationMs: Int64(a.duration * 1000), folder: "Photos", folderID: "photos",
                                  modified: a.creationDate ?? .distantPast, width: a.pixelWidth, height: a.pixelHeight))
        }
        return (out, map)
    }

    nonisolated static let endings: Set<String> = ["mp4", "m4v", "mov", "mkv", "webm", "avi", "ts", "m2ts", "mts", "mpg", "mpeg", "3gp", "wmv", "flv", "ogv"]

    nonisolated private static func files(_ root: URL, _ prefix: String, folder: String) -> [LocalVideo] {
        let keys: [URLResourceKey] = [.fileSizeKey, .contentModificationDateKey, .isRegularFileKey]
        guard let all = FileManager.default.enumerator(at: root, includingPropertiesForKeys: keys, options: [.skipsHiddenFiles, .skipsPackageDescendants]) else { return [] }
        var out: [LocalVideo] = []
        let base = root.standardizedFileURL.path(percentEncoded: false)
        for case let u as URL in all where endings.contains(u.pathExtension.lowercased()) && out.count < 5_000 {
            guard let v = try? u.resourceValues(forKeys: Set(keys)), v.isRegularFile == true else { continue }
            let path = u.standardizedFileURL.path(percentEncoded: false), parent = u.deletingLastPathComponent()
            guard path.hasPrefix(base) else { continue }
            let inside = String(path.dropFirst(base.count)).trimmingCharacters(in: ["/"])
            let own = parent.standardizedFileURL == root.standardizedFileURL
            out.append(LocalVideo(id: prefix + inside, fileName: u.lastPathComponent, sizeBytes: Int64(v.fileSize ?? 0), folder: own ? folder : parent.lastPathComponent,
                                  folderID: prefix + (own ? "" : (inside as NSString).deletingLastPathComponent), modified: v.contentModificationDate ?? .distantPast))
        }
        return out
    }

    func video(_ id: String) -> LocalVideo? { videos?.first { $0.id == id } }

    // MARK: Opening

    static func isLocal(_ id: String) -> Bool { id.hasPrefix("ph://") || id.hasPrefix("app://") || id.hasPrefix("folder://") || id.hasPrefix("song://") || id.hasPrefix("file://") }

    func open(_ id: String) async throws -> LocalFile {
        if id.hasPrefix("ph://") { return try await photo(id) }
        if id.hasPrefix("app://") { return try file(URL.documentsDirectory.appending(path: String(id.dropFirst(6)))) }
        if id.hasPrefix("file://"), let u = URL(string: id) { return try file(u) }
        if id.hasPrefix("folder://"), let slash = id.dropFirst(9).firstIndex(of: "/"), let n = Int(id.dropFirst(9)[..<slash]), bookmarks.indices.contains(n) {
            var stale = false
            guard let root = try? URL(resolvingBookmarkData: bookmarks[n], bookmarkDataIsStale: &stale), root.startAccessingSecurityScopedResource() else { throw Self.gone }
            return try file(root.appending(path: String(id[id.index(after: slash)...])), scope: root)
        }
        throw Self.gone
    }

    private static let gone = Trouble(text: "This video can't be opened. It may have been moved or deleted.")

    private func file(_ u: URL, scope: URL? = nil) throws -> LocalFile {
        guard FileManager.default.isReadableFile(atPath: u.path(percentEncoded: false)) else { scope?.stopAccessingSecurityScopedResource(); throw Self.gone }
        return LocalFile(url: u, name: u.lastPathComponent, scope: scope)
    }

    private func asset(_ id: String) -> PHAsset? { assets[id] ?? PHAsset.fetchAssets(withLocalIdentifiers: [String(id.dropFirst(5))], options: nil).firstObject }

    /// How much of a video that is only in iCloud has arrived, 0 to 1.
    private(set) var arriving: Double?

    private func photo(_ id: String) async throws -> LocalFile {
        guard let a = asset(id) else { throw Self.gone }
        let name = PHAssetResource.assetResources(for: a).first?.originalFilename ?? "Video.mov"
        let o = PHVideoRequestOptions()
        o.version = .original; o.deliveryMode = .highQualityFormat; o.isNetworkAccessAllowed = true
        o.progressHandler = { p, _, _, _ in Task { @MainActor in Library.shared.arriving = p < 1 ? p : nil } }
        defer { arriving = nil }
        let got: AVURLAsset? = await withCheckedContinuation { done in
            PHImageManager.default().requestAVAsset(forVideo: a, options: o) { v, _, _ in
                nonisolated(unsafe) let v = v as? AVURLAsset
                done.resume(returning: v)
            }
        }
        guard let got else { throw Trouble(text: "This video couldn't be loaded from Photos.") }
        return LocalFile(url: got.url, name: name, kept: got)
    }

    func picture(_ id: String, side: CGFloat) async -> UIImage? {
        guard id.hasPrefix("ph://"), let a = asset(id) else { return nil }
        let o = PHImageRequestOptions()
        o.deliveryMode = .highQualityFormat; o.isNetworkAccessAllowed = true; o.resizeMode = .fast
        return await withCheckedContinuation { done in
            PHImageManager.default().requestImage(for: a, targetSize: CGSize(width: side, height: side), contentMode: .aspectFill, options: o) { i, _ in
                nonisolated(unsafe) let i = i
                done.resume(returning: i)
            }
        }
    }
}

extension Library: PHPhotoLibraryChangeObserver {
    nonisolated func photoLibraryDidChange(_ change: PHChange) { Task { @MainActor in Library.shared.load() } }
}
