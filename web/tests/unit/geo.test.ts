import { describe, expect, it } from 'vitest'
import { offsetMeters } from '~/utils/geo'

const alfama = { lat: 38.7118, lng: -9.13 }

describe('metres on the ground', () => {
  it('north and east are positive', () => {
    const { east, north } = offsetMeters(alfama, { lat: alfama.lat + 0.01, lng: alfama.lng + 0.01 })
    expect(north).toBeCloseTo(1105.74, 1)
    expect(east).toBeCloseTo(868.6, 0)
  })

  it('shrinks longitude by latitude', () => {
    const atEquator = offsetMeters({ lat: 0, lng: 0 }, { lat: 0, lng: 0.01 }).east
    const atLisbon = offsetMeters(alfama, { lat: alfama.lat, lng: alfama.lng + 0.01 }).east
    expect(atLisbon / atEquator).toBeCloseTo(Math.cos((alfama.lat * Math.PI) / 180), 5)
  })
})
