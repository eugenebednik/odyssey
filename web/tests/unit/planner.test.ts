import { describe, expect, it, vi } from 'vitest'
import { ApiError } from '~/lib/apiClient'
import { MAX_STOPS, SEARCH_AREA_DEBOUNCE_MS, SHEET_HEIGHTS, createPlanner, isCoordinateLabel, type PlannerDeps, type Prefs } from '~/lib/planner'
import type {
  LocationSearchResponse, PlanPdfRequest, PlanRequest, PlanResponse, ReverseLocationResponse, TravelTimesRequest, TravelTimesResponse, VenueSearchRequest, VenueSearchResponse,
} from '~/types/api'
import { BUNDLED_LEGAL } from '~/lib/legalBundle'
import { LISBON, makeHours, makePlan, makeResponse, makeVenue } from '../fixtures'

const LIVE_LEGAL = { ...BUNDLED_LEGAL, year: 2031, copyright: '© 2031 Fresh from the API.' }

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
  const files: { blob: Blob; filename: string }[] = []
  const fixes: ((c: { lat: number, lng: number }) => void)[] = []
  const errors: ((e: unknown) => void)[] = []
  const stopFix = vi.fn()
  const api = {
    searchLocations: vi.fn(async (query: string): Promise<LocationSearchResponse> => ({ results: [{ ...LISBON, label: `${query} (found)` }] })),
    reverseLocation: vi.fn(async (): Promise<ReverseLocationResponse> => ({ location: LISBON })),
    context: vi.fn(async () => ({
      weather: { temperatureC: 22, temperatureF: 71.6, condition: 'Clear' },
      daylight: { sunrise: '07:21', sunset: '19:48', remainingMinutes: 328 },
      timeZone: 'Europe/Lisbon',
    })),
    searchVenues: vi.fn(async (_request: VenueSearchRequest): Promise<VenueSearchResponse> => makeResponse()),
    planDay: vi.fn(async (request: PlanRequest): Promise<PlanResponse> => makePlan({ mode: request.mode })),
    planPdf: vi.fn(async (_request: PlanPdfRequest) => ({ blob: new Blob(['%PDF']), filename: 'odyssey-day-plan-2026-09-20.pdf' as string | null })),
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
    legal: { cached: () => ({ content: BUNDLED_LEGAL, source: 'bundle' as const }), refresh: async () => ({ content: LIVE_LEGAL, source: 'network' as const }) },
    saveFile: (blob, filename) => void files.push({ blob, filename }),
    watchPosition: (onFix, onError) => {
      fixes.push(onFix)
      errors.push(onError)
      return stopFix
    },
  }
  return { planner: createPlanner(deps), api, deps, clock, saved, files, stopFix,
    fix: (c: { lat: number, lng: number }) => fixes.forEach((f) => f(c)),
    failFix: (e: unknown) => errors.forEach((f) => f(e)) }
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

  // A browser that has said no for this site answers at once with code 1. The fix is in the
  // browser's settings, not in trying again, so that is what the message says.
  it('tells a refusal apart from a device that just could not find itself', async () => {
    const refused = setup()
    vi.mocked(refused.deps.getPosition).mockRejectedValueOnce(Object.assign(new Error('denied'), { code: 1 }))
    await refused.planner.useDevice()
    expect(refused.planner.notice.value?.label).toBe('Location not allowed')
    expect(refused.planner.notice.value?.message).toContain('browser’s settings')

    const lost = setup({ position: 'denied' })
    await lost.planner.useDevice()
    expect(lost.planner.notice.value?.message).toContain('Type where you are')
  })

  // The wait can be twelve seconds, behind the browser's own prompt. "Type a place instead"
  // gives up on it, and a fix that turns up afterwards is not allowed to undo that.
  it('can stop waiting for the device, and ignores a fix that arrives afterwards', async () => {
    const { planner, deps } = setup()
    const fix = deferred<{ lat: number, lng: number }>()
    vi.mocked(deps.getPosition).mockReturnValueOnce(fix.promise)
    const pending = planner.useDevice()
    expect(planner.locating.value).toBe(true)

    planner.stopLocating()
    expect(planner.locating.value).toBe(false)
    expect(planner.needsLoc.value).toBe(true) // back at the gate, typing

    fix.resolve({ lat: LISBON.lat, lng: LISBON.lng })
    await pending
    await flush()
    expect(planner.hasLoc.value).toBe(false)
    expect(planner.locating.value).toBe(false)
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

  // The desktop "Clear" used to be "New request" under a smaller name and wiped the plan too.
  it('clearPrompt clears the words and nothing else', async () => {
    const { planner } = await located()
    await planner.submitPrompt('museums')
    planner.togglePick('v1')
    planner.clearPrompt()
    expect(planner.prompt.value).toBe('')
    expect(planner.result.value).not.toBeNull()
    expect(planner.pickedCount.value).toBe(1)
  })

  // A trip, an invite or somebody else's plan is taller than the idle sheet. The sheet can be
  // pulled up while idle, and a new request puts it back.
  it('the idle sheet can be expanded, and reset folds it back', async () => {
    const { planner } = await located()
    expect(planner.sheetHeight.value).toBe(SHEET_HEIGHTS.idle)
    planner.setSheet('full')
    expect(planner.sheetHeight.value).toBe(SHEET_HEIGHTS.full)
    planner.reset()
    expect(planner.sheetHeight.value).toBe(SHEET_HEIGHTS.idle)
  })

  it('the location pill opens the change dialog and resets NOTHING', async () => {
    const { planner } = await located()
    await planner.submitPrompt('museums')
    planner.select('v1')
    planner.togglePick('v1')
    planner.changeLocation()
    expect(planner.locDialog.value).toBe(true)
    expect(planner.needsLoc.value).toBe(false) // not the first-run gate
    expect(planner.loc.value).toEqual(LISBON)
    expect(planner.hasResults.value).toBe(true)
    expect(planner.prompt.value).toBe('museums')
    expect(planner.selectedId.value).toBe('v1')
    expect(planner.pickedIds.value).toEqual(['v1'])
    expect(planner.context.value).not.toBeNull()
  })

  it('drops a response that arrives after the user moved on', async () => {
    const { planner, api } = await located()
    const slow = deferred<VenueSearchResponse>()
    api.searchVenues.mockReturnValueOnce(slow.promise)
    const pending = planner.submitPrompt('museums')
    planner.reset()
    slow.resolve(makeResponse())
    await pending
    expect(planner.result.value).toBeNull()
    expect(planner.thinking.value).toBe(false)
    expect(planner.idle.value).toBe(true)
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
    expect(planner.radius.value).toEqual({ value: 100, unit: 'mi' })
    expect(planner.radiusMeters.value).toBe(160934)
  })

  it('persists changes and only the radius', async () => {
    const { planner, saved } = setup()
    await planner.init()
    await planner.setRadius({ value: 5, unit: 'km' })
    expect(saved).toEqual([{ radius: { value: 5, unit: 'km' }, travelMode: 'walk', timeFormat: '24h', temperatureUnit: 'c' }])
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
    expect(saved.at(-1)).toMatchObject({ radius: { value: 1.2, unit: 'mi' }, travelMode: 'walk' })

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
    expect(planner.radius.value.value).toBe(160)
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
    planner.changeLocation() // just the dialog: the radar stays where the user dragged it
    expect(planner.searchCenter.value).toEqual(elsewhere)
    planner.cancelLocationDialog()
    expect(planner.searchCenter.value).toEqual(elsewhere)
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

describe('plan my day — picking', () => {
  const many = () => makeResponse(Array.from({ length: 10 }, (_, i) => makeVenue({ id: `p${i}`, name: `Place ${i}` })))

  async function withResults(response = makeResponse()) {
    const ctx = setup()
    await ctx.planner.init()
    ctx.api.searchVenues.mockResolvedValueOnce(response)
    await ctx.planner.submitPrompt('museums')
    await flush()
    return ctx
  }

  it('ticking is separate from focusing a row', async () => {
    const { planner } = await withResults()
    planner.togglePick('v1')
    expect(planner.pickedIds.value).toEqual(['v1'])
    expect(planner.selectedId.value).toBeNull() // no detail card
    expect(planner.venues.value.map((v) => v.picked)).toEqual([true, false])

    planner.select('v2')
    expect(planner.pickedIds.value).toEqual(['v1']) // focusing does not tick
    planner.togglePick('v1')
    expect(planner.pickedIds.value).toEqual([])
    planner.togglePick('nope') // not a result
    expect(planner.pickedIds.value).toEqual([])
  })

  it(`at most ${MAX_STOPS}: the remaining boxes disable, un-ticking frees one`, async () => {
    const { planner } = await withResults(many())
    for (let i = 0; i < 10; i++) planner.togglePick(`p${i}`)
    expect(planner.pickedCount.value).toBe(8)
    expect(planner.canPickMore.value).toBe(false)
    expect(planner.venues.value.filter((v) => v.pickDisabled).map((v) => v.venue.id)).toEqual(['p8', 'p9'])
    expect(planner.venues.value[0]?.pickDisabled).toBe(false) // a ticked box can always be un-ticked

    planner.togglePick('p0')
    expect(planner.canPickMore.value).toBe(true)
    expect(planner.venues.value.some((v) => v.pickDisabled)).toBe(false)
  })

  it('the button needs at least two', async () => {
    const { planner } = await withResults()
    expect(planner.canPlan.value).toBe(false)
    planner.togglePick('v1')
    expect(planner.canPlan.value).toBe(false)
    planner.togglePick('v2')
    expect(planner.canPlan.value).toBe(true)
  })

  it('picks survive time, unit, clock-format and travel-mode changes', async () => {
    const { planner } = await withResults()
    planner.togglePick('v1')
    planner.togglePick('v2')
    await planner.setTime('2026-09-20T17:00')
    planner.setUnits('imperial')
    planner.setTimeFormat('12h')
    planner.setTemperatureUnit('f')
    await planner.setTravelMode('drive')
    planner.select('v1')
    expect(planner.pickedIds.value).toEqual(['v1', 'v2'])
  })

  it('cleared by "New request", by a new search and by a new location — not by opening or cancelling the dialog', async () => {
    const a = await withResults()
    a.planner.togglePick('v1')
    a.planner.reset()
    expect(a.planner.pickedIds.value).toEqual([])

    const b = await withResults()
    b.planner.togglePick('v1')
    await b.planner.submitPrompt('somewhere to eat')
    expect(b.planner.pickedIds.value).toEqual([])

    const c = await withResults()
    c.planner.togglePick('v1')
    c.planner.changeLocation()
    c.planner.cancelLocationDialog()
    expect(c.planner.pickedIds.value).toEqual(['v1'])
    c.planner.changeLocation()
    await c.planner.submitLocation('Porto')
    expect(c.planner.pickedIds.value).toEqual([])
    expect(c.planner.locDialog.value).toBe(false)
  })
})

describe('plan my day — the plan', () => {
  async function picked(options: Parameters<typeof setup>[0] = {}) {
    const ctx = setup(options)
    await ctx.planner.init()
    await ctx.planner.submitPrompt('museums')
    await flush()
    ctx.planner.togglePick('v2')
    ctx.planner.togglePick('v1')
    return ctx
  }

  it('does nothing with fewer than two picks', async () => {
    const { planner, api } = await picked()
    planner.togglePick('v1')
    await planner.planDay()
    expect(api.planDay).not.toHaveBeenCalled()
  })

  it('payload: origin is the USER (with label) even when the radar is moved; planning time, mode, clock format, hours as received', async () => {
    const { planner, api } = await picked()
    planner.previewSearchCenter({ lat: LISBON.lat + 0.05, lng: LISBON.lng + 0.05 })
    await planner.setTime('2026-09-20T10:00')
    await planner.setTravelMode('drive')
    planner.setTimeFormat('12h')
    await planner.planDay()

    const [first, second] = makeResponse().venues
    // Everything the plan and its PDF show travels with the stop, exactly as the search returned it.
    const extras = {
      address: 'R. Example 1, Lisboa',
      knownFor: 'Impressionist collection and rooftop view',
      tryThis: [{ name: 'Water Lilies room', source: 'reviews' }],
    }
    expect(api.planDay).toHaveBeenCalledWith({
      origin: { lat: LISBON.lat, lng: LISBON.lng, label: 'Alfama · Lisbon' },
      localTime: '2026-09-20T10:00',
      mode: 'drive',
      timeFormat: '12h',
      stops: [ // result order, not tick order — the API decides the visiting order
        { id: 'v1', name: 'City Museum of Art', kind: 'Art museum', lat: 38.7139, lng: -9.1334, hours: first!.hours, ...extras },
        { id: 'v2', name: 'Museum of Design', kind: 'Art museum', lat: 38.7139, lng: -9.1334, hours: second!.hours, ...extras },
      ],
    })
  })

  it('a venue with nothing extra sends nulls / an empty list, never invented values', async () => {
    const { planner, api } = setup()
    await planner.init()
    api.searchVenues.mockResolvedValueOnce(makeResponse([
      makeVenue({ id: 'b1', address: null, knownFor: null, tryThis: [] }),
      makeVenue({ id: 'b2', address: null, knownFor: null, tryThis: [] }),
    ]))
    await planner.submitPrompt('museums')
    await flush()
    planner.togglePick('b1')
    planner.togglePick('b2')
    await planner.planDay()
    expect(api.planDay.mock.calls[0]![0].stops[0]).toMatchObject({ address: null, knownFor: null, tryThis: [] })
  })

  it('shows the planning steps, then the plan: full sheet, order badges, others dimmed, selection cleared', async () => {
    const { planner, api } = await picked()
    api.searchVenues.mockResolvedValueOnce(makeResponse([makeVenue(), makeVenue({ id: 'v2' }), makeVenue({ id: 'v3', name: 'Elsewhere' })]))
    await planner.submitPrompt('museums again')
    planner.togglePick('v1')
    planner.togglePick('v2')
    planner.select('v3')
    const gate = deferred<PlanResponse>()
    api.planDay.mockReturnValueOnce(gate.promise)

    const pending = planner.planDay()
    expect(planner.planning.value).toBe(true)
    expect(planner.canPlan.value).toBe(false)
    expect(planner.planSteps.value.map((s) => s.text)).toEqual([
      'Measuring the roads between your picks', 'Working out how long each deserves', 'Closing the loop back to you',
    ])
    expect(planner.sheetHeight.value).toBe(SHEET_HEIGHTS.thinking)
    gate.resolve(makePlan())
    await pending

    expect(planner.showingPlan.value).toBe(true)
    expect(planner.planSteps.value).toEqual([])
    expect(planner.sheetHeight.value).toBe(SHEET_HEIGHTS.full)
    expect(planner.selectedId.value).toBeNull()
    expect(planner.venues.value.map((v) => [v.venue.id, v.planOrder, v.dimmed])).toEqual([['v1', 2, false], ['v2', 1, false], ['v3', null, true]])
  })

  it('draws the loop: straight legs user → stops → user without a polyline, the road geometry with one', async () => {
    const { planner, api } = await picked()
    await planner.planDay()
    const home = { lat: LISBON.lat, lng: LISBON.lng }
    expect(planner.planPath.value).toEqual([home, { lat: 38.7139, lng: -9.1334 }, { lat: 38.716, lng: -9.129 }, home])

    api.planDay.mockResolvedValueOnce(makePlan({ encodedPolyline: '_p~iF~ps|U_ulLnnqC_mqNvxq`@' }))
    await planner.planDay()
    expect(planner.planPath.value).toEqual([{ lat: 38.5, lng: -120.2 }, { lat: 40.7, lng: -120.95 }, { lat: 43.252, lng: -126.453 }])
    planner.closePlan()
    expect(planner.planPath.value).toBeNull()
  })

  it('an error stays on the results with a quiet notice', async () => {
    const { planner, api } = await picked()
    api.planDay.mockRejectedValueOnce(new ApiError({ code: 'rate_limited', status: 429, message: 'x', retryAfter: 30 }))
    await planner.planDay()
    expect(planner.plan.value).toBeNull()
    expect(planner.planning.value).toBe(false)
    expect(planner.hasResults.value).toBe(true)
    expect(planner.pickedIds.value).toEqual(['v2', 'v1'])
    expect(planner.notice.value?.label).toBe('Slow down')
  })

  it('ignores a plan that arrives after the user moved on', async () => {
    const { planner, api } = await picked()
    const slow = deferred<PlanResponse>()
    api.planDay.mockReturnValueOnce(slow.promise)
    const pending = planner.planDay()
    planner.reset()
    slow.resolve(makePlan())
    await pending
    expect(planner.plan.value).toBeNull()
    expect(planner.planning.value).toBe(false)
  })

  it('"Back to results" keeps the picks; "New request" drops everything', async () => {
    const { planner } = await picked()
    await planner.planDay()
    planner.closePlan()
    expect(planner.showingPlan.value).toBe(false)
    expect(planner.hasResults.value).toBe(true)
    expect(planner.pickedIds.value).toEqual(['v2', 'v1'])
    expect(planner.venues.value.every((v) => v.planOrder === null && !v.dimmed)).toBe(true)

    await planner.planDay()
    planner.reset()
    expect(planner.plan.value).toBeNull()
    expect(planner.pickedIds.value).toEqual([])
  })

  it('stale: a different travel mode or planning time flags it — and never refetches by itself', async () => {
    const { planner, api } = await picked()
    await planner.planDay()
    expect(planner.planStale.value).toBe(false)
    api.planDay.mockClear()

    await planner.setTravelMode('drive')
    expect(planner.planStale.value).toBe(true)
    await planner.setTravelMode('walk') // back to what the plan was made for
    expect(planner.planStale.value).toBe(false)

    await planner.setTime('2026-09-20T16:00')
    expect(planner.planStale.value).toBe(true)
    expect(api.planDay).not.toHaveBeenCalled()
    expect(planner.showingPlan.value).toBe(true)

    await planner.planDay() // Re-plan
    expect(api.planDay).toHaveBeenCalledWith(expect.objectContaining({ localTime: '2026-09-20T16:00' }))
    expect(planner.planStale.value).toBe(false)
  })

  it('not stale for things that do not change the plan: units, clock format, the ticking clock', async () => {
    const { planner, clock } = await picked()
    await planner.planDay()
    planner.setUnits('imperial')
    planner.setTimeFormat('12h')
    clock.now = new Date(2026, 8, 20, 14, 45)
    await planner.tick()
    expect(planner.planStale.value).toBe(false)
  })

  it('focusing a stop card selects that venue (and a second click keeps it)', async () => {
    const { planner } = await picked()
    await planner.planDay()
    planner.focusVenue('v2')
    planner.focusVenue('v2')
    expect(planner.selectedId.value).toBe('v2')
    planner.focusVenue('ghost')
    expect(planner.selectedId.value).toBe('v2')
  })

  it('export: sends the plan exactly as received with units + clock format, and saves under the server\'s file name', async () => {
    const { planner, api, files } = await picked()
    const received = makePlan({ headline: 'Exactly this object.' })
    api.planDay.mockResolvedValueOnce(received)
    await planner.planDay()
    planner.setUnits('imperial')
    planner.setTimeFormat('12h')

    const pending = planner.exportPlan()
    expect(planner.exporting.value).toBe(true)
    await pending
    expect(planner.exporting.value).toBe(false)
    const body = api.planPdf.mock.calls[0]![0]
    expect(body).toEqual({ units: 'imperial', timeFormat: '12h', locationLabel: 'Lisbon', plan: received })
    expect(JSON.stringify(body.plan)).toBe(JSON.stringify(received)) // byte-for-byte what the API sent
    // The stops' address / knownFor / tryThis reach the PDF renderer unstripped.
    expect(body.plan.stops[0]).toMatchObject({ address: 'R. Example 1, Lisboa', knownFor: 'Portuguese pavement show' })
    expect(files.map((f) => f.filename)).toEqual(['odyssey-day-plan-2026-09-20.pdf'])
  })

  it('export: falls back to a dated file name; an error becomes a notice and the plan stays', async () => {
    const { planner, api, files } = await picked()
    await planner.planDay()
    api.planPdf.mockResolvedValueOnce({ blob: new Blob(['x']), filename: null })
    await planner.exportPlan()
    expect(files.at(-1)?.filename).toBe('odyssey-day-plan-2026-09-20.pdf')

    api.planPdf.mockRejectedValueOnce(new ApiError({ code: 'upstream_failed', status: 502, message: 'x' }))
    await planner.exportPlan()
    expect(planner.notice.value?.label).toBe('Service unavailable')
    expect(planner.exporting.value).toBe(false)
    expect(planner.showingPlan.value).toBe(true)
    expect(files).toHaveLength(1)
  })
})

describe('change-location dialog', () => {
  async function busy() {
    const ctx = setup()
    await ctx.planner.init()
    await ctx.planner.submitPrompt('museums')
    await flush()
    ctx.planner.togglePick('v1')
    ctx.planner.togglePick('v2')
    await ctx.planner.planDay()
    ctx.planner.previewSearchCenter({ lat: LISBON.lat + 0.02, lng: LISBON.lng })
    return ctx
  }

  it('cannot open (or cancel) without a location: that is the first-run gate', () => {
    const { planner } = setup()
    planner.changeLocation()
    expect(planner.locDialog.value).toBe(false)
    expect(planner.needsLoc.value).toBe(true)
    planner.cancelLocationDialog()
    expect(planner.needsLoc.value).toBe(true)
  })

  it('open + cancel leaves plan, results, picks, radar and context exactly as they were', async () => {
    const { planner, api } = await busy()
    const before = { plan: planner.plan.value, result: planner.result.value, picks: planner.pickedIds.value, center: planner.searchCenter.value, context: planner.context.value }
    api.context.mockClear()
    planner.changeLocation()
    planner.locText.value = 'Por'
    planner.cancelLocationDialog()

    expect(planner.locDialog.value).toBe(false)
    expect(planner.locText.value).toBe('')
    expect({ plan: planner.plan.value, result: planner.result.value, picks: planner.pickedIds.value, center: planner.searchCenter.value, context: planner.context.value }).toEqual(before)
    expect(planner.loc.value).toEqual(LISBON)
    expect(api.context).not.toHaveBeenCalled()
  })

  it('a place that is not found keeps the dialog open and everything intact', async () => {
    const { planner, api } = await busy()
    planner.changeLocation()
    api.searchLocations.mockResolvedValueOnce({ results: [] })
    await planner.submitLocation('Nowhereville')
    expect(planner.locDialog.value).toBe(true)
    expect(planner.showingPlan.value).toBe(true)
    expect(planner.notice.value?.label).toBe('Not found')
  })

  it('a failed device retry while a location exists: toast, nothing lost', async () => {
    const { planner, deps } = await busy()
    planner.changeLocation()
    vi.mocked(deps.getPosition).mockRejectedValueOnce(new Error('denied'))
    await planner.useDevice()
    expect(planner.notice.value?.label).toBe('Location unavailable')
    expect(planner.loc.value).toEqual(LISBON)
    expect(planner.showingPlan.value).toBe(true)
    expect(planner.pickedIds.value).toEqual(['v1', 'v2'])
    expect(planner.needsLoc.value).toBe(false)
  })

  it('only a NEW location clears results, picks and plan, recentres the radar and closes the dialog', async () => {
    const { planner } = await busy()
    planner.changeLocation()
    await planner.submitLocation('Porto')
    expect(planner.loc.value?.label).toBe('Porto (found)')
    expect(planner.locDialog.value).toBe(false)
    expect(planner.result.value).toBeNull()
    expect(planner.plan.value).toBeNull()
    expect(planner.pickedIds.value).toEqual([])
    expect(planner.searchCenter.value).toBeNull()
  })
})

describe('clock format and temperature unit', () => {
  it.each([
    ['en-US', '12h', 'f', 'imperial'],
    ['en-GB', '24h', 'c', 'imperial'],
    ['de-DE', '24h', 'c', 'metric'],
    ['ja-JP', '24h', 'c', 'metric'],
  ] as const)('first run in %s → %s, °%s, %s', async (locale, timeFormat, temperatureUnit, units) => {
    const { planner } = setup({ locale })
    await planner.init()
    expect([planner.timeFormat.value, planner.temperatureUnit.value, planner.units.value]).toEqual([timeFormat, temperatureUnit, units])
  })

  it('migration: old stored preferences (no clock / temperature keys) fall back to the locale — °F is NOT inferred from miles', async () => {
    const { planner } = setup({ locale: 'en-GB', saved: { radius: { value: 3, unit: 'mi' }, travelMode: 'drive' } })
    await planner.init()
    expect(planner.units.value).toBe('imperial')
    expect(planner.temperatureUnit.value).toBe('c')
    expect(planner.timeFormat.value).toBe('24h')
  })

  it('stored choices beat the locale, and changes persist', async () => {
    const { planner, saved } = setup({ locale: 'en-US', saved: { timeFormat: '24h', temperatureUnit: 'c' } })
    await planner.init()
    expect([planner.timeFormat.value, planner.temperatureUnit.value]).toEqual(['24h', 'c'])
    planner.setTimeFormat('12h')
    planner.setTemperatureUnit('f')
    planner.setTimeFormat('12h') // no-op
    expect(saved.map((p) => [p.timeFormat, p.temperatureUnit])).toEqual([['12h', 'c'], ['12h', 'f']])
  })

  it('temperature is independent of KM · MI', async () => {
    const { planner } = setup({ locale: 'de-DE' })
    await planner.init()
    planner.setUnits('imperial')
    expect(planner.temperatureUnit.value).toBe('c')
    planner.setTemperatureUnit('f')
    planner.setUnits('metric')
    expect(planner.temperatureUnit.value).toBe('f')
  })

  it('12-hour format re-words the clock and every venue status locally — nothing is fetched', async () => {
    const { planner, api } = setup()
    await planner.init()
    await planner.submitPrompt('museums')
    await flush()
    api.searchVenues.mockClear()
    api.travelTimes.mockClear()
    expect(planner.clock.value).toBe('14:20')

    planner.setTimeFormat('12h')
    expect(planner.clock.value).toBe('2:20 PM')
    expect(planner.venues.value[0]).toMatchObject({ hoursText: '10:00 AM–6:00 PM', status: { statusText: 'Open until 6:00 PM' } })
    expect(planner.localTime.value).toBe('2026-09-20T14:20') // state and the API stay 24-hour
    expect(api.searchVenues).not.toHaveBeenCalled()
    expect(api.travelTimes).not.toHaveBeenCalled()
  })
})

describe('about / legal', () => {
  it('shows the cached copy at once, then the revalidated one — never blocking the screen', async () => {
    const { planner } = setup()
    expect(planner.legal.value.copyright).toBe(BUNDLED_LEGAL.copyright)
    const pending = planner.init()
    expect(planner.legal.value.copyright).toBe(BUNDLED_LEGAL.copyright) // synchronous: the bundle
    await pending
    await flush()
    expect(planner.legal.value.copyright).toBe('© 2031 Fresh from the API.')
  })

  it('opens on the section asked for and closes', () => {
    const { planner } = setup()
    expect(planner.aboutSection.value).toBeNull()
    planner.openAbout('legal')
    expect(planner.aboutSection.value).toBe('legal')
    planner.openAbout()
    expect(planner.aboutSection.value).toBe('about')
    planner.closeAbout()
    expect(planner.aboutSection.value).toBeNull()
  })

  it('works without a legal loader at all (the bundle stands in)', async () => {
    const ctx = setup()
    const planner = createPlanner({ ...ctx.deps, legal: undefined })
    await planner.init()
    expect(planner.legal.value).toEqual(BUNDLED_LEGAL)
  })
})

// The "You" pin follows the person as they walk. The user asked for live movement; they also
// asked that it not re-run the search, because every search is a paid Places call.
describe('following the device as it moves', () => {
  it('moves the pin without clearing results or searching again', async () => {
    const ctx = setup()
    await ctx.planner.useDevice()
    await ctx.planner.submitPrompt('Show me museums')
    const searchesBefore = ctx.api.searchVenues.mock.calls.length
    const resultsBefore = ctx.planner.venues.value.length

    ctx.fix({ lat: LISBON.lat + 0.004, lng: LISBON.lng })
    await Promise.resolve()

    expect(ctx.planner.loc.value?.lat).toBeCloseTo(LISBON.lat + 0.004, 5)
    expect(ctx.api.searchVenues.mock.calls.length).toBe(searchesBefore)
    expect(ctx.planner.venues.value).toHaveLength(resultsBefore)
  })

  // GPS jitters by a few metres while standing still; a pin twitching on the spot reads as a fault.
  it('ignores jitter smaller than the movement threshold', async () => {
    const ctx = setup()
    await ctx.planner.useDevice()

    ctx.fix({ lat: LISBON.lat + 0.00002, lng: LISBON.lng })

    expect(ctx.planner.loc.value?.lat).toBe(LISBON.lat)
  })

  // If the person said they are in Porto, the device disagreeing does not get a vote.
  it('never overrides a location the person typed in', async () => {
    const ctx = setup()
    await ctx.planner.useDevice()
    await ctx.planner.submitLocation('Porto')

    ctx.fix({ lat: LISBON.lat + 0.01, lng: LISBON.lng })

    expect(ctx.planner.locSource.value).toBe('manual')
    expect(ctx.planner.loc.value?.lat).not.toBeCloseTo(LISBON.lat + 0.01, 4)
  })

  it('stops the watch when following stops', async () => {
    const ctx = setup()
    await ctx.planner.useDevice()

    ctx.planner.stopFollowing()

    expect(ctx.stopFix).toHaveBeenCalled()
    expect(ctx.planner.following.value).toBe(false)
  })
})
