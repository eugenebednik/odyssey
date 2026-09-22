import type { Coordinates, DistanceUnit, Radius } from '~/types/api'
import { METERS_PER_KM, METERS_PER_MILE, RADIUS_LIMITS } from '~/utils/format'

// Geometry of the radar = the search area. Pure functions: the radar's edge IS the search radius,
// so everything here converts between metres on the ground and pixels on a map.

export type Units = 'metric' | 'imperial'

const EARTH_RADIUS = 6_371_008.8
// One degree of arc on the same sphere distanceMeters() uses, so offsets and distances agree.
const METERS_PER_DEG = (EARTH_RADIUS * Math.PI) / 180
const WEB_MERCATOR_MPP_Z0 = 156_543.03392
/** The search area counts as "moved" once its centre is this far from the user. */
export const MOVED_THRESHOLD_METERS = 25
/** Above this the animated layers are dropped (the ring alone stays) — they would be off-screen anyway. */
export const MAX_ANIMATED_RADIUS_PX = 2600

const rad = (deg: number) => (deg * Math.PI) / 180

export const unitFor = (units: Units): DistanceUnit => (units === 'metric' ? 'km' : 'mi')
export const unitsFor = (unit: DistanceUnit): Units => (unit === 'km' ? 'metric' : 'imperial')

/** First-run default from the browser locale's region: US, GB, LR, MM think in miles. */
export function defaultUnits(locale: string | undefined | null): Units {
  const region = /[-_]([A-Za-z]{2})\b/.exec(locale ?? '')?.[1]?.toUpperCase()
  return region && ['US', 'GB', 'LR', 'MM'].includes(region) ? 'imperial' : 'metric'
}

/** Ground resolution of a Web-Mercator map (Google Maps, 256px tiles). */
export function metersPerPixel(lat: number, zoom: number): number {
  return (WEB_MERCATOR_MPP_Z0 * Math.cos(rad(lat))) / 2 ** zoom
}

export function radiusToPixels(radiusMeters: number, mpp: number): number {
  return radiusMeters / Math.max(mpp, 1e-9)
}

export function distanceMeters(a: Coordinates, b: Coordinates): number {
  const dLat = rad(b.lat - a.lat)
  const dLng = rad(b.lng - a.lng)
  const h = Math.sin(dLat / 2) ** 2 + Math.cos(rad(a.lat)) * Math.cos(rad(b.lat)) * Math.sin(dLng / 2) ** 2
  return 2 * EARTH_RADIUS * Math.asin(Math.min(1, Math.sqrt(h)))
}

/** The point `east` / `north` metres from `from` (flat-earth — exact enough at city scale). */
export function offsetCoordinates(from: Coordinates, east: number, north: number): Coordinates {
  const lat = Math.min(85, Math.max(-85, from.lat + north / METERS_PER_DEG))
  const lngScale = METERS_PER_DEG * Math.max(0.01, Math.cos(rad(from.lat)))
  let lng = from.lng + east / lngScale
  if (lng > 180) lng -= 360
  if (lng < -180) lng += 360
  return { lat, lng }
}

/** A screen-space drag (px, y down) applied to a coordinate. */
export function moveByPixels(from: Coordinates, dx: number, dy: number, mpp: number): Coordinates {
  return offsetCoordinates(from, dx * mpp, -dy * mpp)
}

export function isMoved(user: Coordinates | null, center: Coordinates | null): boolean {
  return !!user && !!center && distanceMeters(user, center) > MOVED_THRESHOLD_METERS
}

/**
 * The radius scale is log-ish so small radii stay precise while the top end reaches 160 km / 100 mi:
 * 0.1 steps below 5, 0.5 to 20, 1 to 50, 5 above. The slider, the radar knob and the arrow keys all
 * move along it.
 */
export function stepFor(value: number): number {
  if (value < 5) return 0.1
  if (value < 20) return 0.5
  if (value < 50) return 1
  return 5
}

export function snapRadius(value: number, unit: DistanceUnit): number {
  const { min, max } = RADIUS_LIMITS[unit]
  const step = stepFor(value)
  const snapped = Number((Math.round(value / step) * step).toFixed(1))
  return Math.min(max, Math.max(min, snapped))
}

export const metersPerUnit = (unit: DistanceUnit) => (unit === 'km' ? METERS_PER_KM : METERS_PER_MILE)

/** The radius for a knob dragged `distancePx` from the centre. */
export function radiusFromDrag(distancePx: number, mpp: number, unit: DistanceUnit): Radius {
  return { unit, value: snapRadius((Math.abs(distancePx) * mpp) / metersPerUnit(unit), unit) }
}

/** One keyboard step up (`+1`) or down (`-1`). */
export function stepRadius(radius: Radius, direction: 1 | -1): Radius {
  // Stepping down from a band edge uses the finer band's step, so 5 → 4.9 rather than 4.5.
  const step = stepFor(direction < 0 ? radius.value - 1e-6 : radius.value)
  return { unit: radius.unit, value: snapRadius(radius.value + direction * step, radius.unit) }
}

/** Same ground distance in the other unit, on that unit's nearest step. */
export function convertRadiusTo(radius: Radius, unit: DistanceUnit): Radius {
  if (radius.unit === unit) return radius
  return { unit, value: snapRadius((radius.value * metersPerUnit(radius.unit)) / metersPerUnit(unit), unit) }
}

/** Arrow keys nudge the search area by a tenth of its radius. */
export function nudgeMeters(radiusMeters: number): number {
  return Math.max(20, radiusMeters / 10)
}

/** The resize knob sits on the ring's east edge. */
export function knobOffset(radiusPx: number): { x: number; y: number } {
  return { x: radiusPx, y: 0 }
}

const scales: Partial<Record<DistanceUnit, number[]>> = {}

/** Every radius the controls can land on, smallest first. The slider's positions index into this. */
export function radiusScale(unit: DistanceUnit): number[] {
  const cached = scales[unit]
  if (cached) return cached
  const { min, max } = RADIUS_LIMITS[unit]
  const values: number[] = []
  for (let v = min; v < max - 1e-9; v = Number((v + stepFor(v)).toFixed(1))) values.push(v)
  values.push(max)
  return (scales[unit] = values)
}

/** Slider position → radius. */
export function sliderToRadius(position: number, unit: DistanceUnit): number {
  const scale = radiusScale(unit)
  return scale[Math.min(scale.length - 1, Math.max(0, Math.round(position)))]!
}

/** Radius → nearest slider position. */
export function radiusToSlider(value: number, unit: DistanceUnit): number {
  const scale = radiusScale(unit)
  let best = 0
  for (let i = 1; i < scale.length; i++) if (Math.abs(scale[i]! - value) < Math.abs(scale[best]! - value)) best = i
  return best
}
