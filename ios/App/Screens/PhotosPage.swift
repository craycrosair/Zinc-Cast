import PhotosUI
import SwiftUI

struct PhotosPage: View {
    private let album = Album.shared, stage = Stage.shared, casting = Casting.shared
    @State private var picked: [PhotosPickerItem] = []
    @State private var chosen: Set<String> = []
    @State private var selecting = false
    @State private var viewing: Shown?
    @State private var options = false
    struct Shown: Identifiable { var id: String }

    var body: some View {
        ScrollView {
            VStack(alignment: .leading, spacing: 16) {
                HStack {
                    Text(selecting ? "\(chosen.count) selected" : "Photos").font(.zTitle).accessibilityAddTraits(.isHeader)
                    Spacer()
                    if selecting { Button("Done") { selecting = false; chosen = [] }.font(.zButton).foregroundStyle(Color.zHotText).frame(minHeight: 48) } else {
                        PhotosPicker(selection: $picked, maxSelectionCount: 200, matching: .images) { Icon("plus", 24).foregroundStyle(Color.zInk).frame(width: 48, height: 48) }.accessibilityLabel("Add photos")
                        if !album.photos.isEmpty { Button { options = true } label: { Icon("more", 24).foregroundStyle(Color.zInk).frame(width: 44, height: 48) }.accessibilityLabel("Slideshow options") }
                    }
                }
                if let a = album.adding { HStack(spacing: 12) { ProgressView(); Text("Adding \(a.done) of \(a.all)…").foregroundStyle(Color.zInk2) } }
                if album.photos.isEmpty, album.adding == nil {
                    Nothing(icon: "photos", title: "No photos yet", text: "Tap + to choose photos. Zinc Cast sees only the photos you pick.").padding(.top, 50)
                } else {
                    Button { stage.needTV { album.start(tv: true); stage.open(.remote) } } label: { Label { Text("Slideshow on \(casting.tvName ?? "a TV")") } icon: { Icon("tv", 20) } }.buttonStyle(BigButton())
                    if selecting {
                        HStack(spacing: 8) {
                            Button("To start") { album.move(chosen, toStart: true); chosen = [] }.buttonStyle(BigButton(kind: .quiet))
                            Button("To end") { album.move(chosen, toStart: false); chosen = [] }.buttonStyle(BigButton(kind: .quiet))
                            Button("Remove") { album.remove(chosen); chosen = []; selecting = false }.buttonStyle(BigButton(kind: .danger))
                        }
                        .disabled(chosen.isEmpty)
                    }
                    LazyVGrid(columns: [GridItem(.adaptive(minimum: 104), spacing: 4)], spacing: 4) {
                        ForEach(album.photos, id: \.self) { id in
                            Button { Feel.tap(); if selecting { if chosen.remove(id) == nil { chosen.insert(id) } } else { viewing = Shown(id: id) } } label: {
                                PhotoThumb(id: id).aspectRatio(1, contentMode: .fit).clipShape(RoundedRectangle(cornerRadius: 10))
                                    .overlay(alignment: .topTrailing) { if selecting { Icon(chosen.contains(id) ? "check" : "plus", 16).foregroundStyle(.white).frame(width: 26, height: 26).background(chosen.contains(id) ? Color.zButtonTop : .black.opacity(0.45), in: Circle()).padding(6) } }
                            }
                            .buttonStyle(Press()).simultaneousGesture(LongPressGesture().onEnded { _ in Feel.press(); selecting = true; chosen.insert(id) })
                            .accessibilityLabel("Photo \((album.photos.firstIndex(of: id) ?? 0) + 1)")
                        }
                    }
                }
            }
            .padding(.horizontal, 20).padding(.top, 10).padding(.bottom, 130).frame(maxWidth: 1000).frame(maxWidth: .infinity)
        }
        .onChange(of: picked) { _, p in album.add(p); picked = [] }
        .fullScreenCover(item: $viewing) { PhotoViewer(start: $0.id) }
        .sheet(isPresented: $options) { SlideshowOptions { selecting = true } }
    }
}

struct PhotoThumb: View {
    let id: String
    var side = 360
    @State private var image: UIImage?
    var body: some View {
        Color.zTile.overlay { if let image { Image(uiImage: image).resizable().scaledToFill() } }.clipped()
            .task(id: id) { image = await Thumbs.shared.picture("photo\(side)" + id) { await Album.picture(id, side: side) } }
    }
}

