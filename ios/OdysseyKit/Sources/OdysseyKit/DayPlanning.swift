import Foundation

// What a planned day, a day sent as a link and a trip's day have in common: stops with "HH:mm" times
// on the wall clock of the place.

public protocol TimedStop {
    /// `HH:mm`
    var starts: String? { get }
    var ends: String? { get }
}

extension PlanStop: TimedStop {
    public var starts: String? { arrive }
    public var ends: String? { depart }
}

public protocol TimedDay {
    associatedtype Stop: TimedStop
    /// Missing in a day sent by an app from before there was one.
    var on: String? { get }
    /// `HH:mm`. Missing in a link, whose date is that of its first stop.
    var setsOff: String? { get }
    var stops: [Stop] { get }
}

extension DayPlan: TimedDay {
    public var on: String? { date }
    public var setsOff: String? { startTime }
}

extension TripPlan: TimedDay {
    public var on: String? { date }
    public var setsOff: String? { startTime }
}

public enum DayPlanning {
    /// The times as minutes after midnight of the day's own date. They only ever go forward from when
    /// it sets off, so one that reads earlier than the one before it is past midnight.
    public static func timeline(_ day: some TimedDay) -> [(arrive: Int, depart: Int)] {
        var last = day.setsOff.flatMap(HoursLogic.minutes) ?? 0
        func after(_ hhmm: String?) -> Int {
            guard let hhmm, var at = HoursLogic.minutes(hhmm) else { return last }
            while at < last { at += 1440 }
            last = at
            return at
        }
        return day.stops.map { (after($0.starts), after($0.ends)) }
    }

    /// `now` as minutes after midnight of `date`: below 0 before that day, above 1440 after it.
    public static func minutes(into date: String, at now: WallClock) -> Int {
        (CalendarDay.number(now.dateKey) - CalendarDay.number(date)) * 1440 + now.minutesOfDay
    }

    /// The first stop whose end is still to come, by the clock at the place; before the day that
    /// is the first one. Nil = all of them are over. Stops without times are never over.
    public static func nextStopIndex(_ day: some TimedDay, at now: WallClock) -> Int? {
        let times = timeline(day)
        guard let first = times.first?.arrive, let end = times.last?.depart else { return nil }
        var at = minutes(into: day.on ?? now.dateKey, at: now)
        // A day without a date (an older app sent it) is today's. Then half past midnight is the
        // end of last night rather than the wait for tonight, when that end is the nearer of the two.
        let start = day.setsOff.flatMap(HoursLogic.minutes) ?? first
        if day.on == nil, end >= 1440, at + 1440 - end < start - at { at += 1440 }
        return times.indices.first { day.stops[$0].ends == nil || times[$0].depart > at }
    }

    /// The day has passed, by the clock at the place. An evening goes on past midnight until its last
    /// stop is over. One without a date never has.
    public static func hasPassed(_ day: some TimedDay, at now: WallClock) -> Bool {
        guard let date = day.on else { return false }
        return minutes(into: date, at: now) >= max(1440, timeline(day).last?.depart ?? 0)
    }

    /// The days a trip with this day on it can end on: from that day, or from today when it is over or
    /// there is none, to a year from today.
    public static func lastDays(_ day: TripPlan?, at now: WallClock) -> ClosedRange<String> {
        let first = day.flatMap { hasPassed($0, at: now) ? nil : $0.date } ?? now.dateKey
        return first...max(first, CalendarDay.adding(365, to: now.dateKey))
    }

    /// More than a week before the day the group sees, or after the last day of the trip: planned as if
    /// there were no trip.
    public static func isApart(_ mine: String, from theirs: TripPlan?, until lastDay: String?) -> Bool {
        if let date = theirs?.date, CalendarDay.adding(7, to: mine) < date { return true }
        return lastDay.map { CalendarDay.adding(7, to: $0) < mine } ?? false
    }

    /// Whether the group sees this day already.
    public static func isSame(_ mine: DayPlan, as theirs: TripPlan?) -> Bool {
        guard let theirs else { return false }
        // `date` and `mode` are missing in a plan sent by an app from before there were any.
        guard (theirs.date ?? mine.date) == mine.date, (theirs.mode ?? mine.mode) == mine.mode, theirs.stops.count == mine.stops.count
        else { return false }
        return zip(mine.stops, theirs.stops).allSatisfy { stop, other in
            other.name == String(stop.name.prefix(120)) && other.arrive == stop.arrive && other.depart == stop.depart
        }
    }

    /// A day changed by hand comes back without notes: they are the ones from before.
    public static func withNotes(_ plan: DayPlan, from before: DayPlan?) -> DayPlan {
        var plan = plan
        for index in plan.stops.indices where plan.stops[index].note.isEmpty {
            plan.stops[index].note = before?.stops.first { $0.id == plan.stops[index].id }?.note ?? ""
        }
        return plan
    }

    /// The way between two stops as the server measured it, in this direction or the other.
    /// Nil as an id = the start.
    public static func leg(in plan: DayPlan, from: String?, to: String?) -> (minutes: Int, meters: Double)? {
        let order: [String?] = [nil] + plan.stops.map(\.id) + [nil]
        let legs = plan.stops.map { ($0.travelMinutes, $0.distanceMeters) } + [(plan.returnLeg.travelMinutes, plan.returnLeg.distanceMeters)]
        guard let index = legs.indices.first(where: {
            (order[$0] == from && order[$0 + 1] == to) || (order[$0] == to && order[$0 + 1] == from)
        }) else { return nil }
        return (legs[index].0, legs[index].1)
    }
}
