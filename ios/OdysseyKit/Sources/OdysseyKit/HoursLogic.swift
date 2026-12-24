import Foundation

/// `soon` is open too. `later` opens on that day, but not yet. `closed` is over for that day, so
/// there is nothing to add; `unknown` is not closed: many parks have no hours at all.
public enum StatusKind: String, Sendable, Equatable {
    case open, soon, later, closed, unknown
}

public struct PlaceStatus: Sendable, Equatable {
    public var kind: StatusKind
    /// The day it is about, `YYYY-MM-DD`.
    public var date: String
    /// `HH:mm`, for `later`.
    public var opens: String?
    /// `HH:mm`: when it closes or, for `closed`, since when it is. Nil = not today and not tomorrow,
    /// or closed all day.
    public var closes: String?
    /// Open around the clock on every day that is known, not only today and tomorrow.
    public var neverCloses: Bool

    public init(kind: StatusKind, date: String, opens: String? = nil, closes: String? = nil, neverCloses: Bool = false) {
        self.kind = kind
        self.date = date
        self.opens = opens
        self.closes = closes
        self.neverCloses = neverCloses
    }

    /// `today` is the date at the place now: "Closed today" is not for another day.
    public func text(today: String, _ format: TimeFormat) -> String {
        let closes = closes.map { Format.clock($0, format) }
        switch kind {
        case .open: return closes.map { "Open until \($0)" } ?? (neverCloses ? "Open 24 hours" : "Open past midnight")
        case .soon: return "Closes soon, at \(closes ?? "")"
        case .later: return "Opens at \(opens.map { Format.clock($0, format) } ?? ""), closes \(closes ?? "")"
        case .closed:
            if let closes { return "Closed since \(closes)" }
            return date == today ? "Closed today" : "Closed on \(CalendarDay.weekdayName(date))"
        case .unknown: return "Hours unknown"
        }
    }
}

/// Whether a place is open is worked out on the device from the hours in the answer, so another
/// day or time asks the server nothing.
public enum HoursLogic {
    /// Closes within this many minutes: "Closes soon".
    public static let closingSoonMinutes = 90
    /// A window from midnight to before this is the night before, not a morning of its own.
    private static let earlyMorning = 6 * 60
    static let minutesPerDay = 24 * 60

    private struct Span {
        var open: Int
        var close: Int
    }

    /// `HH:mm` → minutes since midnight. Accepts `24:00`.
    public static func minutes(_ text: String) -> Int? {
        let parts = text.split(separator: ":", omittingEmptySubsequences: false)
        guard parts.count == 2, parts.allSatisfy({ $0.count == 2 && $0.utf8.allSatisfy { (48...57).contains($0) } }),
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

    /// Windows as minutes of their day; a close at or before the open rolls past midnight.
    /// Malformed ones are dropped.
    private static func spans(_ windows: [HoursWindow]) -> [Span] {
        windows.compactMap { window -> Span? in
            guard let open = minutes(window.open), let close = minutes(window.close) else { return nil }
            return Span(open: open, close: close <= open ? close + minutesPerDay : close)
        }
        .sorted { $0.open < $1.open }
    }

    /// The windows of a date: that date itself, else its weekday in an ordinary week, else nil =
    /// unknown.
    public static func windows(_ hours: Hours, on date: String) -> [HoursWindow]? {
        hours.week?.first { $0.date == date }?.windows
            ?? hours.usual?.first { $0.weekday == CalendarDay.weekday(of: date) }?.windows
    }

    /// The day before, from the same list as the day itself: a holiday beats the ordinary week.
    private static func dayBefore(_ hours: Hours, _ date: String) -> [HoursWindow] {
        let other = CalendarDay.adding(-1, to: date)
        if let week = hours.week, week.contains(where: { $0.date == date }) {
            return week.first { $0.date == other }?.windows ?? []
        }
        return windows(hours, on: other) ?? []
    }

    /// Said of all the days that can be asked about next, so it has to be true of each of them.
    private static func neverCloses(_ hours: Hours) -> Bool {
        let known = (hours.week ?? []).map(\.windows) + (hours.usual ?? []).map(\.windows)
        return known.isEmpty ? hours.alwaysOpen : known.allSatisfy { spans($0).contains { $0.open == 0 && $0.close >= minutesPerDay } }
    }

    /// Whether a place is open on `date` at `minutes` after midnight, by the clock at the place.
    public static func status(_ hours: Hours, on date: String, at minutes: Int) -> PlaceStatus {
        func status(_ kind: StatusKind, opens: Int? = nil, closes: Int? = nil) -> PlaceStatus {
            // A midnight close is the end of this day, "24:00", not the beginning of it.
            PlaceStatus(kind: kind, date: date, opens: opens.map(clockText), closes: closes.map(clockText))
        }

        let open = PlaceStatus(kind: .open, date: date, neverCloses: neverCloses(hours))
        // The date's own hours come first: a place that never closes can be shut on a holiday.
        guard let windows = windows(hours, on: date) else { return hours.alwaysOpen ? open : status(.unknown) }
        if open.neverCloses { return open }

        // The night before can still be going on: a bar that closes at 2 is open at 1.
        let lastNight = spans(dayBefore(hours, date))
            .map { Span(open: $0.open - minutesPerDay, close: $0.close - minutesPerDay) }
            .filter { $0.close > 0 }
        let all = lastNight + spans(windows)

        if let current = all.filter({ minutes >= $0.open && minutes < $0.close }).max(by: { $0.close < $1.close }) {
            var close = current.close
            // Midnight is not the end where the next day begins open. After the last dated day that is
            // the ordinary week's.
            let tomorrow = HoursLogic.windows(hours, on: CalendarDay.adding(1, to: date)) ?? []
            if close == minutesPerDay, let goesOn = spans(tomorrow).first(where: { $0.open == 0 }) {
                close += goesOn.close
            }
            if close >= 2 * minutesPerDay { return open }
            return status(close - minutes <= closingSoonMinutes ? .soon : .open, closes: close)
        }

        if let next = all.filter({ $0.open > minutes }).min(by: { $0.open < $1.open }) {
            return status(.later, opens: next.open, closes: next.close)
        }
        // The end of last night is not when a place that stays shut today closed.
        return status(.closed, closes: all.filter { $0.open > 0 || $0.close > earlyMorning }.map(\.close).max())
    }

    public static func status(_ hours: Hours, at time: WallClock) -> PlaceStatus {
        status(hours, on: time.dateKey, at: time.minutesOfDay)
    }

    /// What can be visited comes first, in the server's own order; "unknown" is a maybe, so it
    /// goes above "closed" only.
    private static func rank(_ kind: StatusKind) -> Int {
        switch kind {
        case .open, .soon: return 0
        case .later: return 1
        case .unknown: return 2
        case .closed: return 3
        }
    }

    public static func sorted(_ venues: [Venue], at time: WallClock) -> [Venue] {
        venues.enumerated()
            .map { (offset: $0.offset, rank: rank(status($0.element.hours, at: time).kind), venue: $0.element) }
            .sorted { ($0.rank, $0.offset) < ($1.rank, $1.offset) }
            .map(\.venue)
    }
}
