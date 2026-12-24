import { describe, expect, it } from 'vitest'
import { NAME_MAX_PX, placePins, type PinToPlace } from '~/lib/pinLabels'

const FREE = { left: 0, top: 0, right: 1000, bottom: 800 }
const pin = (id: string, x: number, y: number, rank: PinToPlace['rank'] = 'other', nameWidth = 100): PinToPlace => ({ id, at: { x, y }, rank, nameWidth })

describe('names on pins', () => {
  it('shows them where there is room', () => {
    expect(placePins([pin('a', 300, 300), pin('b', 600, 300)], FREE, { names: true })).toEqual({
      a: { dot: false, nameShift: 0 }, b: { dot: false, nameShift: 0 },
    })
  })

  it('and none on a small window', () => {
    expect(placePins([pin('a', 300, 300)], FREE, { names: false })).toEqual({ a: { dot: false, nameShift: null } })
  })

  it('moves one aside before leaving it out, and never over another pin', () => {
    const placed = placePins([pin('a', 300, 300), pin('b', 360, 300)], FREE, { names: true })
    // "a" goes left, away from "b"; "b" then has the right to itself.
    expect(placed.a!.nameShift).toBeLessThan(0)
    expect(placed.b!.nameShift).toBeGreaterThan(0)
    const crowd = placePins([pin('left', 245, 300), pin('middle', 300, 300), pin('right', 355, 300)], FREE, { names: true })
    expect(crowd.middle!.nameShift).toBeNull()
  })

  it('the important one gets its name first', () => {
    const pins = [pin('plain', 300, 300), pin('open', 330, 345, 'open')]
    expect(placePins(pins, FREE, { names: true }).open!.nameShift).toBe(0)
  })

  it('stays inside the part of the map that is free', () => {
    const { a } = placePins([pin('a', 40, 300)], FREE, { names: true })
    expect(a!.nameShift).toBeGreaterThan(0)
    expect(placePins([pin('a', 40, 300)], { ...FREE, right: 150 }, { names: true }).a!.nameShift).toBeNull()
  })

  it('a long name takes no more room than it is drawn in', () => {
    const near = (width: number) => placePins([pin('a', 200, 300, 'other', width)], FREE, { names: true })
    expect(near(900)).toEqual(near(NAME_MAX_PX))
  })
})

describe('dots', () => {
  it('one that would hide a more important one shrinks; those that are open or picked never do', () => {
    expect(placePins([pin('a', 300, 300), pin('b', 305, 303)], FREE, { names: false })).toMatchObject({ a: { dot: false }, b: { dot: true } })
    expect(placePins([pin('shut', 300, 300, 'closed'), pin('b', 305, 303)], FREE, { names: false })).toMatchObject({ shut: { dot: true }, b: { dot: false } })
    expect(placePins([pin('a', 300, 300, 'picked'), pin('b', 305, 303, 'picked')], FREE, { names: false })).toMatchObject({ a: { dot: false }, b: { dot: false } })
  })

  it('the person\'s own mark stays in sight', () => {
    expect(placePins([pin('a', 300, 325)], FREE, { names: false, you: { x: 300, y: 300 } }).a!.dot).toBe(true)
    expect(placePins([pin('a', 300, 325)], FREE, { names: false, you: null }).a!.dot).toBe(false)
  })
})
