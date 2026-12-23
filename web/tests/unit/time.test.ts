import { describe, expect, it } from 'vitest'
import {
  addDays, anotherTime, datePart, defaultTimeFormat, formatClock, formatClockRange, formatDate, hasPassed, hhmmToMinutes, isLocalTime, isTimeZone,
  joinLocalTime, minutesOfDay, minutesToHhmm, monthDay, thisEvening, timePart, toLocalTime, tomorrowMorning, weekdayName, weekdayOf,
} from '~/utils/time'

const NBSP = '\u00a0'

describe('local time', () => {
  it('formats a Date as wall-clock YYYY-MM-DDTHH:mm with no offset', () => {
    expect(toLocalTime(new Date(2026, 8, 20, 14, 5))).toBe('2026-09-20T14:05')
    expect(toLocalTime(new Date(2026, 0, 3, 0, 0))).toBe('2026-01-03T00:00')
  })

  it('validates shape and calendar', () => {
    expect(isLocalTime('2026-09-20T14:20')).toBe(true)
    expect(isLocalTime('2026-02-30T10:00')).toBe(false)
    expect(isLocalTime('2026-09-20T24:00')).toBe(false)
    expect(isLocalTime('2026-09-20T14:60')).toBe(false)
    expect(isLocalTime('2026-13-01T10:00')).toBe(false)
    expect(isLocalTime('2026-09-20 14:20')).toBe(false)
    expect(isLocalTime('2026-09-20T14:20:00Z')).toBe(false)
    expect(isLocalTime('')).toBe(false)
  })

  it('splits and joins', () => {
    expect(datePart('2026-09-20T14:20')).toBe('2026-09-20')
    expect(timePart('2026-09-20T14:20')).toBe('14:20')
    expect(joinLocalTime('2026-09-21', '09:00')).toBe('2026-09-21T09:00')
    expect(minutesOfDay('2026-09-20T14:20')).toBe(860)
  })

  it('converts HH:mm to minutes and back, wrapping past midnight', () => {
    expect(hhmmToMinutes('00:00')).toBe(0)
    expect(hhmmToMinutes('24:00')).toBe(1440)
    expect(minutesToHhmm(1080)).toBe('18:00')
    expect(minutesToHhmm(1440 + 120)).toBe('02:00')
    expect(minutesToHhmm(1440)).toBe('00:00')
  })
})

describe('the wall clock somewhere else', () => {
  const instant = new Date(Date.UTC(2026, 11, 23, 15, 6))

  it('reads the same instant on the clock of a zone', () => {
    expect(toLocalTime(instant, 'Europe/Lisbon')).toBe('2026-12-23T15:06')
    expect(toLocalTime(instant, 'America/Los_Angeles')).toBe('2026-12-23T07:06')
    expect(toLocalTime(instant, 'Asia/Tokyo')).toBe('2026-12-24T00:06') // tomorrow, and midnight is 00
    expect(toLocalTime(new Date(Date.UTC(2026, 6, 1, 15, 6)), 'Europe/Lisbon')).toBe('2026-07-01T16:06') // summer time
    expect(toLocalTime(instant, 'Asia/Kathmandu')).toBe('2026-12-23T20:51')
    expect(toLocalTime(instant, null)).toBe(toLocalTime(instant))
  })

  it('knows a zone from a word that is not one', () => {
    expect(isTimeZone('Europe/Lisbon')).toBe(true)
    for (const other of ['Mars/Olympus_Mons', '', null, undefined]) expect(isTimeZone(other)).toBe(false)
  })
})

describe('counting days', () => {
  it('goes over the end of a month, a year and a February', () => {
    expect(addDays('2026-12-31', 1)).toBe('2027-01-01')
    expect(addDays('2027-03-01', -1)).toBe('2027-02-28')
    expect(addDays('2028-02-28', 1)).toBe('2028-02-29')
    // Two nights the clocks change in New York: still one day each.
    expect(addDays('2026-03-07', 2)).toBe('2026-03-09')
    expect(addDays('2026-10-31', 2)).toBe('2026-11-02')
  })

  it('names them', () => {
    expect([weekdayOf('2026-12-21'), weekdayOf('2026-12-23'), weekdayOf('2026-12-27')]).toEqual([1, 3, 7])
    expect(weekdayOf('1969-12-31')).toBe(3)
    expect(weekdayName('2026-12-24')).toBe('Thursday')
    expect(monthDay('2027-01-04')).toBe('Jan 4')
    expect(formatDate('2026-12-23')).toBe('Wed, Dec 23')
  })
})

describe('the choices behind "When"', () => {
  it('this evening is 6 PM, from 5 PM on 8:30 PM, and from 8 PM on there is none', () => {
    expect(thisEvening('2026-12-23T12:40')).toBe('2026-12-23T18:00')
    expect(thisEvening('2026-12-23T16:59')).toBe('2026-12-23T18:00')
    expect(thisEvening('2026-12-23T17:00')).toBe('2026-12-23T20:30')
    expect(thisEvening('2026-12-23T20:00')).toBeNull()
  })

  it('tomorrow, over the end of a year too', () => {
    expect(tomorrowMorning('2026-12-31T23:59')).toBe('2027-01-01T10:00')
    expect(anotherTime('2026-12-23T12:40')).toBe('2026-12-24T11:00')
  })

  it('this very minute has not passed', () => {
    expect(hasPassed('2026-12-23T12:39', '2026-12-23T12:40')).toBe(true)
    expect(hasPassed('2026-12-23T12:40', '2026-12-23T12:40')).toBe(false)
    expect(hasPassed('2026-12-22T23:00', '2026-12-23T00:10')).toBe(true)
  })
})

describe('formatClock', () => {
  it.each([
    ['00:05', '00:05', '12:05 AM'],
    ['09:30', '09:30', '9:30 AM'],
    ['12:00', '12:00', '12 PM'],
    ['12:30', '12:30', '12:30 PM'],
    ['18:00', '18:00', '6 PM'],
    ['23:59', '23:59', '11:59 PM'],
    ['24:00', '24:00', '12 AM'],
  ])('%s → %s | %s', (input, h24, h12) => {
    expect(formatClock(input, '24h')).toBe(h24)
    // The number and AM / PM never end up on different lines.
    expect(formatClock(input, '12h')).toBe(h12.replace(' ', NBSP))
  })

  it('ranges say AM or PM once when it is the same', () => {
    expect(formatClockRange('12:51', '13:36', '12h')).toBe(`12:51 – 1:36${NBSP}PM`)
    expect(formatClockRange('11:00', '13:00', '12h')).toBe(`11${NBSP}AM – 1${NBSP}PM`)
    expect(formatClockRange('12:51', '13:36', '24h')).toBe('12:51 – 13:36')
  })

  it('leaves alone what is no time', () => {
    expect(formatClock(null, '12h')).toBe('')
    expect(formatClock('soon', '12h')).toBe('soon')
  })

  it('default from the locale hour cycle', () => {
    expect(defaultTimeFormat('en-US')).toBe('12h')
    expect(defaultTimeFormat('en-GB')).toBe('24h')
    expect(defaultTimeFormat('de-DE')).toBe('24h')
    expect(defaultTimeFormat('ja-JP')).toBe('24h')
    expect(defaultTimeFormat(undefined)).toBe('24h')
    expect(defaultTimeFormat('not a locale!!')).toBe('24h')
  })
})
