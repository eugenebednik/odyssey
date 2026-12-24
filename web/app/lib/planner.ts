import { computed, ref, shallowRef, watch } from 'vue'
import type {
  ContextResponse, Coordinates, NamedLocation, PlanResponse, PlanStop, PlanStopRequest, TravelMode, TravelTimeResult, TripPlan, Venue,
} from '~/types/api'
import {
  defaultTemperatureUnit, defaultUnits, directionsUrl, formatDistance, formatMinutes, plural, ratingText, startText, travelText, unitFor, weatherText,
  whenInSentence, whenText, yourPlaces, type TemperatureUnit, type Units,
} from '~/utils/format'
import { sortVenues, statusOf, statusText, windowsOn, type PlaceStatus } from '~/utils/hours'
import {
  addDays, datePart, defaultTimeFormat, formatClock, formatClockRange, formatDate, hasPassed, hhmmToMinutes, isLocalTime, isTimeZone, joinLocalTime, minutesOfDay,
  monthDay, timePart, toLocalTime, type LocalTime, type TimeFormat,
} from '~/utils/time'
import { ApiError, type ApiClient } from './apiClient'
import { isFarFrom, isSameDay, legBetween, minutesInto, nextStopIndex, sharedDayFrom, stopRequest, timeline, withNotes } from './dayPlan'
import { isOver, keptUntil as keptUntilDate, NOT_KEPT, STORED_DAY_VERSION, type DayStore, type StoredDay } from './dayStore'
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

interface PlanHow {
  /** Also the stops that are over: somebody wants them again, as they were before they were left out. */
  again?: Made
  /** "Start from now": all of it, from the beginning. */
  anew?: boolean
}

/** The places a day is made of, and what the person has made of them by hand. */
interface Made {
  picks: Venue[]
  order: string[]
  own: boolean
  stays: Record<string, number>
  /** The answer it was: how long each stop was meant to take, and its note. */
  response?: PlanResponse
  /** "Put it back", to be offered once more when putting it back is stopped. */
  offer?: Message
}

/** The order and the stays as they were tapped, until the server has answered. */
export interface Draft {
  order: string[]
  dwell: Record<string, number>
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
  /** About the person's own day: only the three steps show it, not a sent day or a group trip. */
  own?: boolean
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
  /** "12:51 – 1:36 PM", and ", done" once it is over. */
  time: string
  done: boolean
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
  /** The server's sentence, and the one thing that puts it right, if there is one. */
  warning: string | null
  warningFix: 'goFirst' | 'anotherTime' | 'remove' | null
  open: boolean
  /** From the stop before it, or from the start. */
  directions: string
}

export type BarKind =
  | 'none' // only words: too few places, or nothing further to try
  | 'stop' | 'retry' | 'widen' | 'anotherDay' | 'plan' | 'back' | 'update'

export interface Bar {
  kind: BarKind
  text: string
  /** One thing glows per screen. */
  glows: boolean
}

export type MainAction =
  | { kind: 'stop' | 'retry' | 'update' | 'newDay' | 'sendToGroup' | 'share'; text: string }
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
/** This long after "Leave", a day for now that nobody has started is late. A chosen time this long ago is over. */
const LATE_MINUTES = 20
/** How long a search waits for the device, when it is allowed to look and the last position is from an earlier visit. */
export const FRESH_FIX_MS = 5_000
/** When everything is closed: so many days ahead are looked at, each at this time. */
const DAYS_AHEAD = 6
const MORNING = '10:00'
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

