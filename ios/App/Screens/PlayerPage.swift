import AVKit
import MediaPlayer
import SwiftUI
import ZincCastKit

/// The picture. The layer also carries picture in picture.
private struct Picture: UIViewRepresentable {
    let gravity: AVLayerVideoGravity
    let pip: PiP
    final class V: UIView { override class var layerClass: AnyClass { AVPlayerLayer.self }; var player: AVPlayerLayer { layer as! AVPlayerLayer } }
    func makeUIView(context: Context) -> V { let v = V(); v.backgroundColor = .black; v.player.player = Player.shared.av; pip.take(v.player); return v }
    func updateUIView(_ v: V, context: Context) { v.player.videoGravity = gravity }
}

@MainActor @Observable final class PiP: NSObject, AVPictureInPictureControllerDelegate {
    private(set) var on = false
    @ObservationIgnored private var c: AVPictureInPictureController?
    static let possible = AVPictureInPictureController.isPictureInPictureSupported()
    func take(_ l: AVPlayerLayer) {
        guard Self.possible else { return }
        c = AVPictureInPictureController(playerLayer: l)
        c?.canStartPictureInPictureAutomaticallyFromInline = true
        c?.delegate = self
    }
    func start() { c?.startPictureInPicture() }
    nonisolated func pictureInPictureControllerDidStartPictureInPicture(_: AVPictureInPictureController) { Task { @MainActor in self.on = true } }
    nonisolated func pictureInPictureControllerDidStopPictureInPicture(_: AVPictureInPictureController) { Task { @MainActor in self.on = false } }
}

private struct AirPlay: UIViewRepresentable {
    func makeUIView(context: Context) -> AVRoutePickerView { let v = AVRoutePickerView(); v.tintColor = .white; v.activeTintColor = UIColor(Color.zHot); v.prioritizesVideoDevices = true; return v }
    func updateUIView(_ v: AVRoutePickerView, context: Context) {}
}

/// The phone's own volume: iOS lets an app change it only through this slider.
@MainActor private enum PhoneVolume {
    static let view = MPVolumeView(frame: CGRect(x: -1000, y: -1000, width: 100, height: 40))
    static var slider: UISlider? { view.subviews.compactMap { $0 as? UISlider }.first }
    static var value: Float { get { AVAudioSession.sharedInstance().outputVolume } set { slider?.value = newValue; slider?.sendActions(for: .valueChanged) } }
}
private struct HiddenVolume: UIViewRepresentable { func makeUIView(context: Context) -> MPVolumeView { PhoneVolume.view }; func updateUIView(_ v: MPVolumeView, context: Context) {} }

struct PlayerPage: View {
    private let p = Player.shared, choices = Choices.shared
    @State private var pip = PiP()
    @State private var controls = true
    @State private var locked = false
    @State private var scrub: Int64?
    @State private var preview: UIImage?
    @State private var bubble: (icon: String, text: String, part: Double?)?
    @State private var drag: Drag?
    @State private var fast = false
    @State private var zoom: CGFloat = 1
    @State private var zoomed: CGFloat = 1
    @State private var fill = false
    @State private var pick: Pick?
    @State private var a: Int64?
    @State private var b: Int64?
    @State private var hide: Task<Void, Never>?
    @State private var skips = (n: 0, right: true, at: Date.distantPast)
    private enum Drag { case seek(Int64), light(CGFloat), sound(Float) }
    enum Pick: String, Identifiable { case subtitles, sound, more; var id: String { rawValue } }

