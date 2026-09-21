import Foundation

public enum DistanceUnit: String, Codable, Sendable, CaseIterable {
    case km, mi

    public var metersPerUnit: Double {
        switch self {
        case .km: return 1_000
        case .mi: return 1_609.344
        }
    }

    /// What the radar / slider offer: 0.5–50 km or 0.3–30 mi (inside the API's 100 m–50 km).
    public var radiusRange: ClosedRange<Double> {
        switch self {
        case .km: return 0.5...50
        case .mi: return 0.3...30
        }
    }
}

/// The user's unit choice on the main screen ("KM · MI"). Everything follows it: distances,
/// radius, radar label and weather.
public enum UnitSystem: String, Codable, Sendable, CaseIterable {
    case metric, imperial

    public init(_ unit: DistanceUnit) {
        self = unit == .mi ? .imperial : .metric
    }

    public var distanceUnit: DistanceUnit { self == .imperial ? .mi : .km }
    /// Segment label in the unit control.
    public var label: String { self == .imperial ? "MI" : "KM" }
    public var accessibilityName: String { self == .imperial ? "Miles" : "Kilometres" }

    /// First-run default: miles where people think in miles (US and UK), kilometres elsewhere.
    public static func `default`(for locale: Locale = .current) -> UnitSystem {
        let system = locale.measurementSystem
        return system == .us || system == .uk ? .imperial : .metric
    }

    /// Starting radius: 2 km, or its nearest sensible step in miles (1.2 mi).
    public var defaultRadius: Radius {
        Radius.default.converted(to: distanceUnit)
    }
}

/// Search radius as the user sees it; the API validates 100 m – 50 km.
public struct Radius: Codable, Sendable, Equatable {
    public static let minMeters: Double = 100
    public static let maxMeters: Double = 50_000
    public static let `default` = Radius(value: 2, unit: .km)

    public var value: Double
    public var unit: DistanceUnit

    public init(value: Double, unit: DistanceUnit) {
        self.value = value
        self.unit = unit
    }

    public init(meters: Double, unit: DistanceUnit) {
        self.init(value: meters / unit.metersPerUnit, unit: unit)
    }

    public var meters: Double { value * unit.metersPerUnit }

    public var isValid: Bool {
        value.isFinite && meters >= Radius.minMeters - 0.001 && meters <= Radius.maxMeters + 0.001
    }

    /// Step size at a value: 0.1 below 5, 0.5 from 5 up.
    public static func step(at value: Double) -> Double { value < 5 ? 0.1 : 0.5 }

    /// Pulled into the unit's range and snapped to a sensible step (0.1 below 5, 0.5 above).
    public func snapped() -> Radius {
        let range = unit.radiusRange
        let safe = value.isFinite ? value : Radius.default.meters / unit.metersPerUnit
        let bounded = min(range.upperBound, max(range.lowerBound, safe))
        let step = Radius.step(at: bounded)
        // Work in tenths so 0.1 steps never pick up binary noise (0.30000000000000004).
        let tenths = ((bounded / step).rounded() * step * 10).rounded()
        let value = min(range.upperBound, max(range.lowerBound, tenths / 10))
        return Radius(value: value, unit: unit)
    }

    public func clamped() -> Radius { snapped() }

    /// Same distance expressed in another unit, at the nearest sensible step.
    public func converted(to newUnit: DistanceUnit) -> Radius {
        newUnit == unit ? self : Radius(meters: meters, unit: newUnit).snapped()
    }

    /// One step up (+1) or down (−1) — the accessibility increment / decrement.
    public func stepped(by direction: Int) -> Radius {
        let current = snapped()
        // Stepping down from exactly 5 uses the finer step below it.
        let step = direction < 0 && current.value <= 5 ? 0.1 : Radius.step(at: current.value)
        return Radius(value: current.value + Double(direction) * step, unit: unit).snapped()
    }

    /// Slider / radar range in the current unit.
    public var sliderRange: ClosedRange<Double> { unit.radiusRange }

    /// `2 km`, `0.5 mi`
    public var displayText: String {
        "\(Format.trimmed(value)) \(unit.rawValue)"
    }
}

public enum Format {
    static let walkingMetersPerMinute: Double = 80

    /// One decimal, without a trailing `.0`. Locale-independent on purpose (mono UI labels).
    static func trimmed(_ value: Double) -> String {
        let rounded = (value * 10).rounded() / 10
        return rounded == rounded.rounded() ? String(Int(rounded)) : String(format: "%.1f", rounded)
    }

