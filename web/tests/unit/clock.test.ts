import { describe, expect, it } from 'vitest'
import { makeHours } from '../fixtures'
import { deriveStatus, hoursText } from '~/utils/hours'
import { addMinutes, defaultTimeFormat, formatClock, formatClockRange, joinClock, splitClock, stepHour, stepMinute } from '~/utils/time'

describe('formatClock', () => {
  it.each([
    ['00:05', '00:05', '12:05 AM'],
    ['09:30', '09:30', '9:30 AM'],
    ['12:00', '12:00', '12:00 PM'],
    ['12:30', '12:30', '12:30 PM'],
    ['23:59', '23:59', '11:59 PM'],
    ['24:00', '24:00', '12:00 AM'],
  ])('%s → %s | %s', (input, h24, h12) => {
    expect(formatClock(input, '24h')).toBe(h24)
    expect(formatClock(input, '12h')).toBe(h12)
  })

  it('ranges, and empties', () => {
    expect(formatClockRange('10:00', '18:00', '12h')).toBe('10:00 AM–6:00 PM')
    expect(formatClockRange('10:00', '18:00', '24h')).toBe('10:00–18:00')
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

describe('status and hours text in 12-hour format', () => {
  const museum = makeHours({ today: [{ open: '10:00', close: '18:00' }] })

  it('re-derives every sentence in the chosen clock', () => {
    expect(deriveStatus(museum, 14 * 60, '12h').statusText).toBe('Open until 6:00 PM')
    expect(deriveStatus(museum, 17 * 60, '12h').statusText).toBe('Closing soon · 6:00 PM')
    expect(deriveStatus(museum, 9 * 60, '12h').statusText).toBe('Opens 10:00 AM')
    expect(deriveStatus(makeHours({ today: [{ open: '17:00', close: '24:00' }] }), 12 * 60, '12h').statusText).toBe('Opens 5:00 PM')
    expect(deriveStatus(makeHours({ today: [{ open: '17:00', close: '24:00' }] }), 20 * 60, '12h').statusText).toBe('Open until 12:00 AM')
    expect(deriveStatus(makeHours({ today: [{ open: '17:00', close: '24:00' }] }), 20 * 60, '24h').statusText).toBe('Open until 24:00')
    expect(deriveStatus(museum, 14 * 60).statusText).toBe('Open until 18:00') // 24h stays the default
  })

  it('hours text', () => {
    expect(hoursText(museum, '12h')).toBe('10:00 AM–6:00 PM')
    expect(hoursText(makeHours({ today: [{ open: '12:00', close: '15:00' }, { open: '19:00', close: '23:30' }] }), '12h')).toBe('12:00 PM–3:00 PM · 7:00 PM–11:30 PM')
    expect(hoursText(makeHours({ alwaysOpen: true, today: [] }), '12h')).toBe('Open 24h')
  })
})

describe('time control maths', () => {
  it('12h ↔ 24h round-trips, including both twelves', () => {
    expect(splitClock('00:00', '12h')).toEqual({ hour: 12, minute: 0, period: 'AM' })
    expect(splitClock('12:00', '12h')).toEqual({ hour: 12, minute: 0, period: 'PM' })
    expect(splitClock('00:30', '24h')).toEqual({ hour: 0, minute: 30, period: 'AM' })
    expect(joinClock({ hour: 12, minute: 0, period: 'AM' }, '12h')).toBe('00:00')
    expect(joinClock({ hour: 12, minute: 0, period: 'PM' }, '12h')).toBe('12:00')
    expect(joinClock({ hour: 12, minute: 45, period: 'AM' }, '12h')).toBe('00:45')
    for (let h = 0; h < 24; h++) {
      for (const m of [0, 5, 59]) {
        const hhmm = `${String(h).padStart(2, '0')}:${String(m).padStart(2, '0')}`
        expect(joinClock(splitClock(hhmm, '12h'), '12h')).toBe(hhmm)
        expect(joinClock(splitClock(hhmm, '24h'), '24h')).toBe(hhmm)
      }
    }
  })

  it('clamps nonsense', () => {
    expect(joinClock({ hour: 99, minute: 99, period: 'AM' }, '24h')).toBe('23:59')
    expect(joinClock({ hour: 0, minute: -4, period: 'PM' }, '12h')).toBe('12:00') // no hour → 12
    expect(joinClock({ hour: 40, minute: 7, period: 'PM' }, '12h')).toBe('12:07')
    expect(joinClock({ hour: Number.NaN, minute: Number.NaN, period: 'AM' }, '12h')).toBe('00:00')
  })

  it('hours wrap round the clock; minutes step by 5 and wrap within the hour', () => {
    expect(stepHour('23:10', 1)).toBe('00:10')
    expect(stepHour('00:10', -1)).toBe('23:10')
    expect(stepHour('11:00', 1)).toBe('12:00') // 11 AM → 12 PM
    expect(stepMinute('14:20', 1)).toBe('14:25')
    expect(stepMinute('14:22', 1)).toBe('14:25')
    expect(stepMinute('14:22', -1)).toBe('14:20')
    expect(stepMinute('14:55', 1)).toBe('14:00')
    expect(stepMinute('14:00', -1)).toBe('14:55')
  })

  it('addMinutes wraps past midnight', () => {
    expect(addMinutes('09:40', 35)).toBe('10:15')
    expect(addMinutes('23:50', 20)).toBe('00:10')
  })
})
