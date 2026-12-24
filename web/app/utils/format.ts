import type { ContextResponse, Coordinates, DistanceUnit, TravelMode, TryThis } from '~/types/api'
import { datePart, dayNumber, formatClock, formatDate, monthDay, timePart, weekdayName, type LocalTime, type TimeFormat } from './time'

export type Units = 'metric' | 'imperial'
export const unitFor = (units: Units): DistanceUnit => (units === 'metric' ? 'km' : 'mi')

/** First-run default from the browser locale's region: US, GB, LR, MM think in miles. */
export function defaultUnits(locale: string | undefined | null): Units {
  const region = /[-_]([A-Za-z]{2})\b/.exec(locale ?? '')?.[1]?.toUpperCase()
  return region && ['US', 'GB', 'LR', 'MM'].includes(region) ? 'imperial' : 'metric'
}

export const METERS_PER_KM = 1000
export const METERS_PER_MILE = 1609.344
const FEET_PER_METER = 3.28084
const FEET_PER_MILE = 5280

/** "1 place", "4 places". */
export function plural(n: number, one: string, many = `${one}s`): string {
  return `${n} ${n === 1 ? one : many}`
}

/** "Your place stays in your day.", "Your 3 places stay in your day." */
export const yourPlaces = (count: number, one: string, many: string) => (count === 1 ? `Your place ${one}` : `Your ${count} places ${many}`)

const trimNumber = (n: number, digits = 1) => String(Number(n.toFixed(digits)))

/** Rounded first, so that nothing is "1000 m" away. */
export function formatDistance(meters: number, unit: DistanceUnit): string {
  const toTen = (n: number) => Math.max(10, Math.round(n / 10) * 10)
  if (unit === 'km') return toTen(meters) < METERS_PER_KM ? `${toTen(meters)} m` : `${trimNumber(meters / METERS_PER_KM)} km`
  const feet = toTen(meters * FEET_PER_METER)
  return feet < FEET_PER_MILE / 10 ? `${feet} ft` : `${trimNumber(Math.max(0.1, meters / METERS_PER_MILE))} mi`
}

/** For somebody who is far away: "17 km", "5,570 km". */
export function roughDistance(meters: number, unit: DistanceUnit): string {
  const far = meters / (unit === 'km' ? METERS_PER_KM : METERS_PER_MILE)
  if (far < 10) return formatDistance(meters, unit)
  return `${(far < 100 ? Math.round(far) : Math.round(far / 10) * 10).toLocaleString('en-US')} ${unit}`
}

/** "45 min", "1 h", "1 h 15 min". */
export function formatMinutes(minutes: number): string {
  const total = Math.max(0, Math.round(minutes))
  const h = Math.floor(total / 60)
  const m = total % 60
  if (h === 0) return `${m} min`
  return m === 0 ? `${h} h` : `${h} h ${m} min`
}

export const TRAVEL_LABEL: Record<TravelMode, string> = { walk: 'On foot', drive: 'By car' }

/** "30 min walk", "20 min drive". */
export function travelText(minutes: number, mode: TravelMode): string {
  return `${formatMinutes(minutes)} ${mode}`
}

/** "Now, 12:40 PM", "Today, 6 PM", "Tomorrow, 10 AM", "Fri, 11 AM", and "Jan 4, 11 AM" a week or more away. */
export function whenText(chosen: LocalTime | null, now: LocalTime, format: TimeFormat): string {
  if (chosen === null) return `Now, ${formatClock(timePart(now), format)}`
  const day = datePart(chosen)
  const ahead = dayNumber(day) - dayNumber(datePart(now))
  const name = ahead === 0 ? 'Today' : ahead === 1 ? 'Tomorrow' : ahead > 1 && ahead < 7 ? weekdayName(day).slice(0, 3) : monthDay(day)
  return `${name}, ${formatClock(timePart(chosen), format)}`
}

/** When a day starts, which can be over: "Today, 3:25 PM", "Yesterday, 12:10 PM", "Sat, Dec 26, 9 AM". */
export function startText(start: LocalTime, now: LocalTime, format: TimeFormat): string {
  const day = datePart(start)
  const ahead = dayNumber(day) - dayNumber(datePart(now))
  const name = ahead === 0 ? 'Today' : ahead === 1 ? 'Tomorrow' : ahead === -1 ? 'Yesterday' : formatDate(day)
  return `${name}, ${formatClock(timePart(start), format)}`
}

