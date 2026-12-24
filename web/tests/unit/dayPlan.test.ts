import { describe, expect, it } from 'vitest'
import { dayHasPassed, isFarFrom, isSameDay, lastDays, legBetween, minutesInto, nextStopIndex, sharedDayFrom, stopRequest, timeline, withNotes } from '~/lib/dayPlan'
import type { PlanRequest } from '~/types/api'
import { answerPlan, ART, DATE, DESIGN, KITCHEN, MARKET, NEW_YORK_ZONE, PARK, SOHO } from '../fixtures'

const request = (overrides: Partial<PlanRequest> = {}): PlanRequest => ({
  origin: { lat: SOHO.lat, lng: SOHO.lng, label: SOHO.label }, localTime: `${DATE}T12:40`, mode: 'walk', timeFormat: '12h',
  stops: [ART, DESIGN, MARKET].map((v) => stopRequest(v, `${DATE}T12:40`)), ...overrides,
})
const plan = answerPlan(request())
const late = [{ arrive: '22:30', depart: '23:40' }, { arrive: '23:55', depart: '00:50' }, { arrive: '01:10', depart: '02:00' }]

describe('the times of a day', () => {
  it('only go forward', () => {
    expect(timeline({ stops: late })).toEqual([{ arrive: 1350, depart: 1420 }, { arrive: 1435, depart: 1490 }, { arrive: 1510, depart: 1560 }])
    expect(minutesInto(DATE, '2026-12-24T00:30')).toBe(1470)
    expect(minutesInto(DATE, '2026-12-22T23:00')).toBe(-60)
  })

  it('the next stop: before, during, between, after, past midnight', () => {
    const day = { date: DATE, stops: late }
    const next = (now: string) => nextStopIndex(day, now)
    expect(next('2026-12-20T09:00')).toBe(0)
    expect(next(`${DATE}T23:39`)).toBe(0)
    expect(next(`${DATE}T23:40`)).toBe(1)
    expect(next('2026-12-24T00:49')).toBe(1)
    expect(next('2026-12-24T01:59')).toBe(2)
    expect(next('2026-12-24T02:00')).toBeNull()
    expect(next('2026-12-24T22:30')).toBeNull()
  })

  // Set off at 23:55: the first stop is on the next morning already.
  it('aDayThatSetsOffBeforeMidnightIsReadRight', () => {
    const day = { date: DATE, startTime: '23:55', stops: [{ arrive: '00:05', depart: '01:05' }, { arrive: '01:15', depart: '02:15' }] }
    expect(timeline(day)).toEqual([{ arrive: 1445, depart: 1505 }, { arrive: 1515, depart: 1575 }])
    expect(nextStopIndex(day, `${DATE}T23:55`)).toBe(0)
    expect(nextStopIndex(day, '2026-12-24T00:10')).toBe(0)
    expect(nextStopIndex(day, '2026-12-24T01:05')).toBe(1)
    expect(nextStopIndex(day, '2026-12-24T03:00')).toBeNull()
    // Sent without a date, it is tonight's.
    expect(nextStopIndex({ ...day, date: null }, '2026-12-24T01:10')).toBe(1)
    expect(nextStopIndex({ ...day, date: null }, `${DATE}T23:50`)).toBe(0)
  })

  it('a day without a date is tonight\'s, until the night is nearer than the next evening', () => {
    expect(nextStopIndex({ stops: late }, '2026-12-24T00:30')).toBe(1)
    expect(nextStopIndex({ stops: late }, '2026-12-24T03:00')).toBeNull()
    expect(nextStopIndex({ stops: late }, '2026-12-24T18:00')).toBe(0)
  })

  it('stops without times are never over, and no stops are no next one', () => {
    expect(nextStopIndex({ date: '2026-12-01', stops: [{ arrive: null, depart: null }] }, `${DATE}T12:00`)).toBe(0)
    expect(nextStopIndex({ date: DATE, stops: [] }, `${DATE}T12:00`)).toBeNull()
  })
})

describe('what a trip or a link gets of a day', () => {
  it('stops and times, never where it starts and no route', () => {
    const shared = sharedDayFrom({ ...plan, encodedPolyline: 'abc' }, NEW_YORK_ZONE)
    expect(shared).toEqual({
      date: DATE, mode: 'walk', timeZone: NEW_YORK_ZONE, startTime: plan.startTime,
      stops: plan.stops.map((s) => ({ name: s.name, kind: s.kind, lat: s.location.lat, lng: s.location.lng, arrive: s.arrive, depart: s.depart })),
    })
  })

  it('is the same day or another', () => {
    const shared = sharedDayFrom(plan, NEW_YORK_ZONE)
    expect(isSameDay(plan, shared)).toBe(true)
    expect(isSameDay(plan, null)).toBe(false)
    expect(isSameDay({ ...plan, date: '2026-12-24' }, shared)).toBe(false)
    expect(isSameDay({ ...plan, mode: 'drive' }, shared)).toBe(false)
    expect(isSameDay({ ...plan, stops: plan.stops.slice(1) }, shared)).toBe(false)
    expect(isSameDay({ ...plan, stops: plan.stops.map((s, i) => (i ? s : { ...s, depart: '14:05' })) }, shared)).toBe(false)
    // An app from before there was a date.
    expect(isSameDay(plan, { stops: shared.stops })).toBe(true)
  })
})

