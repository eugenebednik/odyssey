import Foundation

public enum DistanceUnit: String, Codable, Sendable, CaseIterable {
    case km, mi

    public var metersPerUnit: Double {
        switch self {
        case .km: return 1_000
        case .mi: return 1_609.344
        }
    }
}

/// How distances are shown. What is asked of the server never depends on it.
public enum UnitSystem: String, Codable, Sendable, CaseIterable {
    case metric, imperial

    public init(_ unit: DistanceUnit) {
        self = unit == .mi ? .imperial : .metric
    }

    public var distanceUnit: DistanceUnit { self == .imperial ? .mi : .km }
    /// Its choice in the menu.
    public var label: String { self == .imperial ? "Miles" : "Km" }
    public var accessibilityName: String { self == .imperial ? "Miles" : "Kilometres" }

    /// First-run default: miles where people think in miles (US and UK), kilometres elsewhere.
    public static func `default`(for locale: Locale = .current) -> UnitSystem {
        let system = locale.measurementSystem
        return system == .us || system == .uk ? .imperial : .metric
    }
}

/// 12-hour or 24-hour clock. The API always speaks 24-hour `HH:mm`; this only affects display
/// (and the clock times the server writes into its own sentences).
public enum TimeFormat: String, Codable, Sendable, CaseIterable {
    case h24 = "24h"
    case h12 = "12h"

    /// Its choice in the menu, as an example of itself: "1:30 PM", "13:30".
    public var label: String { Format.clock("13:30", self) }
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

/// How far a search looks, as the API takes it. It always comes from a `Reach`.
public struct Radius: Codable, Sendable, Equatable {
    public var value: Double
    public var unit: DistanceUnit

    public init(value: Double, unit: DistanceUnit) {
        self.value = value
        self.unit = unit
    }

    public var meters: Double { value * unit.metersPerUnit }
}

/// Where a map link leads: a place, with its Google Places id when it has one.
public struct MapPlace: Sendable, Equatable {
    public var coordinate: Coordinate
    public var id: String?

    public init(_ coordinate: Coordinate, id: String? = nil) {
        self.coordinate = coordinate
        self.id = id
    }

    /// Mock providers hand out made-up ids; a real one pins the exact venue.
    var placeID: String? {
        guard let id, !id.isEmpty, !id.hasPrefix("mock-") else { return nil }
        return id
    }
}

public enum Format {
    /// Between the number and AM / PM: the two never end up on different lines.
    static let noBreakSpace = "\u{00a0}"

    /// One decimal, without a trailing `.0`. Independent of the locale on purpose, as all the
    /// words around it are English.
    static func trimmed(_ value: Double) -> String {
        let rounded = (value * 10).rounded() / 10
        return rounded == rounded.rounded() ? String(Int(rounded)) : String(format: "%.1f", rounded)
    }

    /// "1 place", "4 places".
    public static func plural(_ count: Int, _ one: String, _ many: String? = nil) -> String {
        "\(count) \(count == 1 ? one : many ?? one + "s")"
    }

    /// `350 m` / `1.2 km`, or `500 ft` / `0.8 mi`.
    public static func distance(meters: Double, unit: DistanceUnit) -> String {
        // Rounded first, then the unit is chosen: 996 m is "1 km", not "1000 m".
        func toTen(_ length: Double) -> Int { max(10, Int((length / 10).rounded()) * 10) }
        switch unit {
        case .km:
            return toTen(meters) < 1_000 ? "\(toTen(meters)) m" : "\(trimmed(meters / 1_000)) km"
        case .mi:
            let feet = toTen(meters * 3.28084)
            return feet < 528 ? "\(feet) ft" : "\(trimmed(max(0.1, meters / DistanceUnit.mi.metersPerUnit))) mi"
        }
    }

    /// For somebody who is far away: `17 km`, `5,570 km`.
    public static func roughDistance(meters: Double, unit: DistanceUnit) -> String {
        let far = meters / unit.metersPerUnit
        if far < 10 { return distance(meters: meters, unit: unit) }
        return "\(grouped(far < 100 ? Int(far.rounded()) : Int((far / 10).rounded()) * 10)) \(unit.rawValue)"
    }

