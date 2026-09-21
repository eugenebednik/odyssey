import { computed, ref } from 'vue'
import type { ContextResponse, Coordinates, NamedLocation, Radius, TravelMode, TravelTimeResult, Venue, VenueSearchResponse } from '~/types/api'
import type { ApiClient } from './apiClient'
import { describeError } from './apiClient'
import { barSegments, deriveStatus, hoursText, nowMarkerX, type BarSegment, type DerivedStatus } from '~/utils/hours'
import { DEFAULT_RADIUS, RADIUS_LIMITS, clampRadius, directionsUrl, formatDistance, formatTravel, padIndex, radiusToMeters } from '~/utils/format'
import { convertRadiusTo, defaultUnits, isMoved, metersPerUnit, snapRadius, stepFor, unitFor, unitsFor, type Units } from './radar'
import { datePart, isLocalTime, minutesOfDay, timePart, toLocalTime, type LocalTime } from '~/utils/time'

export type LocationSource = 'device' | 'manual'
export type SheetSize = 'half' | 'full'

export interface PlannerDeps {
  api: Pick<ApiClient, 'searchLocations' | 'reverseLocation' | 'context' | 'searchVenues' | 'travelTimes'>
  /** Resolves with a device fix, rejects when denied / unavailable. */
  getPosition: () => Promise<Coordinates>
  now: () => Date
  prefs: { load: () => Partial<Prefs> | null; save: (prefs: Prefs) => void }
  /** Browser locale, for the first-run unit system. */
  locale?: () => string | undefined
  /** Pause before a dragged search area re-queries. */
  debounceMs?: number
}

/** The only things persisted: how far to search and how the traveller gets around. */
export interface Prefs {
  radius: Radius
  travelMode: TravelMode
}

export interface Notice {
  label: string
  message: string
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
  selected: boolean
}

/** Mobile sheet heights from the design README (px). */
// idle / results are one control row (KM·MI, WALK·DRIVE, radius) taller than the README's 150 / 320.
export const SHEET_HEIGHTS = { idle: 210, thinking: 170, results: 364, selected: 484, full: 640 } as const

