import { describe, expect, it, vi } from 'vitest'
import { ApiError } from '~/lib/apiClient'
import { SEARCH_AREA_DEBOUNCE_MS, SHEET_HEIGHTS, createPlanner, isCoordinateLabel, type PlannerDeps, type Prefs } from '~/lib/planner'
import type {
  LocationSearchResponse, ReverseLocationResponse, TravelTimesRequest, TravelTimesResponse, VenueSearchRequest, VenueSearchResponse,
} from '~/types/api'
import { LISBON, makeHours, makeResponse, makeVenue } from '../fixtures'

function deferred<T>() {
  let resolve!: (value: T) => void
  let reject!: (reason?: unknown) => void
  const promise = new Promise<T>((res, rej) => {
    resolve = res
    reject = rej
  })
  return { promise, resolve, reject }
}

const flush = async () => {
  for (let i = 0; i < 5; i++) await Promise.resolve()
}

function setup(options: { position?: 'ok' | 'denied'; saved?: Partial<Prefs> | null; locale?: string } = {}) {
  const clock = { now: new Date(2026, 8, 20, 14, 20) }
  const saved: Prefs[] = []
  const api = {
    searchLocations: vi.fn(async (query: string): Promise<LocationSearchResponse> => ({ results: [{ ...LISBON, label: `${query} (found)` }] })),
    reverseLocation: vi.fn(async (): Promise<ReverseLocationResponse> => ({ location: LISBON })),
    context: vi.fn(async () => ({
      weather: { temperatureC: 22, temperatureF: 71.6, condition: 'Clear' },
      daylight: { sunrise: '07:21', sunset: '19:48', remainingMinutes: 328 },
      timeZone: 'Europe/Lisbon',
    })),
    searchVenues: vi.fn(async (_request: VenueSearchRequest): Promise<VenueSearchResponse> => makeResponse()),
    travelTimes: vi.fn(async (request: TravelTimesRequest): Promise<TravelTimesResponse> => ({
      mode: request.mode,
      source: 'google',
      results: request.destinations.map((d, i) => ({ id: d.id, minutes: request.mode === 'drive' ? 3 + i : 9 + i, distanceMeters: 700 + i * 100, estimated: false })),
    })),
  }
  const deps: PlannerDeps = {
    api,
    getPosition: vi.fn(async () => {
      if (options.position === 'denied') throw new Error('denied')
      return { lat: LISBON.lat, lng: LISBON.lng }
    }),
    now: () => clock.now,
    prefs: { load: () => options.saved ?? null, save: (p) => void saved.push(p) },
    locale: () => options.locale,
  }
  return { planner: createPlanner(deps), api, deps, clock, saved }
}

describe('location gate → locating → idle', () => {
  it('starts at the gate', () => {
    const { planner } = setup()
    expect(planner.needsLoc.value).toBe(true)
    expect(planner.hasLoc.value).toBe(false)
  })

  it('init tries the device quietly and lands in idle with a "device" location', async () => {
    const { planner, api } = setup()
    const pending = planner.init()
    expect(planner.locating.value).toBe(true)
    expect(planner.needsLoc.value).toBe(false) // the toast replaces the gate while locating
    await pending

    expect(planner.locating.value).toBe(false)
    expect(planner.loc.value).toEqual(LISBON)
    expect(planner.locSource.value).toBe('device')
    expect(planner.idle.value).toBe(true)
    expect(api.reverseLocation).toHaveBeenCalledWith({ lat: LISBON.lat, lng: LISBON.lng })
    expect(api.context).toHaveBeenCalledTimes(1)
  })

  it('a denied device on load shows the gate without nagging', async () => {
    const { planner } = setup({ position: 'denied' })
    await planner.init()
    expect(planner.needsLoc.value).toBe(true)
    expect(planner.notice.value).toBeNull()
  })

  it('an explicit "try again" that fails explains itself', async () => {
    const { planner } = setup({ position: 'denied' })
    await planner.useDevice()
    expect(planner.needsLoc.value).toBe(true)
    expect(planner.notice.value?.label).toBe('Location unavailable')
  })

  it('falls back to a coordinate label when reverse geocoding fails', async () => {
    const { planner, api } = setup()
    api.reverseLocation.mockRejectedValueOnce(new ApiError({ code: 'upstream_failed', status: 502, message: 'x' }))
    await planner.useDevice()
    expect(planner.loc.value?.label).toBe('38.7118, -9.1300')
    expect(planner.notice.value).toBeNull()
  })

  it('manual entry resolves through the API and is tagged "manual"', async () => {
    const { planner, api } = setup()
    planner.locText.value = '  Porto  '
    await planner.submitLocation()
    expect(api.searchLocations).toHaveBeenCalledWith('Porto')
    expect(planner.loc.value?.label).toBe('Porto (found)')
    expect(planner.locSource.value).toBe('manual')
    expect(planner.locText.value).toBe('')
    expect(planner.needsLoc.value).toBe(false)
  })

  it('ignores an empty location and surfaces a miss', async () => {
    const { planner, api } = setup()
    await planner.submitLocation('   ')
    expect(api.searchLocations).not.toHaveBeenCalled()

    api.searchLocations.mockRejectedValueOnce(new ApiError({ code: 'location_not_found', status: 404, message: 'x' }))
    await planner.submitLocation('Nowhereville')
    expect(planner.needsLoc.value).toBe(true)
    expect(planner.notice.value?.label).toBe('Not found')
    expect(planner.locBusy.value).toBe(false)
  })
})

