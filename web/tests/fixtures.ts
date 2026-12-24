import type {
  Account, ContextResponse, HoursWindow, NamedLocation, PlanLink, PlanRequest, PlanResponse, Trip, TripMember, Venue, VenueHours, VenueSearchResponse,
} from '~/types/api'
import { addDays, hhmmToMinutes, minutesToHhmm, weekdayOf } from '~/utils/time'

// Shapes and values as the API sends them: taken from its answers with mock providers, on Wednesday,
// 23 December 2026.

export const DATE = '2026-12-23'
/** 12:40 in New York, 17:40 in Lisbon. */
export const NOW = new Date('2026-12-23T17:40:00Z')
export const NEW_YORK_ZONE = 'America/New_York'
export const LISBON_ZONE = 'Europe/Lisbon'

/** The API writes "neighbourhood · city". */
export const SOHO: NamedLocation = { lat: 40.7233, lng: -74, label: 'SoHo · New York', city: 'New York' }
export const LISBON: NamedLocation = { lat: 38.7118, lng: -9.13, label: 'Alfama · Lisbon', city: 'Lisbon' }
export const SPRINGFIELDS: NamedLocation[] = [
  { label: 'Springfield', detail: 'Illinois, United States', city: 'Springfield', lat: 39.7817, lng: -89.6501 },
  { label: 'Springfield', detail: 'Missouri, United States', city: 'Springfield', lat: 37.209, lng: -93.2923 },
  { label: 'Springfield', detail: 'Massachusetts, United States', city: 'Springfield', lat: 42.1015, lng: -72.5898 },
]

/** The same windows every day, unless `week` or `usual` say otherwise. */
export function makeHours(windows: HoursWindow[] = [{ open: '10:00', close: '18:00' }], overrides: Partial<VenueHours> = {}): VenueHours {
  return {
    status: windows.length > 0 ? 'open' : 'closed',
    statusText: windows.length > 0 ? `Open until ${windows[0]!.close}` : 'Closed today',
    alwaysOpen: false,
    today: windows,
    week: Array.from({ length: 7 }, (_, i) => ({ date: addDays(DATE, i), windows })),
    usual: Array.from({ length: 7 }, (_, i) => ({ weekday: i + 1, windows })),
    ...overrides,
  }
}

/** What the API says about a place without opening hours, such as a park. */
export const UNKNOWN_HOURS: VenueHours = { status: 'unknown', statusText: 'Hours unknown', alwaysOpen: false, today: [], week: null, usual: null }

/** Other windows on some dates: a holiday, say. */
export function onDates(hours: VenueHours, dates: Record<string, HoursWindow[]>): VenueHours {
  return { ...hours, week: hours.week!.map((day) => ({ ...day, windows: dates[day.date] ?? day.windows })) }
}

/** Other windows on some weekdays of an ordinary week (1 = Monday). */
export function onWeekdays(hours: VenueHours, days: Record<number, HoursWindow[]>): VenueHours {
  return {
    ...hours,
    week: hours.week!.map((day) => ({ ...day, windows: days[weekdayOf(day.date)] ?? day.windows })),
    usual: hours.usual!.map((day) => ({ ...day, windows: days[day.weekday] ?? day.windows })),
  }
}

export function makeContext(overrides: Partial<ContextResponse> = {}): ContextResponse {
  return {
    weather: { temperatureC: 8, temperatureF: 46.4, condition: 'Clear' },
    daylight: { sunrise: '07:17', sunset: '16:32', remainingMinutes: 232 },
    timeZone: NEW_YORK_ZONE,
    ...overrides,
  }
}

export function makeVenue(overrides: Partial<Venue> = {}): Venue {
  return {
    id: 'mock-city-museum-of-art',
    name: 'City Museum of Art',
    kind: 'Art museum',
    blurb: 'Impressionists on the top floor, and a quiet courtyard.',
    knownFor: 'Impressionist collection and rooftop view',
    tryThis: [{ name: 'Water Lilies room', source: 'reviews' }],
    location: { lat: 40.727838, lng: -73.995807 },
    address: 'Mock Street 19',
    distanceMeters: 616,
    walkMinutes: 8,
    rating: 4.8,
    ratingCount: 5210,
    priceLevel: 2,
    hours: makeHours(),
    googleMapsUrl: 'https://maps.google.com/?cid=19',
    websiteUrl: 'https://example.com/art',
    ...overrides,
  }
}

export const ART = makeVenue()
export const DESIGN = makeVenue({
  id: 'mock-museum-of-design', name: 'Museum of Design', kind: 'Design & architecture', location: { lat: 40.72483, lng: -74.011453 },
  distanceMeters: 980, walkMinutes: 12, address: 'Mock Street 17', hours: makeHours([{ open: '11:00', close: '20:00' }]), knownFor: null, tryThis: [],
})
export const MARITIME = makeVenue({
  id: 'mock-maritime-museum', name: 'Maritime Museum', kind: 'History', location: { lat: 40.716374, lng: -73.984176 },
  distanceMeters: 1540, walkMinutes: 19, address: 'Mock Street 16', hours: makeHours([{ open: '10:00', close: '17:00' }]),
})
export const MARKET = makeVenue({
  id: 'mock-market-hall', name: 'Market Hall', kind: 'Food hall', location: { lat: 40.726276, lng: -73.999308 },
  distanceMeters: 336, walkMinutes: 4, address: 'Mock Street 12', hours: makeHours([{ open: '08:00', close: '20:00' }]),
})
export const KITCHEN = makeVenue({
  id: 'mock-nordic-kitchen', name: 'Nordic Kitchen', kind: 'Restaurant', location: { lat: 40.715206, lng: -73.987275 },
  distanceMeters: 1400, walkMinutes: 18, address: 'Mock Street 14', hours: makeHours([{ open: '17:00', close: '24:00' }], { status: 'closed', statusText: 'Opens 17:00' }),
})
export const PARK = makeVenue({
  id: 'mock-riverside-park', name: 'Riverside Park', kind: 'Park', location: { lat: 40.7205, lng: -73.991 },
  distanceMeters: 820, walkMinutes: 10, address: null, rating: null, ratingCount: null, priceLevel: null, hours: UNKNOWN_HOURS, websiteUrl: null,
})

