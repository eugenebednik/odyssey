import { nextTick } from 'vue'
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import type { Coordinates, NamedLocation, PlanRequest, TravelTimesRequest, Venue, VenueSearchRequest } from '~/types/api'
import { ApiError } from '~/lib/apiClient'
import type { DayStore, StoredDay } from '~/lib/dayStore'
import { NOT_KEPT, parseStoredDay } from '~/lib/dayStore'
import {
  createPlanner, EDIT_WAIT_MS, FIX_DEADLINE_MS, FRESH_FIX_MS, isCoordinateLabel, longName, MAX_STOPS, shortName, SLOW_MS, ZONE_WAIT_MS,
  type PermissionState, type Planner, type Prefs,
} from '~/lib/planner'
import { distanceMeters, offsetCoordinates } from '~/lib/radar'
import { memoryTrail, SCREENS, SHEETS, type Entry, type Trail } from '~/lib/trail'
import {
  answerPlan, ART, DATE, DESIGN, KITCHEN, LISBON, LISBON_ZONE, LUNCH, makeContext, makeHours, makeResponse, makeVenue, MARITIME, MARKET, MUSEUMS,
  NEW_YORK_ZONE, NOW, onDates, PARK, SOHO, SPRINGFIELDS, UNKNOWN_HOURS,
} from '../fixtures'

/** A device position in SoHo, without a name as every device position is. */
const HERE: Coordinates = { lat: SOHO.lat, lng: SOHO.lng }
const denied = Object.assign(new Error('User denied Geolocation'), { code: 1 })
const offline = () => new ApiError({ code: 'network_error', status: 0, message: 'Network request failed.' })
const tooMany = (retryAfter = 40) => new ApiError({ code: 'rate_limited', status: 429, message: 'Too many requests.', retryAfter })
const broken = () => new ApiError({ code: 'upstream_failed', status: 502, message: 'Venue search is unavailable.' })
const PER_LAT_DEGREE = distanceMeters({ lat: 0, lng: 0 }, { lat: 1, lng: 0 })

/** A browser's history as far as the planner knows it: Back tells later, and it can leave the site. */
function fakeHistory(options: { async?: boolean; entries?: (Entry | null)[] } = {}) {
  const entries: (Entry | null)[] = options.entries ?? [null]
  let index = entries.length - 1
  let listener: ((entry: Entry | null) => void) | null = null
  const history = {
    entries,
    left: false,
    /** What the page does between the step and the planner being told of it. */
    arriving: null as (() => void) | null,
    get index() {
      return index
    },
    /** The person's own Back or Forward button. */
    go(by: number) {
      const next = index + by
      if (next < 0) {
        history.left = true
        return
      }
      if (next >= entries.length) return
      index = next
      const tell = () => {
        history.arriving?.()
        listener?.(entries[index] ?? null)
      }
      if (options.async) queueMicrotask(tell)
      else tell()
    },
    trail: {
      push(entry) {
        entries.splice(index + 1, Infinity, { ...entry })
        index++
      },
      replace(entry) {
        entries[index] = { ...entry }
      },
      back() {
        history.go(-1)
        return true
      },
      current: () => entries[index] ?? null,
      listen(show) {
        listener = show
        return () => (listener = null)
      },
    } satisfies Trail,
  }
  return history
}

/** Storage of one browser: it stays when the page is loaded again. Everything goes through JSON, as it does there. */
function fakeStore() {
  const store: { raw: string | null; works: boolean; saved: () => StoredDay; port: DayStore } = {
    raw: null,
    works: true,
    saved: () => JSON.parse(store.raw!) as StoredDay,
    port: {
      load() {
        if (store.raw === null) return null
        const parsed = parseStoredDay(store.raw)
        if (parsed === null) store.raw = null
        return parsed
      },
      save(day) {
        if (store.works) store.raw = JSON.stringify(day)
        return store.works
      },
      clear() {
        store.raw = null
      },
    },
  }
  return store
}

/** An answer that comes when the test says so. */
function later<T>() {
  let resolve!: (value: T) => void
  let reject!: (err: unknown) => void
  const promise = new Promise<T>((yes, no) => {
    resolve = yes
    reject = no
  })
  return { promise, resolve, reject }
}

interface Options {
  permission?: PermissionState
  /** The server does not know the clock at any place. */
  noZone?: boolean
  deviceZone?: string
  touch?: boolean
  locale?: string
  prefs?: Partial<Prefs> | null
  history?: ReturnType<typeof fakeHistory>
  trail?: Trail
  store?: ReturnType<typeof fakeStore>
  now?: Date
  run?: number
}

function setup(options: Options = {}) {
  vi.stubEnv('TZ', options.deviceZone ?? NEW_YORK_ZONE)
  let now = options.now ?? NOW
  const history = options.history ?? fakeHistory()
  const store = options.store ?? fakeStore()
  let onPermission: ((state: PermissionState) => void) | null = null
  let onFix: ((fix: Coordinates) => void) | null = null
  let onFixError: ((err: unknown) => void) | null = null
  const stopWatch = vi.fn()
  const watchPosition = vi.fn((listener: (fix: Coordinates) => void, onError: (err: unknown) => void) => {
    onFix = listener
    onFixError = onError
    return stopWatch
  })
  const lists: Record<string, Venue[]> = { museums: MUSEUMS, lunch: LUNCH, parks: [PARK, ART], nothing: [] }
  const places: Record<string, NamedLocation[]> = { soho: [SOHO], lisbon: [LISBON], springfield: SPRINGFIELDS }

  const api = {
    warmUp: vi.fn(async () => {}),
    searchLocations: vi.fn(async (query: string) => {
      const results = places[query.toLowerCase()]
      if (!results) throw new ApiError({ code: 'location_not_found', status: 404, message: 'No place matches that description.' })
      return { results }
    }),
    reverseLocation: vi.fn(async (at: Coordinates) => ({ location: { ...SOHO, ...at } })),
    context: vi.fn(async (at: Coordinates) => makeContext({ timeZone: options.noZone ? null : at.lng > -20 ? LISBON_ZONE : NEW_YORK_ZONE })),
    searchVenues: vi.fn(async (request: VenueSearchRequest, _signal?: AbortSignal) => makeResponse(lists[request.query.toLowerCase()] ?? MUSEUMS)),
    travelTimes: vi.fn(async (request: TravelTimesRequest) => ({
      mode: request.mode, source: 'estimate', results: request.destinations.map((d, i) => ({ id: d.id, minutes: 5 + i, distanceMeters: 1000 + i, estimated: false })),
    })),
    planDay: vi.fn(async (request: PlanRequest, _signal?: AbortSignal) => answerPlan(request)),
    planPdf: vi.fn(async () => ({ blob: new Blob(['%PDF']), filename: 'odyssey-day-plan-2026-12-23.pdf' })),
    sharePlanLink: vi.fn(async () => ({
      sharedPlan: { id: 'K7M2PQ4TXH', shareUrl: 'https://odyssey.example/p/K7M2PQ4TXH', expiresAt: '2027-01-22T17:40:00Z' },
    })),
  }
  const getPosition = vi.fn((): Promise<Coordinates> => Promise.resolve(HERE))
  const saveFile = vi.fn()
  const prefs = { load: vi.fn(() => options.prefs ?? null), save: vi.fn() }

  const planner = createPlanner({
    api, getPosition, saveFile, prefs,
    trail: options.trail ?? history.trail,
    dayStore: store.port,
    watchPermission: (listener) => {
      onPermission = listener
      if (options.permission) listener(options.permission)
      return () => {}
    },
    watchPosition,
    now: () => now,
    touch: () => options.touch ?? false,
    locale: () => options.locale ?? 'en-US',
    random: () => (options.run ?? 1) / 1000,
  })
  planner.start()
  planner.enter()

  return {
    planner, api, history, store, prefs, getPosition, watchPosition, saveFile, stopWatch, lists, places,
    setPermission: (state: PermissionState) => onPermission!(state),
    moveTo: (fix: Coordinates) => onFix!(fix),
    failFix: (err: unknown) => onFixError!(err),
    /** The clock moves on, and the page notices. */
    pass(minutes: number) {
      now = new Date(now.getTime() + minutes * 60_000)
      planner.tick()
    },
    setNow(next: Date) {
      now = next
      planner.tick()
    },
  }
}

/** Lets every answer that is ready arrive. */
const settle = () => vi.advanceTimersByTimeAsync(0)

/** SoHo is known, and "museums" have been looked for. */
async function withList(options: Options = {}, words = 'museums', place = SOHO) {
  const t = setup(options)
  t.planner.setPlace(place)
  await settle()
  t.planner.say(words)
  await settle()
  return t
}

const pick = (planner: Planner, ...venues: Venue[]) => venues.forEach((venue) => planner.togglePick(venue))

/** A finished day of the art museum, the design museum and the market. */
async function withDay(options: Options = {}, venues = [ART, DESIGN, MARKET]) {
  const t = await withList(options)
  pick(t.planner, ...venues)
  t.planner.openDay()
  await settle()
  return t
}

const lastPlan = (api: ReturnType<typeof setup>['api']) => api.planDay.mock.lastCall![0]
const order = (planner: Planner) => planner.stopRows.value.map((row) => row.stop.name)
const pickNames = (planner: Planner) => planner.picks.value.map((venue) => venue.name)
/** Which screens lie behind the one on screen, the present one last. */
const steps = (history: ReturnType<typeof fakeHistory>) => history.entries.slice(0, history.index + 1).map((e) => (e ? `${e.screen}${e.screen === 'pick' ? e.n : ''}${e.open || e.edit ? '+' : ''}${e.sheet ? `:${e.sheet}` : ''}` : '-'))
const atTime = (local: string) => ({ kind: 'at' as const, local })

beforeEach(() => {
  vi.useFakeTimers()
})
afterEach(() => {
  vi.useRealTimers()
  vi.unstubAllEnvs()
})

describe('the place', () => {
  it('aFirstRequestWaitsForThePlace', async () => {
    const { planner, api } = setup()
    expect(planner.say('  museums ')).toBe(true)
    expect(planner.screen.value).toBe('where')
    expect(planner.pendingWords.value).toBe('museums')
    expect(api.searchVenues).not.toHaveBeenCalled()

    planner.setPlace(SOHO)
    await settle()
    expect(api.searchVenues).toHaveBeenCalledTimes(1)
    expect(api.searchVenues.mock.calls[0]![0]).toEqual({
      location: { lat: SOHO.lat, lng: SOHO.lng, label: 'SoHo · New York' },
      localTime: `${DATE}T12:40`, radius: { value: 1.85, unit: 'km' }, query: 'museums', timeFormat: '12h',
    })
    expect(planner.screen.value).toBe('pick')
    expect(planner.pendingWords.value).toBeNull()
  })

  it('nothing said is nothing to do', () => {
    const { planner, history } = setup()
    expect(planner.say('   ')).toBe(false)
    expect(planner.screen.value).toBe('say')
    expect(steps(history)).toEqual(['say'])
  })

  it('permissionAlreadyGivenSkipsWhere', async () => {
    const { planner, api, getPosition } = setup({ permission: 'granted' })
    planner.say('museums')
    // On the way already, with "Stop" to press, before anybody knows where that is.
    expect(planner.screen.value).toBe('pick')
    expect(planner.searching.value).toBe(true)
    expect(planner.locating.value).toBe('finding')
    expect(planner.wordsOnScreen.value).toBe('museums')
    expect(planner.nearText.value).toBe('near you')
    expect(planner.bar.value).toMatchObject({ kind: 'stop', text: 'Stop' })
    await settle()
    expect(getPosition).toHaveBeenCalledTimes(1)
    expect(api.searchVenues).toHaveBeenCalledTimes(1)
    expect(planner.shown.value?.venues).toHaveLength(3)
  })

  it('a device that cannot find itself on the way asks where, and Back from there goes to the question', async () => {
    const { planner, getPosition, history } = setup({ permission: 'granted' })
    getPosition.mockRejectedValueOnce(Object.assign(new Error('unavailable'), { code: 2 }))
    planner.say('museums')
    await settle()
    expect(planner.screen.value).toBe('where')
    expect(planner.placeErrorText.value).toBe("I couldn't find where you are. Type a place, or try again.")
    expect(steps(history)).toEqual(['say', 'where'])
    history.go(-1)
    expect(planner.screen.value).toBe('say')
    expect(planner.pendingWords.value).toBeNull()
  })

  it('theQuestionHasNoDeadline', async () => {
    const t = setup({ permission: 'prompt' })
    const { planner } = t
    t.getPosition.mockReturnValue(new Promise(() => {}))
    planner.say('museums')
    planner.useDevice()
    await vi.advanceTimersByTimeAsync(60_000)
    expect(planner.locating.value).toBe('asking')
    expect(planner.placeError.value).toBeNull()

    t.setPermission('granted')
    expect(planner.locating.value).toBe('finding')
    await vi.advanceTimersByTimeAsync(FIX_DEADLINE_MS - 1)
    expect(planner.locating.value).toBe('finding')
    await vi.advanceTimersByTimeAsync(1)
    expect(planner.locating.value).toBe('no')
    expect(planner.placeError.value).toEqual({ kind: 'noFix', typed: '' })
    // "Try again" asks the device again, and the words are still waiting.
    t.getPosition.mockResolvedValue(HERE)
    planner.retry()
    await settle()
    expect(planner.wordsOnScreen.value).toBe('museums')
    expect(planner.shown.value).not.toBeNull()
  })

  it('aBlockedLocationLeavesOneAction', async () => {
    const t = setup({ permission: 'prompt' })
    const { planner } = t
    t.getPosition.mockRejectedValueOnce(denied)
    planner.say('museums')
    planner.useDevice()
    await settle()
    expect(planner.locationBlocked.value).toBe(true)
    expect(planner.locating.value).toBe('no')
    // Typing is the one thing left; it is not an error, and the words are kept.
    expect(planner.placeError.value).toBeNull()
    expect(planner.pendingWords.value).toBe('museums')

    // Allowed in the browser's settings after all: it carries on by itself.
    t.setPermission('granted')
    expect(planner.locationBlocked.value).toBe(false)
    await settle()
    expect(planner.screen.value).toBe('pick')
    expect(t.api.searchVenues).toHaveBeenCalledTimes(1)
  })

  it('a location that is blocked from the start is not asked for', () => {
    const { planner, getPosition } = setup({ permission: 'denied' })
    planner.say('museums')
    expect(planner.screen.value).toBe('where')
    expect(planner.locationBlocked.value).toBe(true)
    expect(getPosition).not.toHaveBeenCalled()
  })

  it('"Type a place instead" stops waiting, and a fix that comes after it is ignored', async () => {
    const { planner, getPosition } = setup()
    const fix = later<Coordinates>()
    getPosition.mockReturnValue(fix.promise)
    planner.say('museums')
    planner.useDevice()
    planner.stopFinding()
    fix.resolve(HERE)
    await settle()
    expect(planner.place.value).toBeNull()
    expect(planner.screen.value).toBe('where')
  })

  it('aLateNameChangesOnlyTheLabel', async () => {
    const t = setup({ permission: 'granted' })
    const { planner, api } = t
    const name = later<{ location: NamedLocation }>()
    api.reverseLocation.mockReturnValue(name.promise as never)
    planner.say('museums')
    await settle()
    // The search did not wait, and coordinates are not a name to send to a language model.
    expect(api.searchVenues.mock.calls[0]![0].location).toEqual(HERE)
    expect(planner.whereText.value).toBe('Near you')
    pick(planner, ART, DESIGN)
    planner.openDay()
    await settle()
    const before = { venues: planner.shown.value!.venues, picks: planner.picks.value, day: planner.day.value }
    expect(planner.dayTexts.value!.leave).toBe('Leave at 12:40\u00a0PM')

    name.resolve({ location: SOHO })
    await settle()
    expect(planner.whereText.value).toBe('SoHo')
    expect(planner.dayTexts.value!.leave).toBe('Leave SoHo at 12:40\u00a0PM')
    expect(planner.shown.value!.venues).toBe(before.venues)
    expect(planner.picks.value).toBe(before.picks)
    expect(planner.day.value).toBe(before.day)
    expect(planner.dayChanged.value).toBe(false)
    expect(api.searchVenues).toHaveBeenCalledTimes(1)
    expect(planner.place.value).toMatchObject(HERE)
  })

  it('severalPlacesAreAsked', async () => {
    const { planner, api } = setup()
    planner.say('museums')
    await planner.typePlace(' Springfield ')
    expect(planner.choices.value?.map((p) => p.detail)).toEqual(['Illinois, United States', 'Missouri, United States', 'Massachusetts, United States'])
    expect(planner.typed.value).toBe('Springfield')
    expect(api.searchVenues).not.toHaveBeenCalled()

    // Choosing one searches by itself.
    planner.setPlace(planner.choices.value![1]!)
    await settle()
    expect(planner.choices.value).toBeNull()
    expect(api.searchVenues.mock.calls[0]![0]).toMatchObject({ query: 'museums', location: { lat: 37.209, lng: -93.2923 } })
  })

  it('onePlaceIsNot', async () => {
    const { planner, api } = setup()
    planner.say('museums')
    await planner.typePlace('SoHo')
    await settle()
    expect(planner.choices.value).toBeNull()
    expect(planner.placeSource.value).toBe('typed')
    expect(api.searchVenues).toHaveBeenCalledTimes(1)
  })

  it('a place that is not there, nothing typed, and no connection are three different things', async () => {
    const { planner, api } = setup()
    planner.say('museums')
    await planner.typePlace('Atlantis')
    expect(planner.placeErrorText.value).toBe('I can\'t find "Atlantis". Check the spelling, or add the country.')
    await planner.typePlace('  ')
    expect(planner.placeErrorText.value).toBe('Type a city, an area or an address first.')
    api.searchLocations.mockRejectedValueOnce(offline())
    await planner.typePlace('SoHo')
    expect(planner.placeErrorText.value).toBe('I couldn\'t look for "SoHo". You seem to be offline.')
    planner.retry()
    await settle()
    expect(planner.placeErrorText.value).toBeNull()
    expect(planner.screen.value).toBe('pick')
  })

  it('allowed already: the 12 seconds begin at once', async () => {
    const { planner, getPosition } = setup({ permission: 'granted' })
    getPosition.mockReturnValue(new Promise(() => {}))
    planner.say('museums')
    await vi.advanceTimersByTimeAsync(FIX_DEADLINE_MS)
    expect(planner.screen.value).toBe('where')
    expect(planner.placeError.value?.kind).toBe('noFix')
  })

  it('blocked while the question is on screen, or known to be: no waiting, no second question', async () => {
    const t = setup({ permission: 'prompt' })
    t.getPosition.mockReturnValue(new Promise(() => {}))
    t.planner.say('museums')
    t.planner.useDevice()
    t.planner.useDevice()
    expect(t.getPosition).toHaveBeenCalledTimes(1)
    t.setPermission('denied')
    expect([t.planner.locating.value, t.planner.locationBlocked.value]).toEqual(['no', true])
    t.planner.useDevice()
    expect(t.getPosition).toHaveBeenCalledTimes(1)
    expect(t.planner.locating.value).toBe('no')
  })

  it('"Stop" while the place is being found, and a refusal after it, change nothing more', async () => {
    const { planner, getPosition } = setup()
    const fix = later<Coordinates>()
    getPosition.mockReturnValue(fix.promise)
    planner.say('museums')
    planner.useDevice()
    planner.stop()
    expect(planner.locating.value).toBe('no')
    fix.reject(denied)
    await settle()
    expect(planner.locationBlocked.value).toBe(false)
    expect(planner.screen.value).toBe('where')
  })

  it('only the last place typed counts, whatever comes of the first', async () => {
    const { planner, api } = setup()
    planner.say('museums')
    for (const end of ['found', 'failed'] as const) {
      const slow = later<{ results: NamedLocation[] }>()
      api.searchLocations.mockReturnValueOnce(slow.promise)
      const first = planner.typePlace('Paris')
      expect(planner.placeBusy.value).toBe(true)
      await planner.typePlace('Springfield')
      if (end === 'found') slow.resolve({ results: [LISBON] })
      else slow.reject(offline())
      await first
      expect(planner.place.value).toBeNull()
      expect(planner.placeErrorText.value).toBeNull()
      expect(planner.choices.value).toHaveLength(3)
    }
    planner.typeAnother()
    expect(planner.choices.value).toBeNull()
  })

  it('what went wrong in the form is gone when it is opened again', async () => {
    const { planner } = await withList()
    planner.openSheet('where')
    await planner.typePlace('Atlantis')
    expect(planner.placeErrorText.value).not.toBeNull()
    planner.closeSheet()
    planner.openSheet('where')
    expect(planner.placeErrorText.value).toBeNull()
  })

  it('a place without any words waiting leads back to the question', async () => {
    const { planner, history } = setup()
    planner.say('museums')
    history.go(-1)
    history.go(1)
    expect(planner.screen.value).toBe('where')
    planner.setPlace(SOHO)
    await settle()
    expect(planner.screen.value).toBe('say')
    expect(planner.shown.value).toBeNull()
  })

  it('knows a name from coordinates, and writes it short and long', () => {
    expect(isCoordinateLabel('40.7233, -74.0000')).toBe(true)
    expect(isCoordinateLabel('SoHo · New York')).toBe(false)
    expect(shortName(SOHO)).toBe('SoHo')
    expect(longName(SOHO)).toBe('SoHo, New York')
    expect(shortName({ ...HERE, label: '40.7233, -74.0000', city: null })).toBeNull()
    expect(shortName({ ...HERE, label: '40.7233, -74.0000', city: 'New York' })).toBe('New York')
    expect(longName({ ...HERE, label: '40.7233, -74.0000', city: null })).toBeNull()
    expect(longName(null)).toBeNull()
  })
})