    var body: some View {
        GeometryReader { g in
            ZStack {
                Color.black
                Picture(gravity: fill ? .resizeAspectFill : .resizeAspect, pip: pip).scaleEffect(zoom)
                words(g.size)
                HiddenVolume().frame(width: 1, height: 1).opacity(0.01)
                Color.clear.contentShape(Rectangle()).gesture(taps(g.size)).simultaneousGesture(drags(g.size)).simultaneousGesture(pinch).simultaneousGesture(hold)
                if let t = p.trouble { failed(t) } else {
                    if p.loading { Loader(size: 110).allowsHitTesting(false) }
                    if controls, !locked { panel(g).transition(.opacity) }
                    if locked, controls { VStack { Spacer(); Button { locked = false; wake() } label: { Label { Text("Unlock") } icon: { Icon("lock", 18) }.font(.zButton).foregroundStyle(.white).padding(.horizontal, 22).frame(height: 50) }.glass(Capsule()).padding(.bottom, 40) } }
                }
                if let bubble { Bubble(icon: bubble.icon, text: bubble.text, part: bubble.part).allowsHitTesting(false).transition(.opacity) }
                if let r = p.resumed { VStack { Spacer(); HStack(spacing: 14) { Text("Resumed at \(clock(r))"); Button("Start over") { p.seek(0) }.foregroundStyle(Color.zHotText).fontWeight(.bold) }.font(.z(15, .medium)).foregroundStyle(.white).padding(.horizontal, 20).frame(height: 48).glass(Capsule()).padding(.bottom, controls ? 150 : 50) } }
                if let s = Casting.shared.said { VStack { Text(s.text).font(.z(15, .medium)).foregroundStyle(.white).padding(.horizontal, 20).padding(.vertical, 12).glass(Capsule()).padding(.top, 70); Spacer() }.task(id: s.id) { try? await Task.sleep(for: .seconds(4)); Casting.shared.said = nil } }
            }
        }
        .ignoresSafeArea().background(.black).persistentSystemOverlays(controls ? .automatic : .hidden).statusBarHidden(!controls)
        .environment(\.colorScheme, .dark).foregroundStyle(.white)
        .sheet(item: $pick) { k in switch k { case .subtitles: PlayerSubtitles(); case .sound: PlayerSound(); case .more: PlayerMore(a: $a, b: $b, locked: $locked, fill: $fill, pip: pip) } }
        .onAppear { wake(); UIApplication.shared.isIdleTimerDisabled = true; Orientation.free(true) }
        .onDisappear { UIApplication.shared.isIdleTimerDisabled = false; Orientation.free(false) }
        .onChange(of: p.position) { _, at in if let b, let a, at >= b { p.seek(a) } }
        .onChange(of: p.playing) { _, on in if on { wake() } else { hide?.cancel(); withAnimation { controls = true } } }
        .onChange(of: p.item?.id) { a = nil; b = nil; zoom = 1; zoomed = 1 }
    }

    // MARK: What is shown

    private func wake() {
        withAnimation(.easeOut(duration: 0.18)) { controls = true }
        hide?.cancel()
        hide = Task { try? await Task.sleep(for: .seconds(3.5)); if !Task.isCancelled, p.playing, scrub == nil, pick == nil, !UIAccessibility.isVoiceOverRunning { withAnimation(.easeIn(duration: 0.25)) { controls = false } } }
    }

