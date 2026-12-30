import Observation
import PhotosUI
import SwiftUI
import ZincCastKit

/// The photos the person picked for Zinc Cast. The app sees no others. Copies are kept, ready for a TV (JPEG, at most 4K).
@MainActor @Observable final class Album {
    static let shared = Album()
    private(set) var photos: [String] = []
    private(set) var adding: (done: Int, all: Int)?
    /// The slideshow: where it plays and which photo is up.
    private(set) var show: Show?
    struct Show { var tv: Bool, order: [String], index: Int, playing = true; var photo: String { order[index] } }
    @ObservationIgnored private var job: Task<Void, Never>?
    private static let folder: URL = { let u = Shelf.folder.appending(path: "photos", directoryHint: .isDirectory); try? FileManager.default.createDirectory(at: u, withIntermediateDirectories: true); return u }()

    private init() { photos = (try? Data(contentsOf: Self.folder.appending(path: "list.json"))).flatMap { try? JSONDecoder().decode([String].self, from: $0) } ?? [] }
    private func keep() { try? JSONEncoder().encode(photos).write(to: Self.folder.appending(path: "list.json"), options: .atomic) }
    nonisolated static func place(_ id: String) -> URL { URL.applicationSupportDirectory.appending(path: "ZincCast/photos/\(id).jpg") }

    func add(_ items: [PhotosPickerItem]) {
        guard !items.isEmpty else { return }
        adding = (0, items.count)
        Task {
            var bad = 0
            for i in items {
                let id = UUID().uuidString
                if let d = try? await i.loadTransferable(type: Data.self), await Task.detached(operation: { Self.store(d, Self.place(id)) }).value { photos.append(id) } else { bad += 1 }
                adding?.done += 1
            }
            adding = nil
            keep()
            if bad > 0 { Casting.shared.say(bad == 1 ? "1 photo couldn't be added" : "\(bad) photos couldn't be added") }
        }
    }

    nonisolated private static func store(_ d: Data, _ to: URL) -> Bool {
        let o: [CFString: Any] = [kCGImageSourceCreateThumbnailFromImageAlways: true, kCGImageSourceCreateThumbnailWithTransform: true, kCGImageSourceThumbnailMaxPixelSize: 3840]
        guard let s = CGImageSourceCreateWithData(d as CFData, nil), let i = CGImageSourceCreateThumbnailAtIndex(s, 0, o as CFDictionary), let j = UIImage(cgImage: i).jpegData(compressionQuality: 0.9) else { return false }
        return (try? j.write(to: to, options: .atomic)) != nil
    }

    nonisolated static func picture(_ id: String, side: Int) async -> UIImage? {
        await Task.detached {
            let o: [CFString: Any] = [kCGImageSourceCreateThumbnailFromImageAlways: true, kCGImageSourceThumbnailMaxPixelSize: side]
            guard let s = CGImageSourceCreateWithURL(place(id) as CFURL, nil), let i = CGImageSourceCreateThumbnailAtIndex(s, 0, o as CFDictionary) else { return nil }
            return UIImage(cgImage: i)
        }.value
    }

    func remove(_ ids: Set<String>) {
        photos.removeAll { ids.contains($0) }
        ids.forEach { try? FileManager.default.removeItem(at: Self.place($0)) }
        keep()
    }
    func move(_ ids: Set<String>, toStart: Bool) {
        let moved = photos.filter { ids.contains($0) }, rest = photos.filter { !ids.contains($0) }
        photos = toStart ? moved + rest : rest + moved
        keep()
    }

    // MARK: Slideshow

    func start(at id: String? = nil, tv: Bool) {
        guard !photos.isEmpty else { return }
        var order = photos
        if Choices.shared.photoShuffle { order.shuffle(); if let id, let i = order.firstIndex(of: id) { order.swapAt(0, i) } }
        show = Show(tv: tv, order: order, index: id.flatMap { order.firstIndex(of: $0) } ?? 0)
        run()
    }
    private func run() {
        job?.cancel()
        job = Task {
            while !Task.isCancelled, let s = show {
                if s.tv { await Casting.shared.show(photo: s.photo) }
                try? await Task.sleep(for: .seconds(Choices.shared.photoSeconds))
                while !Task.isCancelled, show?.playing == false { try? await Task.sleep(for: .milliseconds(200)) }
                if Task.isCancelled { return }
                if let now = show { show!.index = (now.index + 1) % now.order.count }
            }
        }
    }
    func toggle() { show?.playing.toggle() }
    func step(_ by: Int) { guard let s = show else { return }; show!.index = (s.index + by + s.order.count) % s.order.count; run() }
    func stop() { job?.cancel(); let tv = show?.tv == true; show = nil; if tv { Casting.shared.stop(undo: false) } }
    /// The TV has something else to do.
    func tvLeft() { if show?.tv == true { job?.cancel(); show = nil } }
}
