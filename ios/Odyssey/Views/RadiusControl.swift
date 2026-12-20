import OdysseyKit
import SwiftUI

/// Chip-styled entry point in the idle sheet: `◎ 2 km`.
struct RadiusChip: View {
    let radius: Radius
    let action: () -> Void

    var body: some View {
        Button(action: action) {
            HStack(spacing: 5) {
                Image(systemName: "scope").font(.system(size: 10, weight: .medium))
                Text(radius.displayText).odyFont(12)
            }
            // A number and its unit on two lines ("1.2 / mi") reads as two numbers. In a tight
            // row the place name beside it gives way instead.
            .lineLimit(1)
            .fixedSize()
            .foregroundStyle(Theme.accentText)
            .padding(.horizontal, 10)
            .padding(.vertical, 5)
            .background(Capsule().fill(Theme.accent(0.06)))
            .overlay(Capsule().strokeBorder(Theme.accent(0.35), lineWidth: 1))
            .frame(minHeight: Theme.hitTarget)
            .contentShape(Rectangle())
        }
        .buttonStyle(.plain)
        .accessibilityLabel("Search radius \(radius.displayText)")
        .accessibilityHint("Change search radius")
    }
}

/// Glass sheet: slider + units. The slider resizes the radar live on the map behind it (the
/// radar's edge IS the search radius); on release the current query is re-run, debounced, when
/// results are showing. The value is a preference (UserDefaults) — no user data is stored.
struct RadiusSheet: View {
    let model: PlannerModel
    @Environment(\.dismiss) private var dismiss

    private var radius: Radius { model.radius }

    var body: some View {
        VStack(alignment: .leading, spacing: 0) {
            HStack(alignment: .firstTextBaseline) {
                Text("Search radius").odyMono(Theme.accent)
                Spacer()
                // Walking time only while walkable; driving time when driving; else nothing.
                if let hint = radius.travelHint(mode: model.travelMode) {
                    Text(hint).odyMono().textCase(nil)
                }
            }

            HStack(alignment: .firstTextBaseline, spacing: 6) {
                Text(Self.valueText(radius))
                    .odyFont(34, .medium, relativeTo: .largeTitle)
                    .tracking(-0.7)
                    .foregroundStyle(Theme.text)
                    .contentTransition(.numericText())
                Text(radius.unit.rawValue).odyFont(15).foregroundStyle(Theme.muted)
                Spacer()
                UnitControl(model: model)
            }
            .padding(.top, 8)

            Slider(
                value: Binding(
                    get: { Self.position(for: radius) },
                    set: { model.previewRadius(Self.radius(at: $0, unit: radius.unit)) }
                ),
                in: 0...1
            ) { editing in
                if !editing { Task { await model.commitRadius() } }
            }
            .tint(Theme.accent)
            .padding(.top, 10)
            .accessibilityLabel("Search radius")
            .accessibilityValue(radius.displayText)
            .accessibilityAdjustableAction { direction in
                model.previewRadius(radius.stepped(by: direction == .increment ? 1 : -1))
                Task { await model.commitRadius() }
            }

            HStack {
                Text(Radius(value: radius.sliderRange.lowerBound, unit: radius.unit).displayText).odyMono()
                Spacer()
                Text(Radius(value: radius.sliderRange.upperBound, unit: radius.unit).displayText).odyMono()
            }
            .padding(.top, 2)

            Button {
                dismiss()
            } label: {
                Text("Done").frame(maxWidth: .infinity, minHeight: 26)
            }
            .buttonStyle(GlowButtonStyle())
            .frame(minHeight: Theme.hitTarget)
            .padding(.top, 14)
        }
        .padding(.horizontal, 22)
        .padding(.top, 26)
        .padding(.bottom, 12)
        .frame(maxHeight: .infinity, alignment: .top)
        .overlay(alignment: .top) { AccentHairline() }
    }

    static func valueText(_ radius: Radius) -> String {
        radius.value == radius.value.rounded() ? String(Int(radius.value)) : String(format: "%.1f", radius.value)
    }

    // Non-linear scale from OdysseyKit: 0.1 steps below 5, 0.5 to 20, 1 to 50, 5 above —
    // precise at walking distances, yet it reaches 160 km / 100 mi.
    static func position(for radius: Radius) -> Double {
        RadiusScale.position(for: radius.value, unit: radius.unit)
    }

    static func radius(at position: Double, unit: DistanceUnit) -> Radius {
        Radius(value: RadiusScale.value(at: position, unit: unit), unit: unit)
    }
}
