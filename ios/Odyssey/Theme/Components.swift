import OdysseyKit
import SwiftUI
#if canImport(UIKit)
import UIKit
#endif

// What more than one screen is made of. What only one screen has is with that screen.

// MARK: - Panels

private struct PanelBack<S: InsettableShape>: ViewModifier {
    let shape: S
    let edges: Edge.Set

    func body(content: Content) -> some View {
        content.background {
            ZStack {
                shape.fill(Theme.panel).shadow(color: .black.opacity(0.45), radius: 18, y: 10)
                shape.strokeBorder(Theme.hairline(), lineWidth: 1)
            }
            .ignoresSafeArea(edges: edges)
        }
    }
}

extension View {
    /// `reaches`: edges of the screen the panel runs under.
    func odyPanel(_ shape: some InsettableShape, reaches edges: Edge.Set = []) -> some View {
        modifier(PanelBack(shape: shape, edges: edges))
    }

    func odyPanel(radius: CGFloat) -> some View {
        odyPanel(RoundedRectangle(cornerRadius: radius, style: .continuous))
    }
}

/// The line of light on the upper edge of a panel. It fades out at both ends.
struct AccentHairline: View {
    var body: some View {
        LinearGradient(
            stops: [
                .init(color: .clear, location: 0), .init(color: Theme.accent, location: 0.3),
                .init(color: Theme.accent, location: 0.7), .init(color: .clear, location: 1),
            ],
            startPoint: .leading, endPoint: .trailing
        )
        .frame(height: 1)
        .accessibilityHidden(true)
    }
}

/// As high as what is in it, and scrolled when there is less room than that.
struct FittingScroll<Content: View>: View {
    @ViewBuilder let content: Content
    @State private var height: CGFloat = 0

    var body: some View {
        ScrollView {
            content.onGeometryChange(for: CGFloat.self) { $0.size.height } action: { height = $0 }
        }
        .scrollBounceBehavior(.basedOnSize)
        .frame(maxHeight: height)
    }
}

/// Side by side while there is room, else under each other.
struct SideBySide<Content: View>: View {
    var stacked: Bool
    var spacing: CGFloat = 8
    @ViewBuilder let content: Content

    var body: some View {
        let layout = stacked ? AnyLayout(VStackLayout(spacing: spacing)) : AnyLayout(HStackLayout(spacing: spacing))
        layout { content }
    }
}

// MARK: - Buttons

/// Every full button. One on a screen glows: the next thing to do.
struct OdyButtonStyle: ButtonStyle {
    enum Look { case plain, glow, danger, quiet }

    var look = Look.plain
    var minHeight: CGFloat = 50
    var fills = true
    @Environment(\.isEnabled) private var isEnabled

    init(_ look: Look = .plain, minHeight: CGFloat = 50, fills: Bool = true) {
        self.look = look
        self.minHeight = minHeight
        self.fills = fills
    }

    private var ink: Color {
        switch look {
        case .plain: Theme.text
        case .glow: Theme.accentText
        case .danger: Theme.warning
        case .quiet: Theme.textSecondary
        }
    }

    private var line: Color {
        switch look {
        case .plain: Theme.hairline(0.16)
        case .glow: Theme.accent
        case .danger: Theme.warning.opacity(0.5)
        case .quiet: .clear
        }
    }

    func makeBody(configuration: Configuration) -> some View {
        let shape = RoundedRectangle(cornerRadius: Theme.Radius.button, style: .continuous)
        let glows = look == .glow && isEnabled
        configuration.label
            .odyFont(15.5, .medium)
            .multilineTextAlignment(.center)
            .foregroundStyle(ink)
            .padding(.horizontal, 14)
            .padding(.vertical, 6)
            .frame(maxWidth: fills ? .infinity : nil, minHeight: minHeight)
            .background {
                shape.fill(glows ? Theme.accent(configuration.isPressed ? 0.26 : 0.12) : Theme.text.opacity(configuration.isPressed ? 0.12 : look == .quiet ? 0 : 0.03))
            }
            .overlay { shape.strokeBorder(glows ? line : look == .glow ? Theme.hairline(0.16) : line, lineWidth: 1) }
            .shadow(color: glows ? Theme.accent(0.35) : .clear, radius: 9)
            .opacity(isEnabled ? 1 : 0.6)
            .contentShape(shape)
    }
}

/// A word to press. It is as high as a finger needs without pushing its neighbours away.
struct LinkButtonStyle: ButtonStyle {
    var color = Theme.accentTextStrong
    var size: CGFloat = 14.5
    @Environment(\.isEnabled) private var isEnabled