    /// `45 min`, `1 h`, `1 h 15 min`
    public static func minutes(_ minutes: Int) -> String {
        let total = max(0, minutes)
        let hours = total / 60, rest = total % 60
        if hours == 0 { return "\(rest) min" }
        return rest == 0 ? "\(hours) h" : "\(hours) h \(rest) min"
    }

    /// `30 min walk`, `20 min drive`
    public static func travel(minutes: Int, mode: TravelMode) -> String {
        "\(self.minutes(minutes)) \(mode.rawValue)"
    }

    // MARK: Time

    /// `14:05` → `14:05` or `2:05 PM`; `18:00` → `18:00` or `6 PM`. A midnight close, `24:00`,
    /// reads `24:00` or `12 AM`. Anything that is not `HH:mm` comes back unchanged.
    public static func clock(_ hhmm: String, _ format: TimeFormat) -> String {
        guard format == .h12, let minutes = HoursLogic.minutes(hhmm) else { return hhmm }
        let hour = minutes / 60 % 24, rest = minutes % 60
        let shown = hour % 12 == 0 ? 12 : hour % 12
        return "\(shown)\(rest == 0 ? "" : String(format: ":%02d", rest))\(noBreakSpace)\(hour < 12 ? "AM" : "PM")"
    }

    /// `12:51 – 1:36 PM`; `11 AM – 1 PM` when the halves of the day differ; `12:51 – 13:36`.
    public static func clockRange(_ from: String, _ to: String, _ format: TimeFormat) -> String {
        let start = clock(from, format), end = clock(to, format)
        let shared = format == .h12 && start.count > 3 && start.suffix(3) == end.suffix(3)
        return "\(shared ? String(start.dropLast(3)) : start) – \(end)"
    }

    /// `Now, 12:40 PM`, `Today, 6 PM`, `Tomorrow, 10 AM`, `Fri, 11 AM`, and `Jan 4, 11 AM` a week
    /// or more away.
    public static func when(_ chosen: WallClock?, now: WallClock, _ format: TimeFormat) -> String {
        guard let chosen else { return "Now, \(now.clockText(format))" }
        let day = chosen.dateKey
        let name: String
        switch CalendarDay.number(day) - CalendarDay.number(now.dateKey) {
        case 0: name = "Today"
        case 1: name = "Tomorrow"
        case 2..<7: name = String(CalendarDay.weekdayName(day).prefix(3))
        default: name = CalendarDay.monthDay(day)
        }
        return "\(name), \(chosen.clockText(format))"
    }

    /// The same inside a sentence: "Hours are for tomorrow, 10 AM."
    public static func whenInSentence(_ chosen: WallClock, now: WallClock, _ format: TimeFormat) -> String {
        let day = chosen.dateKey
        let name: String
        switch CalendarDay.number(day) - CalendarDay.number(now.dateKey) {
        case 0: name = "today"
        case 1: name = "tomorrow"
        default: name = CalendarDay.text(day)
        }
        return "\(name), \(chosen.clockText(format))"
    }

    /// When a day starts, above that day: `Today, 3:25 PM`, `Yesterday, 12:10 PM`, `Sat, Dec 26, 9 AM`.
    public static func dayStart(_ start: WallClock, now: WallClock, _ format: TimeFormat) -> String {
        let day = start.dateKey
        let name: String
        switch CalendarDay.number(day) - CalendarDay.number(now.dateKey) {
        case -1: name = "Yesterday"
        case 0: name = "Today"
        case 1: name = "Tomorrow"
        default: name = CalendarDay.text(day)
        }
        return "\(name), \(start.clockText(format))"
    }

    // MARK: Places

    /// 1 to 4. No currency signs: the API names no currency, and "€€" in New York is wrong.
    public static func price(_ level: Int?) -> String? {
        switch level {
        case 1: return "low prices"
        case 2: return "medium prices"
        case 3: return "high prices"
        case 4: return "very high prices"
        default: return nil
        }
    }