    private func panel(_ g: GeometryProxy) -> some View {
        let wide = g.size.width > g.size.height, side = max(18, g.safeAreaInsets.leading, g.safeAreaInsets.trailing)
        return VStack(spacing: 0) {
            HStack(spacing: 10) {
                RoundButton(icon: "back", says: "Close the player", size: 46) { p.close() }.accessibilityIdentifier("player.close")
                VStack(alignment: .leading, spacing: 1) {
                    Text(p.item?.title ?? "").font(.z(17, .semibold)).lineLimit(1)
                    if p.live, let c = p.item, let n = Live.shared.programmes[c.id]?.first(where: { $0.startMs <= nowMs() && nowMs() < $0.endMs }) { Text(n.title).font(.zSmall).opacity(0.75).lineLimit(1) }
                }
                .shadow(color: .black.opacity(0.6), radius: 4)
                Spacer(minLength: 4)
                AirPlay().frame(width: 40, height: 46).accessibilityLabel("AirPlay")
                RoundButton(icon: "cast", says: "Play on TV", size: 46) { toTV() }.accessibilityIdentifier("player.cast")
            }
            .padding(.top, max(12, g.safeAreaInsets.top + 4))
            Spacer()
            HStack(spacing: wide ? 70 : 38) {
                if !p.live { RoundButton(icon: "back10", says: "Back \(choices.skipSeconds) seconds", size: 58) { p.skip(Int64(-choices.skipSeconds) * 1000); wake() } }
                Button { Feel.press(); p.set(playing: !p.playing); wake() } label: { Icon(p.playing ? "pause" : "play", 34).foregroundStyle(.white).frame(width: 78, height: 78).background(.zButton, in: Circle()).overlay(Circle().strokeBorder(LinearGradient(colors: [.white.opacity(0.45), .clear], startPoint: .top, endPoint: .center), lineWidth: 1)) }
                    .buttonStyle(Press()).accessibilityLabel(p.playing ? "Pause" : "Play").accessibilityIdentifier("player.play")
                if !p.live { RoundButton(icon: "fwd10", says: "Forward \(choices.skipSeconds) seconds", size: 58) { p.skip(Int64(choices.skipSeconds) * 1000); wake() } }
            }
            Spacer()
            VStack(spacing: 6) {
                if scrub != nil, let i = preview { Image(uiImage: i).resizable().scaledToFit().frame(maxWidth: 200, maxHeight: 130).clipShape(RoundedRectangle(cornerRadius: 12)).overlay(RoundedRectangle(cornerRadius: 12).strokeBorder(.white.opacity(0.3))).frame(maxWidth: .infinity, alignment: .init(horizontal: .center, vertical: .center)) }
                if !p.live {
                    let at = scrub ?? p.position
                    Bar(part: p.length > 0 ? Double(at) / Double(p.length) : 0) { move(Int64($0 * Double(p.length))) } done: { take() }
                    HStack { Text(clock(at)); Spacer(); Text("−" + clock(max(0, p.length - at))) }.font(.z(13, .medium, relativeTo: .footnote)).monospacedDigit().opacity(0.85)
                }
                HStack(spacing: 8) {
                    key("subtitles", "Subtitles", p.subtitles.contains { $0.on && $0.source != .off }) { pick = .subtitles }
                    if p.sounds.count > 1 { key("music", "Audio") { pick = .sound } }
                    Spacer()
                    if p.next != nil { key("next", "Next") { if let n = p.next { p.open(n) } } }
                    key("rotate", "Turn", label: false) { Orientation.turn(wide: !wide) }
                    key("more", "More", label: false) { pick = .more }
                }
            }
            .padding(.bottom, max(14, g.safeAreaInsets.bottom + 4))
        }
        .padding(.horizontal, side)
        .background { VStack { LinearGradient(colors: [.black.opacity(0.6), .clear], startPoint: .top, endPoint: .bottom).frame(height: 150); Spacer(); LinearGradient(colors: [.clear, .black.opacity(0.7)], startPoint: .top, endPoint: .bottom).frame(height: 220) }.allowsHitTesting(false) }
    }
    private func key(_ icon: String, _ text: String, _ on: Bool = false, label: Bool = true, _ run: @escaping () -> Void) -> some View {
        Button { Feel.tap(); wake(); run() } label: { HStack(spacing: 8) { Icon(icon, 20); if label { Text(text).font(.z(14, .semibold)) } }.foregroundStyle(on ? Color.zHotText : .white).padding(.horizontal, 14).frame(height: 44) }.buttonStyle(Press()).glass(Capsule()).accessibilityLabel(text)
    }

    @ViewBuilder private func words(_ s: CGSize) -> some View {
        if !p.words.isEmpty {
            // On the picture itself, not in the black under it.
            let h = min(s.height, s.width * p.size.height / max(1, p.size.width)), below = (s.height - h) / 2
            VStack {
                Spacer()
                Text(p.words).font(.z(min(30, max(15, min(s.width, s.height) * 0.05)) * choices.subtitleSize, .semibold)).multilineTextAlignment(.center).foregroundStyle(.white)
                    .shadow(color: .black, radius: 1).shadow(color: .black.opacity(0.9), radius: 3)
                    .padding(.horizontal, 10).padding(.vertical, 4).background { if choices.subtitleBox { RoundedRectangle(cornerRadius: 8).fill(.black.opacity(0.65)) } }
                    .padding(.horizontal, 24).padding(.bottom, max(24, below + h * (0.05 + choices.subtitleHeight)))
            }
            .allowsHitTesting(false).accessibilityHidden(true)
        }
    }

    private func failed(_ t: String) -> some View {
        VStack(spacing: 16) {
            Nothing(icon: "alert", title: "This can't be played here", text: t)
            HStack(spacing: 10) {
                Button("Play on TV") { toTV() }.buttonStyle(BigButton())
                Button("Try again") { if let i = p.item { p.open(i, at: p.position > 0 ? p.position : nil) } }.buttonStyle(BigButton(kind: .quiet))
            }
            .frame(maxWidth: 380)
            Button("Close") { p.close() }.font(.zButton).frame(minHeight: 48)
        }
        .padding(24)
    }

