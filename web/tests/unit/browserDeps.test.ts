import { afterEach, describe, expect, it, vi } from 'vitest'
import {
  browserApi, browserDayStore, browserDeps, DEVICE_FIX_TIMEOUT_MS, getDevicePosition, leftTrips, onChangedElsewhere, onForgottenElsewhere, openTrips, plannerPrefs, tidyUp, tripPasses,
  watchDevicePosition, watchLocationPermission,
} from '~/lib/browserDeps'
import type { StoredDay } from '~/lib/dayStore'
import { memoryTrail } from '~/lib/trail'
import { ART, MARKET, NEW_YORK_ZONE, SOHO } from '../fixtures'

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

  // While its question is on screen nothing may run out: the browser counts from the moment it may look.
  it('leaves the deadline to the browser', async () => {
    vi.useFakeTimers()
    const getCurrentPosition = vi.fn() // the question is on screen, and nobody answers it
    stubGeolocation(getCurrentPosition)
    const done = vi.fn()
    getDevicePosition().then(done, done)
    await vi.advanceTimersByTimeAsync(10 * 60_000)
    expect(done).not.toHaveBeenCalled()
    expect(getCurrentPosition.mock.calls[0]![2]).toMatchObject({ timeout: DEVICE_FIX_TIMEOUT_MS })
  })
})

