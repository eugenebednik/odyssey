import type { Coordinates } from '~/types/api'

// Geometry of the radar, which is drawn over the area a search is looking in: metres on the ground
// and pixels on a map. Pure functions.

const EARTH_RADIUS = 6_371_008.8
// One degree of arc on the same sphere distanceMeters() uses, so offsets and distances agree.
const METERS_PER_DEG = (EARTH_RADIUS * Math.PI) / 180
const WEB_MERCATOR_MPP_Z0 = 156_543.03392
/** Above this the animated layers are dropped (the ring alone stays): they would be off-screen anyway. */
export const MAX_ANIMATED_RADIUS_PX = 2600

const rad = (deg: number) => (deg * Math.PI) / 180

/**
 * Whether the radar turns. Only while something is being looked for and somebody can see it:
 * otherwise no animation frame may be asked for at all.
 */
export function radarTurns(state: { searching: boolean; pageVisible: boolean; reducedMotion: boolean }): boolean {
  return state.searching && state.pageVisible && !state.reducedMotion
}

/** Ground resolution of a Web-Mercator map (Google Maps, 256px tiles). */
export function metersPerPixel(lat: number, zoom: number): number {
  return (WEB_MERCATOR_MPP_Z0 * Math.cos(rad(lat))) / 2 ** zoom
}

export function radiusToPixels(radiusMeters: number, mpp: number): number {
  return radiusMeters / Math.max(mpp, 1e-9)
}

export function distanceMeters(a: Coordinates, b: Coordinates): number {
  const dLat = rad(b.lat - a.lat)
  const dLng = rad(b.lng - a.lng)
  const h = Math.sin(dLat / 2) ** 2 + Math.cos(rad(a.lat)) * Math.cos(rad(b.lat)) * Math.sin(dLng / 2) ** 2
  return 2 * EARTH_RADIUS * Math.asin(Math.min(1, Math.sqrt(h)))
}

/** The point `east` / `north` metres from `from` (flat-earth: exact enough at city scale). */
export function offsetCoordinates(from: Coordinates, east: number, north: number): Coordinates {
  const lat = Math.min(85, Math.max(-85, from.lat + north / METERS_PER_DEG))
  const lngScale = METERS_PER_DEG * Math.max(0.01, Math.cos(rad(from.lat)))
  let lng = from.lng + east / lngScale
  if (lng > 180) lng -= 360
  if (lng < -180) lng += 360
  return { lat, lng }
}
