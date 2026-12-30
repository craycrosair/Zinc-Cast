import SwiftUI
import UIKit

/// The approved look: the same colours, sizes and typeface as the Android app.
extension Color {
    private static func pair(_ dark: UInt32, _ light: UInt32) -> Color {
        func ui(_ v: UInt32) -> UIColor {
            UIColor(red: CGFloat(v >> 16 & 255) / 255, green: CGFloat(v >> 8 & 255) / 255, blue: CGFloat(v & 255) / 255, alpha: 1)
        }
        return Color(UIColor { $0.userInterfaceStyle == .light ? ui(light) : ui(dark) })
    }

    static let zBack = pair(0x08080C, 0xF6F4F7), zCard = pair(0x111218, 0xFFFFFF), zTile = pair(0x15161C, 0xEEEBF0), zRaised = pair(0x1A1B22, 0xFFFFFF)
    static let zOver = pair(0x1C1D25, 0xFBFAFC), zControl = pair(0x1F2028, 0xECE9EF), zSelected = pair(0x2E2F38, 0xDCD7E1)
    static let zInk = pair(0xF5F1F3, 0x18171D), zInk2 = pair(0xABA5B3, 0x55505D), zInk3 = pair(0x8C8695, 0x6B6673), zIcon = pair(0xCFC9D6, 0x3E3A45)
    static let zHot = pair(0xF18250, 0xC8481C), zHotText = pair(0xF18250, 0xA83B14)
    static let zBad = pair(0xFF8A80, 0xB3261E), zGood = pair(0x7FD1AE, 0x1B7350), zWarn = pair(0xE9A23B, 0x8F5600), zLive = pair(0xCE3F1E, 0xC8481C)
    static let zButtonTop = pair(0xC63E1F, 0xC63E1F), zButtonBottom = pair(0xB53417, 0xB53417)
    static let zGlow = pair(0x54201A, 0xF3D9CE), zGlow2 = pair(0x2C1631, 0xE4DAEA)
}

extension ShapeStyle where Self == LinearGradient {
    static var zButton: LinearGradient { LinearGradient(colors: [.zButtonTop, .zButtonBottom], startPoint: .top, endPoint: .bottom) }
}

extension Font {
    /// Inter, growing with the size of text chosen in the iPhone's settings.
    static func z(_ size: CGFloat, _ weight: Weight = .regular, relativeTo style: TextStyle = .body) -> Font {
        let name = switch weight { case .bold, .heavy, .black: "Inter-Bold"; case .semibold: "Inter-SemiBold"; case .medium: "Inter-Medium"; default: "Inter-Regular" }
        return .custom(name, size: size, relativeTo: style)
    }
    static let zTitle = z(30, .bold, relativeTo: .largeTitle), zHead = z(19, .bold, relativeTo: .title3), zRow = z(16, .semibold), zSmall = z(13.5, .regular, relativeTo: .footnote)
    static let zButton = z(16, .semibold), zTiny = z(12, .semibold, relativeTo: .caption)
}

/// The app's own icons.
struct Icon: View {
    let name: String
    @ScaledMetric private var size: CGFloat
    init(_ name: String, _ size: CGFloat = 22) { self.name = name; _size = ScaledMetric(wrappedValue: size) }
    var body: some View { Image(name).resizable().scaledToFit().frame(width: min(size, 34), height: min(size, 34)).accessibilityHidden(true) }
}

enum Feel {
    @MainActor static func tap() { UIImpactFeedbackGenerator(style: .light).impactOccurred() }
    @MainActor static func press() { UIImpactFeedbackGenerator(style: .medium).impactOccurred() }
    @MainActor static func click() { UISelectionFeedbackGenerator().selectionChanged() }
}

/// Behind every page: near black, warm at the top.
struct Backdrop: View {
    var body: some View {
        Color.zBack.overlay(alignment: .top) {
            ZStack {
                EllipticalGradient(colors: [.zGlow.opacity(0.75), .clear], center: .topTrailing, endRadiusFraction: 0.9)
                EllipticalGradient(colors: [.zGlow2.opacity(0.55), .clear], center: .topLeading, endRadiusFraction: 0.8)
            }
            .frame(height: 340)
        }
        .ignoresSafeArea()
    }
}

// MARK: Glass

/// Apple's own glass where the iPhone has it (iOS 26). Before that a blur with a lit edge, as in the Android app.
struct Glass<S: InsettableShape>: ViewModifier {
    let shape: S
    var interactive = true
    var tint: Color?
    @Environment(\.accessibilityReduceTransparency) private var solidSystem
    @Environment(\.solidGlass) private var solidChosen
    private var solid: Bool { solidSystem || solidChosen }
    @Environment(\.colorScheme) private var scheme

