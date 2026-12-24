package com.eugenebednik.odyssey.core

// What a planned day, a day sent as a link and a trip's day have in common: stops with "HH:mm"
// times on the wall clock of the place.

interface TimedStop {
    val arrive: String?
    val depart: String?
}

object DayPlanning {
    /** Minutes after midnight of the day's own date. */
    data class Span(val arrive: Int, val depart: Int)

    /** A way between two stops as the server measured it. */
    data class Leg(val minutes: Int, val meters: Double)

    /**
     * The times as minutes after midnight of the day's own date. They only ever go forward, so
     * one that reads earlier than the one before it is past midnight.
     */
    fun timeline(stops: List<TimedStop>): List<Span> {
        var last = 0
        fun after(hhmm: String?): Int {
            var at = hhmm?.let(HoursLogic::minutes) ?: return last
            while (at < last) at += 1440
            last = at
            return at
        }
        return stops.map { Span(arrive = after(it.arrive), depart = after(it.depart)) }
    }

    /** [now] as minutes after midnight of [date]: below 0 before that day, above 1440 after it. */
    fun minutesInto(date: String, now: WallClock): Int = WallClock.at(date).minutesTo(now)

    /**
     * The first stop whose end is still to come, by the clock at the place; before the day that is
     * the first one. Null = all of them are over. Stops without times are never over.
     */
    fun nextStopIndex(date: String?, stops: List<TimedStop>, now: WallClock): Int? {
        if (stops.isEmpty()) return null
        val times = timeline(stops)
        var at = minutesInto(date ?: now.dateKey, now)
        // A day without a date (an older app sent it) is today's. Then half past midnight is the
        // end of last night rather than the wait for tonight, when that end is the nearer of the two.
        val end = times.last().depart
        if (date == null && end >= 1440 && at + 1440 - end < times.first().arrive - at) at += 1440
        return stops.indices.firstOrNull { stops[it].depart.isNullOrEmpty() || times[it].depart > at }
    }

    /**
     * Whether a sent day, or a trip's, is over: past its last stop, and past midnight. An evening that
     * ends at half past one is that day's until then.
     */
    fun hasPassed(date: String, stops: List<TimedStop>, now: WallClock): Boolean =
        minutesInto(date, now) >= maxOf(1440, timeline(stops).lastOrNull()?.depart ?: 0)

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
