import type { ContextResponse, PlanResponse, Venue, VenueHours, VenueSearchResponse } from '~/types/api'
import type { VenueView } from '~/lib/planner'
import { barSegments, deriveStatus, hoursText } from '~/utils/hours'
import { directionsUrl, formatDistance, formatTravel, padIndex } from '~/utils/format'

export const LISBON = { lat: 38.7118, lng: -9.13, label: 'Alfama · Lisbon', city: 'Lisbon' }

export function makeHours(overrides: Partial<VenueHours> = {}): VenueHours {
  return { status: 'open', statusText: 'Open until 18:00', alwaysOpen: false, today: [{ open: '10:00', close: '18:00' }], ...overrides }
}

/** What the API says about Lisbon: the zone is what decides which clock its hours are read by. */
export function makeContext(overrides: Partial<ContextResponse> = {}): ContextResponse {
  return {
    weather: { temperatureC: 22, temperatureF: 71.6, condition: 'Clear' },
    daylight: { sunrise: '07:21', sunset: '19:48', remainingMinutes: 328 },
    timeZone: 'Europe/Lisbon',
    ...overrides,
  }
}

export function makeVenue(overrides: Partial<Venue> = {}): Venue {
  return {
    id: 'v1',
    name: 'City Museum of Art',
    kind: 'Art museum',
    blurb: 'Free entry after 16:00 today.',
    knownFor: 'Impressionist collection and rooftop view',
    tryThis: [{ name: 'Water Lilies room', source: 'reviews' }],
    location: { lat: 38.7139, lng: -9.1334 },
    address: 'R. Example 1, Lisboa',
    distanceMeters: 450,
    walkMinutes: 6,
    rating: 4.6,
    ratingCount: 1832,
    priceLevel: 2,
    hours: makeHours(),
    googleMapsUrl: 'https://maps.google.com/?cid=1',
    websiteUrl: null,
    ...overrides,
  }
}

export function makeResponse(venues: Venue[] = [makeVenue(), makeVenue({ id: 'v2', name: 'Museum of Design', hours: makeHours({ today: [{ open: '11:00', close: '20:00' }] }) })]): VenueSearchResponse {
  return {
    intent: { key: 'museums', label: 'Museums · today' },
    summary: 'Two museums within a short walk.',
    venues,
    meta: { radiusMeters: 2000, candidatesChecked: 38, providers: { llm: 'mock', places: 'mock' } },
  }
}

export function makeView(venue: Venue = makeVenue(), nowMinutes = 14 * 60 + 20, extra: Partial<VenueView> = {}): VenueView {
  return {
    venue,
    index: 0,
    n2: padIndex(1),
    status: deriveStatus(venue.hours, nowMinutes),
    hoursText: hoursText(venue.hours),
    dist: formatDistance(venue.distanceMeters, 'km'),
    travel: formatTravel(venue.walkMinutes, true),
    directionsUrl: directionsUrl(LISBON, venue, 'walk'),
    segments: barSegments(venue.hours),
    selected: false,
    picked: false,
    pickDisabled: false,
    planOrder: null,
    dimmed: false,
    ...extra,
  }
}

export function makePlan(overrides: Partial<PlanResponse> = {}): PlanResponse {
  return {
    headline: 'Museums first while they are quiet, the design museum to finish.',
    mode: 'walk', date: '2026-09-20', startTime: '14:20', endTime: '18:05', endsNextDay: false,
    totalMinutes: 225, travelMinutes: 45, visitMinutes: 180, waitMinutes: 0, distanceMeters: 3400,
    stops: [
      { id: 'v2', order: 1, name: 'Museum of Design', kind: 'Design & architecture', location: { lat: 38.7139, lng: -9.1334 }, travelMinutes: 12, distanceMeters: 950,
        arrive: '14:32', depart: '16:02', waitMinutes: 0, dwellMinutes: 90, note: 'Start here while it is quiet.', warning: null,
        address: 'R. Example 1, Lisboa', knownFor: 'Portuguese pavement show', tryThis: [{ name: 'Tile gallery', source: 'reviews' }] },
      { id: 'v1', order: 2, name: 'City Museum of Art', kind: 'Art museum', location: { lat: 38.716, lng: -9.129 }, travelMinutes: 19, distanceMeters: 1350,
        arrive: '16:21', depart: '17:51', waitMinutes: 0, dwellMinutes: 90, note: 'Free entry after 16:00.', warning: 'Likely closed when you get there.' },
    ],
    returnLeg: { travelMinutes: 14, distanceMeters: 1100, arrive: '18:05' },
    encodedPolyline: null,
    meta: { providers: { llm: 'heuristic', routing: 'google', orderedBy: 'optimizer' } },
    ...overrides,
  }
}