describe('idle → thinking → results', () => {
  async function located() {
    const ctx = setup()
    await ctx.planner.init()
    return ctx
  }

  it('an empty prompt does nothing', async () => {
    const { planner, api } = await located()
    await planner.submitPrompt('   ')
    expect(api.searchVenues).not.toHaveBeenCalled()
    expect(planner.idle.value).toBe(true)
  })

  it('does nothing without a location', async () => {
    const { planner, api } = setup()
    await planner.submitPrompt('museums')
    expect(api.searchVenues).not.toHaveBeenCalled()
  })

  it('shows the agent steps while thinking, then the results', async () => {
    const { planner, api } = await located()
    const gate = deferred<VenueSearchResponse>()
    api.searchVenues.mockReturnValueOnce(gate.promise)

    const pending = planner.submitPrompt('Show me museums')
    expect(planner.thinking.value).toBe(true)
    expect(planner.idle.value).toBe(false)
    expect(planner.hasResults.value).toBe(false)
    expect(planner.steps.value.map((s) => s.text)).toEqual([
      'Understanding “Show me museums”',
      'Locating you · Lisbon',
      'Checking today’s hours across nearby venues',
    ])
    expect(planner.steps.value.map((s) => s.active)).toEqual([true, true, false])
    expect(planner.sheetHeight.value).toBe(SHEET_HEIGHTS.thinking)

    gate.resolve(makeResponse())
    await pending

    expect(planner.thinking.value).toBe(false)
    expect(planner.hasResults.value).toBe(true)
    expect(planner.steps.value).toEqual([])
    expect(planner.venues.value.map((v) => v.n2)).toEqual(['01', '02'])
    expect(planner.venues.value[0]).toMatchObject({ hoursText: '10:00–18:00', selected: false })
    expect(api.searchVenues).toHaveBeenCalledWith({
      location: { lat: LISBON.lat, lng: LISBON.lng, label: LISBON.label },
      localTime: '2026-09-20T14:20',
      radius: { value: 2, unit: 'km' },
      query: 'Show me museums',
    })
  })

  it('a chip submits its text immediately and fills the prompt', async () => {
    const { planner } = await located()
    await planner.submitPrompt('I want to bike today')
    expect(planner.prompt.value).toBe('I want to bike today')
    expect(planner.hasResults.value).toBe(true)
  })

  it('a failed search returns to idle with a notice', async () => {
    const { planner, api } = await located()
    api.searchVenues.mockRejectedValueOnce(new ApiError({ code: 'upstream_failed', status: 502, message: 'x' }))
    await planner.submitPrompt('museums')
    expect(planner.thinking.value).toBe(false)
    expect(planner.idle.value).toBe(true)
    expect(planner.notice.value?.label).toBe('Service unavailable')
    planner.dismissNotice()
    expect(planner.notice.value).toBeNull()
  })

  it('selection toggles, drives the sheet, and row + pin share it', async () => {
    const { planner } = await located()
    await planner.submitPrompt('museums')
    expect(planner.sheetHeight.value).toBe(SHEET_HEIGHTS.results)

    planner.select('v2')
    expect(planner.selected.value?.venue.id).toBe('v2')
    expect(planner.venues.value.map((v) => v.selected)).toEqual([false, true])
    expect(planner.sheetHeight.value).toBe(SHEET_HEIGHTS.selected)

    planner.toggleSheet()
    expect(planner.sheetHeight.value).toBe(SHEET_HEIGHTS.full)
    planner.select('v1') // selecting snaps the sheet back to half
    expect(planner.sheet.value).toBe('half')

    planner.select('v1')
    expect(planner.hasSel.value).toBe(false)
    expect(planner.sheetHeight.value).toBe(SHEET_HEIGHTS.results)
  })

  it('"New request" clears prompt and results but keeps the location', async () => {
    const { planner } = await located()
    await planner.submitPrompt('museums')
    planner.select('v1')
    planner.reset()
    expect(planner.prompt.value).toBe('')
    expect(planner.idle.value).toBe(true)
    expect(planner.hasSel.value).toBe(false)
    expect(planner.loc.value).toEqual(LISBON)
    expect(planner.sheetHeight.value).toBe(SHEET_HEIGHTS.idle)
  })

  it('the location pill returns to the gate and clears results', async () => {
    const { planner } = await located()
    await planner.submitPrompt('museums')
    planner.changeLocation()
    expect(planner.needsLoc.value).toBe(true)
    expect(planner.result.value).toBeNull()
    expect(planner.prompt.value).toBe('')
    expect(planner.context.value).toBeNull()
  })

  it('drops a response that arrives after the user moved on', async () => {
    const { planner, api } = await located()
    const slow = deferred<VenueSearchResponse>()
    api.searchVenues.mockReturnValueOnce(slow.promise)
    const pending = planner.submitPrompt('museums')
    planner.changeLocation()
    slow.resolve(makeResponse())
    await pending
    expect(planner.result.value).toBeNull()
    expect(planner.thinking.value).toBe(false)
    expect(planner.needsLoc.value).toBe(true)
  })
})

