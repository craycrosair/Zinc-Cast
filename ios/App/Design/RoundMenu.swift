import SwiftUI
import ZincCastKit

enum Place: Int, CaseIterable, Identifiable {
    case home, browser, videos, live, music, photos
    var id: Int { rawValue }
    var title: String { ["Home", "Browser", "Videos", "Live TV", "Music", "Photos"][rawValue] }
    var icon: String { ["home", "browser", "videos", "live", "music", "photos"][rawValue] }
}

/// The round menu in the corner: a tap opens it, or a finger goes straight from the button to a place and lets go.
struct RoundMenu: View {
    @Binding var place: Place
    @Binding var open: Bool
    var leftHanded = false
    var onAgain: (Place) -> Void = { _ in }
    @State private var over: Int?
    @State private var dragged = false
    @Environment(\.accessibilityReduceMotion) private var still
    private let button: CGFloat = 58

    var body: some View {
        GeometryReader { g in
            let c = CGPoint(x: leftHanded ? 20 + button / 2 : g.size.width - 20 - button / 2, y: g.size.height - 12 - button / 2)
            // Small phones, and phones on their side: the whole fan fits.
            let scale = min(1, (g.size.width - 24) / 240, (g.size.height - 24) / 240)
            ZStack {
                if open {
                    Color.black.opacity(0.42).ignoresSafeArea().contentShape(Rectangle()).onTapGesture { set(false) }
                        .transition(.opacity).accessibilityLabel("Close menu").accessibilityAddTraits(.isButton)
                    ForEach(Place.allCases) { p in wedge(p, c, scale) }
                }
                Button {} label: {
                    Icon(open ? "x" : place.icon, 24).foregroundStyle(open ? Color.zInk : .zHot).frame(width: button, height: button).contentShape(Circle())
                        .contentTransition(.opacity)
                }
                .buttonStyle(.plain).glass(Circle()).position(c)
                .overlay { edge(c) }
                .highPriorityGesture(DragGesture(minimumDistance: 0, coordinateSpace: .named("menu")).onChanged { track($0, c, scale) }.onEnded { end($0, c, scale) })
                .accessibilityLabel(open ? "Close menu" : "Menu, \(place.title)").accessibilityIdentifier("menu").accessibilityAction { set(!open) }
            }
            .coordinateSpace(.named("menu"))
        }
    }

    /// The bit of ring by the button that says the menu is round.
    private func edge(_ c: CGPoint) -> some View {
        Path { $0.addArc(center: c, radius: button / 2 + 5, startAngle: .degrees(leftHanded ? 290 : 190), endAngle: .degrees(leftHanded ? 350 : 250), clockwise: false) }
            .stroke(LinearGradient(colors: [.zHot, .white.opacity(0.25)], startPoint: .bottomLeading, endPoint: .topTrailing), style: StrokeStyle(lineWidth: 2, lineCap: .round))
            .opacity(open ? 0 : 0.9).allowsHitTesting(false)
    }

    private func wedge(_ p: Place, _ c: CGPoint, _ scale: CGFloat) -> some View {
        let w = MenuGeometry.wedge(p.rawValue, leftHanded: leftHanded), on = over == p.rawValue || (over == nil && p == place)
        let gap = p.rawValue < 2 ? 3.6 : 2.2, mid = w.mid * .pi / 180
        let shape = Wedge(center: c, r1: w.r1 * scale, r2: w.r2 * scale, start: w.start + gap / 2, sweep: w.sweep - gap, inner: 8, outer: 14)
        return ZStack {
            shape.fill(.clear).glass(shape, interactive: false, tint: on ? .zHot.opacity(0.28) : nil)
            if on { shape.fill(Color.zHot.opacity(0.18)); shape.edge.stroke(Color.zHot, style: StrokeStyle(lineWidth: 1.6, lineCap: .round)) }
            VStack(spacing: 4) {
                Icon(p.icon, 20).frame(width: 34, height: 34).background(Color.white.opacity(0.09), in: Circle())
                Text(p.title).font(.z(13, .semibold, relativeTo: .caption)).lineLimit(1).minimumScaleFactor(0.7).fixedSize()
            }
            .foregroundStyle(on ? Color.zHotText : .zInk).dynamicTypeSize(...DynamicTypeSize.xLarge)
            .position(x: c.x + w.contentRadius * scale * cos(mid), y: c.y + w.contentRadius * scale * sin(mid))
        }
        .contentShape(shape).onTapGesture { go(p) }
        .transition(.scale(scale: 0.75, anchor: leftHanded ? .bottomLeading : .bottomTrailing).combined(with: .opacity))
        .animation(still ? nil : .spring(duration: 0.34, bounce: 0.22).delay(Double(p.rawValue) * 0.018), value: open)
        .accessibilityElement(children: .ignore).accessibilityLabel(p.title).accessibilityAddTraits(p == place ? [.isButton, .isSelected] : .isButton)
        .accessibilityIdentifier("menu.\(p.title)").accessibilityAction { go(p) }
    }

    private func track(_ v: DragGesture.Value, _ c: CGPoint, _ scale: CGFloat) {
        guard hypot(v.translation.width, v.translation.height) > 14 else { return }
        dragged = true
        if !open { Feel.press(); set(true) }
        let hit = MenuGeometry.hit(x: Double(v.location.x - c.x), y: Double(v.location.y - c.y), scale: scale, leftHanded: leftHanded)
        let now: Int? = if case let .place(k) = hit { k } else { nil }
        if now != over { over = now; if now != nil { Feel.click() } }
    }

    private func end(_ v: DragGesture.Value, _ c: CGPoint, _ scale: CGFloat) {
        defer { over = nil; dragged = false }
        guard dragged else { Feel.press(); return set(!open) }
        if let k = over, let p = Place(rawValue: k) { go(p) } else { set(false) }
    }

    private func go(_ p: Place) {
        Feel.press()
        set(false)
        if p == place { onAgain(p) } else { withAnimation(still ? nil : .easeOut(duration: 0.2)) { place = p } }
    }

    private func set(_ on: Bool) { withAnimation(still ? nil : .spring(duration: 0.34, bounce: 0.2)) { open = on } }
}
