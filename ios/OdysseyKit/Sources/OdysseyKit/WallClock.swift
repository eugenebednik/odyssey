import Foundation

/// Wall-clock time at the searched location — the API's `localTime` (`YYYY-MM-DDTHH:mm`, no
/// offset). "Now" is now on the clocks there; the person can choose another one.
public struct WallClock: Hashable, Sendable, Comparable {
    public var year: Int
    public var month: Int
    public var day: Int
    public var hour: Int
    public var minute: Int

    public init(year: Int, month: Int, day: Int, hour: Int, minute: Int) {
        self.year = year
        self.month = month
        self.day = day
        self.hour = hour
        self.minute = minute
    }

    /// What a clock in `timeZone` reads at a moment.
    public init(date: Date, in timeZone: TimeZone = .current) {
        let c = Self.calendar(in: timeZone).dateComponents([.year, .month, .day, .hour, .minute], from: date)
        self.init(year: c.year ?? 1970, month: c.month ?? 1, day: c.day ?? 1, hour: c.hour ?? 0, minute: c.minute ?? 0)
    }

    /// Parses `YYYY-MM-DDTHH:mm`; rejects out-of-range fields and impossible dates.
    public init?(string: String) {
        let parts = string.split(separator: "T", omittingEmptySubsequences: false)
        guard parts.count == 2 else { return nil }
        let t = parts[1].split(separator: ":", omittingEmptySubsequences: false)
        guard let day = CalendarDay.fields(String(parts[0])),
              t.count == 2, t.allSatisfy({ $0.count == 2 && $0.allSatisfy(\.isNumber) }),
              let h = Int(t[0]), let mi = Int(t[1]), (0...23).contains(h), (0...59).contains(mi)
        else { return nil }
        self.init(year: day.year, month: day.month, day: day.day, hour: h, minute: mi)
    }

    /// `minutes` after midnight of a `YYYY-MM-DD`.
    public init(dateKey: String, minutes: Int) {
        let date = CalendarDay.fields(CalendarDay.adding(0, to: dateKey)) ?? (1970, 1, 1)
        self.init(year: date.year, month: date.month, day: date.day, hour: minutes / 60, minute: minutes % 60)
    }

    public var localTimeString: String {
        "\(dateKey)T\(clockText)"
    }

    /// `YYYY-MM-DD`
    public var dateKey: String {
        String(format: "%04d-%02d-%02d", year, month, day)
    }

    /// `HH:mm`
    public var clockText: String {
        String(format: "%02d:%02d", hour, minute)
    }

    public var minutesOfDay: Int { hour * 60 + minute }

    /// For display: `14:20` or `2:20 PM`.
    public func clockText(_ format: TimeFormat) -> String {
        Format.clock(clockText, format)
    }

    /// Minutes on the wall clock from this time to another; below 0 when `other` is earlier.
    public func minutes(to other: WallClock) -> Int {
        (CalendarDay.number(other.dateKey) - CalendarDay.number(dateKey)) * 1440 + other.minutesOfDay - minutesOfDay
    }

    /// The moment a clock in `timeZone` reads this.
    public func date(in timeZone: TimeZone = .current) -> Date? {
        Self.calendar(in: timeZone).date(from: DateComponents(year: year, month: month, day: day, hour: hour, minute: minute))
    }

    /// Always Gregorian, the only calendar the API knows: a phone set to the Buddhist one would
    /// send the year 2569.
    private static func calendar(in timeZone: TimeZone) -> Calendar {
        var calendar = Calendar(identifier: .gregorian)
        calendar.timeZone = timeZone
        return calendar
    }

    public static func < (lhs: WallClock, rhs: WallClock) -> Bool {
        (lhs.year, lhs.month, lhs.day, lhs.hour, lhs.minute) < (rhs.year, rhs.month, rhs.day, rhs.hour, rhs.minute)
    }

    // MARK: The choices behind "When", all by the clock at the place

    /// "This evening": 6 PM; from 5 PM on it means 8:30 PM; from 8 PM on there is none left.
    public var thisEvening: WallClock? {
        guard minutesOfDay < 20 * 60 else { return nil }
        return WallClock(dateKey: dateKey, minutes: minutesOfDay < 17 * 60 ? 18 * 60 : 20 * 60 + 30)
    }

    public var tomorrowMorning: WallClock {
        WallClock(dateKey: CalendarDay.adding(1, to: dateKey), minutes: 10 * 60)
    }