describe('time setter', () => {
  async function withResults() {
    const ctx = setup()
    await ctx.planner.init()
    await ctx.planner.submitPrompt('museums')
    ctx.api.searchVenues.mockClear()
    ctx.api.context.mockClear()
    return ctx
  }

  it('follows the device clock until overridden', async () => {
    const { planner, clock } = setup()
    expect(planner.clock.value).toBe('14:20')
    expect(planner.timeOverridden.value).toBe(false)
    clock.now = new Date(2026, 8, 20, 14, 21)
    await planner.tick()
    expect(planner.localTime.value).toBe('2026-09-20T14:21')
  })

  it('same-day override re-derives statuses locally — no request', async () => {
    const { planner, api } = await withResults()
    expect(planner.venues.value[0]?.status.statusText).toBe('Open until 18:00')

    await planner.setTime('2026-09-20T17:00')
    expect(planner.timeOverridden.value).toBe(true)
    expect(planner.venues.value[0]?.status).toMatchObject({ status: 'closing_soon', statusText: 'Closing soon · 18:00' })
    expect(planner.venues.value[1]?.status.statusText).toBe('Open until 20:00')
    expect(planner.nowX.value).toBeCloseTo(56.25)

    await planner.setTime('2026-09-20T09:00')
    expect(planner.venues.value[0]?.status.statusText).toBe('Opens 10:00')
    expect(api.searchVenues).not.toHaveBeenCalled()
  })

  it('an override is not moved by the ticking clock', async () => {
    const { planner, clock } = await withResults()
    await planner.setTime('2026-09-20T17:00')
    clock.now = new Date(2026, 8, 20, 15, 0)
    await planner.tick()
    expect(planner.localTime.value).toBe('2026-09-20T17:00')
  })

  it('a different date re-runs the search and refreshes the context', async () => {
    const { planner, api } = await withResults()
    await planner.setTime('2026-09-21T10:30')
    expect(api.searchVenues).toHaveBeenCalledTimes(1)
    expect(api.searchVenues).toHaveBeenCalledWith(expect.objectContaining({ localTime: '2026-09-21T10:30', query: 'museums' }))
    expect(api.context).toHaveBeenCalledTimes(1)
    expect(planner.hasResults.value).toBe(true)

    await planner.setTime('2026-09-21T16:00') // same (new) day again → local only
    expect(api.searchVenues).toHaveBeenCalledTimes(1)
  })

  it('"Now" returns to the device clock, re-searching only if the date differs', async () => {
    const { planner, api } = await withResults()
    await planner.setTime('2026-09-20T18:30')
    await planner.useNow()
    expect(planner.timeOverridden.value).toBe(false)
    expect(planner.clock.value).toBe('14:20')
    expect(api.searchVenues).not.toHaveBeenCalled()

    await planner.setTime('2026-09-25T18:30')
    api.searchVenues.mockClear()
    await planner.useNow()
    expect(api.searchVenues).toHaveBeenCalledWith(expect.objectContaining({ localTime: '2026-09-20T14:20' }))
  })

  it('midnight rolling over on the live clock re-runs the search', async () => {
    const { planner, api, clock } = await withResults()
    clock.now = new Date(2026, 8, 21, 0, 0)
    await planner.tick()
    expect(api.searchVenues).toHaveBeenCalledWith(expect.objectContaining({ localTime: '2026-09-21T00:00' }))
  })

  it('rejects malformed times', async () => {
    const { planner } = await withResults()
    await planner.setTime('tomorrow-ish')
    expect(planner.timeOverridden.value).toBe(false)
  })

  it('changing the date in idle does not search', async () => {
    const { planner, api } = setup()
    await planner.init()
    await planner.setTime('2026-10-01T09:00')
    expect(api.searchVenues).not.toHaveBeenCalled()
  })

  it('unknown hours stay unknown whatever the time', async () => {
    const { planner, api } = setup()
    await planner.init()
    api.searchVenues.mockResolvedValueOnce(makeResponse([makeVenue({ hours: makeHours({ status: 'unknown', statusText: 'Hours unavailable', today: [] }) })]))
    await planner.submitPrompt('parks')
    await planner.setTime('2026-09-20T03:00')
    expect(planner.venues.value[0]?.status.status).toBe('unknown')
  })
})

