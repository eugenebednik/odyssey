import type { Radius, TravelMode } from '~/types/api'

// "How far can it be?": eight answers in minutes, because people know how long they want to walk
// and not how many metres that is. One answer sets the distance and the way of getting there.

export interface Reach {
  mode: TravelMode
  minutes: number
}

export const REACHES: readonly Reach[] = [
  { mode: 'walk', minutes: 15 }, { mode: 'walk', minutes: 30 }, { mode: 'walk', minutes: 45 }, { mode: 'walk', minutes: 60 },
  { mode: 'drive', minutes: 10 }, { mode: 'drive', minutes: 20 }, { mode: 'drive', minutes: 40 }, { mode: 'drive', minutes: 60 },
]

export const DEFAULT_REACH: Reach = { mode: 'walk', minutes: 30 }

/** Straight-line radius: minutes × 80 m on foot or 833 m by car, divided by the detour of 1.3, rounded. */
const METERS: Record<TravelMode, Record<number, number>> = {
  walk: { 15: 900, 30: 1850, 45: 2800, 60: 3700 },
  drive: { 10: 6400, 20: 12_800, 40: 25_600, 60: 38_500 },
}
const METERS_PER_MINUTE: Record<TravelMode, number> = { walk: 80, drive: 833 }
const DETOUR = 1.3

export const sameReach = (a: Reach, b: Reach) => a.mode === b.mode && a.minutes === b.minutes

/** One of the eight, or null. For what comes out of storage. */
export function readReach(value: unknown): Reach | null {
  const v = value as Partial<Reach> | null
  return REACHES.find((r) => r.mode === v?.mode && r.minutes === v?.minutes) ?? null
}

export function reachMeters(reach: Reach): number {
  return METERS[reach.mode][reach.minutes] ?? METERS.walk[30]!
}

/** As the API wants it: always in km, whatever unit is shown. */
export function reachRadius(reach: Reach): Radius {
  return { value: reachMeters(reach) / 1000, unit: 'km' }
}

/**
 * The next one further out, for "Look within a … instead". After an hour on foot comes 20 minutes
 * by car: 10 would hardly reach further. After an hour by car there is none.
 */
export function nextReach(reach: Reach): Reach | null {
  if (reach.mode === 'walk' && reach.minutes === 60) return { mode: 'drive', minutes: 20 }
  const next = REACHES[REACHES.findIndex((r) => sameReach(r, reach)) + 1]
  return next?.mode === reach.mode ? next : null
}

/**
 * The radius somebody had before there were eight choices, as the nearest of them. Somebody who
 * went by car keeps the car; a wide circle on foot becomes a drive.
 */
export function nearestReach(meters: number, mode: TravelMode = 'walk'): Reach {
  const choices = mode === 'drive' ? REACHES.filter((r) => r.mode === 'drive') : REACHES
  return choices.reduce((best, r) => (Math.abs(reachMeters(r) - meters) < Math.abs(reachMeters(best) - meters) ? r : best))
}

/**
 * How long the way takes, from the straight line, until the routed time is known. Reckoned with the
 * same detour as the circle itself, so nothing inside "30 min walk" says 31.
 */
export function estimateMinutes(meters: number, reach: Reach): number {
  const minutes = Math.max(1, Math.ceil((meters * DETOUR) / METERS_PER_MINUTE[reach.mode]))
  return meters <= reachMeters(reach) ? Math.min(minutes, reach.minutes) : minutes
}

/** A day can only be in one area: further than this from the nearest picked place is another one. */
export const FAR_METERS = 100_000