describe('watchLocationPermission', () => {
  function stubPermission(state: PermissionState | Error) {
    const status = Object.assign(new EventTarget(), { state })
    vi.stubGlobal('navigator', { permissions: { query: vi.fn(() => (state instanceof Error ? Promise.reject(state) : Promise.resolve(status))) } })
    return (next: PermissionState) => {
      status.state = next
      status.dispatchEvent(new Event('change'))
    }
  }

  it('says how it is, and again when somebody allows it in the browser\'s settings', async () => {
    const change = stubPermission('denied')
    const heard = vi.fn()
    const stop = watchLocationPermission(heard)
    await Promise.resolve()
    expect(heard.mock.calls).toEqual([['denied']])
    change('granted')
    expect(heard).toHaveBeenLastCalledWith('granted')
    stop()
    change('denied')
    expect(heard).toHaveBeenCalledTimes(2)
  })

  it('says nothing in a browser that cannot tell', async () => {
    const heard = vi.fn()
    stubPermission(new TypeError('not a permission'))
    watchLocationPermission(heard)
    await Promise.resolve()
    vi.stubGlobal('navigator', {})
    expect(() => watchLocationPermission(heard)()).not.toThrow()
    expect(heard).not.toHaveBeenCalled()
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

// Chrome hands a position to a page once. Taken by the question "where am I", it is not told again to a
// watch that starts in the same moment, until the device moves.
describe('watchDevicePosition, right after getDevicePosition', () => {
  const ask = async () => {
    const browser = stubWatching()
    browser.getCurrentPosition.mockImplementation((ok: PositionCallback) => ok({ coords: { latitude: 41.1, longitude: -8.6, accuracy: 12.4 } } as GeolocationPosition))
    await getDevicePosition()
    return browser
  }

  it('starts with what was just found', async () => {
    await ask()
    const trip = listen()
    await Promise.resolve()
    expect(trip.onFix).toHaveBeenCalledExactlyOnceWith({ lat: 41.1, lng: -8.6, accuracyM: 12 })
  })

  it('waits for the browser when that was a while ago: somebody may have moved on', async () => {
    vi.useFakeTimers()
    await ask()
    vi.advanceTimersByTime(6_000)
    const trip = listen()
    await Promise.resolve()
    expect(trip.onFix).not.toHaveBeenCalled()
  })
})

describe('browserApi', () => {
  // Each client asks for a session of its own, and one of them signing out would be news to nobody.
  it('is one client for the whole page', () => {
    expect(browserApi('http://api.test')).toBe(browserApi('http://api.test'))
    expect(browserDeps('http://api.test', memoryTrail()).api).toBe(browserApi('http://api.test'))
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

describe('leftTrips', () => {
  it('remembers a code and a name, and forgets them', () => {
    leftTrips.write({ code: 'K7M2PQ4T', name: 'SoHo, Dec 23' })
    expect(leftTrips.read()).toEqual({ code: 'K7M2PQ4T', name: 'SoHo, Dec 23' })
    leftTrips.write(null)
    expect(leftTrips.read()).toBeNull()
    expect(localStorage.length).toBe(0)
  })
})

describe('tidyUp', () => {
  const NOW = new Date('2026-12-23T17:40:00Z')
  /** A pass as the server makes them, for a trip that is over at that time. */
  const passUntil = (end: string) => `${btoa('{"alg":"HS256"}')}.${btoa(JSON.stringify({ typ: 'trip', cod: 'x?>', exp: Date.parse(end) / 1000 })).replace(/\+/g, '-').replace(/\//g, '_').replace(/=+$/, '')}.signature`

  it('passesOfTripsThatAreOverGo', () => {
    tripPasses.write('AAAA2222', passUntil('2026-12-23T17:00:00Z'))
    tripPasses.write('K7M2PQ4T', passUntil('2026-12-24T17:00:00Z'))
    // One that nobody can read is the server's to judge.
    tripPasses.write('BBBB3333', 'something else')
    openTrips.write([{ code: 'AAAA2222', name: 'Porto' }])
    leftTrips.write({ code: 'CCCC4444', name: 'Lisbon' })
    tidyUp(NOW)
    expect(tripPasses.codes().sort()).toEqual(['BBBB3333', 'K7M2PQ4T'])
    expect([openTrips.read(), localStorage.getItem('odyssey.open-trip')]).toEqual([[], null])
    expect(leftTrips.read()?.name).toBe('Lisbon')

    const soho = { code: 'K7M2PQ4T', name: 'SoHo', endsAt: '2026-12-24T05:00:00Z' }
    openTrips.write([soho, { code: 'AAAA2222', name: 'Porto' }])
    tidyUp(NOW)
    expect(openTrips.read()).toEqual([soho])
    // As an earlier Odyssey wrote it: its name is known, and its end is asked for.
    localStorage.setItem('odyssey.open-trip', JSON.stringify({ code: 'K7M2PQ4T', name: 'SoHo', passed: true, endsAt: 5 }))
    expect(openTrips.read()).toEqual([{ code: 'K7M2PQ4T', name: 'SoHo' }])
    for (const wrong of ['5', '"x"', '[null, {"code": 1}]', '{']) {
      localStorage.setItem('odyssey.open-trip', wrong)
      expect([wrong, openTrips.read()]).toEqual([wrong, []])
    }
  })

  it('a day that is over goes too, and one that is not stays', () => {
    const day: StoredDay = {
      version: 1, changedAt: '2026-12-23T17:40:00.000Z', picks: [ART], day: null, place: SOHO, placeSource: 'typed', zone: NEW_YORK_ZONE,
      when: { kind: 'now' }, reach: { mode: 'walk', minutes: 30 }, dayMode: null,
    }
    browserDayStore.save(day)
    tidyUp(new Date('2026-12-24T17:00:00Z'))
    expect(browserDayStore.load()).not.toBeNull()
    tidyUp(new Date('2026-12-25T17:00:00Z'))
    expect(localStorage.getItem('odyssey.day')).toBeNull()
  })

  it('is no trouble where storage is blocked', () => {
    vi.stubGlobal('localStorage', new Proxy({}, { get() { throw new Error('blocked') } }))
    expect(() => tidyUp(NOW)).not.toThrow()
    vi.unstubAllGlobals()
  })
})

describe('plannerPrefs', () => {
  const prefs = { units: 'imperial' as const, timeFormat: '12h' as const, temperatureUnit: 'c' as const, reach: { mode: 'drive' as const, minutes: 20 } }

  it('round-trips how things are shown and how far to look, and nothing else', () => {
    plannerPrefs.save(prefs)
    expect(plannerPrefs.load()).toEqual(prefs)
    expect(Object.keys(localStorage)).toEqual(['odyssey.prefs'])
    expect(JSON.parse(localStorage.getItem('odyssey.prefs')!)).toEqual(prefs)
  })

  it('reads what an earlier version kept: the radius becomes the nearest of the eight', () => {
    localStorage.setItem('odyssey.prefs', '{"value":3,"unit":"mi","travelMode":"walk"}')
    expect(plannerPrefs.load()).toEqual({ units: 'imperial', reach: { mode: 'walk', minutes: 60 } })
    localStorage.setItem('odyssey.prefs', '{"value":2,"unit":"km","travelMode":"walk","timeFormat":"24h","temperatureUnit":"c"}')
    expect(plannerPrefs.load()).toEqual({ units: 'metric', reach: { mode: 'walk', minutes: 30 }, timeFormat: '24h', temperatureUnit: 'c' })
    localStorage.setItem('odyssey.prefs', '{"value":2,"unit":"km","travelMode":"drive"}')
    expect(plannerPrefs.load()).toEqual({ units: 'metric', reach: { mode: 'drive', minutes: 10 } })
  })

  it('ignores junk and survives blocked storage', () => {
    localStorage.setItem('odyssey.prefs', '{"value":"big","unit":"parsecs","travelMode":"teleport","timeFormat":"13h","temperatureUnit":"k","reach":{"mode":"walk","minutes":31}}')
    expect(plannerPrefs.load()).toEqual({})
    localStorage.setItem('odyssey.prefs', 'not json')
    expect(plannerPrefs.load()).toBeNull()

    vi.stubGlobal('localStorage', { getItem: () => { throw new Error('blocked') }, setItem: () => { throw new Error('blocked') }, clear: () => {} })
    expect(plannerPrefs.load()).toBeNull()
    expect(() => plannerPrefs.save(prefs)).not.toThrow()
  })
})

describe('browserDayStore', () => {
  const day: StoredDay = {
    version: 1, changedAt: '2026-12-23T17:40:00.000Z', picks: [ART], day: null, place: SOHO, placeSource: 'typed', zone: NEW_YORK_ZONE,
    when: { kind: 'now' }, reach: { mode: 'walk', minutes: 30 }, dayMode: null,
  }

  it('keeps one day under one key', () => {
    expect(browserDayStore.load()).toBeNull()
    expect(browserDayStore.save(day)).toBe(true)
    expect(browserDayStore.load()).toEqual({ ...day, draft: null })
    expect(Object.keys(localStorage)).toEqual(['odyssey.day'])
    browserDayStore.clear()
    expect(localStorage.length).toBe(0)
  })

  it('removes what it cannot read', () => {
    localStorage.setItem('odyssey.day', '{"version":0}')
    expect(browserDayStore.load()).toBeNull()
    expect(localStorage.getItem('odyssey.day')).toBeNull()
  })

  it('says when it could not be kept, and leaves no older day behind', () => {
    browserDayStore.save(day)
    const storage = localStorage
    vi.stubGlobal('localStorage', {
      removeItem: (key: string) => storage.removeItem(key),
      setItem: () => { throw new DOMException('full', 'QuotaExceededError') },
    })
    expect(browserDayStore.save(day)).toBe(false)
    vi.unstubAllGlobals()
    expect(localStorage.getItem('odyssey.day')).toBeNull()
  })

  it('without room for it, the older day goes, and the other tabs do not take that for "cleared"', () => {
    browserDayStore.save(day)
    const heard = vi.fn()
    const stop = onChangedElsewhere(heard)
    const storage = localStorage
    const pass = (newValue: string | null) => window.dispatchEvent(new StorageEvent('storage', { key: 'odyssey.day', newValue }))
    // Full: only what is no longer than before still fits.
    vi.stubGlobal('localStorage', {
      getItem: (key: string) => storage.getItem(key),
      removeItem: (key: string) => { storage.removeItem(key); pass(null) },
      setItem: (key: string, value: string) => {
        if (value.length > (storage.getItem(key) ?? '').length) throw new DOMException('full', 'QuotaExceededError')
        storage.setItem(key, value)
        pass(value)
      },
    })
    expect(browserDayStore.save({ ...day, picks: [ART, MARKET] })).toBe(false)
    // Nor when that tab is loaded again: nothing is there, and that is no news either.
    expect(browserDayStore.load()).toBeNull()
    expect(heard.mock.calls).toEqual([['not kept']])
    vi.unstubAllGlobals()
    expect(localStorage.getItem('odyssey.day')).not.toContain(ART.name)
    // With room again it is kept as ever, and a real "Clear my day" is heard.
    expect(browserDayStore.save(day)).toBe(true)
    expect(browserDayStore.load()?.picks).toHaveLength(1)
    pass(null)
    expect(heard).toHaveBeenLastCalledWith(null)
    stop()
  })

  it('works, without keeping anything, where storage is blocked', () => {
    vi.stubGlobal('localStorage', new Proxy({}, { get() { throw new Error('blocked') } }))
    expect(browserDayStore.load()).toBeNull()
    expect(browserDayStore.save(day)).toBe(false)
    expect(() => browserDayStore.clearEverywhere()).not.toThrow()
    vi.unstubAllGlobals()
  })

  it('tells the other tabs when somebody signs out, and only then', () => {
    const heard = vi.fn()
    const stop = onForgottenElsewhere(heard)
    /** What another tab hears of a change made in this one. */
    const pass = (newValue: string | null) => window.dispatchEvent(new StorageEvent('storage', { key: 'odyssey.day', newValue }))
    const written: (string | null)[] = []
    vi.stubGlobal('localStorage', { setItem: (_: string, value: string) => written.push(value), removeItem: () => written.push(null) })

    browserDayStore.save(day)
    browserDayStore.clear()
    written.splice(0).forEach(pass)
    expect(heard).not.toHaveBeenCalled()

    browserDayStore.clearEverywhere()
    expect(written.at(-1)).toBeNull()
    written.splice(0).forEach(pass)
    expect(heard).toHaveBeenCalledTimes(1)
    stop()
    pass('forget')
    expect(heard).toHaveBeenCalledTimes(1)
  })
})
