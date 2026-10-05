import Foundation

public enum DistanceUnit: String, Codable, Sendable, CaseIterable {
    case km, mi

    public var metersPerUnit: Double {
        switch self {
        case .km: return 1_000
        case .mi: return 1_609.344
        }
    }

    /// What the radar / slider offer: 0.5–160 km or 0.3–100 mi (the API accepts 100 m – 100 mi).
    public var radiusRange: ClosedRange<Double> {
        switch self {
        case .km: return 0.5...160
        case .mi: return 0.3...100
        }
    }
}

/// The non-linear radius scale: steps of 0.1 below 5, 0.5 up to 20, 1 up to 50 and 5 above, so
/// the slider is precise at walking distances yet reaches 160 km / 100 mi. Slider positions are
/// spread evenly over the stops.
public enum RadiusScale {
    /// Every value the slider can land on, ascending. Built in integer tenths — no binary noise.
    public static func stops(for unit: DistanceUnit) -> [Double] {
        let range = unit.radiusRange
        let low = Int((range.lowerBound * 10).rounded()), high = Int((range.upperBound * 10).rounded())
        var tenths: [Int] = []
        var value = low
        while value <= high {
            tenths.append(value)
            value += value < 50 ? 1 : (value < 200 ? 5 : (value < 500 ? 10 : 50))
        }
        return tenths.map { Double($0) / 10 }
    }

    public static func step(at value: Double) -> Double {
        value < 5 ? 0.1 : (value < 20 ? 0.5 : (value < 50 ? 1 : 5))
    }

    static func index(nearest value: Double, in stops: [Double]) -> Int {
        guard value.isFinite else { return 0 }
        var best = 0
        for (index, stop) in stops.enumerated() where abs(stop - value) < abs(stops[best] - value) - 1e-9 {
            best = index
        }
        return best
    }

    /// The nearest stop to a value, clamped to the unit's range.
    public static func snap(_ value: Double, unit: DistanceUnit) -> Double {
        let stops = stops(for: unit)
        return stops[index(nearest: value, in: stops)]
    }

    /// Slider position 0…1 → radius value.
    public static func value(at position: Double, unit: DistanceUnit) -> Double {
        let stops = stops(for: unit)
        let clamped = position.isFinite ? min(1, max(0, position)) : 0
        return stops[Int((clamped * Double(stops.count - 1)).rounded())]
    }

    /// Radius value → slider position 0…1.
    public static func position(for value: Double, unit: DistanceUnit) -> Double {
        let stops = stops(for: unit)
        return Double(index(nearest: value, in: stops)) / Double(stops.count - 1)
    }

