import SwiftUI

/// Nocturne (dark) — tokens from design/README.md. Accent is for lines, glows and hairlines,
/// never large fills.
enum Theme {
    // Canvas
    static let canvas = Color(hex: 0x12141F)
    static let canvasDeep = Color(hex: 0x0A0B14)
    static let panel = Color(hex: 0x161826)
    static let inputFill = Color(red: 35 / 255, green: 37 / 255, blue: 50 / 255).opacity(0.7)
    static let glassTint = Color(red: 22 / 255, green: 24 / 255, blue: 38 / 255)

    // Accent
    static let accent = Color(hex: 0x9184D9)
    static let accentText = Color(hex: 0xD2CEFD)
    static let accentTextStrong = Color(hex: 0xB5ABFC)
    static let accentDeep = Color(hex: 0x423A6A)

    // Semantic
    static let warning = Color(hex: 0xE4C78A)
    static let text = Color(hex: 0xE9E9ED)
    static let textSecondary = Color(hex: 0xCFD3E5)
    static let textTertiary = Color(hex: 0xB2B6CA)
    static let muted = Color(hex: 0x9397AB)
    static let mutedDim = Color(hex: 0x75798C)
    static let mutedDeep = Color(hex: 0x595D6C)
    static let closedFill = Color(hex: 0x3F424D)
    static let pinFill = Color(hex: 0x232532)
    static let badgeFill = Color(hex: 0x292B31)

    static func hairline(_ opacity: Double = 0.10) -> Color { text.opacity(opacity) }
    static func accent(_ opacity: Double) -> Color { accent.opacity(opacity) }

    enum Radius {
        static let button: CGFloat = 10
        static let row: CGFloat = 12
        static let input: CGFloat = 14
        static let card: CGFloat = 16
        static let sheet: CGFloat = 28
    }

    enum Motion {
        /// `cubic-bezier(.2,.8,.2,1)` over .35s — the sheet curve.
        static let sheet = Animation.timingCurve(0.2, 0.8, 0.2, 1, duration: 0.35)
        static let fadeUp = Animation.easeOut(duration: 0.35)
        static let mapDim = Animation.easeInOut(duration: 0.6)
        static let stagger: Double = 0.07
    }

    /// Minimum hit target on mobile.
    static let hitTarget: CGFloat = 44
}

extension Color {
    init(hex: UInt32) {
        self.init(
            red: Double((hex >> 16) & 0xFF) / 255,
            green: Double((hex >> 8) & 0xFF) / 255,
            blue: Double(hex & 0xFF) / 255
        )
    }
}

// MARK: - Type

/// Inter in the design; the system face is the documented fallback. Sizes scale with Dynamic Type.
private struct ScaledFont: ViewModifier {
    @ScaledMetric private var size: CGFloat
    private let weight: Font.Weight
    private let design: Font.Design

    init(size: CGFloat, weight: Font.Weight, design: Font.Design, relativeTo style: Font.TextStyle) {
        _size = ScaledMetric(wrappedValue: size, relativeTo: style)
        self.weight = weight
        self.design = design
    }

    func body(content: Content) -> some View {
        content.font(.system(size: size, weight: weight, design: design))
    }
}

extension View {
    func odyFont(_ size: CGFloat, _ weight: Font.Weight = .regular, relativeTo style: Font.TextStyle = .body) -> some View {
        modifier(ScaledFont(size: size, weight: weight, design: .default, relativeTo: style))
    }

    /// Micro label: 10px mono, .12em tracking, uppercase, #75798c (`.ody-mono`).
    func odyMono(_ color: Color = Theme.mutedDim, size: CGFloat = 10, tracking: CGFloat = 1.2, uppercase: Bool = true) -> some View {
        modifier(ScaledFont(size: size, weight: .regular, design: .monospaced, relativeTo: .caption2))
            .tracking(tracking)
            .textCase(uppercase ? .uppercase : nil)
            .foregroundStyle(color)
    }
}