    /// Where the fields of "Another day or time" start.
    public var anotherTime: WallClock {
        WallClock(dateKey: CalendarDay.adding(1, to: dateKey), minutes: 11 * 60)
    }

    /// Over already, so there is nothing to look for then. This very minute is not.
    public func hasPassed(at now: WallClock) -> Bool {
        self < now
    }
}

/// Written the way the API writes it, on this device too.
extension WallClock: Codable {
    public init(from decoder: Decoder) throws {
        let container = try decoder.singleValueContainer()
        guard let time = WallClock(string: try container.decode(String.self)) else {
            throw DecodingError.dataCorruptedError(in: container, debugDescription: "Not a local time")
        }
        self = time
    }

    public func encode(to encoder: Encoder) throws {
        var container = encoder.singleValueContainer()
        try container.encode(localTimeString)
    }
}

/// Dates as the API writes them, `YYYY-MM-DD`, counted as calendar days and never as 24 hours of
/// a clock: on the two nights a year the clocks change, a day is 23 or 25 hours long.
public enum CalendarDay {
    private static let weekdays = ["Monday", "Tuesday", "Wednesday", "Thursday", "Friday", "Saturday", "Sunday"]
    private static let months = ["Jan", "Feb", "Mar", "Apr", "May", "Jun", "Jul", "Aug", "Sep", "Oct", "Nov", "Dec"]

    static func fields(_ date: String) -> (year: Int, month: Int, day: Int)? {
        let parts = date.split(separator: "-", omittingEmptySubsequences: false)
        guard parts.count == 3, parts[0].count == 4, parts[1].count == 2, parts[2].count == 2,
              parts.allSatisfy({ $0.utf8.allSatisfy { (48...57).contains($0) } }),
              let y = Int(parts[0]), let m = Int(parts[1]), let d = Int(parts[2]),
              (1...12).contains(m), (1...daysIn(month: m, year: y)).contains(d)
        else { return nil }
        return (y, m, d)
    }

    static func daysIn(month: Int, year: Int) -> Int {
        switch month {
        case 2: return (year % 4 == 0 && year % 100 != 0) || year % 400 == 0 ? 29 : 28
        case 4, 6, 9, 11: return 30
        default: return 31
        }
    }

    /// Days since 1970-01-01, so that dates can be counted on from. (Howard Hinnant's
    /// days_from_civil.) 0 for what is no date.
    public static func number(_ date: String) -> Int {
        guard let (year, month, day) = fields(date) else { return 0 }
        let y = month <= 2 ? year - 1 : year
        let era = (y >= 0 ? y : y - 399) / 400
        let yearOfEra = y - era * 400
        let dayOfYear = (153 * (month + (month > 2 ? -3 : 9)) + 2) / 5 + day - 1
        return era * 146_097 + yearOfEra * 365 + yearOfEra / 4 - yearOfEra / 100 + dayOfYear - 719_468
    }

    public static func adding(_ days: Int, to date: String) -> String {
        let z = number(date) + days + 719_468
        let era = (z >= 0 ? z : z - 146_096) / 146_097
        let dayOfEra = z - era * 146_097
        let yearOfEra = (dayOfEra - dayOfEra / 1_460 + dayOfEra / 36_524 - dayOfEra / 146_096) / 365
        let dayOfYear = dayOfEra - (365 * yearOfEra + yearOfEra / 4 - yearOfEra / 100)
        let shifted = (5 * dayOfYear + 2) / 153
        let month = shifted + (shifted < 10 ? 3 : -9)
        return String(format: "%04d-%02d-%02d", yearOfEra + era * 400 + (month <= 2 ? 1 : 0), month, dayOfYear - (153 * shifted + 2) / 5 + 1)
    }

    /// 1 = Monday to 7 = Sunday, as in the API's `usual` hours.
    public static func weekday(of date: String) -> Int {
        ((number(date) + 3) % 7 + 7) % 7 + 1 // 1970-01-01 was a Thursday
    }

    /// "Wednesday"
    public static func weekdayName(_ date: String) -> String {
        weekdays[weekday(of: date) - 1]
    }

    /// "Dec 23"
    public static func monthDay(_ date: String) -> String {
        guard let (_, month, day) = fields(date) else { return date }
        return "\(months[month - 1]) \(day)"
    }

    /// "Wed, Dec 23"
    public static func text(_ date: String) -> String {
        fields(date) == nil ? date : "\(weekdayName(date).prefix(3)), \(monthDay(date))"
    }
}
