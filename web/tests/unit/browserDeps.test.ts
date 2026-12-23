import { afterEach, describe, expect, it, vi } from 'vitest'
import { DEVICE_FIX_DEADLINE_MS, browserApi, browserDeps, getDevicePosition, plannerPrefs, tripPasses, watchDevicePosition } from '~/lib/browserDeps'

function stubGeolocation(impl: Geolocation['getCurrentPosition'] | null) {
  vi.stubGlobal('navigator', impl ? { geolocation: { getCurrentPosition: impl } } : {})
}

/**
 * A browser's side of a watch: it reports to whoever called `watchPosition`, when the test says
 * so. Like a real one, it tells a watch nothing it was not asked to.
 */
function stubWatching() {
  const watches = new Map<number, { ok: PositionCallback, fail: PositionErrorCallback | null | undefined }>()
  let nextId = 1
  const watchPosition = vi.fn((ok: PositionCallback, fail?: PositionErrorCallback | null) => {
    watches.set(nextId, { ok, fail })
    return nextId++
  })
  const clearWatch = vi.fn((id: number) => void watches.delete(id))
  const getCurrentPosition = vi.fn()
  vi.stubGlobal('navigator', { geolocation: { watchPosition, clearWatch, getCurrentPosition } })

  return {
    watchPosition,
    clearWatch,
    getCurrentPosition,
    running: () => watches.size,
    report: (lat: number, lng: number) => watches.forEach((w) => w.ok({ coords: { latitude: lat, longitude: lng, accuracy: 40.4 } } as GeolocationPosition)),
    refuse: (code: number, message: string) => watches.forEach((w) => w.fail?.({ code, message } as GeolocationPositionError)),
  }
}

/** Everything a test started listening with, so that no watch outlives the test that made it. */
const stoppers: (() => void)[] = []

function listen() {
  const onFix = vi.fn()
  const onError = vi.fn()
  const stop = watchDevicePosition(onFix, onError)
  stoppers.push(stop)

  return { onFix, onError, stop }
}

afterEach(() => {
  stoppers.splice(0).forEach((stop) => stop())
  vi.unstubAllGlobals()
  vi.useRealTimers()
  localStorage.clear()
})

describe('getDevicePosition', () => {
  it('resolves with the fix', async () => {
    stubGeolocation((ok) => ok({ coords: { latitude: 38.7, longitude: -9.1 } } as GeolocationPosition))
    await expect(getDevicePosition()).resolves.toEqual({ lat: 38.7, lng: -9.1 })
  })

  it('rejects when denied or unsupported', async () => {
    stubGeolocation((_ok, fail) => fail?.({ code: 1, message: 'denied' } as GeolocationPositionError))
    await expect(getDevicePosition()).rejects.toBeTruthy()
    stubGeolocation(null)
    await expect(getDevicePosition()).rejects.toThrow('unavailable')
  })

  it('gives up when the permission prompt is ignored, so the gate can appear', async () => {
    vi.useFakeTimers()
    stubGeolocation(() => {}) // never answers
    const pending = getDevicePosition()
    const outcome = expect(pending).rejects.toThrow('timed out')
    await vi.advanceTimersByTimeAsync(DEVICE_FIX_DEADLINE_MS)
    await outcome
  })
})

