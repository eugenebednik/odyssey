import Foundation

/// Wall-clock time at the searched location — the API's `localTime` (`YYYY-MM-DDTHH:mm`, no
/// offset). Defaults to now on the clocks there and is user-adjustable via the time setter.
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
        let d = parts[0].split(separator: "-", omittingEmptySubsequences: false)
        let t = parts[1].split(separator: ":", omittingEmptySubsequences: false)
        guard d.count == 3, t.count == 2,
              d[0].count == 4, d[1].count == 2, d[2].count == 2, t[0].count == 2, t[1].count == 2,
              let y = Int(d[0]), let mo = Int(d[1]), let da = Int(d[2]), let h = Int(t[0]), let mi = Int(t[1]),
              (1...12).contains(mo), (0...23).contains(h), (0...59).contains(mi),
              (1...WallClock.daysIn(month: mo, year: y)).contains(da)
        else { return nil }
        self.init(year: y, month: mo, day: da, hour: h, minute: mi)
    }

    public var localTimeString: String {
        "\(dateKey)T\(clockText)"
    }

    /// `YYYY-MM-DD` — a change here means opening hours must be re-queried.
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
        Format.clock(minutes: minutesOfDay, format)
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

    static func daysIn(month: Int, year: Int) -> Int {
        switch month {
        case 2: return (year % 4 == 0 && year % 100 != 0) || year % 400 == 0 ? 29 : 28
        case 4, 6, 9, 11: return 30
        default: return 31
        }
    }
}
