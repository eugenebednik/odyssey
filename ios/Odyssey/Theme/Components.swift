import SwiftUI

// MARK: - Glass

/// `.ody-glass`: rgba(22,24,38,.72) over a blur, 1px hairline, deep shadow, inner top highlight.
private struct Glass<S: InsettableShape>: ViewModifier {
    let shape: S
    var tintOpacity: Double = 0.72

    func body(content: Content) -> some View {
        content
            .background {
                shape.fill(.ultraThinMaterial)
                shape.fill(Theme.glassTint.opacity(tintOpacity))
            }
            .overlay {
                // inset 0 1px 0 rgba(233,233,237,.06)
                shape.strokeBorder(
                    LinearGradient(colors: [Theme.hairline(0.16), Theme.hairline(0.10)], startPoint: .top, endPoint: .bottom),
                    lineWidth: 1
                )
            }
            .clipShape(shape)
            .shadow(color: .black.opacity(0.6), radius: 20, x: 0, y: 16)
    }
}

extension View {
    func glass<S: InsettableShape>(_ shape: S, tintOpacity: Double = 0.72) -> some View {
        modifier(Glass(shape: shape, tintOpacity: tintOpacity))
    }

    func glass(cornerRadius: CGFloat) -> some View {
        glass(RoundedRectangle(cornerRadius: cornerRadius, style: .continuous))
    }
}

/// Top corners only — the mobile sheets.
struct SheetShape: InsettableShape {
    var radius: CGFloat = Theme.Radius.sheet
    var inset: CGFloat = 0

    func path(in rect: CGRect) -> Path {
        let r = rect.insetBy(dx: inset, dy: 0)
        let top = r.minY + inset
        let corner = max(0, radius - inset)
        var path = Path()
        path.move(to: CGPoint(x: r.minX, y: r.maxY))
        path.addLine(to: CGPoint(x: r.minX, y: top + corner))
        path.addQuadCurve(to: CGPoint(x: r.minX + corner, y: top), control: CGPoint(x: r.minX, y: top))
        path.addLine(to: CGPoint(x: r.maxX - corner, y: top))
        path.addQuadCurve(to: CGPoint(x: r.maxX, y: top + corner), control: CGPoint(x: r.maxX, y: top))
        path.addLine(to: CGPoint(x: r.maxX, y: r.maxY))
        path.closeSubpath()
        return path
    }

    func inset(by amount: CGFloat) -> SheetShape {
        SheetShape(radius: radius, inset: inset + amount)
    }
}

/// `.ody-hair`: accent hairline that fades out at both ends.
struct AccentHairline: View {
    var opacity: Double = 1

    var body: some View {
        LinearGradient(
            stops: [
                .init(color: .clear, location: 0), .init(color: Theme.accent, location: 0.3),
                .init(color: Theme.accent, location: 0.7), .init(color: .clear, location: 1),
            ],
            startPoint: .leading, endPoint: .trailing
        )
        .frame(height: 1)
        .opacity(opacity)
        .accessibilityHidden(true)
    }
}

// MARK: - Buttons

/// "Glow button": outlined accent with a soft halo.
struct GlowButtonStyle: ButtonStyle {
    var cornerRadius: CGFloat = Theme.Radius.button
    var horizontalPadding: CGFloat = 16
    var verticalPadding: CGFloat = 8
    @Environment(\.isEnabled) private var isEnabled

    func makeBody(configuration: Configuration) -> some View {
        let shape = RoundedRectangle(cornerRadius: cornerRadius, style: .continuous)
        configuration.label
            .odyFont(14, .medium)
            .foregroundStyle(Theme.accent)
            .padding(.horizontal, horizontalPadding)
            .padding(.vertical, verticalPadding)
            .background(shape.fill(Theme.accent(configuration.isPressed ? 0.28 : 0.08)))
            .overlay(shape.strokeBorder(Theme.accent, lineWidth: 1))
            .shadow(color: Theme.accent(configuration.isPressed ? 0.45 : 0.28), radius: 9)
            .opacity(isEnabled ? 1 : 0.45)
            .contentShape(shape)
    }
}

/// Nocturne `.btn-secondary`: transparent with a divider-coloured outline.
struct SecondaryButtonStyle: ButtonStyle {
    var cornerRadius: CGFloat = 12
    @Environment(\.isEnabled) private var isEnabled

    func makeBody(configuration: Configuration) -> some View {
        let shape = RoundedRectangle(cornerRadius: cornerRadius, style: .continuous)
        configuration.label
            .odyFont(14, .medium)
            .foregroundStyle(Theme.text)
            .padding(.horizontal, 14)
            .padding(.vertical, 8)
            .background(shape.fill(Theme.text.opacity(configuration.isPressed ? 0.14 : 0)))
            .overlay(shape.strokeBorder(Theme.hairline(0.16), lineWidth: 1))
            .opacity(isEnabled ? 1 : 0.45)
            .contentShape(shape)
    }
}

