import type { Coordinates } from '~/types/api'

const METERS_PER_DEG_LAT = 110_574
const METERS_PER_DEG_LNG_EQUATOR = 111_320

/** East / north offset of `point` from `origin`, in metres (equirectangular, which is fine at city scale). */
export function offsetMeters(origin: Coordinates, point: Coordinates): { east: number; north: number } {
  const lngScale = METERS_PER_DEG_LNG_EQUATOR * Math.cos((origin.lat * Math.PI) / 180)
  return {
    east: (point.lng - origin.lng) * lngScale,
    north: (point.lat - origin.lat) * METERS_PER_DEG_LAT,
  }
}