describe('radius', () => {
  it('defaults to 2 km and restores a saved preference (clamped)', async () => {
    expect(setup().planner.radius.value).toEqual({ value: 2, unit: 'km' })
    const { planner } = setup({ saved: { radius: { value: 900, unit: 'mi' } } })
    await planner.init()
    expect(planner.radius.value).toEqual({ value: 30, unit: 'mi' })
    expect(planner.radiusMeters.value).toBe(48280)
  })

  it('persists changes and only the radius', async () => {
    const { planner, saved } = setup()
    await planner.init()
    await planner.setRadius({ value: 5, unit: 'km' })
    expect(saved).toEqual([{ radius: { value: 5, unit: 'km' }, travelMode: 'walk' }])
  })

  it('does not search in idle, re-searches when results are showing', async () => {
    const { planner, api } = setup()
    await planner.init()
    await planner.setRadius({ value: 5, unit: 'km' })
    expect(api.searchVenues).not.toHaveBeenCalled()

    await planner.submitPrompt('museums')
    await planner.setRadius({ value: 1.5, unit: 'mi' })
    expect(api.searchVenues).toHaveBeenLastCalledWith(expect.objectContaining({ radius: { value: 1.5, unit: 'mi' }, query: 'museums' }))
    await flush()
    expect(planner.venues.value[0]?.dist).toBe('0.4 mi') // routed 700 m
  })

  it('slider: live preview, then release re-searches even though the state already holds the value', async () => {
    const { planner, api, saved } = setup()
    await planner.init()
    await planner.submitPrompt('museums')
    api.searchVenues.mockClear()

    planner.previewRadius({ value: 9, unit: 'km' })
    expect(planner.radiusMeters.value).toBe(9000) // the radar follows the thumb
    expect(api.searchVenues).not.toHaveBeenCalled()
    await planner.setRadius({ value: 9, unit: 'km' })
    expect(api.searchVenues).toHaveBeenCalledTimes(1)
    expect(saved.at(-1)?.radius).toEqual({ value: 9, unit: 'km' })

    await planner.setRadius({ value: 9, unit: 'km' }) // released again without moving
    planner.setUnits('imperial')
    await planner.setRadius({ ...planner.radius.value }) // same ground distance in miles
    expect(api.searchVenues).toHaveBeenCalledTimes(1)
  })

  it('ignores a no-op and clamps out-of-range values', async () => {
    const { planner, saved } = setup()
    await planner.setRadius({ value: 2, unit: 'km' })
    expect(saved).toEqual([])
    await planner.setRadius({ value: 0.01, unit: 'km' })
    expect(planner.radius.value).toEqual({ value: 0.5, unit: 'km' })
  })
})

