// Hand-written from docs/api-contract.md — change the contract first, then this file.

export type ClientKind = 'web' | 'ios'
export type DistanceUnit = 'km' | 'mi'

export interface Coordinates {
  lat: number
  lng: number
}

export interface NamedLocation extends Coordinates {
  /** Display name; falls back to "lat, lng" when nothing is known about the place. */
  label: string
  /** Town / city part of the label. */
  city?: string | null
}

export interface SessionResponse {
  token: string
  tokenType: 'Bearer'
  expiresAt: string
}

export interface LocationSearchResponse {
  results: NamedLocation[]
}

export interface ReverseLocationResponse {
  location: NamedLocation
}

export interface Weather {
  temperatureC: number
  temperatureF: number
  condition: string
}

export interface Daylight {
  sunrise: string
  sunset: string
  remainingMinutes: number
}

export interface ContextResponse {
  weather: Weather | null
  daylight: Daylight | null
  timeZone: string | null
}

export interface Radius {
  value: number
  unit: DistanceUnit
}

export interface VenueSearchRequest {
  /** Centre of the search area (the radar). */
  location: Coordinates & { label?: string }
  /** Where the traveller actually is — only sent while the search area is moved off them. */
  origin?: Coordinates
  /** Wall-clock time at the searched location, `YYYY-MM-DDTHH:mm`. */
  localTime: string
  radius: Radius
  query: string
  limit?: number
}

export type IntentKey = 'cycling' | 'museums' | 'eating' | 'exploring' | 'other'
export type HoursStatus = 'open' | 'closing_soon' | 'closed' | 'unknown'

export interface HoursWindow {
  /** `HH:mm` */
  open: string
  /** `HH:mm`; `close` ≤ `open` means it closes after midnight. */
  close: string
}

export interface VenueHours {
  status: HoursStatus
  statusText: string
  alwaysOpen: boolean
  today: HoursWindow[]
}

export interface Venue {
  id: string
  name: string
  kind: string
  blurb: string
  location: Coordinates
  address: string | null
  distanceMeters: number
  walkMinutes: number
  rating: number | null
  ratingCount: number | null
  priceLevel: number | null
  hours: VenueHours
  googleMapsUrl: string
  websiteUrl: string | null
}

export interface VenueSearchResponse {
  intent: { key: IntentKey; label: string }
  summary: string
  venues: Venue[]
  meta: {
    radiusMeters: number
    candidatesChecked: number
    providers: { llm: string; places: string }
  }
}

export type TravelMode = 'walk' | 'drive'

export interface TravelTimesRequest {
  /** The traveller's actual position — never the moved radar centre. */
  origin: Coordinates
  mode: TravelMode
  /** 1–25, ids unique. */
  destinations: (Coordinates & { id: string })[]
}

export interface TravelTimeResult {
  id: string
  minutes: number
  /** Travelled distance for the mode. */
  distanceMeters: number
  /** No route was available: a straight-line estimate — prefix with "≈". */
  estimated: boolean
}

export interface TravelTimesResponse {
  mode: TravelMode
  source: string
  results: TravelTimeResult[]
}

export interface ApiErrorEnvelope {
  error: {
    code: string
    message: string
    details?: Record<string, string[]>
  }
}
