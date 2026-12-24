import { describe, expect, it } from 'vitest'
import { stopRequest } from '~/lib/dayPlan'
import { isOver, keptUntil, parseStoredDay, STORED_DAY_VERSION, type StoredDay } from '~/lib/dayStore'
import { answerPlan, ART, DATE, KITCHEN, NEW_YORK_ZONE, PARK, SOHO } from '../fixtures'

const place = { lat: SOHO.lat, lng: SOHO.lng }

function makeStored(overrides: Partial<StoredDay> = {}, date = DATE): StoredDay {
  const at = `${date}T12:40`
  return {
    version: STORED_DAY_VERSION, changedAt: '2026-12-23T17:40:00.000Z', picks: [ART, KITCHEN, PARK],
    day: {
      response: answerPlan({ origin: { ...place, label: SOHO.label }, localTime: at, mode: 'walk', timeFormat: '12h', stops: [ART, KITCHEN, PARK].map((v) => stopRequest(v, at)) }),
      basis: { place, when: { kind: 'now' }, mode: 'walk', ids: [ART.id, KITCHEN.id, PARK.id], zone: NEW_YORK_ZONE },
      place: SOHO, dwell: { [ART.id]: 90 }, own: true, asked: at, started: false,
    },
    place: SOHO, placeSource: 'typed', zone: NEW_YORK_ZONE, when: { kind: 'now' }, reach: { mode: 'walk', minutes: 30 }, dayMode: 'drive', ...overrides,
  }
}

const read = (value: unknown) => parseStoredDay(JSON.stringify(value))

describe('how long a day is kept', () => {
  it('until the end of the day after the one it is for', () => {
    expect(keptUntil(makeStored())).toBe('2026-12-24')
    expect(keptUntil(makeStored({ when: { kind: 'at', local: '2026-12-31T10:00' }, day: null }))).toBe('2027-01-01')
    // Planned for Saturday, and "Now" chosen again since: the day itself is still for Saturday.
    expect(keptUntil(makeStored({}, '2026-12-26'))).toBe('2026-12-27')
  })

  it('a change on a later date does not make it a day for that date', () => {
    const next = '2026-12-24T15:00:00.000Z'
    expect(keptUntil(makeStored({ changedAt: next }))).toBe('2026-12-24')
    // Places that no day was made of yet are for the day they were picked on, and so is a day with one more.
    expect(keptUntil(makeStored({ changedAt: next, day: null }))).toBe('2026-12-25')
    expect(keptUntil(makeStored({ changedAt: next, picks: [ART, KITCHEN] }))).toBe('2026-12-25')
    expect(keptUntil(makeStored({ changedAt: next, when: { kind: 'at', local: '2026-12-26T10:00' } }))).toBe('2026-12-27')
  })

  it('never longer than 30 days after the last change', () => {
    expect(keptUntil(makeStored({ when: { kind: 'at', local: '2027-06-01T10:00' } }))).toBe('2027-01-22')
  })

  it('by the clock at the place', () => {
    const stored = makeStored()
    expect(isOver(stored, new Date('2026-12-25T04:59:59Z'))).toBe(false)
    expect(isOver(stored, new Date('2026-12-25T05:00:00Z'))).toBe(true)
    // Changed when it was the 24th already in Tokyo.
    expect(keptUntil(makeStored({ zone: 'Asia/Tokyo', day: null }))).toBe('2026-12-25')
  })
})

describe('what comes out of storage', () => {
  it('is what went in', () => {
    expect(read(makeStored())).toEqual(makeStored({ draft: null }))
    const draft = { order: [PARK.id, ART.id], dwell: { [ART.id]: 45 } }
    expect(read(makeStored({ draft }))!.draft).toEqual(draft)
    expect(read(makeStored({ day: null, placeSource: 'device', dayMode: null }))).not.toBeNull()
  })

  it('or nothing, when it is anything else', () => {
    const day = makeStored().day!
    const wrong: Record<string, unknown> = {
      'another version': { ...makeStored(), version: 2 },
      'no picks': makeStored({ picks: [] }),
      'too many picks': makeStored({ picks: Array.from({ length: 9 }, () => ART) }),
      'no place': makeStored({ place: null as never }),
      'a place off the globe': makeStored({ place: { ...SOHO, lat: 400 } }),
      'a time that is none': makeStored({ when: { kind: 'at', local: 'tomorrow' } }),
      'no such reach': makeStored({ reach: { mode: 'walk', minutes: 7 } }),
      'a date that is none': makeStored({ changedAt: 'recently' }),
      'a day without stops': makeStored({ day: { ...day, response: { ...day.response, stops: [] } } }),
      'a stay in words': makeStored({ day: { ...day, dwell: { [ART.id]: 'long' as never } } }),
      'a change that is none': makeStored({ draft: { order: 'first' as never, dwell: {} } }),
      'a list': [],
      'null': null,
    }
    for (const [what, value] of Object.entries(wrong)) expect(read(value), what).toBeNull()
    expect(parseStoredDay('{"version":1,')).toBeNull()
    expect(parseStoredDay('')).toBeNull()
  })

  it('a link that is no web address goes, the place stays', () => {
    const { picks } = read(makeStored({ picks: [{ ...ART, googleMapsUrl: 'javascript:alert(1)', websiteUrl: 'https://example.com/"><script>' }, KITCHEN] }))!
    expect(picks[0]).toEqual({ ...ART, googleMapsUrl: null, websiteUrl: null })
    expect(picks[1]).toEqual(KITCHEN)
  })

  it('a change that does not fit the day goes, the day stays', () => {
    for (const order of [[], ['somewhere-else'], [ART.id, ART.id]]) expect(read(makeStored({ draft: { order, dwell: {} } }))).toEqual(makeStored({ draft: null }))
  })
})
