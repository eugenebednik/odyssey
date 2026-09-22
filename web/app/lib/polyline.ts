import type { Coordinates } from '~/types/api'

/**
 * Decodes Google's encoded polyline format (precision 5 by default) — the road geometry of a day
 * plan's loop. Tolerant of truncated input: a half-finished pair at the end is dropped.
 */
export function decodePolyline(encoded: string | null | undefined, precision = 5): Coordinates[] {
  if (!encoded) return []
  const factor = 10 ** precision
  const points: Coordinates[] = []
  let index = 0
  let lat = 0
  let lng = 0

  const next = (): number | null => {
    let result = 0
    let shift = 0
    let byte: number
    do {
      if (index >= encoded.length) return null
      byte = encoded.charCodeAt(index++) - 63
      if (byte < 0) return null
      result |= (byte & 0x1f) << shift
      shift += 5
    } while (byte >= 0x20)
    return result & 1 ? ~(result >> 1) : result >> 1
  }

  for (;;) {
    const dLat = next()
    const dLng = dLat === null ? null : next()
    if (dLat === null || dLng === null) break
    lat += dLat
    lng += dLng
    points.push({ lat: lat / factor, lng: lng / factor })
  }
  return points
}
