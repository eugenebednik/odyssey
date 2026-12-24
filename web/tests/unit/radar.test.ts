import { describe, expect, it } from 'vitest'
import { distanceMeters, metersPerPixel, offsetCoordinates, radarTurns, radiusToPixels } from '~/lib/radar'
import { LISBON } from '../fixtures'

describe('metres ↔ pixels', () => {
  it('Web-Mercator ground resolution: halves per zoom level, shrinks with latitude', () => {
    expect(metersPerPixel(0, 0)).toBeCloseTo(156543.03, 1)
    expect(metersPerPixel(0, 15)).toBeCloseTo(4.777, 3)
    expect(metersPerPixel(0, 14) / metersPerPixel(0, 15)).toBeCloseTo(2)
    expect(metersPerPixel(60, 15)).toBeCloseTo(metersPerPixel(0, 15) / 2, 3)
  })

  it('the radar edge is the search radius: zooming in one level doubles it on screen', () => {
    const z14 = radiusToPixels(1850, metersPerPixel(LISBON.lat, 14))
    const z15 = radiusToPixels(1850, metersPerPixel(LISBON.lat, 15))
    expect(z15 / z14).toBeCloseTo(2)
    expect(z14).toBeCloseTo(1850 / metersPerPixel(LISBON.lat, 14))
  })

  it('offset and distance agree', () => {
    expect(distanceMeters(LISBON, offsetCoordinates(LISBON, 1000, 0))).toBeCloseTo(1000, -1)
    expect(distanceMeters(LISBON, offsetCoordinates(LISBON, 0, -2000))).toBeCloseTo(2000, -1)
    expect(distanceMeters(LISBON, LISBON)).toBe(0)
  })

  it('stays on the globe', () => {
    expect(offsetCoordinates({ lat: 84.99, lng: 179.999 }, 5000, 50000)).toEqual({ lat: 85, lng: expect.any(Number) })
    expect(offsetCoordinates({ lat: 0, lng: 179.999 }, 5000, 0).lng).toBeLessThan(-179)
  })
})

describe('the radar turns', () => {
  it('only while something is looked for and somebody can see it', () => {
    const seen = { searching: true, pageVisible: true, reducedMotion: false }
    expect(radarTurns(seen)).toBe(true)
    expect(radarTurns({ ...seen, searching: false })).toBe(false)
    expect(radarTurns({ ...seen, pageVisible: false })).toBe(false)
    expect(radarTurns({ ...seen, reducedMotion: true })).toBe(false)
  })
})
