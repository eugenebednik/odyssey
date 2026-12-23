import { describe, expect, it } from 'vitest'
import {
  TRAVEL_LABEL, defaultTemperatureUnit, formatDuration, formatPlanDate, radiusHint, clampRadius, directionsUrl, formatDaylightLeft, formatDistance, formatPriceLevel, formatRadius, formatRating, formatTemperature,
  formatTravel, formatWalk, padIndex, radiusToMeters, walkMinutesFor,
} from '~/utils/format'

describe('distance', () => {
  it('metric', () => {
    expect(formatDistance(450, 'km')).toBe('450 m')
    expect(formatDistance(454, 'km')).toBe('450 m')
    expect(formatDistance(3, 'km')).toBe('10 m')
    expect(formatDistance(1000, 'km')).toBe('1 km')
    expect(formatDistance(1240, 'km')).toBe('1.2 km')
  })

  it('imperial', () => {
    expect(formatDistance(1609.344, 'mi')).toBe('1 mi')
    expect(formatDistance(800, 'mi')).toBe('0.5 mi')
    expect(formatDistance(161, 'mi')).toBe('0.1 mi')
    expect(formatDistance(100, 'mi')).toBe('330 ft') // under 0.1 mi → feet, to the nearest 10
    expect(formatDistance(1, 'mi')).toBe('10 ft')
  })
})

describe('radius', () => {
  it('converts to metres', () => {
    expect(radiusToMeters({ value: 2, unit: 'km' })).toBe(2000)
    expect(radiusToMeters({ value: 1, unit: 'mi' })).toBe(1609)
  })

  it('formats without trailing zeros', () => {
    expect(formatRadius({ value: 2, unit: 'km' })).toBe('2 km')
    expect(formatRadius({ value: 0.5, unit: 'km' })).toBe('0.5 km')
    expect(formatRadius({ value: 1.2, unit: 'mi' })).toBe('1.2 mi')
  })

  it('clamps to the contract limits per unit', () => {
    expect(clampRadius(0.1, 'km')).toBe(0.5)
    expect(clampRadius(80, 'km')).toBe(80)
    expect(clampRadius(999, 'km')).toBe(160)
    expect(clampRadius(0.1, 'mi')).toBe(0.3)
    expect(clampRadius(999, 'mi')).toBe(100)
  })

})

describe('travel', () => {
  it('formats routed, estimated and pending times', () => {
    expect(formatTravel(7, false)).toBe('7 min')
    expect(formatTravel(7, true)).toBe('≈ 7 min')
    expect(formatTravel(75, false)).toBe('1 h 15 min')
    expect(formatTravel(null, true)).toBe('…')
    expect(TRAVEL_LABEL).toEqual({ walk: 'On foot', drive: 'By car' })
  })

  it('builds directions from the user, in the chosen mode, pinned to the place id', () => {
    const venue = { id: 'ChIJabc', location: { lat: 38.7139, lng: -9.1334 }, googleMapsUrl: 'https://maps.google.com/?cid=1' }
    const url = new URL(directionsUrl({ lat: 38.7118, lng: -9.13 }, venue, 'drive'))
    expect(url.origin + url.pathname).toBe('https://www.google.com/maps/dir/')
    expect(Object.fromEntries(url.searchParams)).toEqual({
      api: '1', origin: '38.7118,-9.13', destination: '38.7139,-9.1334', destination_place_id: 'ChIJabc', travelmode: 'driving',
    })
    expect(directionsUrl({ lat: 1, lng: 2 }, venue, 'walk')).toContain('travelmode=walking')
  })

  it('leaves out mock place ids, and falls back to the venue link without a user position', () => {
    const venue = { id: 'mock-museum-1', location: { lat: 1, lng: 2 }, googleMapsUrl: 'https://maps.google.com/?cid=9' }
    expect(directionsUrl({ lat: 0, lng: 0 }, venue, 'walk')).not.toContain('destination_place_id')
    expect(directionsUrl(null, venue, 'walk')).toBe('https://maps.google.com/?cid=9')
  })
})