describe('units (KM · MI)', () => {
  it('first run follows the browser region; a saved choice wins', async () => {
    for (const [locale, units] of [['en-US', 'imperial'], ['en-GB', 'imperial'], ['my-MM', 'imperial'], ['pt-PT', 'metric'], ['en', 'metric'], [undefined, 'metric']] as const) {
      const { planner } = setup({ locale })
      await planner.init()
      expect(planner.units.value).toBe(units)
    }
    const us = setup({ locale: 'en-US' })
    await us.planner.init()
    expect(us.planner.radius.value).toEqual({ value: 1.2, unit: 'mi' }) // the 2 km default, in miles
    expect(us.saved).toEqual([]) // a default is not a choice — nothing persisted yet

    const chosen = setup({ locale: 'en-US', saved: { radius: { value: 3, unit: 'km' } } })
    await chosen.planner.init()
    expect(chosen.planner.units.value).toBe('metric')
  })

  it('switching converts the radius to the nearest step, relabels everything, and does NOT search', async () => {
    const { planner, api, saved } = setup()
    await planner.init()
    await planner.submitPrompt('museums')
    await flush()
    api.searchVenues.mockClear()
    api.travelTimes.mockClear()

    planner.setUnits('imperial')
    expect(planner.radius.value).toEqual({ value: 1.2, unit: 'mi' })
    expect(planner.units.value).toBe('imperial')
    expect(planner.hasResults.value).toBe(true)
    expect(planner.venues.value[0]?.dist).toBe('0.4 mi')
    expect(api.searchVenues).not.toHaveBeenCalled()
    expect(api.travelTimes).not.toHaveBeenCalled()
    expect(saved.at(-1)).toEqual({ radius: { value: 1.2, unit: 'mi' }, travelMode: 'walk' })

    planner.setUnits('imperial') // no-op
    planner.setUnits('metric')
    expect(planner.radius.value).toEqual({ value: 1.9, unit: 'km' })
    expect(api.searchVenues).not.toHaveBeenCalled()
  })

  it('the next request still carries { value, unit }', async () => {
    const { planner, api } = setup()
    await planner.init()
    planner.setUnits('imperial')
    await planner.submitPrompt('museums')
    expect(api.searchVenues).toHaveBeenCalledWith(expect.objectContaining({ radius: { value: 1.2, unit: 'mi' } }))
  })
})

