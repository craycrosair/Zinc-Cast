import SwiftUI

/// Draws the approved loading animation from its own file: the shapes, strokes, colours and movements that this file uses.
struct Loader: View {
    enum Part { case whole, round }
    /// `whole` plays it once from its start; `round` goes round in its middle.
    var part = Part.round
    var size: CGFloat = 150
    @State private var start = Date()
    @Environment(\.accessibilityReduceMotion) private var still

    var body: some View {
        TimelineView(.animation(paused: still)) { t in
            Canvas(rendersAsynchronously: true) { c, s in
                let f = still ? 48 : t.date.timeIntervalSince(start) * 60
                // 0 to 48 it comes in, 48 to 168 it goes round, to 198 it leaves.
                let at = part == .whole ? min(f, 197.9) : f < 48 ? f : 48 + (f - 48).truncatingRemainder(dividingBy: 120)
                Animation.file?.draw(&c, size: s, frame: at)
            }
        }
        .frame(width: size, height: size).accessibilityElement().accessibilityLabel("Loading")
    }

    // MARK: The file

    @MainActor final class Animation {
        static let file: Animation? = Bundle.main.url(forResource: "zinc-cast-loader", withExtension: "json").flatMap { try? Data(contentsOf: $0) }.flatMap(Animation.init)

        nonisolated fileprivate struct Value: Sendable {
            private let keys: [(t: Double, v: [Double], hold: Bool, from: CGPoint, to: CGPoint)]
            init(_ json: Any?, _ usual: [Double]) {
                let d = json as? [String: Any], k = d?["k"]
                func numbers(_ a: Any?) -> [Double]? { (a as? [NSNumber])?.map(\.doubleValue) ?? (a as? NSNumber).map { [$0.doubleValue] } }
                if let list = k as? [[String: Any]] {
                    func ease(_ a: Any?, _ usual: CGPoint) -> CGPoint {
                        guard let e = a as? [String: Any], let x = numbers(e["x"])?.first, let y = numbers(e["y"])?.first else { return usual }
                        return CGPoint(x: x, y: y)
                    }
                    keys = list.map { ((($0["t"] as? NSNumber)?.doubleValue ?? 0), numbers($0["s"]) ?? usual, ($0["h"] as? NSNumber)?.intValue == 1, ease($0["o"], .zero), ease($0["i"], CGPoint(x: 1, y: 1))) }
                } else { keys = [(0, numbers(k) ?? usual, true, .zero, .zero)] }
            }
            func at(_ f: Double) -> [Double] {
                guard let n = keys.lastIndex(where: { $0.t <= f }) else { return keys[0].v }
                let a = keys[n]
                guard n + 1 < keys.count, !a.hold else { return a.v }
                let b = keys[n + 1], x = Self.curve(a.from, a.to, (f - a.t) / max(0.001, b.t - a.t))
                return zip(a.v, b.v).map { $0 + ($1 - $0) * x }
            }
            private static func curve(_ a: CGPoint, _ b: CGPoint, _ x: Double) -> Double {
                func bezier(_ p: Double, _ q: Double, _ t: Double) -> Double { 3 * (1 - t) * (1 - t) * t * p + 3 * (1 - t) * t * t * q + t * t * t }
                var low = 0.0, high = 1.0
                for _ in 0..<14 { let m = (low + high) / 2; if bezier(a.x, b.x, m) < x { low = m } else { high = m } }
                return bezier(a.y, b.y, (low + high) / 2)
            }
        }

        nonisolated private struct Move: Sendable {
            let p, a, s, r, o: Value
            init(_ d: [String: Any]) {
                p = Value(d["p"], [0, 0]); a = Value(d["a"], [0, 0]); s = Value(d["s"], [100, 100]); r = Value(d["r"], [0]); o = Value(d["o"], [100])
            }
            func matrix(_ f: Double) -> CGAffineTransform {
                let p = p.at(f), a = a.at(f), s = s.at(f)
                return CGAffineTransform(translationX: p[0], y: p[1]).rotated(by: r.at(f)[0] * .pi / 180).scaledBy(x: s[0] / 100, y: s[1] / 100).translatedBy(x: -a[0], y: -a[1])
            }
        }
        nonisolated private struct Paint: Sendable {
            enum Kind { case stroke(Value, Value), linear, radial }
            var kind: Kind, o: Value, stops: [Gradient.Stop] = [], s: Value, e: Value
        }
        nonisolated private struct Group: Sendable { var path: Path, trim: (Value, Value)?, paints: [Paint], move: Move }
        nonisolated private struct Layer: Sendable { var index: Int, parent: Int?, move: Move, groups: [Group] }

        private let layers: [Layer]

        init?(_ data: Data) {
            guard let d = try? JSONSerialization.jsonObject(with: data) as? [String: Any], let list = d["layers"] as? [[String: Any]] else { return nil }
            layers = list.map { l in
                Layer(index: l["ind"] as? Int ?? 0, parent: l["parent"] as? Int, move: Move(l["ks"] as? [String: Any] ?? [:]),
                      groups: (l["shapes"] as? [[String: Any]] ?? []).map(Self.group))
            }
        }

