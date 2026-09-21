import type { Coordinates, DistanceUnit, Radius, TravelMode, Venue, Weather } from '~/types/api'
import { hhmmToMinutes } from './time'

export const METERS_PER_KM = 1000
export const METERS_PER_MILE = 1609.344
const FEET_PER_METER = 3.28084
/** Comfortable city walking pace (~4.8 km/h), matching the API's walkMinutes. */
export const WALK_METERS_PER_MINUTE = 80

export const RADIUS_LIMITS: Record<DistanceUnit, { min: number; max: number; step: number }> = {
  km: { min: 0.5, max: 50, step: 0.1 },
  mi: { min: 0.3, max: 30, step: 0.1 },
}

export const DEFAULT_RADIUS: Radius = { value: 2, unit: 'km' }

export function radiusToMeters(radius: Radius): number {
  return Math.round(radius.value * (radius.unit === 'km' ? METERS_PER_KM : METERS_PER_MILE))
}

const trimNumber = (n: number, digits = 1) => String(Number(n.toFixed(digits)))

export function formatRadius(radius: Radius): string {
  return `${trimNumber(radius.value)} ${radius.unit}`
}

export function clampRadius(value: number, unit: DistanceUnit): number {
  const { min, max } = RADIUS_LIMITS[unit]
  return Math.min(max, Math.max(min, value))
}

export function formatDistance(meters: number, unit: DistanceUnit): string {
  if (unit === 'km') {
    if (meters < 1000) return `${Math.max(10, Math.round(meters / 10) * 10)} m`
    return `${trimNumber(meters / METERS_PER_KM)} km`
  }
  const miles = meters / METERS_PER_MILE
  if (miles < 0.1) return `${Math.max(10, Math.round((meters * FEET_PER_METER) / 10) * 10)} ft`
  return `${trimNumber(miles)} mi`
}

export function walkMinutesFor(meters: number): number {
  return Math.max(1, Math.ceil(meters / WALK_METERS_PER_MINUTE))
}

export function formatWalk(minutes: number): string {
  if (minutes < 60) return `${minutes} min`
  const h = Math.floor(minutes / 60)
  const m = minutes % 60
  return m === 0 ? `${h} h` : `${h} h ${m} min`
}

export function formatRating(rating: number | null, count: number | null): string | null {
  if (rating == null) return null
  const stars = `★ ${rating.toFixed(1)}`
  return count == null ? stars : `${stars} · ${count.toLocaleString('en-US')}`
}

export function formatPriceLevel(level: number | null): string | null {
  if (level == null) return null
  return level === 0 ? 'Free' : '€'.repeat(Math.min(4, level))
}

/** °C, or °F when the user works in miles. */
export function formatTemperature(weather: Weather | null, unit: DistanceUnit): string {
  if (!weather) return '—'
  return `${Math.round(unit === 'mi' ? weather.temperatureF : weather.temperatureC)}°`
}

/** Daylight left at the planned time, e.g. "5h 28m"; "—" when unknown, "Dark" after sunset. */
export function formatDaylightLeft(sunset: string | null | undefined, nowMinutes: number, sunrise?: string | null): string {
  if (!sunset) return '—'
  if (sunrise && nowMinutes < hhmmToMinutes(sunrise)) return 'Dark'
  const left = hhmmToMinutes(sunset) - nowMinutes
  if (left <= 0) return 'Dark'
  return `${Math.floor(left / 60)}h ${String(left % 60).padStart(2, '0')}m`
}

/** Two-digit list / pin index: 1 → "01". */
export function padIndex(n: number): string {
  return String(n).padStart(2, '0')
}

/** "7 min", "≈ 7 min" for a straight-line estimate, "…" while a routed time is still loading. */
export function formatTravel(minutes: number | null, estimated: boolean): string {
  if (minutes == null) return '…'
  return `${estimated ? '≈ ' : ''}${formatWalk(minutes)}`
}

export const TRAVEL_LABEL: Record<TravelMode, string> = { walk: 'On foot', drive: 'By car' }

/**
 * Google Maps directions from where the traveller is, in the chosen mode. Without a user position
 * it falls back to the venue's own Maps link.
 */
export function directionsUrl(user: Coordinates | null, venue: Pick<Venue, 'id' | 'location' | 'googleMapsUrl'>, mode: TravelMode): string {
  if (!user) return venue.googleMapsUrl
  const params = new URLSearchParams({
    api: '1',
    origin: `${user.lat},${user.lng}`,
    destination: `${venue.location.lat},${venue.location.lng}`,
  })
  // Mock providers hand out fake ids; a real Places id pins the exact venue.
  if (venue.id && !venue.id.startsWith('mock-')) params.set('destination_place_id', venue.id)
  params.set('travelmode', mode === 'drive' ? 'driving' : 'walking')
  return `https://www.google.com/maps/dir/?${params.toString()}`
}
