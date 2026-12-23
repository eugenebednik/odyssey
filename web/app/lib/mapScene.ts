import type { Coordinates } from '~/types/api'
import type { Planner } from './planner'
import type { PinRank } from './pinLabels'
import { distanceMeters, offsetCoordinates } from './radar'
import { reachMeters } from './reach'

// What the map shows, as data. The live Google map and the placeholder draw the same scene, and a
// page says what is in it without knowing which of the two is there.

export interface ScenePin extends Coordinates {
  id: string
  /** The number of its row or stop. A tick for a place picked from an earlier list. */
  label: string
  name: string
  /** Read out after the name: "Open until 6 PM", "Stop 2". */
  status: string
  /** Decides who keeps their number and their name when there is no room for all. */
  rank: PinRank
  picked: boolean
  closed: boolean
}

export interface ScenePerson extends Coordinates {
  id: string
  name: string
}

export interface MapScene {
  /** A new step of the person's own: the map fits what has to be in view, even after a pan. */
  step: string
  /** Has to be in view. */
  fit: Coordinates[]
  /** The row, stop or person that is open: opening one is a reason to move the map, closing it is not. */
  focus: string | null
  /** Pointed at in the list, or on the map. */
  hot: string | null
  pins: ScenePin[]
  people: ScenePerson[]
  /** White dots: "You", "Start". The first is the one the names keep clear of. */
  marks: { label: string; at: Coordinates }[]
  ring: { center: Coordinates; meters: number } | null
  /** Something is being looked for: only now does the radar turn. */
  searching: boolean
  /** The way of a day, or to the group. */
  path: Coordinates[] | null
  /** Not the way to go (yet): the straight line to an open row, or a day that is being measured. */
  sketch: boolean
}

export const EMPTY_SCENE: Omit<MapScene, 'step'> = {
  fit: [], focus: null, hot: null, pins: [], people: [], marks: [], ring: null, searching: false, path: null, sketch: false,
}

/** Nearer than this, "You" and "Start" are the same spot. */
const SAME_SPOT_METERS = 40

/** The corners of the box around a circle. */
export function around(center: Coordinates, meters: number): Coordinates[] {
  return [offsetCoordinates(center, -meters, -meters), offsetCoordinates(center, meters, meters)]
}

/** The planner's part of the page. Null = no place is known, so there is no map (and none is loaded). */
export function plannerScene(planner: ScenePlanner, options: { hot: string | null; phone: boolean }): MapScene | null {
  const { place, screen } = planner
  if (!place || screen === 'where') return null
  return screen === 'day' && planner.day ? dayScene(planner, options) : listScene(planner, options.hot)
}

/** As the store hands it out: without the refs. */
export type ScenePlanner = {
  [K in 'place' | 'placeSource' | 'here' | 'screen' | 'reach' | 'current' | 'searching' | 'rows' | 'earlierRows' | 'openVenueId' | 'editStopId'
    | 'day' | 'dayWork' | 'draft' | 'dayChanged' | 'stopRows' | 'path' | 'mapPoints']: Planner[K]['value']
}

function listScene(planner: ScenePlanner, hot: string | null): MapScene {
  const place = planner.place!
  const { current, openVenueId, screen } = planner
  const nothing = current?.state === 'empty'
  // "Say it" keeps the map clear, but for what is picked already.
  const rows = screen === 'pick' && !nothing ? planner.rows : []
  const listed = new Set(rows.map((row) => row.venue.id))
  const picked = [...planner.earlierRows, ...(rows.length > 0 ? [] : planner.rows.filter((row) => row.picked))].filter((row) => !listed.has(row.venue.id))
  const pins: ScenePin[] = [...rows, ...picked].map((row) => ({
    ...row.venue.location,
    id: row.venue.id,
    label: listed.has(row.venue.id) ? String(row.number) : '✓',
    name: row.venue.name,
    status: row.statusText,
    rank: row.open ? 'open' : row.picked ? 'picked' : row.canAdd ? 'other' : 'closed',
    picked: row.picked,
    closed: !row.canAdd,
  }))
  const open = pins.find((pin) => pin.id === openVenueId) ?? null
  const ring = { center: place, meters: reachMeters(planner.reach) }

  return {
    ...EMPTY_SCENE,
    // Not the statuses: a place that closes while somebody looks at the map moves nothing.
    step: [screen, current?.id, planner.searching ? 'busy' : current?.state, place.lat, place.lng, ring.meters].join(' '),
    fit: open ? [place, open] : rows.length > 0 && !planner.searching ? [...planner.mapPoints, ...picked.map((row) => row.venue.location)] : around(place, ring.meters),
    focus: openVenueId,
    hot,
    pins,
    marks: marks(planner, planner.placeSource === 'device' ? 'You' : 'Start'),
    ring,
    searching: planner.searching,
    path: open ? [place, { lat: open.lat, lng: open.lng }] : null,
    sketch: true,
  }
}

function dayScene(planner: ScenePlanner, { hot, phone }: { hot: string | null; phone: boolean }): MapScene {
  const start = planner.day!.basis.place
  const stops = planner.stopRows
  const index = stops.findIndex((row) => row.stop.id === planner.editStopId)
  // A phone has little room: the stop being changed, with the one before and the one after it.
  const near = [stops[index - 1]?.stop.location ?? start, stops[index]?.stop.location ?? start, stops[index + 1]?.stop.location ?? start]
  return {
    ...EMPTY_SCENE,
    step: ['day', start.lat, start.lng, ...stops.map((row) => row.stop.id)].join(' '),
    fit: phone && index >= 0 ? near : planner.mapPoints,
    focus: planner.editStopId,
    hot,
    pins: stops.map((row) => ({
      ...row.stop.location,
      id: row.stop.id,
      label: String(row.number),
      name: row.stop.name,
      status: `Stop ${row.number}`,
      rank: row.open ? 'open' : 'picked',
      picked: true,
      closed: false,
    })),
    marks: marks(planner, 'Start'),
    path: planner.path,
    sketch: planner.dayWork !== 'none' || planner.draft !== null || planner.dayChanged,
  }
}

/** Where it starts and, once they have moved away from there, where the person is. */
function marks(planner: ScenePlanner, label: string): MapScene['marks'] {
  const start = (planner.screen === 'day' && planner.day?.basis.place) || planner.place!
  const { here } = planner
  // For a typed place the device is not followed, so what is known of it may be old.
  if (planner.placeSource !== 'device' || !here || distanceMeters(start, here) < SAME_SPOT_METERS) return [{ label, at: start }]
  return [{ label: 'Start', at: start }, { label: 'You', at: here }]
}
