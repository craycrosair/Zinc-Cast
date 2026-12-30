import SwiftUI
import ZincCastKit

/// The round remote: eight keys around play and pause. Turning the rings moves through the video.
struct Dial: View {
    struct Key: Equatable {
        var icon: String, label: String?, says: String
        var on = false, danger = false, enabled = true
    }
    var keys: [DialGeometry.Key: Key]
    var progress: Double?
    var playing: Bool, busy: Bool, coreEnabled = true
    let press: (DialGeometry.Key) -> Void
    /// Whether there is anything to move through; then degrees; then whether to take it.
    var turnBegins: () -> Bool = { false }
    var turned: (Double) -> Void = { _ in }
    var turnEnds: (Bool) -> Void = { _ in }

    @State private var held: DialGeometry.Key?
    @State private var lastAngle = 0.0
    @State private var total = 0.0
    @State private var clicks = 0
    @State private var turning = false
    @State private var repeated = false
    @State private var again: Task<Void, Never>?
    @State private var out = false
    @Environment(\.accessibilityReduceMotion) private var still
    @Environment(\.accessibilityReduceTransparency) private var solidSystem
    @Environment(\.solidGlass) private var solidChosen
    private var solid: Bool { solidSystem || solidChosen }

    var body: some View {
        GeometryReader { g in
            let side = min(g.size.width, g.size.height), u = side / 400, c = CGPoint(x: side / 2, y: side / 2)
            ZStack {
                ForEach(DialGeometry.Key.allCases.filter { $0 != .core }, id: \.self) { k in
                    if let key = keys[k] { wedge(k, key, u, c) }
                }
                core(u).position(c)
                if turning {
                    Circle().trim(from: 0, to: 14 / 360).stroke(Color.zHot, style: StrokeStyle(lineWidth: 5, lineCap: .round))
                        .frame(width: 253 * u, height: 253 * u).rotationEffect(.degrees(lastAngle - 7)).position(c)
                }
            }
            .frame(width: side, height: side).contentShape(Circle())
            .gesture(DragGesture(minimumDistance: 0).onChanged { moved($0, c, u) }.onEnded { ended($0, c, u) })
        }
        .aspectRatio(1, contentMode: .fit).frame(maxWidth: 376)
        .onAppear { if still { out = true } else { withAnimation(.spring(duration: 0.45, bounce: 0.3)) { out = true } } }
        .onDisappear { rest(); if turning { turning = false; turnEnds(false) } }
    }

    private func wedge(_ k: DialGeometry.Key, _ key: Key, _ u: CGFloat, _ c: CGPoint) -> some View {
        let shape = Wedge(center: c, r1: k.r1 * u, r2: k.r2 * u, start: k.start + k.gap / 2, sweep: 90 - k.gap, inner: 9 * u, outer: 14 * u)
        let mid = (k.start + 45) * .pi / 180, down = held == k
        return ZStack {
            shape.fill(solid ? Color.zRaised : Color.white.opacity(0.075))
            if key.on { shape.fill(Color.zHot.opacity(0.22)) }
            if down { shape.fill(Color.zHot.opacity(0.32)) }
            shape.stroke(Color.white.opacity(0.15), lineWidth: 0.85)
            shape.edge.stroke(key.on ? AnyShapeStyle(Color.zHot) : AnyShapeStyle(LinearGradient(colors: [.white.opacity(0.55), .white.opacity(0.14)], startPoint: .topLeading, endPoint: .bottomTrailing)), style: StrokeStyle(lineWidth: 1.35, lineCap: .round))
            VStack(spacing: 2) {
                Icon(key.icon, k.isInner ? 26 : 21).scaleEffect(down ? 1.2 : 1)
                if let l = key.label { Text(l).font(.zTiny).lineLimit(1).minimumScaleFactor(0.7).frame(maxWidth: (k.isInner ? 60 : 76) * u) }
            }
            .foregroundStyle(key.danger ? Color.zBad : key.on ? .zHotText : .zInk)
            .position(x: c.x + k.contentRadius * u * cos(mid), y: c.y + k.contentRadius * u * sin(mid))
        }
        .opacity(!key.enabled ? 0.4 : turning ? 0.55 : 1)
        .scaleEffect(out ? 1 : 0.8).opacity(out ? 1 : 0)
        .animation(.easeOut(duration: 0.15), value: down)
        .accessibilityElement(children: .ignore).accessibilityLabel(key.says).accessibilityAddTraits(.isButton)
        .accessibilityAction { if key.enabled { press(k) } }
        .accessibilityIdentifier("dial.\(k)")
    }

