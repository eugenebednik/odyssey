import { beforeEach, describe, expect, it, vi } from 'vitest'
import { ApiError } from '~/lib/apiClient'
import { createGroupTrip, sharedStopsFrom, type TripDeps } from '~/lib/groupTrip'
import type { Trip } from '~/types/api'

function tripWith(overrides: Partial<Trip> = {}): Trip {
  return {
    code: 'K7M2PQ4T',
    name: 'Lisbon weekend',
    shareUrl: 'https://odyssey.eugenebednik.com/t/K7M2PQ4T',
    expiresAt: '2026-10-25T15:20:00Z',
    youAreHost: true,
    sharedPlan: null,
    members: [
      { id: 'm1', displayName: 'Roman', isHost: true, isYou: true, sharing: false, position: null },
      { id: 'm2', displayName: 'Eugene', isHost: false, isYou: false, sharing: false, position: null },
    ],
    ...overrides,
  }
}

function harness(apiOverrides: Partial<TripDeps['api']> = {}) {
  const store = new Map<string, string>()
  let leftMemory: { code: string, name: string } | null = null
  let onFix: ((fix: { lat: number, lng: number, accuracyM?: number }) => void) | null = null
  let onError: ((err: unknown) => void) | null = null
  const stopFix = vi.fn()
  const timers = new Map<number, () => void>()
  const deadlines = new Map<number, () => void>()
  let nextTimer = 1

  const api = {
    isSignedIn: false,
    signInProviders: ['apple', 'google'] as ('apple' | 'google')[],
    // The real client asks for an anonymous session here when it has not read one yet.
    loadSignInProviders: vi.fn(async (): Promise<('apple' | 'google')[]> => api.signInProviders),
    signIn: vi.fn(async () => ({ id: 'u1', displayName: 'Roman', email: null, provider: 'apple' as const })),
    signOut: vi.fn(),
    me: vi.fn(async () => ({ account: { id: 'u1', displayName: 'Roman', email: null, provider: 'apple' as const } })),
    deleteAccount: vi.fn(async () => {}),
    createTrip: vi.fn(async () => ({ trip: tripWith(), tripToken: 'pass-1' })),
    myTrips: vi.fn(async () => ({ trips: [] })),
    joinTrip: vi.fn(async () => ({ trip: tripWith(), tripToken: 'pass-2' })),
    trip: vi.fn(async () => ({ trip: tripWith() })),
    putPosition: vi.fn(async () => ({ trip: tripWith() })),
    stopSharing: vi.fn(async () => ({ trip: tripWith() })),
    leaveTrip: vi.fn(async () => ({ left: true })),
    endTrip: vi.fn(async () => ({ ended: true })),
    sharePlan: vi.fn(async () => ({ trip: tripWith({ sharedPlan: {
      title: 'Museums · Mon 5 Oct', setBy: 'Roman', setAt: '2026-10-05T09:20:00Z',
      plan: { stops: [{ name: 'Montreal Museum of Fine Arts', lat: 45.4986, lng: -73.5795 }] },
    } }) })),
    unsharePlan: vi.fn(async () => ({ trip: tripWith({ sharedPlan: null }) })),
    memberRoute: vi.fn(async () => ({
      stop: { index: 1, name: 'Mount Royal', lat: 45.5048, lng: -73.5878, arrive: '12:00', depart: '14:00' },
      minutes: 14, distanceMeters: 1120, encodedPolyline: 'abc', estimated: false,
    })),
    ...apiOverrides,
  }

  const deps: TripDeps = {
    api: api as unknown as TripDeps['api'],
    watchPosition: (fix, err) => {
      onFix = fix
      onError = err
      return stopFix
    },
    leftTrips: {
      read: () => leftMemory,
      write: (trip: { code: string, name: string } | null) => { leftMemory = trip },
    },
    here: () => ({ lat: 45.52, lng: -73.57 }),
    travelMode: () => 'walk' as const,
    localTime: () => '2026-10-08T12:30',
    passes: {
      read: (code) => store.get(code) ?? null,
      write: (code, pass) => {
        if (pass === null) store.delete(code)
        else store.set(code, pass)
      },
    },
    setInterval: (fn) => {
      timers.set(nextTimer, fn)
      return nextTimer++
    },
    clearInterval: (handle) => {
      timers.delete(handle)
    },
    setTimeout: (fn) => {
      deadlines.set(nextTimer, fn)
      return nextTimer++
    },
    clearTimeout: (handle) => {
      deadlines.delete(handle)
    },
  }

  return {
    trip: createGroupTrip(deps),
    api,
    store,
    stopFix,
    fix: (v: { lat: number, lng: number, accuracyM?: number }) => onFix?.(v),
    failFix: (e: unknown) => onError?.(e),
    tick: () => timers.forEach((fn) => fn()),
    leftMemory: () => leftMemory,
    expireFixDeadline: () => deadlines.forEach((fn) => fn()),
    timerCount: () => timers.size,
    deadlineCount: () => deadlines.size,
  }
}

