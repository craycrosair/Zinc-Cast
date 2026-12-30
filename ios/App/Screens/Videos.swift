import Photos
import SwiftUI
import UniformTypeIdentifiers
import ZincCastKit

struct VideosPage: View {
    private let library = Library.shared, stage = Stage.shared, choices = Choices.shared, shelf = Shelf.shared, casting = Casting.shared
    @State private var words = ""
    @State private var folder: String?
    @State private var choosing = false

    private var folders: [(id: String, name: String, count: Int)] {
        var names: [String: (String, Int)] = [:], order: [String] = []
        for v in library.videos ?? [] { if names[v.folderID] == nil { order.append(v.folderID) }; names[v.folderID] = (v.folder, (names[v.folderID]?.1 ?? 0) + 1) }
        return order.map { ($0, names[$0]!.0, names[$0]!.1) }
    }

    private func sorted(_ l: [LocalVideo]) -> [LocalVideo] {
        switch choices.videoSort {
        case "NAME": l.sorted { NaturalOrder.less($0.title, $1.title) }
        case "LONGEST": l.sorted { $0.durationMs > $1.durationMs }
        case "LARGEST": l.sorted { $0.sizeBytes > $1.sizeBytes }
        default: l.sorted { $0.modified > $1.modified }
        }
    }

    var body: some View {
        let all = library.videos
        let shown = (all ?? []).filter { (folder == nil || $0.folderID == folder) && (words.isEmpty || $0.title.localizedCaseInsensitiveContains(words)) }
        let ids = Set(shown.map(\.id)), series = words.isEmpty ? library.grouped.series.filter { $0.episodes.contains { ids.contains($0.video.id) } } : []
        let inSeries = Set(series.flatMap { $0.episodes.map(\.video.id) })
        ScrollView {
            VStack(alignment: .leading, spacing: 16) {
                Text("Videos").font(.zTitle).accessibilityAddTraits(.isHeader)
                if all?.isEmpty == false {
                    HStack(spacing: 10) {
                        SearchField(hint: "Search videos", text: $words)
                        Menu {
                            ForEach([("RECENT", "Newest"), ("NAME", "Name"), ("LONGEST", "Longest"), ("LARGEST", "Largest")], id: \.0) { k, n in Button { choices.videoSort = k } label: { if choices.videoSort == k { Label(n, systemImage: "checkmark") } else { Text(n) } } }
                            Divider()
                            Button("Add a folder from Files") { choosing = true }
                        } label: { Icon("sort", 22).foregroundStyle(Color.zInk).frame(width: 52, height: 52).glass(Circle()) }
                        .accessibilityLabel("Sort and folders")
                    }
                    if folders.count > 1 {
                        ScrollView(.horizontal, showsIndicators: false) {
                            HStack(spacing: 8) {
                                Chip(text: "All · \(all!.count)", on: folder == nil) { folder = nil }
                                ForEach(folders, id: \.id) { f in Chip(text: "\(f.name) · \(f.count)", on: folder == f.id) { folder = f.id } }
                            }
                            .padding(.horizontal, 20)
                        }
                        .padding(.horizontal, -20)
                    }
                    ForEach(series) { SeriesRow(series: $0) }
                    if shown.isEmpty { Nothing(icon: "search", title: "No videos match", text: "Try another word or folder.", button: "Clear search") { words = ""; folder = nil } }
                    LazyVGrid(columns: [GridItem(.adaptive(minimum: 158), spacing: 14)], alignment: .leading, spacing: 20) {
                        ForEach(sorted(shown.filter { !inSeries.contains($0.id) })) { VideoCard(video: $0) }
                    }
                }
                state
            }
            .padding(.horizontal, 20).padding(.top, 10).padding(.bottom, 130).frame(maxWidth: 1000).frame(maxWidth: .infinity)
        }
        .scrollDismissesKeyboard(.immediately).refreshable { library.load() }
        .fileImporter(isPresented: $choosing, allowedContentTypes: [.folder]) { r in if case let .success(u) = r { library.add(folder: u) } }
        .onAppear { if library.access == .unknown, library.videos == nil { library.load() } }
    }

