// Hand-written from docs/api-contract.md — change the contract first, then this file.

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
  /** Which one it is ("Illinois, United States"), when a search finds more than one. */
  detail?: string | null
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
  /** Centre of the search area. `label` is read by the language model: left out for a place without a name. */
  location: Coordinates & { label?: string }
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
  /** The windows of the date asked about. */
  today: HoursWindow[]
  /** 7 dates from the asked one on, holidays included. Null = unknown; absent = a server from before there was one. */
  week?: DatedWindows[] | null
  /** An ordinary week, 7 entries. Null = unknown. */
  usual?: WeekdayWindows[] | null
}

export interface DatedWindows {
  /** `YYYY-MM-DD` */
  date: string
  /** Empty = closed that day. */
  windows: HoursWindow[]
}

export interface WeekdayWindows {
  /** 1 = Monday to 7 = Sunday. */
  weekday: number
  windows: HoursWindow[]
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
  googleMapsUrl: string | null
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
  /** `today` holds the windows of the date being planned; `week` and `usual` stay out. */
  hours: Pick<VenueHours, 'status' | 'alwaysOpen' | 'today'>
  /** The stay the person chose, 15 to 480. Wins over the advice. */
  dwellMinutes?: number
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
  /** The stops stay in the order given, and no model is asked. */
  keepOrder?: boolean
  /** 2–8 (1–8 with `keepOrder`), unique ids. */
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
  /** The stay before it was shortened: the number to send back as `dwellMinutes`. */
  intendedMinutes: number
  /** "" for a day changed by hand: the note from before is kept, by `id`. */
  note: string
  warning: string | null
  /** Echoed back from the request (nullable / absent when it was not sent). */
  address?: string | null
  knownFor?: string | null
  tryThis?: TryThis[]
}

export interface PlanResponse {
  /** Null for a day changed by hand. */
  headline: string | null
  mode: TravelMode
  date: string
  /** The time to leave. Later than the `localTime` asked for when the first place is not open yet. */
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
  meta: { providers: Record<string, string | null> }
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
// Signing in is needed only to start a trip; everything else works signed out.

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
  /** Deleting this account starts with Apple asking once more who this is. */
  confirmsWithApple?: boolean
}

/** What Apple hands out when somebody confirms that it is them. */
export interface AppleConfirmation {
  authorizationCode: string
  identityToken: string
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
  /** You have blocked this person: neither of you sees the other on the map. */
  blocked?: boolean
  /** For the host only: what this person was reported for. By whom, nobody is told. */
  reports?: string[]
}

/** What somebody can say is wrong with a person or a day. The server may know more of them one day. */
export type ReportReason = 'unkind' | 'offensive' | 'stranger' | 'other'

/** The one day plan a trip is sharing, and who put it there. */
export interface SharedPlan {
  title: string
  setBy: string
  setAt: string
  plan: TripPlan
  /** For the host only: what the day was reported for. */
  reports?: string[]
}

export interface Trip {
  code: string
  name: string
  shareUrl: string
  /** When it is deleted: 30 days after it is over. */
  expiresAt: string
  /** The date at the place, the same in every country: show it as it is. Null = none was set. */
  lastDay: string | null
  /** The clock that date is on. */
  timeZone: string | null
  /** The instant it is over. Without a last day that is `expiresAt`. */
  endsAt: string
  over: boolean
  /** The server's time as it answered: `endsAt` is measured against it, for a device's own clock may be wrong. */
  now: string
  youAreHost: boolean
  /** False after somebody was removed: the link lets nobody new in until the host opens it again. */
  inviteOpen?: boolean
  sharedPlan: SharedPlan | null
  members: TripMember[]
}

/** Joining or creating hands back the pass that proves membership on later calls. */
export interface TripResponse {
  trip: Trip
  tripToken: string
}

/** Every other answer with a trip. A `tripToken` in it takes the place of the pass that was sent. */
export interface TripAnswer {
  trip: Trip
  tripToken?: string
}

/** `arrive`/`depart` are "HH:MM" and let a member see which stop the group is at *now*. */
export interface TripStop {
  name: string
  kind?: string | null
  lat: number
  lng: number
  arrive?: string | null
  depart?: string | null
}

/** What a trip keeps of a day: never where it starts, and no route. */
export interface TripPlan {
  date?: string | null
  mode?: TravelMode | null
  /** The zone the times are in, from `POST /v1/context`. It decides which stop is next. */
  timeZone?: string | null
  /** When the day sets off. A day that does so shortly before midnight has its first stop on the next morning. */
  startTime?: string | null
  stops: TripStop[]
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

/** A link that was just made. */
export interface CreatedPlanLink {
  id: string
  shareUrl: string
  expiresAt: string
}