describe('joining', () => {
  it('asks for a name when the device holds no pass for that link', async () => {
    const h = harness()

    await h.trip.open('K7M2PQ4T')

    expect(h.trip.joining.value).toBe('K7M2PQ4T')
    expect(h.api.trip).not.toHaveBeenCalled()
  })

  // A guest who reloads must not become a second pin, which is the whole reason the pass is
  // kept separately from the session token.
  it('rejoins silently when a pass is already held', async () => {
    const h = harness()
    await h.trip.join('K7M2PQ4T', 'Eugene')
    const reopened = harness()
    reopened.store.set('K7M2PQ4T', 'pass-2')

    await reopened.trip.open('K7M2PQ4T')

    expect(reopened.trip.joining.value).toBeNull()
    expect(reopened.api.joinTrip).not.toHaveBeenCalled()
    expect(reopened.api.trip).toHaveBeenCalledWith('K7M2PQ4T', 'pass-2')
  })

  it('falls back to asking for a name when the held pass is no longer good', async () => {
    const h = harness({ trip: vi.fn(async () => { throw new Error('gone') }) })
    h.store.set('K7M2PQ4T', 'stale')

    await h.trip.open('K7M2PQ4T')

    expect(h.trip.joining.value).toBe('K7M2PQ4T')
    expect(h.store.get('K7M2PQ4T')).toBeUndefined()
  })

  // Being asked "what should the others call you?" about your own trip is nonsense, and the
  // API already hands a signed-in person their existing membership back.
  it('rejoins a signed-in person under their account name instead of asking', async () => {
    const h = harness({ isSignedIn: true } as never)
    await h.trip.restore()

    await h.trip.open('K7M2PQ4T')

    expect(h.trip.joining.value).toBeNull()
    expect(h.api.joinTrip).toHaveBeenCalledWith('K7M2PQ4T', 'Roman')
  })

  // "Not now" on the join form: the invite goes away and nobody becomes a member by it.
  it('can decline an invite without joining', async () => {
    const h = harness()
    await h.trip.open('K7M2PQ4T')

    h.trip.cancelJoining()

    expect(h.trip.joining.value).toBeNull()
    expect(h.api.joinTrip).not.toHaveBeenCalled()
  })

  it('does not share anything just by joining', async () => {
    const h = harness()

    await h.trip.join('K7M2PQ4T', 'Eugene')

    expect(h.trip.sharing.value).toBe(false)
    expect(h.api.putPosition).not.toHaveBeenCalled()
  })
})