    func makeBody(configuration: Configuration) -> some View {
        configuration.label
            .odyFont(size, .medium)
            .foregroundStyle(color)
            .opacity(!isEnabled ? 0.5 : configuration.isPressed ? 0.6 : 1)
            .frame(minWidth: Theme.hitTarget, minHeight: Theme.hitTarget, alignment: .leading)
            .contentShape(Rectangle())
    }
}

/// A sentence with something to press at its end, on the same line when it fits there.
struct SentenceWithLink: View {
    let text: String
    let link: String
    var color = Theme.muted
    var size: CGFloat = 13
    var isEnabled = true
    let action: () -> Void

    var body: some View {
        ViewThatFits(in: .horizontal) {
            HStack(alignment: .firstTextBaseline, spacing: 6) {
                sentence.fixedSize()
                button.fixedSize()
            }
            VStack(alignment: .leading, spacing: 0) {
                sentence.fixedSize(horizontal: false, vertical: true)
                button.padding(.top, -6)
            }
        }
        .padding(.vertical, -8)
        .frame(maxWidth: .infinity, alignment: .leading)
    }

    private var sentence: some View { Text(text).odyFont(size).lineSpacing(2).foregroundStyle(color) }
    private var button: some View { Button(link, action: action).buttonStyle(LinkButtonStyle(size: size)).disabled(!isEnabled) }
}

/// A sentence with a link inside it. All of it can be pressed: the word alone is too small to hit.
struct LinkInSentence: View {
    let before: String
    let link: String
    let after: String
    var centered = false
    let action: () -> Void

    var body: some View {
        Button(action: action) {
            (Text(before) + Text(link).fontWeight(.medium).foregroundStyle(Theme.accentTextStrong) + Text(after))
                .odyFont(13)
                .lineSpacing(2)
                .foregroundStyle(Theme.textTertiary)
                .multilineTextAlignment(centered ? .center : .leading)
                .fixedSize(horizontal: false, vertical: true)
                .frame(maxWidth: .infinity, minHeight: Theme.hitTarget, alignment: centered ? .center : .leading)
                .contentShape(Rectangle())
        }
        .buttonStyle(.plain)
        .accessibilityAddTraits(.isLink)
    }
}

/// One of a few answers in a sheet. One tap gives it and closes the sheet.
struct OptionButton: View {
    let label: String
    var detail: String?
    var symbol: String?
    var chosen = false
    var centered = false
    let action: () -> Void

    var body: some View {
        let shape = RoundedRectangle(cornerRadius: Theme.Radius.button, style: .continuous)
        Button(action: action) {
            HStack(spacing: 10) {
                if let symbol { Image(systemName: symbol).odyFont(16).foregroundStyle(Theme.accentTextStrong).accessibilityHidden(true) }
                VStack(alignment: centered ? .center : .leading, spacing: 1) {
                    Text(label).odyFont(15, .medium).foregroundStyle(chosen ? Theme.accentText : Theme.text)
                    if let detail { Text(detail).odyFont(12.5).foregroundStyle(Theme.textTertiary) }
                }
                .frame(maxWidth: .infinity, alignment: centered ? .center : .leading)
                if chosen, !centered { Image(systemName: "checkmark").odyFont(13, .medium).foregroundStyle(Theme.accentTextStrong).accessibilityHidden(true) }
            }
            .padding(.horizontal, centered ? 4 : 14)
            .padding(.vertical, 7)
            .frame(maxWidth: .infinity, minHeight: 48)
            .background { shape.fill(chosen ? Theme.accent(0.14) : Theme.text.opacity(0.02)) }
            .overlay { shape.strokeBorder(chosen ? Theme.accent : Theme.hairline(0.14), lineWidth: 1) }
            .contentShape(shape)
        }
        .buttonStyle(.plain)
        .accessibilityElement(children: .combine)
        .accessibilityAddTraits(chosen ? [.isButton, .isSelected] : .isButton)
    }
}

/// A line of a list that leads somewhere.
struct ListRow: View {
    var symbol: String?
    let title: String
    var detail: String?
    let action: () -> Void

    var body: some View {
        Button(action: action) {
            HStack(spacing: 12) {
                if let symbol { Image(systemName: symbol).odyFont(16).foregroundStyle(Theme.accentTextStrong).frame(minWidth: 28).accessibilityHidden(true) }
                VStack(alignment: .leading, spacing: 2) {
                    Text(title).odyFont(15, .medium).foregroundStyle(Theme.text)
                    if let detail { Text(detail).odyQuiet() }
                }
                .multilineTextAlignment(.leading)
                .frame(maxWidth: .infinity, alignment: .leading)
                Image(systemName: "chevron.right").odyFont(12, .medium).foregroundStyle(Theme.muted).accessibilityHidden(true)
            }
            .padding(.vertical, 9)
            .frame(minHeight: 47)
            .contentShape(Rectangle())
        }
        .buttonStyle(.plain)
        .accessibilityElement(children: .combine)
        .accessibilityAddTraits(.isButton)
    }
}

