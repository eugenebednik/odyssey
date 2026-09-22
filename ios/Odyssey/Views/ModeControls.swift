import OdysseyKit
import SwiftUI

/// "KM · MI" — the unit choice on the main screen. Distances, the radius chip / slider / radar
/// label and the weather all follow it; switching never triggers a search.
struct UnitControl: View {
    let model: PlannerModel
    var solid = false

    var body: some View {
        OdySegmentedControl(
            segments: UnitSystem.allCases.map { .init(value: $0, label: $0.label, accessibilityName: $0.accessibilityName) },
            selection: model.unitSystem, solid: solid
        ) { model.setUnitSystem($0) }
        .accessibilityElement(children: .contain)
        .accessibilityLabel("Units")
    }
}

/// WALK / DRIVE — re-times the venues on screen with routed minutes; the search is not re-run.
struct TravelModeControl: View {
    let model: PlannerModel
    var showsLabels = true

    var body: some View {
        OdySegmentedControl(
            segments: TravelMode.allCases.map {
                .init(value: $0, label: showsLabels ? $0.label : "", symbol: $0.symbolName, accessibilityName: $0 == .walk ? "Walking" : "Driving")
            },
            selection: model.travelMode
        ) { mode in
            Task { await model.setTravelMode(mode) }
        }
        .accessibilityElement(children: .contain)
        .accessibilityLabel("Travel mode")
    }
}

/// "12H · 24H" — display only; the API always speaks 24-hour.
struct TimeFormatControl: View {
    let model: PlannerModel

    var body: some View {
        OdySegmentedControl(
            segments: [TimeFormat.h12, .h24].map { .init(value: $0, label: $0.label, accessibilityName: $0.accessibilityName) },
            selection: model.timeFormat
        ) { model.setTimeFormat($0) }
        .accessibilityElement(children: .contain)
        .accessibilityLabel("Clock format")
    }
}

/// "°C · °F" — its own preference, independent of KM · MI.
struct TemperatureControl: View {
    let model: PlannerModel

    var body: some View {
        OdySegmentedControl(
            segments: TemperatureUnit.allCases.map { .init(value: $0, label: $0.label, accessibilityName: $0.accessibilityName) },
            selection: model.temperatureUnit
        ) { model.setTemperatureUnit($0) }
        .accessibilityElement(children: .contain)
        .accessibilityLabel("Temperature unit")
    }
}

/// Reports whether the unit control found room in the top pill row; if not, the sheet's header
/// row shows it as its leading control.
struct UnitsInTopRowKey: PreferenceKey {
    static let defaultValue = true
    static func reduce(value: inout Bool, nextValue: () -> Bool) {
        value = value && nextValue()
    }
}
