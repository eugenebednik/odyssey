import type { Coordinates, DistanceUnit, Radius, TravelMode, Venue, Weather } from '~/types/api'
import { hhmmToMinutes } from './time'

export const METERS_PER_KM = 1000
export const METERS_PER_MILE = 1609.344
const FEET_PER_METER = 3.28084
/** Comfortable city walking pace (~4.8 km/h), matching the API's walkMinutes. */
export const WALK_METERS_PER_MINUTE = 80

export const RADIUS_LIMITS: Record<DistanceUnit, { min: number; max: number; step: number }> = {
  km: { min: 0.5, max: 160, step: 0.1 },
  mi: { min: 0.3, max: 100, step: 0.1 },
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
  return count == null ? stars : `${stars} · ${count.toLocaleString('en-US')} ${count === 1 ? 'review' : 'reviews'}`
}

/** Google's five levels, in words: the API names no currency, and "€€" in New York is wrong. */
const PRICE_LEVELS = ['Free', 'Inexpensive', 'Moderate prices', 'Expensive', 'Very expensive']

export function formatPriceLevel(level: number | null): string | null {
  return level == null ? null : PRICE_LEVELS[level] ?? null
}

export type TemperatureUnit = 'c' | 'f'

/** The temperature unit is its own preference — it does not follow km / mi. */
export function formatTemperature(weather: Weather | null, unit: TemperatureUnit): string {
  if (!weather) return '—'
  return `${Math.round(unit === 'f' ? weather.temperatureF : weather.temperatureC)}°`
}

/** First-run default from the locale's region: the handful of places that think in Fahrenheit. */
export function defaultTemperatureUnit(locale: string | undefined | null): TemperatureUnit {
  const region = /[-_]([A-Za-z]{2})\b/.exec(locale ?? '')?.[1]?.toUpperCase()
  return region && ['US', 'BS', 'BZ', 'KY', 'PW', 'LR', 'FM', 'MH'].includes(region) ? 'f' : 'c'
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

/** City driving pace assumed for the radius hint (50 km/h). */
export const DRIVE_METERS_PER_MINUTE = 50_000 / 60
const WALKABLE_RADIUS: Record<DistanceUnit, number> = { km: 5, mi: 3 }

/**
 * Radius tile sub-label. A walking estimate only makes sense for a walkable radius; driving gets a
 * by-car estimate; anything else just says the tile is adjustable.
 */
export function radiusHint(radius: Radius, mode: TravelMode): string | null {
  const meters = radiusToMeters(radius)
  if (mode === 'drive') return `≈ ${formatWalk(Math.max(1, Math.ceil(meters / DRIVE_METERS_PER_MINUTE)))} by car`
  if (radius.value <= WALKABLE_RADIUS[radius.unit]) return `≈ ${formatWalk(walkMinutesFor(meters))} on foot`
  return null
}

/** Plan summaries: "5h 35m", "45m". */
export function formatDuration(minutes: number): string {
  const total = Math.max(0, Math.round(minutes))
  const h = Math.floor(total / 60)
  const m = total % 60
  if (h === 0) return `${m}m`
  return m === 0 ? `${h}h` : `${h}h ${String(m).padStart(2, '0')}m`
}

/** "Sun 20 Sep" from `YYYY-MM-DD`, without going through a timezone. */
export function formatPlanDate(date: string): string {
  const [y, m, d] = date.split('-').map(Number)
  if (!y || !m || !d) return date
  const day = new Date(Date.UTC(y, m - 1, d))
  return `${['Sun', 'Mon', 'Tue', 'Wed', 'Thu', 'Fri', 'Sat'][day.getUTCDay()]} ${d} ${['Jan', 'Feb', 'Mar', 'Apr', 'May', 'Jun', 'Jul', 'Aug', 'Sep', 'Oct', 'Nov', 'Dec'][m - 1]}`
}