    private func toTV() {
        guard let i = p.item else { return }
        let at = p.live ? 0 : p.position
        p.close()
        later { Stage.shared.needTV { if i.kind == .channel, let c = Live.shared.lists.lazy.compactMap({ Live.shared.channels[$0.id]?.first { $0.streamURL == i.id } }).first { Casting.shared.play(c, from: [c], favourites: Live.shared.favourites) } else { Casting.shared.send(i, at: at) } } }
    }

    // MARK: Gestures

    private func move(_ to: Int64) {
        scrub = min(max(0, to), p.length)
        hide?.cancel()
        let at = scrub!
        Task { if let i = await p.previews?.picture(at: at), scrub != nil { preview = i } }
    }
    private func take() { if let s = scrub { p.seek(s) }; scrub = nil; preview = nil; wake() }

    private func taps(_ s: CGSize) -> some Gesture {
        SpatialTapGesture(count: 2).onEnded { v in
            guard !locked, !p.live, p.trouble == nil else { return }
            if abs(v.location.x - s.width / 2) < s.width * 0.14 { Feel.press(); p.set(playing: !p.playing); return }
            let right = v.location.x > s.width / 2
            skips = right == skips.right && Date().timeIntervalSince(skips.at) < 1 ? (skips.n + 1, right, Date()) : (1, right, Date())
            Feel.tap()
            p.skip(Int64(right ? choices.skipSeconds : -choices.skipSeconds) * 1000)
            say(right ? "fwd10" : "back10", "\(right ? "+" : "−")\(skips.n * choices.skipSeconds) s")
        }
        .exclusively(before: SpatialTapGesture().onEnded { _ in if controls { hide?.cancel(); withAnimation(.easeIn(duration: 0.15)) { controls = false } } else { wake() } })
    }

    private func drags(_ s: CGSize) -> some Gesture {
        DragGesture(minimumDistance: 14).onChanged { v in
            guard !locked, zoom == 1, p.trouble == nil else { return }
            let x = v.translation.width, y = v.translation.height
            if drag == nil {
                guard v.startLocation.y > 50, v.startLocation.y < s.height - 60 else { return } // the system's own edges
                if abs(x) > abs(y) { if !p.live, p.length > 0 { drag = .seek(p.position) } }
                else { drag = v.startLocation.x < s.width / 2 ? .light(UIScreen.main.brightness) : .sound(PhoneVolume.value) }
            }
            switch drag {
            case let .seek(from):
                // The width of the picture is two minutes, or the whole of a short film.
                move(from + Int64(Double(x / s.width) * Double(min(120_000, max(30_000, p.length)))))
                withAnimation(.easeOut(duration: 0.1)) { controls = true }
            case let .light(from): let n = min(1, max(0, from - y / (s.height * 0.7))); UIScreen.main.brightness = n; bubble = ("brightness", "\(Int(n * 100)) %", Double(n))
            case let .sound(from): let n = min(1, max(0, from - Float(y / (s.height * 0.7)))); PhoneVolume.value = n; bubble = (n == 0 ? "mute" : "volume", "\(Int(n * 100)) %", Double(n))
            case nil: break
            }
        }
        .onEnded { _ in if case .seek? = drag { take() }; drag = nil; withAnimation(.easeOut(duration: 0.3)) { bubble = nil } }
    }
    private var pinch: some Gesture {
        MagnifyGesture().onChanged { v in if !locked { zoom = min(4, max(1, zoomed * v.magnification)) } }.onEnded { _ in withAnimation(.spring) { if zoom < 1.08 { zoom = 1 } }; zoomed = zoom }
    }
    private var hold: some Gesture {
        LongPressGesture(minimumDuration: 0.4, maximumDistance: 12).sequenced(before: DragGesture(minimumDistance: 0)).onChanged { v in
            if case .second(true, _) = v, !fast, !locked, p.playing, !p.live, drag == nil { fast = true; Feel.press(); p.hurry(true); bubble = ("fwd10", "2×", nil) }
        }
        .onEnded { _ in if fast { fast = false; p.hurry(false); bubble = nil } }
    }
    private func say(_ icon: String, _ text: String) { bubble = (icon, text, nil); Task { try? await Task.sleep(for: .milliseconds(650)); if bubble?.text == text { withAnimation { bubble = nil } } } }
}

private struct Bubble: View {
    let icon: String, text: String, part: Double?
    var body: some View {
        VStack(spacing: 10) { HStack(spacing: 10) { Icon(icon, 24); Text(text).font(.z(20, .bold)).monospacedDigit() }; if let part { HowFar(part: part, height: 5).frame(width: 130) } }
            .foregroundStyle(.white).padding(.horizontal, 22).padding(.vertical, 14).background(.black.opacity(0.55), in: RoundedRectangle(cornerRadius: 20))
    }
}