private struct SlideshowOptions: View {
    let select: () -> Void
    private let c = Choices.shared
    @State private var clear = false
    @Environment(\.dismiss) private var dismiss
    var body: some View {
        SheetPage(title: "Photos", under: "\(Album.shared.photos.count) photos") {
            Heading(text: "Each photo stays").padding(.horizontal, 14)
            ScrollView(.horizontal, showsIndicators: false) { HStack(spacing: 8) { ForEach([3, 5, 10, 20, 60], id: \.self) { n in Chip(text: n == 60 ? "1 min" : "\(n) s", on: c.photoSeconds == n) { c.photoSeconds = n } } }.padding(.horizontal, 14) }.padding(.bottom, 8)
            Toggle("Mixed order", isOn: Bindable(c).photoShuffle).font(.zRow).padding(.horizontal, 14).frame(minHeight: 52)
            Row(icon: "play", title: "Slideshow on this iPhone") { dismiss(); later { Album.shared.start(tv: false); Stage.shared.tops += 0 } }
            Row(icon: "check", title: "Select photos") { dismiss(); select() }
            Row(icon: "trash", title: "Clear all", detail: "Nothing is deleted from Photos", danger: true) { clear = true }
        }
        .zincSheet().confirmationDialog("Remove all photos from Zinc Cast?", isPresented: $clear, titleVisibility: .visible) { Button("Clear all", role: .destructive) { Album.shared.remove(Set(Album.shared.photos)); dismiss() } }
    }
}

struct PhotoViewer: View {
    @State var start: String
    private let album = Album.shared, casting = Casting.shared
    @State private var bars = true
    @Environment(\.dismiss) private var dismiss
    var body: some View {
        ZStack {
            Color.black.ignoresSafeArea()
            TabView(selection: $start) { ForEach(album.photos, id: \.self) { id in Zoomable(id: id).tag(id).onTapGesture { withAnimation { bars.toggle() } } } }.tabViewStyle(.page(indexDisplayMode: .never)).ignoresSafeArea()
            if bars {
                VStack {
                    HStack { RoundButton(icon: "back", says: "Close", size: 46) { dismiss() }; Spacer(); Text("\((album.photos.firstIndex(of: start) ?? 0) + 1) of \(album.photos.count)").font(.z(15, .semibold)); Spacer(); RoundButton(icon: "trash", says: "Remove from Zinc Cast", size: 46) { let i = album.photos.firstIndex(of: start) ?? 0; let gone = start; if album.photos.count == 1 { dismiss() } else { start = album.photos[i + 1 < album.photos.count ? i + 1 : i - 1] }; album.remove([gone]) } }
                    Spacer()
                    HStack(spacing: 10) {
                        Button { let id = start; if casting.tv == nil { dismiss() }; later { Stage.shared.needTV { Task { await casting.show(photo: id) } } } } label: { Label { Text("This photo on \(casting.tvName ?? "TV")") } icon: { Icon("tv", 20) } }.buttonStyle(BigButton())
                        RoundButton(icon: album.show?.playing == true ? "pause" : "play", says: "Slideshow here", size: 50) { if album.show?.tv == false { album.stop() } else { album.start(at: start, tv: false) } }
                    }
                }
                .padding(18)
            }
        }
        .environment(\.colorScheme, .dark).foregroundStyle(.white).statusBarHidden(!bars)
        .onChange(of: album.show?.photo) { _, id in if album.show?.tv == false, let id { withAnimation(.easeInOut(duration: 0.6)) { start = id } } }
        .onDisappear { if album.show?.tv == false { album.stop() } }
    }
}

private struct Zoomable: View {
    let id: String
    @State private var image: UIImage?
    @State private var zoom: CGFloat = 1
    @State private var kept: CGFloat = 1
    @State private var at = CGSize.zero
    @State private var from = CGSize.zero
    var body: some View {
        ZStack { if let image { Image(uiImage: image).resizable().scaledToFit().scaleEffect(zoom).offset(at) } else { ProgressView() } }
            .frame(maxWidth: .infinity, maxHeight: .infinity).contentShape(Rectangle())
            .gesture(MagnifyGesture().onChanged { zoom = min(6, max(1, kept * $0.magnification)) }.onEnded { _ in kept = zoom; if zoom < 1.05 { reset() } })
            .simultaneousGesture(DragGesture().onChanged { if zoom > 1 { at = CGSize(width: from.width + $0.translation.width, height: from.height + $0.translation.height) } }.onEnded { _ in from = at }, including: zoom > 1 ? .all : .subviews)
            .onTapGesture(count: 2) { withAnimation(.spring) { if zoom > 1 { reset() } else { zoom = 2.5; kept = 2.5 } } }
            .task(id: id) { image = await Album.picture(id, side: 2_400) }.onDisappear { reset() }
    }
    private func reset() { withAnimation(.spring) { zoom = 1; kept = 1; at = .zero; from = .zero } }
}