        private static func group(_ g: [String: Any]) -> Group {
            var out = Group(path: Path(), trim: nil, paints: [], move: Move([:]))
            for i in g["it"] as? [[String: Any]] ?? [] {
                switch i["ty"] as? String {
                case "sh": out.path.addPath(path((i["ks"] as? [String: Any])?["k"] as? [String: Any] ?? [:]))
                case "el":
                    let p = Value(i["p"], [0, 0]).at(0), s = Value(i["s"], [0, 0]).at(0)
                    out.path.addEllipse(in: CGRect(x: p[0] - s[0] / 2, y: p[1] - s[1] / 2, width: s[0], height: s[1]))
                case "tm": out.trim = (Value(i["s"], [0]), Value(i["e"], [100]))
                case "st": out.paints.append(Paint(kind: .stroke(Value(i["w"], [1]), Value(i["c"], [1, 1, 1])), o: Value(i["o"], [100]), s: Value(nil, [0, 0]), e: Value(nil, [0, 0])))
                case "gf":
                    let g = i["g"] as? [String: Any], n = g?["p"] as? Int ?? 0, k = Value(g?["k"], []).at(0)
                    guard n > 0, k.count >= n * 4 else { break }
                    let fades = stride(from: n * 4, to: k.count - 1, by: 2).map { (k[$0], k[$0 + 1]) }
                    let stops = (0..<n).map { j -> Gradient.Stop in
                        let at = k[j * 4], fade = fades.min { abs($0.0 - at) < abs($1.0 - at) }?.1 ?? 1
                        return .init(color: Color(.sRGB, red: k[j * 4 + 1], green: k[j * 4 + 2], blue: k[j * 4 + 3], opacity: fade), location: at)
                    }
                    out.paints.append(Paint(kind: i["t"] as? Int == 2 ? .radial : .linear, o: Value(i["o"], [100]), stops: stops, s: Value(i["s"], [0, 0]), e: Value(i["e"], [0, 0])))
                case "tr": out.move = Move(i)
                default: break
                }
            }
            return out
        }

        private static func path(_ k: [String: Any]) -> Path {
            func points(_ n: String) -> [CGPoint] { (k[n] as? [[NSNumber]] ?? []).map { CGPoint(x: $0[0].doubleValue, y: $0[1].doubleValue) } }
            let v = points("v"), i = points("i"), o = points("o")
            var p = Path()
            guard !v.isEmpty, i.count == v.count, o.count == v.count else { return p }
            p.move(to: v[0])
            let closed = (k["c"] as? NSNumber)?.boolValue ?? false
            for n in 1..<(v.count + (closed ? 1 : 0)) {
                let a = n - 1, b = n % v.count
                p.addCurve(to: v[b], control1: CGPoint(x: v[a].x + o[a].x, y: v[a].y + o[a].y), control2: CGPoint(x: v[b].x + i[b].x, y: v[b].y + i[b].y))
            }
            if closed { p.closeSubpath() }
            return p
        }

        nonisolated func draw(_ context: inout GraphicsContext, size: CGSize, frame f: Double) {
            let k = min(size.width, size.height) / 600
            // The first of a file is on top.
            for layer in layers.reversed() where !layer.groups.isEmpty {
                let fade = layer.move.o.at(f)[0] / 100
                if fade <= 0 { continue }
                var m = layer.move.matrix(f), parent = layer.parent
                while let p = parent, let l = layers.first(where: { $0.index == p }) { m = m.concatenating(l.move.matrix(f)); parent = l.parent }
                m = m.concatenating(CGAffineTransform(scaleX: k, y: k))
                for g in layer.groups.reversed() {
                    var path = g.path
                    if let (s, e) = g.trim { path = path.trimmedPath(from: min(s.at(f)[0], e.at(f)[0]) / 100, to: max(s.at(f)[0], e.at(f)[0]) / 100) }
                    if path.isEmpty { continue }
                    var c = context
                    c.concatenate(g.move.matrix(f).concatenating(m))
                    let own = g.move.o.at(f)[0] / 100
                    for p in g.paints.reversed() {
                        c.opacity = fade * own * p.o.at(f)[0] / 100
                        let s = p.s.at(f), e = p.e.at(f), a = CGPoint(x: s[0], y: s[1]), b = CGPoint(x: e[0], y: e[1])
                        switch p.kind {
                        case let .stroke(w, colour):
                            let v = colour.at(f)
                            c.stroke(path, with: .color(Color(.sRGB, red: v[0], green: v[1], blue: v[2])), style: StrokeStyle(lineWidth: w.at(f)[0], lineCap: .round, lineJoin: .round))
                        case .linear: c.fill(path, with: .linearGradient(Gradient(stops: p.stops), startPoint: a, endPoint: b))
                        case .radial: c.fill(path, with: .radialGradient(Gradient(stops: p.stops), center: a, startRadius: 0, endRadius: hypot(b.x - a.x, b.y - a.y)))
                        }
                    }
                }
            }
        }
    }
}
