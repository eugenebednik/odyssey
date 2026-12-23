import { computed, ref } from 'vue'
import type {
  ContextResponse, Coordinates, NamedLocation, PlanResponse, Radius, TravelMode, TravelTimeResult, Venue, VenueSearchResponse,
} from '~/types/api'
import { BUNDLED_LEGAL } from './legalBundle'
import type { LegalContent, LegalLoader } from './legal'
import { decodePolyline } from './polyline'
import type { ApiClient } from './apiClient'
import { canRetry, describeError } from './apiClient'
import { barSegments, deriveStatus, hoursText, nowMarkerX, type BarSegment, type DerivedStatus } from '~/utils/hours'
import {
  DEFAULT_RADIUS, RADIUS_LIMITS, clampRadius, defaultTemperatureUnit, directionsUrl, formatDistance, formatTravel, padIndex, radiusToMeters,
  type TemperatureUnit,
} from '~/utils/format'
import { convertRadiusTo, defaultUnits, distanceMeters, isMoved, metersPerUnit, snapRadius, stepFor, unitFor, unitsFor, type Units } from './radar'
import { datePart, defaultTimeFormat, formatClock, isLocalTime, isTimeZone, minutesOfDay, timePart, toLocalTime, type LocalTime, type TimeFormat } from '~/utils/time'

export type LocationSource = 'device' | 'manual'
export type SheetSize = 'half' | 'full'

export interface PlannerDeps {
  api: Pick<ApiClient, 'searchLocations' | 'reverseLocation' | 'context' | 'searchVenues' | 'travelTimes' | 'planDay' | 'planPdf'>
  /** Resolves with a device fix, rejects when denied / unavailable. */
  getPosition: () => Promise<Coordinates>
  /**
   * Continuous fixes, so the "You" pin follows the person as they walk. Optional: without it
   * the app behaves exactly as it did, with a single fix at startup.
   */
  watchPosition?: (onFix: (fix: Coordinates) => void, onError: (err: unknown) => void) => () => void
  now: () => Date
  prefs: { load: () => Partial<Prefs> | null; save: (prefs: Prefs) => void }
  /** About / Legal text: cached copy first, revalidated in the background. */
  legal?: LegalLoader
  /** Hands a finished file (the plan PDF) to the browser. */
  saveFile?: (blob: Blob, filename: string) => void
  /** Browser locale, for the first-run unit system. */
  locale?: () => string | undefined
  /** Pause before a dragged search area re-queries. */
  debounceMs?: number
}

/** The only things persisted: how far to search and how the traveller gets around. */
export interface Prefs {
  radius: Radius
  travelMode: TravelMode
  /** 12-hour or 24-hour clocks. Display only — state and the API stay 24-hour. */
  timeFormat: TimeFormat
  /** Its own preference: NOT tied to km / mi. */
  temperatureUnit: TemperatureUnit
}

export interface Notice {
  label: string
  message: string
  /**
   * `info` confirms something the person just did ("Address copied") and goes by itself. An
   * error stays until it is dismissed: a message that vanishes after a few seconds is gone before
   * a slow reader, or anyone who looked away, has read what to do about it.
   */
  tone?: 'error' | 'info'
  /**
   * Does again what failed, for a "Try again" beside the message (call it through `retry()`).
   * Absent when the same thing would only fail the same way: a place that does not exist, a
   * location the browser refuses to give.
   */
  retry?: () => Promise<void>
}

export interface AgentStep {
  text: string
  active: boolean
}

export interface VenueView {
  venue: Venue
  index: number
  /** "01", "02"… */
  n2: string
  status: DerivedStatus
  hoursText: string
  /** Routed distance for the travel mode once known, straight-line before that. */
  dist: string
  /** "7 min", "≈ 7 min" (estimate) or "…" (drive time still loading). */
  travel: string
  directionsUrl: string
  segments: BarSegment[]
  /** Focused: detail card open, route drawn. */
  selected: boolean
  /** Ticked for "Plan my day". */
  picked: boolean
  /** The box cannot be ticked: the day is full. */
  pickDisabled: boolean
  /** Position in the plan on screen (1-based); null = not part of it, or no plan showing. */
  planOrder: number | null
  /** A plan is showing and this venue is not in it: the pin dims. */
  dimmed: boolean
}

/** Mobile sheet heights from the design README (px). */
// Taller than the README (150 / 320 / 440): a control row (KM·MI, WALK·DRIVE, radius), the pinned
// "Plan my day" footer, and — when idle — the About / Legal row.
export const SHEET_HEIGHTS = { idle: 248, thinking: 170, results: 412, selected: 532, full: 640 } as const

/** A day holds at most this many stops (API limit). */
export const MAX_STOPS = 8
export const MIN_STOPS = 2

/** Dragging the radar re-queries this long after the drag ends. */
export const SEARCH_AREA_DEBOUNCE_MS = 400

/** The longest a search or a plan waits to learn what time it is at a typed place. */
export const ZONE_WAIT_MS = 3_000
/** Further than this from where the zone was asked for, it may be another one. */
const ZONE_REACH_METRES = 10_000

