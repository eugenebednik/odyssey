import type { Coordinates } from '~/types/api'

const METERS_PER_DEG_LAT = 110_574
const METERS_PER_DEG_LNG_EQUATOR = 111_320

export interface CanvasSize {
  width: number
  height: number
}

export interface PercentPoint {
  /** Percent of canvas width. */
  x: number
  /** Percent of canvas height. */
  y: number
}

/** Where the user dot sits on the canvas — off-centre on desktop to clear the console. */
export const DESKTOP_ANCHOR: PercentPoint = { x: 56, y: 54 }
export const MOBILE_ANCHOR: PercentPoint = { x: 50, y: 42 }

/** At zoom 1 the search radius spans this share of the smaller canvas side. */
const RADIUS_SHARE = 0.4

/** East / north offset of `point` from `origin`, in metres (equirectangular — fine at city scale). */
export function offsetMeters(origin: Coordinates, point: Coordinates): { east: number; north: number } {
  const lngScale = METERS_PER_DEG_LNG_EQUATOR * Math.cos((origin.lat * Math.PI) / 180)
  return {
    east: (point.lng - origin.lng) * lngScale,
    north: (point.lat - origin.lat) * METERS_PER_DEG_LAT,
  }
}

export function pixelsPerMeter(radiusMeters: number, size: CanvasSize, zoom = 1): number {
  return ((Math.min(size.width, size.height) * RADIUS_SHARE) / Math.max(1, radiusMeters)) * zoom
}

/**
 * Projects a venue onto the keyless placeholder map: the user sits at `anchor` and the search
 * radius maps to a fixed share of the canvas. Points are *not* clamped to the frame — the map
 * pans, so anything beyond the edge is reached by dragging, exactly like the live map.
 */
export function projectToCanvas(
  user: Coordinates,
  point: Coordinates,
  radiusMeters: number,
  size: CanvasSize,
  anchor: PercentPoint,
  zoom = 1,
): PercentPoint {
  const { east, north } = offsetMeters(user, point)
  const scale = pixelsPerMeter(radiusMeters, size, zoom)
  return {
    x: anchor.x + ((east * scale) / Math.max(1, size.width)) * 100,
    y: anchor.y - ((north * scale) / Math.max(1, size.height)) * 100,
  }
}

/** Diameter of the radius ring on the placeholder map, in px. */
export function radiusRingPx(size: CanvasSize, zoom = 1): number {
  return Math.min(size.width, size.height) * RADIUS_SHARE * 2 * zoom
}