/// Nocturne `.btn-ghost`: accent text, no border.
struct GhostButtonStyle: ButtonStyle {
    var color: Color = Theme.accent

    func makeBody(configuration: Configuration) -> some View {
        let shape = RoundedRectangle(cornerRadius: 8, style: .continuous)
        configuration.label
            .odyFont(12, .medium)
            .foregroundStyle(color)
            .padding(.horizontal, 6)
            .padding(.vertical, 6)
            .background(shape.fill(Theme.accent(configuration.isPressed ? 0.18 : 0)))
            .contentShape(shape)
    }
}

/// `.ody-chip2`: accent-outlined pill. The visual stays 30pt tall; the hit area is 44pt.
struct ChipButton: View {
    let title: String
    var solid = false
    let action: () -> Void

    var body: some View {
        Button(action: action) {
            Text(title)
                .odyFont(12)
                .foregroundStyle(Theme.accentText)
                .padding(.horizontal, 12)
                .padding(.vertical, 6)
                .background(Capsule().fill(solid ? Theme.glassTint.opacity(0.85) : Theme.accent(0.06)))
                .overlay(Capsule().strokeBorder(Theme.accent(0.35), lineWidth: 1))
                .frame(minHeight: Theme.hitTarget)
                .contentShape(Rectangle())
        }
        .buttonStyle(ChipPressStyle())
    }
}

private struct ChipPressStyle: ButtonStyle {
    func makeBody(configuration: Configuration) -> some View {
        configuration.label
            .shadow(color: Theme.accent(configuration.isPressed ? 0.35 : 0), radius: 8)
            .brightness(configuration.isPressed ? 0.08 : 0)
    }
}

/// Compact Nocturne segmented control: mono labels (optionally with a glyph), an accent hairline
/// under the active side, 30pt tall visually with a 44pt hit target per segment.
struct OdySegmentedControl<Value: Hashable>: View {
    struct Segment: Identifiable {
        let value: Value
        let label: String
        var symbol: String?
        let accessibilityName: String
        var id: String { accessibilityName }
    }

    let segments: [Segment]
    let selection: Value
    var solid = false
    let onSelect: (Value) -> Void

    @Environment(\.accessibilityReduceMotion) private var reduceMotion

    var body: some View {
        HStack(spacing: 0) {
            ForEach(segments) { segment in
                let active = segment.value == selection
                Button {
                    onSelect(segment.value)
                } label: {
                    HStack(spacing: 4) {
                        if let symbol = segment.symbol {
                            Image(systemName: symbol).font(.system(size: 10, weight: .medium))
                        }
                        Text(segment.label).odyMono(active ? Theme.accentText : Theme.mutedDim, size: 10, tracking: 1)
                    }
                    .foregroundStyle(active ? Theme.accentText : Theme.mutedDim)
                    .padding(.horizontal, 9)
                    .frame(height: 30)
                    .overlay(alignment: .bottom) {
                        AccentHairline(opacity: active ? 1 : 0).padding(.horizontal, 5).padding(.bottom, 4)
                    }
                    .frame(minHeight: Theme.hitTarget)
                    .contentShape(Rectangle())
                }
                .buttonStyle(.plain)
                .accessibilityLabel(segment.accessibilityName)
                .accessibilityAddTraits(active ? [.isButton, .isSelected] : .isButton)
            }
        }
        .background(
            Capsule().fill(solid ? Theme.glassTint.opacity(0.85) : Theme.accent(0.06)).frame(height: 30)
        )
        .overlay(Capsule().strokeBorder(Theme.accent(0.35), lineWidth: 1).frame(height: 30).allowsHitTesting(false))
        .fixedSize()
        .animation(reduceMotion ? nil : .easeOut(duration: 0.15), value: selection)
    }
}

// MARK: - Input

/// `.ody-in`: 52px glass field, accent caret, glow on focus. `trailing` reserves room for the
/// button that sits inside the field.
struct OdyTextField: View {
    let placeholder: String
    @Binding var text: String
    var minHeight: CGFloat = 52
    var trailingInset: CGFloat = 56
    var fill: Color = Theme.inputFill
    var submitLabel: SubmitLabel = .go
    let onSubmit: () -> Void

    @FocusState private var isFocused: Bool

