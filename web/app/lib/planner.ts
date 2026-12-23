import { computed, ref, shallowRef, watch } from 'vue'
import type {
  ContextResponse, Coordinates, NamedLocation, PlanResponse, PlanStop, PlanStopRequest, TravelMode, TravelTimeResult, TripPlan, Venue,
} from '~/types/api'
import {
  defaultTemperatureUnit, defaultUnits, directionsUrl, formatDistance, formatMinutes, plural, ratingText, travelText, unitFor, weatherText, whenInSentence,
  whenText, type TemperatureUnit, type Units,
} from '~/utils/format'
import { sortVenues, statusOf, statusText, windowsOn, type PlaceStatus } from '~/utils/hours'
import {
  addDays, datePart, defaultTimeFormat, formatClock, formatClockRange, formatDate, hasPassed, hhmmToMinutes, isLocalTime, isTimeZone, minutesOfDay, monthDay,
  timePart, toLocalTime, type LocalTime, type TimeFormat,
} from '~/utils/time'
import { ApiError, type ApiClient } from './apiClient'
import { isSameDay, legBetween, minutesInto, nextStopIndex, sharedDayFrom, stopRequest, timeline, withNotes } from './dayPlan'
import { isOver, keptUntil as keptUntilDate, STORED_DAY_VERSION, type DayStore, type StoredDay } from './dayStore'
import { decodePolyline } from './polyline'
import { distanceMeters } from './radar'
import { DEFAULT_REACH, FAR_METERS, estimateMinutes, nextReach, reachRadius, readReach, sameReach, type Reach } from './reach'
import type { Entry, Screen, Sheet, Trail } from './trail'

// The website's state machine: Say it, Pick places, Your day. Free of DOM and framework glue, so it
// can be tested directly. OdysseyKit's PlannerModel and android/core's are the same machine, with the
// same names and the same test cases.
//
// Two rules hold everywhere. Nothing a person has (a list, their picks, a day) is taken away before
// what replaces it is there. And an answer that comes late, to a question nobody is asking any more,
// is dropped.

/** Always a time on the clock of the place, never of the device. */
export type When = { kind: 'now' } | { kind: 'at'; local: LocalTime }
export type PlaceSource = 'device' | 'typed'
export type PermissionState = 'granted' | 'prompt' | 'denied'

export interface ApiFailure {
  kind: 'offline' | 'timeout' | 'tooMany' | 'server'
  /** Epoch ms from which on trying again can work; `tooMany` only. */
  retryAt: number | null
}

export interface Search {
  /** Counted from 1. It is the `n` of the history entry that shows this list. */
  id: number
  words: string
  place: NamedLocation
  reach: Reach
  state: 'busy' | 'ok' | 'empty' | 'failed'
  venues: Venue[]
  error: ApiFailure | null
  /** Routed times by venue id, once they are known. Until then they are reckoned from the distance. */
  travel: Record<string, TravelTimeResult> | null
  /** What a stopped search puts back. */
  before: { reach: Reach; dayMode: TravelMode | null }
}

/** What a day was made for. Something else now, and it is out of date. */
export interface Basis {
  place: Coordinates
  when: When
  mode: TravelMode
  /** Sorted: the order is not what makes it another day. */
  ids: string[]
  /** The clock "now" was read by. */
  zone: string | null
}

/** Always as the server last confirmed it. What was tapped since is in `draft`. */
export interface Day {
  response: PlanResponse
  basis: Basis
  /** Where it starts and ends. */
  place: NamedLocation
  /** Minutes, only of the stops whose stay the person set. */
  dwell: Record<string, number>
  /** The person has put it in this order by hand: it stays so as long as the places are the same. */
  own: boolean
  /** The time it was asked for. A change by hand asks for the same one, not for the time it is by then. */
  asked: LocalTime
  /** Somebody asked for directions, so it is under way. */
  started: boolean
}

export interface PlaceError {
  kind: 'empty' | 'missing' | 'noFix' | 'failed'
  typed: string
  failure?: ApiFailure
}

export interface Message {
  text: string
  undo?: () => void
  retry?: () => void
  /** Another way on, by name ("Join again"). */
  action?: { label: string; run: () => void }
  /** Goes by itself after this long; null = stays until something else happens. */
  seconds: number | null
  /** The stop it is about: the focus goes there after Undo. */
  stopId?: string
}

export interface Prefs {
  units: Units
  timeFormat: TimeFormat
  /** Its own choice: not tied to miles or kilometres. */
  temperatureUnit: TemperatureUnit
  reach: Reach
}

export interface PlannerDeps {
  api: Pick<ApiClient,
    'searchLocations' | 'reverseLocation' | 'context' | 'searchVenues' | 'travelTimes' | 'planDay' | 'planPdf' | 'sharePlanLink' | 'warmUp'>
  trail: Trail
  /**
   * One fix. Rejects when denied (`code` 1) or not to be had. It may take for ever while the device
   * is still asking the person: that has no deadline.
   */
  getPosition: () => Promise<Coordinates>
  /** Says at once and on every change whether the location may be used. A device that cannot say never calls. */
  watchPermission?: (onState: (state: PermissionState) => void) => () => void
  /** Continuous fixes, so the person's own pin follows them. */
  watchPosition?: (onFix: (fix: Coordinates) => void, onError: (err: unknown) => void) => () => void
  now: () => Date
  prefs: { load: () => Partial<Prefs> | null; save: (prefs: Prefs) => void }
  dayStore: DayStore
  /** Hands a finished file (the PDF) to the device. */
  saveFile?: (blob: Blob, filename: string) => void
  /** A finger rather than a mouse: directions are the next thing to want. */
  touch?: () => boolean
  locale?: () => string | undefined
  random?: () => number
}

// — what the screens show —

export interface PlaceRow {
  venue: Venue
  /** The same as on its pin. */
  number: number
  status: PlaceStatus
  statusText: string
  /** "12 min walk" */
  way: string
  /** "0.7 mi" */
  distance: string
  /** "★ 4.8 from 5,210 reviews · medium prices" */
  rating: string | null
  picked: boolean
  /** Closed then: nothing to add. */
  canAdd: boolean
  open: boolean
  directions: string
}

export interface StopRow {
  stop: PlanStop
  number: number
  /** The way to it. Null right after a change by hand, when nobody has measured it yet. */
  leg: { minutes: number; meters: number; text: string } | null
  /** "12:51 – 1:36 PM" */
  time: string
  /** The times are those from before a change that is still being worked out. */
  dim: boolean
  /** Minutes. */
  stay: number
  /** "45 min here, open until 5 PM" */
  stayText: string
  canStayLonger: boolean
  canStayShorter: boolean
  canGoEarlier: boolean
  canGoLater: boolean
  /** The server's sentence, and the one thing that puts it right. */
  warning: string | null
  warningFix: 'goFirst' | 'remove' | null
  open: boolean
  /** From the stop before it, or from the start. */
  directions: string
}

export type BarKind =
  | 'none' // only words: too few places, or nothing further to try
  | 'stop' | 'retry' | 'widen' | 'plan' | 'back' | 'update'

export interface Bar {
  kind: BarKind
  text: string
  /** One thing glows per screen. */
  glows: boolean
}

export type MainAction =
  | { kind: 'stop' | 'retry' | 'update' | 'sendToGroup' | 'share'; text: string }
  | { kind: 'directions'; text: string; number: number; name: string; url: string }
  | { kind: 'directionsBack'; text: string; url: string }

/** A day holds at most this many stops (API limit). */
export const MAX_STOPS = 8
export const MIN_STOPS = 2
/** Tapping one searches with exactly these words. */
export const IDEAS = ['Museums', 'Food', 'A bike ride', 'Just explore'] as const

/** How many lists stay in memory, each one step back. */
const KEPT_LISTS = 5
/** Taps on a stop are gathered for this long, then sent as one. */
export const EDIT_WAIT_MS = 500
/** From this moment on "Still looking" is the honest thing to say. */
export const SLOW_MS = 6_000
/** How long the device may take once it is allowed to look. */
export const FIX_DEADLINE_MS = 12_000
/** The longest a search or a plan waits to learn what time it is at a typed place. */
export const ZONE_WAIT_MS = 3_000
/** Within this distance the time zone and the weather are the same. */
const SAME_CONTEXT_METERS = 10_000
const CONTEXT_MAX_AGE_MS = 30 * 60_000
/** A search from "where I am" starts anew from there once the person is this far from it. */
const MOVED_ON_METERS = 500
/** GPS jitters by a few metres on the spot, and a pin that twitches reads as a fault. */
const MIN_MOVE_METERS = 15
const STAY_STEP = 15
const STAY_MIN = 15
const STAY_MAX = 480
/** This long after "Leave", a day for now that nobody has started is late. */
const LATE_MINUTES = 20
/** From this long before leaving, the way to the first stop is what a person on the street wants. */
const SOON_MINUTES = 120
/** Longer after the last stop than this, nobody is still on the way back. */
const HOMEWARD_MINUTES = 12 * 60
const PLAIN_MESSAGE_SECONDS = 6
/** A 429 without a `Retry-After`. */
const DEFAULT_RETRY_SECONDS = 30

const PERMISSION_DENIED = 1

/** The API's (and our own) stand-in for a place without a name: "42.2076, -83.3608". */
export function isCoordinateLabel(label: string | null | undefined): boolean {
  return !label || /^\s*-?\d+(\.\d+)?\s*,\s*-?\d+(\.\d+)?\s*$/.test(label)
}

const coordsLabel = (c: Coordinates) => `${c.lat.toFixed(4)}, ${c.lng.toFixed(4)}`

/** "SoHo" of "SoHo · New York"; null while it has no name. */
export function shortName(place: NamedLocation | null): string | null {
  if (!place) return null
  return isCoordinateLabel(place.label) ? place.city?.trim() || null : place.label.split(' · ')[0]!.trim()
}

