import OdysseyKit
import SwiftUI

/// What the window looks like, for everything in it. The question is the size actually given, not
/// the device: an iPad in Split View can be narrower than a phone.
struct WindowFrame: Equatable {
    var size = CGSize.zero
    var insets = EdgeInsets()

    /// The panel stands beside the map. A small phone on its side is narrower than 700 points, but
    /// a sheet over a map of 375 points in height would leave nothing of either.
    var wide: Bool { PanelLayout.hasColumn(size) || (sideways && size.width > size.height) }
    /// A phone on its side: what is not needed there goes.
    var sideways: Bool { PanelLayout.isSideways(size) }
    var short: Bool { size.height <= 700 }
    var columnWidth: CGFloat { min(PanelLayout.columnWidth(size), size.width * 0.6) }
    /// Room for the names of places on the map.
    var showsNames: Bool { size.width >= PinLabels.namesFromWidth }
}

/// What VoiceOver can be sent to.
enum FocusTarget: Hashable {
    case heading
    case field
    /// A row of the list, or a stop of the day.
    case item(String)
    case sheet
}

private struct WindowFrameKey: EnvironmentKey {
    static let defaultValue = WindowFrame()
}

private struct FocusBindingKey: EnvironmentKey {
    static var defaultValue: AccessibilityFocusState<FocusTarget?>.Binding? { nil }
}

extension EnvironmentValues {
    var windowFrame: WindowFrame {
        get { self[WindowFrameKey.self] }
        set { self[WindowFrameKey.self] = newValue }
    }

    fileprivate var focusBinding: AccessibilityFocusState<FocusTarget?>.Binding? {
        get { self[FocusBindingKey.self] }
        set { self[FocusBindingKey.self] = newValue }
    }
}

private struct FocusTargetModifier: ViewModifier {
    let target: FocusTarget
    @Environment(\.focusBinding) private var binding

    func body(content: Content) -> some View {
        if let binding { content.accessibilityFocused(binding, equals: target) } else { content }
    }
}

extension View {
    /// VoiceOver is sent here when the frame sets `target`.
    func focusTarget(_ target: FocusTarget) -> some View { modifier(FocusTargetModifier(target: target)) }

    func focusBinding(_ binding: AccessibilityFocusState<FocusTarget?>.Binding) -> some View {
        environment(\.focusBinding, binding)
    }

    /// A heading that has the focus after a step.
    func stepHeading() -> some View {
        accessibilityAddTraits(.isHeader).focusTarget(.heading)
    }
}
