import { flushPromises } from '@vue/test-utils'
import { createPinia, disposePinia, setActivePinia, type Pinia } from 'pinia'
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { usePlannerStore } from '~/stores/planner'
import { useTripStore } from '~/stores/trip'
import { LISBON, makeContext } from '../fixtures'

// The two stores as the page has them: one browser, one API, and what the wiring alone decides.

const CODE = 'K7M2PQ4T'
let pinia: Pinia
let visits = 0
let calls: { method: string, path: string }[]
let onMap: boolean

const trip = () => ({
  code: CODE, name: 'Lisbon weekend', shareUrl: `https://odyssey.eugenebednik.com/t/${CODE}`, expiresAt: '2027-01-22T15:20:00Z', youAreHost: true, sharedPlan: null,
  members: [{
    id: 'm1', displayName: 'Roman', isHost: true, isYou: true, sharing: onMap,
    position: onMap ? { lat: LISBON.lat, lng: LISBON.lng, accuracyM: 12, at: '2026-12-23T15:43:51Z' } : null,
  }],
})

function answer(method: string, path: string): unknown {
  if (path === '/v1/session') return { token: 'anonymous', tokenType: 'Bearer', expiresAt: '2099-01-01T00:00:00Z', signInProviders: ['google'] }
  if (path === '/v1/locations/reverse') return { location: LISBON }
  if (path === '/v1/context') return makeContext()
  if (path.endsWith('/me/position')) onMap = method === 'PUT'
  if (path.startsWith(`/v1/trips/${CODE}`)) return { trip: trip() }
  return {}
}

const asked = (method: string, end: string) => calls.filter((c) => c.method === method && c.path.endsWith(end)).length

function show(state: 'visible' | 'hidden') {
  vi.spyOn(document, 'visibilityState', 'get').mockReturnValue(state)
  document.dispatchEvent(new Event('visibilitychange'))
}

beforeEach(() => {
  calls = []
  onMap = false
  localStorage.clear()
  // A page of its own each time: the client is kept per address for as long as the page lives.
  const apiBase = `http://api-${++visits}.test`
  vi.stubGlobal('useRuntimeConfig', () => ({ public: { apiBase } }))
  vi.stubGlobal('fetch', vi.fn(async (url: string, init?: RequestInit) => {
    const path = String(url).replace(apiBase, '')
    const method = init?.method ?? 'GET'
    calls.push({ method, path })
    return new Response(JSON.stringify(answer(method, path)), { status: 200, headers: { 'Content-Type': 'application/json' } })
  }))
  vi.stubGlobal('navigator', {
    language: 'en-GB',
    geolocation: {
      getCurrentPosition: (ok: PositionCallback) => ok({ coords: { latitude: LISBON.lat, longitude: LISBON.lng } } as GeolocationPosition),
      watchPosition: vi.fn((ok: PositionCallback) => {
        queueMicrotask(() => ok({ coords: { latitude: LISBON.lat, longitude: LISBON.lng, accuracy: 12 } } as GeolocationPosition))
        return 1
      }),
      clearWatch: vi.fn(),
    },
  })
  pinia = createPinia()
  setActivePinia(pinia)
})

afterEach(() => {
  useTripStore().close()
  usePlannerStore().stopFollowing()
  disposePinia(pinia)
  vi.unstubAllGlobals()
  localStorage.clear()
})

describe('opening the page', () => {
  it('asks for one session, whatever wants something first', async () => {
    const planner = usePlannerStore()
    const trips = useTripStore()

    await Promise.all([planner.init(), trips.restore()])
    await flushPromises()

    expect(planner.placeName).toBe('Lisbon')
    expect(trips.providers).toEqual(['google'])
    expect(asked('POST', '/v1/session')).toBe(1)
  })
})

describe('sharing and the screen', () => {
  async function inTrip() {
    localStorage.setItem(`odyssey.trip.${CODE}`, 'pass-1')
    await usePlannerStore().init()
    const trips = useTripStore()
    await trips.open(CODE)
    return trips
  }

  it('stops when the page is hidden and goes on when it is back, if it was turned on here', async () => {
    const trips = await inTrip()
    await trips.startSharing()
    await flushPromises()
    expect(trips.sharing && !trips.awaitingFix).toBe(true)
    expect(asked('PUT', '/me/position')).toBe(1)

    show('hidden')
    expect(trips.sharing).toBe(false)

    show('visible')
    await flushPromises()
    expect(trips.sharing && !trips.awaitingFix).toBe(true)
    expect(asked('PUT', '/me/position')).toBe(2)
  })

  it('never starts by itself, and looks at what the others see', async () => {
    onMap = true // from before the reload
    const trips = await inTrip()
    expect(trips.sharing).toBe(false)
    expect(trips.stillOnMap).toBe(true)

    show('hidden')
    onMap = false // too old to be shown by now
    show('visible')
    await flushPromises()

    expect(asked('PUT', '/me/position')).toBe(0)
    expect(trips.stillOnMap).toBe(false)
  })
})

describe('the name of the place', () => {
  it('does not have a member\'s route worked out a second time', async () => {
    const trips = useTripStore()
    const planner = usePlannerStore()
    await planner.init()
    await flushPromises()
    const route = vi.fn()
    trips.$patch({ trip: { ...trip(), youAreHost: false } as never })
    trips.routeToStop = route

    planner.loc!.label = 'Alfama · Lisbon'
    await flushPromises()

    expect(route).not.toHaveBeenCalled()
  })
})