/** Dragging the radar re-queries this long after the drag ends. */
export const SEARCH_AREA_DEBOUNCE_MS = 400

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

  // — time: live device clock unless the user overrides it —
  const deviceNow = ref<Date>(deps.now())
  const timeOverride = ref<LocalTime | null>(null)

  // — prompt / results —
  const prompt = ref('')
  const thinking = ref(false)
  const result = ref<VenueSearchResponse | null>(null)
  const selectedId = ref<string | null>(null)
  const sheet = ref<SheetSize>('half')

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
  let areaTimer: ReturnType<typeof setTimeout> | undefined

  const localTime = computed<LocalTime>(() => timeOverride.value ?? toLocalTime(deviceNow.value))
  const timeOverridden = computed(() => timeOverride.value !== null)
  const clock = computed(() => timePart(localTime.value))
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

  const hasLoc = computed(() => loc.value !== null)
  const needsLoc = computed(() => !loc.value && !locating.value)
  const idle = computed(() => !thinking.value && !result.value)
  const hasResults = computed(() => !!result.value && !thinking.value)
  const radiusMeters = computed(() => radiusToMeters(radius.value))
  const units = computed<Units>(() => unitsFor(radius.value.unit))
  /** Where the search happens: the dragged radar centre, else the user. */
  const center = computed<Coordinates | null>(() => searchCenter.value ?? loc.value)
  const areaMoved = computed(() => isMoved(loc.value, searchCenter.value))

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
          status: deriveStatus(venue.hours, nowMinutes.value),
          hoursText: hoursText(venue.hours),
          dist: formatDistance(routed?.distanceMeters ?? venue.distanceMeters, radius.value.unit),
          travel: formatTravel(minutes, routed ? routed.estimated : true),
          directionsUrl: directionsUrl(loc.value, venue, travelMode.value),
          segments: barSegments(venue.hours),
          selected: venue.id === selectedId.value,
        }
      })
      : [],
  )
  const selected = computed<VenueView | null>(() => venues.value.find((v) => v.selected) ?? null)
  const hasSel = computed(() => selected.value !== null)

  const sheetHeight = computed(() => {
    if (thinking.value) return SHEET_HEIGHTS.thinking
    if (!result.value) return SHEET_HEIGHTS.idle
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

  function fail(err: unknown) {
    notice.value = describeError(err)
  }

  function dismissNotice() {
    notice.value = null
  }

  function clearResults() {
    clearTimeout(areaTimer)
    travelSeq++
    travelTimes.value = null
    searchSeq++
    thinking.value = false
    result.value = null
    selectedId.value = null
    lastQuery = ''
    resultDate = ''
  }

  function setLocation(next: NamedLocation, source: LocationSource) {
    clearResults()
    searchCenter.value = null
    loc.value = next
    locSource.value = source
    locText.value = ''
    void refreshContext()
  }

  async function refreshContext() {
    const at = center.value
    if (!at) return
    const seq = ++contextSeq
    const time = localTime.value
    contextDate = datePart(time)
    try {
      const next = await deps.api.context(at, time)
      if (seq === contextSeq) context.value = next
    } catch {
      // The tiles are garnish — they fall back to "—" rather than interrupting the user.
      if (seq === contextSeq) context.value = null
    }
  }

  /** Device location. `silent` is the automatic attempt on load — the gate itself explains a failure. */
  async function useDevice(options: { silent?: boolean } = {}) {
    if (locating.value) return
    locating.value = true
    try {
      const coords = await deps.getPosition()
      let label = coordsLabel(coords)
      let city: string | null = null
      try {
        const named = (await deps.api.reverseLocation(coords)).location
        label = named.label
        city = named.city ?? null
      } catch {
        // Keep the coordinate label; the fix itself is still good.
      }
      locTyped.value = ''
      setLocation({ lat: coords.lat, lng: coords.lng, label, city }, 'device')
    } catch {
      if (!options.silent) {
        notice.value = { label: 'Location unavailable', message: 'Your device didn’t share a location — set it manually.' }
      }
    } finally {
      locating.value = false
    }
  }

  async function submitLocation(text: string = locText.value) {
    const query = text.trim()
    if (!query || locBusy.value) return
    locBusy.value = true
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
      fail(err)
    } finally {
      locBusy.value = false
    }
  }

  /** Location pill → back to the gate. Detected location is never assumed correct. */
  function changeLocation() {
    clearResults()
    contextSeq++
    searchCenter.value = null
    loc.value = null
    context.value = null
    prompt.value = ''
    locText.value = ''
  }

  async function runSearch(query: string) {
    const at = loc.value
    if (!at) return
    const seq = ++searchSeq
    const time = localTime.value
    thinking.value = true
    result.value = null
    selectedId.value = null
    try {
      const moved = areaMoved.value && searchCenter.value
      const response = await deps.api.searchVenues({
        // Centred: the user's own (labelled) position. Moved: the radar centre, plus where the
        // traveller really is so distances still read from them.
        location: moved ? { lat: moved.lat, lng: moved.lng } : { lat: at.lat, lng: at.lng, label: at.label.slice(0, 120) },
        ...(moved ? { origin: { lat: at.lat, lng: at.lng } } : {}),
        localTime: time,
        radius: { ...radius.value },
        query,
      })
      if (seq !== searchSeq) return
      result.value = response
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
      fail(err)
    }
  }

  /** Enter / Plan / a suggestion chip. An empty prompt does nothing. */
  function submitPrompt(text: string = prompt.value) {
    const query = text.trim().slice(0, 200)
    if (!query || !loc.value) return Promise.resolve()
    prompt.value = query
    return runSearch(query)
  }

  /** "New request" / "Clear": drops prompt and results, keeps the location. */
  function reset() {
    clearResults()
    prompt.value = ''
  }

  function select(id: string) {
    selectedId.value = selectedId.value === id ? null : id
    sheet.value = 'half'
  }

  function toggleSheet() {
    sheet.value = sheet.value === 'full' ? 'half' : 'full'
  }

  /** Statuses re-derive locally; only a different *date* needs new data. */
  function afterTimeChange() {
    const date = datePart(localTime.value)
    if (loc.value && contextDate && date !== contextDate) void refreshContext()
    if (result.value && lastQuery && !thinking.value && date !== resultDate) return runSearch(lastQuery)
    return Promise.resolve()
  }

  function setTime(next: string) {
    if (!isLocalTime(next)) return Promise.resolve()
    timeOverride.value = next
    return afterTimeChange()
  }

  /** Back to the live device clock. */
  function useNow() {
    timeOverride.value = null
    deviceNow.value = deps.now()
    return afterTimeChange()
  }

  function tick() {
    deviceNow.value = deps.now()
    return timeOverride.value ? Promise.resolve() : afterTimeChange()
  }

  /** A live preview changed the radius without persisting it yet. */
  let unsavedPreview = false
  const savePrefs = () => {
    unsavedPreview = false
    deps.prefs.save({ radius: radius.value, travelMode: travelMode.value })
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
      if (lastQuery && (result.value || thinking.value)) void runSearch(lastQuery)
      else if (!thinking.value) void refreshContext()
    }, deps.debounceMs ?? SEARCH_AREA_DEBOUNCE_MS)
  }

  /** Re-centre button (and the mobile layout, where the radar never leaves the user). */
  function recenterSearchArea() {
    if (!searchCenter.value) return
    const wasMoved = areaMoved.value
    searchCenter.value = null
    if (wasMoved) commitSearchArea()
  }

  /** Call once on mount: restore the radius preference, then try the device location quietly. */
  function init() {
    const prefs = deps.prefs.load()
    const saved = prefs?.radius
    if (prefs?.travelMode === 'walk' || prefs?.travelMode === 'drive') travelMode.value = prefs.travelMode
    if (saved && saved.unit in RADIUS_LIMITS && Number.isFinite(saved.value)) {
      radius.value = { unit: saved.unit, value: clampRadius(saved.value, saved.unit) }
    } else {
      // First run: the unit system follows the browser's region (not persisted until the user chooses).
      radius.value = convertRadiusTo(DEFAULT_RADIUS, unitFor(defaultUnits(deps.locale?.())))
    }
    return useDevice({ silent: true })
  }

  return {
    // state
    loc, locSource, locating, locBusy, locText, prompt, thinking, result, selectedId, sheet, radius, context, notice,
    timeOverride, searchCenter, locTyped, travelMode, travelTimes,
    // derived
    locNamed, placeName, units, center, areaMoved, localTime, timeOverridden, clock, nowMinutes, nowX, hasLoc, needsLoc, idle, hasResults, radiusMeters, venues,
    selected, hasSel, sheetHeight, steps,
    // actions
    init, useDevice, submitLocation, changeLocation, submitPrompt, reset, select, toggleSheet, setTime, useNow, tick,
    setRadius, setUnits, setTravelMode, refreshTravelTimes, previewRadius, previewSearchCenter, commitSearchArea, recenterSearchArea, dismissNotice,
  }
}

export type Planner = ReturnType<typeof createPlanner>
