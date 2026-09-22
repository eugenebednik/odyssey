import { describe, expect, it } from 'vitest'
import {
  radiusScale, radiusToSlider, sliderToRadius,
  MOVED_THRESHOLD_METERS, convertRadiusTo, defaultUnits, distanceMeters, isMoved, knobOffset, metersPerPixel, moveByPixels, nudgeMeters,
  offsetCoordinates, radiusFromDrag, radiusToPixels, snapRadius, stepFor, stepRadius, unitFor, unitsFor,
} from '~/lib/radar'

const lisbon = { lat: 38.7118, lng: -9.13 }

describe('metres ↔ pixels', () => {
  it('Web-Mercator ground resolution: halves per zoom level, shrinks with latitude', () => {
    expect(metersPerPixel(0, 0)).toBeCloseTo(156543.03, 1)
    expect(metersPerPixel(0, 15)).toBeCloseTo(4.777, 3)
    expect(metersPerPixel(0, 14) / metersPerPixel(0, 15)).toBeCloseTo(2)
    expect(metersPerPixel(60, 15)).toBeCloseTo(metersPerPixel(0, 15) / 2, 3)
  })

  it('the radar edge is the search radius: zooming in one level doubles it on screen', () => {
    const z14 = radiusToPixels(2000, metersPerPixel(lisbon.lat, 14))
    const z15 = radiusToPixels(2000, metersPerPixel(lisbon.lat, 15))
    expect(z15 / z14).toBeCloseTo(2)
    expect(z14).toBeCloseTo(2000 / metersPerPixel(lisbon.lat, 14))
    expect(knobOffset(z14)).toEqual({ x: z14, y: 0 }) // east edge
  })

  it('a knob drag maps back to a snapped, clamped radius in the active unit', () => {
    const mpp = 5
    expect(radiusFromDrag(400, mpp, 'km')).toEqual({ value: 2, unit: 'km' })
    expect(radiusFromDrag(413, mpp, 'km')).toEqual({ value: 2.1, unit: 'km' })
    expect(radiusFromDrag(-400, mpp, 'km')).toEqual({ value: 2, unit: 'km' })
    expect(radiusFromDrag(400, mpp, 'mi')).toEqual({ value: 1.2, unit: 'mi' })
    expect(radiusFromDrag(1460, mpp, 'km')).toEqual({ value: 7.5, unit: 'km' })
    expect(radiusFromDrag(1, mpp, 'km')).toEqual({ value: 0.5, unit: 'km' })
    expect(radiusFromDrag(4700, mpp, 'km')).toEqual({ value: 24, unit: 'km' }) // 23.5 → 1-steps from 20
    expect(radiusFromDrag(12600, mpp, 'km')).toEqual({ value: 65, unit: 'km' }) // 63 → 5-steps from 50
    expect(radiusFromDrag(1e7, mpp, 'mi')).toEqual({ value: 100, unit: 'mi' })
  })
})

describe('snapping and steps', () => {
  it('0.1 below 5, 0.5 to 20, 1 to 50, 5 above — clamped to 0.5–160 km / 0.3–100 mi', () => {
    expect(stepFor(4.9)).toBe(0.1)
    expect(stepFor(5)).toBe(0.5)
    expect(stepFor(19.5)).toBe(0.5)
    expect(stepFor(20)).toBe(1)
    expect(stepFor(49)).toBe(1)
    expect(stepFor(50)).toBe(5)
    expect(snapRadius(23.4, 'km')).toBe(23)
    expect(snapRadius(87, 'mi')).toBe(85)
    expect(snapRadius(3.26, 'km')).toBe(3.3)
    expect(snapRadius(7.3, 'km')).toBe(7.5)
    expect(snapRadius(0.1, 'km')).toBe(0.5)
    expect(snapRadius(0.1, 'mi')).toBe(0.3)
    expect(snapRadius(999, 'km')).toBe(160)
    expect(snapRadius(999, 'mi')).toBe(100)
  })

  it('arrow keys move one step, crossing the band edges cleanly', () => {
    expect(stepRadius({ value: 20, unit: 'km' }, 1)).toEqual({ value: 21, unit: 'km' })
    expect(stepRadius({ value: 20, unit: 'km' }, -1)).toEqual({ value: 19.5, unit: 'km' })
    expect(stepRadius({ value: 50, unit: 'km' }, 1)).toEqual({ value: 55, unit: 'km' })
    expect(stepRadius({ value: 50, unit: 'km' }, -1)).toEqual({ value: 49, unit: 'km' })
    expect(stepRadius({ value: 160, unit: 'km' }, 1)).toEqual({ value: 160, unit: 'km' })
    expect(stepRadius({ value: 2, unit: 'km' }, 1)).toEqual({ value: 2.1, unit: 'km' })
    expect(stepRadius({ value: 4.9, unit: 'km' }, 1)).toEqual({ value: 5, unit: 'km' })
    expect(stepRadius({ value: 5, unit: 'km' }, 1)).toEqual({ value: 5.5, unit: 'km' })
    expect(stepRadius({ value: 5, unit: 'km' }, -1)).toEqual({ value: 4.9, unit: 'km' })
    expect(stepRadius({ value: 0.5, unit: 'km' }, -1)).toEqual({ value: 0.5, unit: 'km' })
    expect(stepRadius({ value: 100, unit: 'mi' }, 1)).toEqual({ value: 100, unit: 'mi' })
  })

  it('unit conversion keeps the ground distance, on the nearest step', () => {
    expect(convertRadiusTo({ value: 2, unit: 'km' }, 'mi')).toEqual({ value: 1.2, unit: 'mi' })
    expect(convertRadiusTo({ value: 1, unit: 'mi' }, 'km')).toEqual({ value: 1.6, unit: 'km' })
    expect(convertRadiusTo({ value: 10, unit: 'mi' }, 'km')).toEqual({ value: 16, unit: 'km' })
    expect(convertRadiusTo({ value: 50, unit: 'km' }, 'mi')).toEqual({ value: 31, unit: 'mi' })
    expect(convertRadiusTo({ value: 160, unit: 'km' }, 'mi')).toEqual({ value: 100, unit: 'mi' })
    expect(convertRadiusTo({ value: 100, unit: 'mi' }, 'km')).toEqual({ value: 160, unit: 'km' })
    const same = { value: 3, unit: 'km' as const }
    expect(convertRadiusTo(same, 'km')).toBe(same)
  })
})