describe('searching', () => {
  it('aSecondSearchKeepsPicksAndDay', async () => {
    const { planner, api, history } = await withDay()
    const day = planner.day.value
    const first = planner.shown.value
    planner.goTo('pick')
    const answer = later<ReturnType<typeof makeResponse>>()
    api.searchVenues.mockReturnValueOnce(answer.promise)
    planner.search('lunch')
    // The old list stays until the new one is there.
    expect(planner.searching.value).toBe(true)
    expect(planner.shown.value).toBe(first)
    expect(planner.wordsOnScreen.value).toBe('lunch')

    answer.resolve(makeResponse(LUNCH))
    await settle()
    expect(planner.shown.value!.venues).toEqual(LUNCH)
    expect(pickNames(planner)).toEqual([ART.name, DESIGN.name, MARKET.name])
    expect(planner.day.value).toBe(day)
    expect(planner.earlierPicks.value).toEqual([ART, DESIGN])
    expect(steps(history)).toEqual(['say', 'pick1', 'day', 'pick1', 'pick2'])
  })

  it('aFailedSearchKeepsTheOldList', async () => {
    const { planner, api } = await withList()
    pick(planner, ART, DESIGN, MARKET)
    api.searchVenues.mockRejectedValueOnce(broken())
    planner.search('lunch')
    await settle()
    expect(planner.current.value?.state).toBe('failed')
    expect(planner.shown.value?.words).toBe('museums')
    expect(planner.problem.value).toEqual({
      title: 'I couldn\'t look for "lunch"', boxed: true,
      text: 'Something went wrong on our side. The places below are from "museums", and your 3 places are safe.',
    })
    // The bar still works; only one thing glows.
    expect(planner.bar.value).toEqual({ kind: 'plan', text: 'Plan my day · 3 places', glows: false })

    planner.retry()
    await settle()
    expect(planner.problem.value).toBeNull()
    expect(planner.shown.value?.words).toBe('lunch')
    expect(planner.bar.value.glows).toBe(true)
    expect(pickNames(planner)).toHaveLength(3)
  })

  it('a first search that fails keeps the words, and has "Try again" as its one button', async () => {
    const { planner, api, history } = setup()
    api.searchVenues.mockRejectedValueOnce(offline())
    planner.setPlace(SOHO)
    planner.say('museums')
    await settle()
    expect(planner.problem.value).toEqual({ title: "I couldn't look for that", text: 'You seem to be offline. Your words are still here.', boxed: false })
    expect(planner.bar.value).toEqual({ kind: 'retry', text: 'Try again', glows: true })
    planner.retry()
    await settle()
    expect(planner.shown.value?.words).toBe('museums')
    expect(steps(history)).toEqual(['say', 'pick2'])
  })

  it('taking too long is said as that', async () => {
    const { planner, api } = await withList()
    api.searchVenues.mockRejectedValueOnce(new ApiError({ code: 'timeout', status: 0, message: 'x' }))
    planner.search('lunch')
    await settle()
    expect(planner.problem.value!.text).toBe('It took too long. The places below are from "museums".')
  })

  it('too many searches: says how long, counts down, and does not ask before', async () => {
    const t = await withList()
    const { planner, api } = t
    api.searchVenues.mockRejectedValueOnce(tooMany(2))
    planner.search('lunch')
    await settle()
    expect(planner.retryIn.value).toBe(2)
    expect(planner.problem.value!.text).toContain('That was a lot of searches in a minute. You can try again in 2 seconds.')
    planner.retry()
    expect(api.searchVenues).toHaveBeenCalledTimes(2)
    t.pass(0.02)
    expect(planner.retryIn.value).toBe(1)
    t.pass(0.02)
    expect(planner.retryIn.value).toBe(0)
    planner.retry()
    await settle()
    expect(planner.shown.value?.words).toBe('lunch')
  })

  it('aStoppedSearchLeavesNoTrace', async () => {
    const { planner, api, history } = await withList()
    const before = { searches: planner.searches.value, reach: planner.reach.value, shown: planner.shown.value }
    let signal: AbortSignal | undefined
    api.searchVenues.mockImplementationOnce((_, s) => {
      signal = s
      return new Promise(() => {})
    })
    planner.openSheet('reach')
    planner.setReach({ mode: 'drive', minutes: 20 })
    await settle()
    expect(planner.searching.value).toBe(true)
    planner.stop()
    expect(signal?.aborted).toBe(true)
    expect(planner.searching.value).toBe(false)
    expect(planner.searches.value).toEqual(before.searches)
    expect(planner.shown.value).toEqual(before.shown)
    expect(planner.reach.value).toEqual(before.reach)
    expect(planner.message.value).toBeNull()
    expect(steps(history)).toEqual(['say', 'pick1'])
  })

  it('stopping the first search goes back to the question', async () => {
    const { planner, api, history } = setup()
    planner.setPlace(SOHO)
    api.searchVenues.mockReturnValueOnce(new Promise(() => {}))
    planner.say('museums')
    await settle()
    planner.stop()
    expect(planner.screen.value).toBe('say')
    expect(planner.searches.value).toEqual([])
    expect(planner.fieldWords.value).toBe('museums')
    history.go(-1)
    expect(history.left).toBe(true)
  })

  it('sameWordsAskNothing', async () => {
    const { planner, api } = await withList()
    planner.search(' Museums ')
    await settle()
    expect(api.searchVenues).toHaveBeenCalledTimes(1)
    expect(planner.message.value?.text).toBe('These are the places for those words.')
    // With another distance it is another question, asked once.
    planner.setReach({ mode: 'walk', minutes: 45 })
    await settle()
    expect(api.searchVenues).toHaveBeenCalledTimes(2)
    expect(api.searchVenues.mock.lastCall![0]).toMatchObject({ query: 'museums', radius: { value: 2.8, unit: 'km' } })
  })

  it('the same words from "Say it" show the list that is there', async () => {
    const { planner, api, history } = await withList()
    planner.goTo('say')
    planner.say('museums')
    expect(planner.screen.value).toBe('pick')
    expect(api.searchVenues).toHaveBeenCalledTimes(1)
    expect(steps(history)).toEqual(['say', 'pick1', 'say', 'pick1'])
  })

  it('the same distance or the same way again asks nothing', async () => {
    const { planner, api } = await withDay()
    planner.openSheet('mode')
    planner.setDayMode('walk')
    await settle()
    planner.goTo('pick')
    planner.openSheet('reach')
    planner.setReach({ mode: 'walk', minutes: 30 })
    await settle()
    expect(planner.sheet.value).toBeNull()
    expect([api.searchVenues.mock.calls.length, api.planDay.mock.calls.length]).toEqual([1, 1])
  })

  it('the same words again under a search that failed bring the list back without asking', async () => {
    const { planner, api } = await withList()
    api.searchVenues.mockRejectedValueOnce(broken())
    planner.search('lunch')
    await settle()
    planner.search('museums')
    expect(api.searchVenues).toHaveBeenCalledTimes(2)
    expect(planner.problem.value).toBeNull()
    expect(planner.shown.value).toBe(planner.current.value)
  })

  it('wideningAsksOnceAndReplaces', async () => {
    const { planner, api, history } = await withList({}, 'nothing')
    expect(planner.current.value?.state).toBe('empty')
    expect(planner.problem.value).toBeNull()
    expect(planner.bar.value).toEqual({ kind: 'widen', text: 'Look within a 45 min walk', glows: true })
    const asked: string[] = []
    while (planner.wider.value) {
      asked.push(`${planner.wider.value.mode} ${planner.wider.value.minutes}`)
      const calls = api.searchVenues.mock.calls.length
      planner.widen()
      await settle()
      expect(api.searchVenues).toHaveBeenCalledTimes(calls + 1)
      expect(planner.current.value?.words).toBe('nothing')
    }
    expect(asked).toEqual(['walk 45', 'walk 60', 'drive 20', 'drive 40', 'drive 60'])
    expect(planner.bar.value).toEqual({ kind: 'none', text: 'Try other words above, or another place.', glows: false })
    // One step in the history, whatever was tried.
    expect(steps(history)).toHaveLength(2)
    expect(planner.searches.value).toHaveLength(1)
  })

  it('says so when it takes long', async () => {
    const { planner, api } = await withList()
    api.searchVenues.mockReturnValueOnce(new Promise(() => {}))
    planner.search('lunch')
    await vi.advanceTimersByTimeAsync(SLOW_MS - 1)
    expect(planner.slow.value).toBe(false)
    await vi.advanceTimersByTimeAsync(1)
    expect(planner.slow.value).toBe(true)
    planner.stop()
    expect(planner.slow.value).toBe(false)
    // An answer ends it too, a list as well as a day.
    planner.search('lunch')
    await settle()
    pick(planner, ART, DESIGN)
    planner.openDay()
    await settle()
    await vi.advanceTimersByTimeAsync(2 * SLOW_MS)
    expect(planner.slow.value).toBe(false)
  })

  it('a list with something on it is not widened', async () => {
    const { planner, api } = await withList()
    planner.widen()
    await settle()
    expect(api.searchVenues).toHaveBeenCalledTimes(1)
    expect(planner.howFarText.value).toBe('30 min walk')
  })

  it('counts each search from its own beginning', async () => {
    const { planner, api } = await withList()
    const first = later<ReturnType<typeof makeResponse>>()
    api.searchVenues.mockReturnValueOnce(first.promise)
    planner.search('parks')
    await vi.advanceTimersByTimeAsync(SLOW_MS - 1000)
    api.searchVenues.mockReturnValueOnce(new Promise(() => {}))
    planner.search('lunch')
    await vi.advanceTimersByTimeAsync(2000)
    expect(planner.slow.value).toBe(false)
    // The first one ends; the second still takes long.
    first.resolve(makeResponse([PARK]))
    await vi.advanceTimersByTimeAsync(SLOW_MS)
    expect(planner.slow.value).toBe(true)
  })

  it('shows reckoned times at once and routed ones when they come', async () => {
    const t = setup()
    const times = later<never>()
    t.api.travelTimes.mockReturnValueOnce(times.promise)
    t.planner.setPlace(SOHO)
    t.planner.say('museums')
    await settle()
    const art = () => t.planner.rows.value.find((row) => row.venue.id === ART.id)!
    expect(art().way).toBe('11 min walk')
    times.resolve({ mode: 'walk', source: 'google', results: [{ id: ART.id, minutes: 9, distanceMeters: 700, estimated: false }] } as never)
    await settle()
    expect(art().way).toBe('9 min walk')
    expect(art().distance).toBe('0.4 mi')
  })
})

describe('time', () => {
  /** Shut on Christmas Eve and Mondays; the park says nothing. */
  const museum = makeVenue({ id: 'shut', name: 'Shut on the 24th', hours: onDates(makeHours(), { '2026-12-24': [] }) })

  it('aNewTimeSearchesNothing', async () => {
    const t = setup()
    const { planner, api } = t
    t.lists.museums = [museum, KITCHEN, PARK, DESIGN]
    planner.setPlace(SOHO)
    planner.say('museums')
    await settle()
    const names = () => planner.rows.value.map((row) => row.venue.name)
    expect(names()).toEqual([museum.name, DESIGN.name, KITCHEN.name, PARK.name])
    pick(planner, museum)
    const calls = api.searchVenues.mock.calls.length + api.context.mock.calls.length + api.travelTimes.mock.calls.length

    expect(planner.setWhen(atTime('2026-12-24T18:30'))).toBe(true)
    await settle()
    expect(api.searchVenues.mock.calls.length + api.context.mock.calls.length + api.travelTimes.mock.calls.length).toBe(calls)
    expect(planner.rows.value.map((row) => [row.venue.name, row.statusText])).toEqual([
      [KITCHEN.name, 'Open until 12\u00a0AM'], [DESIGN.name, 'Closes soon, at 8\u00a0PM'], [PARK.name, 'Hours unknown'], [museum.name, 'Closed on Thursday'],
    ])
    // Picked before and shut then: it stays picked, and can be taken out but not added.
    expect(planner.rows.value.at(-1)).toMatchObject({ picked: true, canAdd: false })
    expect(planner.pickNote.value?.text).toBe('Hours are for tomorrow, 6:30\u00a0PM.')
    expect(planner.whenCell.value).toEqual({ text: 'Tomorrow, 6:30\u00a0PM', planned: true })

    // Further away than the dated week: an ordinary Monday.
    planner.setWhen(atTime('2027-01-04T12:00'))
    expect(planner.rows.value.find((row) => row.venue.id === 'shut')?.statusText).toBe('Open until 6\u00a0PM')
  })

  it('a time that is over is not taken', async () => {
    const { planner } = await withList()
    expect(planner.setWhen(atTime(`${DATE}T12:39`))).toBe(false)
    expect(planner.when.value).toEqual({ kind: 'now' })
    expect(planner.setWhen(atTime(`${DATE}T12:40`))).toBe(true)
  })

  it('a chosen day that is over is now again when something is asked for', async () => {
    const t = await withList()
    t.planner.setWhen(atTime('2026-12-24T10:00'))
    t.setNow(new Date('2026-12-25T15:00:00Z'))
    t.planner.search('lunch')
    await settle()
    expect(t.planner.when.value).toEqual({ kind: 'now' })
    expect(t.api.searchVenues.mock.lastCall![0].localTime).toBe('2026-12-25T10:00')
  })

  it('thePlacesClockDecides', async () => {
    const t = await withList({ deviceZone: NEW_YORK_ZONE }, 'museums', LISBON)
    const { planner, api } = t
    // The search waited to learn what time it is there.
    expect(api.searchVenues.mock.calls[0]![0].localTime).toBe(`${DATE}T17:40`)
    expect(planner.whenCell.value.text).toBe('Now, 5:40\u00a0PM')
    expect(planner.pickNote.value).toEqual({ text: "It's 5:40\u00a0PM there now. Planning ahead?", link: 'Choose a day' })
    expect(planner.rows.value.map((row) => row.statusText)).toEqual([
      'Closes soon, at 6\u00a0PM', 'Open until 8\u00a0PM', 'Closed since 5\u00a0PM',
    ])
    t.pass(30)
    expect(planner.whenCell.value.text).toBe('Now, 6:10\u00a0PM')
  })

  it('the list does not shuffle as the clock moves on; opened again it is in order', async () => {
    const t = await withList()
    const { planner } = t
    expect(planner.rows.value[0]!.venue.id).toBe(MARITIME.id)
    t.pass(5 * 60)
    expect(planner.rows.value[0]).toMatchObject({ venue: { id: MARITIME.id }, statusText: 'Closed since 5\u00a0PM' })
    planner.goTo('say')
    planner.goTo('pick')
    expect(planner.rows.value[0]!.venue.id).toBe(ART.id)
  })

  it('a zone that takes too long is not waited for; when it comes, only the times change', async () => {
    const t = setup()
    const zone = later<ReturnType<typeof makeContext>>()
    t.api.context.mockReturnValue(zone.promise)
    t.planner.setPlace(LISBON)
    t.planner.say('museums')
    await vi.advanceTimersByTimeAsync(ZONE_WAIT_MS - 1)
    expect(t.api.searchVenues).not.toHaveBeenCalled()
    await vi.advanceTimersByTimeAsync(1)
    expect(t.api.searchVenues.mock.calls[0]![0].localTime).toBe(`${DATE}T12:40`)
    pick(t.planner, ART, DESIGN)
    const { venues } = t.planner.shown.value!
    zone.resolve(makeContext({ timeZone: LISBON_ZONE }))
    await settle()
    expect(t.planner.localNow.value).toBe(`${DATE}T17:40`)
    expect(t.planner.shown.value!.venues).toBe(venues)
    // In order for that time: the maritime museum is shut by then.
    expect(t.planner.rows.value.map((row) => row.venue.id)).toEqual([ART.id, DESIGN.id, MARITIME.id])
    expect(t.planner.picks.value).toHaveLength(2)
    expect(t.api.searchVenues).toHaveBeenCalledTimes(1)
  })

  // 5:40 PM in Lisbon is 2:40 AM of the day after in Tokyo. 6 PM is still to come, whatever that clock says.
  it('aChosenTimeIsNotJudgedByTheWrongClock', async () => {
    const evening = atTime(`${DATE}T18:00`)
    const inTokyo = () => {
      const t = setup({ deviceZone: 'Asia/Tokyo' })
      const zone = later<ReturnType<typeof makeContext>>()
      t.api.context.mockReturnValue(zone.promise)
      t.planner.setPlace(LISBON)
      expect(t.planner.setWhen(evening)).toBe(true)
      return { ...t, zone }
    }
    // Known soon enough: it was waited for.
    const known = inTokyo()
    known.planner.say('museums')
    await vi.advanceTimersByTimeAsync(500)
    expect(known.api.searchVenues).not.toHaveBeenCalled()
    known.zone.resolve(makeContext({ timeZone: LISBON_ZONE }))
    await settle()
    expect(known.api.searchVenues.mock.calls[0]![0].localTime).toBe(evening.local)
    expect([known.planner.when.value, known.planner.message.value]).toEqual([evening, null])
    // Over by the clock that counts, it is said as ever.
    known.pass(60)
    known.planner.say('lunch')
    await settle()
    expect(known.planner.message.value?.text).toBe('6\u00a0PM has passed, so this is for now.')

    // Never known: the time stays as it was chosen, for a search and for a day.
    const unknown = inTokyo()
    unknown.planner.say('museums')
    await vi.advanceTimersByTimeAsync(ZONE_WAIT_MS)
    pick(unknown.planner, DESIGN, MARKET)
    unknown.planner.openDay()
    await vi.advanceTimersByTimeAsync(ZONE_WAIT_MS)
    expect(unknown.api.searchVenues.mock.calls[0]![0].localTime).toBe(evening.local)
    expect(lastPlan(unknown.api).localTime).toBe(evening.local)
    expect([unknown.planner.when.value, unknown.planner.message.value]).toEqual([evening, null])
  })

  it('where the device is needs no zone', async () => {
    const device = setup({ permission: 'granted' })
    device.api.context.mockReturnValue(new Promise(() => {}))
    device.planner.say('museums')
    await settle()
    expect(device.api.searchVenues.mock.calls[0]![0].localTime).toBe(`${DATE}T12:40`)
  })

  it('a zone that could not be fetched is asked for again by the next search', async () => {
    const t = setup()
    t.api.context.mockRejectedValueOnce(offline())
    t.planner.setPlace(LISBON)
    await settle()
    expect(t.planner.zone.value).toBeNull()
    t.planner.say('museums')
    await settle()
    expect(t.api.context).toHaveBeenCalledTimes(2)
    expect(t.api.searchVenues.mock.calls[0]![0].localTime).toBe(`${DATE}T17:40`)
  })

  it('anEmptyAnswerAboutTheClockIsAskedAgain', async () => {
    const t = setup()
    t.api.context.mockResolvedValueOnce(makeContext({ timeZone: null })).mockResolvedValueOnce(makeContext({ timeZone: null }))
    t.planner.setPlace(LISBON)
    await settle()
    // The weather was in it, and that is shown.
    expect([t.planner.zone.value, t.planner.weatherLine.value !== null]).toEqual([null, true])
    t.planner.say('museums')
    await settle()
    expect(t.api.context).toHaveBeenCalledTimes(2)
    pick(t.planner, ART, DESIGN)
    t.planner.openDay()
    await settle()
    expect(t.api.context).toHaveBeenCalledTimes(3)
    expect([t.planner.zone.value, lastPlan(t.api).localTime]).toEqual([LISBON_ZONE, `${DATE}T17:40`])

    // One that is known is not given up for an answer without one.
    const again = setup({ store: t.store, noZone: true })
    await settle()
    expect([again.api.context.mock.calls.length, again.planner.zone.value]).toEqual([1, LISBON_ZONE])
  })

  it('whoever sends a day gets the clock there, if it comes in time', async () => {
    const t = setup()
    t.api.context.mockResolvedValue(makeContext({ timeZone: null }))
    t.planner.setPlace(LISBON)
    t.planner.say('museums')
    await settle()
    pick(t.planner, ART, DESIGN)
    t.planner.openDay()
    await settle()
    const zone = later<ReturnType<typeof makeContext>>()
    t.api.context.mockReturnValue(zone.promise)
    let answer: string | null | undefined
    void t.planner.dayZone().then((known) => (answer = known))
    await vi.advanceTimersByTimeAsync(ZONE_WAIT_MS - 1)
    expect(answer).toBeUndefined()
    await vi.advanceTimersByTimeAsync(1)
    expect(answer).toBeNull()
    void t.planner.dayZone().then((known) => (answer = known))
    zone.resolve(makeContext({ timeZone: LISBON_ZONE }))
    await settle()
    expect(answer).toBe(LISBON_ZONE)
    const calls = t.api.context.mock.calls.length
    expect(await t.planner.dayZone()).toBe(LISBON_ZONE)
    expect(t.api.context).toHaveBeenCalledTimes(calls)
  })

  it('no zone in the answer, or one this browser does not know: the device\'s clock stands in', async () => {
    for (const timeZone of [null, 'Mars/Olympus_Mons']) {
      const t = setup()
      t.api.context.mockResolvedValue(makeContext({ timeZone }))
      t.planner.setPlace(LISBON)
      await settle()
      expect(t.planner.localNow.value).toBe(`${DATE}T12:40`)
      expect(t.planner.zoneDiffers.value).toBe(false)
    }
  })

  it('a day made on the wrong clock is out of date once the zone is known; one that reads the same is not', async () => {
    for (const [timeZone, changed] of [[LISBON_ZONE, true], ['America/Toronto', false]] as const) {
      const t = setup()
      const zone = later<ReturnType<typeof makeContext>>()
      t.api.context.mockReturnValue(zone.promise)
      t.planner.setPlace(SOHO)
      t.planner.say('museums')
      await vi.advanceTimersByTimeAsync(ZONE_WAIT_MS)
      pick(t.planner, ART, DESIGN)
      t.planner.openDay()
      await vi.advanceTimersByTimeAsync(ZONE_WAIT_MS)
      expect(t.planner.day.value).not.toBeNull()
      zone.resolve(makeContext({ timeZone }))
      await settle()
      expect(t.planner.dayChanged.value).toBe(changed)
      expect(t.api.planDay).toHaveBeenCalledTimes(1)
    }
  })

  it('asks for the weather and the clock of a place once', async () => {
    const t = await withList()
    t.planner.search('lunch')
    await settle()
    t.history.go(-1)
    t.planner.goTo('say')
    await settle()
    expect(t.api.context).toHaveBeenCalledTimes(1)
    // Not even by going back and forth between two places.
    t.planner.setPlace(LISBON)
    await settle()
    t.planner.setPlace(SOHO)
    await settle()
    expect(t.planner.zone.value).toBe(NEW_YORK_ZONE)
    expect(t.api.context).toHaveBeenCalledTimes(2)
    expect(t.planner.weatherLine.value).toBe('46°F and clear. Dark from 4:32\u00a0PM.')
    // It is about today.
    t.planner.setWhen(atTime('2026-12-24T10:00'))
    expect(t.planner.weatherLine.value).toBeNull()
  })
})