describe('radar = search area', () => {
  async function ready(withResults: boolean) {
    const ctx = setup()
    await ctx.planner.init()
    if (withResults) await ctx.planner.submitPrompt('museums')
    await flush()
    ctx.api.searchVenues.mockClear()
    ctx.api.context.mockClear()
    vi.useFakeTimers()
    return ctx
  }
  const elsewhere = { lat: LISBON.lat + 0.01, lng: LISBON.lng + 0.01 }

  it('starts centred on the user', async () => {
    const { planner } = await ready(false)
    expect(planner.center.value).toEqual(LISBON)
    expect(planner.areaMoved.value).toBe(false)
    vi.useRealTimers()
  })

  it('resize: live preview fetches nothing; the commit re-searches (debounced) only when results show', async () => {
    const { planner, api } = await ready(true)
    planner.previewRadius({ value: 3.04, unit: 'km' })
    planner.previewRadius({ value: 3.26, unit: 'km' })
    expect(planner.radius.value).toEqual({ value: 3.3, unit: 'km' }) // snapped to 0.1
    planner.previewRadius({ value: 7.3, unit: 'km' })
    expect(planner.radius.value).toEqual({ value: 7.5, unit: 'km' }) // 0.5 steps from 5 up
    planner.previewRadius({ value: 400, unit: 'km' })
    expect(planner.radius.value.value).toBe(50)
    expect(api.searchVenues).not.toHaveBeenCalled()

    planner.previewRadius({ value: 4, unit: 'km' })
    planner.commitSearchArea()
    await vi.advanceTimersByTimeAsync(SEARCH_AREA_DEBOUNCE_MS - 1)
    expect(api.searchVenues).not.toHaveBeenCalled()
    await vi.advanceTimersByTimeAsync(1)
    expect(api.searchVenues).toHaveBeenCalledTimes(1)
    expect(api.searchVenues).toHaveBeenCalledWith(expect.objectContaining({ radius: { value: 4, unit: 'km' }, query: 'museums' }))
    vi.useRealTimers()
  })

  it('resize while idle: no search, just the context for the area', async () => {
    const { planner, api, saved } = await ready(false)
    planner.previewRadius({ value: 6, unit: 'km' })
    planner.commitSearchArea()
    await vi.advanceTimersByTimeAsync(SEARCH_AREA_DEBOUNCE_MS)
    expect(api.searchVenues).not.toHaveBeenCalled()
    expect(api.context).toHaveBeenCalledTimes(1)
    expect(saved.at(-1)?.radius).toEqual({ value: 6, unit: 'km' })
    vi.useRealTimers()
  })

  it('rapid commits collapse into one request', async () => {
    const { planner, api } = await ready(true)
    for (const value of [3, 3.1, 3.2]) {
      planner.previewRadius({ value, unit: 'km' })
      planner.commitSearchArea()
      await vi.advanceTimersByTimeAsync(100)
    }
    await vi.advanceTimersByTimeAsync(SEARCH_AREA_DEBOUNCE_MS)
    expect(api.searchVenues).toHaveBeenCalledTimes(1)
    vi.useRealTimers()
  })

  it('move: searches around the radar centre and sends the user as origin', async () => {
    const { planner, api } = await ready(true)
    planner.previewSearchCenter(elsewhere)
    expect(planner.areaMoved.value).toBe(true)
    expect(planner.center.value).toEqual(elsewhere)
    expect(planner.loc.value).toEqual(LISBON) // the user pin stays put
    planner.commitSearchArea()
    await vi.advanceTimersByTimeAsync(SEARCH_AREA_DEBOUNCE_MS)

    const request = api.searchVenues.mock.calls[0]![0]
    expect(request.location).toEqual(elsewhere)
    expect(request.origin).toEqual({ lat: LISBON.lat, lng: LISBON.lng })
    vi.useRealTimers()
  })

  it('move while idle refreshes the context for the new centre', async () => {
    const { planner, api } = await ready(false)
    planner.previewSearchCenter(elsewhere)
    planner.commitSearchArea()
    await vi.advanceTimersByTimeAsync(SEARCH_AREA_DEBOUNCE_MS)
    expect(api.context).toHaveBeenCalledWith(elsewhere, '2026-09-20T14:20')
    expect(api.searchVenues).not.toHaveBeenCalled()
    vi.useRealTimers()
  })

  it('a nudge under 25 m does not count as moved — no origin', async () => {
    const { planner, api } = await ready(true)
    planner.previewSearchCenter({ lat: LISBON.lat + 0.0001, lng: LISBON.lng }) // ≈ 11 m
    expect(planner.areaMoved.value).toBe(false)
    planner.commitSearchArea()
    expect(planner.searchCenter.value).toBeNull()
    await vi.advanceTimersByTimeAsync(SEARCH_AREA_DEBOUNCE_MS)
    expect(api.searchVenues.mock.calls[0]![0]).not.toHaveProperty('origin')
    vi.useRealTimers()
  })

  it('re-centre snaps the area back to the user and clears origin', async () => {
    const { planner, api } = await ready(true)
    planner.previewSearchCenter(elsewhere)
    planner.commitSearchArea()
    await vi.advanceTimersByTimeAsync(SEARCH_AREA_DEBOUNCE_MS)
    api.searchVenues.mockClear()

    planner.recenterSearchArea()
    expect(planner.areaMoved.value).toBe(false)
    expect(planner.center.value).toEqual(LISBON)
    await vi.advanceTimersByTimeAsync(SEARCH_AREA_DEBOUNCE_MS)
    const request = api.searchVenues.mock.calls[0]![0]
    expect(request).not.toHaveProperty('origin')
    expect(request.location).toEqual({ lat: LISBON.lat, lng: LISBON.lng, label: LISBON.label })

    api.searchVenues.mockClear()
    planner.recenterSearchArea() // already centred → nothing
    await vi.advanceTimersByTimeAsync(SEARCH_AREA_DEBOUNCE_MS)
    expect(api.searchVenues).not.toHaveBeenCalled()
    vi.useRealTimers()
  })

  it('a stale response from before the drag is ignored', async () => {
    const { planner, api } = await ready(true)
    const slow = deferred<VenueSearchResponse>()
    api.searchVenues.mockReturnValueOnce(slow.promise)
    planner.previewRadius({ value: 3, unit: 'km' })
    planner.commitSearchArea()
    await vi.advanceTimersByTimeAsync(SEARCH_AREA_DEBOUNCE_MS)

    planner.previewRadius({ value: 8, unit: 'km' })
    planner.commitSearchArea()
    await vi.advanceTimersByTimeAsync(SEARCH_AREA_DEBOUNCE_MS)
    slow.resolve(makeResponse([makeVenue({ id: 'stale' })]))
    await flush()
    expect(planner.venues.value.map((v) => v.venue.id)).toEqual(['v1', 'v2'])
    vi.useRealTimers()
  })

  it('a new location or "Change" puts the radar back on the user', async () => {
    const { planner } = await ready(false)
    vi.useRealTimers()
    planner.previewSearchCenter(elsewhere)
    await planner.submitLocation('Porto')
    expect(planner.searchCenter.value).toBeNull()
    planner.previewSearchCenter(elsewhere)
    planner.changeLocation()
    expect(planner.searchCenter.value).toBeNull()
  })
})