/** "SoHo, New York" */
export function longName(place: NamedLocation | null): string | null {
  if (!place || isCoordinateLabel(place.label)) return shortName(place)
  return place.label.split(' · ').map((part) => part.trim()).join(', ')
}

export const reachText = (reach: Reach) => `${reach.minutes} min ${reach.mode}`

const sameSpot = (a: Coordinates, b: Coordinates) => a.lat === b.lat && a.lng === b.lng
const sameWhen = (a: When, b: When) => a.kind === b.kind && (a.kind === 'now' || a.local === (b as { local: LocalTime }).local)
const sameWords = (a: string, b: string) => a.trim().toLowerCase() === b.trim().toLowerCase()
const sameList = (a: readonly string[], b: readonly string[]) => a.length === b.length && a.every((id, i) => id === b[i])
const idsOf = (venues: readonly Venue[]) => venues.map((v) => v.id)
const without = <T>(record: Record<string, T>, keep: (id: string) => boolean) => Object.fromEntries(Object.entries(record).filter(([id]) => keep(id)))

export function createPlanner(deps: PlannerDeps) {
  const { trail } = deps
  /** Which page load this is: an entry of another one has nothing to show. */
  const run = 1 + Math.floor((deps.random ?? Math.random)() * 999_999)

  // — state —
  /** False until `start()`: what is kept in the browser has not been looked at yet. */
  const ready = ref(false)
  const screen = ref<Screen>('say')
  const sheet = ref<Sheet | null>(null)

  const place = shallowRef<NamedLocation | null>(null)
  const placeSource = ref<PlaceSource>('device')
  /** The place's time zone. Null = not known (yet): the device's clock stands in. */
  const zone = ref<string | null>(null)
  const locating = ref<'no' | 'asking' | 'finding'>('no')
  const locationBlocked = ref(false)
  const permission = ref<PermissionState | null>(null)
  const choices = shallowRef<NamedLocation[] | null>(null)
  const placeError = shallowRef<PlaceError | null>(null)
  const placeBusy = ref(false)
  /** What was typed as a place. */
  const typed = ref('')
  /** Said before a place was known. */
  const pendingWords = ref<string | null>(null)
  /** A far place, waiting for yes or no. */
  const pendingPlace = shallowRef<NamedLocation | null>(null)
  let pendingSource: PlaceSource = 'typed'
  /** Where the device is right now. The place itself never moves with it. */
  const here = shallowRef<Coordinates | null>(null)

  const when = shallowRef<When>({ kind: 'now' })
  const reach = shallowRef<Reach>(DEFAULT_REACH)
  /** How to get around on the day; null = as in "How far". */
  const dayMode = ref<TravelMode | null>(null)

  const searches = shallowRef<Search[]>([])
  /** The one on screen, -1 = none. */
  const n = ref(-1)
  /** The last words said. In memory only. */
  const lastWords = ref('')
  /** Whole places, in the order they were added. */
  const picks = shallowRef<Venue[]>([])
  const openVenueId = ref<string | null>(null)
  const editStopId = ref<string | null>(null)

  const day = shallowRef<Day | null>(null)
  /** Taps on the day that the server has not answered yet. */
  const draft = shallowRef<{ order: string[]; dwell: Record<string, number> } | null>(null)
  const dayWork = ref<'none' | 'making' | 'measuring'>('none')
  const dayError = shallowRef<ApiFailure | null>(null)
  /** The trip this person hosts, and the day its group sees. Told by the trip store. */
  const groupPlan = shallowRef<{ plan: TripPlan | null } | null>(null)

  const message = shallowRef<Message | null>(null)
  /** For the one polite live region. */
  const announcement = ref('')
  /** A search or a plan is taking its time. */
  const slow = ref(false)
  const link = shallowRef<{ url: string; until: string; of: PlanResponse } | null>(null)
  const linking = ref(false)
  const exporting = ref(false)
  const kept = shallowRef<StoredDay | null>(null)

  const context = shallowRef<ContextResponse | null>(null)
  const units = ref<Units>('metric')
  const timeFormat = ref<TimeFormat>('24h')
  const temperatureUnit = ref<TemperatureUnit>('c')
  const clock = shallowRef(new Date(0))
  /** Advances each second while somebody waits for "try again". */
  const countdown = ref(0)
  /** The list was last put in order for this time. It does not shuffle under somebody's finger as the clock moves on. */
  const orderAt = ref<LocalTime>('1970-01-01T00:00')

  // — bookkeeping: what is under way, and what it may still change —
  let lastSearchId = 0
  let placeSeq = 0
  let contextSeq = 0
  let locateSeq = 0
  let searchAbort: AbortController | null = null
  let planAbort: AbortController | null = null
  let planFrom: 'list' | 'day' = 'day'
  let editAbort: AbortController | null = null
  let editTimer: ReturnType<typeof setTimeout> | undefined
  /** The day and the picks before the first tap that is not answered yet. */
  let editBase: { day: Day; picks: Venue[] } | null = null
  let placeAbort: AbortController | null = null
  let fixTimer: ReturnType<typeof setTimeout> | undefined
  let slowTimer: ReturnType<typeof setTimeout> | undefined
  let messageTimer: ReturnType<typeof setTimeout> | undefined
  let countdownTimer: ReturnType<typeof setInterval> | undefined
  let stopWatchingPosition: (() => void) | null = null
  let onPage = false
  /** Another page was on screen since. The step a person comes back to is then no repeat. */
  let away = false
  /** Which row and which stop were open, for Forward. */
  let lastRow: string | null = null
  let lastStop: string | null = null

  // — derived: the clock at the place —
  const localNow = computed<LocalTime>(() => toLocalTime(clock.value, zone.value))
  const today = computed(() => datePart(localNow.value))
  /** The time it is all about. */
  const chosen = computed<LocalTime>(() => (when.value.kind === 'at' ? when.value.local : localNow.value))
  /** The clocks there and here disagree. Two zones that read the same (Lisbon, London) do not count. */
  const zoneDiffers = computed(() => localNow.value !== toLocalTime(clock.value))
  const show12 = (hhmm: string) => formatClock(hhmm, timeFormat.value)

  // — derived: the place in words —
  /** "SoHo"; null while it has no name. */
  const placeName = computed(() => shortName(place.value))
  /** The Where cell. */
  const whereText = computed(() => (place.value ? placeName.value ?? 'Near you' : ''))
  /** The end of a sentence: "near SoHo", "near you". */
  const nearText = computed(() => (placeName.value ? `near ${placeName.value}` : 'near you'))
  const whenCell = computed(() => ({
    text: whenText(when.value.kind === 'at' ? when.value.local : null, localNow.value, timeFormat.value),
    /** Shown in amber; the words say it too. */
    planned: when.value.kind === 'at',
  }))
  const howFarText = computed(() => reachText(reach.value))
  const mode = computed<TravelMode>(() => dayMode.value ?? reach.value.mode)

  // — derived: lists —
  const current = computed<Search | null>(() => searches.value[n.value] ?? null)
  const isNear = (at: Coordinates) => picks.value.length === 0 || Math.min(...picks.value.map((v) => distanceMeters(v.location, at))) <= FAR_METERS
  /** The list to read: the newest that found something, at or before the one on screen. */
  const shown = computed<Search | null>(() => {
    const found = searches.value.slice(0, n.value + 1).filter((s) => s.state === 'ok').at(-1) ?? null
    // A list from another part of the world is no stand-in while this one is being looked for.
    return found && place.value && distanceMeters(found.place, place.value) <= FAR_METERS ? found : null
  })
  /** The place is still being found for words already said. */
  const findingOnTheWay = computed(() => screen.value === 'pick' && current.value === null && pendingWords.value !== null)
  const searching = computed(() => current.value?.state === 'busy' || findingOnTheWay.value)
  /** The words in the field above the list. */
  const wordsOnScreen = computed(() => current.value?.words ?? pendingWords.value ?? '')
  /** What the field of "Say it" starts with. */
  const fieldWords = computed(() => (picks.value.length > 0 ? '' : lastWords.value))
  const ideas = computed(() => IDEAS.filter((idea) => !sameWords(idea, wordsOnScreen.value)))

  const sortedVenues = computed(() => (shown.value ? sortVenues(shown.value.venues, orderAt.value) : []))
  /** Picked, but not in the list on screen. */
  const earlierPicks = computed(() => picks.value.filter((v) => !shown.value?.venues.some((other) => other.id === v.id)))
  const isPicked = (id: string) => picks.value.some((v) => v.id === id)
  const statusNow = (venue: Venue) => statusOf(venue, datePart(chosen.value), minutesOfDay(chosen.value))

  function rowOf(venue: Venue, number: number, from: Search | null): PlaceRow {
    const status = statusNow(venue)
    const way = from?.reach ?? reach.value
    const start = from?.place ?? place.value
    const straight = start ? distanceMeters(start, venue.location) : venue.distanceMeters
    const routed = from?.travel?.[venue.id]
    return {
      venue, number, status,
      statusText: statusText(status, today.value, timeFormat.value),
      way: travelText(routed?.minutes ?? estimateMinutes(straight, way), way.mode),
      distance: formatDistance(routed?.distanceMeters ?? straight, unitFor(units.value)),
      rating: ratingText(venue),
      picked: isPicked(venue.id),
      canAdd: status.kind !== 'closed',
      open: venue.id === openVenueId.value,
      directions: directionsUrl({ ...venue.location, id: venue.id }, way.mode, placeSource.value === 'typed' ? start : null),
    }
  }

  const rows = computed(() => sortedVenues.value.map((venue, i) => rowOf(venue, i + 1, shown.value)))
  const earlierRows = computed(() => earlierPicks.value.map((venue, i) =>
    rowOf(venue, i + 1, searches.value.find((s) => s.place === place.value && s.venues.some((v) => v.id === venue.id)) ?? null)))
  /** Under the heading of the list, when the hours are not about right now or right here. */
  const pickNote = computed<{ text: string; link: string | null } | null>(() => {
    if (when.value.kind === 'at') return { text: `Hours are for ${whenInSentence(when.value.local, localNow.value, timeFormat.value)}.`, link: null }
    return zoneDiffers.value ? { text: `It's ${show12(timePart(localNow.value))} there now. Planning ahead?`, link: 'Choose a day' } : null
  })
  const wider = computed(() => nextReach(reach.value))

  // — derived: the day —
  const basisNow = (at: Coordinates): Basis => ({
    place: { lat: at.lat, lng: at.lng }, when: when.value, mode: mode.value, ids: idsOf(picks.value).sort(), zone: zone.value,
  })
  /** Something it was made for is different now. A clock that moves on is not. */
  const dayChanged = computed(() => {
    const of = day.value
    if (!of || !place.value) return false
    const now = basisNow(place.value)
    const ids = draft.value ? [...draft.value.order].sort() : of.basis.ids
    return !sameSpot(of.basis.place, now.place) || of.basis.mode !== now.mode || !sameList(ids, now.ids) || !sameWhen(of.basis.when, now.when)
      // "Now" was read by the wrong clock. A zone that arrives late and reads the same changes nothing.
      || (now.when.kind === 'now' && toLocalTime(clock.value, of.basis.zone) !== localNow.value)
  })
  const canPlan = computed(() => place.value !== null && (picks.value.length >= MIN_STOPS || (day.value !== null && picks.value.length >= 1)))
  const weatherLine = computed(() => (datePart(chosen.value) === today.value ? weatherText(context.value, temperatureUnit.value, timeFormat.value) : null))
  const canEdit = computed(() => day.value !== null && dayWork.value !== 'making' && !dayChanged.value)

  const nextStop = computed<number | null>(() => {
    const index = day.value ? nextStopIndex(day.value.response, localNow.value) : null
    return index === null ? null : index + 1
  })
  /** The place a day starts from, by its latest name. */
  const dayPlace = computed(() => {
    const of = day.value
    if (!of) return null
    return place.value && sameSpot(place.value, of.basis.place) ? place.value : of.place
  })
  /** Made for now, not started, and "Leave" is well over. It never moves by itself. */
  const startLate = computed(() => {
    const of = day.value
    return of !== null && of.basis.when.kind === 'now' && !of.started && dayWork.value === 'none'
      && minutesInto(of.response.date, localNow.value) > hhmmToMinutes(of.response.startTime) + LATE_MINUTES
  })

  /** The stops as they were tapped, with the times the server last gave: it alone reckons times. */
  const stopRows = computed<StopRow[]>(() => {
    const of = day.value
    const start = dayPlace.value
    if (!of || !start) return []
    const { response } = of
    const byId = new Map(response.stops.map((stop) => [stop.id, stop]))
    const order = draft.value?.order ?? response.stops.map((stop) => stop.id)
    const times = new Map(timeline(response.stops).map((t, i) => [response.stops[i]!.id, t]))
    const changedStay = (id: string) => draft.value !== null && draft.value.dwell[id] !== of.dwell[id]
    const firstChange = draft.value ? order.findIndex((id, i) => id !== response.stops[i]?.id || changedStay(id)) : -1

    return order.map((id, i) => {
      const stop = byId.get(id)!
      const venue = picks.value.find((v) => v.id === id)
      const previous = i === 0 ? null : byId.get(order[i - 1]!)!
      const leg = legBetween(response, previous?.id ?? null, id)
      const { arrive } = times.get(id)!
      const at = statusAt(venue, response.date, arrive)
      // Any change before it moves its times. A shorter day (the last stop taken out) moves none.
      const dim = firstChange >= 0 && i >= firstChange
      const stay = changedStay(id) ? draft.value!.dwell[id]! : stop.dwellMinutes
      const warning = dim ? null : stop.warning
      return {
        stop, number: i + 1, dim, stay, warning,
        leg: leg && { ...leg, text: `${travelText(leg.minutes, response.mode)}, ${formatDistance(leg.meters, unitFor(units.value))}` },
        time: formatClockRange(stop.arrive, stop.depart, timeFormat.value),
        stayText: `${formatMinutes(stay)} here${openText(at)}`,
        // Cut short because the place closes: a longer wish would change nothing.
        canStayLonger: stay < STAY_MAX && (changedStay(id) || stop.dwellMinutes >= stop.intendedMinutes),
        canStayShorter: stay > STAY_MIN,
        canGoEarlier: i > 0,
        canGoLater: i < order.length - 1,
        warningFix: warning === null ? null : i > 0 && helpsToGoFirst(venue, response, at) ? 'goFirst' as const : 'remove' as const,
        open: id === editStopId.value,
        directions: directionsUrl({ ...stop.location, id }, response.mode, previous ? { ...previous.location, id: previous.id } : start),
      }
    })
  })

  const statusAt = (venue: Venue | undefined, date: string, minutes: number) =>
    venue ? statusOf(venue, addDays(date, Math.floor(minutes / 1440)), minutes % 1440) : null

  function openText(status: PlaceStatus | null): string {
    if (status === null || status.kind === 'closed' || status.kind === 'later') return ''
    if (status.kind === 'unknown') return ', hours unknown'
    return status.closes ? `, open until ${show12(status.closes)}` : ', open 24 hours'
  }

  /** It is over by the time one gets there, but was not when the day began. */
  function helpsToGoFirst(venue: Venue | undefined, response: PlanResponse, onArrival: PlaceStatus | null): boolean {
    if (onArrival?.kind !== 'closed') return false
    return statusAt(venue, response.date, hhmmToMinutes(response.startTime))?.kind !== 'closed'
  }

  /** The words around the stops. Null without a day. */
  const dayTexts = computed(() => {
    const of = day.value
    if (!of) return null
    const { response } = of
    const name = shortName(dayPlace.value)
    const count = draft.value?.order.length ?? response.stops.length
    const sky = response.date === today.value ? weatherText(context.value, temperatureUnit.value, timeFormat.value, true) : null
    const first = response.stops[0]!
    const waits = minutesInto(datePart(of.asked), `${response.date}T${response.startTime}`) - minutesOfDay(of.asked) > 10
    const opens = statusAt(picks.value.find((v) => v.id === first.id), datePart(of.asked), minutesOfDay(of.asked))?.opens ?? first.arrive
    return {
      /** "Wed, Dec 23, 12:40 – 5:45 PM" */
      when: `${formatDate(response.date)}, ${formatClockRange(response.startTime, response.endTime, timeFormat.value)}`,
      /** "4 stops, 1 h 5 min walking. 46°F, dark from 4:32 PM." */
      summary: [`${plural(count, 'stop')}, ${formatMinutes(response.travelMinutes)} ${response.mode === 'walk' ? 'walking' : 'driving'}.`, sky].filter(Boolean).join(' '),
      leave: `Leave ${name ? `${name} ` : ''}at ${show12(response.startTime)}`,
      /** Why it starts later than asked. */
      leaveNote: waits ? `No need to go sooner: it opens at ${show12(opens)}.` : null,
      back: `Back ${name ? `in ${name}` : 'at the start'} at ${show12(response.endTime)}`,
      /** The way back, when it has been measured. */
      backLeg: legBetween(response, (draft.value?.order ?? response.stops.map((s) => s.id)).at(-1) ?? null, null),
      late: startLate.value ? `This day was to start at ${show12(response.startTime)}.` : null,
      /** What a trip, a link or a file is called: "SoHo, Dec 23". */
      title: `${name ?? 'My day'}, ${monthDay(response.date)}`.slice(0, 80),
    }
  })

  /** What the map draws: the roads, or straight lines from stop to stop while there are none. */
  const path = computed<Coordinates[] | null>(() => {
    const of = day.value
    if (!of || screen.value !== 'day') return null
    const road = draft.value ? [] : decodePolyline(of.response.encodedPolyline)
    if (road.length >= 2) return road
    const home = of.basis.place
    return [home, ...stopRows.value.map((row) => row.stop.location), home]
  })

  /** What the map has to have in view: the start, and what can be visited or is picked. */
  const mapPoints = computed<Coordinates[]>(() => {
    const start = place.value
    if (!start) return []
    if (screen.value === 'day' && day.value) return [day.value.basis.place, ...stopRows.value.map((row) => row.stop.location)]
    const wanted = rows.value.filter((row) => row.picked || row.canAdd).map((row) => row.venue.location)
    return [start, ...(wanted.length > 0 ? wanted : rows.value.map((row) => row.venue.location))]
  })

  const placeErrorText = computed(() => {
    const error = placeError.value
    switch (error?.kind) {
      case 'empty': return 'Type a city, an area or an address first.'
      case 'missing': return `I can't find "${error.typed}". Check the spelling, or add the country.`
      case 'noFix': return "I couldn't find where you are. Type a place, or try again."
      case 'failed': return `I couldn't look for "${error.typed}". ${reasonText(error.failure!)}`
      default: return null
    }
  })

  // — derived: what went wrong, in words —
  const failureOnScreen = computed(() => dayError.value ?? (current.value?.state === 'failed' ? current.value.error : null) ?? placeError.value?.failure ?? null)
  /** Seconds until trying again can work. 0 = now. */
  const retryIn = computed(() => secondsLeft(failureOnScreen.value))

  function secondsLeft(failure: ApiFailure | null): number {
    return failure?.retryAt ? Math.max(0, Math.ceil((failure.retryAt - Math.max(countdown.value, clock.value.getTime())) / 1000)) : 0
  }

  function reasonText(failure: ApiFailure): string {
    switch (failure.kind) {
      case 'offline': return 'You seem to be offline.'
      case 'timeout': return 'It took too long.'
      case 'tooMany': {
        // Of this failure: one with a link or a file is not the one on screen.
        const left = secondsLeft(failure)
        return `That was a lot of searches in a minute. You can try again ${left > 0 ? `in ${plural(left, 'second')}` : 'now'}.`
      }
      case 'server': return 'Something went wrong on our side.'
    }
  }

  /** "your place is safe", "your 3 places are safe" */
  const safePicks = () => (picks.value.length === 1 ? 'your place is safe' : `your ${picks.value.length} places are safe`)

  /** The box with "Try again". `boxed` = there is something usable under it. */
  const problem = computed<{ title: string; text: string; boxed: boolean } | null>(() => {
    if (dayError.value) return { title: "I couldn't plan your day.", text: reasonText(dayError.value), boxed: true }
    const failed = current.value
    if (screen.value !== 'pick' || failed?.state !== 'failed' || !failed.error) return null
    const reason = reasonText(failed.error)
    if (!shown.value) return { title: "I couldn't look for that", text: `${reason} Your words are still here.`, boxed: false }
    const safe = picks.value.length > 0 ? `, and ${safePicks()}` : ''
    return { title: `I couldn't look for "${failed.words}"`, text: `${reason} The places below are from "${shown.value.words}"${safe}.`, boxed: true }
  })

  // — derived: the one thing to do next —
  const bar = computed<Bar>(() => {
    const count = picks.value.length
    const places = plural(count, 'place')
    const quiet = (text: string): Bar => ({ kind: 'none', text, glows: false })
    const button = (kind: BarKind, text: string): Bar => ({ kind, text, glows: true })
    if (searching.value) return button('stop', 'Stop')
    if (current.value?.state === 'failed' && !shown.value) return button('retry', 'Try again')
    if (current.value?.state === 'empty') {
      return wider.value ? button('widen', `Look within a ${reachText(wider.value)}`) : quiet('Try other words above, or another place.')
    }
    // Something else glows already: "Add" of the open row, or "Try again".
    const glows = problem.value === null && (openVenueId.value === null || isPicked(openVenueId.value))
    if (count === 0) return quiet('Add 2 or more places to plan your day.')
    if (day.value) return dayChanged.value ? { kind: 'update', text: `Update my day · ${places}`, glows } : { kind: 'back', text: 'Back to my day', glows }
    if (count === 1) return quiet('1 place added. Add 1 more to plan your day.')
    return { kind: 'plan', text: `Plan my day · ${places}`, glows }
  })
  const barKind = computed(() => bar.value.kind)

  const mainAction = computed<MainAction | null>(() => {
    if (dayWork.value === 'making') return { kind: 'stop', text: 'Stop' }
    const of = day.value
    if (!of) return null
    if (dayError.value) return { kind: 'retry', text: 'Try again' }
    // Reached by Back: it is still the old day, and nothing is worked out without being asked.
    if (dayChanged.value) return { kind: 'update', text: `Update my day · ${plural(picks.value.length, 'place')}` }
    if (groupPlan.value && dayWork.value === 'none' && !isSameDay(of.response, groupPlan.value.plan)) {
      return { kind: 'sendToGroup', text: 'Send the new day to the group' }
    }
    if (deps.touch?.()) {
      const now = minutesInto(of.response.date, localNow.value)
      const number = nextStop.value
      const start = dayPlace.value!
      if (number === null) {
        if (now - timeline(of.response.stops).at(-1)!.depart < HOMEWARD_MINUTES) {
          return { kind: 'directionsBack', text: `Directions back to ${shortName(start) ?? 'the start'}`, url: directionsUrl(start, of.response.mode) }
        }
      } else if (now >= hhmmToMinutes(of.response.startTime) - SOON_MINUTES) {
        const row = stopRows.value[number - 1]
        if (row) {
          // On the way the phone knows best where from. Before setting off from a typed place, the place does.
          const from = number === 1 && placeSource.value === 'typed' ? start : null
          return {
            kind: 'directions', text: `Directions to stop ${number}`, number, name: row.stop.name,
            url: directionsUrl({ ...row.stop.location, id: row.stop.id }, of.response.mode, from),
          }
        }
      }
    }
    return { kind: 'share', text: 'Share this day' }
  })

  /** Which steps can be opened from the step bar. "Say it" always can. */
  const canOpen = computed(() => ({
    pick: searches.value.some((s) => s.state === 'ok' && isNear(s.place)),
    day: canPlan.value,
  }))
  /** "Dec 24", when the day is kept on this device; null when it is not, or could not be. */
  const keptUntil = computed(() => (kept.value ? monthDay(keptUntilDate(kept.value)) : null))

  // — messages —
  function tell(next: Message) {
    clearTimeout(messageTimer)
    message.value = next
    announcement.value = next.text
    if (next.seconds !== null) {
      messageTimer = setTimeout(() => {
        if (message.value === next) message.value = null
      }, next.seconds * 1000)
    }
  }
  const tellPlain = (text: string) => tell({ text, seconds: PLAIN_MESSAGE_SECONDS })

  function dismissMessage() {
    clearTimeout(messageTimer)
    message.value = null
  }

  function undo() {
    message.value?.undo?.()
  }

  function failureOf(err: unknown): ApiFailure {
    const code = err instanceof ApiError ? err.code : ''
    // Not an answer of the API at all but a fault in our own code: said the same way, and not lost.
    if (!(err instanceof ApiError) && typeof console !== 'undefined') console.error('[odyssey] unexpected failure', err)
    if (code === 'network_error') return { kind: 'offline', retryAt: null }
    if (code === 'timeout') return { kind: 'timeout', retryAt: null }
    if (err instanceof ApiError && err.status === 429) {
      const retryAt = deps.now().getTime() + (err.retryAfter ?? DEFAULT_RETRY_SECONDS) * 1000
      countDownTo(retryAt)
      return { kind: 'tooMany', retryAt }
    }
    return { kind: 'server', retryAt: null }
  }

  function countDownTo(moment: number) {
    clearInterval(countdownTimer)
    countdown.value = deps.now().getTime()
    countdownTimer = setInterval(() => {
      countdown.value = deps.now().getTime()
      if (countdown.value >= moment) clearInterval(countdownTimer)
    }, 1000)
  }

  function startSlow() {
    clearTimeout(slowTimer)
    slow.value = false
    slowTimer = setTimeout(() => (slow.value = true), SLOW_MS)
  }

  function endSlow() {
    clearTimeout(slowTimer)
    slow.value = false
  }

  // — the way back —
  const entry = (): Entry => ({
    run, screen: screen.value, n: current.value?.id ?? 0, open: openVenueId.value !== null, edit: editStopId.value !== null, sheet: sheet.value,
  })
  const hasLayer = () => sheet.value !== null || openVenueId.value !== null || editStopId.value !== null

  /** Whatever lies over the screen: an open row, an open stop or a sheet. One at a time. */
  function closeLayers() {
    if (sheet.value === 'where') leavePlaceForm()
    if (sheet.value === 'newDay') {
      pendingPlace.value = null
      pendingWords.value = null
    }
    sheet.value = null
    openVenueId.value = null
    editStopId.value = null
  }

  /** Shows a screen. What lies over the present one is replaced, so that Back does not come back to it. */
  function go(next: Screen, options: { replace?: boolean } = {}) {
    const replace = options.replace === true || hasLayer()
    closeLayers()
    screen.value = next
    if (replace) trail.replace(entry())
    else trail.push(entry())
  }

  function openLayer(open: () => void) {
    const replace = hasLayer()
    closeLayers()
    open()
    if (replace) trail.replace(entry())
    else trail.push(entry())
  }

  /** Steps back that were asked for here. A browser announces them a moment later. */
  const backs: { applied: boolean; then?: () => void }[] = []

  function goBack(step: { applied: boolean; then?: () => void }) {
    backs.push(step)
    if (trail.back()) return
    backs.pop()
    if (!step.applied) cancelWork()
    step.then?.()
  }

  /** Closes what lies over the screen, at once. */
  function closeLayer(then?: () => void) {
    if (!hasLayer()) {
      then?.()
      return
    }
    closeLayers()
    goBack({ applied: true, then })
  }

  /** An entry of an earlier load, a list that is not kept any more, the question about a place that is known by now. */
  function canShow(e: Entry): boolean {
    if (e.run !== run) return false
    switch (e.screen) {
      case 'say': return true
      case 'where': return place.value === null
      case 'day': return day.value !== null
      case 'pick': return searches.value.some((s) => s.id === e.n && s.state !== 'busy' && isNear(s.place))
    }
  }

  /** It is what is on screen already: going there would look as if Back did nothing. */
  const isRepeat = (e: Entry) => !away && !hasLayer() && !e.open && !e.edit && e.sheet === null && e.screen === screen.value
    && (e.screen !== 'pick' || e.n === current.value?.id)

  /** The trail has arrived somewhere. Null = a page that is not ours to show. */
  function show(e: Entry | null) {
    const own = backs[0]
    if (e !== null && (!canShow(e) || (own === undefined && isRepeat(e) && !isBusy()))) {
      // Nothing to show there: one more step. Without another one, "Say it" always has something.
      if (!trail.back() && !canShow(e)) {
        backs.shift()
        cancelWork()
        closeLayers()
        n.value = -1
        screen.value = 'say'
        trail.replace(entry())
      }
      return
    }
    // A browser may tell of the step before the page is there again (`enter`), or after it. One
    // without a sheet is always the planner's own page.
    if (onPage || e?.sheet === null) away = false
    backs.shift()
    if (!own?.applied) apply(e)
    own?.then?.()
  }

  const isBusy = () => searching.value || dayWork.value === 'making'

  function apply(e: Entry | null) {
    if (e === null) {
      closeLayers()
      return
    }
    const moved = e.screen !== screen.value || (e.screen === 'pick' && e.n !== current.value?.id) || isBusy()
    if (moved) {
      cancelWork()
      dismissMessage()
      dayError.value = null
    }
    closeLayers()
    screen.value = e.screen
    if (moved) {
      n.value = searches.value.findIndex((s) => s.id === e.n)
      if (e.screen === 'pick') {
        // Its own words, place and distance; not the time, which has nothing to do with that list.
        const list = current.value!
        reach.value = list.reach
        if (!place.value || !sameSpot(place.value, list.place)) changePlace(list.place, placeSourceOf(list))
        orderAt.value = chosen.value
      }
    }
    // Forward: open again what was open, as far as it is still there.
    if (e.open && lastRow && rows.value.some((row) => row.venue.id === lastRow)) openVenueId.value = lastRow
    if (e.edit && lastStop && day.value?.response.stops.some((stop) => stop.id === lastStop)) editStopId.value = lastStop
    if (e.sheet && REOPENED.has(e.sheet)) sheet.value = e.sheet
  }

  /** Sheets that need nothing but themselves. A question to answer does not come back by itself. */
  const REOPENED = new Set<Sheet>(['where', 'when', 'reach', 'mode', 'share', 'menu'])
  /** Where each list's place came from; it is not worth a field of its own in every list. */
  const sources = new WeakMap<NamedLocation, PlaceSource>()
  const placeSourceOf = (search: Search) => sources.get(search.place) ?? 'typed'

  /** The step bar. */
  function goTo(next: 'say' | 'pick' | 'day') {
    if (next === 'day') return openDay()
    if (next === screen.value) return closeLayer()
    if (next === 'pick') {
      if (shown.value === null) {
        const last = searches.value.findLastIndex((s) => s.state === 'ok' && isNear(s.place))
        if (last < 0) return
        n.value = last
      }
      reach.value = current.value!.reach
      if (!sameSpot(place.value!, current.value!.place)) changePlace(current.value!.place, placeSourceOf(current.value!))
      orderAt.value = chosen.value
    }
    cancelWork()
    dismissMessage()
    dayError.value = null
    go(next)
  }

  function openSheet(name: Sheet) {
    openLayer(() => (sheet.value = name))
  }

  function closeSheet() {
    if (sheet.value !== null) closeLayer()
  }

  /** Escape: closes what is open. False = nothing was. */
  function escape(): boolean {
    if (!hasLayer()) return false
    closeLayer()
    return true
  }

  function openRow(id: string) {
    if (openVenueId.value === id) return closeLayer()
    lastRow = id
    openLayer(() => (openVenueId.value = id))
  }

  function openStop(id: string) {
    if (editStopId.value === id) return closeLayer()
    lastStop = id
    openLayer(() => (editStopId.value = id))
  }

  // — the place —
  /** Somebody said what they feel like. False = there was nothing in it. */
  function say(words: string): boolean {
    const query = words.trim().slice(0, 200)
    if (!query) return false
    lastWords.value = query
    dismissMessage()
    if (place.value) {
      search(query)
      return true
    }
    pendingWords.value = query
    // Allowed already: no question to ask, the place is found on the way.
    if (permission.value === 'granted') {
      n.value = -1
      go('pick')
      useDevice()
    } else {
      locationBlocked.value = permission.value === 'denied'
      go('where')
    }
    return true
  }

  function onPermission(state: PermissionState) {
    permission.value = state
    if (state === 'granted' && locating.value === 'asking') {
      locating.value = 'finding'
      startFixDeadline()
    }
    if (state === 'denied' && locating.value !== 'no') return noPlaceFrom('blocked')
    if (state !== 'denied' && locationBlocked.value) {
      locationBlocked.value = false
      // Allowed in the browser's own settings: that is the answer to the question still on screen.
      if (state === 'granted' && (screen.value === 'where' || sheet.value === 'where')) useDevice()
    }
  }

  function startFixDeadline() {
    clearTimeout(fixTimer)
    fixTimer = setTimeout(() => noPlaceFrom('noFix'), FIX_DEADLINE_MS)
  }

  /** "Use my location". Nothing runs out while the device is still asking whether it may. */
  function useDevice() {
    if (locating.value !== 'no') return
    placeError.value = null
    choices.value = null
    if (permission.value === 'denied') return noPlaceFrom('blocked')
    const seq = ++locateSeq
    locating.value = permission.value === 'granted' ? 'finding' : 'asking'
    if (locating.value === 'finding') startFixDeadline()
    deps.getPosition().then(
      (at) => {
        if (seq !== locateSeq) return
        locationBlocked.value = false
        here.value = { lat: at.lat, lng: at.lng }
        // Everything works from here on: what the place is called is not worth waiting for.
        setPlace({ lat: at.lat, lng: at.lng, label: coordsLabel(at), city: null }, 'device')
      },
      (err: unknown) => {
        if (seq !== locateSeq) return
        noPlaceFrom((err as { code?: unknown } | null)?.code === PERMISSION_DENIED ? 'blocked' : 'noFix')
      },
    )
  }

  function noPlaceFrom(why: 'blocked' | 'noFix') {
    const onTheWay = findingOnTheWay.value
    stopFinding()
    if (why === 'blocked') locationBlocked.value = true
    else placeError.value = { kind: 'noFix', typed: '' }
    if (onTheWay) go('where', { replace: true })
  }

  /** "Type a place instead". */
  function stopFinding() {
    locateSeq++
    clearTimeout(fixTimer)
    locating.value = 'no'
  }

  function leavePlaceForm() {
    stopFinding()
    placeAbort?.abort()
    placeAbort = null
    placeBusy.value = false
    placeError.value = null
    choices.value = null
  }

  async function typePlace(text: string) {
    const query = text.trim().slice(0, 200)
    leavePlaceForm()
    typed.value = query
    if (!query) {
      placeError.value = { kind: 'empty', typed: '' }
      return
    }
    const abort = (placeAbort = new AbortController())
    placeBusy.value = true
    let results: NamedLocation[] = []
    try {
      results = (await deps.api.searchLocations(query, abort.signal)).results
    } catch (err) {
      if (abort.signal.aborted) return
      if (!(err instanceof ApiError && err.code === 'location_not_found')) {
        placeBusy.value = false
        placeError.value = { kind: 'failed', typed: query, failure: failureOf(err) }
        return
      }
    }
    if (abort.signal.aborted) return
    placeBusy.value = false
    if (results.length === 0) placeError.value = { kind: 'missing', typed: query }
    else if (results.length === 1) setPlace(results[0]!)
    else choices.value = results
  }

  /** "Type another place", under several with the same name. */
  function typeAnother() {
    choices.value = null
  }

  function setPlace(next: NamedLocation, source: PlaceSource = 'typed') {
    leavePlaceForm()
    // A day can only be in one area, and what is picked is not thrown away without asking.
    if (!isNear(next)) {
      const words = pendingWords.value
      openLayer(() => {
        sheet.value = 'newDay'
        pendingPlace.value = next
        pendingSource = source
        pendingWords.value = words
      })
      return
    }
    usePlace(next, source)
  }

  function usePlace(next: NamedLocation, source: PlaceSource) {
    const words = pendingWords.value ?? (screen.value === 'pick' ? current.value?.words : undefined)
    pendingWords.value = null
    changePlace(next, source)
    if (words) search(words)
    else if (screen.value === 'where') go('say', { replace: true })
    else closeLayer()
  }

  /** Only the place, and what is known about it. Nobody's list, picks or day. */
  function changePlace(next: NamedLocation, source: PlaceSource) {
    placeSeq++
    place.value = next
    placeSource.value = source
    sources.set(next, source)
    // The clock and the weather belong to the place that was left.
    context.value = null
    zone.value = null
    if (source === 'device') {
      here.value ??= { lat: next.lat, lng: next.lng }
      follow()
      if (isCoordinateLabel(next.label)) void askName(next)
    } else {
      unfollow()
    }
    void loadContext()
  }

  async function askName(at: NamedLocation) {
    const id = placeSeq
    try {
      namePlace(id, (await deps.api.reverseLocation({ lat: at.lat, lng: at.lng })).location)
    } catch {
      // "Near you" is a name too; the position itself is good.
    }
  }

  /** The name comes after the search has begun, so it changes the label and nothing else. */
  function namePlace(id: number, name: { label: string; city?: string | null }) {
    const old = place.value
    if (id !== placeSeq || !old) return
    const named: NamedLocation = { ...old, label: name.label, city: name.city ?? null }
    sources.set(named, placeSource.value)
    place.value = named
    searches.value = searches.value.map((s) => (s.place === old ? { ...s, place: named } : s))
  }

  function startNewDay() {
    const next = pendingPlace.value
    if (!next) return
    const words = pendingWords.value ?? current.value?.words ?? null
    stopRequests()
    picks.value = []
    day.value = null
    dayMode.value = null
    searches.value = []
    n.value = -1
    pendingWords.value = words
    usePlace(next, pendingSource)
  }

  function keepDay() {
    // They have travelled on and mean to stay with this area: from here on it is a place like a typed one.
    if (pendingSource === 'device' && placeSource.value === 'device') {
      placeSource.value = 'typed'
      unfollow()
    }
    closeSheet()
  }

  // — weather, daylight and the clock at the place —
  /** Of the last few places, so that going back to one asks for nothing. */
  let contexts: { at: Coordinates; answer: ContextResponse; since: number }[] = []
  let contextRequest: Promise<void> | null = null

  function loadContext(): Promise<void> {
    const at = place.value
    if (!at) return Promise.resolve()
    const seq = ++contextSeq
    const now = deps.now().getTime()
    const known = contexts.find((c) => distanceMeters(c.at, at) <= SAME_CONTEXT_METERS && now - c.since < CONTEXT_MAX_AGE_MS)
    if (known) {
      contextRequest = null
      useContext(known.answer)
      return Promise.resolve()
    }
    const request = deps.api.context({ lat: at.lat, lng: at.lng }, localNow.value).then(
      (answer) => {
        contexts = [...contexts.slice(-4), { at: { lat: at.lat, lng: at.lng }, answer, since: now }]
        if (seq === contextSeq) useContext(answer)
      },
      // A line that is not there interrupts nobody.
      () => {},
    ).finally(() => {
      if (contextRequest === request) contextRequest = null
    })
    contextRequest = request
    return request
  }

  function useContext(answer: ContextResponse) {
    context.value = answer
    const next = isTimeZone(answer.timeZone) ? answer.timeZone : null
    if (next === zone.value) return
    const before = localNow.value
    zone.value = next
    // Nobody has had time to read the list by the wrong clock.
    if (localNow.value !== before) orderAt.value = chosen.value
  }

  /**
   * Waits, briefly, until we know what time it is at the place. Asking "what is open" by the clock
   * on the visitor's desk gets a certain-looking wrong answer: at 7 AM in Los Angeles every museum
   * in Lisbon was "closed" at 3 in the afternoon. A time the person picked needs no zone, and the
   * device's own clock is right for where the device is.
   */
  async function zoneReady() {
    if (when.value.kind === 'at' || placeSource.value === 'device' || zone.value) return
    let timer: ReturnType<typeof setTimeout> | undefined
    const patience = new Promise<void>((resolve) => (timer = setTimeout(resolve, ZONE_WAIT_MS)))
    // Nothing under way: the last attempt failed, so this is also the moment to ask again.
    await Promise.race([contextRequest ?? loadContext(), patience])
    clearTimeout(timer)
  }

  /** A chosen day that is over: what is asked for next is asked for now. */
  function dropPastTime() {
    if (when.value.kind === 'at' && datePart(when.value.local) < today.value) when.value = { kind: 'now' }
  }

  // — searching —
  function search(words: string) {
    const query = words.trim().slice(0, 200)
    if (!query) return
    const at = place.value
    if (!at) {
      say(query)
      return
    }
    lastWords.value = query
    // "Where I am" is where the person is now, not where they were when they first asked.
    if (placeSource.value === 'device' && here.value && distanceMeters(at, here.value) > MOVED_ON_METERS) {
      pendingWords.value = query
      setPlace({ ...here.value, label: coordsLabel(here.value), city: null }, 'device')
      return
    }

    const list = shown.value
    if (list && current.value?.state !== 'busy' && sameWords(list.words, query) && sameSpot(list.place, at) && sameReach(list.reach, reach.value)) {
      const text = 'These are the places for those words.'
      if (screen.value === 'pick' && current.value === list && sheet.value === null) return tellPlain(text)
      // It is under a search that failed or found nothing, or this is "Say it" again.
      const replace = screen.value !== 'say'
      searches.value = searches.value.slice(0, n.value + 1).filter((s) => s.state === 'ok')
      n.value = searches.value.findIndex((s) => s.id === list.id)
      go('pick', { replace })
      return tellPlain(text)
    }
    startSearch(query)
  }

  function startSearch(words: string, options: { replace?: boolean; before?: Search['before'] } = {}) {
    const last = current.value
    const before = last?.state === 'busy' ? last.before : options.before ?? { reach: reach.value, dayMode: dayMode.value }
    // What is on screen without being a list (looking, failed, nothing found) is not worth a step back.
    const replace = options.replace === true || screen.value === 'where' || (screen.value === 'pick' && last?.state !== 'ok')
    cancelPlan()
    searchAbort?.abort()
    dismissMessage()
    dayError.value = null

    const next: Search = {
      id: ++lastSearchId, words, place: place.value!, reach: reach.value, state: 'busy', venues: [], error: null, travel: null, before,
    }
    searches.value = [...searches.value.slice(0, n.value + 1).filter((s) => s.state === 'ok'), next].slice(-KEPT_LISTS)
    n.value = searches.value.length - 1
    go('pick', { replace })
    announcement.value = `Looking for ${words} ${nearText.value}`
    void runSearch(next)
  }

  const patchSearch = (id: number, patch: Partial<Search>) => {
    searches.value = searches.value.map((s) => (s.id === id ? { ...s, ...patch } : s))
  }

  /** A place with no name is sent without one: the label is read by the language model, and coordinates are not a name. */
  const labelled = (at: NamedLocation) => ({ lat: at.lat, lng: at.lng, ...(isCoordinateLabel(at.label) ? {} : { label: at.label.slice(0, 120) }) })

  async function runSearch(asked: Search) {
    const abort = (searchAbort = new AbortController())
    startSlow()
    await zoneReady()
    if (abort.signal.aborted) return
    dropPastTime()
    try {
      const { venues } = await deps.api.searchVenues({
        location: labelled(place.value!),
        localTime: chosen.value,
        radius: reachRadius(asked.reach),
        query: asked.words,
        timeFormat: timeFormat.value,
      }, abort.signal)
      if (abort.signal.aborted) return
      // Finding nothing is an answer, not a failure.
      patchSearch(asked.id, { state: venues.length > 0 ? 'ok' : 'empty', venues })
      orderAt.value = chosen.value
      announcement.value = venues.length > 0
        ? `${plural(venues.length, 'place')} found. Pick the places you like.`
        : `Nothing for "${asked.words}" within a ${reachText(asked.reach)}`
      if (venues.length > 0) void loadTravel(asked.id)
    } catch (err) {
      if (abort.signal.aborted) return
      patchSearch(asked.id, { state: 'failed', error: failureOf(err) })
      announcement.value = `${problem.value?.title ?? ''} ${problem.value?.text ?? ''}`.trim()
    } finally {
      if (searchAbort === abort) {
        searchAbort = null
        endSlow()
      }
    }
  }

  /** Quiet: until it is there, and if it never comes, the reckoned times stand. */
  async function loadTravel(id: number) {
    const list = searches.value.find((s) => s.id === id)
    if (!list) return
    try {
      const { results } = await deps.api.travelTimes({
        origin: { lat: list.place.lat, lng: list.place.lng },
        mode: list.reach.mode,
        destinations: list.venues.slice(0, 25).map((v) => ({ id: v.id, lat: v.location.lat, lng: v.location.lng })),
      })
      patchSearch(id, { travel: Object.fromEntries(results.map((r) => [r.id, r])) })
    } catch {
      // As above.
    }
  }

  /** The next distance further out, for a search that found nothing. */
  function widen() {
    const found = current.value
    if (found?.state !== 'empty' || !wider.value) return
    const before = { reach: reach.value, dayMode: dayMode.value }
    reach.value = wider.value
    dayMode.value = null
    savePrefs()
    startSearch(found.words, { replace: true, before })
  }

  /** What failed, once more, in the same place. */
  function retry() {
    if (retryIn.value > 0) return
    if (dayError.value) {
      if (screen.value === 'day') void plan('day')
      else openDay()
    } else if (current.value?.state === 'failed') {
      startSearch(current.value.words, { replace: true, before: current.value.before })
    } else if (placeError.value?.kind === 'failed') {
      void typePlace(placeError.value.typed)
    } else if (placeError.value?.kind === 'noFix') {
      useDevice()
    }
  }

  /** "Stop", and Back while something is under way. What was there before is there again. */
  function stop() {
    if (dayWork.value === 'making' && planFrom === 'day') {
      cancelPlan()
      tellPlain('Nothing changed.')
    } else if (isBusy()) {
      // The step back puts everything in its place (`apply`). Until it has arrived, no answer counts.
      searchAbort?.abort()
      planAbort?.abort()
      stopFinding()
      goBack({ applied: false })
    } else if (locating.value !== 'no') {
      stopFinding()
    }
  }

  /** What a person stops waiting for by going somewhere else. Changes by hand go on: they are made already. */
  function cancelWork() {
    leavePlaceForm()
    pendingWords.value = null
    cancelSearch()
    cancelPlan()
  }

  function cancelSearch() {
    const busy = current.value
    searchAbort?.abort()
    searchAbort = null
    if (busy?.state !== 'busy') return
    endSlow()
    searches.value = searches.value.filter((s) => s !== busy)
    n.value = searches.value.length - 1
    if (!sameReach(reach.value, busy.before.reach)) {
      reach.value = busy.before.reach
      savePrefs()
    }
    dayMode.value = busy.before.dayMode
  }

  function cancelPlan() {
    if (dayWork.value !== 'making') return
    planAbort?.abort()
    planAbort = null
    dayWork.value = 'none'
    endSlow()
    dropDraft()
    // Asked for by a new time or another way to get around: the old day is the day again.
    if (planFrom === 'day' && day.value) {
      when.value = day.value.basis.when
      dayMode.value = day.value.basis.mode === reach.value.mode ? null : day.value.basis.mode
    }
  }

  // — the choices behind the cells —
  /** False = that time is over. */
  function setWhen(next: When): boolean {
    if (next.kind === 'at' && (!isLocalTime(next.local) || hasPassed(next.local, localNow.value))) return false
    const again = sameWhen(when.value, next) && !startLate.value
    when.value = next
    orderAt.value = chosen.value
    closeLayer()
    if (screen.value === 'day' && day.value && (!again || dayChanged.value)) void plan('day')
    return true
  }

  function setReach(next: Reach) {
    const before = { reach: reach.value, dayMode: dayMode.value }
    if (sameReach(next, reach.value)) return closeLayer()
    reach.value = next
    dayMode.value = null
    savePrefs()
    const words = screen.value === 'pick' ? current.value?.words : undefined
    if (words) startSearch(words, { before })
    else closeLayer()
  }

  function setDayMode(next: TravelMode) {
    closeLayer()
    if (next === mode.value && !dayChanged.value) return
    dayMode.value = next === reach.value.mode ? null : next
    if (day.value) void plan('day')
  }

  // — picking —
  function togglePick(venue: Venue) {
    dismissMessage()
    if (isPicked(venue.id)) {
      picks.value = picks.value.filter((v) => v.id !== venue.id)
      announcement.value = `${venue.name} taken out. ${plural(picks.value.length, 'place')} in your day.`
      return
    }
    if (statusNow(venue).kind === 'closed') return
    if (picks.value.length >= MAX_STOPS) {
      tellPlain(`A day holds ${MAX_STOPS} places. Take one out first.`)
      return
    }
    picks.value = [...picks.value, venue]
    announcement.value = `${venue.name} added. ${plural(picks.value.length, 'place')} in your day.`
  }

  // — the day —
  /** Shows it, working it out first when it is not (or no longer) the day for what is picked. */
  function openDay() {
    if (!canPlan.value) return
    if (screen.value === 'day') {
      closeLayer()
      if (dayChanged.value) void plan('day')
      return
    }
    const upToDate = day.value !== null && !dayChanged.value
    cancelSearch()
    dismissMessage()
    dayError.value = null
    go('day')
    if (!upToDate) void plan('list')
  }

  function makeDay() {
    return plan(screen.value === 'day' ? 'day' : 'list')
  }

  async function plan(from: 'list' | 'day') {
    if (!place.value || !canPlan.value) return
    cancelEditRequest()
    planAbort?.abort()
    const abort = (planAbort = new AbortController())
    planFrom = from
    dayWork.value = 'making'
    dayError.value = null
    dismissMessage()
    startSlow()
    dropPastTime()
    const old = day.value
    /** The order the person made, with what they tapped a moment ago in it. */
    const order = draft.value?.order ?? old?.response.stops.map((stop) => stop.id) ?? []
    const own = draft.value !== null || old?.own === true
    const stays = draft.value?.dwell ?? old?.dwell ?? {}
    announcement.value = `Putting your ${plural(picks.value.length, 'place')} in order`

    await zoneReady()
    if (abort.signal.aborted) return
    const at = place.value
    const asked = chosen.value
    const basis = basisNow(at)
    const dwell = without(stays, isPicked)
    // The person's order stands as long as the places are the same. One place has only one order.
    const asBefore = own && sameList([...order].sort(), basis.ids)
    const keepOrder = asBefore || picks.value.length === 1
    const intended = new Map(old?.response.stops.map((stop) => [stop.id, stop.intendedMinutes]))
    const stops = asBefore ? order.map((id) => picks.value.find((v) => v.id === id)!) : picks.value
    try {
      const response = await deps.api.planDay({
        origin: labelled(at),
        localTime: asked,
        mode: mode.value,
        timeFormat: timeFormat.value,
        ...(keepOrder ? { keepOrder } : {}),
        // Without the model there is no advice on how long to stay, so every stay goes along.
        stops: stops.map((v) => stopRequest(v, asked, dwell[v.id] ?? (keepOrder ? intended.get(v.id) : undefined))),
      }, abort.signal)
      if (abort.signal.aborted) return
      draft.value = null
      editBase = null
      day.value = { response: withNotes(response, old?.response), basis, place: at, dwell, own: asBefore, asked, started: false }
      dayWork.value = 'none'
      announcement.value = `Your day is ready. ${plural(response.stops.length, 'stop')}, back at ${show12(response.endTime)}.`
    } catch (err) {
      if (abort.signal.aborted) return
      const failure = failureOf(err)
      dayWork.value = 'none'
      dropDraft()
      // Without an old day there is nothing to show here: back to the list, and said there.
      if (day.value === null && screen.value === 'day') goBack({ applied: false, then: () => (dayError.value = failure) })
      else dayError.value = failure
      announcement.value = `I couldn't plan your day. ${reasonText(failure)}`
    } finally {
      if (planAbort === abort) {
        planAbort = null
        endSlow()
      }
    }
  }

  // — changing the day by hand —
  function cancelEditRequest() {
    clearTimeout(editTimer)
    editAbort?.abort()
    editAbort = null
    if (dayWork.value === 'measuring') dayWork.value = 'none'
  }

  /** Taps nobody confirmed are undone, with the picks that went with them. */
  function dropDraft() {
    if (editBase) picks.value = editBase.picks
    editBase = null
    draft.value = null
  }

  /**
   * Drawn at once from what is known; sent when no more taps come for half a second. `change` gets
   * the order and the stays as they are on screen and says how they are to be, or null for "not possible".
   */
  function edit(id: string, change: (order: string[], dwell: Record<string, number>) => { order: string[]; dwell: Record<string, number> } | null, text: (order: string[]) => string) {
    const of = day.value
    if (!of || !canEdit.value) return
    const next = change(draft.value?.order ?? of.response.stops.map((stop) => stop.id), draft.value?.dwell ?? of.dwell)
    if (!next) return
    const base = (editBase ??= { day: of, picks: picks.value })
    cancelEditRequest()
    const after = picks.value.filter((v) => next.order.includes(v.id))
    const said = text(next.order)

    if (next.order.length === 0) {
      draft.value = null
      editBase = null
      picks.value = after
      day.value = null
      // The step before: the list it came from, or the question when there is none.
      if (shown.value) orderAt.value = chosen.value
      go(shown.value ? 'pick' : 'say', { replace: true })
      tell({ text: `${said} Your day is empty.`, undo: () => putBack(base, true), seconds: null })
      return
    }
    send(base, next, after, said, id, EDIT_WAIT_MS)
  }

  function send(base: { day: Day; picks: Venue[] }, next: { order: string[]; dwell: Record<string, number> }, after: Venue[], said: string, id: string, wait: number) {
    editBase = base
    draft.value = next
    picks.value = after
    dayWork.value = 'measuring'
    tell({ text: said, undo: () => putBack(base, false), seconds: null, stopId: id })
    editTimer = setTimeout(async () => {
      const abort = (editAbort = new AbortController())
      const { response: old, basis, asked } = base.day
      const intended = new Map(old.stops.map((stop) => [stop.id, stop.intendedMinutes]))
      const saying = message.value
      try {
        const response = await deps.api.planDay({
          origin: { ...basis.place },
          localTime: asked,
          mode: basis.mode,
          timeFormat: timeFormat.value,
          keepOrder: true,
          stops: next.order.map((stop) => stopRequest(after.find((v) => v.id === stop)!, asked, next.dwell[stop] ?? intended.get(stop))),
        }, abort.signal)
        if (abort.signal.aborted) return
        day.value = {
          ...base.day, response: withNotes(response, old), dwell: next.dwell, own: true, basis: { ...basis, ids: [...next.order].sort() },
        }
        draft.value = null
        editBase = null
        dayWork.value = 'none'
        // Gone by now, when the person went on to something else.
        if (message.value === saying && saying) tell({ ...saying, text: `${said} Back at ${show12(response.endTime)}.` })
      } catch (err) {
        if (abort.signal.aborted) return
        failureOf(err)
        dayWork.value = 'none'
        dropDraft()
        tell({
          text: "That change didn't work. Your day is as it was.",
          retry: () => {
            if (day.value === base.day && dayWork.value === 'none') send(base, next, after, said, id, 0)
          },
          seconds: null,
          stopId: id,
        })
      } finally {
        if (editAbort === abort) editAbort = null
      }
    }, wait)
  }

  /** Undo: nothing is asked, because the day from before is still known. */
  function putBack(before: { day: Day | null; picks: Venue[] }, showIt: boolean) {
    cancelEditRequest()
    editBase = null
    draft.value = null
    picks.value = before.picks
    day.value = before.day
    dismissMessage()
    announcement.value = 'Your day is as it was.'
    if (showIt && day.value) go('day')
  }

  const nameOf = (id: string) => day.value?.response.stops.find((stop) => stop.id === id)?.name ?? ''

  /** `by` is ±15 minutes. */
  function changeStay(id: string, by: number) {
    const row = stopRows.value.find((r) => r.stop.id === id)
    if (!row || (by > 0 && !row.canStayLonger)) return
    const stay = Math.min(STAY_MAX, Math.max(STAY_MIN, row.stay + Math.sign(by) * STAY_STEP))
    if (stay === row.stay) return
    const name = nameOf(id)
    edit(id, (order, dwell) => ({ order, dwell: { ...dwell, [id]: stay } }), () => `${formatMinutes(stay)} at ${name}.`)
  }

  function moveTo(id: string, target: (index: number) => number) {
    const name = nameOf(id)
    edit(id, (order, dwell) => {
      const index = order.indexOf(id)
      const to = target(index)
      if (index < 0 || to === index || to < 0 || to >= order.length) return null
      const next = order.filter((other) => other !== id)
      next.splice(to, 0, id)
      return { order: next, dwell }
    }, (order) => `${name} is now stop ${order.indexOf(id) + 1}.`)
  }

  const moveStop = (id: string, by: 1 | -1) => moveTo(id, (index) => index + by)
  const goFirst = (id: string) => moveTo(id, () => 0)

  function removeStop(id: string) {
    const name = nameOf(id)
    if (editStopId.value === id && (draft.value?.order ?? day.value?.response.stops ?? []).length > 1) closeLayer()
    edit(id, (order, dwell) => (order.includes(id) ? { order: order.filter((other) => other !== id), dwell: without(dwell, (other) => other !== id) } : null),
      () => `${name} removed.`)
  }

  /** "Start from now", for a day that was to start a while ago. */
  function startFromNow() {
    when.value = { kind: 'now' }
    void plan('day')
  }

  /** Somebody asked for the way: this day is under way, whatever the clock says. */
  function setOff() {
    if (day.value && !day.value.started) day.value = { ...day.value, started: true }
  }

  // — sharing —
  /** A link to the stops and their times. The same day gets the same link. Null = it did not work, which has been said. */
  async function makeLink(): Promise<{ url: string; until: string } | null> {
    const of = day.value
    if (!of || linking.value) return null
    if (link.value?.of === of.response) return link.value
    linking.value = true
    dismissMessage()
    try {
      const { sharedPlan } = await deps.api.sharePlanLink(dayTexts.value!.title, sharedDayFrom(of.response, of.basis.zone ?? zone.value))
      link.value = { url: sharedPlan.shareUrl, until: monthDay(datePart(toLocalTime(new Date(sharedPlan.expiresAt)))), of: of.response }
      return link.value
    } catch (err) {
      tell({ text: `I couldn't make the link. ${reasonText(failureOf(err))}`, retry: () => void makeLink(), seconds: null })
      return null
    } finally {
      linking.value = false
    }
  }

  async function savePdf() {
    const of = day.value
    if (!of || exporting.value) return
    exporting.value = true
    dismissMessage()
    try {
      const file = await deps.api.planPdf({
        units: units.value, timeFormat: timeFormat.value, locationLabel: (longName(dayPlace.value) ?? 'My day').slice(0, 120), plan: of.response,
      })
      deps.saveFile?.(file.blob, file.filename ?? `odyssey-day-${of.response.date}.pdf`)
    } catch (err) {
      tell({ text: `I couldn't make the PDF. ${reasonText(failureOf(err))}`, retry: () => void savePdf(), seconds: null })
    } finally {
      exporting.value = false
    }
  }

  // — the day kept on this device —
  function keep() {
    // Only what is certain: a search or a plan under way, or a tap that is not confirmed, is not.
    if (!ready.value || searching.value || dayWork.value !== 'none') return
    if (!place.value || picks.value.length === 0) {
      // Quietly, and only what this page put there: another tab may hold a day of its own.
      if (kept.value) deps.dayStore.clear()
      kept.value = null
      return
    }
    const stored: StoredDay = {
      version: STORED_DAY_VERSION,
      changedAt: deps.now().toISOString(),
      picks: picks.value, day: day.value, place: place.value, placeSource: placeSource.value, zone: zone.value,
      when: when.value, reach: reach.value, dayMode: dayMode.value,
    }
    kept.value = deps.dayStore.save(stored) ? stored : null
  }

  function restore(stored: StoredDay) {
    place.value = stored.place
    placeSource.value = stored.placeSource
    sources.set(stored.place, stored.placeSource)
    zone.value = isTimeZone(stored.zone) ? stored.zone : null
    when.value = stored.when
    reach.value = readReach(stored.reach) ?? DEFAULT_REACH
    dayMode.value = stored.dayMode
    picks.value = stored.picks
    day.value = stored.day
    kept.value = stored
    screen.value = stored.day && !dayChanged.value ? 'day' : 'say'
  }

  /** "Clear my day". Undo brings it back as long as the message is there. */
  function clearDay() {
    const base = editBase ?? { day: day.value, picks: picks.value }
    if (base.picks.length === 0 && !base.day) return
    const before = { when: when.value, dayMode: dayMode.value }
    stopRequests()
    picks.value = []
    day.value = null
    dayMode.value = null
    when.value = { kind: 'now' }
    dayError.value = null
    link.value = null
    go('say', { replace: true })
    tell({
      text: 'Your day is cleared.',
      undo: () => {
        when.value = before.when
        dayMode.value = before.dayMode
        putBack(base, true)
      },
      seconds: null,
    })
  }

  /** Somebody signed out: this browser may be somebody else's next. Nothing of the day stays, here or in storage. */
  function forgetDay() {
    stopRequests()
    leavePlaceForm()
    unfollow()
    dismissMessage()
    placeSeq++
    contextSeq++
    picks.value = []
    day.value = null
    dayMode.value = null
    when.value = { kind: 'now' }
    place.value = null
    here.value = null
    zone.value = null
    context.value = null
    contexts = []
    searches.value = []
    n.value = -1
    lastWords.value = ''
    typed.value = ''
    pendingWords.value = null
    pendingPlace.value = null
    dayError.value = null
    link.value = null
    announcement.value = ''
    deps.dayStore.clear()
    kept.value = null
    // On a trip's page the address is not ours to change; only a sheet over it can be.
    if (onPage || hasLayer()) {
      const layered = hasLayer()
      closeLayers()
      screen.value = 'say'
      if (onPage) trail.replace(entry())
      else if (layered) goBack({ applied: true })
    } else {
      screen.value = 'say'
    }
  }

  function stopRequests() {
    cancelSearch()
    planAbort?.abort()
    planAbort = null
    cancelEditRequest()
    editBase = null
    draft.value = null
    dayWork.value = 'none'
    endSlow()
  }

  // — settings —
  function savePrefs() {
    deps.prefs.save({ units: units.value, timeFormat: timeFormat.value, temperatureUnit: temperatureUnit.value, reach: reach.value })
  }

  function setUnits(next: Units) {
    units.value = next
    savePrefs()
  }

  function setTimeFormat(next: TimeFormat) {
    timeFormat.value = next
    savePrefs()
  }

  function setTemperatureUnit(next: TemperatureUnit) {
    temperatureUnit.value = next
    savePrefs()
  }

  // — the person's own pin —
  /** Follows the device while Odyssey is on screen. Only the pin moves: a walk is not a new request. */
  function follow() {
    if (stopWatchingPosition || !deps.watchPosition || permission.value === 'denied') return
    stopWatchingPosition = deps.watchPosition(
      (fix) => {
        if (!here.value || distanceMeters(here.value, fix) >= MIN_MOVE_METERS) here.value = { lat: fix.lat, lng: fix.lng }
      },
      (err) => {
        if ((err as { code?: unknown } | null)?.code === PERMISSION_DENIED) unfollow()
      },
    )
  }

  function unfollow() {
    stopWatchingPosition?.()
    stopWatchingPosition = null
  }

  // — beginning —
  /** The clock moves on. Texts follow it; the day does not. */
  function tick(now: Date = deps.now()) {
    clock.value = now
  }

  /** Once, in the browser: what is kept on this device, before anything is shown. It asks for no location and no search. */
  function start() {
    if (ready.value) return
    tick()
    const locale = deps.locale?.()
    const prefs = deps.prefs.load()
    units.value = prefs?.units ?? defaultUnits(locale)
    timeFormat.value = prefs?.timeFormat ?? defaultTimeFormat(locale)
    temperatureUnit.value = prefs?.temperatureUnit ?? defaultTemperatureUnit(locale)
    reach.value = prefs?.reach ?? DEFAULT_REACH

    const stored = deps.dayStore.load()
    if (stored && isOver(stored, deps.now())) deps.dayStore.clear()
    else if (stored) restore(stored)
    orderAt.value = chosen.value
    ready.value = true

    trail.listen(show)
    deps.watchPermission?.(onPermission)
    // Gathered: one event can change several of these.
    watch([picks, day, place, when, reach, dayMode, zone, searching, dayWork], keep)
    void deps.api.warmUp()
    if (place.value) {
      if (isCoordinateLabel(place.value.label)) void askName(place.value)
      void loadContext()
    }
  }

  /** The page with the three steps is on screen: from here on Back has somewhere to go. */
  function enter() {
    onPage = true
    const at = trail.current()
    // Reached by Back or Forward: `show` tells of it, before or after this.
    if (at?.run === run) return
    away = false
    const present = screen.value === 'where' ? 'say' : screen.value
    closeLayers()
    // "Say it" lies under everything, so that Back from a restored day goes there and not away.
    screen.value = 'say'
    trail.replace({ run, screen: 'say', n: 0, open: false, edit: false, sheet: null })
    if (present !== 'say') go(present)
  }

  /** Another page took over (a trip, the privacy text). What is under way goes on. */
  function leave() {
    onPage = false
    away = true
  }

  return {
    // state
    ready, screen, sheet, place, placeSource, zone, locating, locationBlocked, permission, choices, placeError, placeBusy, typed, pendingWords, pendingPlace,
    here, when, reach, dayMode, searches, n, picks, openVenueId, editStopId, day, draft, dayWork, dayError, groupPlan, message, announcement, slow, link,
    linking, exporting, context, units, timeFormat, temperatureUnit,
    // derived
    localNow, today, chosen, zoneDiffers, placeName, whereText, nearText, whenCell, howFarText, mode, current, shown, searching, wordsOnScreen, fieldWords,
    ideas, sortedVenues, earlierPicks, rows, earlierRows, pickNote, wider, canPlan, canEdit, canOpen, dayChanged, nextStop, startLate, stopRows, dayTexts,
    dayPlace, weatherLine, path, mapPoints, retryIn, problem, placeErrorText, bar, barKind, mainAction, keptUntil,
    // events
    start, enter, leave, tick, show, goTo, openSheet, closeSheet, escape, say, search, stop, widen, retry, useDevice, stopFinding, typePlace, typeAnother,
    setPlace, namePlace, startNewDay, keepDay, setWhen, setReach, setDayMode, togglePick, openRow, openStop, openDay, makeDay, changeStay, moveStop, goFirst,
    removeStop, undo, startFromNow, setOff, makeLink, savePdf, clearDay, forgetDay, tell, dismissMessage, setUnits, setTimeFormat, setTemperatureUnit, follow,
    unfollow,
  }
}

export type Planner = ReturnType<typeof createPlanner>