/** The same inside a sentence: "Hours are for tomorrow, 10 AM." */
export function whenInSentence(chosen: LocalTime, now: LocalTime, format: TimeFormat): string {
  const day = datePart(chosen)
  const ahead = dayNumber(day) - dayNumber(datePart(now))
  return `${ahead === 0 ? 'today' : ahead === 1 ? 'tomorrow' : formatDate(day)}, ${formatClock(timePart(chosen), format)}`
}

/** 1 to 4. No currency signs: the API names no currency, and "€€" in New York is wrong. */
const PRICES = ['', 'low prices', 'medium prices', 'high prices', 'very high prices']

export function priceText(level: number | null): string | null {
  return (level !== null && PRICES[level]) || null
}

/** "★ 4.8 from 5,210 reviews · medium prices", or as much of it as is known. */
export function ratingText(venue: { rating: number | null; ratingCount: number | null; priceLevel: number | null }): string | null {
  const { rating, ratingCount: count } = venue
  const stars = rating === null ? null : `★ ${rating.toFixed(1)}${count ? ` from ${count.toLocaleString('en-US')} ${count === 1 ? 'review' : 'reviews'}` : ''}`
  return [stars, priceText(venue.priceLevel)].filter(Boolean).join(' · ') || null
}

/** "Try: Water Lilies room (praised in reviews)" */
export function tryText(item: TryThis): string {
  return `Try: ${item.name} (${item.source === 'reviews' ? 'praised in reviews' : 'widely known'})`
}

export type TemperatureUnit = 'c' | 'f'

/** First-run default from the locale's region: the handful of places that think in Fahrenheit. */
export function defaultTemperatureUnit(locale: string | undefined | null): TemperatureUnit {
  const region = /[-_]([A-Za-z]{2})\b/.exec(locale ?? '')?.[1]?.toUpperCase()
  return region && ['US', 'BS', 'BZ', 'KY', 'PW', 'LR', 'FM', 'MH'].includes(region) ? 'f' : 'c'
}

type Sky = Pick<ContextResponse, 'weather' | 'daylight'>

/**
 * "46°F and clear. Dark from 4:32 PM." when deciding what to do; `short` is the end of the day's own
 * line: "46°F, dark from 4:32 PM." Parts the server does not know are left out.
 */
export function weatherText(sky: Sky | null, unit: TemperatureUnit, format: TimeFormat, short = false): string | null {
  const w = sky?.weather
  const degrees = w ? `${Math.round(unit === 'f' ? w.temperatureF : w.temperatureC)}°${unit.toUpperCase()}` : null
  const dark = sky?.daylight ? `ark from ${formatClock(sky.daylight.sunset, format)}` : null
  if (short) return [degrees, dark && (degrees ? `d${dark}` : `D${dark}`)].filter(Boolean).join(', ').concat('.').replace(/^\.$/, '') || null
  const now = degrees && `${degrees}${w!.condition ? ` and ${w!.condition.toLowerCase()}` : ''}.`
  return [now, dark && `D${dark}.`].filter(Boolean).join(' ') || null
}

export interface MapPlace extends Coordinates {
  /** A Google Places id, when it is one. */
  id?: string
}

/**
 * Google Maps directions. Without `from` Google starts where the phone is, which is what somebody on
 * the way wants, and keeps their position out of the link. Without a `mode` it chooses the way of
 * travelling: from another country that is a flight.
 */
export function directionsUrl(to: MapPlace, mode: TravelMode | null, from?: MapPlace | null): string {
  const params = new URLSearchParams({ api: '1' })
  if (from) {
    params.set('origin', `${from.lat},${from.lng}`)
    if (isPlaceId(from.id)) params.set('origin_place_id', from.id)
  }
  params.set('destination', `${to.lat},${to.lng}`)
  if (isPlaceId(to.id)) params.set('destination_place_id', to.id)
  if (mode) params.set('travelmode', mode === 'drive' ? 'driving' : 'walking')
  return `https://www.google.com/maps/dir/?${params.toString()}`
}

/** Mock providers hand out made-up ids; a real one pins the exact venue. */
const isPlaceId = (id: string | undefined): id is string => !!id && !id.startsWith('mock-')