describe('travel mode (WALK · DRIVE)', () => {
  async function searched(options: Parameters<typeof setup>[0] = {}) {
    const ctx = setup(options)
    await ctx.planner.init()
    await ctx.planner.submitPrompt('museums')
    return ctx
  }

  it('defaults to walk, restores a saved mode', async () => {
    expect(setup().planner.travelMode.value).toBe('walk')
    const { planner } = setup({ saved: { travelMode: 'drive' } })
    await planner.init()
    expect(planner.travelMode.value).toBe('drive')
  })

  it('after a search: straight-line "≈" first, then routed minutes and distance from the USER', async () => {
    const { planner, api } = setup()
    await planner.init()
    const routes = deferred<TravelTimesResponse>()
    api.travelTimes.mockReturnValueOnce(routes.promise)
    await planner.submitPrompt('museums')
    expect(planner.venues.value.map((v) => v.travel)).toEqual(['≈ 6 min', '≈ 6 min'])
    expect(planner.venues.value[0]?.dist).toBe('450 m')
    routes.resolve({
      mode: 'walk', source: 'google',
      results: [{ id: 'v1', minutes: 9, distanceMeters: 700, estimated: false }, { id: 'v2', minutes: 10, distanceMeters: 800, estimated: false }],
    })
    await flush()
    expect(api.travelTimes).toHaveBeenCalledWith({
      origin: { lat: LISBON.lat, lng: LISBON.lng },
      mode: 'walk',
      destinations: [{ id: 'v1', lat: 38.7139, lng: -9.1334 }, { id: 'v2', lat: 38.7139, lng: -9.1334 }],
    })
    expect(planner.venues.value.map((v) => v.travel)).toEqual(['9 min', '10 min'])
    expect(planner.venues.value.map((v) => v.dist)).toEqual(['700 m', '800 m'])
  })

  it('origin stays the user even when the search area is moved', async () => {
    const { planner, api } = await searched()
    await flush()
    api.travelTimes.mockClear()
    planner.previewSearchCenter({ lat: LISBON.lat + 0.02, lng: LISBON.lng })
    await planner.refreshTravelTimes()
    expect(api.travelTimes.mock.calls[0]![0].origin).toEqual({ lat: LISBON.lat, lng: LISBON.lng })
  })

  it('toggling re-times without re-running the search; drive shows "…" until it answers', async () => {
    const { planner, api, saved } = await searched()
    await flush()
    api.searchVenues.mockClear()
    const gate = deferred<TravelTimesResponse>()
    api.travelTimes.mockReturnValueOnce(gate.promise)

    const pending = planner.setTravelMode('drive')
    expect(planner.venues.value.map((v) => v.travel)).toEqual(['…', '…'])
    expect(planner.venues.value[0]?.dist).toBe('450 m') // straight-line again meanwhile
    expect(planner.venues.value[0]?.directionsUrl).toContain('travelmode=driving')
    gate.resolve({ mode: 'drive', source: 'google', results: [{ id: 'v1', minutes: 4, distanceMeters: 2890, estimated: false }, { id: 'v2', minutes: 12, distanceMeters: 5100, estimated: true }] })
    await pending

    expect(planner.venues.value.map((v) => v.travel)).toEqual(['4 min', '≈ 12 min'])
    expect(planner.venues.value[0]?.dist).toBe('2.9 km')
    expect(api.searchVenues).not.toHaveBeenCalled()
    expect(saved.at(-1)?.travelMode).toBe('drive')

    api.travelTimes.mockClear()
    await planner.setTravelMode('drive') // no-op
    expect(api.travelTimes).not.toHaveBeenCalled()
  })

  it('ignores a stale answer for the mode the user already left', async () => {
    const { planner, api } = await searched()
    await flush()
    const slowDrive = deferred<TravelTimesResponse>()
    api.travelTimes.mockReturnValueOnce(slowDrive.promise)
    const first = planner.setTravelMode('drive')
    await planner.setTravelMode('walk')
    slowDrive.resolve({ mode: 'drive', source: 'google', results: [{ id: 'v1', minutes: 1, distanceMeters: 1, estimated: false }] })
    await first
    expect(planner.travelMode.value).toBe('walk')
    expect(planner.venues.value[0]?.travel).toBe('9 min')
  })

  it('on error the fallback stays, quietly', async () => {
    const { planner, api } = await searched()
    await flush()
    api.travelTimes.mockRejectedValueOnce(new ApiError({ code: 'upstream_failed', status: 502, message: 'x' }))
    await planner.setTravelMode('drive')
    expect(planner.venues.value[0]?.travel).toBe('…')
    expect(planner.notice.value).toBeNull()

    api.travelTimes.mockRejectedValueOnce(new ApiError({ code: 'rate_limited', status: 429, message: 'x' }))
    await planner.setTravelMode('walk')
    expect(planner.venues.value[0]?.travel).toBe('≈ 6 min')
    expect(planner.notice.value).toBeNull()
  })

  it('no venues → no request; a new result set is re-timed', async () => {
    const { planner, api } = setup()
    await planner.init()
    api.searchVenues.mockResolvedValueOnce(makeResponse([]))
    await planner.submitPrompt('unicorns')
    await flush()
    expect(api.travelTimes).not.toHaveBeenCalled()
    await planner.submitPrompt('museums')
    await flush()
    expect(api.travelTimes).toHaveBeenCalledTimes(1)
  })
})

