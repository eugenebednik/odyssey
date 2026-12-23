import { describe, expect, it } from 'vitest'
import { personPin, pinned, stopPin, tripScene, type TripOnMap } from '~/lib/tripScene'
import { at, HOST, planOf, SAM, STOPS } from '../components/tripPage'

const HERE = { lat: 40.7233, lng: -74 }
const PARIS = { lat: 48.85, lng: 2.35 }
const map = (overrides: Partial<TripOnMap> = {}): TripOnMap => ({
  code: 'K7M2PQ4T', members: [HOST, SAM], plan: planOf().plan, setAt: '2026-12-23T17:00:00Z', cardIndex: 1, here: null, path: null, straight: false,
  stops: STOPS.map((stop, index) => ({ stop, index, number: index + 1, time: null, state: (['done', 'next', 'later'] as const)[index]!, shown: index === 1 })), ...overrides,
})
const scene = (overrides: Partial<TripOnMap> = {}, options: Partial<Parameters<typeof tripScene>[1]> = {}) => tripScene(map(overrides), { focus: null, times: 0, hot: null, ...options })!

describe('the map of a group trip', () => {
  it('shows the stops with their numbers, and says which are over', () => {
    expect(scene().pins.map((pin) => [pin.id, pin.label, pin.status, pin.rank])).toEqual([[stopPin(0), '1', 'Stop 1, done', 'other'], [stopPin(1), '2', 'Stop 2, next', 'open'], [stopPin(2), '3', 'Stop 3', 'picked']])
  })

  it('shows whoever is on the map, and this person as "You"', () => {
    const shown = scene({ members: [{ ...HOST, position: at(40.72, -74.01) }, { ...SAM, position: at(40.73, -73.99) }] })
    expect(shown.people).toEqual([{ id: personPin(HOST.id), name: 'Ana', lat: 40.72, lng: -74.01 }])
    expect(shown.marks).toEqual([{ label: 'You', at: { lat: 40.73, lng: -73.99 } }])
    // What the device says is newer than what the others see.
    expect(scene({ here: HERE, members: [HOST, { ...SAM, position: at(40.73, -73.99) }] }).marks[0]!.at).toEqual(HERE)
  })

  it('is no map while there is nothing to show', () => {
    expect(tripScene(map({ stops: [], plan: null }), { focus: null, times: 0, hot: null })).toBeNull()
  })

  // Somebody who is still at home would make it a map of the world.
  it('starts with the stops and whoever is near them; "Show everyone" shows everyone', () => {
    const far = { here: HERE, members: [{ ...HOST, position: at(PARIS.lat, PARIS.lng) }, SAM] }
    expect(scene(far).fit).not.toContainEqual(expect.objectContaining(PARIS))
    expect(scene(far).fit).toContainEqual(HERE)
    expect(scene(far, { focus: { kind: 'everyone' } }).fit).toEqual([expect.objectContaining(PARIS), HERE])
    expect(scene(far, { focus: { kind: 'person', id: HOST.id } }).fit).toEqual([expect.objectContaining(PARIS)])
  })

  it('stays where it is while people move, and looks again when it is asked to once more', () => {
    const before = scene({ here: HERE, members: [{ ...HOST, position: at(40.72, -74.01) }, SAM] })
    const after = scene({ here: { lat: 40.7236, lng: -74.0003 }, members: [{ ...HOST, position: at(40.721, -74.011) }, SAM] })
    expect(after.step).toBe(before.step)
    const once = scene({}, { focus: { kind: 'person', id: HOST.id }, times: 1 })
    const twice = scene({}, { focus: { kind: 'person', id: HOST.id }, times: 2 })
    expect(twice.focus).not.toBe(once.focus)
    expect(scene({ setAt: '2026-12-23T18:00:00Z' }).step).not.toBe(scene().step)
  })

  it('tells from a pin what was pressed', () => {
    expect(pinned(stopPin(2))).toEqual({ kind: 'stop', index: 2 })
    expect(pinned(personPin('member-ana'))).toEqual({ kind: 'person', id: 'member-ana' })
    expect(pinned('venue-1')).toBeNull()
  })
})
