import type { Coordinates, TripMember, TripPlan } from '~/types/api'
import type { TripStopRow } from './groupTrip'
import { EMPTY_SCENE, type MapScene, type ScenePin } from './mapScene'
import { distanceMeters } from './radar'

// What the map of a group trip shows: the stops of the day, the people who have switched themselves
// on, and the way from here to the stop in the card.

/** What has been opened, in the list or on the map: a stop, a person, or everybody. */
export type TripFocus = { kind: 'stop'; index: number } | { kind: 'person'; id: string } | { kind: 'everyone' }

export interface TripOnMap {
  code: string
  members: readonly TripMember[]
  plan: TripPlan | null
  /** When the plan was put there: another one is another map. */
  setAt: string | null
  stops: readonly TripStopRow[]
  /** The stop in the card. */
  cardIndex: number | null
  /** Where this person is, as far as their own device says. */
  here: Coordinates | null
  path: Coordinates[] | null
  /** The way is a straight line, because no road came back for it. */
  straight: boolean
}

/** Further from every stop than this, somebody has not set out yet: they would make the map a map of the world. */
const NEARBY_METERS = 100_000

export const stopPin = (index: number) => `stop ${index}`
export const personPin = (id: string) => `person ${id}`

/** What a pressed pin stands for. */
export function pinned(id: string): TripFocus | null {
  const [kind, ...rest] = id.split(' ')
  if (kind === 'stop') return { kind, index: Number(rest[0]) }
  return kind === 'person' ? { kind, id: rest.join(' ') } : null
}

/** Null = nobody and nothing to show, so no map is loaded. */
export function tripScene(trip: TripOnMap, options: { focus: TripFocus | null; times: number; hot: string | null }): MapScene | null {
  const you = trip.members.find((member) => member.isYou)?.position ?? null
  // The device knows best. Without it, what the others see of this person: they may share from their phone.
  const me: Coordinates | null = trip.here ?? (you && { lat: you.lat, lng: you.lng })
  const people = trip.members.flatMap(({ id, displayName, isYou, position }) => (position && !isYou ? [{ id: personPin(id), name: displayName, lat: position.lat, lng: position.lng }] : []))
  const pins: ScenePin[] = trip.stops.map(({ stop, index, number, state, shown }) => ({
    id: stopPin(index),
    label: String(number),
    name: stop.name,
    status: state === 'later' ? `Stop ${number}` : `Stop ${number}, ${state}`,
    rank: shown ? 'open' : state === 'done' ? 'other' : 'picked',
    picked: shown || state !== 'done',
    closed: false,
    lat: stop.lat,
    lng: stop.lng,
  }))
  if (pins.length + people.length === 0 && me === null) return null

  const near = (at: Coordinates) => pins.length === 0 || pins.some((pin) => distanceMeters(pin, at) <= NEARBY_METERS)
  const everybody = [...people, ...(me ? [me] : [])]
  const all = [...pins, ...everybody.filter(near)]
  const { focus } = options

  function inView(): Coordinates[] {
    switch (focus?.kind) {
      case 'everyone': return everybody
      case 'person': {
        const one = people.find((person) => person.id === personPin(focus.id)) ?? (trip.members.some((m) => m.isYou && m.id === focus.id) ? me : null)
        return one ? [one] : all
      }
      case 'stop': {
        const stop = pins[focus.index]
        return stop ? [stop, ...(me && near(me) ? [me] : [])] : all
      }
      default: return all
    }
  }

  return {
    ...EMPTY_SCENE,
    // Not where people are: they move all the time, and the map does not run after them.
    step: ['trip', trip.code, trip.setAt, me === null ? '' : 'me', pins.length === 0 ? people.length : ''].join(' '),
    fit: inView(),
    // The same person once more is a reason to look again: they have moved on since.
    focus: focus === null ? null : `${focus.kind} ${focus.kind === 'stop' ? focus.index : focus.kind === 'person' ? focus.id : ''} ${options.times}`,
    hot: options.hot,
    pins,
    people,
    marks: me ? [{ label: 'You', at: me }] : [],
    path: trip.path,
    sketch: trip.straight,
  }
}
