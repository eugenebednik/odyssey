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
  /** Which sign-in providers this deployment can use; empty means signing in is off. */
  signInProviders?: ('apple' | 'google')[]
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
  /** For the clock times inside `summary` and `blurb`; everything under `hours` stays 24-hour. */
  timeFormat?: '12h' | '24h'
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

/** Something specific worth trying here — verified server-side against this venue's own reviews. */
export interface TryThis {
  name: string
  source: 'reviews' | 'well_known'
}

export interface Venue {
  id: string
  name: string
  kind: string
  blurb: string
  /** What the place is known for (≤120 chars), or null. */
  knownFor: string | null
  /** 0–3 verified suggestions; often empty. */
  tryThis: TryThis[]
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

export interface PlanStopRequest extends Coordinates {
  id: string
  name: string
  kind: string
  /** Straight from the search response. */
  hours: VenueHours
  /** Passed through as received so the plan and its PDF can show where to go, why, and what to try. */
  address?: string | null
  knownFor?: string | null
  tryThis?: TryThis[]
}

export interface PlanRequest {
  /** The traveller's real position: start and end of the loop. */
  origin: Coordinates & { label?: string }
  localTime: string
  mode: TravelMode
  /** 2–8, unique ids. */
  stops: PlanStopRequest[]
  /** So the times inside the API's sentences (warnings, notes, headline) read in the user's clock. */
  timeFormat?: '12h' | '24h'
}

export interface PlanStop {
  id: string
  order: number
  name: string
  kind: string
  location: Coordinates
  /** The leg TO this stop. */
  travelMinutes: number
  distanceMeters: number
  /** When the visit starts. A wait at the door is already in it: never add `waitMinutes`. */
  arrive: string
  depart: string
  waitMinutes: number
  /** Already shortened when the place closes before the stay is over. */
  dwellMinutes: number
  note: string
  warning: string | null
  /** Echoed back from the request (nullable / absent when it was not sent). */
  address?: string | null
  knownFor?: string | null
  tryThis?: TryThis[]
}

export interface PlanResponse {
  headline: string
  mode: TravelMode
  date: string
  /** The time to leave. Can be later than the `localTime` asked for: never compare the two. */
  startTime: string
  endTime: string
  endsNextDay: boolean
  totalMinutes: number
  travelMinutes: number
  visitMinutes: number
  waitMinutes: number
  distanceMeters: number
  stops: PlanStop[]
  returnLeg: { travelMinutes: number; distanceMeters: number; arrive: string }
  /** Google encoded polyline (precision 5) of the whole loop; null → draw straight segments. */
  encodedPolyline: string | null
  meta: { providers: Record<string, string> }
}

export interface PlanPdfRequest {
  units: 'metric' | 'imperial'
  timeFormat?: '12h' | '24h'
  locationLabel: string
  /** The plan exactly as received. */
  plan: PlanResponse
}

export interface ApiErrorEnvelope {
  error: {
    code: string
    message: string
    details?: Record<string, string[]>
  }
}

// ---- Accounts and group trips ---------------------------------------------------
// Signing in is needed only to host a trip or save a plan; everything else works signed out.

export interface Account {
  id: string
  displayName: string
  email: string | null
  provider: 'apple' | 'google'
}

export interface SignInResponse {
  token: string
  tokenType: string
  expiresAt: string
  account: Account
}

/**
 * Where one member is right now. Null whenever there is nothing worth drawing — not opted in,
 * opted out, or gone quiet — because the map draws the same nothing for all three.
 */
export interface TripPosition {
  lat: number
  lng: number
  accuracyM: number | null
  at: string
}

export interface TripMember {
  id: string
  displayName: string
  isHost: boolean
  isYou: boolean
  sharing: boolean
  position: TripPosition | null
}

/** The one day plan a trip is sharing, and who put it there. */
export interface SharedPlan {
  title: string
  setBy: string
  setAt: string
  plan: SavedPlanPayload
}

export interface Trip {
  code: string
  name: string
  shareUrl: string
  expiresAt: string
  youAreHost: boolean
  sharedPlan: SharedPlan | null
  members: TripMember[]
}

/** Joining or creating hands back the pass that proves membership on later calls. */
export interface TripResponse {
  trip: Trip
  tripToken: string
}

export interface SavedPlanPayload {
  /** `arrive`/`depart` are "HH:MM" and let a member see which stop the group is at *now*. */
  stops: { name: string, lat: number, lng: number, arrive?: string | null, depart?: string | null }[]
  [key: string]: unknown
}

/** A member's own way to where the group is going — their route, not the plan's. */
export interface MemberRoute {
  stop: { index: number, name: string, lat: number, lng: number, arrive: string | null, depart: string | null }
  minutes: number
  distanceMeters: number
  /** Null when no route came back; draw a straight line instead. */
  encodedPolyline: string | null
  estimated: boolean
}

/** A day plan sent as a link, /p/{id}. Kept 30 days; never says where the sharer started. */
export interface PlanLink {
  id: string
  title: string
  shareUrl: string
  sharedAt: string
  expiresAt: string
  plan: {
    date?: string
    mode?: 'walk' | 'drive'
    stops: { name: string, kind?: string, lat: number, lng: number, arrive?: string, depart?: string }[]
  }
}

export interface SavedPlan {
  id: string
  title: string
  savedAt: string
  plan: SavedPlanPayload
}
