import type { PlanResponse, PlanStopRequest, TravelMode, TripPlan, Venue } from '~/types/api'
import { statusOf, windowsOn } from '~/utils/hours'
import { addDays, datePart, dayNumber, hhmmToMinutes, minutesOfDay, type LocalTime } from '~/utils/time'

// What a planned day, a day sent as a link and a trip's day have in common: stops with "HH:mm" times
// on the wall clock of the place.

interface Timed {
  arrive?: string | null
  depart?: string | null
}

interface TimedDay {
  date?: string | null
  /** When it sets off. */
  startTime?: string | null
  stops: readonly Timed[]
}

/**
 * The times as minutes after midnight of the day's own date. They only ever go forward from when the
 * day sets off, so one that reads earlier than the one before it is past midnight.
 */
export function timeline({ startTime, stops }: Omit<TimedDay, 'date'>): { arrive: number; depart: number }[] {
  let last = startTime ? hhmmToMinutes(startTime) : 0
  const after = (hhmm: string | null | undefined) => {
    if (!hhmm) return last
    let at = hhmmToMinutes(hhmm)
    while (at < last) at += 1440
    return (last = at)
  }
  return stops.map((stop) => ({ arrive: after(stop.arrive), depart: after(stop.depart) }))
}

/** `now` as minutes after midnight of `date`: below 0 before that day, above 1440 after it. */
export function minutesInto(date: string, now: LocalTime): number {
  return (dayNumber(datePart(now)) - dayNumber(date)) * 1440 + minutesOfDay(now)
}

/**
 * The first stop whose end is still to come, by the clock at the place; before the day that is the
 * first one. Null = all of them are over. Stops without times are never over.
 */
export function nextStopIndex(day: TimedDay, now: LocalTime): number | null {
  if (day.stops.length === 0) return null
  const times = timeline(day)
  let at = minutesInto(day.date ?? datePart(now), now)
  // A day without a date (an older app sent it) is today's. Then half past midnight is the end of last
  // night rather than the wait for tonight, when that end is the nearer of the two.
  const start = day.startTime ? hhmmToMinutes(day.startTime) : times[0]!.arrive
  const end = times.at(-1)!.depart
  if (!day.date && end >= 1440 && at + 1440 - end < start - at) at += 1440
  const next = day.stops.findIndex((stop, i) => !stop.depart || times[i]!.depart > at)
  return next < 0 ? null : next
}

/**
 * Whether a trip's day is over: past its last stop, and past midnight. An evening that ends at half
 * past one is that day's until then. One without a date never is.
 */
export function dayHasPassed(day: TimedDay, now: LocalTime): boolean {
  return !!day.date && minutesInto(day.date, now) >= Math.max(1440, timeline(day).at(-1)?.depart ?? 0)
}

/** The server takes no last day further ahead than this. */
const LONGEST_TRIP_DAYS = 365

/**
 * The days a trip with this day on it can end on: from that day, or from today when it is over or
 * there is none, to a year from today.
 */
export function lastDays(day: TimedDay | null, now: LocalTime): { first: string; until: string } {
  const today = datePart(now)
  const first = day?.date && !dayHasPassed(day, now) ? day.date : today
  const until = addDays(today, LONGEST_TRIP_DAYS)
  return { first, until: first > until ? first : until }
}

/** More than a week before the day the group sees, or after the last day of the trip: planned as if there were no trip. */
export const isFarFrom = (mine: string, { plan, lastDay }: { plan: TripPlan | null; lastDay: string | null }) =>
  (!!plan?.date && addDays(mine, 7) < plan.date) || (lastDay !== null && addDays(lastDay, 7) < mine)

/**
 * What a trip or a link keeps of a day: the stops and their times. Never where it starts, which can
 * be where somebody lives, and no route, which would show it.
 *
 * Spelled out rather than handing over the plan as it arrives: the planner's stops carry their
 * coordinates under `location`, and the shape kept has them at the top level.
 */
export function sharedDayFrom(response: PlanResponse, timeZone: string | null): TripPlan {
  return {
    date: response.date,
    mode: response.mode,
    timeZone,
    startTime: response.startTime,
    stops: response.stops.map((stop) => ({
      name: stop.name.slice(0, 120),
      kind: stop.kind.slice(0, 80),
      lat: stop.location.lat,
      lng: stop.location.lng,
      // Carried so a member arriving late can be sent to the stop the group is at now rather
      // than to the start of a day that is half over.
      arrive: stop.arrive,
      depart: stop.depart,
    })),
  }
}

/** Whether the group sees this day already. */
export function isSameDay(mine: { date: string; mode: TravelMode; stops: readonly { name: string; arrive?: string | null; depart?: string | null }[] }, theirs: TripPlan | null): boolean {
  if (theirs === null) return false
  // `date` and `mode` are missing in a plan sent by an app from before there were any.
  if ((theirs.date ?? mine.date) !== mine.date || (theirs.mode ?? mine.mode) !== mine.mode || theirs.stops.length !== mine.stops.length) return false
  return mine.stops.every((stop, i) => {
    const other = theirs.stops[i]!
    return other.name === stop.name.slice(0, 120) && other.arrive === stop.arrive && other.depart === stop.depart
  })
}

/** A picked place as a plan is asked for with it, for the day and time `at`. */
export function stopRequest(venue: Venue, at: LocalTime, dwellMinutes?: number): PlanStopRequest {
  const date = datePart(at)
  const { kind } = statusOf(venue, date, minutesOfDay(at))
  return {
    id: venue.id, name: venue.name.slice(0, 160), kind: venue.kind.slice(0, 80), lat: venue.location.lat, lng: venue.location.lng,
    // The hours of the day being planned, which need not be the day that was searched for.
    hours: {
      status: kind === 'later' ? 'closed' : kind === 'soon' ? 'closing_soon' : kind,
      alwaysOpen: venue.hours.alwaysOpen,
      today: windowsOn(venue.hours, date) ?? [],
    },
    ...(dwellMinutes === undefined ? {} : { dwellMinutes }),
    address: venue.address?.slice(0, 240) ?? null,
    knownFor: venue.knownFor?.slice(0, 160) ?? null,
    tryThis: venue.tryThis.slice(0, 3),
  }
}

/** A day changed by hand comes back without notes: they are the ones from before. */
export function withNotes(response: PlanResponse, before?: PlanResponse): PlanResponse {
  const notes = new Map(before?.stops.map((stop) => [stop.id, stop.note]))
  return { ...response, stops: response.stops.map((stop) => ({ ...stop, note: stop.note || notes.get(stop.id) || '' })) }
}

/** The way between two stops as the server measured it, in this direction or the other. Null = the start. */
export function legBetween(response: PlanResponse, from: string | null, to: string | null): { minutes: number; meters: number } | null {
  const order: (string | null)[] = [null, ...response.stops.map((stop) => stop.id), null]
  const legs = [...response.stops, response.returnLeg]
  const index = legs.findIndex((_, i) => (order[i] === from && order[i + 1] === to) || (order[i] === to && order[i + 1] === from))
  return index < 0 ? null : { minutes: legs[index]!.travelMinutes, meters: legs[index]!.distanceMeters }
}
