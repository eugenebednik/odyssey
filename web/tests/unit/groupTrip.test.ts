import { beforeEach, describe, expect, it, vi } from 'vitest'
import { ApiError } from '~/lib/apiClient'
import { createGroupTrip, sharedStopsFrom, type TripDeps } from '~/lib/groupTrip'
import type { MemberRoute, SharedPlan, Trip } from '~/types/api'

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

const refusedWith = (code: string, status: number, message = 'x') => async (): Promise<never> => {
  throw new ApiError({ code, status, message })
}
/** What the client throws when nothing answers. */
const offline = refusedWith('network_error', 0, 'Network request failed.')

const settle = async () => {
  for (let i = 0; i < 12; i++) await Promise.resolve()
}

function deferred<T>() {
  let resolve!: (value: T) => void
  const promise = new Promise<T>((res) => { resolve = res })
  return { promise, resolve }
}

/** `held` is the trip as the server has it when the test starts. */
function harness(apiOverrides: Partial<TripDeps['api']> = {}, held: Partial<Trip> = {}) {
  /** What one call changes, the next one sees, as on the real server. */
  const server = {
    trip: tripWith(held),
    place(position: { lat: number, lng: number, accuracyM?: number } | null) {
      server.trip.members = server.trip.members.map((m) => (m.isYou
        ? { ...m, sharing: position !== null, position: position && { lat: position.lat, lng: position.lng, accuracyM: position.accuracyM ?? null, at: '2026-09-25T10:00:00Z' } }
        : m))
    },
    /** Five minutes without a word from this device: the pin is no longer shown, `sharing` stays. */
    goQuiet() {
      server.trip.members = server.trip.members.map((m) => (m.isYou ? { ...m, position: null } : m))
    },
  }
  const answer = () => ({ trip: structuredClone(server.trip) })
  let watching = 0
  const store = new Map<string, string>()
  let leftMemory: { code: string, name: string } | null = null
  let onFix: ((fix: { lat: number, lng: number, accuracyM?: number }) => void) | null = null
  let onError: ((err: unknown) => void) | null = null
  const stopFix = vi.fn(() => { watching-- })
  const timers = new Map<number, () => void>()
  const deadlines = new Map<number, () => void>()
  let nextTimer = 1

  const standIn = {
    isSignedIn: false,
    signInProviders: ['apple', 'google'] as ('apple' | 'google')[],
    // The real client asks for an anonymous session here when it has not read one yet.
    loadSignInProviders: vi.fn(async (): Promise<('apple' | 'google')[]> => api.signInProviders),
    signIn: vi.fn(async () => ({ id: 'u1', displayName: 'Roman', email: null, provider: 'apple' as const })),
    signOut: vi.fn(),
    me: vi.fn(async () => ({ account: { id: 'u1', displayName: 'Roman', email: null, provider: 'apple' as const } })),
    deleteAccount: vi.fn(async () => {}),
    createTrip: vi.fn(async () => ({ ...answer(), tripToken: 'pass-1' })),
    myTrips: vi.fn(async () => ({ trips: [] })),
    joinTrip: vi.fn(async () => ({ ...answer(), tripToken: 'pass-2' })),
    trip: vi.fn(async () => answer()),
    putPosition: vi.fn(async (_code: string, _pass: string, position: { lat: number, lng: number, accuracyM?: number }) => {
      server.place(position)
      return answer()
    }),
    stopSharing: vi.fn(async () => {
      server.place(null)
      return answer()
    }),
    leaveTrip: vi.fn(async () => ({ left: true })),
    endTrip: vi.fn(async () => ({ ended: true })),
    sharePlan: vi.fn(async (_code: string, _pass: string, title: string, plan: SharedPlan['plan']) => {
      server.trip.sharedPlan = { title, setBy: 'Roman', setAt: '2026-10-05T09:20:00Z', plan }
      return answer()
    }),
    unsharePlan: vi.fn(async () => {
      server.trip.sharedPlan = null
      return answer()
    }),
    memberRoute: vi.fn(async (): Promise<MemberRoute> => ({
      stop: { index: 1, name: 'Mount Royal', lat: 45.5048, lng: -73.5878, arrive: '12:00', depart: '14:00' },
      minutes: 14, distanceMeters: 1120, encodedPolyline: 'abc', estimated: false,
    })),
  }
  const api = { ...standIn, ...(apiOverrides as Partial<typeof standIn>) }

  const deps: TripDeps = {
    api: api as unknown as TripDeps['api'],
    watchPosition: (fix, err) => {
      watching++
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
      clear: () => store.clear(),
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
    deps,
    server,
    store,
    /** Whether this page is asking the device where it is. */
    watching: () => watching,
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
    const h = harness({ trip: vi.fn(refusedWith('not_a_member', 401, 'That trip pass is not valid any more.')) })
    h.store.set('K7M2PQ4T', 'stale')

    await h.trip.open('K7M2PQ4T')

    expect(h.trip.joining.value).toBe('K7M2PQ4T')
    expect(h.store.get('K7M2PQ4T')).toBeUndefined()
    // The form is the answer to that. "Open the invite link again", above it, is not.
    expect(h.trip.error.value).toBeNull()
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
  })

  // Only a pass can tell an ended trip from a link that never worked. Dropping it on the first
  // "it has ended" turned the next reload into "You're invited to a trip".
  it('says so again on the next visit, instead of inviting', async () => {
    const h = harness({ trip: vi.fn(refusedWith('trip_ended', 410, 'This trip has ended.')) })
    await h.trip.create('Lisbon weekend')
    await h.trip.refresh()
    expect(h.trip.notice.value).toContain('ended')

    h.trip.dismissNotice()
    await h.trip.open('K7M2PQ4T')

    expect(h.trip.notice.value).toContain('ended')
    expect(h.trip.joining.value).toBeNull()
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

const plan: SharedPlan = {
  title: 'Museums · Mon 5 Oct',
  setBy: 'Roman',
  setAt: '2026-10-05T09:20:00Z',
  plan: { stops: [{ name: 'Maritime Museum', lat: 45.4986, lng: -73.5795, arrive: '10:00', depart: '11:30' }] },
}

// The report: "Put me on the map" with location blocked. The explanation was there for 20 to 50
// milliseconds, until the five-second refresh, which had nothing to do with it, went well.
describe('a message stays until it has been dealt with', () => {
  async function blocked() {
    const h = harness()
    await h.trip.create('Lisbon weekend')
    await h.trip.startSharing()
    h.failFix({ code: 1, message: 'User denied Geolocation' })
    await settle()
    expect(h.trip.error.value).toContain('not allowed')
    return h
  }

  it('through the refreshes that follow', async () => {
    const h = await blocked()

    h.trip.showPanel() // what the screen does as soon as there is something to say
    h.tick()
    await settle()

    expect(h.trip.error.value).toContain('not allowed')
    expect(h.trip.canRetry.value).toBe(false) // only the browser's settings can change it
  })

  it('and goes when the person does something about it, or puts it away', async () => {
    const h = await blocked()
    await h.trip.startSharing()
    expect(h.trip.error.value).toBeNull()

    const other = await blocked()
    other.trip.dismissError()
    expect(other.trip.error.value).toBeNull()
  })

  it('a refresh does not hide that something the person asked for failed', async () => {
    const h = harness({ unsharePlan: vi.fn(offline) }, { youAreHost: false, sharedPlan: plan })
    await h.trip.join('K7M2PQ4T', 'Ana')
    await settle()

    await h.trip.unsharePlan()
    h.tick()
    await h.trip.routeToStop(0) // another request that works, about something else
    await settle()

    expect(h.trip.error.value).toContain('reach Odyssey')
  })

  it('trouble sending a position is over once one gets through', async () => {
    const h = harness()
    await h.trip.create('Lisbon weekend')
    await h.trip.startSharing()
    h.api.putPosition.mockImplementationOnce(offline)
    h.fix({ lat: 38.71, lng: -9.13 })
    await settle()
    expect(h.trip.error.value).toContain('reach Odyssey')

    h.tick()
    await settle()

    expect(h.trip.error.value).toBeNull()
    expect(h.trip.awaitingFix.value).toBe(false)
  })

  it('a route that works again takes its own message away', async () => {
    const h = harness({}, { youAreHost: false, sharedPlan: plan })
    h.api.memberRoute.mockImplementationOnce(refusedWith('upstream_failed', 502))
    await h.trip.join('K7M2PQ4T', 'Ana')
    await settle()
    expect(h.trip.error.value).not.toBeNull()
    expect(h.trip.canRetry.value).toBe(true)

    await h.trip.retry()

    expect(h.trip.route.value?.stop.name).toBe('Mount Royal')
    expect(h.trip.error.value).toBeNull()
  })
})

describe('"Try again" in a trip', () => {
  it('does the thing that failed, with what the person gave the first time', async () => {
    const h = harness()
    h.api.createTrip.mockImplementationOnce(offline)
    await h.trip.create('Lisbon weekend')
    expect(h.trip.trip.value).toBeNull()
    expect(h.trip.canRetry.value).toBe(true)

    await h.trip.retry()

    expect(h.api.createTrip).toHaveBeenLastCalledWith('Lisbon weekend')
    expect(h.trip.trip.value?.name).toBe('Lisbon weekend')
    expect(h.trip.error.value).toBeNull()
    expect(h.trip.canRetry.value).toBe(false)
  })

  it('is not offered for what would fail the same way', async () => {
    const h = harness({ joinTrip: vi.fn(refusedWith('trip_full', 409)) })

    await h.trip.join('K7M2PQ4T', 'Ana')

    expect(h.trip.error.value).toContain('as many people')
    expect(h.trip.canRetry.value).toBe(false)
  })

  // Leaving or ending without a connection used to close the trip and throw the pass away: the
  // person was still in it, and had nothing left to leave it with.
  it.each(['leave', 'end'] as const)('to %s keeps the trip open until it has really happened', async (action) => {
    const h = harness({ leaveTrip: vi.fn(offline), endTrip: vi.fn(offline) })
    await h.trip.create('Lisbon weekend')

    await h.trip[action]()

    expect(h.trip.trip.value).not.toBeNull()
    expect(h.store.get('K7M2PQ4T')).toBe('pass-1')
    expect(h.trip.left.value).toBeNull()

    h.api.leaveTrip.mockImplementation(async () => ({ left: true }))
    h.api.endTrip.mockImplementation(async () => ({ ended: true }))
    await h.trip.retry()

    expect(h.trip.trip.value).toBeNull()
  })
})

describe('the sharing switch tells the truth', () => {
  const HERE = { lat: 38.71, lng: -9.13, accuracyM: 12 }

  async function onTheMap() {
    const h = harness()
    await h.trip.create('Lisbon weekend')
    await h.trip.startSharing()
    h.fix(HERE)
    await settle()
    expect(h.trip.sharing.value && !h.trip.awaitingFix.value).toBe(true)
    expect(h.trip.stillOnMap.value).toBe(false)
    return h
  }

  /** The page was reloaded while its position was still on everybody's map. */
  async function reloaded() {
    const h = harness()
    h.server.place(HERE)
    h.store.set('K7M2PQ4T', 'pass-1')
    await h.trip.open('K7M2PQ4T')
    return h
  }

  it('after a reload: not sending, and the others still see where you were', async () => {
    const h = await reloaded()

    expect(h.trip.sharing.value).toBe(false) // it used to say "You are on the map" and send nothing
    expect(h.trip.stillOnMap.value).toBe(true)
    expect(h.watching()).toBe(0)
  })

  it('after a reload nothing starts by itself, whatever happens to the page', async () => {
    const h = await reloaded()

    h.tick()
    h.trip.stopWatching()
    h.trip.resumeSharing()
    await settle()

    expect(h.watching()).toBe(0)
    expect(h.api.putPosition).not.toHaveBeenCalled()
  })

  it('after a reload it can be switched off, which erases what the others see', async () => {
    const h = await reloaded()

    await h.trip.stopSharing()

    expect(h.api.stopSharing).toHaveBeenCalledWith('K7M2PQ4T', 'pass-1')
    expect(h.trip.stillOnMap.value).toBe(false)
    expect(h.trip.pins.value).toEqual([])
  })

  it('once the last position is too old to be shown, nobody sees you and the switch is off', async () => {
    const h = await reloaded()

    h.server.goQuiet()
    await h.trip.refresh()

    expect(h.trip.stillOnMap.value).toBe(false)
    expect(h.trip.sharing.value).toBe(false)
  })

  it('back from another app, sharing goes on, because it was turned on here', async () => {
    const h = await onTheMap()

    h.trip.stopWatching()
    expect(h.watching()).toBe(0)
    h.trip.resumeSharing()

    expect(h.watching()).toBe(1)
    expect(h.trip.sharing.value).toBe(true)
    // Until the device answers, the others look at the position from before the switch.
    expect(h.trip.awaitingFix.value).toBe(true)
    expect(h.trip.stillOnMap.value).toBe(true)

    h.fix({ lat: 38.72, lng: -9.14 })
    await settle()
    expect(h.api.putPosition).toHaveBeenLastCalledWith('K7M2PQ4T', 'pass-1', { lat: 38.72, lng: -9.14 })
    expect(h.trip.awaitingFix.value).toBe(false)
    expect(h.trip.stillOnMap.value).toBe(false)
  })

  it('back from another app, what was switched off or refused stays off', async () => {
    const off = await onTheMap()
    await off.trip.stopSharing()
    off.trip.stopWatching()
    off.trip.resumeSharing()
    expect(off.watching()).toBe(0)

    const refused = harness()
    await refused.trip.create('Lisbon weekend')
    await refused.trip.startSharing()
    refused.failFix({ code: 1, message: 'User denied Geolocation' })
    await settle()
    refused.trip.stopWatching()
    refused.trip.resumeSharing()
    expect(refused.watching()).toBe(0)
  })

  it('back from another app without a position in time: taken off the map, as the message says', async () => {
    const h = await onTheMap()
    h.trip.stopWatching()
    h.trip.resumeSharing()

    h.expireFixDeadline()
    await settle()

    expect(h.trip.error.value).toContain('Could not get a position')
    expect(h.trip.canRetry.value).toBe(true)
    expect(h.trip.sharing.value).toBe(false)
    expect(h.trip.stillOnMap.value).toBe(false)
  })

  it('says it is looking again when the others have lost you', async () => {
    const h = await onTheMap()
    h.failFix({ code: 2, message: 'Position unavailable' })

    h.server.goQuiet()
    await h.trip.refresh()

    expect(h.trip.sharing.value).toBe(true)
    expect(h.trip.awaitingFix.value).toBe(true)
  })

  it('switching off that did not reach the server says so, and can be tried again', async () => {
    const h = await onTheMap()
    h.api.stopSharing.mockImplementationOnce(offline)

    await h.trip.stopSharing()

    expect(h.watching()).toBe(0)
    expect(h.trip.sharing.value).toBe(false)
    expect(h.trip.stillOnMap.value).toBe(true)
    expect(h.trip.error.value).toContain('reach Odyssey')

    await h.trip.retry()
    expect(h.trip.stillOnMap.value).toBe(false)
  })

  it('a refresh asked before switching off cannot put you back on the map', async () => {
    const h = await onTheMap()
    const slow = deferred<{ trip: Trip }>()
    h.api.trip.mockReturnValueOnce(slow.promise)
    const before = structuredClone(h.server.trip)
    const refreshing = h.trip.refresh()

    await h.trip.stopSharing()
    slow.resolve({ trip: before })
    await refreshing

    expect(h.trip.stillOnMap.value).toBe(false)
  })

  it('a position on its way is erased too', async () => {
    const h = await onTheMap()
    const slow = deferred<void>()
    h.api.putPosition.mockImplementationOnce(async (_code, _pass, position) => {
      await slow.promise
      h.server.place(position)
      return { trip: structuredClone(h.server.trip) }
    })
    h.tick()

    const stopping = h.trip.stopSharing()
    await settle()
    expect(h.api.stopSharing).not.toHaveBeenCalled() // it would be overtaken by the position
    slow.resolve()
    await stopping

    expect(h.server.trip.members.find((m) => m.isYou)?.position).toBeNull()
    expect(h.trip.stillOnMap.value).toBe(false)
  })

  // The position was already on its way when the browser said no. That it arrived does not make
  // the refusal old news.
  it('keeps saying why it stopped when a position lands just after', async () => {
    const h = await onTheMap()
    const slow = deferred<void>()
    h.api.putPosition.mockImplementationOnce(async () => {
      await slow.promise
      return { trip: structuredClone(h.server.trip) }
    })
    h.tick()

    h.failFix({ code: 1, message: 'User denied Geolocation' })
    slow.resolve()
    await settle()

    expect(h.trip.error.value).toContain('not allowed')
    expect(h.trip.stillOnMap.value).toBe(false)
  })

  it('does not blame the device when it is the connection that is slow', async () => {
    const h = harness({ putPosition: vi.fn(offline) })
    await h.trip.create('Lisbon weekend')
    await h.trip.startSharing()
    h.fix(HERE)
    await settle()

    h.expireFixDeadline()

    expect(h.trip.error.value).toContain('reach Odyssey')
    expect(h.trip.sharing.value).toBe(true) // still trying, and saying so
    expect(h.trip.awaitingFix.value).toBe(true)
  })

  it('does not carry over to another trip', async () => {
    const h = await onTheMap()
    h.server.trip = tripWith({ code: 'AAAA2222', name: 'Porto' })
    h.store.set('AAAA2222', 'pass-9')
    h.api.putPosition.mockClear()

    await h.trip.open('AAAA2222')
    h.tick()
    h.trip.resumeSharing()
    await settle()

    expect(h.trip.trip.value?.name).toBe('Porto')
    expect(h.trip.sharing.value).toBe(false)
    expect(h.watching()).toBe(0)
    expect(h.api.putPosition).not.toHaveBeenCalled()
  })

  // Such a browser says so before the call that asked has even returned.
  it('in a browser without location, the button works the second time as well', async () => {
    const h = harness()
    const asked = vi.fn()
    h.deps.watchPosition = (_onFix, onError) => {
      asked()
      onError(new Error('Geolocation unavailable'))
      return () => {}
    }
    await h.trip.create('Lisbon weekend')

    await h.trip.startSharing()
    await h.trip.startSharing()

    expect(asked).toHaveBeenCalledTimes(2)
    expect(h.trip.error.value).toContain('cannot give Odyssey a position')
    expect(h.timerCount()).toBe(1) // the refresh, and no ping left running
    expect(h.deadlineCount()).toBe(0)
  })
})

// "Head for Maritime Museum", eleven seconds after the plan was taken off, with the way there.
describe('a plan taken off the trip takes its route along', () => {
  async function onTheWay() {
    const h = harness({}, { youAreHost: false, sharedPlan: plan })
    await h.trip.join('K7M2PQ4T', 'Ana')
    await settle()
    expect(h.trip.route.value).not.toBeNull()
    return h
  }

  it('for the one who took it off', async () => {
    const h = await onTheWay()

    await h.trip.unsharePlan()
    h.tick()
    await settle()

    expect(h.trip.route.value).toBeNull()
    expect(h.trip.routePath.value).toBeNull()
    expect(h.trip.routing.value).toBe(false)
  })

  it('for everybody else, however they hear of it', async () => {
    const byRefresh = await onTheWay()
    byRefresh.server.trip.sharedPlan = null
    await byRefresh.trip.refresh()
    expect(byRefresh.trip.route.value).toBeNull()

    // Someone who is sharing hears it from the answer to their own position.
    const byPosition = await onTheWay()
    await byPosition.trip.startSharing()
    byPosition.server.trip.sharedPlan = null
    byPosition.fix({ lat: 45.52, lng: -73.57 })
    await settle()
    expect(byPosition.trip.route.value).toBeNull()
  })

  it('a new plan heard of that way is routed to at once', async () => {
    const h = await onTheWay()
    await h.trip.startSharing()
    h.api.memberRoute.mockClear()
    h.server.trip.sharedPlan = { ...plan, title: 'Lunch', setAt: '2026-10-05T11:00:00Z' }

    h.fix({ lat: 45.52, lng: -73.57 })
    await settle()

    expect(h.api.memberRoute).toHaveBeenCalledTimes(1)
  })

  it('a route that was still being worked out is dropped', async () => {
    const h = await onTheWay()
    const slow = deferred<MemberRoute>()
    h.api.memberRoute.mockReturnValueOnce(slow.promise)
    const asked = h.trip.routeToStop(0)

    await h.trip.unsharePlan()
    slow.resolve({ stop: { index: 0, name: 'Maritime Museum', lat: 45.4986, lng: -73.5795, arrive: '10:00', depart: '11:30' }, minutes: 9, distanceMeters: 700, encodedPolyline: null, estimated: false })
    await asked

    expect(h.trip.route.value).toBeNull()
    expect(h.trip.routing.value).toBe(false)
  })

  it('a tap that comes just too late is not an error', async () => {
    const h = await onTheWay()
    h.server.trip.sharedPlan = null
    h.api.memberRoute.mockImplementationOnce(refusedWith('no_shared_plan', 409, 'This trip has no plan to go to yet.'))

    await h.trip.routeToStop(0)
    await settle()

    expect(h.trip.route.value).toBeNull()
    expect(h.trip.error.value).toBeNull()
    expect(h.trip.sharedStops.value).toEqual([])
  })

  it('only the last stop tapped counts', async () => {
    const h = await onTheWay()
    const slow = deferred<MemberRoute>()
    h.api.memberRoute.mockReturnValueOnce(slow.promise)
    const first = h.trip.routeToStop(0)
    await h.trip.routeToStop(1)

    slow.resolve({ stop: { index: 0, name: 'Maritime Museum', lat: 45.4986, lng: -73.5795, arrive: '10:00', depart: '11:30' }, minutes: 9, distanceMeters: 700, encodedPolyline: null, estimated: false })
    await first

    expect(h.trip.route.value?.stop.index).toBe(1)
  })
})

// The report: after "Sign out" the address still opened the live trip, with everyone on it, and
// the signed-out browser could end the trip for all of them.
describe('signing out leaves nothing behind for the next person', () => {
  async function hosting() {
    const h = harness({ isSignedIn: true } as never)
    await h.trip.restore()
    await h.trip.create('Lisbon weekend')
    h.store.set('AAAA2222', 'pass-of-another-trip')
    return h
  }

  it('closes the open trip and forgets every pass', async () => {
    const h = await hosting()

    h.trip.signOut()

    expect(h.trip.trip.value).toBeNull()
    expect(h.trip.members.value).toEqual([])
    expect(h.timerCount()).toBe(0)
    expect(h.store.size).toBe(0)

    // The same address again: no pass, no account, so a stranger to this trip.
    h.api.isSignedIn = false
    h.api.trip.mockClear()
    await h.trip.open('K7M2PQ4T')
    expect(h.api.trip).not.toHaveBeenCalled()
    expect(h.trip.trip.value).toBeNull()
  })

  it('forgets the trip it offered to go back to', async () => {
    const h = await hosting()
    await h.trip.leave()
    expect(h.leftMemory()).not.toBeNull()

    h.trip.signOut()

    expect(h.trip.left.value).toBeNull()
    expect(h.leftMemory()).toBeNull()
  })

  it('takes the position off the map while it still can', async () => {
    const h = await hosting()
    await h.trip.startSharing()
    h.fix({ lat: 38.71, lng: -9.13 })
    await settle()

    h.trip.signOut()
    await settle()

    expect(h.watching()).toBe(0)
    expect(h.api.stopSharing).toHaveBeenCalledWith('K7M2PQ4T', 'pass-1')
    expect(h.server.trip.members.find((m) => m.isYou)?.position).toBeNull()
    expect(h.trip.trip.value).toBeNull() // and its answer does not open the trip again
  })

  it('an answer still on its way does not bring the trip back', async () => {
    const h = await hosting()
    const slow = deferred<{ trip: Trip }>()
    h.api.trip.mockReturnValueOnce(slow.promise)
    const refreshing = h.trip.refresh()

    h.trip.signOut()
    slow.resolve({ trip: tripWith() })
    await refreshing

    expect(h.trip.trip.value).toBeNull()
  })

  it('nor does a list of trips that was still on its way', async () => {
    const h = await hosting()
    const slow = deferred<{ trips: Trip[] }>()
    h.api.myTrips.mockReturnValueOnce(slow.promise as never)
    const creating = h.trip.create('Porto')
    await settle()

    h.trip.signOut()
    slow.resolve({ trips: [tripWith()] })
    await creating

    expect(h.trip.myTrips.value).toEqual([])
  })

  it('deleting the account does the same', async () => {
    const h = await hosting()

    await h.trip.deleteAccount()

    expect(h.trip.trip.value).toBeNull()
    expect(h.timerCount()).toBe(0)
    expect(h.store.size).toBe(0)
  })
})

describe('a trip link, before we know who opened it', () => {
  // A signed-in person was asked "Say what to call you", because the page asked before it knew.
  it('waits for the account instead of inviting its owner', async () => {
    const h = harness({ isSignedIn: true } as never)
    const me = deferred<Awaited<ReturnType<typeof h.api.me>>>()
    h.api.me.mockReturnValueOnce(me.promise)

    const opening = h.trip.open('K7M2PQ4T')
    await settle()
    expect(h.trip.joining.value).toBeNull()
    expect(h.trip.opening.value).toBe(true)

    me.resolve({ account: { id: 'u1', displayName: 'Roman', email: null, provider: 'apple' } })
    await opening

    expect(h.api.joinTrip).toHaveBeenCalledWith('K7M2PQ4T', 'Roman')
    expect(h.trip.joining.value).toBeNull()
    expect(h.trip.opening.value).toBe(false)
  })

  it('does not keep a guest waiting: without a sign-in there is nothing to look up', async () => {
    const h = harness({ loadSignInProviders: vi.fn(() => new Promise<never>(() => {})) })
    void h.trip.restore()

    await h.trip.open('K7M2PQ4T')

    expect(h.trip.joining.value).toBe('K7M2PQ4T')
  })

  it('invites somebody whose sign-in has run out', async () => {
    const h = harness({ isSignedIn: true } as never)
    // What the client does with a token the server no longer takes.
    h.api.me.mockImplementationOnce(async () => {
      h.api.isSignedIn = false
      return refusedWith('sign_in_required', 401)()
    })

    await h.trip.open('K7M2PQ4T')

    expect(h.trip.joining.value).toBe('K7M2PQ4T')
    expect(h.trip.error.value).toBeNull()
  })

  it('no connection is not an invitation: it can be tried again, and the pass is kept', async () => {
    const guest = harness({ trip: vi.fn(offline) })
    guest.store.set('K7M2PQ4T', 'pass-2')
    await guest.trip.open('K7M2PQ4T')
    expect(guest.trip.joining.value).toBeNull()
    expect(guest.trip.error.value).toContain('reach Odyssey')
    expect(guest.store.get('K7M2PQ4T')).toBe('pass-2')

    guest.api.trip.mockImplementation(async () => ({ trip: tripWith() }))
    await guest.trip.retry()
    expect(guest.trip.trip.value?.code).toBe('K7M2PQ4T')
    expect(guest.api.joinTrip).not.toHaveBeenCalled() // the same member, not a second pin

    const host = harness({ isSignedIn: true, me: vi.fn(offline) } as never)
    await host.trip.open('K7M2PQ4T')
    expect(host.trip.joining.value).toBeNull()
    expect(host.trip.canRetry.value).toBe(true)
  })

  it('a link that is known to be dead is not an invitation either', async () => {
    const h = harness({ trip: vi.fn(refusedWith('trip_not_found', 404, 'That trip link is not valid any more.')) })
    h.store.set('K7M2PQ4T', 'pass-from-before')

    await h.trip.open('K7M2PQ4T')

    expect(h.trip.joining.value).toBeNull()
    expect(h.trip.error.value).toContain('not valid any more')
    expect(h.store.get('K7M2PQ4T')).toBeUndefined()
  })

  it('looks the account up once, however many parts of the page ask', async () => {
    const h = harness({ isSignedIn: true } as never)

    await Promise.all([h.trip.restore(), h.trip.restore(), h.trip.open('K7M2PQ4T')])
    await h.trip.restore()

    expect(h.api.me).toHaveBeenCalledTimes(1)
    expect(h.api.loadSignInProviders).toHaveBeenCalledTimes(1)
  })
})