struct Divider1: View {
    var body: some View { Rectangle().fill(Theme.hairline(0.09)).frame(height: 1).accessibilityHidden(true) }
}

// MARK: - Fields

/// A field with its button inside, or under it when the text is large.
struct AskField: View {
    let label: String
    let placeholder: String
    let button: String
    @Binding var text: String
    var glows = false
    var submitLabel = SubmitLabel.search
    let isFocused: FocusState<Bool>.Binding
    let submit: () -> Void

    @Environment(\.dynamicTypeSize) private var typeSize

    var body: some View {
        if typeSize.stacksButtons {
            VStack(spacing: 8) {
                field.odyField(isFocused: isFocused.wrappedValue)
                Button(button, action: submit).buttonStyle(OdyButtonStyle(glows ? .glow : .plain))
            }
        } else {
            HStack(spacing: 4) {
                field
                Button(button, action: submit).buttonStyle(OdyButtonStyle(glows ? .glow : .plain, minHeight: 44, fills: false)).fixedSize()
            }
            .padding(.trailing, 5)
            .odyField(isFocused: isFocused.wrappedValue)
        }
    }

    private var field: some View {
        OdyTextField(label: label, placeholder: placeholder, text: $text, submitLabel: submitLabel, isFocused: isFocused, submit: submit)
    }
}

/// The words of last time are selected when the field gets the focus: typing replaces them, and a
/// small change is still possible.
struct OdyTextField: View {
    let label: String
    let placeholder: String
    @Binding var text: String
    var submitLabel = SubmitLabel.go
    let isFocused: FocusState<Bool>.Binding
    let submit: () -> Void

    var body: some View {
        TextField(label, text: $text, prompt: Text(placeholder).foregroundStyle(Theme.muted))
            .odyFont(16)
            .foregroundStyle(Theme.text)
            .tint(Theme.accentTextStrong)
            .textFieldStyle(.plain)
            .focused(isFocused)
            .submitLabel(submitLabel)
            .onSubmit(submit)
            .autocorrectionDisabled()
            .accessibilityLabel(label)
            .padding(.leading, 16)
            .frame(maxWidth: .infinity, minHeight: 54)
            .contentShape(Rectangle())
            .onTapGesture { isFocused.wrappedValue = true }
            #if canImport(UIKit)
            .onReceive(NotificationCenter.default.publisher(for: UITextField.textDidBeginEditingNotification)) { note in
                guard isFocused.wrappedValue, let field = note.object as? UITextField else { return }
                Task { field.selectAll(nil) }
            }
            #endif
    }
}

extension View {
    func odyField(isFocused: Bool = false) -> some View {
        let shape = RoundedRectangle(cornerRadius: Theme.Radius.field, style: .continuous)
        return background { shape.fill(Theme.field) }
            .overlay { shape.strokeBorder(isFocused ? Theme.accent : Theme.hairline(0.2), lineWidth: 1).allowsHitTesting(false) }
    }

    /// The name over a field.
    func odyLabel() -> some View {
        odyFont(13.5).foregroundStyle(Theme.textTertiary).fixedSize(horizontal: false, vertical: true)
    }
}

/// What is wrong with an answer, under its field.
struct WrongText: View {
    let text: String

    init(_ text: String) { self.text = text }

    var body: some View {
        Text(text).odyFont(14).lineSpacing(2).foregroundStyle(Theme.warning)
            .fixedSize(horizontal: false, vertical: true)
            .frame(maxWidth: .infinity, alignment: .leading)
    }
}

// MARK: - Small pieces

struct LogoMark: View {
    var size: CGFloat = 20

    var body: some View {
        Circle()
            .strokeBorder(Theme.accent, lineWidth: 1.5)
            .frame(width: size, height: size)
            .overlay { Circle().fill(Theme.accentText).padding(size * 0.3) }
            .accessibilityHidden(true)
    }
}

struct BrandLine: View {
    var body: some View {
        HStack(spacing: 10) {
            LogoMark()
            Text("Odyssey").odyFont(16, .medium).foregroundStyle(Theme.text)
        }
    }
}

/// The number a row and its pin share. A tick for what was picked from an earlier list.
struct NumberBadge: View {
    let text: String?
    var lit = false
    @ScaledMetric(relativeTo: .body) private var side: CGFloat = 30