describe('radius hint', () => {
  it('a walking estimate only for a walkable radius (≤ 5 km / 3 mi)', () => {
    expect(radiusHint({ value: 2, unit: 'km' }, 'walk')).toBe('≈ 25 min on foot')
    expect(radiusHint({ value: 5, unit: 'km' }, 'walk')).toBe('≈ 1 h 3 min on foot')
    expect(radiusHint({ value: 3, unit: 'mi' }, 'walk')).toContain('on foot')
    expect(radiusHint({ value: 5.5, unit: 'km' }, 'walk')).toBeNull()
    expect(radiusHint({ value: 3.1, unit: 'mi' }, 'walk')).toBeNull()
  })

  it('driving: by car at 50 km/h, at any radius', () => {
    expect(radiusHint({ value: 2, unit: 'km' }, 'drive')).toBe('≈ 3 min by car')
    expect(radiusHint({ value: 100, unit: 'km' }, 'drive')).toBe('≈ 2 h by car')
    expect(radiusHint({ value: 100, unit: 'mi' }, 'drive')).toBe('≈ 3 h 14 min by car')
  })
})

describe('plan formatting', () => {
  it('durations', () => {
    expect(formatDuration(45)).toBe('45m')
    expect(formatDuration(60)).toBe('1h')
    expect(formatDuration(335)).toBe('5h 35m')
    expect(formatDuration(0)).toBe('0m')
  })

  it('dates, without a timezone detour', () => {
    expect(formatPlanDate('2026-09-20')).toBe('Sun 20 Sep')
    expect(formatPlanDate('2026-01-01')).toBe('Thu 1 Jan')
    expect(formatPlanDate('garbage')).toBe('garbage')
  })
})

describe('walking', () => {
  it('estimates at 80 m/min, never below a minute', () => {
    expect(walkMinutesFor(2000)).toBe(25)
    expect(walkMinutesFor(450)).toBe(6)
    expect(walkMinutesFor(10)).toBe(1)
  })

  it('formats minutes and hours', () => {
    expect(formatWalk(6)).toBe('6 min')
    expect(formatWalk(60)).toBe('1 h')
    expect(formatWalk(65)).toBe('1 h 5 min')
  })
})

describe('tiles and detail lines', () => {
  it('rating', () => {
    expect(formatRating(4.6, 1832)).toBe('★ 4.6 · 1,832 reviews')
    expect(formatRating(4.6, 1)).toBe('★ 4.6 · 1 review')
    expect(formatRating(5, null)).toBe('★ 5.0')
    expect(formatRating(null, 10)).toBeNull()
  })

  // The API gives a level and no currency, so no currency sign can be right everywhere.
  it('price level, in words that hold in Lisbon and in New York', () => {
    expect(formatPriceLevel(null)).toBeNull()
    expect([0, 1, 2, 3, 4].map(formatPriceLevel)).toEqual(['Free', 'Inexpensive', 'Moderate prices', 'Expensive', 'Very expensive'])
    expect(formatPriceLevel(9)).toBeNull()
  })

  it('temperature has its own unit', () => {
    const weather = { temperatureC: 22.4, temperatureF: 72.3, condition: 'Clear' }
    expect(formatTemperature(weather, 'c')).toBe('22°')
    expect(formatTemperature(weather, 'f')).toBe('72°')
    expect(formatTemperature(null, 'c')).toBe('—')
  })

  it('Fahrenheit by default only where people use it', () => {
    for (const locale of ['en-US', 'en-BS', 'es-BZ', 'en-KY', 'en-PW', 'en-LR', 'en-FM', 'en-MH']) expect(defaultTemperatureUnit(locale)).toBe('f')
    for (const locale of ['en-GB', 'de-DE', 'ja-JP', 'my-MM', 'en', '', undefined]) expect(defaultTemperatureUnit(locale)).toBe('c')
  })

  it('daylight left follows the planned time', () => {
    expect(formatDaylightLeft('19:48', 14 * 60 + 20)).toBe('5h 28m')
    expect(formatDaylightLeft('19:48', 19 * 60 + 40)).toBe('0h 08m')
    expect(formatDaylightLeft('19:48', 21 * 60)).toBe('Dark')
    expect(formatDaylightLeft('19:48', 5 * 60, '07:21')).toBe('Dark')
    expect(formatDaylightLeft(null, 600)).toBe('—')
  })

  it('pads indexes', () => {
    expect(padIndex(1)).toBe('01')
    expect(padIndex(12)).toBe('12')
  })
})