export const MUSEUMS = [MARITIME, ART, DESIGN]
export const LUNCH = [MARKET, KITCHEN]

export function makeResponse(venues: Venue[] = MUSEUMS): VenueSearchResponse {
  return {
    intent: { key: 'museums', label: 'Museums · today' },
    summary: `${venues.length} places for museums nearby.`,
    venues,
    meta: { radiusMeters: 1850, candidatesChecked: 38, providers: { llm: 'heuristic', places: 'mock' } },
  }
}

/** Minutes the server allows without being told how long. */
export const DEFAULT_STAY = 60
export const LEG = { minutes: 10, meters: 800 }

/**
 * Answers a plan request the way the server does, with ten minutes between any two places: it
 * leaves later when the first place is not open yet, waits at the door, and cuts a stay at closing time.
 */
export function answerPlan(request: PlanRequest): PlanResponse {
  const asked = hhmmToMinutes(request.localTime.slice(11))
  const windowOf = (hours: PlanRequest['stops'][number]['hours']) => hours.today.map((w) => ({ open: hhmmToMinutes(w.open), close: hhmmToMinutes(w.close) }))[0]
  const first = windowOf(request.stops[0]!.hours)
  const start = Math.max(asked, (first?.open ?? 0) - LEG.minutes)
  let at = start
  const stops = request.stops.map((stop, i) => {
    const window = windowOf(stop.hours)
    const reached = at + LEG.minutes
    const arrive = Math.max(reached, window?.open ?? 0)
    const intended = stop.dwellMinutes ?? DEFAULT_STAY
    const late = window !== undefined && arrive >= window.close
    const dwell = window && !late ? Math.min(intended, window.close - arrive) : intended
    at = arrive + dwell
    return {
      id: stop.id, order: i + 1, name: stop.name, kind: stop.kind, location: { lat: stop.lat, lng: stop.lng },
      travelMinutes: LEG.minutes, distanceMeters: LEG.meters, arrive: minutesToHhmm(arrive), depart: minutesToHhmm(at), waitMinutes: arrive - reached,
      dwellMinutes: dwell, intendedMinutes: intended,
      note: request.keepOrder ? '' : `About ${stop.name}.`,
      warning: late ? 'Likely closed when you get there.' : null,
      address: stop.address ?? null, knownFor: stop.knownFor ?? null, tryThis: stop.tryThis ?? [],
    }
  })
  const end = at + LEG.minutes
  const visits = stops.reduce((sum, stop) => sum + stop.dwellMinutes, 0)
  return {
    headline: request.keepOrder ? null : 'A loop through your picks, ordered to keep the road time short.',
    mode: request.mode, date: request.localTime.slice(0, 10), startTime: minutesToHhmm(start), endTime: minutesToHhmm(end), endsNextDay: end >= 1440,
    totalMinutes: end - start, travelMinutes: LEG.minutes * (stops.length + 1), visitMinutes: visits,
    waitMinutes: stops.reduce((sum, stop) => sum + stop.waitMinutes, 0), distanceMeters: LEG.meters * (stops.length + 1),
    stops,
    returnLeg: { travelMinutes: LEG.minutes, distanceMeters: LEG.meters, arrive: minutesToHhmm(end) },
    encodedPolyline: null,
    meta: { providers: { llm: request.keepOrder ? null : 'heuristic', routing: 'estimate', orderedBy: request.keepOrder ? 'person' : 'optimizer' } },
  }
}

export const ANA: Account = { id: 'account-ana', displayName: 'Ana', email: 'ana@example.com', provider: 'apple' }

export function makeMember(overrides: Partial<TripMember> = {}): TripMember {
  return { id: 'member-ana', displayName: 'Ana', isHost: true, isYou: true, sharing: false, position: null, ...overrides }
}

export function makeTrip(overrides: Partial<Trip> = {}): Trip {
  return {
    code: 'K7M2PQ4T', name: 'SoHo, Dec 23', shareUrl: 'https://odyssey.example/t/K7M2PQ4T', expiresAt: '2027-01-22T17:40:00Z',
    lastDay: null, timeZone: null, endsAt: '2027-01-22T17:40:00Z', over: false, now: NOW.toISOString(), youAreHost: true, sharedPlan: null, members: [makeMember()], ...overrides,
  }
}

/** A day sent as a link: names, kinds, places and times. It says neither where it started nor which clock its times are by. */
export function makePlanLink(plan: Partial<PlanLink['plan']> = {}, overrides: Partial<PlanLink> = {}): PlanLink {
  return {
    id: 'TEFMWCXEPR', title: 'SoHo, Dec 23', shareUrl: 'https://odyssey.example/p/TEFMWCXEPR', sharedAt: '2026-12-22T19:45:07Z', expiresAt: '2027-01-21T19:45:07Z',
    plan: {
      stops: [
        { name: 'Maritime Museum', lat: 40.716374, lng: -73.984176, kind: 'History', arrive: '11:00', depart: '12:30' },
        { name: 'City Museum of Art', lat: 40.727838, lng: -73.995807, kind: 'Art museum', arrive: '12:47', depart: '14:17' },
      ],
      date: DATE, mode: 'walk', ...plan,
    },
    ...overrides,
  }
}