describe('sharing where you are', () => {
  beforeEach(() => vi.clearAllMocks())

  // After the first one has landed, a phone reporting many times a second still produces one
  // request per interval, carrying wherever it has got to.
  it('batches later fixes onto the interval', async () => {
    const h = harness()
    await h.trip.create('Lisbon weekend')
    await h.trip.startSharing()

    h.fix({ lat: 38.70, lng: -9.12, accuracyM: 20 })
    await Promise.resolve()
    await Promise.resolve()
    expect(h.api.putPosition).toHaveBeenCalledTimes(1)

    h.fix({ lat: 38.71, lng: -9.13, accuracyM: 12 })
    h.fix({ lat: 38.72, lng: -9.14, accuracyM: 8 })
    h.tick()
    await Promise.resolve()

    expect(h.api.putPosition).toHaveBeenCalledTimes(2)
    expect(h.api.putPosition).toHaveBeenLastCalledWith('K7M2PQ4T', 'pass-1', { lat: 38.72, lng: -9.14, accuracyM: 8 })
  })

  // Withdrawing consent has to erase what the server holds, not just stop sending.
  it('erases the position on the server when sharing stops', async () => {
    const h = harness()
    await h.trip.create('Lisbon weekend')
    await h.trip.startSharing()

    await h.trip.stopSharing()

    expect(h.api.stopSharing).toHaveBeenCalledWith('K7M2PQ4T', 'pass-1')
    expect(h.stopFix).toHaveBeenCalled()
    expect(h.trip.sharing.value).toBe(false)
  })

  // Hiding the page is not withdrawal: the device stops reporting, and the position we already
  // sent ages out on its own.
  it('stops reporting when the page goes away, without erasing anything', async () => {
    const h = harness()
    await h.trip.create('Lisbon weekend')
    await h.trip.startSharing()

    h.trip.stopWatching()

    expect(h.stopFix).toHaveBeenCalled()
    expect(h.api.stopSharing).not.toHaveBeenCalled()
    expect(h.trip.sharing.value).toBe(false)
  })

  // Found in a browser: permission granted, no position ever produced, and the switch sat
  // there saying "Sharing where you are" while the server still had nothing.
  it('does not claim to be sharing until a position has actually landed', async () => {
    const h = harness()
    await h.trip.create('Lisbon weekend')

    await h.trip.startSharing()

    expect(h.trip.sharing.value).toBe(true)
    expect(h.trip.awaitingFix.value).toBe(true)

    h.fix({ lat: 38.71, lng: -9.13 })
    await Promise.resolve()
    await Promise.resolve()

    expect(h.trip.awaitingFix.value).toBe(false)
  })

  it('sends the first fix at once rather than waiting out the interval', async () => {
    const h = harness()
    await h.trip.create('Lisbon weekend')
    await h.trip.startSharing()

    h.fix({ lat: 38.71, lng: -9.13 })
    await Promise.resolve()

    expect(h.api.putPosition).toHaveBeenCalledTimes(1)
  })

  it('gives up when permission is granted but no position ever arrives', async () => {
    const h = harness()
    await h.trip.create('Lisbon weekend')
    await h.trip.startSharing()

    h.expireFixDeadline()

    expect(h.trip.sharing.value).toBe(false)
    expect(h.trip.awaitingFix.value).toBe(false)
    expect(h.trip.error.value).toContain('Could not get a position')
    expect(h.stopFix).toHaveBeenCalled()
  })

  it('gives up sharing when the browser refuses a fix, and says that is what happened', async () => {
    const h = harness()
    await h.trip.create('Lisbon weekend')
    await h.trip.startSharing()

    h.failFix({ code: 1, message: 'User denied Geolocation' })
    await Promise.resolve()

    expect(h.trip.sharing.value).toBe(false)
    expect(h.trip.error.value).toContain('not allowed')
    expect(h.trip.error.value).not.toContain('unexpected')
    expect(h.api.stopSharing).toHaveBeenCalledTimes(1)
  })

  it('says so when the browser has no way to give a position', async () => {
    const h = harness()
    await h.trip.create('Lisbon weekend')
    await h.trip.startSharing()

    h.failFix(new Error('Geolocation unavailable'))
    await Promise.resolve()

    expect(h.trip.sharing.value).toBe(false)
    expect(h.trip.error.value).toContain('cannot give Odyssey a position')
  })

  // What a browser does 15 seconds into a watch with no fix: it reports a timeout and keeps the
  // watch running. That used to end the attempt as "an unexpected problem".
  it('keeps waiting when the browser\'s own time limit passes before a first fix', async () => {
    const h = harness()
    await h.trip.create('Lisbon weekend')
    await h.trip.startSharing()

    h.failFix({ code: 3, message: 'Timeout expired' })
    await Promise.resolve()

    expect(h.trip.sharing.value).toBe(true)
    expect(h.trip.awaitingFix.value).toBe(true)
    expect(h.trip.error.value).toBeNull()
    expect(h.stopFix).not.toHaveBeenCalled()
    expect(h.api.stopSharing).not.toHaveBeenCalled()

    h.fix({ lat: 38.71, lng: -9.13 })
    await Promise.resolve()
    await Promise.resolve()

    expect(h.api.putPosition).toHaveBeenCalledTimes(1)
    expect(h.trip.awaitingFix.value).toBe(false)
  })

  it('says what to check, not that Odyssey broke, when no position comes at all', async () => {
    const h = harness()
    await h.trip.create('Lisbon weekend')
    await h.trip.startSharing()

    h.failFix({ code: 3, message: 'Timeout expired' })
    h.expireFixDeadline()

    expect(h.trip.sharing.value).toBe(false)
    expect(h.trip.error.value).toContain('Could not get a position')
    expect(h.trip.error.value).toContain('location is switched on')
    expect(h.api.putPosition).not.toHaveBeenCalled()
  })

  it('stays on the map through a browser timeout once it has a position', async () => {
    const h = harness()
    await h.trip.create('Lisbon weekend')
    await h.trip.startSharing()
    h.fix({ lat: 38.71, lng: -9.13 })
    await Promise.resolve()
    await Promise.resolve()

    h.failFix({ code: 3, message: 'Timeout expired' })
    h.tick()
    await Promise.resolve()

    expect(h.trip.sharing.value).toBe(true)
    expect(h.trip.error.value).toBeNull()
    expect(h.api.putPosition).toHaveBeenCalledTimes(2)
  })

  it('stops sending a position the device has since lost, until it has one again', async () => {
    const h = harness()
    await h.trip.create('Lisbon weekend')
    await h.trip.startSharing()
    h.fix({ lat: 38.71, lng: -9.13 })
    await Promise.resolve()
    await Promise.resolve()
    expect(h.api.putPosition).toHaveBeenCalledTimes(1)

    h.failFix({ code: 2, message: 'Position unavailable' })
    h.tick()
    await Promise.resolve()

    expect(h.trip.sharing.value).toBe(true)
    expect(h.trip.error.value).toBeNull()
    expect(h.api.putPosition).toHaveBeenCalledTimes(1)

    h.fix({ lat: 38.72, lng: -9.14 })
    h.tick()
    await Promise.resolve()

    expect(h.api.putPosition).toHaveBeenCalledTimes(2)
    expect(h.api.putPosition).toHaveBeenLastCalledWith('K7M2PQ4T', 'pass-1', { lat: 38.72, lng: -9.14 })
  })

  it('sends nothing before a first fix arrives', async () => {
    const h = harness()
    await h.trip.create('Lisbon weekend')
    await h.trip.startSharing()

    h.tick()
    await Promise.resolve()

    expect(h.api.putPosition).not.toHaveBeenCalled()
  })
})