    /// One stop up (+1) or down (−1) — the accessibility increment / decrement.
    public static func stepped(_ value: Double, by direction: Int, unit: DistanceUnit) -> Double {
        let stops = stops(for: unit)
        let index = index(nearest: value, in: stops) + (direction < 0 ? -1 : 1)
        return stops[min(stops.count - 1, max(0, index))]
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

/// 12-hour or 24-hour clock. The API always speaks 24-hour `HH:mm`; this only affects display
/// (and the clock times the server writes into plan notes / the PDF).
public enum TimeFormat: String, Codable, Sendable, CaseIterable {
    case h24 = "24h"
    case h12 = "12h"

    public var label: String { self == .h12 ? "12H" : "24H" }
    public var accessibilityName: String { self == .h12 ? "12-hour clock" : "24-hour clock" }

    /// First-run default: what the device uses. The "j" template expands to the locale's
    /// preferred hour symbol; an "a" (AM/PM marker) in the result means a 12-hour clock.
    public static func `default`(for locale: Locale = .current) -> TimeFormat {
        let pattern = DateFormatter.dateFormat(fromTemplate: "j", options: 0, locale: locale) ?? ""
        return pattern.contains("a") ? .h12 : .h24
    }

    /// `base` with its hour cycle forced, so a DatePicker honours the preference regardless of
    /// the device setting.
    public func locale(basedOn base: Locale = .current) -> Locale {
        var components = Locale.Components(locale: base)
        components.hourCycle = self == .h12 ? .oneToTwelve : .zeroToTwentyThree
        return Locale(components: components)
    }
}

/// Its own preference — never inferred from km / mi.
public enum TemperatureUnit: String, Codable, Sendable, CaseIterable {
    case celsius, fahrenheit

    public var label: String { self == .fahrenheit ? "°F" : "°C" }
    public var accessibilityName: String { self == .fahrenheit ? "Fahrenheit" : "Celsius" }

    /// Regions that use Fahrenheit day to day.
    static let fahrenheitRegions: Set<String> = ["US", "BS", "BZ", "KY", "PW", "LR", "FM", "MH"]

    public static func `default`(for locale: Locale = .current) -> TemperatureUnit {
        guard let region = locale.region?.identifier else { return .celsius }
        return fahrenheitRegions.contains(region) ? .fahrenheit : .celsius
    }
}

/// Search radius as the user sees it; the API validates 100 m – 100 mi.
public struct Radius: Codable, Sendable, Equatable {
    public static let minMeters: Double = 100
    public static let maxMeters: Double = 160_934.4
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

    public static func step(at value: Double) -> Double { RadiusScale.step(at: value) }

    /// Pulled into the unit's range and snapped to the radius scale.
    public func snapped() -> Radius {
        let safe = value.isFinite ? value : Radius.default.meters / unit.metersPerUnit
        return Radius(value: RadiusScale.snap(safe, unit: unit), unit: unit)
    }

    public func clamped() -> Radius { snapped() }

    /// Same distance expressed in another unit, at the nearest sensible step.
    public func converted(to newUnit: DistanceUnit) -> Radius {
        newUnit == unit ? self : Radius(meters: meters, unit: newUnit).snapped()
    }

    public func stepped(by direction: Int) -> Radius {
        Radius(value: RadiusScale.stepped(value, by: direction, unit: unit), unit: unit)
    }

    /// Hint beside the radius: walking time only while the radius is walkable (≤ 5 km / 3 mi),
    /// driving time at 50 km/h when driving, otherwise nothing.
    public func travelHint(mode: TravelMode) -> String? {
        switch mode {
        case .walk:
            guard value <= (unit == .km ? 5 : 3) + 1e-9 else { return nil }
            return "≈ \(Format.walk(minutes: Format.walkMinutes(forMeters: meters))) on foot"
        case .drive:
            let minutes = max(1, Int((meters / (50_000.0 / 60)).rounded(.up)))
            return "≈ \(Format.walk(minutes: minutes)) by car"
        }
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

    /// `2026-10-05` → `Mon 5 Oct`. Locale-independent like the rest of the mono labels, and the
    /// same wording the web plan header uses, so a plan shared from one reads the same on the
    /// other.
    public static func planDate(_ date: String) -> String {
        let parts = date.split(separator: "-").compactMap { Int($0) }
        guard parts.count == 3, let year = parts.first, let month = parts.dropFirst().first,
              let day = parts.last, (1...12).contains(month) else { return date }

        var components = DateComponents()
        components.year = year
        components.month = month
        components.day = day
        var calendar = Calendar(identifier: .gregorian)
        calendar.timeZone = TimeZone(identifier: "UTC") ?? .gmt
        guard let moment = calendar.date(from: components) else { return date }

        let names = ["Sun", "Mon", "Tue", "Wed", "Thu", "Fri", "Sat"]
        let months = ["Jan", "Feb", "Mar", "Apr", "May", "Jun", "Jul", "Aug", "Sep", "Oct", "Nov", "Dec"]
        let weekday = calendar.component(.weekday, from: moment)
        return "\(names[weekday - 1]) \(day) \(months[month - 1])"
    }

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

    /// `22°` in the chosen temperature unit; `—` when there is no reading.
    public static func temperature(_ weather: Weather?, unit: TemperatureUnit) -> String {
        guard let weather else { return "—" }
        let value = unit == .fahrenheit ? weather.temperatureF : weather.temperatureC
        return "\(Int(value.rounded()))°"
    }

    /// THE clock formatter — every time on screen goes through here.
    /// `clock("14:05", .h12)` → `2:05 PM`; `24:00` is midnight: `12:00 AM` in 12-hour, kept as
    /// `24:00` in 24-hour. Anything that is not `HH:mm` comes back unchanged.
    public static func clock(_ hhmm: String, _ format: TimeFormat) -> String {
        guard let minutes = HoursLogic.minutes(hhmm) else { return hhmm }
        return clock(minutes: minutes, format)
    }

    /// Minutes since midnight; values past 24:00 wrap (an after-midnight close).
    public static func clock(minutes: Int, _ format: TimeFormat) -> String {
        guard format == .h12 else { return HoursLogic.clockText(minutes) }
        let day = 24 * 60
        let wrapped = ((minutes % day) + day) % day
        let hour = wrapped / 60
        let hour12 = hour % 12 == 0 ? 12 : hour % 12
        return "\(hour12):\(String(format: "%02d", wrapped % 60)) \(hour < 12 ? "AM" : "PM")"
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