describe('another place', () => {
  /** Straight north of the nearest pick. */
  const north = (meters: number): NamedLocation => ({ lat: ART.location.lat + meters / PER_LAT_DEGREE, lng: ART.location.lng, label: 'North', city: null })

  it('aFarPlaceAsksFirst', async () => {
    const { planner, api } = await withDay()
    planner.goTo('pick')
    planner.openSheet('where')
    const before = { picks: planner.picks.value, day: planner.day.value, place: planner.place.value, searches: planner.searches.value }
    planner.setPlace(LISBON)
    await settle()
    expect(planner.sheet.value).toBe('newDay')
    expect(planner.pendingPlace.value).toEqual(LISBON)
    expect(planner.place.value).toBe(before.place)

    // No: nothing has changed.
    planner.keepDay()
    expect(planner.sheet.value).toBeNull()
    expect(planner.pendingPlace.value).toBeNull()
    expect({ picks: planner.picks.value, day: planner.day.value, place: planner.place.value, searches: planner.searches.value }).toEqual(before)
    expect(api.searchVenues).toHaveBeenCalledTimes(1)

    // Yes: a new day there, for the same words.
    planner.setPlace(LISBON)
    planner.startNewDay()
    await settle()
    expect(planner.picks.value).toEqual([])
    expect(planner.day.value).toBeNull()
    expect(planner.place.value).toBe(LISBON)
    expect(planner.sheet.value).toBeNull()
    expect(planner.searches.value.map((s) => [s.words, s.place])).toEqual([['museums', LISBON]])
  })

  it('100 km is near and 101 km is far', async () => {
    for (const [meters, asks] of [[99_990, false], [101_000, true]] as const) {
      const { planner } = await withList()
      pick(planner, ART)
      planner.setPlace(north(meters))
      expect(planner.pendingPlace.value !== null).toBe(asks)
      expect(pickNames(planner)).toEqual([ART.name])
    }
  })

  it('somebody who has travelled on and keeps their day stays with its area', async () => {
    const t = setup({ permission: 'granted' })
    t.planner.say('museums')
    await settle()
    pick(t.planner, ART)
    t.moveTo(LISBON)
    t.planner.search('lunch')
    expect(t.planner.pendingPlace.value).toMatchObject({ lat: LISBON.lat, lng: LISBON.lng })
    t.planner.keepDay()
    expect(t.planner.placeSource.value).toBe('typed')
    expect(t.stopWatch).toHaveBeenCalled()
    // Asked once: from here on the search is about that area.
    t.planner.search('lunch')
    await settle()
    expect(t.planner.pendingPlace.value).toBeNull()
    expect(t.planner.shown.value?.words).toBe('lunch')
  })

  it('without picks there is no question', async () => {
    const { planner, api } = await withList()
    planner.setPlace(LISBON)
    // The list of the other city is no stand-in while this one is looked for.
    expect(planner.shown.value).toBeNull()
    await settle()
    expect(planner.pendingPlace.value).toBeNull()
    expect(api.searchVenues.mock.lastCall![0]).toMatchObject({ query: 'museums', location: { label: LISBON.label } })
  })

  it('a place nearby keeps the picks and searches the same words there', async () => {
    const { planner, api } = await withDay()
    planner.goTo('pick')
    planner.openSheet('where')
    planner.setPlace(north(2_000))
    await settle()
    expect(planner.picks.value).toHaveLength(3)
    expect(api.searchVenues.mock.lastCall![0].query).toBe('museums')
    expect(planner.bar.value).toMatchObject({ kind: 'update', text: 'Update my day · 3 places' })
  })
})

describe('picking', () => {
  it('picksFromTwoSearchesArePlannedTogether', async () => {
    const { planner, api } = await withList()
    pick(planner, ART)
    planner.search('lunch')
    await settle()
    pick(planner, MARKET)
    expect(planner.earlierRows.value.map((row) => row.venue)).toEqual([ART])
    planner.openDay()
    await settle()
    expect(lastPlan(api)).toEqual({
      origin: { lat: SOHO.lat, lng: SOHO.lng, label: 'SoHo · New York' }, localTime: `${DATE}T12:40`, mode: 'walk', timeFormat: '12h',
      stops: [
        {
          id: ART.id, name: ART.name, kind: ART.kind, lat: ART.location.lat, lng: ART.location.lng, address: ART.address, knownFor: ART.knownFor, tryThis: ART.tryThis,
          hours: { status: 'open', alwaysOpen: false, today: [{ open: '10:00', close: '18:00' }] },
        },
        {
          id: MARKET.id, name: MARKET.name, kind: MARKET.kind, lat: MARKET.location.lat, lng: MARKET.location.lng, address: MARKET.address,
          knownFor: MARKET.knownFor, tryThis: MARKET.tryThis, hours: { status: 'open', alwaysOpen: false, today: [{ open: '08:00', close: '20:00' }] },
        },
      ],
    })
  })

  it('a day for another date is asked for with the hours of that date', async () => {
    const { planner, api } = await withList()
    const eve = makeVenue({ id: 'eve', hours: onDates(makeHours(), { '2026-12-24': [{ open: '10:00', close: '14:00' }] }) })
    pick(planner, eve, PARK)
    planner.setWhen(atTime('2026-12-24T09:00'))
    planner.openDay()
    await settle()
    expect(lastPlan(api).stops.map((stop) => stop.hours)).toEqual([
      { status: 'closed', alwaysOpen: false, today: [{ open: '10:00', close: '14:00' }] },
      { status: 'unknown', alwaysOpen: false, today: [] },
    ])
  })

  it('aNinthPickIsRefusedWithWords', async () => {
    const { planner } = await withList()
    const many = Array.from({ length: MAX_STOPS + 1 }, (_, i) => makeVenue({ id: `v${i}`, name: `Place ${i}` }))
    pick(planner, ...many.slice(0, MAX_STOPS))
    expect(planner.message.value).toBeNull()
    pick(planner, many[MAX_STOPS]!)
    expect(planner.picks.value).toHaveLength(MAX_STOPS)
    expect(planner.message.value).toMatchObject({ text: 'A day holds 8 places. Take one out first.' })
    // They are not in the list on screen, so there is a way to them.
    expect(planner.message.value!.action!.label).toBe('Show my places')
    planner.message.value!.action!.run()
    expect(planner.earlierOpen.value).toBe(true)
    expect(planner.message.value).toBeNull()
    // Taking one out needs no question.
    pick(planner, many[0]!)
    expect(planner.picks.value).toHaveLength(MAX_STOPS - 1)
  })

  it('anEarlierPlaceCanBePutBack', async () => {
    const { planner } = await withList()
    pick(planner, ART, DESIGN)
    // In the list on screen "Add" is still there, so there is nothing to say.
    pick(planner, DESIGN)
    expect(planner.message.value).toBeNull()
    pick(planner, DESIGN)
    planner.say('lunch')
    await settle()
    pick(planner, ART)
    expect(pickNames(planner)).toEqual([DESIGN.name])
    expect(planner.message.value).toMatchObject({ text: 'City Museum of Art taken out.', seconds: null })
    planner.undo()
    // At its old place, too.
    expect(pickNames(planner)).toEqual([ART.name, DESIGN.name])
    expect(planner.message.value).toBeNull()
  })

  it('a place that is shut then cannot be added', async () => {
    const { planner } = await withList()
    pick(planner, makeVenue({ id: 'shut', hours: makeHours([]) }))
    expect(planner.picks.value).toEqual([])
    // Too few for a day: there is nothing to open yet.
    pick(planner, ART)
    planner.openDay()
    expect(planner.screen.value).toBe('pick')
  })

  it('the bar says what is missing, then what comes next', async () => {
    const { planner } = await withList()
    expect(planner.bar.value).toEqual({ kind: 'none', text: 'Add 2 or more places to plan your day.', glows: false })
    expect(planner.canOpen.value).toEqual({ pick: true, day: false })
    pick(planner, ART)
    expect(planner.bar.value.text).toBe('1 place added. Add 1 more to plan your day.')
    expect(planner.announcement.value).toBe('City Museum of Art added. 1 place in your day.')
    pick(planner, DESIGN)
    expect(planner.bar.value).toEqual({ kind: 'plan', text: 'Plan my day · 2 places', glows: true })
    // "Add" of an open row glows instead.
    planner.openRow(MARITIME.id)
    expect(planner.bar.value.glows).toBe(false)
    planner.openRow(ART.id)
    expect(planner.bar.value.glows).toBe(true)
  })

  it('changedPicksMakeUpdate', async () => {
    const { planner } = await withDay({}, [ART, DESIGN])
    planner.goTo('pick')
    expect(planner.barKind.value).toBe('back')
    pick(planner, MARITIME)
    expect(planner.bar.value).toMatchObject({ kind: 'update', text: 'Update my day · 3 places' })
    // Out again: it is the day for these places again, whatever the order they were tapped in.
    pick(planner, MARITIME)
    expect(planner.bar.value).toMatchObject({ kind: 'back', text: 'Back to my day' })
    pick(planner, ART)
    expect(planner.bar.value).toMatchObject({ kind: 'update', text: 'Update my day · 1 place' })
    pick(planner, ART)
    expect(planner.barKind.value).toBe('back')
  })
})