describe('the map', () => {
  it('draws only the members with something worth drawing', async () => {
    const withPins = tripWith({
      members: [
        { id: 'm1', displayName: 'Roman', isHost: true, isYou: true, sharing: true, position: { lat: 38.7, lng: -9.1, accuracyM: 10, at: '2026-09-25T10:00:00Z' } },
        { id: 'm2', displayName: 'Eugene', isHost: false, isYou: false, sharing: false, position: null },
        { id: 'm3', displayName: 'Ana', isHost: false, isYou: false, sharing: true, position: null },
      ],
    })
    const h = harness({ createTrip: vi.fn(async () => ({ trip: withPins, tripToken: 'pass-1' })) })

    await h.trip.create('Lisbon weekend')

    // Ana has sharing on but has gone quiet; she is in the list and not on the map.
    expect(h.trip.members.value).toHaveLength(3)
    expect(h.trip.pins.value.map((m) => m.displayName)).toEqual(['Roman'])
    expect(h.trip.you.value?.displayName).toBe('Roman')
  })

  // "Hide" used to call close(), which cleared the trip — so everyone else's pins vanished off
  // the map and the refresh stopped, which is the opposite of what the button says it does.
  it('keeps the trip and the pins alive while the panel is collapsed', async () => {
    const h = harness()
    await h.trip.create('Lisbon weekend')
    const timers = h.timerCount()

    h.trip.hidePanel()

    expect(h.trip.panelHidden.value).toBe(true)
    expect(h.trip.trip.value).not.toBeNull()
    expect(h.timerCount()).toBe(timers) // still refreshing
  })

  it('asks for a fresh picture when the panel comes back', async () => {
    const h = harness()
    await h.trip.create('Lisbon weekend')
    h.trip.hidePanel()
    const before = vi.mocked(h.api.trip).mock.calls.length

    h.trip.showPanel()
    await Promise.resolve()

    expect(h.trip.panelHidden.value).toBe(false)
    expect(vi.mocked(h.api.trip).mock.calls.length).toBe(before + 1)
  })

  it('closes properly when the trip is actually gone', async () => {
    const h = harness()
    await h.trip.create('Lisbon weekend')
    h.trip.hidePanel()

    h.trip.close()

    expect(h.trip.trip.value).toBeNull()
    expect(h.trip.panelHidden.value).toBe(false) // not left collapsed for the next trip
    expect(h.timerCount()).toBe(0)
  })

  it('closes the trip when it has genuinely gone', async () => {
    const gone = new ApiError({ code: 'trip_not_found', status: 404, message: 'gone' })
    const h = harness({ trip: vi.fn(async () => { throw gone }) })
    await h.trip.create('Lisbon weekend')

    await h.trip.refresh()

    expect(h.trip.trip.value).toBeNull()
    expect(h.store.get('K7M2PQ4T')).toBeUndefined()
  })

  it('tells you by name when the host ends the trip under you', async () => {
    const ended = new ApiError({ code: 'trip_ended', status: 410, message: 'This trip has ended.' })
    const h = harness({ trip: vi.fn(async () => { throw ended }) })
    await h.trip.create('Lisbon weekend')

    await h.trip.refresh()

    expect(h.trip.notice.value).toContain('Lisbon weekend')
    expect(h.trip.notice.value).toContain('ended')
    // Not an error: nothing failed, and dressing it as one sends people looking for a problem.
    expect(h.trip.error.value).toBeNull()
    expect(h.trip.trip.value).toBeNull()
    expect(h.store.get('K7M2PQ4T')).toBeUndefined()
    expect(h.timerCount()).toBe(0)
  })

  // The notice is the one thing that has to outlive the trip it describes — it is read after
  // the map has emptied, not before.
  it('keeps the notice up until it is dismissed', async () => {
    const ended = new ApiError({ code: 'trip_ended', status: 410, message: 'This trip has ended.' })
    const h = harness({ trip: vi.fn(async () => { throw ended }) })
    await h.trip.create('Lisbon weekend')
    await h.trip.refresh()

    expect(h.trip.notice.value).not.toBeNull()
    h.trip.dismissNotice()
    expect(h.trip.notice.value).toBeNull()
  })

  it('says so rather than asking you to rejoin when you reopen an ended trip', async () => {
    const ended = new ApiError({ code: 'trip_ended', status: 410, message: 'This trip has ended.' })
    const h = harness({ trip: vi.fn(async () => { throw ended }) })
    h.store.set('K7M2PQ4T', 'pass-2')

    await h.trip.open('K7M2PQ4T')

    expect(h.trip.notice.value).toContain('ended')
    expect(h.trip.joining.value).toBeNull()
    expect(h.api.joinTrip).not.toHaveBeenCalled()
    expect(h.store.get('K7M2PQ4T')).toBeUndefined()
  })

  it('tells you when a position lands in a trip that has gone', async () => {
    const ended = new ApiError({ code: 'trip_ended', status: 410, message: 'This trip has ended.' })
    const h = harness({ putPosition: vi.fn(async () => { throw ended }) })
    await h.trip.create('Lisbon weekend')
    await h.trip.startSharing()
    h.fix({ lat: 38.71, lng: -9.13 })
    await Promise.resolve()
    await Promise.resolve()

    expect(h.trip.notice.value).toContain('ended')
    expect(h.trip.trip.value).toBeNull()
  })

  // A blip used to throw someone out of a live trip and delete the pass that would have let
  // them back in without rejoining — for one failed request out of a refresh every 5 seconds.
  it('rides out a transient failure without closing the trip or dropping the pass', async () => {
    const blip = new ApiError({ code: 'server_error', status: 503, message: 'upstream hiccup' })
    const h = harness({ trip: vi.fn(async () => { throw blip }) })
    await h.trip.create('Lisbon weekend')

    await h.trip.refresh()

    expect(h.trip.trip.value).not.toBeNull()
    expect(h.store.get('K7M2PQ4T')).toBe('pass-1')
  })

  it('clears an earlier complaint once a refresh works again', async () => {
    const h = harness()
    await h.trip.create('Lisbon weekend')
    h.trip.error.value = 'something earlier'

    await h.trip.refresh()

    expect(h.trip.error.value).toBeNull()
  })

  it('stops both timers when the trip closes', async () => {
    const h = harness()
    await h.trip.create('Lisbon weekend')
    await h.trip.startSharing()
    expect(h.timerCount()).toBe(2)

    h.trip.close()

    expect(h.timerCount()).toBe(0)
  })
})

