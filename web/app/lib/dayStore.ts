import type { NamedLocation, PlanResponse, TravelMode, Venue } from '~/types/api'
import { addDays, datePart, isLocalTime, isTimeZone, toLocalTime } from '~/utils/time'
import { readReach, type Reach } from './reach'
import type { Day, Draft, PlaceSource, When } from './planner'

// The day somebody is putting together, kept on their own device so that a reload does not lose it.
// It is never sent anywhere by being kept. What is NOT in it is as much the point: no words of a
// search, no result lists, no messages, and nobody's position in a group trip.

export const STORED_DAY_VERSION = 1
/** Never kept longer than this after the last change, whatever day it is for. */
export const STORED_DAY_DAYS = 30

export interface StoredDay {
  version: typeof STORED_DAY_VERSION
  /** When it was last changed, as an instant. */
  changedAt: string
  picks: Venue[]
  day: Day | null
  /** Tapped on the day and not answered yet; picks and day are those from before it. Up to December 2026 there was none. */
  draft?: Draft | null
  place: NamedLocation
  placeSource: PlaceSource
  zone: string | null
  when: When
  reach: Reach
  dayMode: TravelMode | null
}

/**
 * Where it is kept: this browser, or the app's private storage. All of it may fail, in a private
 * window for one, and everything has to work without it.
 */
export interface DayStore {
  /** Null when there is none. What does not fit is removed and counts as none. */
  load(): StoredDay | null
  /** False = it could not be kept, so nobody may be told that it was. */
  save(day: StoredDay): boolean
  clear(): void
}

/** Told to the other tabs when one of them had no room to keep its day: that is no "Clear my day". */
export const NOT_KEPT = 'not kept'

/** The day there is, is the one for what is picked. "Now" is then the day it was made on. */
const isMadeFor = ({ day, picks }: StoredDay) => day !== null && day.basis.when.kind === 'now'
  && day.basis.ids.length === picks.length && picks.every((venue) => day.basis.ids.includes(venue.id))

/** The last date it is kept for: the day after the one it is about, by the clock at the place. */
export function keptUntil(stored: StoredDay): string {
  const changed = new Date(stored.changedAt)
  const changedOn = datePart(toLocalTime(changed, isTimeZone(stored.zone) ? stored.zone : null))
  // Cleared and put back, or changed by hand the day after, it is for no other date than before.
  const chosen = stored.when.kind === 'at' ? datePart(stored.when.local) : isMadeFor(stored) ? stored.day!.response.date : changedOn
  const about = [chosen, stored.day?.response.date ?? chosen].sort().at(-1)!
  return [addDays(about, 1), addDays(changedOn, STORED_DAY_DAYS)].sort()[0]!
}

export function isOver(stored: StoredDay, now: Date): boolean {
  return datePart(toLocalTime(now, isTimeZone(stored.zone) ? stored.zone : null)) > keptUntil(stored)
}

// — What comes out of storage is untrusted: another version wrote it, or somebody by hand. —

type Check = (value: unknown) => boolean
type Shape = Record<string, Check>

const text: Check = (v) => typeof v === 'string'
const number: Check = (v) => typeof v === 'number' && Number.isFinite(v)
const flag: Check = (v) => typeof v === 'boolean'
const maybe = (check: Check): Check => (v) => v === null || v === undefined || check(v)
const oneOf = (...values: unknown[]): Check => (v) => values.includes(v)
const listOf = (check: Check, max = 100): Check => (v) => Array.isArray(v) && v.length <= max && v.every(check)
const shaped = (shape: Shape): Check => (v) =>
  typeof v === 'object' && v !== null && !Array.isArray(v) && Object.entries(shape).every(([key, check]) => check((v as Record<string, unknown>)[key]))