describe('watchDevicePosition', () => {
  it('reports each fix, with the accuracy in whole metres', () => {
    const browser = stubWatching()
    const you = listen()

    browser.report(38.7, -9.1)

    expect(you.onFix).toHaveBeenCalledWith({ lat: 38.7, lng: -9.1, accuracyM: 40 })
  })

  it('holds one watch, however many are listening', () => {
    const browser = stubWatching()
    const pin = listen()
    const trip = listen()

    browser.report(38.7, -9.1)

    expect(browser.watchPosition).toHaveBeenCalledTimes(1)
    expect(pin.onFix).toHaveBeenCalledTimes(1)
    expect(trip.onFix).toHaveBeenCalledTimes(1)
  })

  // The failure this exists for: a browser reports a position once, so a second watch on a
  // device that is not moving heard nothing and timed out.
  it('tells a late listener at once what the running watch last reported', async () => {
    const browser = stubWatching()
    listen()
    browser.report(38.7, -9.1)

    const trip = listen()
    expect(trip.onFix).not.toHaveBeenCalled()
    await Promise.resolve()

    expect(trip.onFix).toHaveBeenCalledWith({ lat: 38.7, lng: -9.1, accuracyM: 40 })
    expect(browser.watchPosition).toHaveBeenCalledTimes(1)
  })

  it('tells a late listener nothing if it has already stopped', async () => {
    const browser = stubWatching()
    listen()
    browser.report(38.7, -9.1)

    const trip = listen()
    trip.stop()
    await Promise.resolve()

    expect(trip.onFix).not.toHaveBeenCalled()
  })

  it('keeps the watch while anyone is listening, and ends it with the last', () => {
    const browser = stubWatching()
    const pin = listen()
    const trip = listen()

    pin.stop()
    pin.stop()
    expect(browser.clearWatch).not.toHaveBeenCalled()
    browser.report(38.7, -9.1)
    expect(pin.onFix).not.toHaveBeenCalled()
    expect(trip.onFix).toHaveBeenCalledTimes(1)

    trip.stop()
    expect(browser.clearWatch).toHaveBeenCalledTimes(1)
    expect(browser.running()).toBe(0)
  })

  it('starts afresh after the last listener has gone, with nothing remembered', async () => {
    const browser = stubWatching()
    const before = listen()
    browser.report(38.7, -9.1)
    before.stop()

    const after = listen()
    await Promise.resolve()

    expect(browser.watchPosition).toHaveBeenCalledTimes(2)
    expect(after.onFix).not.toHaveBeenCalled()
  })

  it('passes the browser\'s timeout to everyone and keeps the watch', () => {
    const browser = stubWatching()
    const pin = listen()
    const trip = listen()

    browser.refuse(3, 'Timeout expired')

    expect(pin.onError).toHaveBeenCalledWith({ code: 3, message: 'Timeout expired' })
    expect(trip.onError).toHaveBeenCalledWith({ code: 3, message: 'Timeout expired' })
    expect(browser.clearWatch).not.toHaveBeenCalled()
  })

  it('does not hand a newcomer a position the device has since lost', async () => {
    const browser = stubWatching()
    listen()
    browser.report(38.7, -9.1)
    browser.refuse(2, 'Position unavailable')

    const trip = listen()
    await Promise.resolve()
    expect(trip.onFix).not.toHaveBeenCalled()

    browser.report(38.8, -9.2)
    expect(trip.onFix).toHaveBeenCalledWith({ lat: 38.8, lng: -9.2, accuracyM: 40 })
  })

  it('ends the watch on a refusal, so the next listener gets its own answer', () => {
    const browser = stubWatching()
    const pin = listen()

    browser.refuse(1, 'User denied Geolocation')

    expect(pin.onError).toHaveBeenCalledTimes(1)
    expect(browser.clearWatch).toHaveBeenCalledTimes(1)

    listen()
    expect(browser.watchPosition).toHaveBeenCalledTimes(2)
  })

  it('reports that it cannot, where there is no geolocation at all', () => {
    vi.stubGlobal('navigator', {})
    const you = listen()

    expect(you.onError).toHaveBeenCalledTimes(1)
    expect(String(you.onError.mock.calls[0]?.[0])).toContain('unavailable')
  })
})

