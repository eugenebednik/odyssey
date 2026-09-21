import { describe, expect, it } from 'vitest'
import { DESKTOP_ANCHOR, MOBILE_ANCHOR, offsetMeters, pixelsPerMeter, projectToCanvas, radiusRingPx } from '~/utils/geo'

const user = { lat: 38.7118, lng: -9.13 }
const size = { width: 1000, height: 800 }

describe('placeholder-map projection', () => {
  it('puts the user on the anchor', () => {
    expect(projectToCanvas(user, user, 2000, size, DESKTOP_ANCHOR)).toEqual({ x: 56, y: 54 })
    expect(projectToCanvas(user, user, 2000, size, MOBILE_ANCHOR)).toEqual({ x: 50, y: 42 })
  })

  it('north is up, east is right', () => {
    const north = projectToCanvas(user, { lat: user.lat + 0.005, lng: user.lng }, 2000, size, DESKTOP_ANCHOR)
    const east = projectToCanvas(user, { lat: user.lat, lng: user.lng + 0.005 }, 2000, size, DESKTOP_ANCHOR)
    expect(north.y).toBeLessThan(54)
    expect(north.x).toBeCloseTo(56)
    expect(east.x).toBeGreaterThan(56)
    expect(east.y).toBeCloseTo(54)
  })

  it('a point one radius north lands on the radius ring', () => {
    const radius = 2000
    const point = { lat: user.lat + radius / 110_574, lng: user.lng }
    const at = projectToCanvas(user, point, radius, size, DESKTOP_ANCHOR)
    const ringRadiusPct = (radiusRingPx(size) / 2 / size.height) * 100
    expect(54 - at.y).toBeCloseTo(ringRadiusPct, 5)
  })

  it('is not clamped — far venues fall outside the frame and are reached by panning', () => {
    const far = projectToCanvas(user, { lat: user.lat, lng: user.lng + 0.2 }, 2000, size, DESKTOP_ANCHOR)
    expect(far.x).toBeGreaterThan(100)
  })

  it('zoom scales distances from the anchor', () => {
    const point = { lat: user.lat + 0.004, lng: user.lng + 0.004 }
    const z1 = projectToCanvas(user, point, 2000, size, DESKTOP_ANCHOR, 1)
    const z2 = projectToCanvas(user, point, 2000, size, DESKTOP_ANCHOR, 2)
    expect(z2.x - 56).toBeCloseTo((z1.x - 56) * 2)
    expect(z2.y - 54).toBeCloseTo((z1.y - 54) * 2)
    expect(radiusRingPx(size, 2)).toBe(radiusRingPx(size) * 2)
    expect(pixelsPerMeter(2000, size, 2)).toBe(pixelsPerMeter(2000, size) * 2)
  })

  it('shrinks longitude by latitude', () => {
    const atEquator = offsetMeters({ lat: 0, lng: 0 }, { lat: 0, lng: 0.01 }).east
    const atLisbon = offsetMeters(user, { lat: user.lat, lng: user.lng + 0.01 }).east
    expect(atLisbon).toBeLessThan(atEquator)
    expect(atLisbon / atEquator).toBeCloseTo(Math.cos((user.lat * Math.PI) / 180), 5)
  })
})