const matching = (pattern: RegExp): Check => (v) => typeof v === 'string' && pattern.test(v)
/** It becomes a link's address: "javascript:" is not one. An apostrophe is allowed there, and places have it. */
const WEB_ADDRESS = /^https?:\/\/[^\s"<>]+$/i
export const webAddress = (value: unknown): string | null => (typeof value === 'string' && WEB_ADDRESS.test(value) ? value : null)
const date = matching(/^\d{4}-\d{2}-\d{2}$/)
const clock = matching(/^\d{1,2}:\d{2}$/)

const spot: Shape = {
  lat: (v) => number(v) && Math.abs(v as number) <= 90,
  lng: (v) => number(v) && Math.abs(v as number) <= 180,
}
const windows = listOf(shaped({ open: clock, close: clock }), 10)
const tryThis = listOf(shaped({ name: text, source: oneOf('reviews', 'well_known') }), 10)

const isPlace = shaped({ ...spot, label: text, city: maybe(text), detail: maybe(text) })

const isVenue = shaped({
  id: text, name: text, kind: text, blurb: text, knownFor: maybe(text), tryThis, location: shaped(spot), address: maybe(text),
  distanceMeters: number, walkMinutes: number, rating: maybe(number), ratingCount: maybe(number), priceLevel: maybe(number),
  hours: shaped({
    status: text, alwaysOpen: flag, today: windows,
    week: maybe(listOf(shaped({ date, windows }), 14)),
    usual: maybe(listOf(shaped({ weekday: number, windows }), 7)),
  }),
  googleMapsUrl: maybe(text), websiteUrl: maybe(text),
})

const isWhen: Check = (v) => {
  const when = v as Partial<{ kind: string; local: string }> | null
  return when?.kind === 'now' || (when?.kind === 'at' && typeof when.local === 'string' && isLocalTime(when.local))
}

const mode = oneOf('walk', 'drive')

const isResponse = shaped({
  headline: maybe(text), mode, date, startTime: clock, endTime: clock, endsNextDay: flag,
  totalMinutes: number, travelMinutes: number, visitMinutes: number, waitMinutes: number, distanceMeters: number,
  stops: (v) => listOf(shaped({
    id: text, order: number, name: text, kind: text, location: shaped(spot), travelMinutes: number, distanceMeters: number,
    arrive: clock, depart: clock, waitMinutes: number, dwellMinutes: number, intendedMinutes: number, note: text, warning: maybe(text),
    address: maybe(text), knownFor: maybe(text), tryThis: maybe(tryThis),
  }), 8)(v) && (v as unknown[]).length > 0,
  returnLeg: shaped({ travelMinutes: number, distanceMeters: number, arrive: clock }),
  encodedPolyline: maybe(text),
  meta: shaped({ providers: shaped({}) }),
} satisfies Record<keyof PlanResponse, Check>)

const isDay = shaped({
  response: isResponse,
  basis: shaped({ place: shaped(spot), when: isWhen, mode, ids: listOf(text, 8), zone: maybe(text) }),
  place: isPlace,
  dwell: (v) => shaped({})(v) && Object.values(v as object).every(number),
  own: flag,
  asked: (v) => typeof v === 'string' && isLocalTime(v),
  started: flag,
})

const isDraft = shaped({ order: listOf(text, 8), dwell: (v) => shaped({})(v) && Object.values(v as object).every(number) })

const isStoredDay = shaped({
  version: oneOf(STORED_DAY_VERSION),
  changedAt: (v) => typeof v === 'string' && !Number.isNaN(Date.parse(v)),
  // Without a picked place there is no day: a place and settings alone are not kept.
  picks: (v) => listOf(isVenue, 8)(v) && (v as unknown[]).length > 0,
  day: (v) => v === null || isDay(v),
  draft: maybe(isDraft),
  place: isPlace,
  placeSource: oneOf('device', 'typed'),
  zone: maybe(text),
  when: isWhen,
  reach: (v) => readReach(v) !== null,
  dayMode: (v) => v === null || mode(v),
} satisfies Record<keyof StoredDay, Check>)

export function parseStoredDay(raw: string): StoredDay | null {
  try {
    const value: unknown = JSON.parse(raw)
    return isStoredDay(value) ? tidy(value as StoredDay) : null
  } catch {
    return null
  }
}

/** A link that is no web address goes, and a change that does not fit the day. Never the day with them. */
function tidy(stored: StoredDay): StoredDay {
  const { draft, day } = stored
  const known = new Set(stored.picks.map((venue) => venue.id))
  const fits = !!draft && draft.order.length > 0 && new Set(draft.order).size === draft.order.length
    && draft.order.every((id) => known.has(id) && day?.response.stops.some((stop) => stop.id === id))
  return { ...stored, draft: fits ? draft : null, picks: stored.picks.map(withWebAddresses) }
}

/** The addresses of a place come from its own entry with Google, so anything can stand there. */
export function withWebAddresses(venue: Venue): Venue {
  return { ...venue, googleMapsUrl: webAddress(venue.googleMapsUrl), websiteUrl: webAddress(venue.websiteUrl) }
}
