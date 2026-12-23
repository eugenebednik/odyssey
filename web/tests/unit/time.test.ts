import { describe, expect, it } from 'vitest'
import { datePart, hhmmToMinutes, isLocalTime, isTimeZone, joinLocalTime, minutesOfDay, minutesToHhmm, reclock, timePart, toLocalTime } from '~/utils/time'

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

describe('clock times inside a sentence of the API', () => {
  it('follow the chosen clock, and nothing else in the sentence changes', () => {
    const sent = 'Opens at 7:00 PM — you will wait about 53 min. Closes at 8:00 PM, so this visit is cut to 60 min.'
    const in24 = 'Opens at 19:00 — you will wait about 53 min. Closes at 20:00, so this visit is cut to 60 min.'
    expect(reclock(sent, '24h')).toBe(in24)
    expect(reclock(in24, '12h')).toBe(sent)
    expect(reclock(sent, '12h')).toBe(sent)
    expect(reclock('Likely closed when you get there.', '12h')).toBe('Likely closed when you get there.')
  })

  it('a midnight close stays the end of the day, as on the place card', () => {
    expect(reclock('Closes at 12:00 AM, so this visit is cut to 50 min.', '24h')).toBe('Closes at 24:00, so this visit is cut to 50 min.')
    expect(reclock('Closes at 24:00, so this visit is cut to 50 min.', '12h')).toBe('Closes at 12:00 AM, so this visit is cut to 50 min.')
    expect(reclock('Opens at 12:30 AM — you will wait about 20 min.', '24h')).toBe('Opens at 00:30 — you will wait about 20 min.')
  })
})
