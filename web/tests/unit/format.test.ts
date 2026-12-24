import { describe, expect, it } from 'vitest'
import {
  defaultTemperatureUnit, defaultUnits, directionsUrl, formatDistance, formatMinutes, plural, priceText, ratingText, roughDistance, travelText, tryText, unitFor,
  weatherText, whenInSentence, whenText,
} from '~/utils/format'
import { ART, makeContext, PARK } from '../fixtures'

const plain = (text: string | null) => text?.replaceAll('\u00a0', ' ')

describe('distance', () => {
  it('of somebody far away', () => {
    expect([1240, 9_900, 17_400, 99_800, 5_570_400].map((m) => roughDistance(m, 'km'))).toEqual(['1.2 km', '9.9 km', '17 km', '100 km', '5,570 km'])
    expect(roughDistance(5_570_400, 'mi')).toBe('3,460 mi')
  })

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

  it('US, GB, LR, MM default to miles', () => {
    expect([unitFor('metric'), unitFor('imperial')]).toEqual(['km', 'mi'])
    for (const locale of ['en-US', 'en-GB', 'en_LR', 'my-MM', 'es-us']) expect(defaultUnits(locale)).toBe('imperial')
    for (const locale of ['pt-PT', 'en-CA', 'fr', '', undefined, null, 'en-AU']) expect(defaultUnits(locale)).toBe('metric')
  })
})

describe('minutes', () => {
  it('and hours', () => {
    expect([0, 45, 60, 75, 335].map(formatMinutes)).toEqual(['0 min', '45 min', '1 h', '1 h 15 min', '5 h 35 min'])
    expect(travelText(30, 'walk')).toBe('30 min walk')
    expect(travelText(75, 'drive')).toBe('1 h 15 min drive')
  })

  it('one place, two places', () => {
    expect([plural(1, 'place'), plural(2, 'place'), plural(0, 'stop')]).toEqual(['1 place', '2 places', '0 stops'])
  })
})

describe('when', () => {
  // A Wednesday.
  const now = '2026-12-23T12:40'

  it.each([
    [null, 'Now, 12:40 PM'],
    ['2026-12-23T18:00', 'Today, 6 PM'],
    ['2026-12-24T10:00', 'Tomorrow, 10 AM'],
    ['2026-12-25T11:00', 'Fri, 11 AM'],
    ['2026-12-29T11:00', 'Tue, 11 AM'],
    // The next Wednesday is not "Wed", which could be today.
    ['2026-12-30T11:00', 'Dec 30, 11 AM'],
    ['2027-01-04T11:00', 'Jan 4, 11 AM'],
  ])('%s → %s', (chosen, text) => {
    expect(plain(whenText(chosen, now, '12h'))).toBe(text)
  })

  it('inside a sentence', () => {
    expect(plain(whenInSentence('2026-12-23T18:00', now, '12h'))).toBe('today, 6 PM')
    expect(plain(whenInSentence('2026-12-24T10:00', now, '12h'))).toBe('tomorrow, 10 AM')
    expect(plain(whenInSentence('2026-12-25T11:00', now, '24h'))).toBe('Fri, Dec 25, 11:00')
  })
})

describe('what is known about a place', () => {
  it('rating and price in one line, as much of it as there is', () => {
    expect(ratingText(ART)).toBe('★ 4.8 from 5,210 reviews · medium prices')
    expect(ratingText({ rating: 5, ratingCount: 1, priceLevel: null })).toBe('★ 5.0 from 1 review')
    expect(ratingText({ rating: 4.6, ratingCount: null, priceLevel: 1 })).toBe('★ 4.6 · low prices')
    expect(ratingText({ rating: null, ratingCount: null, priceLevel: 4 })).toBe('very high prices')
    expect(ratingText(PARK)).toBeNull()
  })

  // The API gives a level and no currency, so no currency sign can be right everywhere.
  it('a price level is words', () => {
    expect([null, 0, 1, 2, 3, 4, 9].map(priceText)).toEqual([null, null, 'low prices', 'medium prices', 'high prices', 'very high prices', null])
  })

  it('says where a tip comes from', () => {
    expect(tryText({ name: 'Water Lilies room', source: 'reviews' })).toBe('Try: Water Lilies room (praised in reviews)')
    expect(tryText({ name: 'Pastel de nata', source: 'well_known' })).toBe('Try: Pastel de nata (widely known)')
  })
})

describe('the weather', () => {
  it('in a sentence, and short at the end of the day\'s own line', () => {
    expect(plain(weatherText(makeContext(), 'f', '12h'))).toBe('46°F and clear. Dark from 4:32 PM.')
    expect(weatherText(makeContext(), 'c', '24h', true)).toBe('8°C, dark from 16:32.')
  })

  it('without the parts nobody knows', () => {
    expect(weatherText(makeContext({ weather: null }), 'c', '24h')).toBe('Dark from 16:32.')
    expect(weatherText(makeContext({ weather: null }), 'c', '24h', true)).toBe('Dark from 16:32.')
    expect(weatherText(makeContext({ daylight: null }), 'c', '24h')).toBe('8°C and clear.')
    expect(weatherText(makeContext({ daylight: null }), 'c', '24h', true)).toBe('8°C.')
    for (const short of [true, false]) {
      expect(weatherText(makeContext({ weather: null, daylight: null }), 'c', '24h', short)).toBeNull()
      expect(weatherText(null, 'c', '24h', short)).toBeNull()
    }
  })

  it('Fahrenheit by default only where people use it', () => {
    for (const locale of ['en-US', 'en-BS', 'es-BZ', 'en-KY', 'en-PW', 'en-LR', 'en-FM', 'en-MH']) expect(defaultTemperatureUnit(locale)).toBe('f')
    for (const locale of ['en-GB', 'de-DE', 'ja-JP', 'my-MM', 'en', '', undefined]) expect(defaultTemperatureUnit(locale)).toBe('c')
  })
})

describe('directions', () => {
  const to = { id: 'ChIJabc', lat: 38.7139, lng: -9.1334 }

  it('start where the phone is unless told otherwise, so that no position is in the link', () => {
    const url = new URL(directionsUrl(to, 'walk'))
    expect(url.origin + url.pathname).toBe('https://www.google.com/maps/dir/')
    expect(Object.fromEntries(url.searchParams)).toEqual({
      api: '1', destination: '38.7139,-9.1334', destination_place_id: 'ChIJabc', travelmode: 'walking',
    })
  })

  it('from one stop to the next, by car', () => {
    const url = new URL(directionsUrl(to, 'drive', { id: 'ChIJdef', lat: 38.7118, lng: -9.13 }))
    expect(Object.fromEntries(url.searchParams)).toMatchObject({ origin: '38.7118,-9.13', origin_place_id: 'ChIJdef', travelmode: 'driving' })
  })

  it('from another country Google chooses how to travel', () => {
    expect(Object.fromEntries(new URL(directionsUrl({ lat: 38.7139, lng: -9.1334 }, null)).searchParams)).toEqual({ api: '1', destination: '38.7139,-9.1334' })
  })

  it('leaves out made-up place ids', () => {
    expect(directionsUrl({ ...to, id: 'mock-museum-1' }, 'walk', { id: 'mock-2', lat: 1, lng: 2 })).not.toContain('place_id')
  })
})