/** The answer about the clock at a place, for as long as anybody should be kept waiting for it. */
export async function waitForZone(asked: Promise<unknown>): Promise<void> {
  let timer: ReturnType<typeof setTimeout> | undefined
  const patience = new Promise<void>((resolve) => (timer = setTimeout(resolve, ZONE_WAIT_MS)))
  await Promise.race([asked, patience])
  clearTimeout(timer)
}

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
  /** What was typed on "Say it" and not searched for yet; null = nothing was. In memory only. */
  const typedWords = ref<string | null>(null)
  /** Whole places, in the order they were added. */
  const picks = shallowRef<Venue[]>([])
  const openVenueId = ref<string | null>(null)
  const editStopId = ref<string | null>(null)
  /** The places picked in another search are listed. */
  const earlierOpen = ref(false)

  const day = shallowRef<Day | null>(null)
  /** Taps on the day that the server has not answered yet. */
  const draft = shallowRef<Draft | null>(null)
  const dayWork = ref<'none' | 'making' | 'measuring'>('none')
  const dayError = shallowRef<ApiFailure | null>(null)
  /** The trip this person hosts: the day its group sees, and its last one. Told by the trip store. */
  const groupPlan = shallowRef<{ plan: TripPlan | null; lastDay: string | null } | null>(null)

  const message = shallowRef<Message | null>(null)
  /** For the one polite live region. */
  const announcement = ref('')
  /** A search or a plan is taking its time. */
  const slow = ref(false)
  const link = shallowRef<{ url: string; until: string; of: PlanResponse } | null>(null)
  const linking = ref(false)
  const exporting = ref(false)
  const kept = shallowRef<StoredDay | null>(null)
  /** How many days were worked out. A new one is read from its top; one that was changed by hand stays where it is. */
  const plans = ref(0)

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
  let planHow: PlanHow = {}
  /** What it was asked for with: the last choice of the person, whatever becomes of the plan. */
  let planWanted: { when: When; dayMode: TravelMode | null } | null = null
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
  /** One of the three steps is on screen, and not a trip or a text. */
  const onSteps = ref(false)
  /** Another page was on screen since. The step a person comes back to is then no repeat. */
  let away = false
  /** Odyssey is not on screen, and how often it was not so far. */
  let hidden = false
  let timesHidden = 0
  const waitingForScreen: (() => void)[] = []
  /** Which row and which stop were open, for Forward. */
  let lastRow: string | null = null
  let lastStop: string | null = null

  // — derived: the clock at the place —
  const localNow = computed<LocalTime>(() => toLocalTime(clock.value, zone.value))
  const today = computed(() => datePart(localNow.value))
  /** The time it is all about. */
  const chosen = computed<LocalTime>(() => (when.value.kind === 'at' ? when.value.local : localNow.value))
  /** Whether that is the clock there. The device's own is right for where the device is, and for nowhere else. */
  const clockKnown = computed(() => place.value === null || placeSource.value === 'device' || zone.value !== null)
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
  /** On "Your day" it says when that day starts, until another time has been chosen for it. */
  const dayCell = computed(() => {
    const of = day.value
    if (!of || !sameWhen(when.value, of.basis.when)) return whenCell.value
    const { date, startTime } = of.response
    return { text: startText(joinLocalTime(date, startTime), localNow.value, timeFormat.value), planned: of.basis.when.kind === 'at' || date !== today.value }
  })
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
  const fieldWords = computed(() => typedWords.value ?? (picks.value.length > 0 ? '' : lastWords.value))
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
  /** All that is picked, for "Say it", where no list is on screen. */
  const pickedRows = computed(() => picks.value.map((venue, i) => rowOf(venue, i + 1, searches.value.find((s) => s.venues.some((v) => v.id === venue.id)) ?? null)))
  /** Nothing on the list can be visited then, and what is picked makes no day either. */
  const allClosed = computed(() => rows.value.length > 0 && picks.value.length < MIN_STOPS && day.value === null && rows.value.every((row) => !row.canAdd))
  /** Under the heading of the list, when the hours are not about right now or right here, or when most is closed. */
  const pickNote = computed<{ text: string; link: string | null } | null>(() => {
    const link = 'Choose a day'
    if (when.value.kind === 'at') {
      const text = `Hours are for ${whenInSentence(when.value.local, localNow.value, timeFormat.value)}.`
      return allClosed.value ? { text: `${text} These places are closed then.`, link } : { text, link: null }
    }
    if (allClosed.value) return { text: 'These places are closed now.', link }
    const closed = rows.value.filter((row) => !row.canAdd).length
    if (closed > 0 && closed * 2 >= rows.value.length) return { text: 'Most of these are closed now. Planning ahead?', link }
    return zoneDiffers.value ? { text: `It's ${show12(timePart(localNow.value))} there now. Planning ahead?`, link } : null
  })
  /** With everything closed: the first day after this one on which, in the morning, two of these can be visited, or at least one. */
  const openAgain = computed<LocalTime | null>(() => {
    if (!allClosed.value) return null
    const mornings = Array.from({ length: DAYS_AHEAD }, (_, i) => addDays(datePart(chosen.value), i + 1))
    const openOn = (date: string) => rows.value.filter((row) => statusOf(row.venue, date, hhmmToMinutes(MORNING)).kind !== 'closed').length
    const date = mornings.find((d) => openOn(d) >= MIN_STOPS) ?? mornings.find((d) => openOn(d) > 0)
    return date ? joinLocalTime(date, MORNING) : null
  })
  /** Said before a day is planned with them: picked for another time than the one chosen now. */
  const closedPicks = computed<string | null>(() => {
    const closed = picks.value.filter((venue) => statusNow(venue).kind === 'closed')
    if (closed.length === 0) return null
    const then = when.value.kind === 'at' ? 'then' : 'now'
    if (closed.length === 1) return `${closed[0]!.name} is closed ${then}.`
    return closed.length === picks.value.length ? `Your ${closed.length} places are closed ${then}.` : `${closed.length} of your ${picks.value.length} places are closed ${then}.`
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
  /** Where a link for directions begins. Null = where the device is: Google finds that out for itself, and it stays out of the link. */
  const linkStart = computed(() => {
    const at = dayPlace.value
    const source = at === place.value ? placeSource.value : at && sources.get(at)
    return source === 'typed' ? at : null
  })
  /** Its date has passed, and one would be back by now. */
  const dayOver = computed(() => {
    const of = day.value
    if (!of || of.response.date >= today.value) return false
    const last = timeline({ ...of.response, stops: [...of.response.stops, { arrive: of.response.endTime }] }).at(-1)!
    return minutesInto(of.response.date, localNow.value) >= last.arrive
  })
  /** Made for now, not started, and "Leave" is well over. */
  const notSetOff = computed(() => {
    const of = day.value
    return of !== null && of.basis.when.kind === 'now' && !of.started
      && minutesInto(of.response.date, localNow.value) > hhmmToMinutes(of.response.startTime) + LATE_MINUTES
  })
  /** The same, to be said. The day never moves by itself. */
  const startLate = computed(() => notSetOff.value && !dayOver.value && dayWork.value === 'none')
  /** The stops whose end has passed. A day that nobody has set off for has none. */
  const doneStops = computed<string[]>(() => {
    const of = day.value
    if (!of || notSetOff.value) return []
    const now = minutesInto(of.response.date, localNow.value)
    const times = timeline(of.response)
    return of.response.stops.filter((_, i) => times[i]!.depart <= now).map((stop) => stop.id)
  })
  /** Closed by then, or not open yet. */
  const isShut = (status: PlaceStatus | null) => status?.kind === 'closed' || status?.kind === 'later'
  /** Not one of them can be visited when one would get there. */
  const nothingOpen = computed(() => {
    const of = day.value
    if (!of) return false
    const times = timeline(of.response)
    return of.response.stops.every((stop, i) => isShut(statusAt(picks.value.find((v) => v.id === stop.id), of.response.date, times[i]!.arrive)))
  })

  /** The stops as they were tapped, with the times the server last gave: it alone reckons times. */
  const stopRows = computed<StopRow[]>(() => {
    const of = day.value
    const start = dayPlace.value
    if (!of || !start) return []
    const { response } = of
    const byId = new Map(response.stops.map((stop) => [stop.id, stop]))
    const order = draft.value?.order ?? response.stops.map((stop) => stop.id)
    const times = new Map(timeline(response).map((t, i) => [response.stops[i]!.id, t]))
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
      const done = !dim && doneStops.value.includes(id)
      return {
        stop, number: i + 1, dim, stay, warning, done,
        leg: leg && { ...leg, text: `${travelText(leg.minutes, response.mode)}, ${formatDistance(leg.meters, unitFor(units.value))}` },
        time: `${formatClockRange(stop.arrive, stop.depart, timeFormat.value)}${done ? ', done' : ''}`,
        stayText: `${formatMinutes(stay)} here${openText(at)}`,
        // Cut short because the place closes: a longer wish would change nothing.
        canStayLonger: stay < STAY_MAX && (changedStay(id) || stop.dwellMinutes >= stop.intendedMinutes),
        canStayShorter: stay > STAY_MIN,
        canGoEarlier: i > 0,
        canGoLater: i < order.length - 1,
        warningFix: warning === null ? null : fixFor(venue, response, at, i),
        open: id === editStopId.value,
        directions: directionsUrl({ ...stop.location, id }, response.mode, previous ? { ...previous.location, id: previous.id } : linkStart.value),
      }
    })
  })

  const statusAt = (venue: Venue | undefined, date: string, minutes: number) =>
    venue ? statusOf(venue, addDays(date, Math.floor(minutes / 1440)), minutes % 1440) : null

  function openText(status: PlaceStatus | null): string {
    if (status === null || isShut(status)) return ''
    if (status.kind === 'unknown') return ', hours unknown'
    if (status.closes) return `, open until ${show12(status.closes)}`
    return status.roundTheClock ? ', open 24 hours' : ', open past midnight'
  }

  /** Open when one gets there: the visit is only cut short, and nothing has to be put right. */
  function fixFor(venue: Venue | undefined, response: PlanResponse, onArrival: PlaceStatus | null, index: number): StopRow['warningFix'] {
    if (onArrival !== null && !isShut(onArrival)) return null
    if (index > 0 && helpsToGoFirst(venue, response, onArrival)) return 'goFirst'
    return nothingOpen.value ? 'anotherTime' : 'remove'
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
      late: dayOver.value
        ? `This day was ${response.date === addDays(today.value, -1) ? 'yesterday' : `on ${formatDate(response.date)}`}.`
        : startLate.value ? `This day was to start at ${show12(response.startTime)}.` : null,
      /** What a trip or a link is called: "A day out, Dec 23". Never the place it starts from, which can be where somebody lives. */
      title: `A day out, ${monthDay(response.date)}`,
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
    const listed = screen.value === 'say' ? null : current.value
    if (searching.value) return button('stop', 'Stop')
    if (listed?.state === 'failed' && !shown.value) return button('retry', 'Try again')
    if (listed?.state === 'empty') {
      return wider.value ? button('widen', `Look within a ${reachText(wider.value)}`) : quiet('Try other words above, or another place.')
    }
    // On "Say it" there is only the day that can be planned already. Once somebody types, "Search" is the next thing.
    if (screen.value === 'say' && !day.value && count < MIN_STOPS) return quiet('')
    // Something else glows already: "Add" of the open row, or "Try again".
    const glows = screen.value === 'say' ? !typedWords.value?.trim() : problem.value === null && !rows.value.some((row) => row.open && row.canAdd && !row.picked)
    if (allClosed.value) {
      const text = openAgain.value && `See what's open ${whenInSentence(openAgain.value, localNow.value, timeFormat.value)}`
      return text ? { kind: 'anotherDay', text, glows } : quiet('Choose another day, or try other words.')
    }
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
    if (dayOver.value) return { kind: 'newDay', text: 'Plan a new day' }
    if (groupPlan.value && !isFarFrom(of.response.date, groupPlan.value) && dayWork.value === 'none' && !isSameDay(of.response, groupPlan.value.plan)) {
      return { kind: 'sendToGroup', text: 'Send the new day to the group' }
    }
    if (deps.touch?.()) {
      const now = minutesInto(of.response.date, localNow.value)
      const number = nextStop.value
      const start = dayPlace.value!
      if (number === null) {
        if (now - timeline(of.response).at(-1)!.depart < HOMEWARD_MINUTES) {
          return { kind: 'directionsBack', text: `Directions back to ${shortName(start) ?? 'the start'}`, url: directionsUrl(start, of.response.mode) }
        }
      } else if (now >= hhmmToMinutes(of.response.startTime) - SOON_MINUTES) {
        const row = stopRows.value[number - 1]
        if (row) {
          // On the way the phone knows best where from. Before setting off from a typed place, the place does.
          return {
            kind: 'directions', text: `Directions to stop ${number}`, number, name: row.stop.name,
            url: directionsUrl({ ...row.stop.location, id: row.stop.id }, of.response.mode, number === 1 ? linkStart.value : null),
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
  /** About the person's own day. */
  const tellOwn = (next: Message) => tell({ ...next, own: true })
  const tellPlain = (text: string) => tellOwn({ text, seconds: PLAIN_MESSAGE_SECONDS })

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
    if (sheet.value === 'where') leavePlaceForm(findingOnTheWay.value)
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

  /** Closes what lies over the screen, at once. What is under way there goes on. */
  function closeLayer(then?: () => void) {
    if (!hasLayer()) {
      then?.()
      return
    }
    closeLayers()
    findOn()
    goBack({ applied: true, then })
  }

  /** "Type a place instead", and then nothing typed: the search on screen still needs a place. */
  function findOn() {
    if (findingOnTheWay.value && locating.value === 'no') useDevice()
  }

  /** It is the step on screen, whatever lies over it. A day that did not come about is none. */
  const isHere = (e: Entry) => e.screen === screen.value
    && (e.screen !== 'pick' || e.n === (current.value?.id ?? 0))
    && (e.screen !== 'day' || day.value !== null || dayWork.value === 'making')

  /** An entry of an earlier load, a list that is not kept any more, the question about a place that is known by now. */
  function canShow(e: Entry): boolean {
    if (e.run !== run) return false
    if (isHere(e)) return true
    switch (e.screen) {
      case 'say': return true
      case 'where': return place.value === null
      case 'day': return day.value !== null
      case 'pick': return searches.value.some((s) => s.id === e.n && s.state !== 'busy' && isNear(s.place))
    }
  }

  /** It is what is on screen already: going there would look as if Back did nothing. */
  const isRepeat = (e: Entry) => !away && !hasLayer() && !e.open && !e.edit && e.sheet === null && isHere(e)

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
    if (onSteps.value || e?.sheet === null) away = false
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
    // Something that only lay over the step was closed or opened: neither stops what is under way.
    const moved = !isHere(e) || (isBusy() && isRepeat(e))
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
    else findOn()
    // Forward: open again what was open, as far as it is still there.
    if (e.open && lastRow && (isPicked(lastRow) || rows.value.some((row) => row.venue.id === lastRow))) openVenueId.value = lastRow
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
  /** What stands in the field of "Say it", before it is searched for. */
  function typeWords(text: string) {
    typedWords.value = text
  }

  /** Somebody said what they feel like. False = there was nothing in it. */
  function say(words: string): boolean {
    const query = words.trim().slice(0, 200)
    if (!query) return false
    lastWords.value = query
    typedWords.value = null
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

  function leavePlaceForm(findOn = false) {
    if (!findOn) stopFinding()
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
      // Put back by "Undo", or by a list from before: where the device was then is not where it is now.
      if (here.value || permission.value === 'granted') follow()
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
    const base = editBase ?? { day: day.value, picks: picks.value }
    cancelSearch()
    const before = { ...base, ...settingsNow(), screen: screen.value, searches: searches.value, n: n.value }
    stopRequests()
    picks.value = []
    day.value = null
    dayMode.value = null
    searches.value = []
    n.value = -1
    pendingWords.value = words
    usePlace(next, pendingSource)
    const name = shortName(next)
    tellOwn({
      text: name ? `New day in ${name}.` : 'New day where you are.',
      undo: () => {
        cancelWork()
        searches.value = before.searches
        n.value = before.n
        settingsBack(before)
        putBack(before, false)
        go(before.screen, { replace: true })
      },
      seconds: null,
    })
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
        // One that does not know the clock there is asked for again the next time.
        if (answer.timeZone) contexts = [...contexts.slice(-4), { at: { lat: at.lat, lng: at.lng }, answer, since: now }]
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
    // The one kept from an earlier visit is not given up for "I don't know".
    if (!isTimeZone(answer.timeZone) || answer.timeZone === zone.value) return
    const before = localNow.value
    zone.value = answer.timeZone
    // Nobody has had time to read the list by the wrong clock.
    if (localNow.value !== before) orderAt.value = chosen.value
  }

  /**
   * Waits, briefly, until we know what time it is at the place. Asking "what is open" by the clock
   * on the visitor's desk gets a certain-looking wrong answer: at 7 AM in Los Angeles every museum
   * in Lisbon was "closed" at 3 in the afternoon. A time the person picked is not judged by that
   * clock either.
   */
  async function zoneReady() {
    // Nothing under way: the last attempt failed, so this is also the moment to ask again.
    if (!clockKnown.value) await waitForZone(contextRequest ?? loadContext())
  }

  /** The clock the day goes by, for the people it is sent to. Null = nobody could say, in the time there is. */
  async function dayZone(): Promise<string | null> {
    const known = () => day.value?.basis.zone ?? zone.value
    if (known() === null) await waitForZone(contextRequest ?? loadContext())
    return known()
  }

  /** A chosen time that is over: what is asked for next is asked for now, and that is said. */
  function dropPastTime(): string | null {
    if (when.value.kind !== 'at' || !clockKnown.value) return null
    const { local } = when.value
    if (minutesInto(datePart(local), localNow.value) - minutesOfDay(local) <= LATE_MINUTES) return null
    when.value = { kind: 'now' }
    return `${show12(timePart(local))} has passed, so this is for now.`
  }

  /**
   * A phone cuts the connections of a page that is not on screen. What ended like that is asked once
   * more when the page is back, and nothing is said: nobody did anything wrong.
   */
  async function patiently<T>(ask: () => Promise<T>, signal: AbortSignal): Promise<T> {
    const before = hidden ? -1 : timesHidden
    try {
      return await ask()
    } catch (err) {
      const cutOff = timesHidden !== before && err instanceof ApiError && (err.code === 'network_error' || err.code === 'timeout')
      if (!cutOff || signal.aborted) throw err
      if (hidden) await new Promise<void>((resolve) => waitingForScreen.push(resolve))
      if (signal.aborted) throw err
      return ask()
    }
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

  /**
   * "Where I am", kept since an earlier visit: allowed already, the device is asked once where that is
   * today. The list on its way begins there, unless that is another area: then there is a question first.
   */
  async function lookAfresh(asked: Search, abort: AbortController): Promise<void> {
    if (placeSource.value !== 'device' || here.value || permission.value !== 'granted') return
    let timer: ReturnType<typeof setTimeout> | undefined
    const patience = new Promise<null>((resolve) => (timer = setTimeout(() => resolve(null), FRESH_FIX_MS)))
    const at = await Promise.race([deps.getPosition().catch(() => null), patience])
    clearTimeout(timer)
    if (!at || abort.signal.aborted) return
    here.value = { lat: at.lat, lng: at.lng }
    const now: NamedLocation = { lat: at.lat, lng: at.lng, label: coordsLabel(at), city: null }
    if (distanceMeters(asked.place, now) <= MOVED_ON_METERS) return follow()
    if (isNear(now)) {
      patchSearch(asked.id, { place: now })
      return changePlace(now, 'device')
    }
    abort.abort()
    goBack({
      applied: false,
      then: () => {
        pendingWords.value = asked.words
        setPlace(now, 'device')
      },
    })
  }

  /** A place with no name is sent without one: the label is read by the language model, and coordinates are not a name. */
  const labelled = (at: NamedLocation) => ({ lat: at.lat, lng: at.lng, ...(isCoordinateLabel(at.label) ? {} : { label: at.label.slice(0, 120) }) })

  async function runSearch(asked: Search) {
    const abort = (searchAbort = new AbortController())
    startSlow()
    await lookAfresh(asked, abort)
    if (!abort.signal.aborted) await zoneReady()
    if (abort.signal.aborted) return
    const passed = dropPastTime()
    // After "New day in Alfama." it is one message, with the same Undo.
    if (passed && message.value?.own) tellOwn({ ...message.value, text: `${message.value.text} ${passed}` })
    else if (passed) tellPlain(passed)
    try {
      const { venues } = await patiently(() => deps.api.searchVenues({
        location: labelled(place.value!),
        localTime: chosen.value,
        radius: reachRadius(asked.reach),
        query: asked.words,
        timeFormat: timeFormat.value,
      }, abort.signal), abort.signal)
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
      if (screen.value === 'day') void plan('day', planHow)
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
      const offer = planHow.again?.offer
      cancelPlan()
      if (offer) tellOwn({ ...offer, text: `Nothing changed. ${offer.text}` })
      else tellPlain('Nothing changed.')
    } else if (isBusy()) {
      if (hasLayer()) return closeLayer(stop)
      // The step back puts everything in its place (`apply`). Until it has arrived, no answer counts.
      const text = dayWork.value === 'making' && day.value === null ? `Stopped. ${yourPlaces(picks.value.length, 'is', 'are')} still here.` : null
      searchAbort?.abort()
      planAbort?.abort()
      stopFinding()
      goBack({ applied: false, then: text ? () => tellPlain(text) : undefined })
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
    if (planFrom === 'day') settingsOfTheDay()
  }

  /**
   * Asked for by a new time or another way to get around, and nothing came of it: the old day is the
   * day again. False = it is not, because the places had changed as well: then what was chosen stays.
   */
  function settingsOfTheDay(): boolean {
    if (day.value) {
      when.value = day.value.basis.when
      dayMode.value = day.value.basis.mode === reach.value.mode ? null : day.value.basis.mode
      if (!dayChanged.value) return true
    }
    if (planWanted) ({ when: when.value, dayMode: dayMode.value } = planWanted)
    return false
  }

  /**
   * What a day is made with, for Undo: a day that comes back needs its own, and not what was chosen since.
   * It keeps its own way to get around, too. Places without a day go as "How far" says by then (null).
   */
  const settingsNow = () => ({
    place: place.value, source: placeSource.value, zone: zone.value, when: when.value, mode: day.value ? mode.value : dayMode.value,
  })
  type Settings = ReturnType<typeof settingsNow>

  function placeBack(before: Settings) {
    if (before.place && !(place.value && sameSpot(place.value, before.place))) changePlace(before.place, before.source)
    zone.value ??= before.zone
  }

  function settingsBack(before: Settings) {
    placeBack(before)
    when.value = before.when
    dayMode.value = before.mode === reach.value.mode ? null : before.mode
    orderAt.value = chosen.value
  }

  // — the choices behind the cells —
  /** False = that time is over. */
  function setWhen(next: When): boolean {
    if (next.kind === 'at' && (!isLocalTime(next.local) || (clockKnown.value && hasPassed(next.local, localNow.value)))) return false
    const again = sameWhen(when.value, next) && !startLate.value
    when.value = next
    orderAt.value = chosen.value
    closeLayer()
    // On the list only the hours change, which nobody hears.
    if (screen.value === 'pick') {
      announcement.value = `Hours are now for ${next.kind === 'at' ? whenInSentence(next.local, localNow.value, timeFormat.value) : 'this moment'}.`
    }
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
      const before = picks.value
      const settings = settingsNow()
      if (before.length === 1 && day.value) {
        // Nothing is left of the old day, and the next place may be anywhere.
        const base = editBase ?? { day: day.value, picks: before }
        cancelEditRequest()
        editBase = null
        draft.value = null
        picks.value = []
        day.value = null
        tellOwn({
          text: `${venue.name} taken out. Your day is empty.`,
          undo: () => {
            settingsBack(settings)
            putBack(base, false)
          },
          seconds: null,
          stopId: venue.id,
        })
        return
      }
      picks.value = before.filter((v) => v.id !== venue.id)
      // Its row goes with it, when it is in no list on screen: nothing but this brings it back.
      if (screen.value !== 'pick' || !rows.value.some((row) => row.venue.id === venue.id)) {
        tellOwn({
          text: `${venue.name} taken out.`,
          undo: () => {
            picks.value = before
            // It was the last one, and another area has been chosen since. A day can only be in one.
            if (place.value && !isNear(place.value)) placeBack(settings)
            dismissMessage()
            announcement.value = `${venue.name} is back in your day.`
          },
          seconds: null,
          stopId: venue.id,
        })
      }
      announcement.value = `${venue.name} taken out. ${plural(picks.value.length, 'place')} in your day.`
      return
    }
    if (statusNow(venue).kind === 'closed') return
    if (picks.value.length >= MAX_STOPS) {
      const text = `A day holds ${MAX_STOPS} places. Take one out first.`
      if (earlierPicks.value.length === 0) return tellPlain(text)
      return tellOwn({
        text,
        action: {
          label: 'Show my places',
          run: () => {
            earlierOpen.value = true
            dismissMessage()
          },
        },
        seconds: null,
      })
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

  async function plan(from: 'list' | 'day', how: PlanHow = {}) {
    if (!place.value || !canPlan.value) return
    planHow = how
    cancelEditRequest()
    planAbort?.abort()
    const abort = (planAbort = new AbortController())
    planFrom = from
    dayWork.value = 'making'
    dayError.value = null
    dismissMessage()
    startSlow()
    const wanted = (planWanted = { when: when.value, dayMode: dayMode.value })
    await zoneReady()
    if (abort.signal.aborted) return
    const passed = dropPastTime()
    const old = day.value
    // Who is under way goes on from here: what is over is not planned a second time.
    const over = how.again || how.anew || when.value.kind !== 'now' ? [] : doneStops.value.filter(isPicked)
    /** The order the person made, with what they tapped a moment ago in it. */
    const made: Made = how.again ?? {
      picks: picks.value,
      order: draft.value?.order ?? old?.response.stops.map((stop) => stop.id) ?? [],
      own: draft.value !== null || old?.own === true,
      stays: draft.value?.dwell ?? old?.dwell ?? {},
      response: old?.response,
    }
    const left = over.length < made.picks.length ? made.picks.filter((v) => over.includes(v.id)) : []
    const places = made.picks.filter((v) => !left.includes(v))
    announcement.value = `Putting your ${plural(places.length, 'place')} in order`

    const at = place.value
    let asked = chosen.value
    const basis = { ...basisNow(at), ids: idsOf(places).sort() }
    const dwell = without(made.stays, (id) => basis.ids.includes(id))
    // The person's order stands as long as the places are the same. One place has only one order.
    const rest = made.order.filter((id) => !left.some((v) => v.id === id))
    const asBefore = made.own && sameList([...rest].sort(), basis.ids)
    const keepOrder = asBefore || places.length === 1
    const intended = new Map(made.response?.stops.map((stop) => [stop.id, stop.intendedMinutes]))
    const stops = asBefore ? rest.map((id) => places.find((v) => v.id === id)!) : places
    try {
      const response = await patiently(() => {
        asked = chosen.value
        return deps.api.planDay({
          origin: labelled(at),
          localTime: asked,
          mode: mode.value,
          timeFormat: timeFormat.value,
          ...(keepOrder ? { keepOrder } : {}),
          // Without the model there is no advice on how long to stay, so every stay goes along.
          stops: stops.map((v) => stopRequest(v, asked, dwell[v.id] ?? (keepOrder ? intended.get(v.id) : undefined))),
        }, abort.signal)
      }, abort.signal)
      if (abort.signal.aborted) return
      draft.value = null
      editBase = null
      if (left.length > 0 || how.again) picks.value = places
      day.value = {
        response: withNotes(response, made.response), basis, place: at, dwell, own: asBefore, asked, started: !how.anew && basis.when.kind === 'now' && old?.started === true,
      }
      dayWork.value = 'none'
      plans.value++
      const leftOut = left.length === 1 ? `${left[0]!.name} is done, so I left it out.` : left.length > 1 ? `${left.length} stops are done, so I left them out.` : null
      const said = [passed, leftOut].filter(Boolean).join(' ')
      if (leftOut) {
        const offer: Message = {
          text: leftOut, action: { label: left.length === 1 ? 'Put it back' : 'Put them back', run: () => void plan('day', { again: { ...made, offer } }) }, seconds: null,
        }
        tellOwn({ ...offer, text: said })
      } else if (said) tellPlain(said)
      const ready = nothingOpen.value
        ? `${response.stops.length === 1 ? 'Your place is' : `Your ${response.stops.length} places are`} closed then. You can choose another time.`
        : `Your day is ready. ${plural(response.stops.length, 'stop')}, back at ${show12(response.endTime)}.`
      announcement.value = [said, ready].filter(Boolean).join(' ')
    } catch (err) {
      if (abort.signal.aborted) return
      const failure = failureOf(err)
      dayWork.value = 'none'
      dropDraft()
      // Another time, or another way to get around: the day that is there is the day again, with all its buttons.
      if (from === 'day' && settingsOfTheDay()) {
        const again = () => {
          when.value = wanted.when
          dayMode.value = wanted.dayMode
          void plan('day', how)
        }
        tellOwn({ text: `That change didn't work. ${reasonText(failure)} Your day is as it was.`, retry: again, seconds: null })
        return
      }
      // The places had changed as well, so it is not the old day either way. "Try again" is for what was asked for.
      when.value = wanted.when
      dayMode.value = wanted.dayMode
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
  function edit(id: string, change: (order: string[], dwell: Record<string, number>) => Draft | null, text: (order: string[]) => string) {
    const of = day.value
    if (!of || !canEdit.value) return
    const next = change(draft.value?.order ?? of.response.stops.map((stop) => stop.id), draft.value?.dwell ?? of.dwell)
    if (!next) return
    const base = (editBase ??= { day: of, picks: picks.value })
    cancelEditRequest()
    const after = picks.value.filter((v) => next.order.includes(v.id))
    const said = text(next.order)

    if (next.order.length === 0) {
      const before = settingsNow()
      draft.value = null
      editBase = null
      picks.value = after
      day.value = null
      // The step before: the list it came from, or the question when there is none.
      if (shown.value) orderAt.value = chosen.value
      go(shown.value ? 'pick' : 'say', { replace: true })
      const undo = () => {
        settingsBack(before)
        putBack(base, true)
      }
      tellOwn({ text: `${said} Your day is empty.`, undo, seconds: null })
      return
    }
    send(base, next, after, said, id, EDIT_WAIT_MS)
  }

  /** `said` null: made before the page was loaded again, and finished without a word. */
  function send(base: { day: Day; picks: Venue[] }, next: Draft, after: Venue[], said: string | null, id: string | undefined, wait: number) {
    editBase = base
    draft.value = next
    picks.value = after
    dayWork.value = 'measuring'
    if (said) tellOwn({ text: said, undo: () => putBack(base, false), seconds: null, stopId: id })
    editTimer = setTimeout(async () => {
      const abort = (editAbort = new AbortController())
      const { response: old, basis, asked } = base.day
      const intended = new Map(old.stops.map((stop) => [stop.id, stop.intendedMinutes]))
      const saying = message.value
      try {
        const response = await patiently(() => deps.api.planDay({
          origin: { ...basis.place },
          localTime: asked,
          mode: basis.mode,
          timeFormat: timeFormat.value,
          keepOrder: true,
          stops: next.order.map((stop) => stopRequest(after.find((v) => v.id === stop)!, asked, next.dwell[stop] ?? intended.get(stop))),
        }, abort.signal), abort.signal)
        if (abort.signal.aborted) return
        day.value = {
          ...base.day, response: withNotes(response, old), dwell: next.dwell, own: true, basis: { ...basis, ids: [...next.order].sort() },
        }
        draft.value = null
        editBase = null
        dayWork.value = 'none'
        // Gone by now, when the person went on to something else.
        if (said && saying && message.value === saying) tellOwn({ ...saying, text: `${said} Back at ${show12(response.endTime)}.` })
      } catch (err) {
        if (abort.signal.aborted) return
        failureOf(err)
        dayWork.value = 'none'
        dropDraft()
        tellOwn({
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
    void plan('day', { anew: true })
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
      tellOwn({ text: `I couldn't make the link. ${reasonText(failureOf(err))}`, retry: () => void makeLink(), seconds: null })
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
      tellOwn({ text: `I couldn't make the PDF. ${reasonText(failureOf(err))}`, retry: () => void savePdf(), seconds: null })
    } finally {
      exporting.value = false
    }
  }

  // — the day kept on this device —
  function keep() {
    // Only what is certain: a search or a plan under way is not. What was tapped on the day is kept beside it.
    if (!ready.value || searching.value || dayWork.value === 'making') return
    if (!place.value || (editBase?.picks ?? picks.value).length === 0) {
      // Quietly, and only what this page put there: another tab may hold a day of its own.
      if (kept.value) deps.dayStore.clear()
      kept.value = null
      return
    }
    const now = {
      picks: editBase?.picks ?? picks.value, day: day.value, draft: draft.value, place: place.value, placeSource: placeSource.value, zone: zone.value,
      when: when.value, reach: reach.value, dayMode: dayMode.value,
    }
    // Taken over from another tab as it is: written once more, the two would go on telling each other.
    const last = kept.value
    if (last && (Object.keys(now) as (keyof typeof now)[]).every((key) => now[key] === last[key])) return
    const stored: StoredDay = { version: STORED_DAY_VERSION, changedAt: deps.now().toISOString(), ...now }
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
    // As it stands here, so that nothing counts as changed by having been read.
    kept.value = { ...stored, draft: stored.draft ?? null, zone: zone.value, reach: reach.value }
    screen.value = stored.day && !dayChanged.value ? 'day' : 'say'
  }

  /** Tapped just before the page went away, and not answered. It is worked out now. */
  function finishDraft({ day: of, draft: next, picks: from }: StoredDay) {
    if (of && next) send({ day: of, picks: from }, next, from.filter((v) => next.order.includes(v.id)), null, undefined, 0)
  }

  /** Nothing of a day is left, and nobody is asked: it is over, or was cleared in another tab. */
  function dropDay() {
    stopRequests()
    dismissMessage()
    picks.value = []
    day.value = null
    dayMode.value = null
    when.value = { kind: 'now' }
    orderAt.value = chosen.value
    dayError.value = null
    link.value = null
    kept.value = null
    leaveEmptyStep()
  }

  /** The step on screen has nothing to show any more. On another page only what is under it changes. */
  function leaveEmptyStep() {
    const gone = screen.value === 'day' ? day.value === null : screen.value === 'pick' && !(current.value && isNear(current.value.place))
    if (!gone) return
    if (onSteps.value) go('say', { replace: true })
    else screen.value = 'say'
  }

  /**
   * The day was changed in another tab, or cleared there (null). This one follows, unless something is
   * under way here: that is what the person is doing now.
   */
  function changedElsewhere(stored: StoredDay | null | typeof NOT_KEPT) {
    // There was no room for it there, and what this one had kept has made way. The day here is no worse for that.
    if (stored === NOT_KEPT) return void (kept.value = null)
    if (!ready.value || isBusy() || dayWork.value !== 'none') return
    if (stored === null) {
      if (kept.value) dropDay()
      return
    }
    if (isOver(stored, deps.now()) || (kept.value && stored.changedAt <= kept.value.changedAt)) return
    const at = screen.value
    const moved = !place.value || !sameSpot(place.value, stored.place)
    dismissMessage()
    dayError.value = null
    link.value = null
    restore(stored)
    // What is not answered yet is worked out in that tab. Counted as gone here, it would be written away under it.
    kept.value = { ...kept.value!, draft: null }
    orderAt.value = chosen.value
    screen.value = at
    if (moved) {
      placeSeq++
      context.value = null
      void loadContext()
    }
    leaveEmptyStep()
  }

  /** Odyssey is not on screen any more. What is under way goes on, as far as the device lets it. */
  function offScreen() {
    if (hidden) return
    hidden = true
    timesHidden++
  }

  /** Odyssey is on screen again, maybe days later: a day that is over by now is gone, as when it is opened anew. */
  function backOnScreen() {
    tick()
    hidden = false
    for (const goOn of waitingForScreen.splice(0)) goOn()
    if (kept.value && !isBusy() && dayWork.value === 'none' && isOver(kept.value, deps.now())) {
      deps.dayStore.clear()
      dropDay()
    }
  }

  /**
   * From a group trip, to plan something new: an own day with nothing left to do makes room. True = it has.
   * `next` is when the new one is for. A day that is still to come keeps its own time.
   */
  function makeRoom(next: When | null = null): boolean {
    const over = day.value !== null && (dayOver.value || nextStop.value === null)
    if (over) clearDay(() => (screen.value = 'say'))
    if (next && !day.value) {
      when.value = next
      orderAt.value = chosen.value
    }
    return over
  }

  /** "Clear my day". Undo brings it back as long as the message is there. */
  function clearDay(leave: () => void = () => go('say', { replace: true })) {
    const base = editBase ?? { day: day.value, picks: picks.value }
    if (base.picks.length === 0 && !base.day) {
      // The first search for a new day is under way: the day before it is still kept, and nowhere else.
      if (!kept.value) return
      deps.dayStore.clear()
      kept.value = null
      closeLayer()
      return tellOwn({ text: 'Your day is cleared.', seconds: null })
    }
    // What was only being asked for is no part of it.
    cancelSearch()
    cancelPlan()
    const before = settingsNow()
    stopRequests()
    picks.value = []
    day.value = null
    dayMode.value = null
    when.value = { kind: 'now' }
    dayError.value = null
    link.value = null
    leave()
    tellOwn({
      text: 'Your day is cleared.',
      undo: () => {
        settingsBack(before)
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
    typedWords.value = null
    typed.value = ''
    pendingWords.value = null
    pendingPlace.value = null
    dayError.value = null
    link.value = null
    announcement.value = ''
    deps.dayStore.clear()
    kept.value = null
    // On a trip's page the address is not ours to change; only a sheet over it can be.
    if (onSteps.value || hasLayer()) {
      const layered = hasLayer()
      closeLayers()
      screen.value = 'say'
      if (onSteps.value) trail.replace(entry())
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
    if (stored && place.value) finishDraft(stored)

    trail.listen(show)
    deps.watchPermission?.(onPermission)
    // Gathered: one event can change several of these.
    watch([picks, day, draft, place, when, reach, dayMode, zone, searching, dayWork], keep)
    void deps.api.warmUp()
    if (place.value) {
      if (isCoordinateLabel(place.value.label)) void askName(place.value)
      void loadContext()
    }
  }

  /** The page with the three steps is on screen: from here on Back has somewhere to go. */
  function enter() {
    onSteps.value = true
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
    onSteps.value = false
    away = true
  }

  return {
    // state
    ready, onSteps, screen, sheet, place, placeSource, zone, locating, locationBlocked, permission, choices, placeError, placeBusy, typed, pendingWords, pendingPlace,
    here, when, reach, dayMode, searches, n, picks, openVenueId, editStopId, earlierOpen, day, plans, draft, dayWork, dayError, groupPlan, message, announcement, slow, link,
    linking, exporting, context, units, timeFormat, temperatureUnit,
    // derived
    localNow, today, chosen, zoneDiffers, placeName, whereText, nearText, whenCell, dayCell, howFarText, mode, current, shown, searching, wordsOnScreen, fieldWords,
    ideas, sortedVenues, earlierPicks, rows, earlierRows, pickedRows, pickNote, openAgain, closedPicks, wider, canPlan, canEdit, canOpen, dayChanged, nextStop, startLate, dayOver, stopRows, dayTexts,
    dayPlace, weatherLine, path, mapPoints, retryIn, problem, placeErrorText, bar, barKind, mainAction, keptUntil,
    // events
    start, enter, leave, tick, offScreen, backOnScreen, changedElsewhere, show, goTo, openSheet, closeSheet, escape, typeWords, say, search, stop, widen, retry, useDevice, stopFinding, typePlace, typeAnother,
    setPlace, namePlace, startNewDay, keepDay, setWhen, setReach, setDayMode, togglePick, openRow, openStop, openDay, makeDay, changeStay, moveStop, goFirst,
    removeStop, undo, startFromNow, setOff, makeLink, savePdf, clearDay, makeRoom, dayZone, forgetDay, tell, dismissMessage, setUnits, setTimeFormat, setTemperatureUnit, follow,
    unfollow,
  }
}

export type Planner = ReturnType<typeof createPlanner>
