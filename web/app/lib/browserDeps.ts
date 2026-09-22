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

export function browserDeps(apiBase: string): PlannerDeps {
  return {
    api: new ApiClient({ baseUrl: apiBase }),
    getPosition: getDevicePosition,
    now: () => new Date(),
    prefs: plannerPrefs,
    legal: createLegalLoader({ baseUrl: apiBase }),
    saveFile,
    locale: () => (typeof navigator === 'undefined' ? undefined : navigator.language),
  }
}