describe('getDevicePosition, while a watch is running', () => {
  it('answers from the watch instead of asking the browser again', async () => {
    const browser = stubWatching()
    listen()
    browser.report(38.7, -9.1)

    await expect(getDevicePosition()).resolves.toEqual({ lat: 38.7, lng: -9.1 })
    expect(browser.getCurrentPosition).not.toHaveBeenCalled()
  })

  it('asks the browser when the watch has nothing yet', async () => {
    const browser = stubWatching()
    browser.getCurrentPosition.mockImplementation((ok: PositionCallback) => ok({ coords: { latitude: 41.1, longitude: -8.6 } } as GeolocationPosition))
    listen()

    await expect(getDevicePosition()).resolves.toEqual({ lat: 41.1, lng: -8.6 })
    expect(browser.getCurrentPosition).toHaveBeenCalledTimes(1)
  })
})

describe('browserApi', () => {
  // Each client asks for a session of its own, and one of them signing out would be news to nobody.
  it('is one client for the whole page', () => {
    expect(browserApi('http://api.test')).toBe(browserApi('http://api.test'))
    expect(browserDeps('http://api.test').api).toBe(browserApi('http://api.test'))
    expect(browserApi('http://other.test')).not.toBe(browserApi('http://api.test'))
  })
})

describe('tripPasses', () => {
  it('keeps one per trip, and forgets them all together with nothing else', () => {
    tripPasses.write('K7M2PQ4T', 'pass-1')
    tripPasses.write('AAAA2222', 'pass-2')
    localStorage.setItem('odyssey.prefs', '{}')
    localStorage.setItem('odyssey.left-trip', '{}')
    expect(tripPasses.read('K7M2PQ4T')).toBe('pass-1')

    tripPasses.clear()

    expect(tripPasses.read('K7M2PQ4T')).toBeNull()
    expect(tripPasses.read('AAAA2222')).toBeNull()
    expect(Object.keys(localStorage).sort()).toEqual(['odyssey.left-trip', 'odyssey.prefs'])
  })

  it('survives blocked storage', () => {
    vi.stubGlobal('localStorage', new Proxy({}, { get() { throw new Error('blocked') }, ownKeys() { throw new Error('blocked') } }))
    expect(() => tripPasses.clear()).not.toThrow()
    vi.unstubAllGlobals()
  })
})

describe('plannerPrefs', () => {
  it('round-trips the radius (with its unit system) and the travel mode — nothing else', () => {
    const prefs = { radius: { value: 5, unit: 'mi' as const }, travelMode: 'drive' as const, timeFormat: '12h' as const, temperatureUnit: 'c' as const }
    plannerPrefs.save(prefs)
    expect(plannerPrefs.load()).toEqual(prefs)
    expect(Object.keys(localStorage)).toEqual(['odyssey.prefs'])
    expect(JSON.parse(localStorage.getItem('odyssey.prefs')!)).toEqual({ value: 5, unit: 'mi', travelMode: 'drive', timeFormat: '12h', temperatureUnit: 'c' })
  })

  it('migration: preferences stored before the clock / temperature keys existed load without them', () => {
    localStorage.setItem('odyssey.prefs', '{"value":3,"unit":"mi","travelMode":"walk"}')
    expect(plannerPrefs.load()).toEqual({ radius: { value: 3, unit: 'mi' }, travelMode: 'walk' })
  })

  it('ignores junk and survives blocked storage', () => {
    localStorage.setItem('odyssey.prefs', '{"value":"big","unit":"parsecs","travelMode":"teleport","timeFormat":"13h","temperatureUnit":"k"}')
    expect(plannerPrefs.load()).toEqual({})
    localStorage.setItem('odyssey.prefs', 'not json')
    expect(plannerPrefs.load()).toBeNull()

    vi.stubGlobal('localStorage', { getItem: () => { throw new Error('blocked') }, setItem: () => { throw new Error('blocked') }, clear: () => {} })
    expect(plannerPrefs.load()).toBeNull()
    expect(() => plannerPrefs.save({ radius: { value: 2, unit: 'km' }, travelMode: 'walk', timeFormat: '24h', temperatureUnit: 'c' })).not.toThrow()
  })
})
