import type { Coordinates, TravelMode } from '~/types/api'
import { METERS_PER_KM, METERS_PER_MILE } from '~/utils/format'
import { ApiClient } from './apiClient'
import { isOver, NOT_KEPT, parseStoredDay, type DayStore, type StoredDay } from './dayStore'
import type { KnownTrip } from './groupTrip'
import type { PermissionState, PlannerDeps, Prefs } from './planner'
import { nearestReach, readReach } from './reach'
import type { Trail } from './trail'

const PREFS_KEY = 'odyssey.prefs'
const DAY_KEY = 'odyssey.day'
export const DEVICE_FIX_TIMEOUT_MS = 12_000

/**
 * One fix. Rejects on denial, on timeout, and when there is no such thing here (http, old browser).
 *
 * It has no deadline of its own: `timeout` is only counted by the browser from the moment it is
 * allowed to look. While its question is still on screen nothing runs out, however long that takes.
 */
export function getDevicePosition(): Promise<Coordinates> {
  return new Promise((resolve, reject) => {
    if (typeof navigator === 'undefined' || !navigator.geolocation) {
      reject(new Error('Geolocation unavailable'))
      return
    }
    // A watch that is running already knows. Asking the browser again gets no answer until it
    // has a new position (see `deviceWatch`): with a watch running whose last report was 64 s
    // old, this same request timed out in Chrome.
    const known = deviceWatch?.latest
    if (known) {
      resolve({ lat: known.lat, lng: known.lng })
      return
    }
    navigator.geolocation.getCurrentPosition(
      (pos) => {
        justFound = { fix: fixOf(pos), at: Date.now() }
        resolve({ lat: pos.coords.latitude, lng: pos.coords.longitude })
      },
      reject,
      { enableHighAccuracy: true, timeout: DEVICE_FIX_TIMEOUT_MS, maximumAge: 60_000 },
    )
  })
}

/**
 * Whether this site may use the location: told once now and again whenever it changes, for somebody
 * who goes and allows it in the browser's own settings. A browser that cannot say never calls.
 */
export function watchLocationPermission(onState: (state: PermissionState) => void): () => void {
  if (typeof navigator === 'undefined' || !navigator.permissions?.query) return () => {}
  let stopped = false
  let status: PermissionStatus | null = null
  const tell = () => {
    if (!stopped && status) onState(status.state)
  }
  navigator.permissions.query({ name: 'geolocation' }).then((found) => {
    status = found
    if (stopped) return
    found.addEventListener('change', tell)
    tell()
  }, () => {})
  return () => {
    stopped = true
    status?.removeEventListener('change', tell)
  }
}

/**
 * How things are shown and how far to look: nothing about the person. Kept under one key.
 * Storage can throw (private mode, blocked site data): the app must work without it.
 */
export const plannerPrefs: PlannerDeps['prefs'] = {
  load() {
    try {
      const parsed: unknown = JSON.parse(localStorage.getItem(PREFS_KEY) ?? 'null')
      return typeof parsed === 'object' && parsed !== null ? readPrefs(parsed as Record<string, unknown>) : null
    } catch {
      return null
    }
  },
  save(prefs) {
    try {
      localStorage.setItem(PREFS_KEY, JSON.stringify(prefs))
    } catch {
      // ignore
    }
  },
}

/** Up to December 2026 the same key held `{ value, unit, travelMode, timeFormat, temperatureUnit }`, with any radius. */
function readPrefs(raw: Record<string, unknown>): Partial<Prefs> {
  const out: Partial<Prefs> = {}
  const units = raw.units ?? (raw.unit === 'km' ? 'metric' : raw.unit === 'mi' ? 'imperial' : null)
  if (units === 'metric' || units === 'imperial') out.units = units
  if (raw.timeFormat === '12h' || raw.timeFormat === '24h') out.timeFormat = raw.timeFormat
  if (raw.temperatureUnit === 'c' || raw.temperatureUnit === 'f') out.temperatureUnit = raw.temperatureUnit
  const reach = readReach(raw.reach)
  if (reach) out.reach = reach
  else if (typeof raw.value === 'number' && Number.isFinite(raw.value) && raw.value > 0 && (raw.unit === 'km' || raw.unit === 'mi')) {
    const mode: TravelMode = raw.travelMode === 'drive' ? 'drive' : 'walk'
    out.reach = nearestReach(raw.value * (raw.unit === 'km' ? METERS_PER_KM : METERS_PER_MILE), mode)
  }
  return out
}