describe('moving the search area', () => {
  it('pixel drags become coordinates: right = east, down = south', () => {
    const moved = moveByPixels(lisbon, 100, 50, 5)
    expect(moved.lng).toBeGreaterThan(lisbon.lng)
    expect(moved.lat).toBeLessThan(lisbon.lat)
    expect(distanceMeters(lisbon, moved)).toBeCloseTo(Math.hypot(500, 250), -1)
  })

  it('offset and distance agree', () => {
    expect(distanceMeters(lisbon, offsetCoordinates(lisbon, 1000, 0))).toBeCloseTo(1000, -1)
    expect(distanceMeters(lisbon, offsetCoordinates(lisbon, 0, -2000))).toBeCloseTo(2000, -1)
    expect(distanceMeters(lisbon, lisbon)).toBe(0)
  })

  it('stays on the globe', () => {
    expect(offsetCoordinates({ lat: 84.99, lng: 179.999 }, 5000, 50000)).toEqual({ lat: 85, lng: expect.any(Number) })
    expect(offsetCoordinates({ lat: 0, lng: 179.999 }, 5000, 0).lng).toBeLessThan(-179)
  })

  it(`counts as moved beyond ${MOVED_THRESHOLD_METERS} m`, () => {
    expect(isMoved(lisbon, offsetCoordinates(lisbon, 20, 0))).toBe(false)
    expect(isMoved(lisbon, offsetCoordinates(lisbon, 30, 0))).toBe(true)
    expect(isMoved(lisbon, null)).toBe(false)
    expect(isMoved(null, lisbon)).toBe(false)
  })

  it('arrow-key nudges scale with the radius', () => {
    expect(nudgeMeters(2000)).toBe(200)
    expect(nudgeMeters(100)).toBe(20)
  })
})

describe('unit systems', () => {
  it('maps to the API unit and back', () => {
    expect(unitFor('metric')).toBe('km')
    expect(unitFor('imperial')).toBe('mi')
    expect(unitsFor('mi')).toBe('imperial')
  })

  it('US, GB, LR, MM default to imperial', () => {
    for (const locale of ['en-US', 'en-GB', 'en_LR', 'my-MM', 'es-us']) expect(defaultUnits(locale)).toBe('imperial')
    for (const locale of ['pt-PT', 'en-CA', 'fr', '', undefined, null, 'en-AU']) expect(defaultUnits(locale)).toBe('metric')
  })
})

describe('non-linear radius scale (the slider)', () => {
  it('covers the full range with fine steps at the bottom and coarse ones at the top', () => {
    const km = radiusScale('km')
    expect(km[0]).toBe(0.5)
    expect(km.at(-1)).toBe(160)
    expect(km.slice(0, 3)).toEqual([0.5, 0.6, 0.7])
    expect(km.slice(-3)).toEqual([150, 155, 160])
    expect(km).toContain(5)
    expect(km).toContain(19.5)
    expect(km).toContain(21)
    expect(km).not.toContain(20.5)
    expect(km).toContain(55)
    expect(km).not.toContain(51)
    expect(km.every((v, i) => i === 0 || v > km[i - 1]!)).toBe(true)
    const mi = radiusScale('mi')
    expect([mi[0], mi.at(-1)]).toEqual([0.3, 100])
  })

  it('small radii own most of the travel: 5 km sits over a third of the way along', () => {
    const km = radiusScale('km')
    expect(radiusToSlider(5, 'km') / (km.length - 1)).toBeGreaterThan(0.33)
    expect(radiusToSlider(50, 'km') / (km.length - 1)).toBeLessThan(0.85)
  })

  it('maps both ways, exactly, for every position', () => {
    for (const unit of ['km', 'mi'] as const) {
      radiusScale(unit).forEach((value, position) => {
        expect(sliderToRadius(position, unit)).toBe(value)
        expect(radiusToSlider(value, unit)).toBe(position)
      })
    }
  })

  it('snaps off-scale values to the nearest position and clamps positions', () => {
    expect(sliderToRadius(radiusToSlider(2.04, 'km'), 'km')).toBe(2)
    expect(sliderToRadius(radiusToSlider(52, 'km'), 'km')).toBe(50)
    expect(sliderToRadius(radiusToSlider(9999, 'mi'), 'mi')).toBe(100)
    expect(sliderToRadius(-4, 'km')).toBe(0.5)
    expect(sliderToRadius(1e6, 'km')).toBe(160)
    expect(sliderToRadius(10.4, 'km')).toBe(sliderToRadius(10, 'km'))
  })
})
