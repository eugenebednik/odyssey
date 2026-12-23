import { describe, expect, it } from 'vitest'
import { EMPTY_SCENE, type ScenePin } from '~/lib/mapScene'
import { fitPadding, layoutPins, nameWidth } from '~/utils/pin'

const PHONE = { width: 390, height: 844 }
const DESK = { width: 1440, height: 900 }
const NO_PANEL = { top: 0, right: 0, bottom: 0, left: 0 }

describe('what the camera keeps clear', () => {
  it('room above for a pin, and below for "You"', () => {
    const padding = fitPadding({ top: 70, right: 0, bottom: 565, left: 0 }, PHONE)
    expect(padding.top - 70).toBeGreaterThanOrEqual(42)
    expect(padding.bottom - 565).toBeGreaterThanOrEqual(36)
  })

  it('beside a column also the zoom buttons, which a phone does not have', () => {
    expect(fitPadding({ ...NO_PANEL, left: 440 }, { width: 844, height: 390 }).right).toBeGreaterThanOrEqual(84)
    expect(fitPadding(NO_PANEL, PHONE).right).toBeLessThan(40)
  })
})

describe('names on the pins', () => {
  const pin = (id: string): ScenePin => ({ id, label: id, name: 'Maritime Museum', status: '', rank: 'other', picked: false, closed: false, lat: 0, lng: 0 })
  const at = [{ x: 600, y: 300 }, { x: 1000, y: 600 }]
  const place = (size: typeof DESK) => layoutPins({ ...EMPTY_SCENE, step: '', pins: [pin('1'), pin('2')] }, (i) => at[i]!, null, size, NO_PANEL)

  it('are there on a wide map only', () => {
    expect(Object.values(place(DESK)).every((pin) => pin.nameShift !== null)).toBe(true)
    expect(Object.values(place({ width: 999, height: 900 })).every((pin) => pin.nameShift === null)).toBe(true)
  })

  it('a place the map cannot show yet is left out', () => {
    expect(layoutPins({ ...EMPTY_SCENE, step: '', pins: [pin('1')] }, () => null, null, DESK, NO_PANEL)).toEqual({})
  })

  it('a long name is cut at 210 px', () => {
    expect(nameWidth('Museum of Lower Manhattan Shipping and Trade and Everything Else')).toBe(210)
  })
})