describe('which sign-in buttons to show', () => {
  // Sign in with Apple needs a paid Apple developer enrolment. A deployment without one should
  // show a Google button and no Apple button, rather than one that can only fail.
  it('offers only the providers the deployment can actually use', async () => {
    const h = harness({ signInProviders: ['google'] } as never)

    await h.trip.restore()

    expect(h.trip.providers.value).toEqual(['google'])
  })

  it('offers none when signing in is not set up at all', async () => {
    const h = harness({ signInProviders: [] } as never)

    await h.trip.restore()

    expect(h.trip.providers.value).toEqual([])
  })

  // The client learns the providers from an anonymous session, and a visit that starts signed in
  // never asks for one by itself. Signing out then showed "Signing in is not set up on this
  // deployment yet" on a deployment where it is.
  it('still offers them after signing out of a visit that started signed in', async () => {
    const h = harness({ isSignedIn: true, signInProviders: [] } as never)
    h.api.loadSignInProviders = vi.fn(async () => {
      h.api.signInProviders = ['google']
      return h.api.signInProviders
    })

    await h.trip.restore()
    expect(h.trip.isSignedIn.value).toBe(true)
    expect(h.trip.providers.value).toEqual(['google'])

    h.trip.signOut()

    expect(h.trip.isSignedIn.value).toBe(false)
    expect(h.trip.providers.value).toEqual(['google'])
  })

  it('takes what the client knows by the time of signing out', async () => {
    // The API could not be reached when the page opened, and answered later.
    const h = harness({ isSignedIn: true, signInProviders: [] } as never)
    h.api.loadSignInProviders = vi.fn(async () => { throw new Error('offline') })

    await h.trip.restore()
    expect(h.trip.providers.value).toEqual([])

    h.api.signInProviders = ['google']
    h.trip.signOut()

    expect(h.trip.providers.value).toEqual(['google'])
  })
})