describe('the day', () => {
  it('openingAChangedDayPlansFirst', async () => {
    const { planner, api, history } = await withDay({}, [ART, DESIGN])
    planner.goTo('pick')
    planner.openDay()
    // Nothing changed: nothing asked. Tapped again on the day itself, no second step either.
    planner.goTo('day')
    expect(steps(history)).toEqual(['say', 'pick1', 'day', 'pick1', 'day'])
    expect(api.planDay).toHaveBeenCalledTimes(1)
    planner.goTo('pick')
    // The line is the day's, not the list's.
    expect(planner.path.value).toBeNull()
    pick(planner, MARITIME)
    const answer = later<ReturnType<typeof answerPlan>>()
    api.planDay.mockReturnValueOnce(answer.promise)
    planner.openDay()
    await settle()
    expect(planner.screen.value).toBe('day')
    expect(planner.dayWork.value).toBe('making')
    expect(planner.mainAction.value).toEqual({ kind: 'stop', text: 'Stop' })
    answer.resolve(answerPlan(lastPlan(api)))
    await settle()
    expect(order(planner)).toHaveLength(3)
    expect(planner.dayChanged.value).toBe(false)
  })

  it('gone back to after a change, the old day says that it is one', async () => {
    const { planner, api, history } = await withDay({ touch: true }, [ART, DESIGN])
    planner.goTo('pick')
    pick(planner, MARITIME)
    history.go(-1)
    expect(planner.screen.value).toBe('day')
    expect(planner.mainAction.value).toEqual({ kind: 'update', text: 'Update my day · 3 places' })
    // Nor can it be changed by hand, for that would be sent as if it were this one.
    expect(planner.canEdit.value).toBe(false)
    planner.changeStay(ART.id, 15)
    await vi.advanceTimersByTimeAsync(EDIT_WAIT_MS)
    expect(api.planDay).toHaveBeenCalledTimes(1)
    planner.goTo('day')
    await settle()
    expect(order(planner)).toHaveLength(3)
  })

  it('reads as the design says', async () => {
    const { planner } = await withDay()
    expect(planner.announcement.value).toBe('Your day is ready. 3 stops, back at 4:20\u00a0PM.')
    expect(planner.dayTexts.value).toEqual({
      when: 'Wed, Dec 23, 12:40 – 4:20\u00a0PM', summary: '3 stops, 40 min walking. 46°F, dark from 4:32\u00a0PM.', leave: 'Leave SoHo at 12:40\u00a0PM',
      leaveNote: null, back: 'Back in SoHo at 4:20\u00a0PM', backLeg: { minutes: 10, meters: 800 }, late: null, title: 'A day out, Dec 23',
    })
    expect(planner.stopRows.value[1]).toMatchObject({
      number: 2, time: '2 – 3\u00a0PM', stay: 60, stayText: '1 h here, open until 8\u00a0PM', leg: { minutes: 10, meters: 800, text: '10 min walk, 0.5 mi' },
      dim: false, done: false, warning: null, canGoEarlier: true, canGoLater: true, canStayLonger: true, canStayShorter: true,
    })
    expect(planner.path.value).toHaveLength(5)
    expect(planner.mapPoints.value).toHaveLength(4)
  })

  it('follows the roads where the server knows them', async () => {
    const { planner, api } = await withList()
    // Three points of Google's own example for its encoding.
    api.planDay.mockImplementationOnce(async (request) => ({ ...answerPlan(request), encodedPolyline: '_p~iF~ps|U_ulLnnqC_mqNvxq`@' }))
    pick(planner, ART, PARK)
    planner.openDay()
    await settle()
    expect(planner.path.value).toHaveLength(3)
    // Changed by hand, nobody knows the roads yet.
    planner.goFirst(PARK.id)
    expect(planner.path.value).toHaveLength(4)
    expect(planner.stopRows.value.map((row) => row.stayText)).toEqual(['1 h here, hours unknown', '1 h here, open until 6\u00a0PM'])
  })

  it('leaving later than asked is explained', async () => {
    const { planner } = await withList()
    pick(planner, DESIGN, ART)
    planner.setWhen(atTime('2026-12-24T09:00'))
    planner.openDay()
    await settle()
    expect(planner.dayTexts.value).toMatchObject({ leave: 'Leave SoHo at 10:50\u00a0AM', leaveNote: 'No need to go sooner: it opens at 11\u00a0AM.', summary: '2 stops, 30 min walking.' })
    // The person asked for 9 AM and it is still that day: nothing is out of date.
    expect(planner.dayChanged.value).toBe(false)
  })

  it('aFailedPlanKeepsTheOldDay', async () => {
    const { planner, api } = await withDay()
    const day = planner.day.value
    planner.goTo('pick')
    pick(planner, MARITIME)
    planner.setWhen(atTime('2026-12-24T10:00'))
    api.planDay.mockRejectedValueOnce(offline())
    planner.openDay()
    await settle()
    expect(planner.day.value).toBe(day)
    expect(planner.problem.value).toEqual({ title: "I couldn't plan your day.", text: 'You seem to be offline.', boxed: true })
    expect(planner.mainAction.value).toEqual({ kind: 'retry', text: 'Try again' })
    planner.retry()
    await settle()
    expect(planner.problem.value).toBeNull()
    expect(planner.day.value!.response.date).toBe('2026-12-24')
  })

  it('aFailedNewTimePutsTheSettingBack', async () => {
    const { planner, api } = await withDay()
    const day = planner.day.value
    for (const change of [() => planner.setWhen(atTime('2026-12-24T10:00')), () => planner.setDayMode('drive')]) {
      api.planDay.mockRejectedValueOnce(offline())
      change()
      await settle()
      expect(planner.day.value).toBe(day)
      expect(planner.dayChanged.value).toBe(false)
      expect(planner.when.value).toEqual({ kind: 'now' })
      expect(planner.mode.value).toBe('walk')
      // Its buttons are all there: it can be shared and changed as before.
      expect(planner.canEdit.value).toBe(true)
      expect(planner.problem.value).toBeNull()
      expect(planner.mainAction.value?.kind).toBe('share')
      expect(planner.message.value?.text).toBe("That change didn't work. You seem to be offline. Your day is as it was.")
    }
    // The same change once more.
    planner.message.value!.retry!()
    await settle()
    expect(planner.day.value!.response.mode).toBe('drive')
    expect(planner.message.value).toBeNull()
  })

  it('tryAgainIsForTheTimeThatWasChosen', async () => {
    for (const [change, wanted] of [
      [(p: Planner) => void p.setWhen(atTime('2026-12-24T10:00')), { date: '2026-12-24', mode: 'walk' }],
      [(p: Planner) => p.setDayMode('drive'), { date: DATE, mode: 'drive' }],
    ] as const) {
      const { planner, api, history } = await withDay()
      planner.goTo('pick')
      pick(planner, MARITIME)
      history.go(-1)
      // Back on the old day, with a place more than it has.
      expect([planner.screen.value, planner.dayChanged.value]).toEqual(['day', true])
      api.planDay.mockRejectedValueOnce(offline())
      change(planner)
      await settle()
      expect(planner.problem.value?.title).toBe("I couldn't plan your day.")
      expect(planner.mainAction.value).toEqual({ kind: 'retry', text: 'Try again' })
      planner.retry()
      await settle()
      expect(planner.day.value!.response).toMatchObject(wanted)
      expect(order(planner)).toHaveLength(4)
      expect(planner.dayChanged.value).toBe(false)
    }
  })

  it('a chosen time that had passed when the plan failed is spoken of once it works', async () => {
    const t = await withList()
    t.planner.setWhen(atTime(`${DATE}T13:00`))
    pick(t.planner, ART, DESIGN)
    t.pass(45)
    t.api.planDay.mockRejectedValueOnce(offline())
    t.planner.openDay()
    await settle()
    expect(t.planner.message.value).toBeNull()
    t.planner.retry()
    await settle()
    expect(t.planner.day.value!.asked).toBe(`${DATE}T13:25`)
    expect(t.planner.message.value?.text).toBe('1\u00a0PM has passed, so this is for now.')
  })

  it('"Start from now" that failed can be tried again', async () => {
    const t = await withDay()
    t.pass(60)
    t.api.planDay.mockRejectedValueOnce(offline())
    t.planner.startFromNow()
    await settle()
    expect(t.planner.dayTexts.value!.late).toBe('This day was to start at 12:40\u00a0PM.')
    t.planner.message.value!.retry!()
    await settle()
    expect(t.planner.day.value!.asked).toBe(`${DATE}T13:40`)
  })

  it('a first day that fails goes back to the list and says so there', async () => {
    for (const async of [false, true]) {
      const { planner, api, history } = await withList({ history: fakeHistory({ async }) })
      pick(planner, ART, DESIGN)
      api.planDay.mockRejectedValueOnce(broken())
      planner.openDay()
      await settle()
      expect(planner.screen.value).toBe('pick')
      expect(planner.problem.value?.title).toBe("I couldn't plan your day.")
      expect(planner.picks.value).toHaveLength(2)
      expect(steps(history)).toEqual(['say', 'pick1'])
      planner.retry()
      await settle()
      expect(planner.screen.value).toBe('day')
      expect(planner.day.value).not.toBeNull()
    }
  })

  it('aStoppedReplanPutsTheSettingBack', async () => {
    const { planner, api, history } = await withDay()
    const day = planner.day.value
    api.planDay.mockReturnValue(new Promise(() => {}))
    planner.openSheet('when')
    planner.setWhen(atTime('2026-12-24T10:00'))
    await settle()
    planner.stop()
    expect(planner.when.value).toEqual({ kind: 'now' })
    expect(planner.message.value?.text).toBe('Nothing changed.')
    planner.setDayMode('drive')
    await settle()
    expect(planner.mode.value).toBe('drive')
    planner.stop()
    expect(planner.mode.value).toBe('walk')
    expect(planner.day.value).toBe(day)
    expect(planner.dayChanged.value).toBe(false)
    expect(steps(history)).toEqual(['say', 'pick1', 'day'])
  })

  it('stopIsForTheOldDayOnly: a time chosen for other places stays', async () => {
    const { planner, api, history } = await withDay()
    planner.goTo('pick')
    pick(planner, MARITIME)
    planner.setWhen(atTime('2026-12-24T10:00'))
    history.go(-1)
    expect(planner.mainAction.value).toEqual({ kind: 'update', text: 'Update my day · 4 places' })
    api.planDay.mockReturnValueOnce(new Promise(() => {}))
    void planner.makeDay()
    await settle()
    planner.stop()
    expect(planner.message.value?.text).toBe('Nothing changed.')
    expect(planner.when.value).toEqual(atTime('2026-12-24T10:00'))
    void planner.makeDay()
    await settle()
    expect(lastPlan(api).localTime).toBe('2026-12-24T10:00')
    expect(order(planner)).toHaveLength(4)
  })

  it('stopping an update from the list goes back to it, with what was changed', async () => {
    const { planner, api } = await withDay({}, [ART, DESIGN])
    planner.goTo('pick')
    pick(planner, MARITIME)
    planner.setWhen(atTime('2026-12-24T10:00'))
    api.planDay.mockReturnValueOnce(new Promise(() => {}))
    planner.openDay()
    await settle()
    planner.stop()
    expect(planner.screen.value).toBe('pick')
    expect(planner.picks.value).toHaveLength(3)
    expect(planner.when.value).toEqual(atTime('2026-12-24T10:00'))
    expect(planner.barKind.value).toBe('update')
  })

  it('threeQuickTapsSendOnePlan', async () => {
    const { planner, api } = await withDay()
    planner.changeStay(ART.id, 15)
    await vi.advanceTimersByTimeAsync(EDIT_WAIT_MS - 1)
    planner.changeStay(ART.id, 15)
    planner.changeStay(ART.id, 15)
    expect(planner.stopRows.value[0]).toMatchObject({ stay: 105, dim: true })
    expect(planner.message.value?.text).toBe('1 h 45 min at City Museum of Art.')
    await vi.advanceTimersByTimeAsync(EDIT_WAIT_MS - 1)
    expect(api.planDay).toHaveBeenCalledTimes(1)
    expect(planner.dayWork.value).toBe('measuring')
    await vi.advanceTimersByTimeAsync(1)
    expect(api.planDay).toHaveBeenCalledTimes(2)
    // Every stay goes along, and no model is asked; the start is the one that was asked for.
    expect(lastPlan(api)).toMatchObject({ keepOrder: true, localTime: `${DATE}T12:40` })
    expect(lastPlan(api).stops.map((stop) => [stop.id, stop.dwellMinutes])).toEqual([[ART.id, 105], [DESIGN.id, 60], [MARKET.id, 60]])
    expect(planner.message.value?.text).toBe('1 h 45 min at City Museum of Art. Back at 5:05\u00a0PM.')
    expect(planner.stopRows.value.every((row) => !row.dim)).toBe(true)
  })

  it('a tap while the last one is being worked out takes its place', async () => {
    const { planner, api } = await withDay()
    const slow = later<ReturnType<typeof answerPlan>>()
    api.planDay.mockReturnValueOnce(slow.promise)
    planner.changeStay(ART.id, 15)
    await vi.advanceTimersByTimeAsync(EDIT_WAIT_MS)
    planner.changeStay(ART.id, 15)
    slow.resolve(answerPlan(lastPlan(api)))
    await vi.advanceTimersByTimeAsync(EDIT_WAIT_MS)
    expect(planner.stopRows.value[0]!.stay).toBe(90)
    // Undo goes back to before the first of them: that is the last day anybody confirmed.
    planner.undo()
    expect(planner.stopRows.value[0]!.stay).toBe(60)
  })

  it('aHandMadeOrderIsKept', async () => {
    const { planner, api } = await withDay()
    planner.goFirst(MARKET.id)
    expect(planner.message.value?.text).toBe('Market Hall is now stop 1.')
    await vi.advanceTimersByTimeAsync(EDIT_WAIT_MS)
    planner.changeStay(DESIGN.id, -15)
    await vi.advanceTimersByTimeAsync(EDIT_WAIT_MS)
    const mine = [MARKET.name, ART.name, DESIGN.name]
    expect(order(planner)).toEqual(mine)
    // The notes were not sent again, and are still there.
    expect(planner.stopRows.value[0]!.stop.note).toBe('About Market Hall.')

    planner.setDayMode('drive')
    await settle()
    expect(lastPlan(api)).toMatchObject({ keepOrder: true, mode: 'drive' })
    planner.setWhen(atTime('2026-12-24T10:00'))
    await settle()
    expect(lastPlan(api)).toMatchObject({ keepOrder: true, localTime: '2026-12-24T10:00' })
    expect(order(planner)).toEqual(mine)
    expect(lastPlan(api).stops[2]!.dwellMinutes).toBe(45)

    // Another place: the server finds the order again, and the stays that were set stay.
    planner.goTo('pick')
    pick(planner, MARITIME)
    planner.openDay()
    await settle()
    expect(lastPlan(api)).not.toHaveProperty('keepOrder')
    expect(lastPlan(api).stops.map((stop) => [stop.id, stop.dwellMinutes])).toEqual([
      [ART.id, undefined], [DESIGN.id, 45], [MARKET.id, undefined], [MARITIME.id, undefined],
    ])
    expect(planner.day.value!.own).toBe(false)
  })

  it('a stay that was cut is sent as it was meant, and a longer one is not offered', async () => {
    const { planner, api } = await withList()
    const early = makeVenue({ id: 'early', name: 'Early', hours: makeHours([{ open: '10:00', close: '13:20' }]) })
    pick(planner, early, DESIGN)
    planner.openDay()
    await settle()
    expect(planner.stopRows.value[0]).toMatchObject({ stay: 30, canStayLonger: false, stayText: '30 min here, open until 1:20\u00a0PM' })
    planner.changeStay('early', 15)
    expect(planner.dayWork.value).toBe('none')
    planner.moveStop('early', 1)
    await vi.advanceTimersByTimeAsync(EDIT_WAIT_MS)
    expect(lastPlan(api).stops.find((stop) => stop.id === 'early')!.dwellMinutes).toBe(60)
  })

  it('stays go from 15 minutes to 8 hours', async () => {
    const { planner } = await withDay()
    for (let i = 0; i < 40; i++) planner.changeStay(ART.id, -15)
    expect(planner.stopRows.value[0]).toMatchObject({ stay: 15, canStayShorter: false })
    for (let i = 0; i < 40; i++) planner.changeStay(ART.id, 15)
    expect(planner.stopRows.value[0]).toMatchObject({ stay: 480, canStayLonger: false })
    await vi.advanceTimersByTimeAsync(EDIT_WAIT_MS)
    planner.dismissMessage()
    planner.changeStay(ART.id, 15)
    expect(planner.dayWork.value).toBe('none')
    expect(planner.message.value).toBeNull()
  })

  it('what cannot be is not sent', async () => {
    const { planner, api } = await withDay()
    planner.moveStop(ART.id, -1)
    planner.moveStop(MARKET.id, 1)
    planner.goFirst(ART.id)
    planner.removeStop('nobody')
    expect(planner.dayWork.value).toBe('none')
    expect(planner.message.value).toBeNull()
    await vi.advanceTimersByTimeAsync(EDIT_WAIT_MS)
    expect(api.planDay).toHaveBeenCalledTimes(1)
  })

  it('an open stop that is taken out closes with it', async () => {
    const { planner, history } = await withDay()
    planner.openStop(DESIGN.id)
    expect(planner.stopRows.value[1]!.open).toBe(true)
    planner.removeStop(DESIGN.id)
    expect(planner.editStopId.value).toBeNull()
    expect(steps(history)).toEqual(['say', 'pick1', 'day'])
    expect(order(planner)).toEqual([ART.name, MARKET.name])
  })

  it('undoAsksNothing', async () => {
    const { planner, api } = await withDay()
    const before = { day: planner.day.value, picks: planner.picks.value }
    planner.removeStop(DESIGN.id)
    expect(planner.message.value?.text).toBe('Museum of Design removed.')
    // The two others were never next to each other: nobody knows the way yet. The way to the first is known.
    expect(planner.stopRows.value.map((row) => row.leg?.minutes ?? null)).toEqual([10, null])
    await vi.advanceTimersByTimeAsync(EDIT_WAIT_MS)
    expect(planner.message.value?.text).toBe('Museum of Design removed. Back at 3:10\u00a0PM.')
    expect(pickNames(planner)).toEqual([ART.name, MARKET.name])
    planner.undo()
    await vi.advanceTimersByTimeAsync(EDIT_WAIT_MS)
    expect(api.planDay).toHaveBeenCalledTimes(2)
    expect(planner.day.value).toBe(before.day)
    expect(planner.picks.value).toBe(before.picks)
    // Undone before it was sent: nothing is being worked out any more.
    planner.removeStop(DESIGN.id)
    planner.undo()
    expect(planner.dayWork.value).toBe('none')
    await vi.advanceTimersByTimeAsync(EDIT_WAIT_MS)
    expect(api.planDay).toHaveBeenCalledTimes(2)
    planner.goTo('pick')
    expect(planner.rows.value.find((row) => row.venue.id === DESIGN.id)?.picked).toBe(true)
    expect(planner.barKind.value).toBe('back')
  })

  it('aFailedChangeGoesBack', async () => {
    const { planner, api } = await withDay()
    const before = { day: planner.day.value, picks: planner.picks.value }
    api.planDay.mockRejectedValueOnce(offline())
    planner.removeStop(DESIGN.id)
    await vi.advanceTimersByTimeAsync(EDIT_WAIT_MS)
    expect(planner.message.value).toMatchObject({ text: "That change didn't work. Your day is as it was.", seconds: null })
    expect(planner.day.value).toBe(before.day)
    expect(planner.picks.value).toBe(before.picks)
    planner.message.value!.retry!()
    await settle()
    expect(order(planner)).toEqual([ART.name, MARKET.name])
    expect(planner.message.value?.text).toBe('Museum of Design removed. Back at 3:10\u00a0PM.')
  })

  it('removingTheLastStopEmptiesTheDay', async () => {
    const { planner, api } = await withDay({}, [ART, DESIGN])
    planner.removeStop(DESIGN.id)
    await vi.advanceTimersByTimeAsync(EDIT_WAIT_MS)
    // One stop is still a day.
    expect(order(planner)).toEqual([ART.name])
    planner.openStop(ART.id)
    planner.removeStop(ART.id)
    expect(planner.screen.value).toBe('pick')
    expect(planner.day.value).toBeNull()
    expect(planner.picks.value).toEqual([])
    expect(planner.message.value).toMatchObject({ text: 'City Museum of Art removed. Your day is empty.', seconds: null })
    planner.undo()
    expect(planner.screen.value).toBe('day')
    expect(order(planner)).toEqual([ART.name])
    expect(pickNames(planner)).toEqual([ART.name])
    await vi.advanceTimersByTimeAsync(EDIT_WAIT_MS)
    expect(api.planDay).toHaveBeenCalledTimes(2)
  })

  it('theDayNeverChangesByItself', async () => {
    const t = await withDay()
    const { response } = t.planner.day.value!
    t.pass(20)
    expect(t.planner.startLate.value).toBe(false)
    t.pass(1)
    expect(t.planner.startLate.value).toBe(true)
    expect(t.planner.dayTexts.value!.late).toBe('This day was to start at 12:40\u00a0PM.')
    t.pass(159)
    await settle()
    expect(t.planner.day.value!.response).toBe(response)
    expect(t.planner.dayChanged.value).toBe(false)
    expect(t.api.planDay).toHaveBeenCalledTimes(1)

    t.planner.startFromNow()
    await settle()
    expect(lastPlan(t.api).localTime).toBe(`${DATE}T15:40`)
    expect(t.planner.startLate.value).toBe(false)
  })

  it('a day that is under way is not late', async () => {
    const t = await withDay()
    t.planner.setOff()
    t.pass(60)
    expect(t.planner.startLate.value).toBe(false)
  })

  it('theNextStopFollowsTheClock', async () => {
    // 12:50 to 1:50 PM, 2 to 3 PM, 3:10 to 4:10 PM.
    const t = await withDay({ touch: true })
    const { planner } = t
    expect(planner.nextStop.value).toBe(1)
    expect(planner.mainAction.value).toMatchObject({ kind: 'directions', text: 'Directions to stop 1', name: ART.name, number: 1 })
    t.pass(60) // 1:40 PM: still there
    expect(planner.nextStop.value).toBe(1)
    t.pass(15) // 1:55 PM: between the two
    expect(planner.nextStop.value).toBe(2)
    t.pass(120) // 3:55 PM
    expect(planner.nextStop.value).toBe(3)
    t.pass(20) // 4:15 PM: all over
    expect(planner.nextStop.value).toBeNull()
    expect(planner.mainAction.value).toMatchObject({ kind: 'directionsBack', text: 'Directions back to SoHo' })
    // The next morning nobody is on the way back any more.
    t.pass(14 * 60)
    expect(planner.mainAction.value).toEqual({ kind: 'newDay', text: 'Plan a new day' })
  })

  it('the next stop past midnight', async () => {
    const late = [makeVenue({ id: 'bar', name: 'Bar', hours: makeHours([{ open: '18:00', close: '03:00' }]) }), makeVenue({ id: 'club', name: 'Club', hours: makeHours([{ open: '20:00', close: '05:00' }]) })]
    // 22:40 in New York; the stops are 22:50 to 23:50 and 00:00 to 01:00.
    const t = await withDay({ now: new Date('2026-12-24T03:40:00Z') }, late)
    expect(t.planner.day.value!.response.stops.map((s) => s.arrive)).toEqual(['22:50', '00:00'])
    expect(t.planner.nextStop.value).toBe(1)
    t.pass(75) // 23:55
    expect(t.planner.nextStop.value).toBe(2)
    t.pass(60) // 00:55 on the 24th
    expect(t.planner.nextStop.value).toBe(2)
    t.pass(10)
    expect(t.planner.nextStop.value).toBeNull()
  })

  it('aDayThatSetsOffBeforeMidnightIsReadRight', async () => {
    const BAR = makeVenue({ id: 'bar', name: 'Night Bar', hours: UNKNOWN_HOURS })
    const t = await withDay({ touch: true, now: new Date('2026-12-24T04:55:00Z') }, [PARK, BAR])
    const { planner } = t
    expect(planner.day.value!.response).toMatchObject({ date: DATE, startTime: '23:55' })
    expect(planner.stopRows.value.map((row) => row.time)).toEqual(['12:05 – 1:05\u00a0AM', '1:15 – 2:15\u00a0AM'])
    expect(planner.nextStop.value).toBe(1)
    expect(planner.mainAction.value).toMatchObject({ kind: 'directions', number: 1 })
    planner.setOff()
    t.pass(15)
    expect(planner.localNow.value).toBe('2026-12-24T00:10')
    expect([planner.dayOver.value, planner.nextStop.value]).toEqual([false, 1])
    expect(planner.stopRows.value.map((row) => row.done)).toEqual([false, false])
    t.pass(60)
    expect(planner.mainAction.value).toMatchObject({ kind: 'directions', number: 2 })
    expect(planner.stopRows.value.map((row) => row.done)).toEqual([true, false])
    t.pass(110)
    expect(planner.localNow.value).toBe('2026-12-24T03:00')
    expect(planner.mainAction.value).toEqual({ kind: 'newDay', text: 'Plan a new day' })
  })

  it('before the day, and at a computer, the next thing is to share it', async () => {
    const desk = await withDay()
    expect(desk.planner.mainAction.value).toEqual({ kind: 'share', text: 'Share this day' })
    const phone = await withDay({ touch: true })
    phone.planner.setWhen(atTime(`${DATE}T15:00`))
    await settle()
    expect(phone.planner.mainAction.value?.kind).toBe('share')
    phone.pass(20) // 1 PM, two hours before
    expect(phone.planner.mainAction.value?.kind).toBe('directions')
  })

  it('directions start from the typed place before setting off, and from the phone on the way', async () => {
    const t = await withDay({ touch: true })
    const url = () => new URL((t.planner.mainAction.value as { url: string }).url).searchParams
    expect(url().get('origin')).toBe(`${SOHO.lat},${SOHO.lng}`)
    expect(url().get('travelmode')).toBe('walking')
    t.pass(75)
    expect(url().has('origin')).toBe(false)
    expect(new URL(t.planner.stopRows.value[1]!.directions).searchParams.get('origin')).toBe(`${ART.location.lat},${ART.location.lng}`)
  })

  it('a warning comes with the one thing that puts it right', async () => {
    const { planner } = await withList()
    const noon = makeVenue({ id: 'noon', name: 'Shuts at 1:30', hours: makeHours([{ open: '10:00', close: '13:30' }]) })
    pick(planner, ART, noon)
    planner.openDay()
    await settle()
    expect(planner.stopRows.value[1]).toMatchObject({ warning: 'Likely closed when you get there.', warningFix: 'goFirst', stayText: '1 h here' })
    planner.goFirst('noon')
    // Old times, old warnings: neither is shown as if it still held.
    expect(planner.stopRows.value.map((row) => row.warning)).toEqual([null, null])
    await vi.advanceTimersByTimeAsync(EDIT_WAIT_MS)
    expect(planner.stopRows.value.every((row) => row.warning === null)).toBe(true)
  })

  it('is sent to the group when it is not what the group sees', async () => {
    const { planner } = await withDay({ touch: true })
    planner.groupPlan.value = { plan: null, lastDay: null }
    expect(planner.mainAction.value).toEqual({ kind: 'sendToGroup', text: 'Send the new day to the group' })
    const stops = planner.day.value!.response.stops.map((s) => ({ name: s.name, kind: s.kind, lat: s.location.lat, lng: s.location.lng, arrive: s.arrive, depart: s.depart }))
    planner.groupPlan.value = { plan: { date: DATE, mode: 'walk', timeZone: NEW_YORK_ZONE, stops }, lastDay: null }
    expect(planner.mainAction.value?.kind).toBe('directions')
    planner.changeStay(ART.id, 15)
    await vi.advanceTimersByTimeAsync(EDIT_WAIT_MS)
    expect(planner.mainAction.value?.kind).toBe('sendToGroup')
  })

  it('aDayLongBeforeTheTripIsNotForTheGroup', async () => {
    const { planner } = await withDay({ touch: true })
    const trip = (date: string) => (planner.groupPlan.value = { plan: { date, mode: 'walk', timeZone: NEW_YORK_ZONE, stops: [{ name: 'Belém Tower', lat: 38.6916, lng: -9.216 }] }, lastDay: '2027-01-02' })
    // A summer trip that was started in spring, and a Saturday in between.
    trip('2026-12-31')
    expect(planner.mainAction.value?.kind).toBe('directions')
    trip('2026-12-30')
    expect(planner.mainAction.value?.kind).toBe('sendToGroup')
  })

  it('aDayLongAfterTheTripIsPlannedAlone', async () => {
    const { planner } = await withDay({ touch: true })
    const until = (lastDay: string | null) => {
      planner.groupPlan.value = { plan: null, lastDay }
      return planner.mainAction.value?.kind
    }
    expect([until('2026-12-15'), until('2026-12-16'), until('2026-12-28'), until(null)]).toEqual(['directions', 'sendToGroup', 'sendToGroup', 'sendToGroup'])
  })

  it('theNextDayIsPlannedForTheNextDay', async () => {
    const next = atTime('2026-12-24T10:00')
    const t = await withDay()
    // A day that is still to come is not touched.
    expect(t.planner.makeRoom(next)).toBe(false)
    expect([t.planner.day.value !== null, t.planner.when.value]).toEqual([true, { kind: 'now' }])
    t.pass(20 * 60)
    expect(t.planner.makeRoom(next)).toBe(true)
    expect([t.planner.day.value, t.planner.when.value]).toEqual([null, next])
    // Without one there is nothing to make room for, and the time counts all the same.
    const empty = await withList()
    empty.planner.makeRoom(next)
    expect(empty.planner.when.value).toEqual(next)
    empty.planner.makeRoom()
    expect(empty.planner.when.value).toEqual(next)
  })

  it('aDayThatIsOverMakesRoomForTheNext', async () => {
    const t = await withDay()
    expect(t.planner.makeRoom()).toBe(false)
    expect(t.planner.day.value).not.toBeNull()
    t.pass(20 * 60)
    expect(t.planner.makeRoom()).toBe(true)
    expect([t.planner.day.value, t.planner.picks.value, t.planner.screen.value]).toEqual([null, [], 'say'])
    // There was none: nothing to say about it.
    t.planner.dismissMessage()
    expect(t.planner.makeRoom()).toBe(false)
    expect(t.planner.message.value).toBeNull()
  })
})