    var body: some View {
        let shape = RoundedRectangle(cornerRadius: Theme.Radius.badge, style: .continuous)
        Group {
            if let text { Text(text).odyFont(12, .medium, design: .monospaced) } else { Image(systemName: "checkmark").odyFont(12, .medium) }
        }
        .foregroundStyle(lit ? Theme.accentText : Theme.textTertiary)
        // Wider numbers do not exist, and at the largest sizes the words need the room.
        .frame(width: min(side, 58), height: min(side, 58))
        .background { shape.fill(lit ? Theme.panelSolid : Theme.badgeFill) }
        .overlay { shape.strokeBorder(lit ? Theme.accent : .clear, lineWidth: 1.5) }
    }
}

/// Something is under way. Only this and the radar move.
struct BusyLine: View {
    @Environment(\.accessibilityReduceMotion) private var reduceMotion
    @State private var phase: CGFloat = -1

    var body: some View {
        GeometryReader { proxy in
            LinearGradient(colors: [.clear, Theme.accent, .clear], startPoint: .leading, endPoint: .trailing)
                .frame(width: proxy.size.width)
                .offset(x: reduceMotion ? 0 : phase * proxy.size.width)
        }
        .frame(height: 2)
        .background(Theme.accent(0.25))
        .clipShape(Capsule())
        .onAppear {
            guard !reduceMotion else { return }
            withAnimation(.linear(duration: 1.4).repeatForever(autoreverses: false)) { phase = 1 }
        }
        .accessibilityHidden(true)
    }
}

/// A line that stands out from the page: a message, a trip that goes on, a day out of date.
struct Strip<Trailing: View>: View {
    let text: String
    @ViewBuilder let trailing: Trailing
    @Environment(\.dynamicTypeSize) private var typeSize

    var body: some View {
        let layout = typeSize.stacksButtons ? AnyLayout(VStackLayout(alignment: .leading, spacing: 0)) : AnyLayout(HStackLayout(spacing: 12))
        layout {
            Text(text).odyFont(14).lineSpacing(2).foregroundStyle(Theme.text)
                .fixedSize(horizontal: false, vertical: true)
                .frame(maxWidth: .infinity, alignment: .leading)
                .padding(.vertical, 5)
            trailing.buttonStyle(LinkButtonStyle())
        }
        .padding(.horizontal, 12)
        .padding(.vertical, 3)
        .frame(minHeight: Theme.hitTarget)
        .background { RoundedRectangle(cornerRadius: 12, style: .continuous).fill(Theme.accent(0.15)) }
    }
}

extension Strip where Trailing == EmptyView {
    init(text: String) { self.init(text: text) { EmptyView() } }
}

/// Something that did not work, with what is still there and the way to try it again.
struct ProblemBox<Content: View>: View {
    @ViewBuilder let content: Content

    var body: some View {
        let shape = RoundedRectangle(cornerRadius: Theme.Radius.field, style: .continuous)
        VStack(alignment: .leading, spacing: 4) { content }
            .padding(12)
            .frame(maxWidth: .infinity, alignment: .leading)
            .background { shape.fill(Theme.warning.opacity(0.06)) }
            .overlay { shape.strokeBorder(Theme.warning.opacity(0.45), lineWidth: 1) }
    }
}

/// The address of a place. A tap copies it.
struct AddressLine: View {
    let address: String
    let rest: String
    let copied: () -> Void

    var body: some View {
        #if canImport(UIKit)
        Button {
            UIPasteboard.general.string = address
            copied()
        } label: {
            line
        }
        .buttonStyle(.plain)
        .accessibilityLabel("\(address), \(rest)")
        .accessibilityHint("Copies the address")
        #else
        line
        #endif
    }

    private var line: some View {
        (Text("\(address) ") + Text(Image(systemName: "doc.on.doc")).foregroundStyle(Theme.accentTextStrong) + Text(" · \(rest)"))
            .odyQuiet()
            .multilineTextAlignment(.leading)
            .padding(.vertical, 12)
            .contentShape(Rectangle())
            .padding(.vertical, -12)
    }
}

/// What the device is called in "Kept on this phone".
enum DeviceName {
    @MainActor static var current: String {
        #if canImport(UIKit)
        UIDevice.current.userInterfaceIdiom == .pad ? "iPad" : "phone"
        #else
        "phone"
        #endif
    }
}

/// "Kept on this phone until Dec 24.", with the way to clear it.
struct KeptLine: View {
    let planner: PlannerModel

    var body: some View {
        if let until = planner.keptUntil {
            SentenceWithLink(text: "Kept on this \(DeviceName.current) until \(until).", link: "Clear my day") { planner.clearDay() }
        }
    }
}
