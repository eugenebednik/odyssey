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
                Text("≈ \(Format.walk(minutes: Format.walkMinutes(forMeters: radius.meters))) on foot").odyMono()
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

    // The slider is logarithmic: most of its travel covers walkable distances.
    static func position(for radius: Radius) -> Double {
        let range = radius.sliderRange
        let value = min(range.upperBound, max(range.lowerBound, radius.value))
        return log(value / range.lowerBound) / log(range.upperBound / range.lowerBound)
    }

    /// Snapped by OdysseyKit: 0.1 below 5, 0.5 above, inside the unit's range.
    static func radius(at position: Double, unit: DistanceUnit) -> Radius {
        let range = unit.radiusRange
        let value = range.lowerBound * pow(range.upperBound / range.lowerBound, min(1, max(0, position)))
        return Radius(value: value, unit: unit).snapped()
    }
}
