import { describe, expect, it } from 'vitest'
import { DEFAULT_REACH, estimateMinutes, nearestReach, nextReach, REACHES, reachMeters, reachRadius, readReach, type Reach } from '~/lib/reach'

const walk = (minutes: number): Reach => ({ mode: 'walk', minutes })
const drive = (minutes: number): Reach => ({ mode: 'drive', minutes })

describe('how far', () => {
  it('eight answers, each with its straight-line radius', () => {
    expect(REACHES.map((r) => [r.mode, r.minutes, reachMeters(r)])).toEqual([
      ['walk', 15, 900], ['walk', 30, 1850], ['walk', 45, 2800], ['walk', 60, 3700],
      ['drive', 10, 6400], ['drive', 20, 12_800], ['drive', 40, 25_600], ['drive', 60, 38_500],
    ])
    expect(DEFAULT_REACH).toEqual(walk(30))
    expect(reachRadius(DEFAULT_REACH)).toEqual({ value: 1.85, unit: 'km' })
  })

  it('the next one out changes to the car after an hour on foot, and ends after an hour by car', () => {
    expect([walk(15), walk(30), walk(45), walk(60)].map(nextReach)).toEqual([walk(30), walk(45), walk(60), drive(20)])
    expect([drive(10), drive(20), drive(40), drive(60)].map(nextReach)).toEqual([drive(20), drive(40), drive(60), null])
  })

  it('takes only the eight out of storage', () => {
    expect(readReach({ mode: 'drive', minutes: 20 })).toEqual(drive(20))
    for (const other of [{ mode: 'walk', minutes: 20 }, { mode: 'fly', minutes: 30 }, {}, null, 'walk', 30]) expect(readReach(other)).toBeNull()
  })

  it('an old radius becomes the nearest answer, and a driver stays a driver', () => {
    expect(nearestReach(2000)).toEqual(walk(30))
    expect(nearestReach(500)).toEqual(walk(15))
    expect(nearestReach(10_000)).toEqual(drive(20))
    expect(nearestReach(160_000)).toEqual(drive(60))
    expect(nearestReach(2000, 'drive')).toEqual(drive(10))
  })

  it('minutes to a place, until the routed ones are known', () => {
    expect(estimateMinutes(616, walk(30))).toBe(11)
    expect(estimateMinutes(10, walk(30))).toBe(1)
    expect(estimateMinutes(5000, drive(20))).toBe(8)
  })

  it('nothing inside "30 min walk" says 31', () => {
    for (const reach of REACHES) {
      expect(estimateMinutes(reachMeters(reach), reach)).toBeLessThanOrEqual(reach.minutes)
      expect(estimateMinutes(reachMeters(reach) * 1.2, reach)).toBeGreaterThan(reach.minutes)
    }
  })
})