describe('sharing the day', () => {
  it('a link holds the stops and times, never where the day starts, and is made once', async () => {
    const { planner, api } = await withDay()
    const link = await planner.makeLink()
    expect(link).toMatchObject({ url: 'https://odyssey.example/p/K7M2PQ4TXH', until: 'Jan 22' })
    const [title, plan] = api.sharePlanLink.mock.calls[0] as unknown as [string, object]
    expect(title).toBe('A day out, Dec 23')
    expect(plan).toMatchObject({ date: DATE, mode: 'walk', timeZone: NEW_YORK_ZONE })
    expect(JSON.stringify(plan)).not.toContain(String(SOHO.lat))
    await planner.makeLink()
    expect(api.sharePlanLink).toHaveBeenCalledTimes(1)
    // Another day is another link.
    planner.changeStay(ART.id, 15)
    await vi.advanceTimersByTimeAsync(EDIT_WAIT_MS)
    await planner.makeLink()
    expect(api.sharePlanLink).toHaveBeenCalledTimes(2)
  })

  it('theTitleDoesNotSayWhereTheDayStarts', async () => {
    const { planner } = await withDay()
    expect(planner.placeName.value).toBe('SoHo')
    expect(planner.dayTexts.value!.title).not.toContain('SoHo')
    // The person's own page does say it.
    expect(planner.dayTexts.value!.leave).toContain('SoHo')
  })

  it('two quick taps ask once', async () => {
    const { planner, api } = await withDay()
    void planner.makeLink()
    void planner.makeLink()
    void planner.savePdf()
    void planner.savePdf()
    await settle()
    expect([api.sharePlanLink.mock.calls.length, api.planPdf.mock.calls.length]).toEqual([1, 1])
  })

  it('a link or a PDF that did not work says so, and can be tried again', async () => {
    const { planner, api, saveFile } = await withDay()
    api.sharePlanLink.mockRejectedValueOnce(offline())
    expect(await planner.makeLink()).toBeNull()
    expect(planner.message.value).toMatchObject({ text: "I couldn't make the link. You seem to be offline.", seconds: null })
    // Links are counted together with searches. It says how long to wait, not "now".
    api.sharePlanLink.mockRejectedValueOnce(tooMany(40))
    await planner.makeLink()
    expect(planner.message.value?.text).toBe("I couldn't make the link. That was a lot of searches in a minute. You can try again in 40 seconds.")
    api.planPdf.mockRejectedValueOnce(broken())
    await planner.savePdf()
    expect(planner.message.value?.text).toBe("I couldn't make the PDF. Something went wrong on our side.")
    planner.message.value!.retry!()
    await settle()
    expect(saveFile).toHaveBeenCalledWith(expect.any(Blob), 'odyssey-day-plan-2026-12-23.pdf')
    expect(api.planPdf).toHaveBeenLastCalledWith({ units: 'imperial', timeFormat: '12h', locationLabel: 'SoHo, New York', plan: planner.day.value!.response })
    expect(planner.message.value).toBeNull()
  })
})

describe('the way back', () => {
  it('backShowsTheListBefore', async () => {
    const { planner, history, api } = await withList()
    const near: NamedLocation = { lat: 40.758, lng: -73.985, label: 'Midtown · New York', city: 'New York' }
    planner.setReach({ mode: 'drive', minutes: 20 })
    await settle()
    planner.setPlace(near)
    await settle()
    planner.search('lunch')
    await settle()
    planner.setWhen(atTime('2026-12-24T10:00'))
    const calls = api.searchVenues.mock.calls.length
    const state = () => [planner.wordsOnScreen.value, planner.placeName.value, planner.howFarText.value]
    expect(state()).toEqual(['lunch', 'Midtown', '20 min drive'])
    history.go(-1)
    expect(state()).toEqual(['museums', 'Midtown', '20 min drive'])
    history.go(-1)
    expect(state()).toEqual(['museums', 'SoHo', '20 min drive'])
    history.go(-1)
    expect(state()).toEqual(['museums', 'SoHo', '30 min walk'])
    // The time has nothing to do with the list.
    expect(planner.when.value).toEqual(atTime('2026-12-24T10:00'))
    expect(api.searchVenues).toHaveBeenCalledTimes(calls)
    history.go(-1)
    expect(planner.screen.value).toBe('say')
    history.go(-1)
    expect(history.left).toBe(true)
  })

  it('goes from a sheet over an open stop to the question in five steps, and no screen comes twice', async () => {
    for (const async of [false, true]) {
      const { planner, history } = await withList({ history: fakeHistory({ async }) })
      planner.search('lunch')
      await settle()
      pick(planner, ART, MARKET)
      planner.openDay()
      await settle()
      planner.openStop(ART.id)
      const seen: string[] = []
      while (!history.left) {
        seen.push(`${planner.screen.value}${planner.screen.value === 'pick' ? planner.current.value!.words : ''}${planner.editStopId.value ? '+' : ''}`)
        history.go(-1)
        await settle()
      }
      expect(seen).toEqual(['day+', 'day', 'picklunch', 'pickmuseums', 'say'])
    }
  })

  it('entriesHoldNoWordsAndNoPlace', async () => {
    const t = await withDay({ permission: 'granted' })
    const { planner, history } = t
    planner.openStop(ART.id)
    planner.goTo('pick')
    planner.openRow(MARITIME.id)
    planner.openSheet('where')
    await planner.typePlace('Lisbon')
    planner.startNewDay()
    await settle()
    planner.openSheet('menu')
    expect(history.entries.length).toBeGreaterThan(4)
    for (const entry of history.entries) {
      expect(Object.keys(entry!).sort()).toEqual(['edit', 'n', 'open', 'run', 'screen', 'sheet'])
      expect(SCREENS).toContain(entry!.screen)
      expect([null, ...SHEETS]).toContain(entry!.sheet)
      expect(typeof entry!.open).toBe('boolean')
      expect(typeof entry!.edit).toBe('boolean')
      expect(Number.isInteger(entry!.n) && entry!.n < 100).toBe(true)
      expect(Number.isInteger(entry!.run) && entry!.run < 1_000_000).toBe(true)
    }
  })

  it('entriesOfAnEarlierLoadAreSkipped', async () => {
    const history = fakeHistory()
    const before = await withList({ history, run: 1 })
    before.planner.search('lunch')
    await settle()
    // Loaded again. The history is still there; the lists are not.
    const { planner } = setup({ history, run: 2 })
    expect(planner.screen.value).toBe('say')
    planner.setPlace(SOHO)
    planner.say('parks')
    await settle()
    expect(steps(history)).toEqual(['say', 'pick1', 'say', 'pick1'])
    history.go(-1)
    expect(planner.screen.value).toBe('say')
    // The old "pick1" was another list than this one.
    history.go(-1)
    expect(history.left).toBe(true)
  })

  it('anOpenRowLeavesOneEntry', async () => {
    const { planner, history } = await withList()
    planner.openRow(ART.id)
    planner.openRow(DESIGN.id)
    expect(steps(history)).toEqual(['say', 'pick1', 'pick1+'])
    planner.search('lunch')
    await settle()
    expect(planner.openVenueId.value).toBeNull()
    expect(steps(history)).toEqual(['say', 'pick1', 'pick2'])
    history.go(-1)
    expect(planner.wordsOnScreen.value).toBe('museums')
    expect(planner.openVenueId.value).toBeNull()
    // Forward and Back within one screen.
    planner.openRow(ART.id)
    history.go(-1)
    expect(planner.openVenueId.value).toBeNull()
    history.go(1)
    expect(planner.openVenueId.value).toBe(ART.id)
  })

  // A browser shows the page again before it tells the planner of the step, or after it.
  it.each(['before', 'after'] as const)('another page and back: the screen that was left (the page is there %s the step is told)', async (order) => {
    const { planner, history } = await withDay()
    planner.leave()
    history.entries.splice(history.index + 1, Infinity, null)
    history.go(1)
    // A sheet over that page, closed by Back: it stays there.
    planner.openSheet('menu')
    history.go(-1)
    expect(planner.sheet.value).toBeNull()

    if (order === 'before') history.arriving = () => planner.enter()
    history.go(-1)
    history.arriving = null
    if (order === 'after') planner.enter()
    expect(planner.screen.value).toBe('day')
    expect(steps(history)).toEqual(['say', 'pick1', 'day'])
    history.go(-1)
    expect(planner.screen.value).toBe('pick')
    history.go(-1)
    expect(planner.screen.value).toBe('say')
  })

  it('a link to the first page from another one shows where the day is', async () => {
    const { planner, history } = await withDay()
    planner.leave()
    // Not Back: a new step to "/", which holds nothing of ours yet.
    history.entries.push(null, null)
    history.go(2)
    planner.enter()
    expect(planner.screen.value).toBe('day')
    expect(order(planner)).toHaveLength(3)
    history.go(-1)
    expect(planner.screen.value).toBe('say')
  })

  it('tapped again, a row and a stop close; Forward opens again what was open', async () => {
    const { planner, history } = await withDay()
    planner.openStop(ART.id)
    history.go(-1)
    expect(planner.editStopId.value).toBeNull()
    history.go(1)
    expect(planner.editStopId.value).toBe(ART.id)
    planner.openStop(ART.id)
    expect(planner.editStopId.value).toBeNull()

    planner.openSheet('share')
    history.go(-1)
    history.go(1)
    expect(planner.sheet.value).toBe('share')

    planner.goTo('pick')
    planner.openRow(ART.id)
    planner.openRow(ART.id)
    expect(planner.openVenueId.value).toBeNull()
    planner.openRow(ART.id)
    // The step that is on screen already: closes what lies over it.
    planner.goTo('pick')
    expect(planner.openVenueId.value).toBeNull()
    expect(steps(history)).toEqual(['say', 'pick1', 'day', 'pick1'])
  })

  it('the step bar goes to the last list there is, with its own place and distance', async () => {
    const { planner, api } = await withList()
    planner.goTo('say')
    planner.setReach({ mode: 'drive', minutes: 20 })
    planner.setPlace({ lat: 40.758, lng: -73.985, label: 'Midtown · New York', city: 'New York' })
    await settle()
    expect(planner.canOpen.value.pick).toBe(true)
    planner.goTo('pick')
    expect([planner.placeName.value, planner.howFarText.value]).toEqual(['SoHo', '30 min walk'])
    expect(api.searchVenues).toHaveBeenCalledTimes(1)

    // Without one there is nothing to go to.
    const fresh = setup()
    fresh.planner.goTo('pick')
    expect(fresh.planner.screen.value).toBe('say')
  })

  it('the plain list of steps the apps use works the same', async () => {
    const trail = memoryTrail()
    const { planner } = await withDay({ trail })
    planner.openStop(ART.id)
    planner.openSheet('share')
    const seen: string[] = []
    do seen.push([planner.screen.value, planner.sheet.value].filter(Boolean).join(':'))
    while (trail.back())
    expect(seen).toEqual(['day:share', 'day', 'pick', 'say'])
    expect(trail.canGoBack).toBe(false)
    expect(planner.picks.value).toHaveLength(3)
  })

  it('Back while something is under way is Stop', async () => {
    const { planner, api, history } = await withList()
    api.searchVenues.mockReturnValueOnce(new Promise(() => {}))
    planner.search('lunch')
    await settle()
    history.go(-1)
    expect(planner.searching.value).toBe(false)
    expect(planner.wordsOnScreen.value).toBe('museums')
    pick(planner, ART, DESIGN)
    api.planDay.mockReturnValueOnce(new Promise(() => {}))
    planner.openDay()
    await settle()
    history.go(-1)
    expect(planner.screen.value).toBe('pick')
    expect(planner.dayWork.value).toBe('none')
    expect(planner.picks.value).toHaveLength(2)
  })

  it('the question where is never gone back to once a place is known', async () => {
    const { planner, history } = setup()
    planner.say('museums')
    planner.setPlace(SOHO)
    await settle()
    expect(steps(history)).toEqual(['say', 'pick1'])
  })

  it('a sheet closes by Back, by Escape and by itself, each time to the screen under it', async () => {
    for (const async of [false, true]) {
      const { planner, history } = await withList({ history: fakeHistory({ async }) })
      for (const close of [() => history.go(-1), () => planner.escape(), () => planner.setWhen(atTime('2026-12-24T10:00'))]) {
        planner.openSheet('when')
        close()
        await settle()
        expect(planner.sheet.value).toBeNull()
        expect(planner.screen.value).toBe('pick')
        expect(steps(history)).toEqual(['say', 'pick1'])
      }
      expect(planner.escape()).toBe(false)
    }
  })

  it('a row opened at once after closing another stays open', async () => {
    const { planner } = await withList({ history: fakeHistory({ async: true }) })
    planner.openRow(ART.id)
    planner.escape()
    planner.openRow(DESIGN.id)
    await settle()
    expect(planner.openVenueId.value).toBe(DESIGN.id)
  })

  it('keeps the last five lists; an older step is passed over', async () => {
    const { planner, history } = await withList()
    for (const words of ['lunch', 'parks', 'bikes', 'books', 'music']) {
      planner.search(words)
      await settle()
    }
    expect(planner.searches.value.map((s) => s.words)).toEqual(['lunch', 'parks', 'bikes', 'books', 'music'])
    for (let i = 0; i < 4; i++) history.go(-1)
    expect(planner.wordsOnScreen.value).toBe('lunch')
    history.go(-1)
    expect(planner.screen.value).toBe('say')
  })
})

describe('lateAnswersAreDropped', () => {
  it('for a search', async () => {
    const { planner, api } = await withList()
    const slow = later<ReturnType<typeof makeResponse>>()
    api.searchVenues.mockReturnValueOnce(slow.promise)
    planner.search('parks')
    await settle()
    planner.search('lunch')
    await settle()
    slow.resolve(makeResponse([PARK]))
    await settle()
    expect(planner.shown.value).toMatchObject({ words: 'lunch', venues: LUNCH })
    expect(planner.announcement.value).toBe('2 places found. Pick the places you like.')
  })

  it('and what was stopped before it was sent is never sent', async () => {
    const { planner, api } = setup()
    api.context.mockReturnValue(new Promise(() => {}))
    planner.setPlace(LISBON)
    planner.say('museums')
    planner.stop()
    await vi.advanceTimersByTimeAsync(ZONE_WAIT_MS)
    expect(api.searchVenues).not.toHaveBeenCalled()

    planner.say('museums')
    await vi.advanceTimersByTimeAsync(ZONE_WAIT_MS)
    pick(planner, ART, DESIGN)
    planner.openDay()
    planner.stop()
    await vi.advanceTimersByTimeAsync(ZONE_WAIT_MS)
    expect(api.planDay).not.toHaveBeenCalled()
  })

  it('a wider search left for another step takes its distance with it', async () => {
    const { planner, api } = await withList()
    api.searchVenues.mockReturnValueOnce(new Promise(() => {}))
    planner.setReach({ mode: 'drive', minutes: 20 })
    expect(planner.howFarText.value).toBe('20 min drive')
    planner.goTo('say')
    expect(planner.howFarText.value).toBe('30 min walk')
  })

  it('for a plan', async () => {
    const { planner, api } = await withDay()
    const slow = later<ReturnType<typeof answerPlan>>()
    api.planDay.mockReturnValueOnce(slow.promise)
    planner.setDayMode('drive')
    await settle()
    const late = lastPlan(api)
    planner.stop()
    const day = planner.day.value
    slow.resolve(answerPlan(late))
    await settle()
    expect(planner.day.value).toBe(day)
    expect(planner.dayWork.value).toBe('none')
  })

  it('and so are late failures: nobody is told of them', async () => {
    const { planner, api } = await withDay()
    const plan = later<never>()
    api.planDay.mockReturnValueOnce(plan.promise)
    planner.setDayMode('drive')
    await settle()
    planner.stop()
    const edit = later<never>()
    api.planDay.mockReturnValueOnce(edit.promise)
    planner.goFirst(MARKET.id)
    await vi.advanceTimersByTimeAsync(EDIT_WAIT_MS)
    planner.undo()
    planner.goTo('pick')
    const search = later<never>()
    api.searchVenues.mockReturnValueOnce(search.promise)
    planner.search('lunch')
    await settle()
    planner.stop()
    planner.announcement.value = ''
    for (const slow of [plan, edit, search]) slow.reject(broken())
    await settle()
    expect([planner.dayError.value, planner.problem.value, planner.message.value, planner.announcement.value]).toEqual([null, null, null, ''])
  })

  it('for a change by hand', async () => {
    const { planner, api } = await withDay()
    const day = planner.day.value
    const slow = later<ReturnType<typeof answerPlan>>()
    api.planDay.mockReturnValueOnce(slow.promise)
    planner.goFirst(MARKET.id)
    await vi.advanceTimersByTimeAsync(EDIT_WAIT_MS)
    planner.undo()
    slow.resolve(answerPlan(lastPlan(api)))
    await settle()
    expect(planner.day.value).toBe(day)
    expect(planner.message.value).toBeNull()
  })

  it('for a name and for the weather', async () => {
    const { planner, api } = setup()
    const name = later<{ location: NamedLocation }>()
    const weather = later<ReturnType<typeof makeContext>>()
    api.reverseLocation.mockReturnValueOnce(name.promise as never)
    api.context.mockReturnValueOnce(weather.promise)
    planner.useDevice()
    await settle()
    planner.setPlace(LISBON)
    await settle()
    name.resolve({ location: SOHO })
    weather.resolve(makeContext())
    await settle()
    expect(planner.placeName.value).toBe('Alfama')
    expect(planner.zone.value).toBe(LISBON_ZONE)
  })
})