    func body(content: Content) -> some View {
        if solid {
            content.background(tint ?? .zOver, in: shape).overlay(rim)
        } else if #available(iOS 26, *) {
            content.glassEffect(.regular.tint(tint ?? (scheme == .dark ? Color.zBack.opacity(0.35) : nil)).interactive(interactive), in: shape)
        } else {
            content.background((tint ?? .zOver).opacity(tint == nil ? 0.45 : 0.85), in: shape).background(.ultraThinMaterial, in: shape).overlay(rim)
        }
    }

    private var rim: some View {
        shape.strokeBorder(LinearGradient(colors: [.white.opacity(scheme == .dark ? 0.34 : 0.9), .white.opacity(0.06), .white.opacity(0.14)], startPoint: .topLeading, endPoint: .bottomTrailing), lineWidth: 0.8)
            .allowsHitTesting(false)
    }
}

extension View {
    func glass<S: InsettableShape>(_ shape: S, interactive: Bool = true, tint: Color? = nil) -> some View { modifier(Glass(shape: shape, interactive: interactive, tint: tint)) }
    func glassCapsule(tint: Color? = nil) -> some View { glass(Capsule(), tint: tint) }

    /// The glass sheets that come up from below.
    func zincSheet(_ detents: Set<PresentationDetent> = [.medium, .large]) -> some View {
        modifier(SheetLook(detents: detents))
    }
}

private struct SheetLook: ViewModifier {
    let detents: Set<PresentationDetent>
    @Environment(\.accessibilityReduceTransparency) private var solidSystem
    @Environment(\.solidGlass) private var solidChosen
    private var solid: Bool { solidSystem || solidChosen }
    func body(content: Content) -> some View {
        let c = content.presentationDetents(detents).presentationDragIndicator(.visible).preferredSheetScheme()
        if solid { c.presentationBackground(Color.zOver) }
        else if #available(iOS 26, *) { c } // the system's own glass
        else { c.presentationBackground { Rectangle().fill(.thinMaterial).overlay(Color.zBack.opacity(0.5)) }.presentationCornerRadius(28) }
    }
}

private extension View {
    func preferredSheetScheme() -> some View { tint(.zHot).foregroundStyle(Color.zInk) }
}

// MARK: Buttons

struct BigButton: ButtonStyle {
    enum Kind { case main, quiet, danger }
    var kind = Kind.main
    @Environment(\.isEnabled) private var on
    func makeBody(configuration c: Configuration) -> some View {
        c.label.font(.zButton).lineLimit(1).minimumScaleFactor(0.75)
            .foregroundStyle(kind == .main ? Color.white : kind == .danger ? .zBad : .zInk)
            .padding(.horizontal, 18).frame(minHeight: 50).frame(maxWidth: .infinity)
            .background { if kind == .main { Capsule().fill(.zButton).overlay(alignment: .top) { Capsule().strokeBorder(LinearGradient(colors: [.white.opacity(0.4), .clear], startPoint: .top, endPoint: .center), lineWidth: 1) } } else { Capsule().fill(Color.zControl) } }
            .opacity(on ? 1 : 0.45)
            .scaleEffect(c.isPressed ? 0.97 : 1).animation(.spring(duration: 0.25), value: c.isPressed)
            .contentShape(Capsule())
    }
}

/// A small round glass button.
struct RoundButton: View {
    let icon: String, says: String
    var size: CGFloat = 50
    let action: () -> Void
    var body: some View {
        Button(action: action) { Icon(icon, 22).foregroundStyle(Color.zInk).frame(width: size, height: size).contentShape(Circle()) }
            .buttonStyle(Press()).glass(Circle()).accessibilityLabel(says)
    }
}

/// Gives way a little under the finger.
struct Press: ButtonStyle {
    func makeBody(configuration c: Configuration) -> some View {
        c.label.scaleEffect(c.isPressed ? 0.96 : 1).opacity(c.isPressed ? 0.85 : 1).animation(.spring(duration: 0.22), value: c.isPressed)
    }
}

struct Chip: View {
    let text: String, on: Bool
    let action: () -> Void
    var body: some View {
        Button { Feel.click(); action() } label: {
            Text(text).font(.z(15, .semibold)).foregroundStyle(on ? Color.zInk : .zInk2).padding(.horizontal, 17).frame(height: 42)
                .background(on ? Color.zSelected : .zControl, in: Capsule())
                .overlay { if on { Capsule().strokeBorder(Color.white.opacity(0.3), lineWidth: 0.8) } }
        }
        .buttonStyle(Press()).accessibilityAddTraits(on ? .isSelected : [])
    }
}