    private func core(_ u: CGFloat) -> some View {
        ZStack {
            Circle().stroke(Color.white.opacity(0.14), lineWidth: 3.5).frame(width: 106 * u, height: 106 * u)
            if busy {
                TimelineView(.animation(paused: still)) { t in
                    Circle().trim(from: 0, to: 80 / 360).stroke(Color.zHot, style: StrokeStyle(lineWidth: 3.5, lineCap: .round))
                        .rotationEffect(.degrees(t.date.timeIntervalSinceReferenceDate.truncatingRemainder(dividingBy: 0.9) / 0.9 * 360 - 90))
                }
                .frame(width: 106 * u, height: 106 * u)
            } else if let progress {
                Circle().trim(from: 0, to: min(1, max(0, progress))).stroke(Color.zHot, style: StrokeStyle(lineWidth: 3.5, lineCap: .round)).rotationEffect(.degrees(-90))
                    .frame(width: 106 * u, height: 106 * u)
            }
            Circle().fill(.zButton).overlay { Circle().strokeBorder(LinearGradient(colors: [.white.opacity(0.4), .clear], startPoint: .top, endPoint: .center), lineWidth: 1) }
                .overlay { Icon(playing ? "pause" : "play", 34).foregroundStyle(.white).opacity(busy ? 0.5 : 1) }
                .frame(width: 94 * u, height: 94 * u).scaleEffect(held == .core ? 0.93 : 1).opacity(coreEnabled ? 1 : 0.4)
                .animation(.spring(duration: 0.2), value: held)
        }
        .accessibilityElement(children: .ignore).accessibilityLabel(busy ? "Loading" : playing ? "Pause" : "Play").accessibilityAddTraits(.isButton)
        .accessibilityAction { if coreEnabled { press(.core) } }.accessibilityIdentifier("dial.core")
    }

    // MARK: Touch

    private func works(_ k: DialGeometry.Key) -> Bool { k == .core ? coreEnabled : keys[k]?.enabled == true }

    private func moved(_ v: DragGesture.Value, _ c: CGPoint, _ u: CGFloat) {
        let x = Double(v.location.x - c.x), y = Double(v.location.y - c.y)
        if v.translation == .zero, held == nil, !turning {
            guard let k = DialGeometry.key(x: x / u, y: y / u) else { return }
            lastAngle = DialGeometry.angle(x: x, y: y); total = 0; repeated = false; clicks = 0
            if works(k) { held = k }
            if k.repeats, held != nil {
                again = Task {
                    try? await Task.sleep(for: .milliseconds(380))
                    while !Task.isCancelled { repeated = true; Feel.tap(); press(k); try? await Task.sleep(for: .milliseconds(130)) }
                }
            }
            return
        }
        if held == .core || repeated { return }
        let now = DialGeometry.angle(x: x, y: y), by = DialGeometry.between(lastAngle, now)
        lastAngle = now; total += by
        if !turning, abs(total) > 9, turnBegins() { turning = true; again?.cancel(); held = nil }
        if turning {
            turned(by)
            let at = Int(total / 15)
            if at != clicks { clicks = at; Feel.click() }
        }
    }

    private func ended(_ v: DragGesture.Value, _ c: CGPoint, _ u: CGFloat) {
        let k = held, was = turning, went = repeated
        rest()
        if was { turning = false; turnEnds(true) }
        else if let k, !went, DialGeometry.key(x: Double(v.location.x - c.x) / u, y: Double(v.location.y - c.y) / u) == k { Feel.press(); press(k) }
    }

    private func rest() { again?.cancel(); again = nil; held = nil }
}
