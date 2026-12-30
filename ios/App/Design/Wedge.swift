import SwiftUI
import ZincCastKit

/// A piece of a ring with round corners. Angles in degrees, clockwise from the right.
struct Wedge: Shape {
    var center: CGPoint, r1: CGFloat, r2: CGFloat, start: Double, sweep: Double, inner: CGFloat, outer: CGFloat

    func path(in _: CGRect) -> Path {
        func at(_ r: CGFloat, _ a: Double) -> CGPoint { CGPoint(x: center.x + r * cos(a * .pi / 180), y: center.y + r * sin(a * .pi / 180)) }
        let end = start + sweep, a1 = Double(inner / r1) * 180 / .pi, a2 = Double(outer / r2) * 180 / .pi
        var p = Path()
        p.move(to: at(r2, start + a2))
        p.addArc(center: center, radius: r2, startAngle: .degrees(start + a2), endAngle: .degrees(end - a2), clockwise: false)
        p.addQuadCurve(to: at(r2 - outer, end), control: at(r2, end))
        p.addLine(to: at(r1 + inner, end))
        p.addQuadCurve(to: at(r1, end - a1), control: at(r1, end))
        p.addArc(center: center, radius: r1, startAngle: .degrees(end - a1), endAngle: .degrees(start + a1), clockwise: true)
        p.addQuadCurve(to: at(r1 + inner, start), control: at(r1, start))
        p.addLine(to: at(r2 - outer, start))
        p.addQuadCurve(to: at(r2, start + a2), control: at(r2, start))
        p.closeSubpath()
        return p
    }

    /// Its outer edge, which the light falls on.
    var edge: Path {
        let a2 = Double(outer / r2) * 180 / .pi
        return Path { $0.addArc(center: center, radius: r2, startAngle: .degrees(start + a2), endAngle: .degrees(start + sweep - a2), clockwise: false) }
    }
}

extension Wedge: InsettableShape {
    func inset(by d: CGFloat) -> Wedge { var w = self; w.r1 += d; w.r2 -= d; let a = Double(d / r2) * 180 / .pi; w.start += a; w.sweep -= 2 * a; return w }
}
