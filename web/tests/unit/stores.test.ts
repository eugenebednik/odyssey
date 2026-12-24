import { flushPromises } from '@vue/test-utils'
import { createPinia, disposePinia, setActivePinia, type Pinia } from 'pinia'
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { createApp, effectScope, type App } from 'vue'
import { createMemoryHistory, createRouter } from 'vue-router'
import { usePlannerStore } from '~/stores/planner'
import { useTripStore } from '~/stores/trip'
import type { PlanRequest, Trip } from '~/types/api'
import { answerPlan, ANA, ART, DESIGN, makeContext, makeMember, makeResponse, makeTrip, MARKET, NOW, SOHO } from '../fixtures'

// The two stores as the page has them: one browser, one API, and what the wiring alone decides.

const CODE = 'K7M2PQ4T'
let app: App
let pinia: Pinia
let visits = 0
let calls: { method: string, path: string }[]
/** The trip as the server has it. */
let trip: Trip
let position: { ok: PositionCallback, id: number }[]
let permission: EventTarget & { state: PermissionState }

function answer(method: string, path: string, body: unknown): unknown {
  if (path === '/v1/session') return { token: 'anonymous', tokenType: 'Bearer', expiresAt: '2099-01-01T00:00:00Z', signInProviders: ['google'] }
  if (path === '/v1/me') return { account: ANA }
  if (path === '/v1/trips') return { trips: [trip] }
  if (path === '/v1/locations/reverse') return { location: SOHO }
  if (path === '/v1/context') return makeContext()
  if (path === '/v1/venues/search') return makeResponse([ART, DESIGN, MARKET])
  if (path === '/v1/travel-times') return { mode: 'walk', source: 'estimate', results: [] }
  if (path === '/v1/plans') return answerPlan(body as PlanRequest)
  if (path.endsWith('/me/position')) {
    const at = method === 'PUT' ? { lat: SOHO.lat, lng: SOHO.lng, accuracyM: 12, at: new Date().toISOString() } : null
    trip = { ...trip, members: trip.members.map((m) => (m.isYou ? { ...m, sharing: at !== null, position: at } : m)) }
  }
  if (path.startsWith(`/v1/trips/${CODE}`)) return { trip }
  return {}
}

const asked = (method: string, end: string) => calls.filter((c) => c.method === method && c.path.endsWith(end)).length

function show(state: 'visible' | 'hidden') {
  vi.spyOn(document, 'visibilityState', 'get').mockReturnValue(state)
  document.dispatchEvent(new Event('visibilitychange'))
}

/** A page of its own each time: the client is kept per address for as long as the page lives. */
function openPage() {
  if (app) closePage()
  const apiBase = `http://api-${++visits}.test`
  vi.stubGlobal('useRuntimeConfig', () => ({ public: { apiBase } }))
  vi.stubGlobal('fetch', vi.fn(async (url: string, init?: RequestInit) => {
    const path = String(url).replace(apiBase, '')
    const method = init?.method ?? 'GET'
    calls.push({ method, path })
    return new Response(JSON.stringify(answer(method, path, init?.body ? JSON.parse(String(init.body)) : null)), { status: 200, headers: { 'Content-Type': 'application/json' } })
  }))
  app = createApp({ render: () => null })
  pinia = createPinia()
  app.use(createRouter({ history: createMemoryHistory(), routes: [{ path: '/:all(.*)*', component: { render: () => null } }] }))
  app.use(pinia)
  setActivePinia(pinia)
}

function closePage() {
  disposePinia(pinia)
  setActivePinia(undefined)
}

beforeEach(() => {
  // Wednesday, 12:40 PM in New York: these tests are not to depend on whether the museums are open right now.
  vi.useFakeTimers({ now: NOW, toFake: ['Date'] })
  calls = []
  position = []
  trip = makeTrip({ members: [makeMember()] })
  permission = Object.assign(new EventTarget(), { state: 'granted' as PermissionState })
  localStorage.clear()
  show('visible')
  let id = 0
  vi.stubGlobal('navigator', {
    language: 'en-US',
    permissions: { query: async () => permission },
    geolocation: {
      getCurrentPosition: vi.fn((ok: PositionCallback) => ok({ coords: { latitude: SOHO.lat, longitude: SOHO.lng } } as GeolocationPosition)),
      watchPosition: vi.fn((ok: PositionCallback) => {
        position.push({ ok, id: ++id })
        queueMicrotask(() => ok({ coords: { latitude: SOHO.lat, longitude: SOHO.lng, accuracy: 12 } } as GeolocationPosition))
        return id
      }),
      clearWatch: vi.fn((gone: number) => void (position = position.filter((w) => w.id !== gone))),
    },
  })
  openPage()
})

afterEach(() => {
  closePage()
  vi.useRealTimers()
  vi.unstubAllGlobals()
  localStorage.clear()
})