describe('the account', () => {
  it('restores a session kept from a previous visit', async () => {
    const h = harness({ isSignedIn: true } as never)

    await h.trip.restore()

    expect(h.trip.account.value?.displayName).toBe('Roman')
    expect(h.trip.isSignedIn.value).toBe(true)
  })

  it('treats a rejected stored session as simply signed out', async () => {
    const h = harness({ isSignedIn: true, me: vi.fn(async () => { throw new Error('nope') }) } as never)

    await h.trip.restore()

    expect(h.trip.account.value).toBeNull()
  })

  it('clears everything on this device when the account is deleted', async () => {
    const h = harness()
    await h.trip.signIn('apple', 'mock:roman')
    await h.trip.create('Lisbon weekend')

    await h.trip.deleteAccount()

    expect(h.trip.account.value).toBeNull()
    expect(h.trip.trip.value).toBeNull()
    expect(h.trip.myTrips.value).toEqual([])
  })
})

describe('handing a plan to the group', () => {
  const stops = [{ name: 'Montreal Museum of Fine Arts', lat: 45.4986, lng: -73.5795 }]

  it('puts the plan on the trip everyone is looking at', async () => {
    const h = harness()
    await h.trip.create('Lisbon weekend')

    await h.trip.sharePlan('Museums · Mon 5 Oct', { stops })

    expect(h.api.sharePlan).toHaveBeenCalledWith('K7M2PQ4T', 'pass-1', 'Museums · Mon 5 Oct', { stops })
    expect(h.trip.trip.value?.sharedPlan?.title).toBe('Museums · Mon 5 Oct')
    expect(h.trip.trip.value?.sharedPlan?.setBy).toBe('Roman')
  })

  it('does nothing without a trip to hand it to', async () => {
    const h = harness()

    await h.trip.sharePlan('Museums', { stops })

    expect(h.api.sharePlan).not.toHaveBeenCalled()
  })

  it('takes it back off again', async () => {
    const h = harness()
    await h.trip.create('Lisbon weekend')
    await h.trip.sharePlan('Museums · Mon 5 Oct', { stops })

    await h.trip.unsharePlan()

    expect(h.trip.trip.value?.sharedPlan).toBeNull()
  })

  // The trip-ended path runs through guard(), so it has to survive this route too.
  it('says the trip has ended if it went while the plan was being shared', async () => {
    const ended = new ApiError({ code: 'trip_ended', status: 410, message: 'This trip has ended.' })
    const h = harness({ sharePlan: vi.fn(async () => { throw ended }) })
    await h.trip.create('Lisbon weekend')

    await h.trip.sharePlan('Museums', { stops })

    expect(h.trip.notice.value).toContain('ended')
    expect(h.trip.trip.value).toBeNull()
  })
})

