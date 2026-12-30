import Foundation

/// The round menu's geometry: two tiers of wedges around the corner button. The numbers are the Android app's.
/// Angles in degrees, clockwise from the right (y grows downwards); radii in points.
public enum MenuGeometry {
    public static let count = 6
    public static let outerRadius = 220.0
    static let tiers: [(count: Int, r1: Double, r2: Double, span: Double)] = [(2, 52, 128, 45), (4, 136, 220, 22.5)]

    public struct Wedge: Equatable, Sendable {
        public var r1: Double, r2: Double, start: Double, sweep: Double
        public var mid: Double { start + sweep / 2 }
        public var contentRadius: Double { r1 + 0.57 * (r2 - r1) }
    }

    /// 0 and 1 are the inner tier (Home, Browser), 2 to 5 the outer one (Videos to Photos).
    public static func wedge(_ k: Int, leftHanded: Bool) -> Wedge {
        let t = tiers[k < 2 ? 0 : 1], i = Double(k < 2 ? k : k - 2)
        return Wedge(r1: t.r1, r2: t.r2, start: leftHanded ? 360 - t.span * (i + 1) : 180 + t.span * i, sweep: t.span)
    }

    public enum Hit: Equatable, Sendable { case place(Int), middle, outside }

    /// For a point relative to the button's middle, at `scale`.
    public static func hit(x: Double, y: Double, scale: Double = 1, leftHanded: Bool) -> Hit {
        let x = leftHanded ? -x : x
        let r = (x * x + y * y).squareRoot() / scale
        guard r.isFinite, r <= outerRadius else { return .outside }
        if r < tiers[0].r1 { return .middle }
        let t = tiers[r <= 132 ? 0 : 1]
        var a = atan2(y, x) * 180 / .pi
        if a < 0 { a += 360 }
        let f = (a - 180) / t.span
        guard f >= 0, f <= Double(t.count) else { return .outside }
        return .place((r <= 132 ? 0 : 2) + min(t.count - 1, Int(f)))
    }
}

/// Where the keys of the round remote are, in units of 1/400 of its size, from its middle.
public enum DialGeometry {
    public static let size = 400.0, coreRadius = 47.0, progressRadius = 53.0, beadRadius = 126.5

    public enum Key: Int, CaseIterable, Sendable {
        case core, up, right, down, left, topLeft, topRight, bottomRight, bottomLeft

        public var isInner: Bool { (1...4).contains(rawValue) }
        public var r1: Double { isInner ? 58 : 129 }
        public var r2: Double { isInner ? 124 : 199 }
        public var start: Double { [0, -135, -45, 45, 135, 180, 270, 0, 90][rawValue] }
        public var gap: Double { isInner ? 3.4 : 2 }
        public var contentRadius: Double { isInner ? 92 : 164 }
        /// Held down, it goes on.
        public var repeats: Bool { self == .up || self == .down }
    }

    /// The gaps belong to the nearest key; nil outside the circle.
    public static func key(x: Double, y: Double) -> Key? {
        let r = (x * x + y * y).squareRoot()
        guard r.isFinite, r <= 204 else { return nil }
        if r <= 55.5 { return .core }
        let a = angle(x: x, y: y)
        if r <= 126.5 { return a > -135 && a <= -45 ? .up : a > -45 && a <= 45 ? .right : a > 45 && a <= 135 ? .down : .left }
        return a <= -90 ? .topLeft : a <= 0 ? .topRight : a <= 90 ? .bottomRight : .bottomLeft
    }

    public static func angle(x: Double, y: Double) -> Double { atan2(y, x) * 180 / .pi }

    /// The short way from one angle to another.
    public static func between(_ from: Double, _ to: Double) -> Double {
        var d = (to - from).truncatingRemainder(dividingBy: 360)
        if d > 180 { d -= 360 }
        if d < -180 { d += 360 }
        return d
    }

    /// How far a turn moves: a full turn is a twelfth of the video, and at least a minute.
    public static func moved(degrees: Double, durationMs: Int64) -> Int64 {
        Int64(degrees / 360 * Double(max(60_000, durationMs / 12)))
    }
}