/** The API's (and our own) fallback label when a place has no name: "42.2076, -83.3608". */
export function isCoordinateLabel(label: string | null | undefined): boolean {
  return !label || /^\s*-?\d+(\.\d+)?\s*,\s*-?\d+(\.\d+)?\s*$/.test(label)
}

const coordsLabel = (c: Coordinates) => `${c.lat.toFixed(4)}, ${c.lng.toFixed(4)}`

/**
 * The whole screen's state machine (design README → "State"), free of DOM and framework glue so
 * it can be unit-tested directly: gate → locating → idle → thinking → results (+ selection).
 */
export function createPlanner(deps: PlannerDeps) {
  // — location —
  const loc = ref<NamedLocation | null>(null)
  const locSource = ref<LocationSource>('device')
  const locating = ref(false)
  const locBusy = ref(false)
  const locText = ref('')
  /** What the user typed or tapped for a manual location — the last-resort name for it. */
  const locTyped = ref('')
  /** The position is in use and its name is still on the way. */
  const naming = ref(false)
  /** Bumped by `setLocation`: an answer about the place before does not count for this one. */
  let placeSeq = 0

  // — time: the live clock AT THE PLACE unless the user overrides it. What the user picks is the
  //   time there too, so an override never moves with the zone —
  const deviceNow = ref<Date>(deps.now())
  const timeOverride = ref<LocalTime | null>(null)
  /** The place's time zone, from the context answer. Null = not known (yet): the device's clock stands in. */
  const timeZone = ref<string | null>(null)
  /** Where that zone was learned, and where the context was last asked for. */
  let zoneAt: Coordinates | null = null
  let contextAt: Coordinates | null = null

  // — prompt / results —
  const prompt = ref('')
  const thinking = ref(false)
  const result = ref<VenueSearchResponse | null>(null)
  const selectedId = ref<string | null>(null)
  const sheet = ref<SheetSize>('half')

  // — plan my day —
  /** Venue ids ticked for the day, in the order they were ticked. */
  const pickedIds = ref<string[]>([])
  const plan = ref<PlanResponse | null>(null)
  const planning = ref(false)
  const exporting = ref(false)
  /** The planning time was changed after the plan on screen was made. */
  const planTimeChanged = ref(false)
  let planSeq = 0

  // — change-location dialog (only ever over an existing location; the first-run gate is `needsLoc`) —
  const locDialog = ref(false)

  // — about / legal —
  const legal = ref<LegalContent>(BUNDLED_LEGAL)
  /** null = closed; otherwise the section to open on. */
  const aboutSection = ref<'about' | 'privacy' | 'cookies' | 'legal' | null>(null)

  const radius = ref<Radius>({ ...DEFAULT_RADIUS })
  // The radar's centre. null = on the user; set once the user drags the search area elsewhere.
  const searchCenter = ref<Coordinates | null>(null)
  const context = ref<ContextResponse | null>(null)
  const notice = ref<Notice | null>(null)

  let searchSeq = 0
  let contextSeq = 0
  let lastQuery = ''
  let resultDate = ''
  /** Radius (m) the results on screen were fetched for. */
  let searchedRadiusMeters = 0
  let contextDate = ''
  // Routed times for the venues on screen, for one mode. null = not loaded (or failed): fall back.
  const travelMode = ref<TravelMode>('walk')
  const travelTimes = ref<{ mode: TravelMode; byId: Record<string, TravelTimeResult> } | null>(null)
  let travelSeq = 0
  const timeFormat = ref<TimeFormat>('24h')
  const temperatureUnit = ref<TemperatureUnit>('c')
  let areaTimer: ReturnType<typeof setTimeout> | undefined

  const liveTime = computed<LocalTime>(() => toLocalTime(deviceNow.value, timeZone.value))
  const localTime = computed<LocalTime>(() => timeOverride.value ?? liveTime.value)
  /** The date it is at the place now, whatever date is being planned for. */
  const today = computed(() => datePart(liveTime.value))
  /** The clocks there and here disagree. Two zones that read the same (Lisbon, London) do not count. */
  const zoneDiffers = computed(() => liveTime.value !== toLocalTime(deviceNow.value))
  const timeOverridden = computed(() => timeOverride.value !== null)
  /** The planning time as shown (header clock / mobile pill), in the chosen format. */
  const clock = computed(() => formatClock(timePart(localTime.value), timeFormat.value))
  const nowMinutes = computed(() => minutesOfDay(localTime.value))
  const nowX = computed(() => nowMarkerX(nowMinutes.value))

  /** A real place name is known (not just the coordinate fallback) — the pill shows it. */
  const locNamed = computed(() => !!loc.value && !isCoordinateLabel(loc.value.label))
  /**
   * Human place for the sheet's "Located" row and the agent step — never raw coordinates.
   * Device fix: the nearest town. Manual: what the user picked, then its town, then what they typed.
   */
  const placeName = computed(() => {
    const at = loc.value
    if (!at) return ''
    const label = locNamed.value ? at.label : null
    const city = at.city?.trim() || null
    if (locSource.value === 'device') return city ?? label ?? 'Current location'
    return label ?? city ?? (locTyped.value.trim() || 'Chosen location')
  })

  /**
   * "3:06 PM in Lisbon", for when the time shown is not the time on the visitor's own clock; else
   * null. "3:06 PM local time" where the place has no name: "in Current location" says nothing.
   */
  const placeClock = computed(() => {
    if (!zoneDiffers.value) return null
    const typed = locSource.value === 'manual' && !isCoordinateLabel(locTyped.value) ? locTyped.value.trim() : ''
    const place = loc.value?.city?.trim() || (locNamed.value ? loc.value?.label : typed)
    return place ? `${clock.value} in ${place}` : `${clock.value} local time`
  })

  const hasLoc = computed(() => loc.value !== null)
  const needsLoc = computed(() => !loc.value && !locating.value)
  const idle = computed(() => !thinking.value && !result.value)
  const hasResults = computed(() => !!result.value && !thinking.value)
  const radiusMeters = computed(() => radiusToMeters(radius.value))
  const units = computed<Units>(() => unitsFor(radius.value.unit))
  /** Where the search happens: the dragged radar centre, else the user. */
  const center = computed<Coordinates | null>(() => searchCenter.value ?? loc.value)
  const areaMoved = computed(() => isMoved(loc.value, searchCenter.value))

  const pickedCount = computed(() => pickedIds.value.length)
  const canPickMore = computed(() => pickedIds.value.length < MAX_STOPS)
  const canPlan = computed(() => pickedIds.value.length >= MIN_STOPS && !planning.value)
  const showingPlan = computed(() => !!plan.value && !planning.value)
  /** Mode or planning time moved on since the plan was made. Never auto-refetched — it is an LLM call. */
  const planStale = computed(() => !!plan.value && (plan.value.mode !== travelMode.value || planTimeChanged.value))
  const planOrderById = computed<Record<string, number>>(() =>
    showingPlan.value ? Object.fromEntries(plan.value!.stops.map((stop, i) => [stop.id, stop.order ?? i + 1])) : {},
  )
  /** The loop to draw: road geometry when the API has it, else straight legs user → stops → user. */
  const planPath = computed<Coordinates[] | null>(() => {
    if (!showingPlan.value || !loc.value) return null
    const road = decodePolyline(plan.value!.encodedPolyline)
    if (road.length >= 2) return road
    const home = { lat: loc.value.lat, lng: loc.value.lng }
    return [home, ...plan.value!.stops.map((stop) => ({ lat: stop.location.lat, lng: stop.location.lng })), home]
  })

  const venues = computed<VenueView[]>(() =>
    hasResults.value
      ? result.value!.venues.map((venue, i) => {
        const routed = travelTimes.value?.mode === travelMode.value ? travelTimes.value.byId[venue.id] : undefined
        // Until the routed answer lands: the search's straight-line walk estimate, or "…" for driving.
        const minutes = routed ? routed.minutes : travelMode.value === 'walk' ? venue.walkMinutes : null
        return {
          venue,
          index: i,
          n2: padIndex(i + 1),
          status: deriveStatus(venue.hours, nowMinutes.value, timeFormat.value),
          hoursText: hoursText(venue.hours, timeFormat.value),
          dist: formatDistance(routed?.distanceMeters ?? venue.distanceMeters, radius.value.unit),
          travel: formatTravel(minutes, routed ? routed.estimated : true),
          directionsUrl: directionsUrl(loc.value, venue, travelMode.value),
          segments: barSegments(venue.hours),
          selected: venue.id === selectedId.value,
          picked: pickedIds.value.includes(venue.id),
          pickDisabled: !pickedIds.value.includes(venue.id) && !canPickMore.value,
          planOrder: planOrderById.value[venue.id] ?? null,
          dimmed: showingPlan.value && !(venue.id in planOrderById.value),
        }
      })
      : [],
  )
  const selected = computed<VenueView | null>(() => venues.value.find((v) => v.selected) ?? null)
  const hasSel = computed(() => selected.value !== null)

  const sheetHeight = computed(() => {
    if (thinking.value || planning.value) return SHEET_HEIGHTS.thinking
    // Idle can be pulled up too: what sits under the prompt (a trip, an invite, somebody else's
    // plan) is taller than the idle sheet, and a handle that did nothing hid it.
    if (!result.value) return sheet.value === 'full' ? SHEET_HEIGHTS.full : SHEET_HEIGHTS.idle
    if (sheet.value === 'full') return SHEET_HEIGHTS.full
    return hasSel.value ? SHEET_HEIGHTS.selected : SHEET_HEIGHTS.results
  })

  const steps = computed<AgentStep[]>(() =>
    thinking.value
      ? [
          { text: `Understanding “${prompt.value}”`, active: true },
          { text: `Locating you · ${placeName.value || 'unknown'}`, active: true },
          { text: 'Checking today’s hours across nearby venues', active: false },
        ]
      : [],
  )

  const planSteps = computed<AgentStep[]>(() =>
    planning.value
      ? [
          { text: 'Measuring the roads between your picks', active: true },
          { text: 'Working out how long each deserves', active: true },
          { text: 'Closing the loop back to you', active: false },
        ]
      : [],
  )

  /** `again` is what failed, to be offered as "Try again" when that can help. */
  function fail(err: unknown, again?: () => Promise<void>) {
    notice.value = { ...describeError(err), ...(again && canRetry(err) ? { retry: again } : {}) }
  }

  /**
   * The person has moved on, or is trying again: the last problem is no longer news. Not done for
   * what the app fetches by itself, which would take a message away before it was read. A
   * confirmation ("Address copied") goes by its own clock.
   */
  function clearError() {
    if (notice.value?.tone !== 'info') notice.value = null
  }

  /** "Try again" on the message. */
  async function retry() {
    const again = notice.value?.retry
    clearError()
    await again?.()
  }

  /** A quiet toast from a component (e.g. "Address copied"). */
  function notify(next: Notice) {
    notice.value = next
  }

  function dismissNotice() {
    notice.value = null
  }

  function clearPlan() {
    planSeq++
    plan.value = null
    planning.value = false
    planTimeChanged.value = false
  }

  function clearResults() {
    clearTimeout(areaTimer)
    clearPlan()
    pickedIds.value = []
    travelSeq++
    travelTimes.value = null
    searchSeq++
    thinking.value = false
    result.value = null
    selectedId.value = null
    lastQuery = ''
    resultDate = ''
    clearError()
  }

  /**
   * How far the device has to move before the pin does. GPS jitters by a few metres while
   * standing still, and a pin twitching on the spot reads as a fault.
   */
  const MIN_MOVE_METRES = 15

  let stopFollowing: (() => void) | null = null
  const following = ref(false)

  /**
   * Moves the "You" pin as the person walks, and nothing else.
   *
   * Deliberately not `setLocation`: that is for a decision the person made, and it clears the
   * results and re-runs the search. Walking down the street is not a new request, and every
   * re-search is a paid Places call, so results stay put until they ask.
   *
   * A location the person typed in is never overridden — if they said they are in Porto, the
   * device disagreeing does not get a vote.
   */
  function nudgeLocation(next: Coordinates): void {
    if (locSource.value !== 'device' || !loc.value) return
    if (distanceMeters({ lat: loc.value.lat, lng: loc.value.lng }, next) < MIN_MOVE_METRES) return

    loc.value = { ...loc.value, lat: next.lat, lng: next.lng }
    // Not a walk but a journey: the weather and the clock here may be others.
    if (!areaMoved.value && isFarFrom(contextAt)) void refreshContext()
  }

  /** Starts following. Safe to call repeatedly; only ever one watch. */
  function startFollowing(): void {
    if (stopFollowing || !deps.watchPosition) return
    following.value = true
    stopFollowing = deps.watchPosition(nudgeLocation, () => stopFollowingNow())
  }

  /** Stops following — called when the page is hidden, and when a location is typed in. */
  function stopFollowingNow(): void {
    stopFollowing?.()
    stopFollowing = null
    following.value = false
  }

  function setLocation(next: NamedLocation, source: LocationSource) {
    clearResults()
    placeSeq++
    naming.value = false
    locDialog.value = false
    searchCenter.value = null
    // The clock, the weather and the daylight belong to the place that was left.
    timeZone.value = null
    zoneAt = null
    context.value = null
    loc.value = next
    locSource.value = source
    locText.value = ''
    if (source === 'device') startFollowing()
    else stopFollowingNow()
    void refreshContext()
  }

  /** The context request under way, for whoever needs the zone it brings. */
  let contextRequest: Promise<void> | null = null

  function refreshContext(): Promise<void> {
    const at = center.value
    if (!at) return Promise.resolve()
    const request = loadContext(at).finally(() => {
      if (contextRequest === request) contextRequest = null
    })
    contextRequest = request
    return request
  }

  async function loadContext(at: Coordinates) {
    const seq = ++contextSeq
    const place = placeSeq
    const time = localTime.value
    contextAt = { lat: at.lat, lng: at.lng }
    contextDate = datePart(time)
    try {
      const next = await deps.api.context(at, time)
      if (seq === contextSeq) context.value = next
      // The zone does not depend on the time asked about, so an overtaken answer still has it.
      if (place === placeSeq && (seq === contextSeq || !timeZone.value)) setZone(next.timeZone, at)
    } catch {
      // The tiles are garnish — they fall back to "—" rather than interrupting the user.
      if (seq !== contextSeq) return
      context.value = null
      setZone(null, at)
    }
  }

  const isFarFrom = (known: Coordinates | null) => !known || !center.value || distanceMeters(known, center.value) > ZONE_REACH_METRES

  /**
   * The place's own clock takes over. Only the time changes: deliberately not `setLocation`, which
   * would throw away results and ticks for an answer that merely took its time.
   */
  function setZone(zone: string | null, at: Coordinates) {
    const known = isTimeZone(zone)
    // No zone in the answer: what we know already still holds, unless it is about somewhere else.
    if (!known && !isFarFrom(zoneAt)) return
    const before = localTime.value
    timeZone.value = known ? zone : null
    zoneAt = known ? { lat: at.lat, lng: at.lng } : null
    if (localTime.value === before) return
    if (plan.value) planTimeChanged.value = true
    void afterTimeChange(true)
  }

  /**
   * Waits, briefly, until we know what time it is at the place. Asking "what is open" by the
   * clock on the visitor's desk gets a certain-looking wrong answer: at 7 AM in Los Angeles every
   * museum in Lisbon was "closed" at 3 in the afternoon. A time the person picked needs no zone,
   * and the device's own clock is right for where the device is.
   */
  async function zoneReady() {
    const deviceKnows = locSource.value === 'device' && !areaMoved.value && !timeZone.value
    if (timeOverride.value || deviceKnows || !isFarFrom(zoneAt)) return
    let timer: ReturnType<typeof setTimeout> | undefined
    const patience = new Promise<void>((resolve) => (timer = setTimeout(resolve, ZONE_WAIT_MS)))
    // Nothing under way: the last attempt failed, so this is also the moment to ask again.
    await Promise.race([contextRequest ?? refreshContext(), patience])
    clearTimeout(timer)
  }

  /** Bumped by `stopLocating`, so a fix that arrives after the person gave up is ignored. */
  let locateSeq = 0

  /** Device location. `silent` is the automatic attempt on load — the gate itself explains a failure. */
  async function useDevice(options: { silent?: boolean } = {}) {
    if (locating.value) return
    const seq = ++locateSeq
    locating.value = true
    clearError()
    let at: Coordinates
    try {
      at = await deps.getPosition()
      if (seq !== locateSeq) return
      locTyped.value = ''
      // Everything works from here on: what the place is called is not worth waiting for.
      setLocation({ lat: at.lat, lng: at.lng, label: coordsLabel(at), city: null }, 'device')
    } catch (err) {
      if (seq !== locateSeq) return
      if (!options.silent) {
        // A refusal is only undone in the browser's own settings; asking again changes nothing,
        // so the message says where to go instead.
        const refused = typeof err === 'object' && err !== null && (err as { code?: unknown }).code === 1
        notice.value = refused
          ? { label: 'Location not allowed', message: 'This browser isn’t letting Odyssey use your location. Allow it for this site in the browser’s settings, or type where you are.' }
          : { label: 'Location unavailable', message: 'Your device didn’t share a location. Type where you are instead.', retry: () => useDevice() }
      }
      return
    } finally {
      if (seq === locateSeq) locating.value = false
    }
    await nameLocation(at)
  }

  /**
   * What the device's position is called. It follows the position, which is in use by now, so it
   * changes the name and nothing else: never through `setLocation`, and never the coordinates,
   * which may have moved on with the person.
   */
  async function nameLocation(at: Coordinates) {
    const place = placeSeq
    naming.value = true
    try {
      const named = (await deps.api.reverseLocation({ lat: at.lat, lng: at.lng })).location
      if (place !== placeSeq || !loc.value) return
      loc.value.label = named.label
      loc.value.city = named.city ?? null
    } catch {
      // Keep the coordinate label; the position itself is still good.
    } finally {
      if (place === placeSeq) naming.value = false
    }
  }

  /** "Type a place instead" while waiting for a fix: stop waiting and show the location dialog. */
  function stopLocating() {
    if (!locating.value) return
    locateSeq++
    locating.value = false
  }

  async function submitLocation(text: string = locText.value) {
    const query = text.trim()
    if (!query || locBusy.value) return
    locBusy.value = true
    clearError()
    try {
      const { results } = await deps.api.searchLocations(query)
      const first = results[0]
      if (!first) {
        notice.value = { label: 'Not found', message: 'I couldn’t find that place. Try a city or neighbourhood.' }
        return
      }
      locTyped.value = query
      setLocation(first, 'manual')
    } catch (err) {
      fail(err, () => submitLocation(query))
    } finally {
      locBusy.value = false
    }
  }

  /**
   * Location pill → the change-location dialog. Opening it changes nothing: camera, results, picks
   * and plan all stay until a NEW location actually resolves (setLocation). A detected location is
   * never assumed correct — but neither is it thrown away on a whim.
   */
  function changeLocation() {
    if (!loc.value) return
    locText.value = ''
    locDialog.value = true
  }

  /** Cancel / Esc / scrim. Only possible when there is a location to go back to. */
  function cancelLocationDialog() {
    if (!loc.value) return
    locDialog.value = false
    locText.value = ''
  }

  /** `keepTicks`: nobody asked for this one, so the places still in the answer stay ticked. */
  async function runSearch(query: string, keepTicks = false) {
    const at = loc.value
    if (!at) return
    const seq = ++searchSeq
    clearError()
    thinking.value = true
    result.value = null
    selectedId.value = null
    // A new result set: yesterday's ticks and plan do not carry over.
    clearPlan()
    if (!keepTicks) pickedIds.value = []
    await zoneReady()
    if (seq !== searchSeq) return
    const time = localTime.value
    try {
      const moved = areaMoved.value && searchCenter.value
      const response = await deps.api.searchVenues({
        // Centred: the user's own (labelled) position. Moved: the radar centre, plus where the
        // traveller really is so distances still read from them. A place with no name is sent
        // without one: the label is read by the language model, and coordinates are not a name.
        location: moved ? { lat: moved.lat, lng: moved.lng } : { lat: at.lat, lng: at.lng, ...(locNamed.value ? { label: at.label.slice(0, 120) } : {}) },
        ...(moved ? { origin: { lat: at.lat, lng: at.lng } } : {}),
        localTime: time,
        radius: { ...radius.value },
        query,
        timeFormat: timeFormat.value,
      })
      if (seq !== searchSeq) return
      // Meanwhile it became another day: the person picked one, or the place's zone arrived. These
      // are the wrong day's hours, and nobody has seen them yet.
      if (datePart(localTime.value) !== datePart(time)) return runSearch(query, keepTicks)
      result.value = response
      pickedIds.value = pickedIds.value.filter((id) => response.venues.some((v) => v.id === id))
      travelTimes.value = null
      void refreshTravelTimes()
      lastQuery = query
      searchedRadiusMeters = radiusToMeters(radius.value)
      resultDate = datePart(time)
      sheet.value = 'half'
      thinking.value = false
    } catch (err) {
      if (seq !== searchSeq) return
      thinking.value = false
      fail(err, () => runSearch(query, keepTicks))
    }
  }

  /** Enter / Plan / a suggestion chip. An empty prompt does nothing. */
  function submitPrompt(text: string = prompt.value) {
    const query = text.trim().slice(0, 200)
    if (!query || !loc.value) return Promise.resolve()
    prompt.value = query
    return runSearch(query)
  }

  /** "New request": drops prompt and results, keeps the location. */
  function reset() {
    clearResults()
    prompt.value = ''
    sheet.value = 'half'
  }

  /** "Clear" in the prompt: the words only. Results, ticks and a built plan are left alone. */
  function clearPrompt() {
    prompt.value = ''
  }

  function select(id: string) {
    selectedId.value = selectedId.value === id ? null : id
    sheet.value = 'half'
  }

  /** The venue card's ✕ and Esc. */
  function clearSelection() {
    selectedId.value = null
  }

  /** Plan stop card → show that venue (unlike `select`, a second click does not un-focus it). */
  function focusVenue(id: string) {
    if (result.value?.venues.some((v) => v.id === id)) selectedId.value = id
  }

  /** The row's checkbox / "Add to day". Separate from focusing the row. */
  function togglePick(id: string) {
    if (pickedIds.value.includes(id)) pickedIds.value = pickedIds.value.filter((picked) => picked !== id)
    else if (canPickMore.value && result.value?.venues.some((v) => v.id === id)) pickedIds.value = [...pickedIds.value, id]
  }

  /**
   * "Plan my day": the best loop through the ticked venues, out from and back to where the traveller
   * REALLY is (never the moved radar centre), setting off at the planning time.
   */
  async function planDay() {
    const at = loc.value
    const stops = (result.value?.venues ?? []).filter((v) => pickedIds.value.includes(v.id))
    if (!at || stops.length < MIN_STOPS || planning.value) return
    const seq = ++planSeq
    clearError()
    planning.value = true
    await zoneReady()
    if (seq !== planSeq) return
    const asked = { override: timeOverride.value, zone: timeZone.value }
    /** Another zone that reads the same is no change: at home it usually arrives a moment late. */
    const reads = (zone: string | null) => toLocalTime(deviceNow.value, zone)
    try {
      const response = await deps.api.planDay({
        origin: { lat: at.lat, lng: at.lng, label: (locNamed.value ? at.label : placeName.value).slice(0, 120) },
        localTime: localTime.value,
        mode: travelMode.value,
        timeFormat: timeFormat.value,
        // Everything the plan (and its PDF) shows about a stop travels with it, exactly as the search returned it.
        stops: stops.map((v) => ({
          id: v.id, name: v.name, kind: v.kind, lat: v.location.lat, lng: v.location.lng, hours: v.hours,
          address: v.address, knownFor: v.knownFor, tryThis: v.tryThis,
        })),
      })
      if (seq !== planSeq) return
      plan.value = response
      // The time may have been changed, or put right, while this was being made.
      planTimeChanged.value = timeOverride.value !== asked.override || (!asked.override && reads(timeZone.value) !== reads(asked.zone))
      selectedId.value = null
      sheet.value = 'full'
      planning.value = false
    } catch (err) {
      if (seq !== planSeq) return
      planning.value = false
      fail(err, planDay)
    }
  }

  /** "Back to results": the ticks stay. */
  function closePlan() {
    clearPlan()
    clearError()
    sheet.value = 'half'
  }

  /** Sends the plan back exactly as received; the API renders it, the browser saves it. */
  async function exportPlan() {
    const current = plan.value
    if (!current || exporting.value) return
    exporting.value = true
    clearError()
    try {
      const file = await deps.api.planPdf({ units: units.value, timeFormat: timeFormat.value, locationLabel: placeName.value.slice(0, 120), plan: current })
      deps.saveFile?.(file.blob, file.filename ?? `odyssey-day-plan-${current.date}.pdf`)
    } catch (err) {
      fail(err, exportPlan)
    } finally {
      exporting.value = false
    }
  }

  function toggleSheet() {
    sheet.value = sheet.value === 'full' ? 'half' : 'full'
  }

  /** Opens or lowers the phone sheet on purpose: an invite link, say, needs the whole sheet. */
  function setSheet(size: SheetSize) {
    sheet.value = size
  }

  /**
   * Statuses re-derive locally; only a different *date* needs new data. `byItself` is the clock
   * moving on, or the place's zone arriving: midnight over there can fall in the middle of the
   * visitor's afternoon, and nothing they made may disappear because of it. A plan stays, and the
   * new day is fetched once it is closed; a list is fetched again with its ticks kept.
   */
  function afterTimeChange(byItself = false) {
    const date = datePart(localTime.value)
    if (loc.value && contextDate && date !== contextDate) void refreshContext()
    if (byItself && (plan.value || planning.value)) return Promise.resolve()
    if (result.value && lastQuery && !thinking.value && date !== resultDate) return runSearch(lastQuery, byItself)
    return Promise.resolve()
  }

  function setTime(next: string) {
    if (!isLocalTime(next)) return Promise.resolve()
    if (plan.value && next !== localTime.value) planTimeChanged.value = true
    timeOverride.value = next
    return afterTimeChange()
  }

  /** Back to the live clock. */
  function useNow() {
    if (plan.value && timeOverride.value) planTimeChanged.value = true
    timeOverride.value = null
    deviceNow.value = deps.now()
    return afterTimeChange()
  }

  function tick() {
    deviceNow.value = deps.now()
    return timeOverride.value ? Promise.resolve() : afterTimeChange(true)
  }

  /** A live preview changed the radius without persisting it yet. */
  let unsavedPreview = false
  const savePrefs = () => {
    unsavedPreview = false
    deps.prefs.save({ radius: radius.value, travelMode: travelMode.value, timeFormat: timeFormat.value, temperatureUnit: temperatureUnit.value })
  }

  /**
   * Routed walking / driving times from where the traveller really is (never the moved radar
   * centre). Quiet by design: on failure the straight-line fallback simply stays.
   */
  async function refreshTravelTimes() {
    const at = loc.value
    const venuesNow = result.value?.venues ?? []
    const seq = ++travelSeq
    if (!at || venuesNow.length === 0) {
      travelTimes.value = null
      return
    }
    const mode = travelMode.value
    try {
      const response = await deps.api.travelTimes({
        origin: { lat: at.lat, lng: at.lng },
        mode,
        destinations: venuesNow.slice(0, 25).map((v) => ({ id: v.id, lat: v.location.lat, lng: v.location.lng })),
      })
      if (seq !== travelSeq) return
      travelTimes.value = { mode, byId: Object.fromEntries(response.results.map((r) => [r.id, r])) }
    } catch {
      if (seq === travelSeq) travelTimes.value = null
    }
  }

  /** WALK · DRIVE. Re-times the venues on screen; the search itself does not re-run. */
  function setTravelMode(next: TravelMode) {
    if (next !== 'walk' && next !== 'drive') return Promise.resolve()
    if (next === travelMode.value) return Promise.resolve()
    travelMode.value = next
    travelTimes.value = null
    savePrefs()
    return refreshTravelTimes()
  }

  /** 12H · 24H. Purely how times read; nothing is fetched. */
  function setTimeFormat(next: TimeFormat) {
    if ((next !== '12h' && next !== '24h') || next === timeFormat.value) return
    timeFormat.value = next
    savePrefs()
  }

  /** °C · °F — independent of the distance units. */
  function setTemperatureUnit(next: TemperatureUnit) {
    if ((next !== 'c' && next !== 'f') || next === temperatureUnit.value) return
    temperatureUnit.value = next
    savePrefs()
  }

  function normalizeRadius(next: Radius): Radius {
    const unit = next.unit in RADIUS_LIMITS ? next.unit : DEFAULT_RADIUS.unit
    return { unit, value: clampRadius(Number.isFinite(next.value) ? next.value : DEFAULT_RADIUS.value, unit) }
  }

  /** Radius tile / slider release: applies at once. */
  function setRadius(next: Radius) {
    const { value, unit } = normalizeRadius(next)
    if (value !== radius.value.value || unit !== radius.value.unit || unsavedPreview) {
      radius.value = { value, unit }
      savePrefs()
    }
    // Compared with what the results were fetched for, not with the current state: the slider
    // previews live, so by the time it is released the state already holds the new value. The
    // tolerance (half a step) absorbs the rounding of a km ↔ mi round-trip.
    const tolerance = (stepFor(radius.value.value) * metersPerUnit(radius.value.unit)) / 2 + 5
    const stale = Math.abs(radiusToMeters(radius.value) - searchedRadiusMeters) > tolerance
    return result.value && lastQuery && !thinking.value && stale ? runSearch(lastQuery) : Promise.resolve()
  }

  /**
   * KM · MI. Converts the radius to the nearest step in the other unit and re-labels everything;
   * the ground distance is the same (± rounding), so the results on screen stay — no new search.
   */
  function setUnits(next: Units) {
    const unit = unitFor(next)
    if (unit === radius.value.unit) return
    radius.value = convertRadiusTo(radius.value, unit)
    savePrefs()
  }

  /** Live while the radar's knob (or the slider thumb) is dragged: state only, nothing fetched. */
  function previewRadius(next: Radius) {
    const { value, unit } = normalizeRadius(next)
    radius.value = { unit, value: snapRadius(value, unit) }
    unsavedPreview = true
  }

  /** Live while the radar's centre is dragged. */
  function previewSearchCenter(next: Coordinates) {
    searchCenter.value = { lat: next.lat, lng: next.lng }
  }

  /**
   * A radar drag ended (resize or move). Debounced: with results showing the current query re-runs
   * for the new area — stale responses are dropped by runSearch's sequence check — otherwise only
   * the context tiles refresh for the new centre.
   */
  function commitSearchArea() {
    if (!areaMoved.value) searchCenter.value = null
    savePrefs()
    clearTimeout(areaTimer)
    areaTimer = setTimeout(() => {
      if (!loc.value) return
      // `thinking` counts too: a search already in flight is for the old area and must be superseded.
      const searching = !!lastQuery && (!!result.value || thinking.value)
      if (searching ? isFarFrom(contextAt) : !thinking.value) void refreshContext()
      if (searching) void runSearch(lastQuery)
    }, deps.debounceMs ?? SEARCH_AREA_DEBOUNCE_MS)
  }

  /** Re-centre button (and the mobile layout, where the radar never leaves the user). */
  function recenterSearchArea() {
    if (!searchCenter.value) return
    const wasMoved = areaMoved.value
    searchCenter.value = null
    if (wasMoved) commitSearchArea()
  }

  function openAbout(section: 'about' | 'privacy' | 'cookies' | 'legal' = 'about') {
    aboutSection.value = section
  }

  function closeAbout() {
    aboutSection.value = null
  }

  /** Call once on mount: restore the radius preference, then try the device location quietly. */
  function init() {
    const prefs = deps.prefs.load()
    const saved = prefs?.radius
    if (prefs?.travelMode === 'walk' || prefs?.travelMode === 'drive') travelMode.value = prefs.travelMode
    // Stored preferences from before these two existed fall back to the locale — °F is never inferred from miles.
    const locale = deps.locale?.()
    timeFormat.value = prefs?.timeFormat === '12h' || prefs?.timeFormat === '24h' ? prefs.timeFormat : defaultTimeFormat(locale)
    temperatureUnit.value = prefs?.temperatureUnit === 'c' || prefs?.temperatureUnit === 'f' ? prefs.temperatureUnit : defaultTemperatureUnit(locale)
    if (saved && saved.unit in RADIUS_LIMITS && Number.isFinite(saved.value)) {
      radius.value = { unit: saved.unit, value: clampRadius(saved.value, saved.unit) }
    } else {
      // First run: the unit system follows the browser's region (not persisted until the user chooses).
      radius.value = convertRadiusTo(DEFAULT_RADIUS, unitFor(defaultUnits(locale)))
    }
    // Render from whatever copy we already hold, then revalidate — never blocking first paint.
    if (deps.legal) {
      legal.value = deps.legal.cached().content
      void deps.legal.refresh().then((loaded) => (legal.value = loaded.content))
    }
    return useDevice({ silent: true })
  }

  return {
    // state
    loc, locSource, locating, locBusy, locText, prompt, thinking, result, selectedId, sheet, radius, context, notice,
    following, startFollowing, stopFollowing: stopFollowingNow, nudgeLocation,
    naming, timeZone, timeOverride, searchCenter, locTyped, travelMode, travelTimes, pickedIds, plan, planning, exporting, locDialog, timeFormat, temperatureUnit, legal, aboutSection,
    // derived
    locNamed, placeName, units, center, areaMoved, localTime, today, zoneDiffers, placeClock, timeOverridden, clock, nowMinutes, nowX, hasLoc, needsLoc, idle, hasResults, radiusMeters, venues,
    selected, hasSel, sheetHeight, steps, planSteps, pickedCount, canPickMore, canPlan, showingPlan, planStale, planPath,
    // actions
    init, useDevice, stopLocating, submitLocation, changeLocation, cancelLocationDialog, focusVenue, togglePick, planDay, closePlan, exportPlan, submitPrompt, reset, clearPrompt, select, clearSelection, toggleSheet, setSheet, setTime, useNow, tick,
    setRadius, setUnits, setTimeFormat, setTemperatureUnit, setTravelMode, refreshTravelTimes, previewRadius, previewSearchCenter, commitSearchArea, recenterSearchArea, notify, dismissNotice, retry, openAbout, closeAbout,
  }
}

export type Planner = ReturnType<typeof createPlanner>