describe('the day kept in this browser', () => {
  /** The page is loaded again, some minutes later. */
  const reload = (t: Awaited<ReturnType<typeof withDay>>, options: Options = {}) => setup({ history: t.history, store: t.store, run: 2, ...options })

  it('aReloadKeepsPicksAndDay', async () => {
    const t = await withDay()
    t.planner.goFirst(MARKET.id)
    await vi.advanceTimersByTimeAsync(EDIT_WAIT_MS)
    t.planner.setDayMode('drive')
    await settle()
    const { planner } = reload(t)
    expect(planner.ready.value).toBe(true)
    expect(planner.screen.value).toBe('day')
    expect(planner.day.value).toEqual(t.planner.day.value)
    expect(planner.picks.value).toEqual(t.planner.picks.value)
    expect(planner.place.value).toEqual(SOHO)
    expect(planner.mode.value).toBe('drive')
    expect(planner.dayChanged.value).toBe(false)
    expect(planner.keptUntil.value).toBe('Dec 24')
    // It goes on from there: the order made by hand is still the person's.
    expect(planner.day.value!.own).toBe(true)
  })

  it('with picks only, it is the question again, and the picks are there', async () => {
    const t = await withList()
    pick(t.planner, ART, DESIGN)
    await settle()
    const { planner } = reload(t)
    expect(planner.screen.value).toBe('say')
    expect(planner.picks.value).toHaveLength(2)
    expect(planner.canOpen.value).toEqual({ pick: false, day: true })
    // The field is empty: the words were not kept.
    expect(planner.fieldWords.value).toBe('')
  })

  it('a day that no longer fits the picks is not shown as if it did', async () => {
    const t = await withDay()
    t.planner.goTo('pick')
    pick(t.planner, MARITIME)
    await settle()
    const { planner } = reload(t)
    expect(planner.screen.value).toBe('say')
    expect(planner.dayChanged.value).toBe(true)
  })

  it('aReloadAsksForNothing', async () => {
    const t = await withDay({ permission: 'granted' })
    const again = reload(t, { permission: 'granted' })
    await settle()
    expect(again.getPosition).not.toHaveBeenCalled()
    expect(again.api.searchVenues).not.toHaveBeenCalled()
    expect(again.api.planDay).not.toHaveBeenCalled()
    expect(again.api.travelTimes).not.toHaveBeenCalled()
    expect(again.api.searchLocations).not.toHaveBeenCalled()
    // The weather may be.
    expect(again.api.context).toHaveBeenCalledTimes(1)
  })

  it('aRestoredDayGoesBackToSayIt', async () => {
    const t = await withDay()
    const { planner, history } = reload(t)
    history.go(-1)
    expect(planner.screen.value).toBe('say')
    expect(planner.picks.value).toHaveLength(3)
    history.go(-1)
    expect(history.left).toBe(true)
  })

  it('aStoredDayIsForgottenTheDayAfter', async () => {
    const t = await withDay()
    // Until the last minute of the 24th, by the clock in New York.
    expect(reload(t, { now: new Date('2026-12-25T04:59:00Z') }).planner.day.value).not.toBeNull()
    const { planner, store } = reload(t, { now: new Date('2026-12-25T05:00:00Z') })
    expect(planner.day.value).toBeNull()
    expect(planner.picks.value).toEqual([])
    expect(planner.place.value).toBeNull()
    expect(planner.screen.value).toBe('say')
    expect(store.raw).toBeNull()
  })

  it('a day further ahead is kept until the day after it, but never longer than 30 days', async () => {
    const t = await withDay()
    t.planner.setWhen(atTime('2027-01-04T10:00'))
    await settle()
    expect(t.planner.keptUntil.value).toBe('Jan 5')
    t.planner.setWhen(atTime('2027-03-01T10:00'))
    await settle()
    expect(t.planner.keptUntil.value).toBe('Jan 22')
  })

  it('clearingTheDayCanBeUndone', async () => {
    const t = await withDay()
    const before = { day: t.planner.day.value, picks: t.planner.picks.value }
    t.planner.openSheet('menu')
    t.planner.clearDay()
    await settle()
    expect(t.planner.screen.value).toBe('say')
    expect(t.planner.picks.value).toEqual([])
    expect(t.planner.day.value).toBeNull()
    expect(t.planner.message.value).toMatchObject({ text: 'Your day is cleared.', seconds: null })
    expect(t.store.raw).toBeNull()
    expect(t.planner.keptUntil.value).toBeNull()

    t.planner.undo()
    await settle()
    expect(t.planner.screen.value).toBe('day')
    expect(t.planner.day.value).toBe(before.day)
    expect(t.planner.picks.value).toBe(before.picks)
    expect(t.store.saved().picks).toHaveLength(3)
  })

  it('undoBringsBackWhereTheDayWas', async () => {
    const emptied = async () => {
      const t = reload(await withDay())
      for (const venue of [ART, DESIGN, MARKET]) t.planner.removeStop(venue.id)
      expect(t.planner.message.value?.text).toBe('Market Hall removed. Your day is empty.')
      return t
    }
    const cleared = async () => {
      const t = await withDay()
      t.planner.clearDay()
      return t
    }
    for (const begin of [cleared, emptied]) {
      const t = await begin()
      const { planner, api } = t
      // Everything else is chosen anew before they think better of it. Nothing is picked, so nobody is asked.
      planner.openSheet('where')
      planner.setPlace(LISBON)
      await settle()
      planner.setWhen(atTime('2026-12-25T10:00'))
      planner.setReach({ mode: 'drive', minutes: 20 })
      expect([planner.screen.value, planner.whereText.value]).toEqual(['say', 'Alfama'])
      const asked = api.planDay.mock.calls.length
      planner.undo()
      await settle()
      expect(planner.place.value).toEqual(SOHO)
      expect(planner.placeSource.value).toBe('typed')
      expect(planner.localNow.value).toBe(`${DATE}T12:40`)
      expect(order(planner)).toHaveLength(3)
      expect([planner.screen.value, planner.when.value.kind, planner.mode.value]).toEqual(['day', 'now', 'walk'])
      expect(planner.dayChanged.value).toBe(false)
      expect(planner.mainAction.value?.kind).toBe('share')
      expect(t.store.saved().place).toEqual(SOHO)
      await vi.advanceTimersByTimeAsync(EDIT_WAIT_MS)
      expect(api.planDay).toHaveBeenCalledTimes(asked)
    }
  })

  it('a change that was still being worked out when the day was cleared does not come back with it', async () => {
    const { planner, api } = await withDay()
    api.planDay.mockReturnValueOnce(new Promise(() => {}))
    planner.setDayMode('drive')
    await settle()
    planner.clearDay()
    planner.undo()
    await settle()
    expect([planner.mode.value, planner.dayChanged.value, planner.dayWork.value]).toEqual(['walk', false, 'none'])
  })

  it('places without a day come back to the "How far" there is by then', async () => {
    const { planner } = await withList()
    pick(planner, ART, DESIGN)
    planner.clearDay()
    planner.setReach({ mode: 'drive', minutes: 20 })
    planner.undo()
    expect(pickNames(planner)).toEqual([ART.name, DESIGN.name])
    expect(planner.mode.value).toBe('drive')
  })

  it('where the device was comes back as that', async () => {
    const t = setup({ permission: 'granted' })
    t.planner.say('museums')
    await settle()
    pick(t.planner, ART)
    t.planner.clearDay()
    t.planner.setPlace(LISBON)
    await settle()
    t.planner.undo()
    expect(t.planner.place.value).toMatchObject(HERE)
    expect(t.planner.placeSource.value).toBe('device')
  })

  // Yesterday's day began where the device was then. Undo brings back the day, not that the person is there.
  it.each([
    ['prompt', 0], ['denied', 0], ['granted', 1],
  ] as const)('undoIsNoPosition (%s)', async (permission, watched) => {
    const store = fakeStore()
    const before = setup({ permission: 'granted', store })
    before.planner.useDevice()
    await settle()
    before.planner.say('museums')
    await settle()
    pick(before.planner, ART, DESIGN)
    before.planner.openDay()
    await settle()

    const t = setup({ permission, store })
    t.planner.clearDay()
    t.planner.setPlace(LISBON)
    await settle()
    t.planner.undo()
    await settle()
    expect(order(t.planner)).toEqual([ART.name, DESIGN.name])
    expect([t.planner.placeSource.value, t.planner.here.value]).toEqual(['device', null])
    expect([t.watchPosition.mock.calls.length, t.getPosition.mock.calls.length]).toEqual([watched, 0])
  })

  it('the last place taken out comes back with its area, but a new start nearby stays', async () => {
    const { planner } = await withList()
    pick(planner, ART)
    planner.goTo('say')
    pick(planner, ART)
    planner.setPlace(LISBON)
    await settle()
    planner.undo()
    expect(pickNames(planner)).toEqual([ART.name])
    expect(planner.place.value).toEqual(SOHO)
    // Near enough for the same day: nobody asked for the old start again.
    const chelsea = { ...SOHO, ...offsetCoordinates(SOHO, 0, 2500), label: 'Chelsea · New York' }
    pick(planner, ART)
    planner.setPlace(chelsea)
    await settle()
    planner.undo()
    expect(pickNames(planner)).toEqual([ART.name])
    expect(planner.whereText.value).toBe('Chelsea')
  })

  it('theLastPlaceTakesTheOldDayWithIt', async () => {
    const t = await withDay({}, [ART, DESIGN])
    const { planner } = t
    const day = planner.day.value
    planner.goTo('pick')
    planner.togglePick(DESIGN)
    expect(planner.day.value).toBe(day)
    planner.togglePick(ART)
    expect(planner.day.value).toBeNull()
    expect(planner.message.value?.text).toBe('City Museum of Art taken out. Your day is empty.')
    planner.undo()
    expect([pickNames(planner), planner.day.value]).toEqual([[ART.name], day])
    planner.togglePick(ART)
    // Another city, and one place there: no day to update.
    planner.setPlace(LISBON)
    await settle()
    pick(planner, MARKET)
    expect(planner.bar.value.text).toBe('1 place added. Add 1 more to plan your day.')
    // Back it comes with its own area, all the same.
    planner.togglePick(MARKET)
    expect(planner.day.value).toBeNull()
  })

  it('a change by hand that is answered late does not bring the day back', async () => {
    const t = await withDay({}, [ART, DESIGN])
    const answer = later<ReturnType<typeof answerPlan>>()
    t.api.planDay.mockReturnValue(answer.promise)
    t.planner.removeStop(DESIGN.id)
    await vi.advanceTimersByTimeAsync(EDIT_WAIT_MS)
    t.planner.goTo('pick')
    t.planner.togglePick(ART)
    answer.resolve(t.planner.day.value?.response ?? answerPlan(t.api.planDay.mock.lastCall![0]))
    await settle()
    expect([t.planner.day.value, t.planner.dayWork.value]).toEqual([null, 'none'])
    // The day as it was before the change that nobody confirmed.
    t.planner.undo()
    expect(order(t.planner)).toEqual([ART.name, DESIGN.name])
    expect(pickNames(t.planner)).toEqual([ART.name, DESIGN.name])
  })

  it('a day that was cleared and put back is kept no longer for it', async () => {
    const t = await withDay()
    expect(t.planner.keptUntil.value).toBe('Dec 24')
    t.pass(24 * 60)
    t.planner.clearDay()
    await settle()
    t.planner.undo()
    await settle()
    expect(t.store.saved().changedAt).toBe('2026-12-24T17:40:00.000Z')
    expect(t.planner.keptUntil.value).toBe('Dec 24')
    expect(reload(t, { now: new Date('2026-12-25T05:00:00Z') }).planner.day.value).toBeNull()
  })

  it('signingOutClearsTheStoredDay', async () => {
    const t = await withDay()
    t.planner.forgetDay()
    await settle()
    expect(t.store.raw).toBeNull()
    expect(t.planner.screen.value).toBe('say')
    expect(t.planner.message.value).toBeNull()
    for (const gone of [t.planner.day, t.planner.place, t.planner.here, t.planner.shown, t.planner.context]) expect(gone.value).toBeNull()
    expect(t.planner.picks.value).toEqual([])
    expect(t.planner.fieldWords.value).toBe('')
    expect(steps(t.history)).toEqual(['say', 'pick1', 'say'])
    // Nor does Back bring anything of it.
    t.history.go(-1)
    expect(t.history.left || t.planner.screen.value === 'say').toBe(true)
  })

  it('signed out while a trip is on screen: its address stays as it is', async () => {
    const t = await withDay()
    t.planner.leave()
    t.history.entries.push(null)
    t.history.go(1)
    t.planner.forgetDay()
    expect(t.history.entries.at(-1)).toBeNull()
    expect(t.planner.screen.value).toBe('say')
    // The menu over it, where "Sign out" is, closes.
    t.planner.openSheet('menu')
    t.planner.forgetDay()
    expect(t.planner.sheet.value).toBeNull()
    expect(t.history.index).toBe(3)
  })

  it('clearingWorksDuringASearch', async () => {
    const t = await withDay()
    t.api.searchVenues.mockReturnValue(new Promise(() => {}))
    t.planner.setPlace(LISBON)
    t.planner.startNewDay()
    await settle()
    expect(t.planner.searching.value).toBe(true)
    // The old day is still kept, so the Menu offers to clear it.
    t.planner.openSheet('menu')
    expect(t.planner.keptUntil.value).toBe('Dec 24')
    t.planner.clearDay()
    await settle()
    expect([t.store.raw, t.planner.keptUntil.value, t.planner.sheet.value]).toEqual([null, null, null])
    expect(t.planner.message.value).toMatchObject({ text: 'Your day is cleared.', own: true })
    // What is being looked for has nothing to do with it.
    expect(t.planner.searching.value).toBe(true)
  })

  it('there is nothing to clear without a day', async () => {
    const { planner } = await withList()
    planner.clearDay()
    expect(planner.message.value).toBeNull()
    expect(planner.screen.value).toBe('pick')
  })

  it('a day that began where the person was gets its name after a reload too', async () => {
    const t = setup({ permission: 'granted' })
    t.api.reverseLocation.mockRejectedValue(offline())
    t.planner.say('museums')
    await settle()
    pick(t.planner, ART)
    await settle()
    const { planner, getPosition } = reload(t as never)
    expect(planner.whereText.value).toBe('Near you')
    await settle()
    expect(planner.whereText.value).toBe('SoHo')
    expect(getPosition).not.toHaveBeenCalled()
  })

  it('theStoreHoldsNoWordsAndNoLists', async () => {
    // Near the person themselves, so that their pin follows them as well.
    const t = setup({ permission: 'granted' })
    t.planner.say('museums')
    await settle()
    pick(t.planner, ART, DESIGN)
    t.planner.openDay()
    await settle()
    t.planner.goTo('pick')
    t.planner.search('a very particular wish')
    await settle()
    t.planner.openRow(MARITIME.id)
    const walked = offsetCoordinates(SOHO, 200, 250)
    t.moveTo(walked)
    t.planner.setReach({ mode: 'walk', minutes: 45 })
    await settle()
    const stored = t.store.saved()
    expect(Object.keys(stored).sort()).toEqual(['changedAt', 'day', 'dayMode', 'draft', 'picks', 'place', 'placeSource', 'reach', 'version', 'when', 'zone'])
    expect(t.store.raw).not.toContain('particular wish')
    expect(t.store.raw).not.toContain('museums')
    // Where the day starts is kept; where the person has walked since is not.
    expect(stored.place).toMatchObject(HERE)
    expect(t.planner.here.value).toEqual(walked)
    for (const n of [walked.lat, walked.lng]) expect(t.store.raw).not.toContain(String(n))
    // Neither a place that was only in the list.
    expect(t.store.raw).not.toContain(MARITIME.name)
  })

  it('what is not confirmed yet is kept beside the day, not as the day', async () => {
    const t = await withDay()
    const before = t.store.saved()
    t.planner.removeStop(ART.id)
    await vi.advanceTimersByTimeAsync(EDIT_WAIT_MS - 1)
    expect(t.store.saved()).toEqual({ ...before, draft: { order: [DESIGN.id, MARKET.id], dwell: {} } })
    await vi.advanceTimersByTimeAsync(1)
    expect(t.store.saved()).toMatchObject({ draft: null, picks: [{ id: DESIGN.id }, { id: MARKET.id }] })
  })

  it('aChangeUnderWayIsKept', async () => {
    const t = await withDay()
    t.planner.removeStop(ART.id)
    t.planner.changeStay(DESIGN.id, 15)
    await nextTick()
    const again = reload(t)
    // The same as before the reload: the new order, with times that are still being worked out.
    expect(again.planner.screen.value).toBe('day')
    expect(order(again.planner)).toEqual([DESIGN.name, MARKET.name])
    expect(again.planner.stopRows.value[0]).toMatchObject({ stay: 75, dim: true })
    await settle()
    expect(again.api.planDay).toHaveBeenCalledTimes(1)
    expect(lastPlan(again.api)).toMatchObject({ keepOrder: true, stops: [{ id: DESIGN.id, dwellMinutes: 75 }, { id: MARKET.id }] })
    expect(again.planner.day.value!.response.stops).toHaveLength(2)
    expect(again.planner.message.value).toBeNull()
    expect(t.store.saved().draft).toBeNull()
  })

  it('a change that does not work after a reload leaves the day as it was before it', async () => {
    const t = await withDay()
    t.planner.removeStop(ART.id)
    await nextTick()
    const again = reload(t)
    again.api.planDay.mockRejectedValue(offline())
    await settle()
    expect(order(again.planner)).toHaveLength(3)
    expect(again.planner.picks.value).toHaveLength(3)
    expect(again.planner.message.value?.text).toBe("That change didn't work. Your day is as it was.")
  })

  it('everythingThatWasKeptCanBeOpenedAgain', async () => {
    const t = await withList()
    const odd = [
      "https://www.joe's-pizza.example/o'neill", 'HTTPS://EXAMPLE.COM/Menu', 'www.example.com', 'http://example.com/a menu', 'javascript:alert(1)', '',
    ]
    pick(t.planner, ...odd.map((websiteUrl, i) => makeVenue({ id: `v${i}`, name: `Place ${i}`, websiteUrl })))
    await settle()
    const { planner } = reload(t)
    expect(planner.picks.value).toHaveLength(6)
    // Only what is no address is gone.
    expect(planner.picks.value.map((venue) => venue.websiteUrl)).toEqual([odd[0], odd[1], null, null, null, null])
  })

  it('aBrokenStoredDayIsIgnored', async () => {
    const good = await withDay()
    const day = () => JSON.parse(good.store.raw!) as Record<string, never> & { day: { response: { stops: { arrive: string }[] } } }
    const spoiled: [string, string][] = [
      ['no JSON', '{"version":1,'],
      ['another version', JSON.stringify({ ...day(), version: 99 })],
      ['no picks', JSON.stringify({ ...day(), picks: [] })],
      ['a time that is none', (() => {
        const d = day()
        d.day.response.stops[0]!.arrive = 'noon'
        return JSON.stringify(d)
      })()],
      ['a reach that is not offered', JSON.stringify({ ...day(), reach: { mode: 'walk', minutes: 7 } })],
    ]
    for (const [what, raw] of spoiled) {
      const store = fakeStore()
      store.raw = raw
      const { planner } = setup({ store })
      expect(planner.picks.value, what).toEqual([])
      expect(planner.screen.value, what).toBe('say')
      expect(store.raw, what).toBeNull()
    }
  })

  it('withoutStorageEverythingWorks', async () => {
    const store = fakeStore()
    store.works = false
    const { planner } = await withDay({ store })
    expect(order(planner)).toHaveLength(3)
    // Nobody is told that it is kept.
    expect(planner.keptUntil.value).toBeNull()
    planner.clearDay()
    planner.undo()
    expect(planner.day.value).not.toBeNull()
  })
})

describe('the person\'s own pin', () => {
  it('follows them without searching again, and ignores jitter', async () => {
    const t = setup({ permission: 'granted' })
    t.planner.say('museums')
    await settle()
    t.moveTo(offsetCoordinates(HERE, 10, 0))
    expect(t.planner.here.value).toEqual(HERE)
    const there = offsetCoordinates(HERE, 200, 0)
    t.moveTo(there)
    expect(t.planner.here.value).toEqual(there)
    // The place is where the search was made, and the day starts there.
    expect(t.planner.place.value).toMatchObject(HERE)
    expect(t.api.searchVenues).toHaveBeenCalledTimes(1)
  })

  it('the next search starts from where they are by then', async () => {
    const t = setup({ permission: 'granted' })
    t.planner.say('museums')
    await settle()
    const there = offsetCoordinates(HERE, 900, 0)
    t.moveTo(there)
    t.planner.search('lunch')
    await settle()
    expect(t.api.searchVenues.mock.lastCall![0]).toMatchObject({ query: 'lunch', location: { lat: there.lat, lng: there.lng } })
    // Back shows the first list, with the place it was made for.
    t.history.go(-1)
    expect(t.planner.place.value).toMatchObject(HERE)
  })

  it('is not asked for where the location is blocked, and gives up when it is', async () => {
    const blocked = setup({ permission: 'denied' })
    blocked.planner.follow()
    expect(() => blocked.moveTo(HERE)).toThrow()
    const t = setup({ permission: 'granted' })
    t.planner.follow()
    t.failFix(Object.assign(new Error('timeout'), { code: 3 }))
    expect(t.stopWatch).not.toHaveBeenCalled()
    t.failFix(denied)
    expect(t.stopWatch).toHaveBeenCalledTimes(1)
  })

  it('a typed place is nobody\'s position', async () => {
    const t = setup({ permission: 'granted' })
    t.planner.useDevice()
    await settle()
    t.planner.setPlace(LISBON)
    expect(t.stopWatch).toHaveBeenCalled()
  })
})

describe('settings', () => {
  it('start with what the region uses, and keep what the person chose', async () => {
    expect(setup({ locale: 'en-US' }).planner.units.value).toBe('imperial')
    const lisbon = setup({ locale: 'pt-PT' })
    expect([lisbon.planner.units.value, lisbon.planner.timeFormat.value, lisbon.planner.temperatureUnit.value]).toEqual(['metric', '24h', 'c'])
    expect(lisbon.planner.howFarText.value).toBe('30 min walk')

    const saved = setup({ prefs: { units: 'metric', timeFormat: '24h', temperatureUnit: 'f', reach: { mode: 'drive', minutes: 40 } } })
    expect(saved.planner.howFarText.value).toBe('40 min drive')
    saved.planner.setTimeFormat('12h')
    expect(saved.prefs.save).toHaveBeenLastCalledWith({ units: 'metric', timeFormat: '12h', temperatureUnit: 'f', reach: { mode: 'drive', minutes: 40 } })
  })

  it('units, clock and temperature only change how things read', async () => {
    const { planner, api } = await withDay()
    const day = planner.day.value
    planner.setUnits('metric')
    planner.setTimeFormat('24h')
    planner.setTemperatureUnit('c')
    await settle()
    expect(planner.dayTexts.value!.summary).toBe('3 stops, 40 min walking. 8°C, dark from 16:32.')
    expect(planner.stopRows.value[0]).toMatchObject({ time: '12:50 – 13:50', leg: { text: '10 min walk, 800 m' } })
    expect(planner.day.value).toBe(day)
    expect(api.planDay).toHaveBeenCalledTimes(1)
    expect(api.searchVenues).toHaveBeenCalledTimes(1)
  })

  it('messages go by themselves, except those with something to do', async () => {
    const { planner } = await withList()
    planner.search('museums')
    expect(planner.message.value).not.toBeNull()
    await vi.advanceTimersByTimeAsync(6_000)
    expect(planner.message.value).toBeNull()
    pick(planner, ART, DESIGN)
    planner.clearDay()
    await vi.advanceTimersByTimeAsync(60_000)
    expect(planner.message.value?.undo).toBeDefined()
  })
})