describe('naming the location', () => {
  it('recognises the coordinate fallback label', () => {
    expect(isCoordinateLabel('42.2076, -83.3608')).toBe(true)
    expect(isCoordinateLabel('-9.13,38.7')).toBe(true)
    expect(isCoordinateLabel('')).toBe(true)
    expect(isCoordinateLabel('Alfama · Lisbon')).toBe(false)
    expect(isCoordinateLabel('1600 Pennsylvania Ave, 20500')).toBe(false)
  })

  it('named device fix: pill shows the name, the sheet the nearest town', async () => {
    const { planner } = setup()
    await planner.init()
    expect(planner.locNamed.value).toBe(true)
    expect(planner.loc.value?.city).toBe('Lisbon')
    expect(planner.placeName.value).toBe('Lisbon')
  })

  it('unnamed device fix: coordinates up top, "Current location" below — never raw coordinates', async () => {
    const { planner, api } = setup()
    api.reverseLocation.mockResolvedValueOnce({ location: { label: '42.2076, -83.3608', city: null, lat: 42.2076, lng: -83.3608 } })
    await planner.init()
    expect(planner.locNamed.value).toBe(false)
    expect(planner.placeName.value).toBe('Current location')

    const gate = deferred<VenueSearchResponse>()
    api.searchVenues.mockReturnValueOnce(gate.promise)
    const pending = planner.submitPrompt('museums')
    expect(planner.steps.value[1]?.text).toBe('Locating you · Current location')
    gate.resolve(makeResponse())
    await pending
  })

  it('device fix with a town but no label still names the town', async () => {
    const { planner, api } = setup()
    api.reverseLocation.mockResolvedValueOnce({ location: { label: '42.2076, -83.3608', city: 'Romulus', lat: 42.2076, lng: -83.3608 } })
    await planner.init()
    expect(planner.placeName.value).toBe('Romulus')
  })

  it('manual: what the user picked, then its town, then what they typed', async () => {
    const { planner, api } = setup()
    api.searchLocations.mockResolvedValueOnce({ results: [{ label: 'Ribeira · Porto', city: 'Porto', lat: 41.14, lng: -8.61 }] })
    await planner.submitLocation('porto ribeira')
    expect(planner.placeName.value).toBe('Ribeira · Porto')

    api.searchLocations.mockResolvedValueOnce({ results: [{ label: '41.1400, -8.6100', city: 'Porto', lat: 41.14, lng: -8.61 }] })
    await planner.submitLocation('porto')
    expect(planner.placeName.value).toBe('Porto')

    api.searchLocations.mockResolvedValueOnce({ results: [{ label: '41.1400, -8.6100', city: null, lat: 41.14, lng: -8.61 }] })
    await planner.submitLocation('my hotel')
    expect(planner.placeName.value).toBe('my hotel')
    expect(planner.locNamed.value).toBe(false)
  })
})
