import { describe, expect, it } from 'vitest'
import { barSegments, deriveStatus, hoursText, nowMarkerX, toSpans } from '~/utils/hours'
import { makeHours } from '../fixtures'

const at = (h: number, m = 0) => h * 60 + m

describe('deriveStatus', () => {
  const museum = makeHours({ today: [{ open: '10:00', close: '18:00' }] })

  it('open well before closing', () => {
    expect(deriveStatus(museum, at(14, 20))).toMatchObject({ status: 'open', statusText: 'Open until 18:00', color: '#b5abfc', dot: '#9184d9', isClosed: false })
  })

  it('closing soon inside the last 90 minutes (inclusive)', () => {
    expect(deriveStatus(museum, at(16, 30))).toMatchObject({ status: 'closing_soon', statusText: 'Closing soon · 18:00', color: '#e4c78a' })
    expect(deriveStatus(museum, at(16, 29)).status).toBe('open')
    expect(deriveStatus(museum, at(17, 59)).status).toBe('closing_soon')
  })

  it('a midnight close reads 24:00, like the API and the design', () => {
    const dinner = makeHours({ today: [{ open: '17:00', close: '24:00' }] })
    expect(deriveStatus(dinner, at(20, 0)).statusText).toBe('Open until 24:00')
    expect(deriveStatus(dinner, at(23, 0)).statusText).toBe('Closing soon · 24:00')
  })

  it('before opening → "Opens HH:mm"', () => {
    expect(deriveStatus(museum, at(9, 0))).toMatchObject({ status: 'closed', statusText: 'Opens 10:00', dot: '#595d6c', isClosed: true })
  })

  it('at and after closing → "Closed for today"', () => {
    expect(deriveStatus(museum, at(18, 0)).statusText).toBe('Closed for today')
    expect(deriveStatus(museum, at(22, 0)).statusText).toBe('Closed for today')
  })

  it('opening minute counts as open', () => {
    expect(deriveStatus(museum, at(10, 0)).status).toBe('open')
  })

  it('always open', () => {
    expect(deriveStatus(makeHours({ alwaysOpen: true, today: [] }), at(3))).toMatchObject({ status: 'open', statusText: 'Always open' })
  })

  it('closes after midnight: close ≤ open rolls into tomorrow', () => {
    const bar = makeHours({ today: [{ open: '18:00', close: '02:00' }] })
    expect(deriveStatus(bar, at(23, 0))).toMatchObject({ status: 'open', statusText: 'Open until 02:00' })
    expect(deriveStatus(bar, at(23, 45)).status).toBe('open')
    expect(deriveStatus(bar, at(17, 0)).statusText).toBe('Opens 18:00')
    const late = makeHours({ today: [{ open: '18:00', close: '00:30' }] })
    expect(deriveStatus(late, at(23, 30))).toMatchObject({ status: 'closing_soon', statusText: 'Closing soon · 00:30' })
  })

  it('split day: between windows shows the next opening', () => {
    const bistro = makeHours({ today: [{ open: '19:00', close: '23:00' }, { open: '12:00', close: '15:00' }] })
    expect(deriveStatus(bistro, at(16, 0)).statusText).toBe('Opens 19:00')
    expect(deriveStatus(bistro, at(12, 30)).statusText).toBe('Open until 15:00')
    expect(toSpans(bistro.today).map((s) => s.open)).toEqual([720, 1140])
  })

  it('no windows: closed all day vs unknown', () => {
    expect(deriveStatus(makeHours({ status: 'closed', today: [] }), at(12))).toMatchObject({ status: 'closed', statusText: 'Closed for today' })
    expect(deriveStatus(makeHours({ status: 'unknown', today: [] }), at(12))).toMatchObject({ status: 'unknown', statusText: 'Hours unavailable', isClosed: true })
  })

  it('ignores the server status when windows are present (the user moved the time)', () => {
    expect(deriveStatus(makeHours({ status: 'closed', statusText: 'Closed for today' }), at(12)).status).toBe('open')
  })
})

describe('hoursText', () => {
  it('formats windows', () => {
    expect(hoursText(makeHours())).toBe('10:00–18:00')
    expect(hoursText(makeHours({ alwaysOpen: true, today: [] }))).toBe('Open 24h')
    expect(hoursText(makeHours({ status: 'closed', today: [] }))).toBe('Closed')
    expect(hoursText(makeHours({ status: 'unknown', today: [] }))).toBe('—')
    expect(hoursText(makeHours({ today: [{ open: '12:00', close: '15:00' }, { open: '19:00', close: '23:00' }] }))).toBe('12:00–15:00 · 19:00–23:00')
  })
})

describe('hours bar geometry (08:00–24:00 track)', () => {
  it('maps a window to left / width percentages', () => {
    expect(barSegments(makeHours({ today: [{ open: '10:00', close: '18:00' }] }))).toEqual([{ left: 12.5, width: 50 }])
  })

  it('clips windows that start before 08:00 or run past midnight', () => {
    expect(barSegments(makeHours({ today: [{ open: '06:00', close: '12:00' }] }))).toEqual([{ left: 0, width: 25 }])
    expect(barSegments(makeHours({ today: [{ open: '18:00', close: '02:00' }] }))).toEqual([{ left: 62.5, width: 37.5 }])
  })

  it('always open fills the track; early-morning-only windows vanish', () => {
    expect(barSegments(makeHours({ alwaysOpen: true, today: [] }))).toEqual([{ left: 0, width: 100 }])
    expect(barSegments(makeHours({ today: [{ open: '05:00', close: '07:30' }] }))).toEqual([])
    expect(barSegments(makeHours({ today: [] }))).toEqual([])
  })

  it('positions and clamps the now marker', () => {
    expect(nowMarkerX(16 * 60)).toBe(50)
    expect(nowMarkerX(8 * 60)).toBe(0)
    expect(nowMarkerX(5 * 60)).toBe(0)
    expect(nowMarkerX(24 * 60)).toBe(100)
  })
})
