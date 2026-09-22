import { describe, expect, it } from 'vitest'
import { decodePolyline } from '~/lib/polyline'

describe('decodePolyline', () => {
  it("decodes Google's reference example (precision 5)", () => {
    expect(decodePolyline('_p~iF~ps|U_ulLnnqC_mqNvxq`@')).toEqual([
      { lat: 38.5, lng: -120.2 },
      { lat: 40.7, lng: -120.95 },
      { lat: 43.252, lng: -126.453 },
    ])
  })

  it('handles a single point, other precisions and tiny deltas', () => {
    expect(decodePolyline('_p~iF~ps|U')).toEqual([{ lat: 38.5, lng: -120.2 }])
    expect(decodePolyline('_p~iF~ps|U', 6)).toEqual([{ lat: 3.85, lng: -12.02 }])
    expect(decodePolyline('??')).toEqual([{ lat: 0, lng: 0 }])
    expect(decodePolyline('?A')).toEqual([{ lat: 0, lng: 0.00001 }])
    expect(decodePolyline('?@')).toEqual([{ lat: 0, lng: -0.00001 }])
  })

  it('null, empty and damaged input never throw', () => {
    expect(decodePolyline(null)).toEqual([])
    expect(decodePolyline(undefined)).toEqual([])
    expect(decodePolyline('')).toEqual([])
    expect(decodePolyline('_p~iF~ps|U_ulL')).toEqual([{ lat: 38.5, lng: -120.2 }]) // half a pair at the end is dropped
    expect(decodePolyline('_p~iF\u0001')).toEqual([])
  })
})