describe('the stops a trip stores', () => {
  // The planner keeps coordinates under `location`; a trip keeps them at the top level. Handing
  // the plan over as it arrives typechecks through a cast and then fails at the API with "the
  // plan.stops.0.lat field is required" — which is what it did, in production, on the first
  // real click.
  it('lifts each stop\'s coordinates out of location', () => {
    const plan = {
      stops: [
        { name: 'Montreal Museum of Fine Arts', location: { lat: 45.4986, lng: -73.5795 }, order: 1 },
        { name: 'Mount Royal', location: { lat: 45.5048, lng: -73.5878 }, order: 2 },
      ],
    } as unknown as Parameters<typeof sharedStopsFrom>[0]

    expect(sharedStopsFrom(plan)).toEqual({
      stops: [
        { name: 'Montreal Museum of Fine Arts', lat: 45.4986, lng: -73.5795 },
        { name: 'Mount Royal', lat: 45.5048, lng: -73.5878 },
      ],
    })
  })

  it('keeps the visiting order', () => {
    const plan = {
      stops: [
        { name: 'First', location: { lat: 1, lng: 2 } },
        { name: 'Second', location: { lat: 3, lng: 4 } },
        { name: 'Third', location: { lat: 5, lng: 6 } },
      ],
    } as unknown as Parameters<typeof sharedStopsFrom>[0]

    expect(sharedStopsFrom(plan).stops.map((s) => s.name)).toEqual(['First', 'Second', 'Third'])
  })
})

describe('being on somebody else\'s trip', () => {
  const sharedPlan = {
    title: 'Museums · Mon 5 Oct',
    setBy: 'Roman',
    setAt: '2026-10-08T09:20:00Z',
    plan: { stops: [
      { name: 'Museum', lat: 45.4986, lng: -73.5795, arrive: '10:00', depart: '11:30' },
      { name: 'Mount Royal', lat: 45.5048, lng: -73.5878, arrive: '12:00', depart: '14:00' },
    ] },
  }
  const asMember = (overrides = {}) =>
    tripWith({ youAreHost: false, sharedPlan, ...overrides })

  it('knows the difference between hosting and joining', async () => {
    const host = harness()
    await host.trip.create('Lisbon weekend')
    expect(host.trip.isMember.value).toBe(false)

    const guest = harness({ joinTrip: vi.fn(async () => ({ trip: asMember(), tripToken: 'pass-2' })) })
    await guest.trip.join('K7M2PQ4T', 'Ana')
    expect(guest.trip.isMember.value).toBe(true)
  })

  // The first question a member has is "where am I supposed to be?", so it is answered on
  // opening rather than after a refresh tick or a tap.
  it('asks for its own way there as soon as the trip opens', async () => {
    const h = harness({ joinTrip: vi.fn(async () => ({ trip: asMember(), tripToken: 'pass-2' })) })

    await h.trip.join('K7M2PQ4T', 'Ana')
    await Promise.resolve()
    await Promise.resolve()

    expect(h.api.memberRoute).toHaveBeenCalledWith('K7M2PQ4T', 'pass-2', {
      origin: { lat: 45.52, lng: -73.57 },
      mode: 'walk',
      localTime: '2026-10-08T12:30',
    })
    expect(h.trip.route.value?.stop.name).toBe('Mount Royal')
  })

  it('routes where you tap instead, when you tap', async () => {
    const h = harness({ joinTrip: vi.fn(async () => ({ trip: asMember(), tripToken: 'pass-2' })) })
    await h.trip.join('K7M2PQ4T', 'Ana')

    await h.trip.routeToStop(0)

    expect(h.api.memberRoute).toHaveBeenLastCalledWith('K7M2PQ4T', 'pass-2', expect.objectContaining({ stopIndex: 0 }))
  })

  // The host's plan is a loop from the host's doorstep. Drawing it for a member would trace a
  // path they are not on, from a place they are not at.
  it('draws the member\'s own line, not the plan\'s', async () => {
    const h = harness({ joinTrip: vi.fn(async () => ({ trip: asMember(), tripToken: 'pass-2' })) })
    await h.trip.join('K7M2PQ4T', 'Ana')
    await Promise.resolve()
    await Promise.resolve()

    expect(h.trip.routePath.value?.length).toBeGreaterThan(1)
  })

  it('falls back to a straight line when no route came back', async () => {
    const h = harness({
      joinTrip: vi.fn(async () => ({ trip: asMember(), tripToken: 'pass-2' })),
      memberRoute: vi.fn(async () => ({
        stop: { index: 0, name: 'Museum', lat: 45.4986, lng: -73.5795, arrive: '10:00', depart: '11:30' },
        minutes: 9, distanceMeters: 700, encodedPolyline: null, estimated: true,
      })),
    })
    await h.trip.join('K7M2PQ4T', 'Ana')
    await Promise.resolve()
    await Promise.resolve()

    expect(h.trip.routePath.value).toEqual([
      { lat: 45.52, lng: -73.57 },
      { lat: 45.4986, lng: -73.5795 },
    ])
  })

  it('asks nothing of the server when there is no plan to go to', async () => {
    const h = harness({ joinTrip: vi.fn(async () => ({ trip: tripWith({ youAreHost: false, sharedPlan: null }), tripToken: 'pass-2' })) })

    await h.trip.join('K7M2PQ4T', 'Ana')
    await h.trip.routeToStop()

    expect(h.api.memberRoute).not.toHaveBeenCalled()
    expect(h.trip.route.value).toBeNull()
  })

  // Hosting your own trip means the planner stays: you made the day, you can change it.
  it('never routes the host', async () => {
    const h = harness()
    await h.trip.create('Lisbon weekend')

    await h.trip.routeToStop()

    expect(h.api.memberRoute).not.toHaveBeenCalled()
  })
})

