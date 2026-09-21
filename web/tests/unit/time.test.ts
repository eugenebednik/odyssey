import { describe, expect, it } from 'vitest'
import { datePart, hhmmToMinutes, isLocalTime, joinLocalTime, minutesOfDay, minutesToHhmm, timePart, toLocalTime } from '~/utils/time'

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
