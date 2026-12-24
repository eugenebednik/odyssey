import type { HoursWindow, Venue, VenueHours } from '~/types/api'
import {
  addDays, datePart, formatClock, hhmmToMinutes, minutesOfDay, minutesToHhmm, weekdayName, weekdayOf, type LocalTime, type TimeFormat,
} from './time'

/** Closes within this many minutes: "Closes soon". */
export const CLOSING_SOON_MINUTES = 90
/** A window from midnight to before this is the night before, not a morning of its own. */
const EARLY_MORNING = 6 * 60

/**
 * `soon` is open too. `later` opens on that day, but not yet. `closed` is over for that day, so
 * there is nothing to add; `unknown` is not closed: many parks have no hours at all.
 */
export type StatusKind = 'open' | 'soon' | 'later' | 'closed' | 'unknown'

export interface PlaceStatus {
  kind: StatusKind
  /** The day it is about. */
  date: string
  /** `HH:mm`, for `later`. */
  opens: string | null
  /** `HH:mm`: when it closes or, for `closed`, since when it is. Null = open past midnight, or closed all day. */
  closes: string | null
  /** Open around the clock, on every date that is known. */
  roundTheClock: boolean
}

interface Span {
  open: number
  close: number
}

/** Windows as minutes of their day; a close at or before the open rolls past midnight. */
function spansOf(windows: HoursWindow[]): Span[] {
  return windows
    .map((w) => {
      const open = hhmmToMinutes(w.open)
      const close = hhmmToMinutes(w.close)
      return { open, close: close <= open ? close + 1440 : close }
    })
    .sort((a, b) => a.open - b.open)
}

/** The windows of a date: that date itself, else its weekday in an ordinary week, else null = unknown. */
export function windowsOn(hours: VenueHours, date: string): HoursWindow[] | null {
  return hours.week?.find((day) => day.date === date)?.windows
    ?? hours.usual?.find((day) => day.weekday === weekdayOf(date))?.windows
    ?? null
}

/** The day before or after, from the same list as the day itself: a holiday beats the ordinary week on both sides. */
function neighbour(hours: VenueHours, date: string, days: 1 | -1): HoursWindow[] {
  const other = addDays(date, days)
  if (hours.week?.some((day) => day.date === date)) return hours.week.find((day) => day.date === other)?.windows ?? []
  return windowsOn(hours, other) ?? []
}

const isAllDay = (windows: HoursWindow[]) => windows.length === 1 && windows[0]!.open === '00:00' && windows[0]!.close === '24:00'
/** One that is shut for Christmas is open all day today, but not "24 hours": who reads that comes at Christmas, too. */
const isRoundTheClock = ({ week, usual }: VenueHours) => [...(week ?? []), ...(usual ?? [])].every((day) => isAllDay(day.windows))

/** Whether a place is open on `date` at `minutes` after midnight, by the clock at the place. */
export function statusOf(venue: Pick<Venue, 'hours'>, date: string, minutes: number): PlaceStatus {
  const { hours } = venue
  const status = (kind: StatusKind, opens: number | null = null, closes: number | null = null): PlaceStatus => ({
    kind, date,
    opens: opens === null ? null : minutesToHhmm(opens),
    // A midnight close is the end of this day, "24:00", not the beginning of it.
    closes: closes === null ? null : closes === 1440 ? '24:00' : minutesToHhmm(closes),
    roundTheClock: kind === 'open' && closes === null && isRoundTheClock(hours),
  })

  const windows = windowsOn(hours, date)
  // A place that never shuts can still be shut for Christmas: what is known of the date itself comes first.
  if (hours.alwaysOpen && (windows === null || isAllDay(windows))) return status('open')
  if (windows === null) return status('unknown')

  // The night before can still be going on: a bar that closes at 2 is open at 1.
  const lastNight = spansOf(neighbour(hours, date, -1))
    .map((s) => ({ open: s.open - 1440, close: s.close - 1440 }))
    .filter((s) => s.close > 0)
  const spans = [...lastNight, ...spansOf(windows)]

  const current = spans.filter((s) => minutes >= s.open && minutes < s.close).sort((a, b) => b.close - a.close)[0]
  if (current) {
    let close = current.close
    // Midnight is not the end where the next day begins open.
    if (close === 1440) {
      const goesOn = spansOf(neighbour(hours, date, 1)).find((s) => s.open === 0)
      if (goesOn) close += goesOn.close
    }
    if (close >= 2880) return status('open')
    return status(close - minutes <= CLOSING_SOON_MINUTES ? 'soon' : 'open', null, close)
  }

  const next = spans.filter((s) => s.open > minutes).sort((a, b) => a.open - b.open)[0]
  if (next) return status('later', next.open, next.close)
  // The end of last night is not when a place that stays shut today closed.
  const ofToday = spans.filter((s) => s.open > 0 || s.close > EARLY_MORNING)
  return status('closed', null, ofToday.length > 0 ? Math.max(...ofToday.map((s) => s.close)) : null)
}

/** `today` is the date at the place now: "Closed today" is not for another day. */
export function statusText(status: PlaceStatus, today: string, format: TimeFormat): string {
  const closes = formatClock(status.closes, format)
  switch (status.kind) {
    case 'open': return closes ? `Open until ${closes}` : status.roundTheClock ? 'Open 24 hours' : 'Open past midnight'
    case 'soon': return `Closes soon, at ${closes}`
    case 'later': return `Opens at ${formatClock(status.opens, format)}, closes ${closes}`
    case 'closed':
      if (closes) return `Closed since ${closes}`
      return status.date === today ? 'Closed today' : `Closed on ${weekdayName(status.date)}`
    case 'unknown': return 'Hours unknown'
  }
}

/** What can be visited comes first, in the server's own order; "unknown" is a maybe, so it goes above "closed" only. */
const RANK: Record<StatusKind, number> = { open: 0, soon: 0, later: 1, unknown: 2, closed: 3 }

export function sortVenues(venues: Venue[], at: LocalTime): Venue[] {
  const rank = (venue: Venue) => RANK[statusOf(venue, datePart(at), minutesOfDay(at)).kind]
  return venues
    .map((venue, i) => ({ venue, i, rank: rank(venue) }))
    .sort((a, b) => a.rank - b.rank || a.i - b.i)
    .map((entry) => entry.venue)
}
