import { afterEach, describe, expect, it, vi } from 'vitest'
import { DEVICE_FIX_DEADLINE_MS, getDevicePosition, plannerPrefs } from '~/lib/browserDeps'

function stubGeolocation(impl: Geolocation['getCurrentPosition'] | null) {
  vi.stubGlobal('navigator', impl ? { geolocation: { getCurrentPosition: impl } } : {})
}

afterEach(() => {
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

describe('plannerPrefs', () => {
  it('round-trips the radius (with its unit system) and the travel mode — nothing else', () => {
    plannerPrefs.save({ radius: { value: 5, unit: 'mi' }, travelMode: 'drive' })
    expect(plannerPrefs.load()).toEqual({ radius: { value: 5, unit: 'mi' }, travelMode: 'drive' })
    expect(Object.keys(localStorage)).toEqual(['odyssey.prefs'])
    expect(JSON.parse(localStorage.getItem('odyssey.prefs')!)).toEqual({ value: 5, unit: 'mi', travelMode: 'drive' })
  })

  it('ignores junk and survives blocked storage', () => {
    localStorage.setItem('odyssey.prefs', '{"value":"big","unit":"parsecs","travelMode":"teleport"}')
    expect(plannerPrefs.load()).toEqual({})
    localStorage.setItem('odyssey.prefs', 'not json')
    expect(plannerPrefs.load()).toBeNull()

    vi.stubGlobal('localStorage', { getItem: () => { throw new Error('blocked') }, setItem: () => { throw new Error('blocked') }, clear: () => {} })
    expect(plannerPrefs.load()).toBeNull()
    expect(() => plannerPrefs.save({ radius: { value: 2, unit: 'km' }, travelMode: 'walk' })).not.toThrow()
  })
})