/** A planned day, the way a person gets to one. */
async function planDay() {
  const planner = usePlannerStore()
  planner.start()
  planner.enter()
  planner.setPlace(SOHO)
  planner.say('museums')
  await flushPromises()
  planner.togglePick(ART)
  planner.togglePick(MARKET)
  planner.openDay()
  await flushPromises()
  expect(planner.day).not.toBeNull()
  return planner
}

describe('opening the page', () => {
  // On a server one process answers many people: nothing may happen until a page is mounted.
  it('does nothing before it is started', async () => {
    const planner = usePlannerStore()
    useTripStore()
    await flushPromises()
    expect(planner.ready).toBe(false)
    expect(calls).toEqual([])
    expect(position).toEqual([])
  })

  it('asks for one session, whatever wants something first, and not for the location', async () => {
    const planner = usePlannerStore()
    const trips = useTripStore()
    planner.start()
    planner.start()
    await trips.start()
    await flushPromises()
    expect(planner.ready).toBe(true)
    expect(trips.providers).toEqual(['google'])
    expect(asked('POST', '/v1/session')).toBe(1)
    expect(navigator.geolocation.getCurrentPosition).not.toHaveBeenCalled()
    expect(position).toEqual([])
  })

  it('shows the day this browser kept, without asking for one', async () => {
    const before = await planDay()
    const { day } = before
    openPage()
    calls = []
    const planner = usePlannerStore()
    planner.start()
    planner.enter()
    await flushPromises()
    expect(planner.screen).toBe('day')
    expect(planner.day).toEqual(day)
    expect(calls.map((c) => c.path).filter((path) => path !== '/v1/session' && path !== '/v1/context')).toEqual([])
  })
})

describe('the pin and the screen', () => {
  it('follows the person while the page is seen, and not a moment longer', async () => {
    const planner = usePlannerStore()
    planner.start()
    planner.enter()
    planner.useDevice()
    await flushPromises()
    expect(position).toHaveLength(1)
    show('hidden')
    expect(position).toHaveLength(0)
    show('visible')
    expect(position).toHaveLength(1)
  })

  it('goes on after the page that started it has gone', async () => {
    const page = effectScope()
    const planner = usePlannerStore()
    page.run(() => planner.start())
    planner.useDevice()
    await flushPromises()
    page.stop()
    expect(position).toHaveLength(1)
    show('hidden')
    show('visible')
    expect(position).toHaveLength(1)
    planner.setPlace(SOHO)
    planner.togglePick(ART)
    await flushPromises()
    expect(localStorage.getItem('odyssey.day')).toContain(ART.id)
  })

  it('in a trip too, but only where the location is allowed already', async () => {
    localStorage.setItem(`odyssey.trip.${CODE}`, 'pass-1')
    permission.state = 'prompt'
    const planner = usePlannerStore()
    const trips = useTripStore()
    planner.start()
    void trips.start()
    await trips.open(CODE)
    await flushPromises()
    expect(position).toHaveLength(0)

    permission.state = 'granted'
    permission.dispatchEvent(new Event('change'))
    await flushPromises()
    expect(position).toHaveLength(1)
    // Seeing where you are is not showing it.
    expect(asked('PUT', '/me/position')).toBe(0)
  })
})

it('theLocationIsNotWatchedForNothing', async () => {
  localStorage.setItem(`odyssey.trip.${CODE}`, 'pass-1')
  const planner = usePlannerStore()
  const trips = useTripStore()
  planner.start()
  planner.setPlace(SOHO)
  void trips.start()
  await trips.open(CODE)
  await flushPromises()
  // For the way to the group, also after a moment in another tab.
  expect(position).toHaveLength(1)
  show('hidden')
  expect(position).toHaveLength(0)
  show('visible')
  await flushPromises()
  expect(position).toHaveLength(1)
  // Its page is closed: nobody needs to know any more.
  trips.leaveView()
  await flushPromises()
  expect(position).toHaveLength(0)
  await trips.open(CODE)
  await flushPromises()
  expect(position).toHaveLength(1)
  // It is over.
  trip = { ...trip, over: true }
  await trips.refresh()
  await flushPromises()
  expect(position).toHaveLength(0)
  // The planner begins where the person is: then it is needed for that, trip or no trip.
  planner.useDevice()
  await flushPromises()
  expect(position).toHaveLength(1)
  trips.leaveView()
  show('hidden')
  show('visible')
  await flushPromises()
  expect(position).toHaveLength(1)
})

