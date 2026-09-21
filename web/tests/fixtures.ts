import type { Venue, VenueHours, VenueSearchResponse } from '~/types/api'
import type { VenueView } from '~/lib/planner'
import { barSegments, deriveStatus, hoursText } from '~/utils/hours'
import { directionsUrl, formatDistance, formatTravel, padIndex } from '~/utils/format'

export const LISBON = { lat: 38.7118, lng: -9.13, label: 'Alfama · Lisbon', city: 'Lisbon' }

export function makeHours(overrides: Partial<VenueHours> = {}): VenueHours {
  return { status: 'open', statusText: 'Open until 18:00', alwaysOpen: false, today: [{ open: '10:00', close: '18:00' }], ...overrides }
}

export function makeVenue(overrides: Partial<Venue> = {}): Venue {
  return {
    id: 'v1',
    name: 'City Museum of Art',
    kind: 'Art museum',
    blurb: 'Free entry after 16:00 today.',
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
    ...extra,
  }
}