describe('the last day of a trip', () => {
  const day = { date: '2026-12-26', stops: [{ arrive: '10:00', depart: '11:00' }] }

  it('is that of the day at the earliest, or today when that is over, and a year from now at the latest', () => {
    expect(lastDays(day, '2026-12-23T12:40')).toEqual({ first: '2026-12-26', until: '2027-12-23' })
    expect(lastDays(day, '2026-12-26T23:59')).toEqual({ first: '2026-12-26', until: '2027-12-26' })
    expect(lastDays(day, '2026-12-27T00:00')).toEqual({ first: '2026-12-27', until: '2027-12-27' })
    expect(lastDays(null, '2026-12-23T12:40')).toEqual({ first: '2026-12-23', until: '2027-12-23' })
    // A day somebody planned further ahead than that.
    expect(lastDays({ ...day, date: '2028-01-01' }, '2026-12-23T12:40')).toEqual({ first: '2028-01-01', until: '2028-01-01' })
  })

  it('an evening past midnight is that day until its last stop is over', () => {
    const evening = { date: '2026-12-26', startTime: '22:00', stops: late }
    expect(dayHasPassed(evening, '2026-12-27T01:59')).toBe(false)
    expect(lastDays(evening, '2026-12-27T01:59').first).toBe('2026-12-26')
    expect(dayHasPassed(evening, '2026-12-27T02:00')).toBe(true)
    // An older app's day without a date is never over.
    expect(dayHasPassed({ stops: late }, '2026-12-27T02:00')).toBe(false)
  })

  it('a day more than a week before or after it is no day of the trip', () => {
    const plan = { date: '2026-12-31', mode: 'walk' as const, stops: [] }
    const far = (date: string, trip: Partial<Parameters<typeof isFarFrom>[1]>) => isFarFrom(date, { plan, lastDay: null, ...trip })
    expect([far('2026-12-23', {}), far('2026-12-24', {}), far('2027-02-01', {})]).toEqual([true, false, false])
    expect([far('2026-12-23', { plan: null }), far('2026-12-23', { plan: { ...plan, date: undefined } })]).toEqual([false, false])
    // The last day counts for the other side, and not the day on the trip.
    const until = { lastDay: '2027-01-02' }
    expect([far('2027-01-09', until), far('2027-01-10', until), far('2027-01-10', { ...until, plan: null })]).toEqual([false, true, true])
  })
})

describe('a stop as a plan is asked for with it', () => {
  it('has the hours of the day it is for, and how it is then', () => {
    expect(stopRequest(KITCHEN, `${DATE}T12:40`).hours).toEqual({ status: 'closed', alwaysOpen: false, today: [{ open: '17:00', close: '24:00' }] })
    expect(stopRequest(KITCHEN, `${DATE}T23:00`).hours.status).toBe('closing_soon')
    expect(stopRequest(PARK, `${DATE}T12:40`).hours).toEqual({ status: 'unknown', alwaysOpen: false, today: [] })
    expect(stopRequest(PARK, `${DATE}T12:40`)).toMatchObject({ address: null })
  })

  it('has a stay only when somebody chose one, and fits what the server takes', () => {
    expect(stopRequest(ART, `${DATE}T12:40`)).not.toHaveProperty('dwellMinutes')
    expect(stopRequest(ART, `${DATE}T12:40`, 45).dwellMinutes).toBe(45)
    const long = stopRequest({ ...ART, name: 'n'.repeat(300), kind: 'k'.repeat(300), address: 'a'.repeat(300) }, `${DATE}T12:40`)
    expect([long.name.length, long.kind.length, long.address!.length]).toEqual([160, 80, 240])
  })
})

describe('a day changed by hand', () => {
  it('keeps the notes it had', () => {
    const changed = answerPlan(request({ keepOrder: true, stops: [...request().stops].reverse() }))
    expect(changed.stops.map((s) => s.note)).toEqual(['', '', ''])
    expect(withNotes(changed, plan).stops.map((s) => s.note)).toEqual(['About Market Hall.', 'About Museum of Design.', 'About City Museum of Art.'])
    expect(withNotes(changed).stops[0]!.note).toBe('')
  })

  it('knows the ways that were measured, in both directions, and no others', () => {
    expect(legBetween(plan, null, ART.id)).toEqual({ minutes: 10, meters: 800 })
    expect(legBetween(plan, DESIGN.id, ART.id)).toEqual({ minutes: 10, meters: 800 })
    expect(legBetween(plan, null, MARKET.id)).toEqual({ minutes: 10, meters: 800 })
    expect(legBetween(plan, ART.id, MARKET.id)).toBeNull()
    expect(legBetween(plan, null, DESIGN.id)).toBeNull()
  })
})