describe('sharing and the screen', () => {
  async function inTrip() {
    localStorage.setItem(`odyssey.trip.${CODE}`, 'pass-1')
    usePlannerStore().start()
    const trips = useTripStore()
    void trips.start()
    await trips.open(CODE)
    await flushPromises()
    return trips
  }

  it('stops when the page is hidden and goes on when it is back, if it was turned on here', async () => {
    const trips = await inTrip()
    await trips.startSharing()
    await flushPromises()
    expect(trips.switchState).toBe('on')
    expect(asked('PUT', '/me/position')).toBe(1)

    show('hidden')
    expect(trips.sharing).toBe(false)

    show('visible')
    await flushPromises()
    expect(trips.switchState).toBe('on')
    expect(asked('PUT', '/me/position')).toBe(2)
  })

  it('never starts by itself, and looks at once at what the others see', async () => {
    answer('PUT', '/me/position', null) // from before the reload
    const trips = await inTrip()
    expect(trips.switchState).toBe('old')

    show('hidden')
    answer('DELETE', '/me/position', null) // too old to be shown by now
    show('visible')
    await flushPromises()
    expect(asked('PUT', '/me/position')).toBe(0)
    expect(trips.switchState).toBe('off')
  })

  it('a page opened in a tab nobody has looked at yet asks once somebody does', async () => {
    vi.spyOn(document, 'visibilityState', 'get').mockReturnValue('hidden')
    await inTrip()
    const before = asked('GET', CODE)
    show('visible')
    await flushPromises()
    expect(asked('GET', CODE)).toBe(before + 1)
  })

  it('the host is asked to send a day the group does not have yet, a guest is not', async () => {
    const trips = await inTrip()
    const planner = usePlannerStore()
    expect(planner.groupPlan).toEqual({ plan: null, lastDay: null })
    trip = { ...trip, youAreHost: false }
    await trips.refresh()
    await flushPromises()
    expect(planner.groupPlan).toBeNull()
  })
})

describe('signing out', () => {
  const nothingLeft = (planner: ReturnType<typeof usePlannerStore>) => {
    expect(localStorage.getItem('odyssey.day')).toBeNull()
    expect([planner.day, planner.place, planner.picks.length, planner.screen]).toEqual([null, null, 0, 'say'])
  }

  it('clears the day in this browser', async () => {
    localStorage.setItem('odyssey.auth', 'account-token')
    openPage()
    const planner = await planDay()
    const trips = useTripStore()
    await trips.start()
    expect(trips.isSignedIn).toBe(true)
    expect(localStorage.getItem('odyssey.day')).not.toBeNull()
    trips.signOut()
    await flushPromises()
    nothingLeft(planner)
    expect(localStorage.getItem('odyssey.auth')).toBeNull()
  })

  it('in another tab clears it in this one', async () => {
    const planner = await planDay()
    const trips = useTripStore()
    await trips.start()
    trips.account = ANA
    localStorage.removeItem('odyssey.day')
    window.dispatchEvent(new StorageEvent('storage', { key: 'odyssey.day', newValue: 'forget' }))
    await flushPromises()
    nothingLeft(planner)
    expect(trips.isSignedIn).toBe(false)
  })

  it('but a day that was only cleared in another tab takes nothing else with it', async () => {
    const planner = await planDay()
    const trips = useTripStore()
    await trips.start()
    trips.account = ANA
    window.dispatchEvent(new StorageEvent('storage', { key: 'odyssey.day', newValue: null }))
    await flushPromises()
    // The same day in two tabs: cleared in one, it is gone in both, and does not come back.
    expect([planner.day, planner.picks.length, planner.screen]).toEqual([null, 0, 'say'])
    expect(planner.place).not.toBeNull()
    expect(trips.isSignedIn).toBe(true)
  })
})

describe('two tabs', () => {
  it('a day that was changed in the other one is the day here, and nothing is written for that', async () => {
    const planner = await planDay()
    await flushPromises()
    const other = JSON.parse(localStorage.getItem('odyssey.day')!) as { changedAt: string; picks: { id: string }[]; day: null }
    const newer = JSON.stringify({ ...other, changedAt: '2026-12-23T18:00:00.000Z', picks: [other.picks[1]], day: null })
    const write = vi.spyOn(Storage.prototype, 'setItem')
    window.dispatchEvent(new StorageEvent('storage', { key: 'odyssey.day', newValue: newer }))
    await flushPromises()
    expect(planner.picks.map((venue) => venue.id)).toEqual([MARKET.id])
    expect(planner.screen).toBe('say')
    expect(write).not.toHaveBeenCalled()
    // Something nobody can read is no reason to give it up.
    window.dispatchEvent(new StorageEvent('storage', { key: 'odyssey.day', newValue: '{"version":9}' }))
    expect(planner.picks).toHaveLength(1)
    write.mockRestore()
  })

  it('a day there was no room for in the other one stays on screen here', async () => {
    const planner = await planDay()
    await flushPromises()
    expect(planner.keptUntil).toBe('Dec 24')
    window.dispatchEvent(new StorageEvent('storage', { key: 'odyssey.day', newValue: 'not kept' }))
    await flushPromises()
    expect([planner.stopRows.length, planner.screen, planner.keptUntil]).toEqual([2, 'day', null])
  })

  it('a day that is over is gone when the page is looked at again', async () => {
    const planner = await planDay()
    show('hidden')
    vi.setSystemTime(new Date('2026-12-25T15:00:00Z'))
    show('visible')
    await flushPromises()
    expect([planner.day, planner.picks.length, planner.screen]).toEqual([null, 0, 'say'])
    expect(localStorage.getItem('odyssey.day')).toBeNull()
  })
})
