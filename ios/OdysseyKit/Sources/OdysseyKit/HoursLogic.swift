import Foundation

/// Status derived on-device from `hours.today`, so moving the time setter updates every row
/// and pin without another API call. Strings match the design prototype exactly.
public struct DerivedHours: Sendable, Equatable {
    public var status: HoursStatus
    public var statusText: String
    /// e.g. `10:00–18:00`, `Open 24h`, or empty when unknown / closed all day.
    public var hoursText: String

    public init(status: HoursStatus, statusText: String, hoursText: String) {
        self.status = status
        self.statusText = statusText
        self.hoursText = hoursText
    }

    /// Closed venues get the grey pin / dot treatment.
    public var isClosed: Bool { status == .closed }
}

/// One accent segment of the 3px hours bar, in percent of the track.
public struct HoursBarSegment: Sendable, Equatable {
    public var start: Double
    public var width: Double

    public init(start: Double, width: Double) {
        self.start = start
        self.width = width
    }
}

public enum HoursLogic {
    public static let closingSoonMinutes = 90
    /// The hours bar spans 08:00–24:00, as in the prototype.
    public static let barStartMinutes = 8 * 60
    public static let barEndMinutes = 24 * 60

    static let minutesPerDay = 24 * 60

    /// `HH:mm` → minutes since midnight. Accepts `24:00`.
    public static func minutes(_ text: String) -> Int? {
        let parts = text.split(separator: ":", omittingEmptySubsequences: false)
        guard parts.count == 2, parts[0].count == 2, parts[1].count == 2,
              let h = Int(parts[0]), let m = Int(parts[1]),
              (0...24).contains(h), (0...59).contains(m), h < 24 || m == 0
        else { return nil }
        return h * 60 + m
    }

    /// Minutes → `HH:mm`; 1440 renders as `24:00`, anything later wraps past midnight.
    public static func clockText(_ minutes: Int) -> String {
        if minutes == minutesPerDay { return "24:00" }
        let m = ((minutes % minutesPerDay) + minutesPerDay) % minutesPerDay
        return String(format: "%02d:%02d", m / 60, m % 60)
    }

    /// Today's windows as `(open, close)` minutes, close extended past 1440 for after-midnight
    /// closes, sorted by opening time. Malformed windows are dropped.
    static func windows(_ hours: Hours) -> [(open: Int, close: Int)] {
        hours.today.compactMap { window -> (open: Int, close: Int)? in
            guard let open = minutes(window.open), var close = minutes(window.close) else { return nil }
            if close <= open { close += minutesPerDay }
            return (open, close)
        }
        .sorted { $0.open < $1.open }
    }

    public static func derive(_ hours: Hours, at minutesOfDay: Int, timeFormat: TimeFormat = .h24) -> DerivedHours {
        func clockText(_ minutes: Int) -> String { Format.clock(minutes: minutes, timeFormat) }

        if hours.alwaysOpen {
            return DerivedHours(status: .open, statusText: "Always open", hoursText: "Open 24h")
        }
        let windows = windows(hours)
        if windows.isEmpty {
            // No usable windows: either genuinely unknown, or closed all day.
            if hours.status == .unknown {
                return DerivedHours(status: .unknown, statusText: "Hours unknown", hoursText: "")
            }
            return DerivedHours(status: .closed, statusText: "Closed for today", hoursText: "")
        }

        let text = windows.map { "\(clockText($0.open))–\(clockText($0.close))" }.joined(separator: ", ")

        // `now + 1440` also matches the tail of an after-midnight window (01:00 inside
        // 18:00–02:00), assuming last night's schedule equals tonight's.
        for window in windows {
            for now in [minutesOfDay, minutesOfDay + minutesPerDay] where now >= window.open && now < window.close {
                let remaining = window.close - now
                let closes = clockText(window.close)
                if remaining <= closingSoonMinutes {
                    return DerivedHours(status: .closingSoon, statusText: "Closing soon · \(closes)", hoursText: text)
                }
                return DerivedHours(status: .open, statusText: "Open until \(closes)", hoursText: text)
            }
        }

        if let next = windows.first(where: { $0.open > minutesOfDay }) {
            return DerivedHours(status: .closed, statusText: "Opens \(clockText(next.open))", hoursText: text)
        }
        return DerivedHours(status: .closed, statusText: "Closed for today", hoursText: text)
    }

    public static func derive(_ hours: Hours, at time: WallClock, timeFormat: TimeFormat = .h24) -> DerivedHours {
        derive(hours, at: time.minutesOfDay, timeFormat: timeFormat)
    }

    /// Accent segments for the hours bar, clipped to the 08:00–24:00 scale.
    public static func barSegments(_ hours: Hours) -> [HoursBarSegment] {
        if hours.alwaysOpen { return [HoursBarSegment(start: 0, width: 100)] }
        let span = Double(barEndMinutes - barStartMinutes)
        return windows(hours).compactMap { window in
            let start = max(window.open, barStartMinutes)
            let end = min(window.close, barEndMinutes)
            guard end > start else { return nil }
            return HoursBarSegment(
                start: Double(start - barStartMinutes) / span * 100,
                width: Double(end - start) / span * 100
            )
        }
    }

    /// Position of the 1px "now" marker in percent of the track, clamped to the scale.
    public static func nowMarker(at minutesOfDay: Int) -> Double {
        let span = Double(barEndMinutes - barStartMinutes)
        return min(100, max(0, Double(minutesOfDay - barStartMinutes) / span * 100))
    }
}