    /// `★ 4.8 from 5,210 reviews · medium prices`, or as much of it as is known.
    public static func rating(_ venue: Venue) -> String? {
        var parts: [String] = []
        if let rating = venue.rating {
            let count = venue.ratingCount ?? 0
            let from = count > 0 ? " from \(grouped(count)) \(count == 1 ? "review" : "reviews")" : ""
            parts.append(String(format: "★ %.1f", rating) + from)
        }
        if let price = price(venue.priceLevel) { parts.append(price) }
        return parts.isEmpty ? nil : parts.joined(separator: " · ")
    }

    private static func grouped(_ number: Int) -> String {
        number.formatted(.number.locale(Locale(identifier: "en_US")))
    }

    /// `Try: Water Lilies room (praised in reviews)`
    public static func tryText(_ item: TryThis) -> String {
        "Try: \(item.name) (\(item.source == .reviews ? "praised in reviews" : "widely known"))"
    }

    /// `46°F and clear. Dark from 4:32 PM.` when deciding what to do; `short` is the end of the
    /// day's own line: `46°F, dark from 4:32 PM.` Parts the server does not know are left out.
    public static func weather(_ sky: ContextResponse?, unit: TemperatureUnit, _ format: TimeFormat, short: Bool = false) -> String? {
        let degrees = sky?.weather.map { weather in
            "\(Int((unit == .fahrenheit ? weather.temperatureF : weather.temperatureC).rounded()))\(unit.label)"
        }
        let dark = sky?.daylight.map { "ark from \(clock($0.sunset, format))." }
        if short {
            guard let degrees else { return dark.map { "D" + $0 } }
            return dark.map { "\(degrees), d\($0)" } ?? "\(degrees)."
        }
        let condition = sky?.weather?.condition.lowercased() ?? ""
        let now = degrees.map { condition.isEmpty ? "\($0)." : "\($0) and \(condition)." }
        let parts = [now, dark.map { "D" + $0 }].compactMap { $0 }
        return parts.isEmpty ? nil : parts.joined(separator: " ")
    }

    /// Google Maps directions. Without `from` Google starts where the phone is, which is what
    /// somebody on the way wants, and keeps their position out of the link. Without `mode` it offers
    /// every way of travelling, a flight included.
    public static func directionsURL(to: MapPlace, mode: TravelMode?, from: MapPlace? = nil) -> URL? {
        func text(_ at: Coordinate) -> String { "\(at.lat),\(at.lng)" }
        var items = [URLQueryItem(name: "api", value: "1")]
        if let from {
            items.append(URLQueryItem(name: "origin", value: text(from.coordinate)))
            if let id = from.placeID { items.append(URLQueryItem(name: "origin_place_id", value: id)) }
        }
        items.append(URLQueryItem(name: "destination", value: text(to.coordinate)))
        if let id = to.placeID { items.append(URLQueryItem(name: "destination_place_id", value: id)) }
        if let mode { items.append(URLQueryItem(name: "travelmode", value: mode.googleMapsValue)) }
        var components = URLComponents(string: "https://www.google.com/maps/dir/")
        components?.queryItems = items
        return components?.url
    }

    /// The last day something works, by this phone's calendar: `2027-01-22T17:40:00Z` → `Jan 22`.
    public static func lastDay(_ instant: String, in timeZone: TimeZone = .autoupdatingCurrent) -> String {
        guard let moment = APIClient.parseISO8601(instant) else { return CalendarDay.monthDay(String(instant.prefix(10))) }
        return CalendarDay.monthDay(WallClock(date: moment, in: timeZone).dateKey)
    }

    /// True for the API's unnamed-fix fallback label (`"38.7118, -9.1300"`), for anything else
    /// that is just a pair of numbers, and for nothing at all.
    public static func isCoordinateLabel(_ label: String) -> Bool {
        if label.isEmpty { return true }
        let parts = label.split(separator: ",", omittingEmptySubsequences: false)
        guard parts.count == 2 else { return false }
        return parts.allSatisfy { Double($0.trimmingCharacters(in: .whitespaces)) != nil }
    }
}