describe('something open over what is under way', () => {
  const closers = {
    cross: (t: Awaited<ReturnType<typeof withList>>) => t.planner.closeSheet(),
    Escape: (t: Awaited<ReturnType<typeof withList>>) => void t.planner.escape(),
    Back: (t: Awaited<ReturnType<typeof withList>>) => t.history.go(-1),
  }
  const cases = [false, true].flatMap((async) => (Object.keys(closers) as (keyof typeof closers)[]).flatMap((close) => (['where', 'when', 'reach', 'menu'] as const).map((sheet) => ({ async, close, sheet }))))

  it('aSheetOverASearchChangesNothing', async () => {
    for (const { async, close, sheet } of cases) {
      const what = `${sheet} closed by ${close}${async ? ', told later' : ''}`
      const t = await withList({ history: fakeHistory({ async }) })
      const { planner, api, history } = t
      const answer = later<ReturnType<typeof makeResponse>>()
      api.searchVenues.mockReturnValueOnce(answer.promise)
      planner.say('lunch')
      await settle()
      planner.openSheet(sheet)
      closers[close](t)
      await settle()
      expect(planner.sheet.value, what).toBeNull()
      expect([planner.screen.value, planner.searching.value, planner.wordsOnScreen.value], what).toEqual(['pick', true, 'lunch'])
      expect(steps(history), what).toEqual(['say', 'pick1', 'pick2'])
      answer.resolve(makeResponse(LUNCH))
      await settle()
      expect(planner.rows.value.map((row) => row.venue.name), what).toEqual([MARKET.name, KITCHEN.name])
      history.go(-1)
      await settle()
      expect(planner.wordsOnScreen.value, what).toBe('museums')
    }
  })

  it('"Stop" and Back do what they always do afterwards', async () => {
    for (const { async, close, sheet } of cases) {
      for (const end of [(t: Awaited<ReturnType<typeof withList>>) => t.planner.stop(), (t: Awaited<ReturnType<typeof withList>>) => t.history.go(-1)]) {
        const t = await withList({ history: fakeHistory({ async }) })
        t.api.searchVenues.mockReturnValueOnce(new Promise(() => {}))
        t.planner.say('lunch')
        await settle()
        t.planner.openSheet(sheet)
        closers[close](t)
        await settle()
        // Forward opens it once more, over the same search.
        t.history.go(1)
        await settle()
        expect(t.planner.searching.value).toBe(true)
        closers[close](t)
        await settle()
        end(t)
        await settle()
        expect([t.planner.screen.value, t.planner.searching.value, t.planner.wordsOnScreen.value]).toEqual(['pick', false, 'museums'])
        expect(steps(t.history)).toEqual(['say', 'pick1'])
      }
    }
  })

  it('aSheetOverAPlanChangesNothing', async () => {
    for (const { async, close, sheet } of cases) {
      const what = `${sheet} closed by ${close}${async ? ', told later' : ''}`
      const t = await withList({ history: fakeHistory({ async }) })
      const { planner, api, history } = t
      const answer = later<Awaited<ReturnType<typeof api.planDay>>>()
      api.planDay.mockReturnValueOnce(answer.promise)
      pick(planner, ART, DESIGN)
      planner.openDay()
      await settle()
      planner.openSheet(sheet)
      closers[close](t)
      await settle()
      expect([planner.sheet.value, planner.screen.value, planner.dayWork.value], what).toEqual([null, 'day', 'making'])
      answer.resolve(answerPlan(lastPlan(api)))
      await settle()
      expect(planner.day.value, what).not.toBeNull()
      expect(steps(history), what).toEqual(['say', 'pick1', 'day'])
    }
  })

  it('an open stop that is closed does not stop the new times', async () => {
    for (const close of [(t: Awaited<ReturnType<typeof withDay>>) => void t.planner.escape(), (t: Awaited<ReturnType<typeof withDay>>) => t.history.go(-1)]) {
      const t = await withDay()
      t.api.planDay.mockReturnValueOnce(new Promise(() => {}))
      t.planner.openStop(ART.id)
      t.planner.startFromNow()
      await settle()
      close(t)
      expect([t.planner.editStopId.value, t.planner.screen.value, t.planner.dayWork.value]).toEqual([null, 'day', 'making'])
    }
  })

  it('a first plan that fails under a sheet goes back to the list, and so does "Stop"', async () => {
    for (const async of [false, true]) {
      const { planner, api, history } = await withList({ history: fakeHistory({ async }) })
      pick(planner, ART, DESIGN)
      const answer = later<never>()
      api.planDay.mockReturnValueOnce(answer.promise)
      planner.openDay()
      await settle()
      planner.openSheet('menu')
      answer.reject(broken())
      await settle()
      expect([planner.screen.value, planner.sheet.value, planner.problem.value?.title]).toEqual(['pick', null, "I couldn't plan your day."])
      api.planDay.mockReturnValueOnce(new Promise(() => {}))
      planner.openDay()
      await settle()
      planner.openSheet('menu')
      planner.stop()
      await settle()
      expect([planner.screen.value, planner.dayWork.value]).toEqual(['pick', 'none'])
      expect(steps(history)).toEqual(['say', 'pick1'])
    }
  })

  it('while the place is being found, too; and "Type a place instead" without a place goes on finding', async () => {
    for (const async of [false, true]) {
      const { planner, getPosition, history } = setup({ permission: 'granted', history: fakeHistory({ async }) })
      getPosition.mockReturnValue(new Promise(() => {}))
      planner.say('museums')
      await settle()
      planner.openSheet('where')
      planner.closeSheet()
      await settle()
      expect([planner.screen.value, planner.searching.value, planner.locating.value]).toEqual(['pick', true, 'finding'])
      planner.openSheet('where')
      planner.stopFinding()
      history.go(-1)
      await settle()
      expect([planner.screen.value, planner.searching.value, planner.locating.value]).toEqual(['pick', true, 'finding'])
      expect(getPosition).toHaveBeenCalledTimes(2)
      planner.stop()
      await settle()
      expect([planner.screen.value, planner.searching.value]).toEqual(['say', false])
    }
  })

  it('whatever is pressed, in whatever order, there is a way on', async () => {
    // A small random walk, the same in every run.
    let seed = 20261223
    const random = (below: number) => {
      seed = (seed * 1103515245 + 12345) % 2147483648
      return Math.floor((seed / 2147483648) * below)
    }
    for (let walk = 0; walk < 120; walk++) {
      const t = await withList({ history: fakeHistory({ async: walk % 2 === 0 }), permission: walk % 3 === 0 ? 'granted' : undefined })
      const { planner, history, api } = t
      api.searchVenues.mockImplementation(async (request) => {
        await new Promise((resolve) => setTimeout(resolve, 300))
        if (random(6) === 0) throw offline()
        return makeResponse(t.lists[request.query] ?? MUSEUMS)
      })
      api.planDay.mockImplementation(async (request) => {
        await new Promise((resolve) => setTimeout(resolve, 300))
        if (random(6) === 0) throw broken()
        return answerPlan(request)
      })
      const did: string[] = []
      for (let step = 0; step < 25 && !history.left; step++) {
        const [name, run] = ([
          ['say', () => planner.sheet.value === null && planner.say(['lunch', 'museums', 'nothing', 'parks'][random(4)]!)],
          ['add', () => planner.rows.value.length > 0 && !planner.searching.value && planner.sheet.value === null && planner.togglePick(planner.rows.value[random(planner.rows.value.length)]!.venue)],
          ['day', () => planner.sheet.value === null && planner.openDay()],
          ['sheet', () => planner.openSheet((['where', 'when', 'reach', 'menu', 'share'] as const)[random(5)]!)],
          ['cross', () => planner.closeSheet()],
          ['escape', () => planner.escape()],
          ['back', () => history.index > 0 && history.go(-1)],
          ['forward', () => history.go(1)],
          ['stop', () => planner.sheet.value === null && planner.stop()],
          ['pick', () => planner.sheet.value === null && planner.canOpen.value.pick && planner.goTo('pick')],
          ['step 1', () => planner.sheet.value === null && planner.goTo('say')],
          ['retry', () => planner.retry()],
          ['stay', () => planner.stopRows.value[0] && planner.changeStay(planner.stopRows.value[0].stop.id, 15)],
          ['undo', () => planner.undo()],
          ['wait', () => {}],
        ] as [string, () => unknown][])[random(15)]!
        did.push(name)
        run()
        await vi.advanceTimersByTimeAsync(random(3) * 200)
      }
      if (history.left) continue
      if (planner.sheet.value) planner.closeSheet()
      await vi.advanceTimersByTimeAsync(5_000)
      const at = `${did.join(', ')} -> ${planner.screen.value}`
      // Nothing goes on for ever, and no step stands there empty.
      expect(planner.searching.value, at).toBe(false)
      expect(planner.dayWork.value, at).toBe('none')
      if (planner.screen.value === 'day') expect(planner.day.value, at).not.toBeNull()
      if (planner.screen.value === 'pick') expect(planner.current.value, at).not.toBeNull()
      expect(history.entries[history.index], at).toMatchObject({ screen: planner.screen.value, sheet: null })
    }
  })
})

describe('a page that is not on screen', () => {
  const timedOut = () => new ApiError({ code: 'timeout', status: 0, message: 'Too slow.' })

  it('aSearchCutOffWhileAwayIsAskedOnceMore', async () => {
    for (const failure of [offline(), timedOut()]) {
      const t = setup()
      t.planner.setPlace(SOHO)
      await settle()
      const first = later<never>()
      t.api.searchVenues.mockReturnValueOnce(first.promise)
      t.planner.say('museums')
      await settle()
      t.planner.offScreen()
      first.reject(failure)
      await settle()
      expect(t.api.searchVenues).toHaveBeenCalledTimes(1)
      expect(t.planner.current.value?.state).toBe('busy')
      t.pass(30)
      t.planner.backOnScreen()
      await settle()
      expect(t.api.searchVenues.mock.calls.map(([request]) => request.localTime)).toEqual([`${DATE}T12:40`, `${DATE}T13:10`])
      expect(t.planner.rows.value).toHaveLength(3)
      expect(t.planner.message.value).toBeNull()
    }
  })

  it('a page that stood still hears of it only once it is back; the second time it is a failure', async () => {
    const t = setup()
    t.planner.setPlace(SOHO)
    await settle()
    const first = later<never>()
    t.api.searchVenues.mockReturnValueOnce(first.promise).mockRejectedValueOnce(offline())
    t.planner.say('museums')
    await settle()
    t.planner.offScreen()
    t.planner.backOnScreen()
    first.reject(offline())
    await settle()
    expect(t.api.searchVenues).toHaveBeenCalledTimes(2)
    expect(t.planner.problem.value?.title).toBe("I couldn't look for that")
  })

  it('aPlanCutOffWhileAwayIsAskedOnceMore', async () => {
    const t = await withList()
    pick(t.planner, ART, DESIGN)
    const first = later<never>()
    t.api.planDay.mockReturnValueOnce(first.promise)
    t.planner.openDay()
    await settle()
    t.planner.offScreen()
    first.reject(offline())
    await settle()
    expect(t.planner.dayWork.value).toBe('making')
    t.pass(30)
    t.planner.backOnScreen()
    await settle()
    expect(t.planner.day.value).toMatchObject({ asked: `${DATE}T13:10`, response: { startTime: '13:10' } })
    expect(t.planner.problem.value).toBeNull()
  })

  it('an answer that is a no, a failure on screen, and what was stopped are not asked again', async () => {
    const t = setup()
    t.planner.setPlace(SOHO)
    await settle()
    t.api.searchVenues.mockRejectedValueOnce(offline())
    t.planner.say('museums')
    await settle()
    expect(t.planner.current.value?.state).toBe('failed')
    for (const [failure, stopped] of [[broken(), false], [offline(), true]] as const) {
      const next = later<never>()
      t.api.searchVenues.mockClear().mockReturnValueOnce(next.promise)
      t.planner.say('lunch')
      await settle()
      t.planner.offScreen()
      next.reject(failure)
      await settle()
      if (stopped) t.planner.stop()
      t.planner.backOnScreen()
      await settle()
      expect(t.api.searchVenues).toHaveBeenCalledTimes(1)
    }
  })
})

describe('when it is closed', () => {
  /** All of the list is closed from 6 PM; on the 24th one opens again, on the 26th two. */
  const EVENING = new Date('2026-12-24T01:00:00Z') // 8 PM in New York
  const shut = { '2026-12-24': [], '2026-12-25': [] }
  const gallery = makeVenue({ id: 'gallery', name: 'Gallery', hours: onDates(makeHours(), { '2026-12-24': [] }) })
  const library = makeVenue({ id: 'library', name: 'Library', hours: onDates(makeHours(), shut) })
  const archive = makeVenue({ id: 'archive', name: 'Archive', hours: onDates(makeHours(), shut) })

  async function withShut(venues: Venue[], options: Options = {}) {
    const t = setup({ now: EVENING, ...options })
    t.lists.closed = venues
    t.planner.setPlace(SOHO)
    await settle()
    t.planner.say('closed')
    await settle()
    return t
  }

  it('whenEverythingIsClosedTheBarGoesToAnotherDay', async () => {
    const { planner, api } = await withShut([gallery, library, archive])
    expect(planner.pickNote.value).toEqual({ text: 'These places are closed now.', link: 'Choose a day' })
    // One is open on the 25th, two on the 26th: a day needs two.
    expect(planner.bar.value).toEqual({ kind: 'anotherDay', text: "See what's open Sat, Dec 26, 10\u00a0AM", glows: true })
    planner.setWhen({ kind: 'at', local: planner.openAgain.value! })
    expect(planner.chosen.value).toBe('2026-12-26T10:00')
    expect(planner.rows.value.every((row) => row.canAdd)).toBe(true)
    expect(planner.pickNote.value).toEqual({ text: 'Hours are for Sat, Dec 26, 10\u00a0AM.', link: null })
    expect(planner.announcement.value).toBe('Hours are now for Sat, Dec 26, 10\u00a0AM.')
    expect(planner.barKind.value).toBe('none')
    expect(api.searchVenues).toHaveBeenCalledTimes(1)
  })

  it('from a chosen evening it looks at the days after that; one place is better than none', async () => {
    const { planner } = await withShut([gallery, makeVenue({ id: 'never', hours: makeHours([]) })], { now: NOW })
    planner.setWhen(atTime('2026-12-24T20:00'))
    expect(planner.pickNote.value).toEqual({ text: 'Hours are for tomorrow, 8\u00a0PM. These places are closed then.', link: 'Choose a day' })
    expect(planner.openAgain.value).toBe('2026-12-25T10:00')
  })

  it('a place that never opens leads to other words', async () => {
    const { planner } = await withShut([makeVenue({ hours: makeHours([]) })])
    expect(planner.bar.value).toEqual({ kind: 'none', text: 'Choose another day, or try other words.', glows: false })
  })

  it('with a day to go back to, that is what the bar does', async () => {
    const t = await withDay()
    t.lists.closed = [makeVenue({ id: 'never', hours: makeHours([]) })]
    t.planner.say('closed')
    await settle()
    expect(t.planner.barKind.value).toBe('back')
  })

  it('whenMostIsClosedAnotherDayIsOffered', async () => {
    const { planner } = await withShut([gallery, library, MARKET, makeVenue({ id: 'bar', hours: makeHours([{ open: '18:00', close: '24:00' }]) })])
    expect(planner.pickNote.value).toEqual({ text: 'Most of these are closed now. Planning ahead?', link: 'Choose a day' })
    // Here as well as far away, where the clock is another.
    const far = await withShut([gallery, library, makeVenue({ id: 'bar', hours: makeHours([{ open: '18:00', close: '24:00' }]) })], { deviceZone: LISBON_ZONE })
    expect(far.planner.zoneDiffers.value).toBe(true)
    expect(far.planner.pickNote.value?.text).toBe('Most of these are closed now. Planning ahead?')
    const fewer = await withShut([gallery, makeVenue({ id: 'b1', hours: makeHours([{ open: '18:00', close: '24:00' }]) }), makeVenue({ id: 'b2', hours: makeHours([{ open: '18:00', close: '24:00' }]) })])
    expect(fewer.planner.pickNote.value).toBeNull()
  })

  it('closedPicksAreSaidBeforePlanning', async () => {
    const { planner } = await withList()
    pick(planner, ART, DESIGN, MARKET)
    expect(planner.closedPicks.value).toBeNull()
    planner.setWhen(atTime('2026-12-24T19:00'))
    expect(planner.closedPicks.value).toBe('City Museum of Art is closed then.')
    planner.setWhen(atTime('2026-12-24T21:00'))
    expect(planner.closedPicks.value).toBe('Your 3 places are closed then.')
    const late = await withList()
    pick(late.planner, ART, MARITIME, MARKET)
    late.pass(6 * 60)
    expect(late.planner.closedPicks.value).toBe('2 of your 3 places are closed now.')
  })

  it('aDayOfClosedPlacesOffersAnotherTime', async () => {
    const { planner } = await withList()
    pick(planner, ART, DESIGN)
    planner.setWhen(atTime('2026-12-24T21:00'))
    planner.openDay()
    await settle()
    expect(planner.stopRows.value.map((row) => row.warningFix)).toEqual(['anotherTime', 'anotherTime'])
    expect(planner.announcement.value).toBe('Your 2 places are closed then. You can choose another time.')
    // One of them can be visited: then it is about that one.
    planner.setWhen(atTime('2026-12-24T18:30'))
    await settle()
    expect(planner.stopRows.value.map((row) => row.warningFix)).toEqual(['remove', null])
  })

  it('not open yet on arrival is closed, too', async () => {
    const { planner, api } = await withList()
    const late = [KITCHEN, makeVenue({ id: 'bar', name: 'Bar', hours: makeHours([{ open: '18:00', close: '24:00' }]) })]
    api.planDay.mockImplementationOnce(async (request) => {
      const plan = answerPlan(request)
      return { ...plan, stops: plan.stops.map((stop, i) => ({ ...stop, arrive: `${13 + i}:00`, depart: `${13 + i}:45`, warning: 'Likely closed when you get there.' })) }
    })
    pick(planner, ...late)
    planner.openDay()
    await settle()
    expect(planner.stopRows.value.map((row) => row.warningFix)).toEqual(['anotherTime', 'anotherTime'])
    expect(planner.announcement.value).toBe('Your 2 places are closed then. You can choose another time.')
  })

  it('aShortenedVisitOffersNoFix', async () => {
    const { planner, api } = await withList()
    api.planDay.mockImplementationOnce(async (request) => {
      const plan = answerPlan(request)
      return { ...plan, stops: plan.stops.map((stop, i) => (i === 1 ? { ...stop, dwellMinutes: 20, warning: 'Closes at 2:00 PM, only 20 min after you get there.' } : stop)) }
    })
    pick(planner, ART, DESIGN)
    planner.openDay()
    await settle()
    expect(planner.stopRows.value[1]).toMatchObject({ warning: 'Closes at 2:00 PM, only 20 min after you get there.', warningFix: null })
  })
})