describe('leaving a trip, and coming back', () => {
  const asMember = () => tripWith({ youAreHost: false })

  // The point of leaving: you get your own app back.
  it('hands the app back', async () => {
    const h = harness({ joinTrip: vi.fn(async () => ({ trip: asMember(), tripToken: 'pass-2' })) })
    await h.trip.join('K7M2PQ4T', 'Ana')
    expect(h.trip.isMember.value).toBe(true)

    await h.trip.leave()

    expect(h.trip.trip.value).toBeNull()
    expect(h.trip.isMember.value).toBe(false)
    expect(h.trip.route.value).toBeNull()
    // The pass goes: the row and the position went with it on the server.
    expect(h.store.get('K7M2PQ4T')).toBeUndefined()
  })

  it('remembers what you left, by name', async () => {
    const h = harness({ joinTrip: vi.fn(async () => ({ trip: asMember(), tripToken: 'pass-2' })) })
    await h.trip.join('K7M2PQ4T', 'Ana')

    await h.trip.leave()

    expect(h.trip.left.value).toEqual({ code: 'K7M2PQ4T', name: 'Lisbon weekend' })
    // Across reloads, not just this page view.
    expect(h.leftMemory()).toEqual({ code: 'K7M2PQ4T', name: 'Lisbon weekend' })
  })

  it('puts you back and clears the offer', async () => {
    const h = harness({ joinTrip: vi.fn(async () => ({ trip: asMember(), tripToken: 'pass-2' })) })
    await h.trip.join('K7M2PQ4T', 'Ana')
    await h.trip.leave()

    await h.trip.rejoin('Ana')

    expect(h.trip.trip.value?.code).toBe('K7M2PQ4T')
    expect(h.trip.left.value).toBeNull()
    expect(h.leftMemory()).toBeNull()
  })

  it('lets you forget it instead', async () => {
    const h = harness({ joinTrip: vi.fn(async () => ({ trip: asMember(), tripToken: 'pass-2' })) })
    await h.trip.join('K7M2PQ4T', 'Ana')
    await h.trip.leave()

    h.trip.forgetLeftTrip()

    expect(h.trip.left.value).toBeNull()
    expect(h.leftMemory()).toBeNull()
  })

  // Opening the same trip by its link, rather than by the button, should also retire the offer.
  it('retires the offer when you arrive by the link instead', async () => {
    const h = harness({ joinTrip: vi.fn(async () => ({ trip: asMember(), tripToken: 'pass-2' })) })
    await h.trip.join('K7M2PQ4T', 'Ana')
    await h.trip.leave()
    expect(h.trip.left.value).not.toBeNull()

    await h.trip.join('K7M2PQ4T', 'Ana')

    expect(h.trip.left.value).toBeNull()
  })
})