    @ViewBuilder private var state: some View {
        if let v = library.videos {
            if library.access == .unknown {
                Nothing(icon: "folder", title: "Show your videos", text: "Zinc Cast lists the videos in Photos so that you can play them. Nothing leaves your iPhone.", button: "Allow access") { library.load(ask: true) }
            } else if v.isEmpty {
                Nothing(icon: "folder", title: library.access == .none ? "Access to Photos is off" : "No videos on this iPhone yet", text: library.access == .none ? "Allow it in Settings, or choose a folder from Files." : "Videos you record or save appear here. Films can also come from a folder in Files.",
                        button: library.access == .none ? "Open Settings" : "Choose a folder") { if library.access == .none { if let u = URL(string: UIApplication.openSettingsURLString) { UIApplication.shared.open(u) } } else { choosing = true } }
            }
            if library.access == .some { Button("Choose more videos in Photos") { if let w = UIApplication.shared.connectedScenes.compactMap({ ($0 as? UIWindowScene)?.keyWindow?.rootViewController }).first { PHPhotoLibrary.shared().presentLimitedLibraryPicker(from: w) } }.font(.z(15, .semibold)).foregroundStyle(Color.zHotText).frame(minHeight: 44) }
            if library.access != .unknown, !v.isEmpty { Button("Add a folder from Files") { choosing = true }.font(.z(15, .semibold)).foregroundStyle(Color.zHotText).frame(minHeight: 44) }
        } else { ProgressView().frame(maxWidth: .infinity, minHeight: 200) }
    }
}

private struct VideoCard: View {
    let video: LocalVideo
    private let casting = Casting.shared, stage = Stage.shared
    var body: some View {
        let m = Shelf.shared.memory[video.id], length = video.durationMs > 0 ? video.durationMs : m?.durationMs ?? 0
        let place = m.flatMap { !$0.finished && ResumePolicy.shouldResume($0.positionMs, $0.durationMs) ? $0 : nil }, onTV = casting.item?.id == video.id
        Button { Feel.tap(); stage.tap(video.playable) } label: {
            VStack(alignment: .leading, spacing: 3) {
                VideoPicture(what: .video(video.id), length: length, part: place.map { Double($0.positionMs) / Double(max(1, $0.durationMs)) }).aspectRatio(16 / 9, contentMode: .fit)
                    .overlay { if onTV { RoundedRectangle(cornerRadius: 16).strokeBorder(Color.zHot, lineWidth: 2) } }
                Text(video.title).font(.z(15, .semibold)).lineLimit(2).multilineTextAlignment(.leading).padding(.top, 5)
                Text(onTV ? "/ On \(casting.tvName ?? "TV")" : place.map { "\(clock($0.durationMs - $0.positionMs)) left" } ?? [video.kind, video.sizeBytes > 0 ? video.sizeBytes.formatted(.byteCount(style: .file)) : nil].compactMap { $0 }.joined(separator: " · "))
                    .font(.zSmall).foregroundStyle(onTV ? Color.zHotText : .zInk2).lineLimit(1)
            }
        }
        .buttonStyle(Press()).simultaneousGesture(LongPressGesture().onEnded { _ in Feel.press(); stage.open(.video(video)) })
        .accessibilityAction(named: "More options") { stage.open(.video(video)) }.accessibilityIdentifier("video.\(video.fileName)")
    }
}

private struct SeriesRow: View {
    let series: Series
    var body: some View {
        let on = series.episodes.first { $0.video.id == Casting.shared.item?.id }, next = series.upNext
        Button { Feel.tap(); Stage.shared.open(.series(series)) } label: {
            HStack(spacing: 14) {
                Thumb(what: .video((next ?? series.episodes[0]).video.id)).frame(width: 108, height: 62).clipShape(RoundedRectangle(cornerRadius: 13))
                VStack(alignment: .leading, spacing: 3) {
                    Text(series.title.isEmpty ? "Series" : series.title).font(.z(17, .semibold)).lineLimit(1)
                    Text("\(series.episodes.count) episodes, " + (on.map { "\($0.label) on \(Casting.shared.tvName ?? "TV")" } ?? "next is \((next ?? series.episodes[0]).label)")).font(.zSmall).foregroundStyle(Color.zInk2).lineLimit(1)
                }
                Spacer(minLength: 0)
                Icon("chevright", 18).foregroundStyle(Color.zInk3)
            }
            .padding(10).background(Color.zCard, in: RoundedRectangle(cornerRadius: 20)).overlay(RoundedRectangle(cornerRadius: 20).strokeBorder(Color.white.opacity(0.08), lineWidth: 0.8))
        }
        .buttonStyle(Press())
    }
}

extension Series {
    /// The one that was begun last, or the one after the last that was seen.
    @MainActor var upNext: Episode? {
        let seen = episodes.compactMap { e in Shelf.shared.memory[e.video.id].map { (e, $0) } }.max { $0.1.updatedAt < $1.1.updatedAt }
        guard let (e, m) = seen else { return episodes.first }
        return m.finished ? next(e) ?? episodes.first : e
    }
}