/** Written for a moment before the day is removed, so that every other open tab hears of it. */
const FORGET = 'forget'

/** The day somebody is putting together, in this browser only (lib/dayStore.ts says what is in it). */
export const browserDayStore: DayStore & { clearEverywhere(): void } = {
  load() {
    try {
      const raw = localStorage.getItem(DAY_KEY)
      // Removed, the note would tell the other tabs that the day was cleared.
      if (raw === null || raw === NOT_KEPT) return null
      const stored = parseStoredDay(raw)
      if (stored === null) localStorage.removeItem(DAY_KEY)
      return stored
    } catch {
      return null
    }
  },
  save(day) {
    try {
      localStorage.setItem(DAY_KEY, JSON.stringify(day))
      return true
    } catch {
      // Full, or not allowed. An older day that is still there would come back in place of this one, so a
      // note that needs less room takes its place. The other tabs keep the day they have on screen.
      try {
        localStorage.setItem(DAY_KEY, NOT_KEPT)
      } catch {
        this.clear()
      }
      return false
    }
  },
  clear() {
    try {
      localStorage.removeItem(DAY_KEY)
    } catch {
      // Storage blocked: then there is none in it either.
    }
  },
  clearEverywhere() {
    try {
      localStorage.setItem(DAY_KEY, FORGET)
    } catch {
      // As above.
    }
    this.clear()
  },
}

/** Somebody signed out in another tab: what this one still holds in memory is theirs too. */
export function onForgottenElsewhere(forget: () => void): () => void {
  return onDayElsewhere((value) => {
    if (value === FORGET) forget()
  })
}

/** The day was changed in another tab, cleared there (null), or there was no room there to keep it. */
export function onChangedElsewhere(change: (day: StoredDay | null | typeof NOT_KEPT) => void): () => void {
  return onDayElsewhere((value) => {
    if (value === NOT_KEPT) return change(NOT_KEPT)
    const day = value === null ? null : parseStoredDay(value)
    // What cannot be read is no reason to give up a day.
    if (value === null || day !== null) change(day)
  })
}

function onDayElsewhere(tell: (value: string | null) => void): () => void {
  if (typeof window === 'undefined') return () => {}
  const onStorage = (event: StorageEvent) => {
    // Without a key: all of the storage was emptied.
    if (event.key === DAY_KEY || event.key === null) tell(event.newValue)
  }
  window.addEventListener('storage', onStorage)
  return () => window.removeEventListener('storage', onStorage)
}

/** Saves a blob through a temporary object-URL link — no navigation, nothing left behind. */
export function saveFile(blob: Blob, filename: string): void {
  const url = URL.createObjectURL(blob)
  const link = document.createElement('a')
  link.href = url
  link.download = filename
  link.rel = 'noopener'
  link.style.display = 'none'
  document.body.append(link)
  link.click()
  link.remove()
  setTimeout(() => URL.revokeObjectURL(url), 10_000)
}

const TRIP_PASS_PREFIX = 'odyssey.trip.'

type DeviceFix = { lat: number, lng: number, accuracyM?: number }
type DeviceWatch = {
  id: number
  listeners: Set<{ onFix: (fix: DeviceFix) => void, onError: (err: unknown) => void }>
  /** What the watch last reported. Null before a first fix, and once the device has lost it. */
  latest: DeviceFix | null
}

/** GeolocationPositionError.code, by number: the class itself does not exist outside a browser. */
const PERMISSION_DENIED = 1
const POSITION_UNAVAILABLE = 2

/**
 * The one watch this page holds, whoever is listening: the planner moving the person's own pin, a
 * group trip sharing a position, or both.
 *
 * One, because a browser reports a position to a page once. It reports when it has a new one,
 * to every watch on the page together, and a watch started after that hears nothing until the
 * next. On a laptop on a desk the next can be a long way off. The trip's own watch, started
 * while the planner's was running, waited out its 15 seconds and failed, on a device that knew
 * where it was (measured in Chrome 158 on macOS: the first watch had a fix in 5 ms, and a
 * second one started 1.5 s later got "Timeout expired" and no fix in 22 s).
 */