describe('a day under way', () => {
  it('aDayUnderWayGoesOnFromHere', async () => {
    // 12:50 to 1:50 PM, 2 to 3 PM, 3:10 to 4:10 PM.
    const t = await withDay({ touch: true })
    const { planner, api } = t
    planner.setOff()
    t.pass(75) // 1:55 PM
    expect(planner.stopRows.value.map((row) => [row.done, row.time])).toEqual([
      [true, '12:50 – 1:50\u00a0PM, done'], [false, '2 – 3\u00a0PM'], [false, '3:10 – 4:10\u00a0PM'],
    ])
    planner.setDayMode('drive')
    await settle()
    expect(lastPlan(api).stops.map((stop) => stop.id)).toEqual([DESIGN.id, MARKET.id])
    expect(planner.message.value).toMatchObject({ text: 'City Museum of Art is done, so I left it out.', action: { label: 'Put it back' } })
    expect(pickNames(planner)).toEqual([DESIGN.name, MARKET.name])
    expect(planner.dayChanged.value).toBe(false)
    // It is under way still, whatever the clock says.
    expect(planner.day.value!.started).toBe(true)

    // The same for a place that is added: two stops are over by then.
    t.pass(75)
    planner.goTo('pick')
    pick(planner, MARITIME)
    planner.openDay()
    await settle()
    expect(order(planner)).toEqual([MARKET.name, MARITIME.name])
    expect(planner.message.value?.text).toBe('Museum of Design is done, so I left it out.')
  })

  it('aStopThatWasLeftOutCanBePutBack', async () => {
    const t = await withDay()
    t.planner.setOff()
    t.pass(145) // 3:05 PM: two are over
    t.planner.setDayMode('drive')
    await settle()
    expect(t.planner.message.value).toMatchObject({ text: '2 stops are done, so I left them out.', action: { label: 'Put them back' } })
    t.api.planDay.mockRejectedValueOnce(offline())
    t.planner.message.value!.action!.run()
    await settle()
    // The shorter day is still the day.
    expect(t.planner.message.value?.text).toBe("That change didn't work. You seem to be offline. Your day is as it was.")
    expect([t.planner.picks.value.length, t.planner.dayChanged.value]).toEqual([1, false])
    // They are asked for again, also the second time.
    t.planner.message.value!.retry!()
    await settle()
    expect(order(t.planner)).toHaveLength(3)
    expect(t.planner.picks.value).toHaveLength(3)
    expect(t.planner.day.value!.response.mode).toBe('drive')
    expect(t.planner.message.value).toBeNull()
  })

  /** The market first, by hand, and an hour and a quarter there; then by car, once that is over. */
  async function withoutTheMarket() {
    const t = await withDay()
    t.planner.goFirst(MARKET.id)
    t.planner.changeStay(MARKET.id, 15)
    await vi.advanceTimersByTimeAsync(EDIT_WAIT_MS)
    t.planner.setOff()
    t.pass(90)
    t.planner.setDayMode('drive')
    await settle()
    expect(order(t.planner)).toEqual([ART.name, DESIGN.name])
    return t
  }

  it('puttingAStopBackKeepsOrderAndStays', async () => {
    const { planner, api } = await withoutTheMarket()
    planner.message.value!.action!.run()
    await settle()
    expect(order(planner)).toEqual([MARKET.name, ART.name, DESIGN.name])
    expect(lastPlan(api)).toMatchObject({ mode: 'drive', keepOrder: true, stops: [{ dwellMinutes: 75 }, { dwellMinutes: 60 }, { dwellMinutes: 60 }] })
    expect(planner.day.value).toMatchObject({ own: true, dwell: { [MARKET.id]: 75 }, started: true })
    // What was said about it is there as well.
    expect(planner.day.value!.response.stops[0]!.note).toBe('About Market Hall.')
  })

  it('stopped, nothing has changed, and it can still be put back', async () => {
    const { planner, api } = await withoutTheMarket()
    api.planDay.mockReturnValueOnce(new Promise(() => {}))
    planner.message.value!.action!.run()
    await settle()
    planner.stop()
    expect(pickNames(planner)).toEqual([ART.name, DESIGN.name])
    expect([planner.dayChanged.value, planner.mainAction.value?.kind]).toEqual([false, 'share'])
    expect(planner.message.value).toMatchObject({ text: 'Nothing changed. Market Hall is done, so I left it out.', action: { label: 'Put it back' }, seconds: null })
    planner.message.value!.action!.run()
    await settle()
    expect(order(planner)).toEqual([MARKET.name, ART.name, DESIGN.name])
    expect(planner.picks.value).toHaveLength(3)
  })

  it('nothing is left out of a day that nobody set off for, that begins anew, or that is all over', async () => {
    const idle = await withDay()
    idle.pass(75)
    expect(idle.planner.stopRows.value.some((row) => row.done)).toBe(false)
    idle.planner.setDayMode('drive')
    await settle()
    expect(order(idle.planner)).toHaveLength(3)

    const anew = await withDay()
    anew.planner.setOff()
    anew.pass(75)
    anew.planner.startFromNow()
    await settle()
    expect(order(anew.planner)).toHaveLength(3)
    expect(anew.planner.day.value!.started).toBe(false)

    const over = await withDay()
    over.planner.setOff()
    over.pass(4 * 60)
    over.planner.setDayMode('drive')
    await settle()
    expect(order(over.planner)).toHaveLength(3)
  })

  it('an order made by hand stays for what is left of it', async () => {
    const t = await withDay()
    t.planner.goFirst(MARKET.id)
    await vi.advanceTimersByTimeAsync(EDIT_WAIT_MS)
    t.planner.setOff()
    t.pass(75)
    t.planner.setDayMode('drive')
    await settle()
    expect(lastPlan(t.api)).toMatchObject({ keepOrder: true, stops: [{ id: ART.id }, { id: DESIGN.id }] })
  })

  it('aTimeThatHasPassedBecomesNow', async () => {
    const t = await withList()
    t.planner.setWhen(atTime(`${DATE}T13:00`))
    pick(t.planner, ART, DESIGN)
    t.pass(40) // 1:20 PM: a little late is still that time
    t.planner.openDay()
    await settle()
    expect(t.planner.day.value!.asked).toBe(`${DATE}T13:00`)
    t.pass(1)
    t.planner.setDayMode('drive')
    await settle()
    expect(t.planner.day.value!.asked).toBe(`${DATE}T13:21`)
    expect(t.planner.message.value?.text).toBe('1\u00a0PM has passed, so this is for now.')
    // The same for a search.
    const list = await withList()
    list.planner.setWhen(atTime(`${DATE}T13:00`))
    list.pass(45)
    list.planner.say('lunch')
    await settle()
    expect(list.api.searchVenues.mock.lastCall![0].localTime).toBe(`${DATE}T13:25`)
    expect(list.planner.message.value?.text).toBe('1\u00a0PM has passed, so this is for now.')
  })

  it('aStoppedPlanSaysSo', async () => {
    for (const async of [false, true]) {
      const { planner, api } = await withList({ history: fakeHistory({ async }) })
      pick(planner, ART, DESIGN)
      api.planDay.mockReturnValueOnce(new Promise(() => {}))
      planner.openDay()
      await settle()
      planner.stop()
      await settle()
      expect(planner.screen.value).toBe('pick')
      expect(planner.message.value?.text).toBe('Stopped. Your 2 places are still here.')
    }
  })
})

describe('when the day is', () => {
  it('theDayCellSaysWhenTheDayStarts', async () => {
    const t = await withDay()
    const { planner, api } = t
    t.pass(5)
    expect(planner.dayCell.value).toEqual({ text: 'Today, 12:40\u00a0PM', planned: false })
    // On the list "Now" is now.
    expect(planner.whenCell.value.text).toBe('Now, 12:45\u00a0PM')
    // Chosen, and not worked out yet.
    const answer = later<Awaited<ReturnType<typeof api.planDay>>>()
    api.planDay.mockReturnValueOnce(answer.promise)
    planner.setWhen(atTime('2026-12-26T09:00'))
    expect(planner.dayCell.value).toEqual({ text: 'Sat, 9\u00a0AM', planned: true })
    await settle()
    answer.resolve(answerPlan(lastPlan(api)))
    await settle()
    // The day itself: it leaves later than asked, as the first place opens at ten.
    expect(planner.dayCell.value).toEqual({ text: 'Sat, Dec 26, 9:50\u00a0AM', planned: true })
    t.pass(2 * 24 * 60)
    expect(planner.dayCell.value.text).toBe('Tomorrow, 9:50\u00a0AM')
    t.pass(2 * 24 * 60)
    expect(planner.dayCell.value.text).toBe('Yesterday, 9:50\u00a0AM')
  })

  it('yesterdaysDayOffersANewOne', async () => {
    const t = await withDay({ touch: true })
    const { planner } = t
    t.pass(11 * 60) // 11:40 PM: still the same date
    expect(planner.dayOver.value).toBe(false)
    t.pass(60)
    expect(planner.dayTexts.value!.late).toBe('This day was yesterday.')
    expect(planner.mainAction.value).toEqual({ kind: 'newDay', text: 'Plan a new day' })
    planner.clearDay()
    expect(planner.screen.value).toBe('say')
    expect(planner.message.value?.text).toBe('Your day is cleared.')
    planner.undo()
    planner.startFromNow()
    await settle()
    expect(planner.day.value!.response.date).toBe('2026-12-24')
    expect(planner.dayTexts.value!.late).toBeNull()
  })

  it('a night out is not over at midnight', async () => {
    const late = [makeVenue({ id: 'bar', hours: makeHours([{ open: '18:00', close: '03:00' }]) }), makeVenue({ id: 'club', hours: makeHours([{ open: '20:00', close: '05:00' }]) })]
    // 22:40 in New York; the last stop is over at 1 AM, and they are back at 1:10.
    const t = await withDay({ now: new Date('2026-12-24T03:40:00Z') }, late)
    t.pass(145) // 1:05 AM
    expect(t.planner.dayOver.value).toBe(false)
    t.pass(5)
    expect(t.planner.dayOver.value).toBe(true)
  })

  it('aDayThatIsOverGoesWhenSomebodyComesBack', async () => {
    const t = await withDay()
    t.setNow(new Date('2026-12-25T04:59:00Z'))
    t.planner.backOnScreen()
    expect(t.planner.day.value).not.toBeNull()
    t.setNow(new Date('2026-12-25T05:00:00Z'))
    t.planner.backOnScreen()
    await settle()
    expect([t.planner.day.value, t.planner.picks.value, t.planner.screen.value, t.store.raw]).toEqual([null, [], 'say', null])
    // It is over: nobody has to be told, and nothing to undo.
    expect(t.planner.message.value).toBeNull()
    expect(t.planner.keptUntil.value).toBeNull()
  })

  it('directionsKeepTheDevicesPositionOut', async () => {
    const t = setup({ permission: 'granted', touch: true })
    t.planner.say('museums')
    await settle()
    pick(t.planner, ART, DESIGN)
    t.planner.openDay()
    await settle()
    const [first, second] = t.planner.stopRows.value.map((row) => new URL(row.directions).searchParams)
    expect(first!.has('origin')).toBe(false)
    expect(second!.get('origin')).toBe(`${ART.location.lat},${ART.location.lng}`)
    expect((t.planner.mainAction.value as { url: string }).url).not.toContain(String(HERE.lat))
    // From a place somebody typed, the way there is what they want to see.
    const typed = await withDay()
    expect(new URL(typed.planner.stopRows.value[0]!.directions).searchParams.get('origin')).toBe(`${SOHO.lat},${SOHO.lng}`)
  })
})

describe('on "Say it"', () => {
  it('theFirstStepCanPlanWhatIsPicked', async () => {
    const { planner } = await withList()
    pick(planner, ART)
    planner.goTo('say')
    expect(planner.bar.value).toEqual({ kind: 'none', text: '', glows: false })
    planner.goTo('pick')
    pick(planner, DESIGN)
    planner.goTo('say')
    expect(planner.bar.value).toEqual({ kind: 'plan', text: 'Plan my day · 2 places', glows: true })
    // Typing goes on to "Search".
    planner.typeWords('lunch')
    expect(planner.bar.value).toMatchObject({ kind: 'plan', glows: false })
    expect(planner.pickedRows.value.map((row) => [row.venue.name, row.picked])).toEqual([[ART.name, true], [DESIGN.name, true]])
    planner.typeWords('')
    planner.openDay()
    await settle()
    expect(planner.screen.value).toBe('day')
    planner.goTo('say')
    expect(planner.bar.value).toEqual({ kind: 'back', text: 'Back to my day', glows: true })
    pick(planner, ART)
    expect(planner.message.value).toMatchObject({ text: 'City Museum of Art taken out.' })
    expect(planner.bar.value).toEqual({ kind: 'update', text: 'Update my day · 1 place', glows: true })
  })

  it('what was typed stays while the page is open, and what was emptied stays empty', async () => {
    const { planner } = await withList()
    planner.goTo('say')
    expect(planner.fieldWords.value).toBe('museums')
    planner.typeWords('a quiet caf')
    planner.goTo('pick')
    planner.goTo('say')
    expect(planner.fieldWords.value).toBe('a quiet caf')
    planner.typeWords('')
    expect(planner.fieldWords.value).toBe('')
    planner.say('lunch')
    await settle()
    planner.goTo('say')
    expect(planner.fieldWords.value).toBe('lunch')
  })
})

describe('a new area', () => {
  it('aNewDayElsewhereCanBeUndone', async () => {
    for (const async of [false, true]) {
      const t = await withDay({ history: fakeHistory({ async }) })
      const { planner, store } = t
      planner.goTo('pick')
      const before = { day: planner.day.value, picks: planner.picks.value, place: planner.place.value, lists: planner.searches.value }
      planner.openSheet('where')
      await planner.typePlace('lisbon')
      expect(planner.sheet.value).toBe('newDay')
      planner.startNewDay()
      await settle()
      expect(planner.message.value).toMatchObject({ text: 'New day in Alfama.', seconds: null })
      expect([planner.whereText.value, planner.picks.value.length, planner.day.value, planner.rows.value.length]).toEqual(['Alfama', 0, null, 3])
      planner.undo()
      await settle()
      expect(planner.day.value).toBe(before.day)
      expect(planner.picks.value).toBe(before.picks)
      expect(planner.place.value).toBe(before.place)
      expect(planner.searches.value).toBe(before.lists)
      expect([planner.screen.value, planner.wordsOnScreen.value, planner.dayChanged.value]).toEqual(['pick', 'museums', false])
      expect(planner.localNow.value).toBe(`${DATE}T12:40`)
      expect(store.saved().picks).toHaveLength(3)
      t.history.go(-1)
      await settle()
      expect(planner.day.value).toBe(before.day)
    }
  })
})

it('a time that has passed is spoken of beside a new day elsewhere, and "Undo" stays', async () => {
  const t = await withList()
  pick(t.planner, ART)
  t.planner.setWhen(atTime(`${DATE}T13:00`))
  t.pass(60)
  t.planner.setPlace(LISBON)
  t.planner.startNewDay()
  await settle()
  expect(t.planner.when.value).toEqual({ kind: 'now' })
  expect(t.planner.message.value).toMatchObject({ text: 'New day in Alfama. 1\u00a0PM has passed, so this is for now.', seconds: null })
  t.planner.undo()
  await settle()
  expect(pickNames(t.planner)).toEqual([ART.name])
  expect([t.planner.place.value, t.planner.when.value]).toEqual([SOHO, atTime(`${DATE}T13:00`)])
})

describe('where the person is, after a reload', () => {
  async function reopened(options: Options = {}, at: Coordinates = HERE) {
    const t = setup({ permission: 'granted' })
    t.planner.say('museums')
    await settle()
    pick(t.planner, ART, DESIGN)
    await settle()
    const again = setup({ history: t.history, store: t.store, run: 2, permission: 'granted', ...options })
    await settle()
    again.getPosition.mockResolvedValue(at)
    return again
  }

  it('theFirstSearchAfterAReloadLooksWhereThePersonIs', async () => {
    const walked = offsetCoordinates(SOHO, 900, 0)
    const { planner, api, getPosition } = await reopened({}, walked)
    expect(getPosition).not.toHaveBeenCalled()
    planner.say('lunch')
    await settle()
    expect(getPosition).toHaveBeenCalledTimes(1)
    expect(api.searchVenues.mock.lastCall![0].location).toMatchObject(walked)
    expect(planner.current.value).toMatchObject({ state: 'ok', place: { lat: walked.lat } })
    expect(planner.picks.value).toHaveLength(2)
    // From then on it is known.
    planner.say('museums')
    await settle()
    expect(getPosition).toHaveBeenCalledTimes(1)
  })

  it('a few steps are no new place, and a device that does not answer holds nobody up', async () => {
    const near = await reopened({}, offsetCoordinates(SOHO, 300, 0))
    near.planner.say('lunch')
    await settle()
    expect(near.api.searchVenues.mock.lastCall![0].location).toMatchObject(HERE)
    const silent = await reopened()
    silent.getPosition.mockReturnValue(new Promise(() => {}))
    silent.planner.say('lunch')
    await vi.advanceTimersByTimeAsync(FRESH_FIX_MS - 1)
    expect(silent.api.searchVenues).not.toHaveBeenCalled()
    await vi.advanceTimersByTimeAsync(1)
    expect(silent.api.searchVenues).toHaveBeenCalledTimes(1)
  })

  it('another city is asked about, and no list is lost for it', async () => {
    const { planner, api, history } = await reopened({}, { lat: LISBON.lat, lng: LISBON.lng })
    planner.say('lunch')
    await settle()
    expect(planner.sheet.value).toBe('newDay')
    expect(api.searchVenues).not.toHaveBeenCalled()
    expect(steps(history).at(-1)).toBe('say:newDay')
    planner.keepDay()
    await settle()
    expect([planner.screen.value, planner.picks.value.length, planner.searching.value]).toEqual(['say', 2, false])
    planner.say('lunch')
    await settle()
    expect(api.searchVenues).toHaveBeenCalledTimes(1)
  })

  it('without permission nobody is asked, and a typed place stays that', async () => {
    const asked = await reopened({ permission: 'prompt' })
    asked.planner.say('lunch')
    await settle()
    expect(asked.getPosition).not.toHaveBeenCalled()
    expect(asked.api.searchVenues).toHaveBeenCalledTimes(1)
  })

  it('afterAReloadTheLocationCanBeUsedAgain', async () => {
    const walked = offsetCoordinates(SOHO, 900, 0)
    const { planner } = await reopened({}, walked)
    expect([planner.placeSource.value, planner.here.value]).toEqual(['device', null])
    planner.openSheet('where')
    planner.useDevice()
    await settle()
    expect(planner.here.value).toEqual(walked)
    expect(planner.place.value).toMatchObject(walked)
    expect(planner.sheet.value).toBeNull()
  })
})

describe('the same day in two tabs', () => {
  const stored = (t: Awaited<ReturnType<typeof withDay>>, change: Partial<StoredDay> = {}) =>
    parseStoredDay(JSON.stringify({ ...t.store.saved(), changedAt: '2026-12-23T18:00:00.000Z', ...change }))!

  it('a day that was cleared in another tab is gone here too', async () => {
    const t = await withDay()
    t.store.port.clear()
    t.planner.changedElsewhere(null)
    await settle()
    expect([t.planner.day.value, t.planner.picks.value, t.planner.screen.value]).toEqual([null, [], 'say'])
    expect(t.store.raw).toBeNull()
  })

  it('a newer day from another tab is shown here, once, and an older one is not', async () => {
    const t = await withDay()
    const newer = stored(t, { picks: [ART, PARK], day: null })
    t.planner.changedElsewhere(stored(t, { picks: [PARK], changedAt: '2026-12-23T17:00:00.000Z' }))
    expect(t.planner.picks.value).toHaveLength(3)
    const written = t.store.raw
    t.planner.changedElsewhere(newer)
    await settle()
    expect(pickNames(t.planner)).toEqual([ART.name, PARK.name])
    expect(t.planner.screen.value).toBe('say')
    // Not written again: the two would never stop telling each other.
    expect(t.store.raw).toBe(written)
  })

  it('aChangeUnderWayInAnotherTabIsLeftAlone', async () => {
    const t = await withDay()
    const other = setup({ store: t.store, run: 2, now: new Date(NOW.getTime() + 120_000) })
    await settle()
    expect(other.planner.screen.value).toBe('day')
    t.pass(1)
    t.planner.changeStay(ART.id, 15)
    await nextTick()
    expect(t.store.saved().draft).not.toBeNull()
    const written = t.store.raw
    other.planner.changedElsewhere(parseStoredDay(written!))
    await nextTick()
    // As it was confirmed last, and not written over.
    expect(other.planner.stopRows.value[0]!.stay).toBe(60)
    expect(t.store.raw).toBe(written)
    // So the first tab finds it again when it is loaded before the answer has come.
    const again = setup({ store: t.store, run: 3 })
    await settle()
    expect(again.planner.day.value!.dwell).toEqual({ [ART.id]: 75 })
  })

  it('aFullStoreInAnotherTabTakesNothingFromThisOne', async () => {
    const t = await withDay()
    t.store.raw = null
    t.planner.changedElsewhere(NOT_KEPT)
    await settle()
    expect([order(t.planner).length, t.planner.screen.value]).toEqual([3, 'day'])
    // It is kept no more, so nobody is told that it is.
    expect(t.planner.keptUntil.value).toBeNull()
    // With the next change it may fit again.
    t.planner.changeStay(ART.id, 15)
    await vi.advanceTimersByTimeAsync(EDIT_WAIT_MS)
    expect(t.store.saved().day!.dwell).toEqual({ [ART.id]: 75 })
    expect(t.planner.keptUntil.value).toBe('Dec 24')
  })

  it('what is under way here goes on', async () => {
    const t = await withDay()
    const other = stored(t, { picks: [ART], day: null })
    t.planner.changeStay(ART.id, 15)
    t.planner.changedElsewhere(other)
    t.planner.changedElsewhere(null)
    expect(order(t.planner)).toHaveLength(3)
    await vi.advanceTimersByTimeAsync(EDIT_WAIT_MS)
    expect(t.store.saved().day!.dwell).toEqual({ [ART.id]: 75 })
  })
})

describe('messages', () => {
  it('aPassedTimeIsNotSaidAboutTheGroup', async () => {
    const t = await withList()
    t.planner.setWhen(atTime(`${DATE}T13:00`))
    t.pass(45)
    const answer = later<void>()
    t.api.context.mockReturnValue(answer.promise.then(() => makeContext()))
    t.planner.setPlace({ ...SOHO, lat: SOHO.lat + 0.3 })
    t.planner.tell({ text: 'Bea changed the day.', seconds: 6 })
    answer.resolve()
    await settle()
    expect(t.planner.message.value).toMatchObject({ text: '1\u00a0PM has passed, so this is for now.', own: true })
  })

  it('aMessageAboutTheDayStaysOnTheSteps', async () => {
    const t = await withDay()
    t.planner.removeStop(ART.id)
    expect(t.planner.message.value?.own).toBe(true)
    expect(t.planner.onSteps.value).toBe(true)
    t.planner.leave()
    expect(t.planner.onSteps.value).toBe(false)
    // What the trip says is no part of the day.
    t.planner.tell({ text: 'You are signed out.', seconds: 6 })
    expect(t.planner.message.value?.own).toBeUndefined()
  })
})