@MainActor enum Orientation {
    static func turn(wide: Bool) {
        guard let s = UIApplication.shared.connectedScenes.compactMap({ $0 as? UIWindowScene }).first else { return }
        s.requestGeometryUpdate(.iOS(interfaceOrientations: wide ? .landscapeRight : .portrait)) { _ in }
    }
    static func free(_ on: Bool) { if !on { turn(wide: false) } }
}

private struct PlayerSubtitles: View {
    private let p = Player.shared, choices = Choices.shared
    @State private var missing = false
    var body: some View {
        SheetPage(title: "Subtitles") {
            ForEach(p.subtitles) { o in Row(title: o.title, detail: o.detail, on: o.on) { p.choose(subtitle: o.source) } }
            Row(icon: "info", title: "Missing, or not in time?", detail: "Add a file, search online, move the timing", end: "chevright") { missing = true }.padding(.top, 8)
            Heading(text: "Look").padding(.horizontal, 14).padding(.top, 10)
            HStack { Text("Size"); Slider(value: Bindable(choices).subtitleSize, in: 0.7...1.8).accessibilityLabel("Subtitle size") }.padding(.horizontal, 14)
            HStack { Text("Height"); Slider(value: Bindable(choices).subtitleHeight, in: 0...0.35).accessibilityLabel("Subtitle height") }.padding(.horizontal, 14)
            Toggle("Dark box behind", isOn: Bindable(choices).subtitleBox).padding(.horizontal, 14).frame(minHeight: 48)
        }
        .zincSheet().sheet(isPresented: $missing) { if let i = p.item { MissingSubtitles(item: i) } }
    }
}

private struct PlayerSound: View {
    private let p = Player.shared
    var body: some View {
        SheetPage(title: "Audio") { ForEach(p.sounds) { o in Row(title: o.title, detail: o.detail, on: o.on) { p.choose(sound: o) } } }.zincSheet()
    }
}

private struct PlayerMore: View {
    @Binding var a: Int64?
    @Binding var b: Int64?
    @Binding var locked: Bool
    @Binding var fill: Bool
    let pip: PiP
    private let p = Player.shared
    @State private var sleep = false
    @Environment(\.dismiss) private var dismiss
    var body: some View {
        SheetPage(title: "More") {
            if !p.live {
                Heading(text: "Speed").padding(.horizontal, 14)
                ScrollView(.horizontal, showsIndicators: false) { HStack(spacing: 8) { ForEach([0.5, 0.75, 1, 1.25, 1.5, 1.75, 2], id: \.self) { s in Chip(text: s == 1 ? "Normal" : "\(s.formatted())×", on: p.speed == s) { p.speed = s } } }.padding(.horizontal, 14) }.padding(.bottom, 8)
            }
            Row(icon: "videos", title: "Fill the screen", detail: "Cuts the edges off", on: fill) { fill.toggle() }
            Row(icon: "lock", title: "Lock the screen", detail: "Touches do nothing until you unlock") { locked = true; dismiss() }
            if PiP.possible { Row(icon: "phone", title: "Small window over other apps") { dismiss(); pip.start() } }
            Row(icon: "clock", title: "Sleep timer", detail: p.sleepAt.map { "\(max(1, Int($0.timeIntervalSinceNow / 60))) min left" } ?? (p.sleepAtEnd ? "At the end of this video" : "Off"), end: "chevright") { sleep = true }
            if !p.live {
                Row(icon: "refresh", title: a == nil ? "Repeat a part: start here" : b == nil ? "Repeat a part: end here" : "Stop repeating", detail: a.map { "From \(clock($0))" + (b.map { " to \(clock($0))" } ?? "") }, on: b != nil) {
                    if a == nil { a = p.position } else if b == nil, p.position > a! + 500 { b = p.position; p.seek(a!) } else { a = nil; b = nil }
                    dismiss()
                }
            }
        }
        .zincSheet().sheet(isPresented: $sleep) { SleepSheet(now: p.sleepAt, atEnd: p.sleepAtEnd, end: p.live ? nil : { p.sleep(minutes: nil); p.sleepAtEnd = true }) { p.sleepAtEnd = false; p.sleep(minutes: $0) } }
    }
}