// MARK: Parts of sheets and lists

/// A row of a sheet: a name, a line under it, and a tick where it is chosen.
struct Row: View {
    var icon: String?
    let title: String
    var detail: String?
    var on = false
    var danger = false
    var end: String?
    let action: () -> Void
    var body: some View {
        Button { Feel.tap(); action() } label: {
            HStack(spacing: 14) {
                if let icon { Icon(icon, 21).frame(width: 42, height: 42).background(Color.zControl, in: RoundedRectangle(cornerRadius: 12)) }
                VStack(alignment: .leading, spacing: 2) {
                    Text(title).font(.zRow).foregroundStyle(danger ? Color.zBad : on ? .zHotText : .zInk)
                    if let detail { Text(detail).font(.zSmall).foregroundStyle(Color.zInk2) }
                }
                .multilineTextAlignment(.leading)
                Spacer(minLength: 0)
                if on { Icon("check", 20).foregroundStyle(Color.zHot) } else if let end { Icon(end, 18).foregroundStyle(Color.zInk3) }
            }
            .padding(.horizontal, 14).padding(.vertical, 9).frame(minHeight: 54)
            .background { if on { RoundedRectangle(cornerRadius: 16).fill(Color.zHot.opacity(0.15)).strokeBorder(Color.zHot.opacity(0.4), lineWidth: 1) } }
            .contentShape(Rectangle())
        }
        .buttonStyle(Press()).accessibilityAddTraits(on ? .isSelected : [])
    }
}

struct SheetHead: View {
    let title: String
    var under: String?
    @Environment(\.dismiss) private var dismiss
    var body: some View {
        HStack(alignment: .top) {
            VStack(alignment: .leading, spacing: 3) {
                Text(title).font(.z(21, .bold, relativeTo: .title2)).lineLimit(2).accessibilityAddTraits(.isHeader)
                if let under { Text(under).font(.zSmall).foregroundStyle(Color.zInk2) }
            }
            Spacer()
            Button { dismiss() } label: { Icon("x", 22).foregroundStyle(Color.zInk).frame(width: 44, height: 44).contentShape(Rectangle()) }.accessibilityLabel("Close")
        }
        .padding(.leading, 22).padding(.trailing, 12).padding(.top, 26).padding(.bottom, 6)
    }
}

/// A sheet with a head and rows that scroll.
struct SheetPage<C: View>: View {
    let title: String
    var under: String?
    @ViewBuilder let content: C
    var body: some View {
        VStack(spacing: 0) {
            SheetHead(title: title, under: under)
            ScrollView { VStack(alignment: .leading, spacing: 4) { content }.padding(.horizontal, 10).padding(.bottom, 24) }.scrollBounceBehavior(.basedOnSize)
        }
    }
}

struct Heading: View {
    let text: String
    var link: String?
    var action: () -> Void = {}
    var body: some View {
        HStack {
            Text(text).font(.zHead).foregroundStyle(Color.zInk).accessibilityAddTraits(.isHeader)
            Spacer()
            if let link { Button(link, action: action).font(.z(15, .semibold)).foregroundStyle(Color.zHotText).frame(minHeight: 44) }
        }
        .frame(minHeight: 34)
    }
}

/// How far a video is.
struct HowFar: View {
    let part: Double
    var height: CGFloat = 4
    var body: some View {
        GeometryReader { g in
            ZStack(alignment: .leading) {
                Capsule().fill(Color.white.opacity(0.16))
                Capsule().fill(Color.zHot).frame(width: max(height, g.size.width * min(1, max(0, part))))
            }
        }
        .frame(height: height).accessibilityHidden(true)
    }
}

/// Said when a list is empty: one line, and what can be done about it.
struct Nothing: View {
    let icon: String, title: String
    var text: String?
    var button: String?
    var action: () -> Void = {}
    var body: some View {
        VStack(spacing: 12) {
            Icon(icon, 30).foregroundStyle(Color.zIcon).frame(width: 72, height: 72).background(Color.zTile, in: Circle())
            Text(title).font(.zHead).multilineTextAlignment(.center)
            if let text { Text(text).font(.zSmall).foregroundStyle(Color.zInk2).multilineTextAlignment(.center) }
            if let button { Button(button, action: action).buttonStyle(BigButton()).frame(maxWidth: 260).padding(.top, 6) }
        }
        .padding(28).frame(maxWidth: .infinity)
    }
}

func clock(_ ms: Int64) -> String {
    let s = max(0, ms) / 1000
    return s >= 3600 ? String(format: "%d:%02d:%02d", s / 3600, s / 60 % 60, s % 60) : String(format: "%d:%02d", s / 60, s % 60)
}