    var body: some View {
        let shape = RoundedRectangle(cornerRadius: Theme.Radius.input, style: .continuous)
        TextField("", text: $text, prompt: Text(placeholder).foregroundStyle(Theme.mutedDim))
            .odyFont(15)
            .foregroundStyle(Theme.text)
            .tint(Theme.accent)
            .focused($isFocused)
            .submitLabel(submitLabel)
            .onSubmit(onSubmit)
            .autocorrectionDisabled()
            .padding(.leading, 18)
            .padding(.trailing, trailingInset)
            .frame(minHeight: minHeight)
            .background(shape.fill(fill))
            .overlay(shape.strokeBorder(isFocused ? Theme.accent : Theme.accent(0.28), lineWidth: 1))
            .shadow(color: Theme.accent(isFocused ? 0.25 : 0.08), radius: isFocused ? 20 : 15)
            .contentShape(shape)
            .onTapGesture { isFocused = true }
            .animation(.easeOut(duration: 0.15), value: isFocused)
    }
}

// MARK: - Small pieces

/// The logo: a 1.5px accent ring with a dot. No raster assets.
struct LogoMark: View {
    var size: CGFloat = 22

    var body: some View {
        Circle()
            .strokeBorder(Theme.accent, lineWidth: 1.5)
            .frame(width: size, height: size)
            .overlay(Circle().fill(Theme.accent).padding(size * 0.27))
            .shadow(color: Theme.accent(0.5), radius: 7)
            .accessibilityHidden(true)
    }
}

struct StatusDot: View {
    let color: Color
    var size: CGFloat = 6

    var body: some View {
        Circle().fill(color).frame(width: size, height: size).shadow(color: color, radius: 4).accessibilityHidden(true)
    }
}

/// Three pulsing dots (`odyDots`, 1.2s, staggered .2s).
struct PulsingDots: View {
    @Environment(\.accessibilityReduceMotion) private var reduceMotion
    @State private var animating = false

    var body: some View {
        HStack(spacing: 4) {
            ForEach(0..<3, id: \.self) { index in
                Circle()
                    .fill(Theme.accent)
                    .frame(width: 5, height: 5)
                    .opacity(reduceMotion ? 0.8 : (animating ? 1 : 0.2))
                    .animation(
                        reduceMotion ? nil : .easeInOut(duration: 0.6).repeatForever(autoreverses: true).delay(Double(index) * 0.2),
                        value: animating
                    )
            }
        }
        .onAppear { animating = true }
        .accessibilityHidden(true)
    }
}

/// 2px shimmer bar under the thinking steps (`odyShimmer`, 1.4s).
struct ShimmerBar: View {
    @Environment(\.accessibilityReduceMotion) private var reduceMotion
    @State private var phase: CGFloat = -1

    var body: some View {
        GeometryReader { proxy in
            LinearGradient(colors: [.clear, Theme.accent, .clear], startPoint: .leading, endPoint: .trailing)
                .frame(width: proxy.size.width)
                .offset(x: reduceMotion ? 0 : phase * proxy.size.width)
        }
        .frame(height: 2)
        .clipShape(Capsule())
        .opacity(0.7)
        .onAppear {
            guard !reduceMotion else { return }
            withAnimation(.linear(duration: 1.4).repeatForever(autoreverses: false)) { phase = 1 }
        }
        .accessibilityHidden(true)
    }
}

/// `odyUp`: fade up 6px over .35s, optionally staggered (70ms per row).
private struct FadeUp: ViewModifier {
    let delay: Double
    @Environment(\.accessibilityReduceMotion) private var reduceMotion
    @State private var shown = false

    func body(content: Content) -> some View {
        content
            .opacity(shown ? 1 : 0)
            .offset(y: shown || reduceMotion ? 0 : 6)
            .onAppear {
                withAnimation(reduceMotion ? .easeOut(duration: 0.2) : Theme.Motion.fadeUp.delay(delay)) { shown = true }
            }
    }
}

extension View {
    func fadeUp(index: Int = 0) -> some View {
        modifier(FadeUp(delay: Double(index) * Theme.Motion.stagger))
    }
}

/// Stat tile: mono label over a 20px value (Weather / Daylight / Distance…).
struct StatTile: View {
    let label: String
    let value: String
    var caption: String?

    var body: some View {
        let shape = RoundedRectangle(cornerRadius: 12, style: .continuous)
        VStack(alignment: .leading, spacing: 3) {
            Text(label).odyMono()
            Text(value).odyFont(18, .medium, relativeTo: .title3).foregroundStyle(Theme.text)
            if let caption {
                Text(caption).odyFont(11, relativeTo: .caption).foregroundStyle(Theme.muted).lineLimit(1)
            }
        }
        .frame(maxWidth: .infinity, alignment: .leading)
        .padding(.horizontal, 12)
        .padding(.vertical, 10)
        .background(shape.fill(Theme.text.opacity(0.03)))
        .overlay(shape.strokeBorder(Theme.hairline(0.08), lineWidth: 1))
        .accessibilityElement(children: .combine)
    }
}
