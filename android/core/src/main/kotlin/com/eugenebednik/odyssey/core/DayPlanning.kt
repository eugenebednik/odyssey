package com.eugenebednik.odyssey.core

import java.time.Instant
import java.time.ZoneId

// What a planned day, a day sent as a link and a trip's day have in common: stops with "HH:mm"
// times on the wall clock of the place.

interface TimedStop {
    val arrive: String?
    val depart: String?
}

/** The person's own day, a trip's, or one sent as a link. */
interface TimedDay {
    /** Missing in a day sent by an app from before there was one. */
    val date: String?

    /** When it sets off. Missing in a link, whose date is that of its first stop. */
    val startTime: String?
    val stops: List<TimedStop>
}

object DayPlanning {
    /** Minutes after midnight of the day's own date. */
    data class Span(val arrive: Int, val depart: Int)

    /** A way between two stops as the server measured it. */
    data class Leg(val minutes: Int, val meters: Double)

    /**
     * The times as minutes after midnight of the day's own date. They only ever go forward from when it
     * sets off, so one that reads earlier than the one before it is past midnight.
     */
    fun timeline(day: TimedDay): List<Span> {
        var last = day.startTime?.let(HoursLogic::minutes) ?: 0
        fun after(hhmm: String?): Int {
            var at = hhmm?.let(HoursLogic::minutes) ?: return last
            while (at < last) at += 1440
            last = at
            return at
        }
        return day.stops.map { Span(arrive = after(it.arrive), depart = after(it.depart)) }
    }

    /** [now] as minutes after midnight of [date]: below 0 before that day, above 1440 after it. */
    fun minutesInto(date: String, now: WallClock): Int = WallClock.at(date).minutesTo(now)

    /**
     * The first stop whose end is still to come, by the clock at the place; before the day that is
     * the first one. Null = all of them are over. Stops without times are never over.
     */
    fun nextStopIndex(day: TimedDay, now: WallClock): Int? {
        val stops = day.stops
        if (stops.isEmpty()) return null
        val times = timeline(day)
        var at = minutesInto(day.date ?: now.dateKey, now)
        // A day without a date (an older app sent it) is today's. Then half past midnight is the
        // end of last night rather than the wait for tonight, when that end is the nearer of the two.
        val start = day.startTime?.let(HoursLogic::minutes) ?: times.first().arrive
        val end = times.last().depart
        if (day.date == null && end >= 1440 && at + 1440 - end < start - at) at += 1440
        return stops.indices.firstOrNull { stops[it].depart.isNullOrEmpty() || times[it].depart > at }
    }

    /**
     * Whether a sent day, or a trip's, is over: past its last stop, and past midnight. An evening that
     * ends at half past one is that day's until then. One without a date never is.
     */
    fun hasPassed(day: TimedDay, now: WallClock): Boolean {
        val date = day.date ?: return false
        return minutesInto(date, now) >= length(day)
    }

    /** The moment from which [hasPassed] is true. */
    fun endOf(day: TimedDay, zone: ZoneId): Instant? = day.date?.let { WallClock.at(it, length(day)).toInstant(zone) }

    /** Minutes after its own midnight. */
    private fun length(day: TimedDay): Int = maxOf(1440, timeline(day).lastOrNull()?.depart ?: 0)

    /**
     * The days a trip with this day on it can end on: from that day, or from today when it is over or there
     * is none, to a year from today.
     */
    fun lastDays(day: TimedDay?, now: WallClock): ClosedRange<String> {
        val first = day?.date?.takeUnless { hasPassed(day, now) } ?: now.dateKey
        return first..maxOf(first, CalendarDay.adding(365, now.dateKey))
    }

    /** More than a week before the day the group sees: planned as if there were no trip yet. */
    fun isLongBefore(mine: String, theirs: TripPlan?): Boolean = theirs?.date?.let { CalendarDay.adding(7, mine) < it } == true

    /** More than a week after the last day of the trip: planned as if there were none any more. */
    fun isLongAfter(mine: String, lastDay: String?): Boolean = lastDay?.let { CalendarDay.adding(7, it) < mine } == true

    /**
     * What a trip or a link keeps of a day: the stops and their times. Never where it starts,
     * which can be where somebody lives, and no route, which would show it.
     */
    fun sharedDay(plan: DayPlan, timeZone: String?) = TripPlan(
        date = plan.date,
        mode = plan.mode,
        timeZone = timeZone,
        startTime = plan.startTime,
        stops = plan.stops.map {
            TripStop(it.name.take(120), it.kind.take(80), it.location.lat, it.location.lng, it.arrive, it.depart)
        },
    )

    /** Whether the group sees this day already. */
    fun isSameDay(mine: DayPlan, theirs: TripPlan?): Boolean {
        if (theirs == null) return false
        // `date` and `mode` are missing in a plan sent by an app from before there were any.
        if ((theirs.date ?: mine.date) != mine.date || (theirs.mode ?: mine.mode) != mine.mode) return false
        if (theirs.stops.size != mine.stops.size) return false
        return mine.stops.zip(theirs.stops).all { (stop, other) ->
            other.name == stop.name.take(120) && other.arrive == stop.arrive && other.depart == stop.depart
        }
    }

    /** A picked place as a plan is asked for with it, for the day and time [at]. */
    fun stopRequest(venue: Venue, at: WallClock, dwellMinutes: Int? = null): PlanRequestStop {
        // The hours of the day being planned, which need not be the day that was searched for.
        val today = HoursLogic.windowsOn(venue.hours, at.dateKey)
        return PlanRequestStop(
            id = venue.id,
            name = venue.name.take(160),
            kind = venue.kind.take(80),
            lat = venue.location.lat,
            lng = venue.location.lng,
            hours = PlanStopHours(
                status = when (HoursLogic.status(venue.hours, at).kind) {
                    StatusKind.Open -> HoursStatus.Open
                    StatusKind.Soon -> HoursStatus.ClosingSoon
                    StatusKind.Later, StatusKind.Closed -> HoursStatus.Closed
                    StatusKind.Unknown -> HoursStatus.Unknown
                },
                // Shut on that day is shut, also for a place that is open around the clock on all others.
                alwaysOpen = venue.hours.alwaysOpen && today?.isEmpty() != true,
                today = today ?: emptyList(),
            ),
            dwellMinutes = dwellMinutes,
            address = venue.address?.take(240),
            knownFor = venue.knownFor?.take(160),
            tryThis = venue.tryThis.take(3),
        )
    }

    /** A day changed by hand comes back without notes: they are the ones from [before]. */
    fun withNotes(plan: DayPlan, before: DayPlan?): DayPlan {
        val notes = before?.stops?.associate { it.id to it.note } ?: emptyMap()
        return plan.copy(stops = plan.stops.map { it.copy(note = it.note.ifEmpty { notes[it.id] ?: "" }) })
    }

    /** The way between two stops, in this direction or the other. Null = the start. */
    fun legBetween(plan: DayPlan, from: String?, to: String?): Leg? {
        val order = listOf(null) + plan.stops.map { it.id } + listOf(null)
        val index = (0..plan.stops.size).firstOrNull { i ->
            (order[i] == from && order[i + 1] == to) || (order[i] == to && order[i + 1] == from)
        } ?: return null
        val stop = plan.stops.getOrNull(index) ?: return Leg(plan.returnLeg.travelMinutes, plan.returnLeg.distanceMeters)
        return Leg(stop.travelMinutes, stop.distanceMeters)
    }
}