    /// `350 m` / `1.2 km`, or `500 ft` / `0.8 mi`.
    public static func distance(meters: Double, unit: DistanceUnit) -> String {
        let meters = max(0, meters)
        switch unit {
        case .km:
            if meters < 1_000 {
                let rounded = meters < 100 ? meters.rounded() : (meters / 10).rounded() * 10
                // 995–999 m would otherwise print "1000 m".
                return rounded >= 1_000 ? "1 km" : "\(Int(rounded)) m"
            }
            return "\(trimmed(meters / 1_000)) km"
        case .mi:
            let miles = meters / DistanceUnit.mi.metersPerUnit
            if miles < 0.1 {
                let feet = (meters * 3.28084 / 10).rounded() * 10
                return "\(Int(feet)) ft"
            }
            return "\(trimmed(miles)) mi"
        }
    }

    /// `6 min`, `1 h 5 min`
    public static func walk(minutes: Int) -> String {
        let minutes = max(1, minutes)
        if minutes < 60 { return "\(minutes) min" }
        let hours = minutes / 60, rest = minutes % 60
        return rest == 0 ? "\(hours) h" : "\(hours) h \(rest) min"
    }

    /// `7 min`, or `≈7 min` for a straight-line estimate.
    public static func travel(minutes: Int, estimated: Bool) -> String {
        (estimated ? "≈" : "") + walk(minutes: minutes)
    }

    /// Google Maps directions from the user's real position. `destination_place_id` is only
    /// sent for real Place ids — the API's mock providers use ids starting with `mock-`.
    public static func directionsURL(origin: Coordinate, venue: Venue, mode: TravelMode) -> URL? {
        var components = URLComponents(string: "https://www.google.com/maps/dir/")
        var items = [
            URLQueryItem(name: "api", value: "1"),
            URLQueryItem(name: "origin", value: "\(origin.lat),\(origin.lng)"),
            URLQueryItem(name: "destination", value: "\(venue.location.lat),\(venue.location.lng)"),
        ]
        if !venue.id.hasPrefix("mock-") {
            items.append(URLQueryItem(name: "destination_place_id", value: venue.id))
        }
        items.append(URLQueryItem(name: "travelmode", value: mode.googleMapsValue))
        components?.queryItems = items
        return components?.url
    }

    /// Fallback when the API value is missing: ~80 m per minute on foot.
    public static func walkMinutes(forMeters meters: Double) -> Int {
        max(1, Int((max(0, meters) / walkingMetersPerMinute).rounded(.up)))
    }

    /// `5h 28m` for the Daylight tile; `—` once the sun is down.
    public static func daylight(remainingMinutes: Int) -> String {
        guard remainingMinutes > 0 else { return "—" }
        return "\(remainingMinutes / 60)h \(String(format: "%02d", remainingMinutes % 60))m"
    }

    /// `22°` in °C for metric, °F for imperial; `—` when there is no reading.
    public static func temperature(_ weather: Weather?, units: UnitSystem) -> String {
        guard let weather else { return "—" }
        let value = units == .imperial ? weather.temperatureF : weather.temperatureC
        return "\(Int(value.rounded()))°"
    }

    /// Two-digit mono index shown on rows and pins: `01`.
    public static func index(_ position: Int) -> String {
        String(format: "%02d", position)
    }

    /// Labelled coordinates for the location pill when no place name is known:
    /// `LAT 42.2076 · LNG -83.3608`.
    public static func pillCoordinates(_ coordinate: Coordinate) -> String {
        String(format: "LAT %.4f · LNG %.4f", coordinate.lat, coordinate.lng)
    }

    /// True for the API's unnamed-fix fallback label (`"38.7118, -9.1300"`) and anything else
    /// that is just a pair of numbers.
    public static func isCoordinateLabel(_ label: String) -> Bool {
        let parts = label.split(separator: ",", omittingEmptySubsequences: false)
        guard parts.count == 2 else { return false }
        return parts.allSatisfy { Double($0.trimmingCharacters(in: .whitespaces)) != nil }
    }

    /// Fallback pill label for a fix that could not be named.
    public static func coordinateLabel(_ coordinate: Coordinate) -> String {
        String(format: "%.4f, %.4f", coordinate.lat, coordinate.lng)
    }
}
