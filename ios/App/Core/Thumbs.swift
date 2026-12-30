import AVFoundation
import SwiftUI
import UIKit
import ZincCastKit

/// Pictures of videos, songs and channels, kept while there is room.
@MainActor final class Thumbs {
    static let shared = Thumbs()
    private let kept = NSCache<NSString, UIImage>()
    private var running: [String: Task<UIImage?, Never>] = [:]
    private init() { kept.countLimit = 400; kept.totalCostLimit = 90 << 20 }

    func ready(_ id: String) -> UIImage? { kept.object(forKey: id as NSString) }

    func picture(_ id: String, _ make: @escaping @MainActor () async -> UIImage?) async -> UIImage? {
        if let i = ready(id) { return i }
        if let t = running[id] { return await t.value }
        let t = Task { await make() }
        running[id] = t
        let i = await t.value
        running[id] = nil
        if let i { kept.setObject(i, forKey: id as NSString, cost: Int(i.size.width * i.size.height * i.scale * i.scale) * 4) }
        return i
    }

    func video(_ id: String) async -> UIImage? {
        await picture(id) {
            if id.hasPrefix("ph://") { return await Library.shared.picture(id, side: 480) }
            guard Library.isLocal(id), let f = try? await Library.shared.open(id), let b = try? FileBytes(url: f.url) else { return nil }
            let film = await Task.detached { Film.read(b) }.value
            if let film, film.isMatroska {
                guard let p = await Task.detached(operation: { FilmPackager(film, b) }).value else { return nil }
                return await Previews(p).picture(at: min(p.durationMs / 5, 300_000))
            }
            let a = AVURLAsset(url: f.url), long = (try? await a.load(.duration))?.seconds ?? 0
            return await Previews(a).picture(at: Int64(min(long.isFinite ? long / 5 : 0, 300) * 1000))
        }
    }

    func web(_ url: String) async -> UIImage? {
        guard let u = WebInput.httpURL(url) else { return nil }
        return await picture(url) {
            var r = URLRequest(url: u, timeoutInterval: 15); r.cachePolicy = .returnCacheDataElseLoad
            guard let (d, a) = try? await URLSession.shared.data(for: r), (a as? HTTPURLResponse)?.statusCode == 200, d.count < 4 << 20 else { return nil }
            return await UIImage(data: d)?.byPreparingThumbnail(ofSize: CGSize(width: 200, height: 200))
        }
    }
}

/// A picture that comes when it is ready; a quiet pattern stands in for it.
struct Thumb: View {
    enum What: Hashable { case video(String), cover(Song), web(String), none }
    let what: What
    var icon = "videos"
    var fit = false
    @State private var image: UIImage?

    var body: some View {
        Rectangle().fill(Color.zTile)
            .overlay { if image == nil { Icon(icon, 26).foregroundStyle(Color.zInk3.opacity(0.7)) } }
            .overlay { if let image { Image(uiImage: image).resizable().aspectRatio(contentMode: fit ? .fit : .fill).padding(fit ? 10 : 0).transition(.opacity) } }
            .clipped().accessibilityHidden(true)
            .task(id: what) {
                image = switch what { case let .video(id), let .web(id): Thumbs.shared.ready(id); case let .cover(s): Thumbs.shared.ready(s.id); case .none: nil }
                if image != nil { return }
                let i: UIImage? = switch what {
                case let .video(id): await Thumbs.shared.video(id)
                case let .web(u): await Thumbs.shared.web(u)
                case let .cover(s): await Thumbs.shared.picture(s.id) { await Music.shared.cover(s, side: 400) }
                case .none: nil
                }
                if !Task.isCancelled, let i { withAnimation(.easeOut(duration: 0.18)) { image = i } }
            }
    }
}