let deviceWatch: DeviceWatch | null = null

/**
 * What `getDevicePosition` has only just been told. The planner starts its watch in the same moment, and
 * for the browser that position is used up as well: on a device that does not move, the watch stayed silent
 * and "Show me on the map" gave up after 20 seconds, though the way to the group started right here.
 */
let justFound: { fix: DeviceFix; at: number } | null = null
const JUST_NOW_MS = 5_000

const fixOf = (pos: GeolocationPosition): DeviceFix => ({
  lat: pos.coords.latitude,
  lng: pos.coords.longitude,
  accuracyM: Number.isFinite(pos.coords.accuracy) ? Math.round(pos.coords.accuracy) : undefined,
})

/**
 * A continuous fix: for the person's own pin, and for sharing a position inside a group trip. Returns
 * the stopper.
 *
 * Every caller listens to the same watch (see `deviceWatch`). One that joins a watch already
 * running is told at once what it last reported. That is not a stale position: the watch has
 * been running since, and would have said if the device had moved.
 *
 * `enableHighAccuracy` is on because the point is telling a group which end of the street you
 * are on, and `maximumAge: 0` because a cached fix from ten minutes ago is exactly the stale
 * pin the trip view is designed not to show.
 */
export function watchDevicePosition(
  onFix: (fix: DeviceFix) => void,
  onError: (err: unknown) => void,
): () => void {
  if (typeof navigator === 'undefined' || !navigator.geolocation) {
    onError(new Error('Geolocation unavailable'))
    return () => {}
  }

  const listener = { onFix, onError }
  const watch = deviceWatch ?? startDeviceWatch(navigator.geolocation)
  const known = watch.latest
  watch.listeners.add(listener)

  // On the next turn, as a browser would: the caller does not hold its stopper yet.
  if (known) {
    queueMicrotask(() => {
      if (watch.listeners.has(listener)) onFix(known)
    })
  }

  return () => {
    watch.listeners.delete(listener)
    if (watch.listeners.size === 0) endDeviceWatch(watch)
  }
}

function startDeviceWatch(geolocation: Geolocation): DeviceWatch {
  const known = justFound && Date.now() - justFound.at < JUST_NOW_MS ? justFound.fix : null
  const watch: DeviceWatch = { id: 0, listeners: new Set(), latest: known }
  deviceWatch = watch
  justFound = null

  watch.id = geolocation.watchPosition(
    (pos) => {
      const fix = fixOf(pos)
      watch.latest = fix
      for (const listener of [...watch.listeners]) listener.onFix(fix)
    },
    (err) => {
      const code = (err as { code?: unknown } | null)?.code
      // The device no longer knows where it is, so its last answer is not one to hand to
      // whoever joins next. The watch itself carries on.
      if (code === POSITION_UNAVAILABLE) watch.latest = null
      for (const listener of [...watch.listeners]) listener.onError(err)
      // A refusal ends the watch in the browser, so it ends here too: the next caller starts
      // a new one and gets its own answer, not silence from a dead one.
      if (code === PERMISSION_DENIED) endDeviceWatch(watch)
    },
    { enableHighAccuracy: true, maximumAge: 0, timeout: 15_000 },
  )

  return watch
}

function endDeviceWatch(watch: DeviceWatch): void {
  if (deviceWatch !== watch) return
  deviceWatch = null
  justFound = null
  navigator.geolocation.clearWatch(watch.id)
}

/** Trips by code and name, under a key of their own: nothing that grants access. A single one is stored without a list, as it always was. */
function namedTrips(key: string) {
  return {
    read(): KnownTrip[] {
      try {
        const parsed: unknown = JSON.parse(localStorage.getItem(key) ?? 'null')
        return (Array.isArray(parsed) ? parsed : [parsed]).flatMap((one: unknown) => {
          if (typeof one !== 'object' || one === null) return []
          const { code, name, endsAt } = one as Record<string, unknown>
          return typeof code === 'string' && typeof name === 'string' ? [{ code, name, ...(typeof endsAt === 'string' ? { endsAt } : {}) }] : []
        })
      } catch {
        return []
      }
    },
    write(trips: KnownTrip[]): void {
      try {
        if (trips.length === 0) localStorage.removeItem(key)
        else localStorage.setItem(key, JSON.stringify(trips.length === 1 ? trips[0] : trips))
      } catch {
        // Storage blocked: the invite link is still the way back, as it always was.
      }
    },
  }
}

