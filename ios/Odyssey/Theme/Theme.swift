import SwiftUI

/// Nocturne (dark), tokens from design/README.md. The accent is for lines, glows and hairlines,
/// never large fills. Grey text is `muted` or lighter; anything darker is for shapes only.
enum Theme {
    // Canvas
    static let canvas = Color(hex: 0x12141F)
    static let canvasDeep = Color(hex: 0x0A0B14)
    /// Panels let a hint of the map through, but never its labels: with less than this they can be read.
    static let panel = Color(red: 18 / 255, green: 20 / 255, blue: 32 / 255).opacity(0.97)
    static let panelSolid = Color(hex: 0x12141F)
    static let field = Color(red: 35 / 255, green: 37 / 255, blue: 50 / 255).opacity(0.7)

    // Accent
    static let accent = Color(hex: 0x9184D9)
    static let accentText = Color(hex: 0xD2CEFD)
    static let accentTextStrong = Color(hex: 0xB5ABFC)

    // Semantic
    static let warning = Color(hex: 0xE4C78A)
    static let text = Color(hex: 0xE9E9ED)
    static let textSecondary = Color(hex: 0xCFD3E5)
    static let textTertiary = Color(hex: 0xB2B6CA)
    static let muted = Color(hex: 0x9397AB)
    /// Lines and dots. Too dark for words.
    static let off = Color(hex: 0x595D6C)
    static let closedFill = Color(hex: 0x3F424D)
    static let pinFill = Color(hex: 0x181A28)
    static let badgeFill = Color(hex: 0x23252F)

    static func hairline(_ opacity: Double = 0.10) -> Color { text.opacity(opacity) }
    static func accent(_ opacity: Double) -> Color { accent.opacity(opacity) }

    enum Radius {
        static let badge: CGFloat = 9
        static let small: CGFloat = 11
        static let button: CGFloat = 13
        static let field: CGFloat = 14
        static let rail: CGFloat = 16
        static let card: CGFloat = 18
        static let sheet: CGFloat = 24
    }

    enum Motion {
        /// `cubic-bezier(.2,.8,.2,1)`: the sheet and the map.
        static let sheet = Animation.timingCurve(0.2, 0.8, 0.2, 1, duration: 0.28)
    }

    /// The least a finger gets.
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

/// The system face, the documented fallback for Inter. Every size grows with Dynamic Type, up to
/// the largest one.
private struct ScaledFont: ViewModifier {
    @ScaledMetric private var size: CGFloat
    private let weight: Font.Weight
    private let design: Font.Design

    init(size: CGFloat, weight: Font.Weight, design: Font.Design) {
        _size = ScaledMetric(wrappedValue: size, relativeTo: .body)
        self.weight = weight
        self.design = design
    }

    func body(content: Content) -> some View {
        content.font(.system(size: size, weight: weight, design: design))
    }
}

extension View {
    func odyFont(_ size: CGFloat, _ weight: Font.Weight = .regular, design: Font.Design = .default) -> some View {
        modifier(ScaledFont(size: size, weight: weight, design: design))
    }

    /// The question or the result a screen is about.
    func odyHeading(_ size: CGFloat = 23) -> some View {
        odyFont(size, .medium).tracking(-0.4).foregroundStyle(Theme.text).fixedSize(horizontal: false, vertical: true)
    }

    /// A sentence under a heading.
    func odyLine() -> some View {
        odyFont(14).lineSpacing(2.5).foregroundStyle(Theme.textTertiary).fixedSize(horizontal: false, vertical: true)
    }

    /// Something said quietly.
    func odyQuiet() -> some View {
        odyFont(13).lineSpacing(2).foregroundStyle(Theme.muted).fixedSize(horizontal: false, vertical: true)
    }
}

/// Where the layout gives way to larger text, as shares of the usual size: 130%, 160% and 200%.
extension DynamicTypeSize {
    /// The cells stand under each other.
    var stacksCells: Bool { self >= .xxxLarge }
    /// "Add" stands under the text, the step bar shows one step, and buttons stand under each other.
    var stacksButtons: Bool { self >= .accessibility1 }
    /// All of the height is needed to read.
    var fillsScreen: Bool { self >= .accessibility2 }
}
