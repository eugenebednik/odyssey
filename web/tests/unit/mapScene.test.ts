import { describe, expect, it } from 'vitest'
import type { PlaceRow, StopRow } from '~/lib/planner'
import { around, plannerScene, type ScenePlanner } from '~/lib/mapScene'
import { distanceMeters } from '~/lib/radar'
import { answerPlan, ART, DATE, DESIGN, MARITIME, MARKET, NEW_YORK_ZONE, SOHO } from '../fixtures'

const row = (venue: typeof ART, number: number, more: Partial<PlaceRow> = {}) =>
  ({ venue, number, statusText: 'Open until 6 PM', picked: false, canAdd: true, open: false, ...more }) as PlaceRow

/** What the map reads of the planner, with a list on screen. */
const planner = (more: Partial<ScenePlanner> = {}): ScenePlanner => ({
  place: SOHO, placeSource: 'device', here: null, screen: 'pick', reach: { mode: 'walk', minutes: 30 }, current: { id: 3, state: 'ok' } as ScenePlanner['current'],
  searching: false, rows: [row(ART, 1), row(DESIGN, 2)], earlierRows: [], openVenueId: null, editStopId: null, day: null, dayWork: 'none', draft: null, dayChanged: false,
  stopRows: [], path: null, mapPoints: [SOHO, ART.location, DESIGN.location], ...more,
})
const sceneOf = (more: Partial<ScenePlanner> = {}, options = {}) => plannerScene(planner(more), { hot: null, phone: false, ...options })!

describe('what is on the map', () => {
  it('is nothing before there is a place, and nothing while one is asked for', () => {
    expect(plannerScene(planner({ place: null }), { hot: null, phone: true })).toBeNull()
    expect(plannerScene(planner({ screen: 'where' }), { hot: null, phone: true })).toBeNull()
  })

  it('has the numbers of the list, and a tick for a place picked from another', () => {
    const scene = sceneOf({ earlierRows: [row(MARKET, 1, { picked: true })] })
    expect(scene.pins.map((pin) => [pin.label, pin.name, pin.rank])).toEqual([['1', ART.name, 'other'], ['2', DESIGN.name, 'other'], ['✓', MARKET.name, 'picked']])
  })

  it('has in view all that is picked, also from another list', () => {
    const { fit } = sceneOf({ earlierRows: [row(MARITIME, 1, { picked: true })] })
    expect(fit).toEqual([SOHO, ART.location, DESIGN.location, MARITIME.location])
  })

  it('an open place is the one to look at, with a sketch of the way there', () => {
    const scene = sceneOf({ rows: [row(ART, 1, { open: true }), row(DESIGN, 2)], openVenueId: ART.id })
    expect(scene).toMatchObject({ focus: ART.id, sketch: true, path: [SOHO, ART.location] })
    expect(scene.fit).toHaveLength(2)
    expect(scene.pins[0]!.rank).toBe('open')
  })

  it('a place that cannot be added is grey', () => {
    expect(sceneOf({ rows: [row(ART, 1, { canAdd: false })] }).pins[0]).toMatchObject({ closed: true, rank: 'closed' })
  })

  it('"You" is where the device is, "Start" is a place that was typed', () => {
    expect(sceneOf().marks[0]!.label).toBe('You')
    expect(sceneOf({ placeSource: 'typed' }).marks[0]!.label).toBe('Start')
  })

  it('while something is looked for, all of the area is in view and the radar turns', () => {
    const scene = sceneOf({ searching: true })
    expect(scene.searching).toBe(true)
    expect(scene.fit).toEqual(around(SOHO, scene.ring!.meters))
  })

  it('is fitted anew for a new list, not for a place that closes or is pointed at', () => {
    const before = sceneOf().step
    expect(sceneOf({ rows: [row(ART, 1, { canAdd: false }), row(DESIGN, 2)] }, { hot: ART.id }).step).toBe(before)
    expect(sceneOf({ current: { id: 4, state: 'ok' } as ScenePlanner['current'] }).step).not.toBe(before)
  })
})

describe('the day on the map', () => {
  const response = answerPlan({
    origin: SOHO, localTime: `${DATE}T12:40`, mode: 'walk', stops: [ART, DESIGN].map(({ id, name, kind, location, hours }) => ({ id, name, kind, ...location, hours })),
  })
  const day = (more: Partial<ScenePlanner> = {}) => sceneOf({
    screen: 'day', day: { response, place: SOHO, dwell: {}, own: false, asked: `${DATE}T12:40`, started: false, basis: { place: SOHO, when: { kind: 'now' }, mode: 'walk', ids: [ART.id, DESIGN.id], zone: NEW_YORK_ZONE } }, stopRows: response.stops.map((stop, i) => ({ stop, number: i + 1 }) as StopRow),
    path: [SOHO, ART.location, DESIGN.location, SOHO], ...more,
  }, { hot: DESIGN.id })

  it('has the numbers of the stops, and lights up the one that is pointed at in the list', () => {
    const scene = day()
    expect(scene.pins.map((pin) => [pin.label, pin.name])).toEqual([['1', ART.name], ['2', DESIGN.name]])
    expect(scene.hot).toBe(DESIGN.id)
  })

  it('is dashed while what is drawn is not what was asked for', () => {
    expect(day().sketch).toBe(false)
    expect(day({ dayWork: 'making' }).sketch).toBe(true)
    expect(day({ dayChanged: true }).sketch).toBe(true)
  })
})

it('the box around a circle touches it on all sides', () => {
  const [low, high] = around(SOHO, 1000)
  expect(distanceMeters({ lat: low!.lat, lng: SOHO.lng }, SOHO)).toBeCloseTo(1000, -1)
  expect(distanceMeters({ lat: SOHO.lat, lng: high!.lng }, SOHO)).toBeCloseTo(1000, -1)
})