const left = namedTrips('odyssey.left-trip')
/** The last trip this browser left, so "you can join again" is a button rather than a hope that somebody still has the link. */
export const leftTrips = {
  read: (): KnownTrip | null => left.read()[0] ?? null,
  write: (trip: KnownTrip | null) => left.write(trip === null ? [] : [trip]),
}
/** The trips this browser is in, the one opened last first, for the way back to them. */
export const openTrips = namedTrips('odyssey.open-trip')

/**
 * One trip pass per trip, kept so that reloading the page does not add you to the map a second
 * time. It grants nothing beyond that one trip and carries no position.
 */
export const tripPasses = {
  read(code: string): string | null {
    try {
      return localStorage.getItem(TRIP_PASS_PREFIX + code)
    } catch {
      return null
    }
  },
  write(code: string, pass: string | null): void {
    try {
      if (pass === null) localStorage.removeItem(TRIP_PASS_PREFIX + code)
      else localStorage.setItem(TRIP_PASS_PREFIX + code, pass)
    } catch {
      // Storage blocked: the person is asked for a name again next time, which is survivable.
    }
  },
  codes(): string[] {
    try {
      const keys = Array.from({ length: localStorage.length }, (_, i) => localStorage.key(i) ?? '')
      return keys.filter((key) => key.startsWith(TRIP_PASS_PREFIX)).map((key) => key.slice(TRIP_PASS_PREFIX.length))
    } catch {
      // Storage blocked: then there is none in it either.
      return []
    }
  },
  clear(): void {
    for (const code of tripPasses.codes()) tripPasses.write(code, null)
  },
}

/** A pass says itself until when it is good, as every token of this kind does: in its middle part. */
function endOfPass(pass: string): number | null {
  try {
    const { exp } = JSON.parse(atob(pass.split('.')[1]!.replace(/-/g, '+').replace(/_/g, '/'))) as { exp?: unknown }
    return typeof exp === 'number' ? exp * 1000 : null
  } catch {
    return null
  }
}

/**
 * At every start, whatever page it is: what the privacy page says is gone by then goes. That is the
 * day once it is over, and the pass of a trip that is.
 */
export function tidyUp(now: Date): void {
  for (const code of tripPasses.codes()) {
    const end = endOfPass(tripPasses.read(code) ?? '')
    if (end !== null && end <= now.getTime()) tripPasses.write(code, null)
  }
  const open = openTrips.read()
  const still = open.filter((trip) => tripPasses.read(trip.code) !== null)
  if (still.length < open.length) openTrips.write(still)
  const day = browserDayStore.load()
  if (day && isOver(day, now)) browserDayStore.clear()
}

const clients = new Map<string, ApiClient>()

/**
 * The one API client of this page, whichever part of it asks. Each client gets a session of its
 * own, so a planner and a trip panel with one each asked for two before anything else, and one
 * of them did not hear when the other signed out.
 *
 * Kept only in a browser. A server that renders the page answers many people with one module, and
 * a client holds the token of one of them.
 */
export function browserApi(apiBase: string): ApiClient {
  // Node has a `localStorage`, too, and a server has one for all its visitors: not for a token.
  if (typeof window === 'undefined') return new ApiClient({ baseUrl: apiBase, store: { read: () => null, write: () => {} } })
  const known = clients.get(apiBase)
  if (known) return known
  const client = new ApiClient({ baseUrl: apiBase })
  clients.set(apiBase, client)
  return client
}

/** A finger rather than a mouse: somebody who may be out on the street with it. */
export function isTouch(): boolean {
  return typeof window !== 'undefined' && typeof window.matchMedia === 'function' && window.matchMedia('(pointer: coarse)').matches
}

export function browserDeps(apiBase: string, trail: Trail): PlannerDeps {
  return {
    api: browserApi(apiBase),
    trail,
    getPosition: getDevicePosition,
    watchPermission: watchLocationPermission,
    watchPosition: watchDevicePosition,
    now: () => new Date(),
    prefs: plannerPrefs,
    dayStore: browserDayStore,
    saveFile,
    touch: isTouch,
    locale: () => (typeof navigator === 'undefined' ? undefined : navigator.language),
  }
}
