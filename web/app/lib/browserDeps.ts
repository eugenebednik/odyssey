import type { Coordinates } from '~/types/api'
import { ApiClient } from './apiClient'
import { createLegalLoader } from './legal'
import type { PlannerDeps, Prefs } from './planner'

const PREFS_KEY = 'odyssey.prefs'
export const DEVICE_FIX_DEADLINE_MS = 12_000

/** One-shot device fix. Rejects on denial, timeout, or when the API is missing (http, old browser). */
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
    // The API's own `timeout` does not run while the browser's permission prompt is open, so an
    // ignored prompt would leave the app "locating" forever. This deadline covers that too.
    const deadline = setTimeout(() => reject(new Error('Geolocation timed out')), DEVICE_FIX_DEADLINE_MS)
    navigator.geolocation.getCurrentPosition(
      (pos) => {
        clearTimeout(deadline)
        resolve({ lat: pos.coords.latitude, lng: pos.coords.longitude })
      },
      (err) => {
        clearTimeout(deadline)
        reject(err)
      },
      { enableHighAccuracy: true, timeout: 10_000, maximumAge: 60_000 },
    )
  })
}

/**
 * The only things persisted anywhere — display preferences, nothing about the user: search radius
 * (value + unit system), travel mode, clock format and temperature unit.
 * Storage can throw (private mode, blocked site data) — the app must work without it.
 */
export const plannerPrefs: PlannerDeps['prefs'] = {
  load() {
    try {
      const raw = localStorage.getItem(PREFS_KEY)
      if (!raw) return null
      const parsed = JSON.parse(raw) as { value?: unknown; unit?: unknown; travelMode?: unknown; timeFormat?: unknown; temperatureUnit?: unknown } | null
      if (!parsed || typeof parsed !== 'object') return null
      const out: Partial<Prefs> = {}
      if (typeof parsed.value === 'number' && (parsed.unit === 'km' || parsed.unit === 'mi')) {
        out.radius = { value: parsed.value, unit: parsed.unit }
      }
      if (parsed.travelMode === 'walk' || parsed.travelMode === 'drive') out.travelMode = parsed.travelMode
      if (parsed.timeFormat === '12h' || parsed.timeFormat === '24h') out.timeFormat = parsed.timeFormat
      if (parsed.temperatureUnit === 'c' || parsed.temperatureUnit === 'f') out.temperatureUnit = parsed.temperatureUnit
      return out
    } catch {
      return null
    }
  },
  save(prefs) {
    try {
      localStorage.setItem(PREFS_KEY, JSON.stringify({
        value: prefs.radius.value, unit: prefs.radius.unit, travelMode: prefs.travelMode, timeFormat: prefs.timeFormat, temperatureUnit: prefs.temperatureUnit,
      }))
    } catch {
      // ignore
    }
  },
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
 * The one watch this page holds, whoever is listening: the planner moving the "You" pin, a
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
 * A continuous fix: for the "You" pin, and for sharing a position inside a group trip. Returns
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
  const watch: DeviceWatch = { id: 0, listeners: new Set(), latest: null }
  deviceWatch = watch

  watch.id = geolocation.watchPosition(
    (pos) => {
      const fix: DeviceFix = {
        lat: pos.coords.latitude,
        lng: pos.coords.longitude,
        accuracyM: Number.isFinite(pos.coords.accuracy) ? Math.round(pos.coords.accuracy) : undefined,
      }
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
  navigator.geolocation.clearWatch(watch.id)
}

/**
 * The last trip this browser left, so "you can rejoin later" is a button rather than a hope
 * that somebody still has the link. Only a code and a name — nothing that grants access.
 */
const LEFT_TRIP_KEY = 'odyssey.left-trip'

export const leftTrips = {
  read(): { code: string, name: string } | null {
    try {
      const raw = localStorage.getItem(LEFT_TRIP_KEY)
      if (raw === null) return null
      const parsed: unknown = JSON.parse(raw)
      if (typeof parsed !== 'object' || parsed === null) return null
      const { code, name } = parsed as Record<string, unknown>
      return typeof code === 'string' && typeof name === 'string' ? { code, name } : null
    } catch {
      return null
    }
  },
  write(trip: { code: string, name: string } | null): void {
    try {
      if (trip === null) localStorage.removeItem(LEFT_TRIP_KEY)
      else localStorage.setItem(LEFT_TRIP_KEY, JSON.stringify(trip))
    } catch {
      // Storage blocked: the invite link is still the way back, as it always was.
    }
  },
}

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
  clear(): void {
    try {
      const keys = Array.from({ length: localStorage.length }, (_, i) => localStorage.key(i))
      for (const key of keys) if (key?.startsWith(TRIP_PASS_PREFIX)) localStorage.removeItem(key)
    } catch {
      // Storage blocked: then there is none in it either.
    }
  },
}

const clients = new Map<string, ApiClient>()

/**
 * The one API client of this page, whichever part of it asks. Each client gets a session of its
 * own, so a planner and a trip panel with one each asked for two before anything else, and one
 * of them did not hear when the other signed out.
 */
export function browserApi(apiBase: string): ApiClient {
  const known = clients.get(apiBase)
  if (known) return known
  const client = new ApiClient({ baseUrl: apiBase })
  clients.set(apiBase, client)
  return client
}

export function browserDeps(apiBase: string): PlannerDeps {
  return {
    api: browserApi(apiBase),
    getPosition: getDevicePosition,
    watchPosition: watchDevicePosition,
    now: () => new Date(),
    prefs: plannerPrefs,
    legal: createLegalLoader({ baseUrl: apiBase }),
    saveFile,
    locale: () => (typeof navigator === 'undefined' ? undefined : navigator.language),
  }
}
