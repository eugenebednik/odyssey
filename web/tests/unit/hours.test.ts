import { describe, expect, it } from 'vitest'
import type { Venue, VenueHours } from '~/types/api'
import { sortVenues, statusOf, statusText, windowsOn } from '~/utils/hours'
import { minutesOfDay, datePart, toLocalTime } from '~/utils/time'
import { DATE, KITCHEN, makeHours, makeVenue, NEW_YORK_ZONE, onDates, onWeekdays, UNKNOWN_HOURS } from '../fixtures'

const at = (h: number, m = 0) => h * 60 + m
const NBSP = '\u00a0'
/** What a row says about a place with these hours. 23 December 2026 is a Wednesday, and today. */
const says = (hours: VenueHours, minutes: number, date = DATE) => statusText(statusOf({ hours }, date, minutes), DATE, '12h').replaceAll(NBSP, ' ')

describe('statusOf', () => {
  const museum = makeHours([{ open: '10:00', close: '18:00' }])

  it('open well before closing, and from the opening minute on', () => {
    expect(statusOf({ hours: museum }, DATE, at(12, 40))).toEqual({ kind: 'open', date: DATE, opens: null, closes: '18:00', roundTheClock: false })
    expect(says(museum, at(12, 40))).toBe('Open until 6 PM')
    expect(statusOf({ hours: museum }, DATE, at(10)).kind).toBe('open')
  })

  it('closes soon in the last 90 minutes, both ends included', () => {
    expect(statusOf({ hours: museum }, DATE, at(16, 29)).kind).toBe('open')
    expect(statusOf({ hours: museum }, DATE, at(16, 30)).kind).toBe('soon')
    expect(says(museum, at(17, 59))).toBe('Closes soon, at 6 PM')
  })

  it('opens later: says until when, so that a visit can be thought of', () => {
    expect(says(museum, at(9))).toBe('Opens at 10 AM, closes 6 PM')
    expect(statusOf({ hours: museum }, DATE, at(9))).toMatchObject({ kind: 'later', opens: '10:00', closes: '18:00' })
  })

  it('closed since, closed today, and closed on another day', () => {
    expect(says(museum, at(18))).toBe('Closed since 6 PM')
    expect(says(makeHours([]), at(12))).toBe('Closed today')
    expect(says(makeHours([]), at(12), '2026-12-24')).toBe('Closed on Thursday')
  })

  it('a midnight close is the end of the day', () => {
    expect(says(KITCHEN.hours, at(12, 40))).toBe('Opens at 5 PM, closes 12 AM')
    expect(statusText(statusOf(KITCHEN, DATE, at(20)), DATE, '24h')).toBe('Open until 24:00')
    expect(statusOf(KITCHEN, DATE, at(22, 30)).kind).toBe('soon')
  })

  it('always open, and open around the clock from one day to the next', () => {
    const everyDay = makeHours([{ open: '00:00', close: '24:00' }], { alwaysOpen: true })
    expect(says(everyDay, at(3))).toBe('Open 24 hours')
    expect(says({ ...everyDay, week: null, usual: null }, at(3))).toBe('Open 24 hours')
    // Shut for Christmas all the same, as its own list of dates says.
    expect(says(onDates(everyDay, { [DATE]: [] }), at(3))).toBe('Closed today')
    expect(says(makeHours([{ open: '00:00', close: '24:00' }]), at(23, 30))).toBe('Open 24 hours')
  })

  it('openPastMidnightIsNotOpen24Hours', () => {
    const allDay = makeHours([{ open: '00:00', close: '24:00' }])
    // Shut for Christmas: today it goes on past midnight, and that is all that is true.
    const christmas = onDates(allDay, { '2026-12-25': [] })
    expect(says(christmas, at(12))).toBe('Open past midnight')
    expect(says({ ...christmas, alwaysOpen: true }, at(12))).toBe('Open past midnight')
    expect(says(christmas, at(12), '2026-12-24')).toBe('Open until 12 AM')
    // Shut on Mondays, in an ordinary week.
    expect(says({ ...onWeekdays(allDay, { 1: [] }), week: null }, at(12))).toBe('Open past midnight')
    expect(says(allDay, at(12))).toBe('Open 24 hours')
    expect(says(makeHours([{ open: '10:00', close: '02:00' }]), at(12))).toBe('Open until 2 AM')
  })

  it('a day in two halves', () => {
    const bistro = makeHours([{ open: '19:00', close: '23:00' }, { open: '12:00', close: '15:00' }])
    expect(says(bistro, at(12, 30))).toBe('Open until 3 PM')
    expect(says(bistro, at(16))).toBe('Opens at 7 PM, closes 11 PM')
    expect(says(bistro, at(23, 10))).toBe('Closed since 11 PM')
  })

  it('no hours at all is not closed', () => {
    expect(says(UNKNOWN_HOURS, at(12))).toBe('Hours unknown')
    // Nor is a list without that day.
    expect(says({ ...museum, usual: null }, at(12), '2027-02-01')).toBe('Hours unknown')
  })

  it('goes by the windows, not by what was true when the list was made', () => {
    expect(statusOf({ hours: { ...museum, status: 'closed', statusText: 'Closed for today' } }, DATE, at(12)).kind).toBe('open')
  })

  it('hoursAfterMidnightBelongToYesterday', () => {
    // Shut on Wednesdays; on Tuesday it was open until 2 in the morning.
    const bar = onWeekdays(makeHours([{ open: '18:00', close: '02:00' }]), { 3: [] })
    const weekly: VenueHours = { ...bar, week: null }
    expect(statusOf({ hours: weekly }, DATE, at(0, 15))).toMatchObject({ kind: 'open', closes: '02:00' })
    expect(statusOf({ hours: weekly }, DATE, at(1)).kind).toBe('soon')
    expect(says(weekly, at(1))).toBe('Closes soon, at 2 AM')
    // Not "closed since 2 AM": today it does not open.
    expect(says(weekly, at(2))).toBe('Closed today')
    expect(says(weekly, at(23, 30))).toBe('Closed today')
    // The evening before, the same window is one piece.
    expect(says(weekly, at(23), '2026-12-22')).toBe('Open until 2 AM')
    expect(says(weekly, at(17), '2026-12-22')).toBe('Opens at 6 PM, closes 2 AM')

    // The dated week knows about last night's holiday; the ordinary week must not contradict it.
    const holiday = onDates(makeHours([{ open: '18:00', close: '02:00' }]), { '2026-12-24': [] })
    expect(statusOf({ hours: holiday }, '2026-12-25', at(1)).kind).toBe('later')
    expect(statusOf({ hours: holiday }, '2026-12-24', at(1)).kind).toBe('soon')
  })

  it('takes the hours of the date itself, then of its weekday', () => {
    const hours = onDates(onWeekdays(museum, { 1: [] }), { '2026-12-25': [{ open: '12:00', close: '16:00' }] })
    expect(windowsOn(hours, '2026-12-25')).toEqual([{ open: '12:00', close: '16:00' }])
    expect(windowsOn(hours, '2027-01-04')).toEqual([])
    expect(windowsOn(hours, '2027-01-05')).toEqual([{ open: '10:00', close: '18:00' }])
    expect(windowsOn(UNKNOWN_HOURS, DATE)).toBeNull()
  })

  it('daylightSavingNight', () => {
    // New York, Sunday 8 March 2026: after 1:59 comes 3:00. And 1 November: 1 AM comes twice.
    const bar = makeHours([{ open: '18:00', close: '04:00' }], { week: null })
    const status = (instant: string) => {
      const local = toLocalTime(new Date(instant), NEW_YORK_ZONE)
      return [local, statusOf({ hours: bar }, datePart(local), minutesOfDay(local)).kind]
    }
    expect(status('2026-03-08T06:59:00Z')).toEqual(['2026-03-08T01:59', 'open'])
    expect(status('2026-03-08T07:00:00Z')).toEqual(['2026-03-08T03:00', 'soon'])
    expect(status('2026-03-08T08:00:00Z')).toEqual(['2026-03-08T04:00', 'later'])
    expect(status('2026-11-01T05:30:00Z')).toEqual(['2026-11-01T01:30', 'open'])
    expect(status('2026-11-01T06:30:00Z')).toEqual(['2026-11-01T01:30', 'open'])
    expect(status('2026-11-01T09:00:00Z')).toEqual(['2026-11-01T04:00', 'later'])
  })
})

describe('sortVenues', () => {
  it('open first, then later, then unknown, then closed; the server\'s order within each', () => {
    const venue = (id: string, hours: VenueHours): Venue => makeVenue({ id, hours })
    const venues = [
      venue('closed', makeHours([])), venue('unknown', UNKNOWN_HOURS), venue('later', KITCHEN.hours), venue('soon', makeHours([{ open: '09:00', close: '13:00' }])),
      venue('open', makeHours()), venue('closed too', makeHours([{ open: '08:00', close: '09:00' }])), venue('open too', makeHours()),
    ]
    expect(sortVenues(venues, `${DATE}T12:40`).map((v) => v.id)).toEqual(['soon', 'open', 'open too', 'later', 'unknown', 'closed', 'closed too'])
    // The list it was given stays as it was.
    expect(venues[0]!.id).toBe('closed')
  })
})
