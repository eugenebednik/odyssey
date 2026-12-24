import { describe, expect, it, vi } from 'vitest'
import { ApiError } from '~/lib/apiClient'
import { createGroupTrip, LOST_AFTER_MS, type KnownTrip, type TripDeps } from '~/lib/groupTrip'
import type { Message, PermissionState } from '~/lib/planner'
import type { Account, MemberRoute, SharedPlan, Trip, TripMember, TripPlan } from '~/types/api'
import { ANA, DATE, makeMember, makeTrip, NEW_YORK_ZONE, SOHO } from '../fixtures'

const CODE = 'K7M2PQ4T'
const HERE = { lat: SOHO.lat, lng: SOHO.lng }
const FIX = { lat: 40.7241, lng: -74.0012, accuracyM: 12 }

/** What POST /v1/trips/{code}/me/route is about: the design museum is open and next at 13:30. */
const DAY: TripPlan = {
  date: DATE, mode: 'walk', timeZone: NEW_YORK_ZONE,
  stops: [
    { name: 'City Museum of Art', kind: 'Art museum', lat: 40.727838, lng: -73.995807, arrive: '11:50', depart: '13:20' },
    { name: 'Museum of Design', kind: 'Design & architecture', lat: 40.72483, lng: -74.011453, arrive: '13:42', depart: '15:12' },
    { name: 'Market Hall', kind: 'Food hall', lat: 40.726276, lng: -73.999308, arrive: '15:29', depart: '16:09' },
  ],
}
const PLAN: SharedPlan = { title: 'SoHo, Dec 23', setBy: 'Ana', setAt: '2026-12-23T16:20:00Z', plan: DAY }
const BEN: TripMember = { id: 'member-ben', displayName: 'Ben', isHost: false, isYou: false, sharing: false, position: null }

const fails = (code: string, status: number, message = 'x') => async (): Promise<never> => {
  throw new ApiError({ code, status, message })
}
/** What the client throws when nothing answers. */
const offline = fails('network_error', 0, 'Network request failed.')
const ended = fails('trip_ended', 410, 'This trip has ended.')
const gone = fails('trip_not_found', 404, 'That trip link is not valid any more.')

const settle = async () => {
  for (let i = 0; i < 20; i++) await Promise.resolve()
}

function later<T>() {
  let resolve!: (value: T) => void
  const promise = new Promise<T>((yes) => (resolve = yes))
  return { promise, resolve }
}

interface Options {
  /** The trip as the server has it when the test starts. */
  trip?: Partial<Trip>
  signedIn?: boolean
  mine?: Trip[]
  permission?: PermissionState | null
  here?: { lat: number, lng: number } | null
}

function setup(options: Options = {}) {
  let now = new Date('2026-12-23T18:30:00Z').getTime() // 13:30 in New York
  let permission: PermissionState | null = options.permission ?? null
  /** What one call changes, the next one sees, as on the real server. */
  const server = {
    trip: makeTrip(options.trip),
    place(position: { lat: number, lng: number, accuracyM?: number } | null) {
      server.trip.members = server.trip.members.map((m) => (m.isYou
        ? { ...m, sharing: position !== null, position: position && { lat: position.lat, lng: position.lng, accuracyM: position.accuracyM ?? null, at: new Date(now).toISOString() } }
        : m))
    },
    /** Five minutes without a word from this device: the pin is no longer shown, `sharing` stays. */
    goQuiet() {
      server.trip.members = server.trip.members.map((m) => (m.isYou ? { ...m, position: null } : m))
    },
    yours: () => server.trip.members.find((m) => m.isYou)!.position,
  }
  const answer = () => ({ trip: structuredClone(server.trip) })
  const api = {
    isSignedIn: options.signedIn ?? false,
    signInProviders: ['apple', 'google'] as ('apple' | 'google')[],
    loadSignInProviders: vi.fn(async (): Promise<('apple' | 'google')[]> => api.signInProviders),
    signIn: vi.fn(async (): Promise<Account> => {
      api.isSignedIn = true
      return ANA
    }),
    signOut: vi.fn(() => {
      api.isSignedIn = false
    }),
    me: vi.fn(async () => ({ account: ANA })),
    deleteAccount: vi.fn(async () => {}),
    createTrip: vi.fn(async (_name: string) => ({ ...answer(), tripToken: 'pass-host' })),
    myTrips: vi.fn(async () => ({ trips: options.mine ?? [] })),
    joinTrip: vi.fn(async (_code: string, _name: string) => ({ ...answer(), tripToken: 'pass-guest' })),
    tripIsOpen: vi.fn(async (_code: string) => true),
    trip: vi.fn(async (_code: string, _pass: string) => answer()),
    putPosition: vi.fn(async (_code: string, _pass: string, position: { lat: number, lng: number, accuracyM?: number }) => {
      server.place(position)
      return answer()
    }),
    stopSharing: vi.fn(async (_code: string, _pass: string) => {
      server.place(null)
      return answer()
    }),
    leaveTrip: vi.fn(async (..._: string[]) => ({ left: true })),
    endTrip: vi.fn(async () => ({ ended: true })),
    sharePlan: vi.fn(async (_code: string, _pass: string, title: string, plan: TripPlan) => {
      server.trip.sharedPlan = { title, setBy: 'Ana', setAt: new Date(now).toISOString(), plan }
      return answer()
    }),
    unsharePlan: vi.fn(async () => {
      server.trip.sharedPlan = null
      return answer()
    }),
    memberRoute: vi.fn(async (_code: string, _pass: string, body: { stopIndex?: number }): Promise<MemberRoute> => {
      const index = body.stopIndex ?? 0
      const stop = server.trip.sharedPlan!.plan.stops[index]!
      return {
        stop: { index, name: stop.name, lat: stop.lat, lng: stop.lng, arrive: stop.arrive ?? null, depart: stop.depart ?? null },
        minutes: 14, distanceMeters: 1120, encodedPolyline: null, estimated: true,
      }
    }),
  }

  const passes = new Map<string, string>()
  let left: { code: string, name: string } | null = null
  let last: KnownTrip | null = null
  const watches = new Set<{ onFix: (fix: typeof FIX) => void, onError: (err: unknown) => void }>()
  const timers = new Map<number, () => void>()
  const deadlines = new Map<number, () => void>()
  let handle = 1
  const told: Message[] = []
  const where = { here: options.here === undefined ? HERE : options.here }
  const deps: TripDeps = {
    api: api as unknown as TripDeps['api'],
    watchPosition: vi.fn((onFix, onError) => {
      const watch = { onFix, onError }
      watches.add(watch)
      return () => watches.delete(watch)
    }),
    permission: () => permission,
    passes: {
      read: (code) => passes.get(code) ?? null,
      write: (code, pass) => void (pass === null ? passes.delete(code) : passes.set(code, pass)),
      codes: () => [...passes.keys()],
      clear: () => passes.clear(),
    },
    leftTrips: { read: () => left, write: (trip) => void (left = trip) },
    openTrip: { read: () => last, write: (trip) => void (last = trip) },
    here: () => where.here,
    travelMode: () => 'walk',
    timeFormat: () => '12h',
    now: () => new Date(now),
    tell: (message) => void told.push(message),
    forgetDay: vi.fn(),
    visit: vi.fn(),
    setInterval: (fn) => {
      timers.set(handle, fn)
      return handle++
    },
    clearInterval: (h) => void timers.delete(h),
    setTimeout: (fn) => {
      deadlines.set(handle, fn)
      return handle++
    },
    clearTimeout: (h) => void deadlines.delete(h),
  }
  const trip = createGroupTrip(deps)

  return {
    trip, api, deps, server, passes, told, timers, deadlines, where,
    texts: () => told.map((m) => m.text),
    left: () => left,
    last: () => last,
    watching: () => watches.size,
    fix: (fix = FIX) => watches.forEach((w) => w.onFix(fix)),
    lose: (code: number, message = 'x') => watches.forEach((w) => w.onError({ code, message })),
    /** Five seconds later: a refresh, and a position if there is one. */
    async tick(ms = 5_000) {
      now += ms
      timers.forEach((fn) => fn())
      await settle()
    },
    pass: (ms: number) => void (now += ms),
    expire: () => [...deadlines.values()].forEach((fn) => fn()),
    allow(state: PermissionState) {
      permission = state
      trip.permissionChanged(state)
    },
  }
}

/** A trip of Ana's own, with Ben in it. */
async function hosting(options: Options = {}) {
  const t = setup({ ...options, trip: { members: [makeMember(), BEN], ...options.trip } })
  await t.trip.create('SoHo, Dec 23')
  await settle()
  return t
}

const guestTrip = (overrides: Partial<Trip> = {}): Partial<Trip> => ({
  youAreHost: false, sharedPlan: PLAN,
  members: [makeMember({ isYou: false }), { ...BEN, isYou: true }], ...overrides,
})

/** Ben, who came by the link, in a trip that has a day. */
async function guest(options: Options = {}) {
  const t = setup({ ...options, trip: guestTrip(options.trip) })
  await t.trip.join(CODE, 'Ben')
  await settle()
  return t
}

async function onTheMap(options: Options = {}) {
  const t = await hosting(options)
  await t.trip.startSharing()
  t.fix()
  await settle()
  expect(t.trip.switchState.value).toBe('on')
  return t
}

describe('opening an invite', () => {
  it('asks for a name only when the link leads somewhere', async () => {
    const t = setup()
    const open = later<boolean>()
    t.api.tripIsOpen.mockReturnValueOnce(open.promise)
    const opening = t.trip.open(CODE)
    await settle()
    // Neither the form nor "doesn't work" may flash up before it is known.
    expect([t.trip.opening.value, t.trip.joining.value, t.trip.dead.value]).toEqual([true, null, false])
    open.resolve(true)
    await opening
    expect([t.trip.opening.value, t.trip.joining.value, t.trip.dead.value]).toEqual([false, CODE, false])
    expect(t.api.trip).not.toHaveBeenCalled()
    expect(t.trip.inviteName.value).toBe('')
  })

  it('aDeadInviteSaysSo', async () => {
    const t = setup()
    t.api.tripIsOpen.mockResolvedValue(false)
    await t.trip.open(CODE)
    expect(t.trip.dead.value).toBe(true)
    expect(t.trip.joining.value).toBeNull()
    expect(t.trip.error.value).toBeNull()

    // Somebody whose old pass opens nothing any more is told the same, and the pass goes.
    const old = setup()
    old.passes.set(CODE, 'pass-old')
    old.api.trip.mockImplementation(gone)
    old.api.tripIsOpen.mockResolvedValue(false)
    await old.trip.open(CODE)
    expect(old.trip.dead.value).toBe(true)
    expect(old.passes.size).toBe(0)

    // It ended while they were typing their name.
    const slow = setup()
    await slow.trip.open(CODE)
    slow.api.joinTrip.mockImplementation(gone)
    await slow.trip.join(CODE, 'Ben')
    expect([slow.trip.dead.value, slow.trip.joining.value, slow.trip.error.value]).toEqual([true, null, null])
  })

  it('aMemberGoesStraightIn', async () => {
    // A guest who reloads must not become a second pin, which is why the pass is kept.
    const again = setup({ trip: guestTrip() })
    again.passes.set(CODE, 'pass-guest')
    await again.trip.open(CODE)
    expect(again.api.trip).toHaveBeenCalledWith(CODE, 'pass-guest')
    expect(again.trip.trip.value?.code).toBe(CODE)
    expect(again.trip.joining.value).toBeNull()

    // The host on another device has no pass there, but is not invited to their own trip.
    const host = setup({ signedIn: true, mine: [makeTrip()] })
    const me = later<{ account: Account }>()
    host.api.me.mockReturnValueOnce(me.promise)
    const opening = host.trip.open(CODE)
    await settle()
    expect([host.trip.joining.value, host.trip.opening.value]).toEqual([null, true])
    me.resolve({ account: ANA })
    await opening
    expect(host.api.joinTrip).toHaveBeenCalledWith(CODE, 'Ana')
    expect(host.trip.trip.value?.youAreHost).toBe(true)
    for (const t of [again, host]) expect(t.api.tripIsOpen).not.toHaveBeenCalled()
  })

  it('fills in the name of somebody who is signed in, and lets them read before they join', async () => {
    const t = setup({ signedIn: true })
    await t.trip.open(CODE)
    expect(t.trip.joining.value).toBe(CODE)
    expect(t.trip.inviteName.value).toBe('Ana')
    expect(t.api.joinTrip).not.toHaveBeenCalled()
  })

  it('invites again when the pass is no longer good but the trip is', async () => {
    const t = setup()
    t.passes.set(CODE, 'stale')
    t.api.trip.mockImplementation(fails('not_a_member', 401))
    await t.trip.open(CODE)
    expect(t.trip.joining.value).toBe(CODE)
    expect(t.passes.size).toBe(0)
    // The form is the answer to that. "Open the invite link again", above it, is not.
    expect(t.trip.error.value).toBeNull()
  })

  it('invites somebody whose sign-in has run out', async () => {
    const t = setup({ signedIn: true })
    // What the client does with a token the server no longer takes.
    t.api.me.mockImplementationOnce(async () => {
      t.api.isSignedIn = false
      return fails('sign_in_required', 401)()
    })
    await t.trip.open(CODE)
    expect([t.trip.joining.value, t.trip.error.value, t.trip.inviteName.value]).toEqual([CODE, null, ''])
  })

  it('no connection is neither an invitation nor a dead link: it can be tried again, and the pass is kept', async () => {
    const t = setup({ trip: guestTrip() })
    t.passes.set(CODE, 'pass-guest')
    t.api.trip.mockImplementationOnce(offline)
    await t.trip.open(CODE)
    expect([t.trip.joining.value, t.trip.dead.value]).toEqual([null, false])
    expect(t.trip.error.value).toBe('You seem to be offline.')
    expect(t.passes.get(CODE)).toBe('pass-guest')
    await t.trip.retry()
    expect(t.trip.trip.value?.code).toBe(CODE)
    expect(t.api.joinTrip).not.toHaveBeenCalled()

    const stranger = setup()
    stranger.api.tripIsOpen.mockImplementationOnce(offline)
    await stranger.trip.open(CODE)
    expect([stranger.trip.joining.value, stranger.trip.dead.value, stranger.trip.canRetry.value]).toEqual([null, false, true])
  })

  it('does not keep a guest waiting: without a sign-in there is nobody to look up', async () => {
    const t = setup()
    t.api.loadSignInProviders.mockReturnValue(new Promise(() => {}))
    void t.trip.restore()
    await t.trip.open(CODE)
    expect(t.trip.joining.value).toBe(CODE)
  })

  it('looks the account up once, however many parts of the page ask', async () => {
    const t = setup({ signedIn: true })
    await Promise.all([t.trip.restore(), t.trip.restore(), t.trip.open(CODE)])
    await t.trip.restore()
    expect(t.api.me).toHaveBeenCalledTimes(1)
    expect(t.api.loadSignInProviders).toHaveBeenCalledTimes(1)
  })
})

describe('joining', () => {
  it('wants a name, and sends it without the spaces around it', async () => {
    const t = setup()
    await t.trip.open(CODE)
    expect(await t.trip.join(CODE, '  ')).toBe(false)
    expect(t.trip.error.value).toBe('Type a name first. A nickname is fine.')
    expect(t.api.joinTrip).not.toHaveBeenCalled()
    expect(await t.trip.join(CODE, ' Ben ')).toBe(true)
    expect(t.api.joinTrip).toHaveBeenCalledWith(CODE, 'Ben')
    expect([t.trip.error.value, t.trip.joining.value]).toEqual([null, null])
    expect(t.passes.get(CODE)).toBe('pass-guest')
  })

  it('a full trip says what to do, and trying again would not help', async () => {
    const t = setup()
    t.api.joinTrip.mockImplementation(fails('trip_full', 409))
    await t.trip.join(CODE, 'Ben')
    expect(t.trip.error.value).toBe('This trip is full. Ask your friend to make room.')
    expect(t.trip.canRetry.value).toBe(false)
  })

  it('shares nothing just by joining', async () => {
    const t = await guest()
    expect(t.trip.switchState.value).toBe('off')
    expect(t.watching()).toBe(0)
    expect(t.api.putPosition).not.toHaveBeenCalled()
  })
})

describe('the switch "Show me on the map"', () => {
  it('theSwitchFollowsTheServer', async () => {
    const t = await hosting()
    expect(t.trip.switchState.value).toBe('off')

    // Asked for, and nobody sees them yet.
    await t.trip.startSharing()
    expect(t.trip.switchState.value).toBe('waiting')
    const sent = later<{ trip: Trip }>()
    t.api.putPosition.mockReturnValueOnce(sent.promise)
    t.fix()
    await settle()
    expect(t.trip.switchState.value).toBe('waiting')

    // On, from the moment the server's own answer has them on the map.
    t.server.place(FIX)
    sent.resolve({ trip: structuredClone(t.server.trip) })
    await settle()
    expect(t.trip.switchState.value).toBe('on')

    // No signal: the last position stays with the others for five minutes, then it is gone.
    t.lose(2, 'Position unavailable')
    await t.tick()
    expect(t.trip.switchState.value).toBe('on')
    t.server.goQuiet()
    await t.tick()
    expect(t.trip.switchState.value).toBe('paused')
    t.fix()
    await t.tick()
    expect(t.trip.switchState.value).toBe('on')

    // Off, but it did not reach the server: the others still see them, and it says so.
    t.api.stopSharing.mockImplementationOnce(offline)
    await t.trip.stopSharing()
    expect(t.trip.switchState.value).toBe('stuck')
    expect(t.watching()).toBe(0)
    // It tries again by itself.
    await t.tick()
    expect(t.trip.switchState.value).toBe('off')
    expect(t.server.yours()).toBeNull()

    // The browser does not let it.
    await t.trip.startSharing()
    t.lose(1, 'User denied Geolocation')
    await settle()
    expect(t.trip.switchState.value).toBe('blocked')
    expect(t.trip.error.value).toBeNull() // the switch itself says so
    // Allowed in the browser's settings: it can be switched on again.
    t.allow('granted')
    expect(t.trip.switchState.value).toBe('off')
  })

  it('two quick taps do it once', async () => {
    const t = await hosting()
    void t.trip.startSharing()
    void t.trip.startSharing()
    expect([t.watching(), [...t.timers].length]).toEqual([1, 2]) // the refresh and the position
    t.fix()
    await settle()
    void t.trip.stopSharing()
    void t.trip.stopSharing()
    await settle()
    expect(t.api.stopSharing).toHaveBeenCalledTimes(1)
  })

  it('lost by the others while it is on: the next position goes out at once', async () => {
    const t = await onTheMap()
    t.server.goQuiet()
    await t.trip.refresh()
    expect(t.trip.switchState.value).toBe('paused')
    t.fix()
    await settle()
    expect(t.api.putPosition).toHaveBeenCalledTimes(2)
    expect(t.trip.switchState.value).toBe('on')
  })

  it('"still on the map" is over once the position has gone in another way', async () => {
    const t = await onTheMap()
    t.api.stopSharing.mockImplementationOnce(offline)
    await t.trip.stopSharing()
    expect(t.trip.switchState.value).toBe('stuck')
    t.server.goQuiet()
    await t.trip.sharePlan('SoHo, Dec 23', DAY)
    expect(t.trip.switchState.value).toBe('off')
  })

  it('no position in time after a reload: what the others still see goes too, for "nobody sees you" is what it says', async () => {
    const t = setup({ permission: 'granted' })
    t.server.place(FIX)
    t.passes.set(CODE, 'pass-host')
    await t.trip.open(CODE)
    await t.trip.startSharing()
    t.expire()
    await settle()
    expect(t.trip.error.value).toContain('so nobody sees you')
    expect(t.server.yours()).toBeNull()
    expect(t.trip.switchState.value).toBe('off')
  })

  it('counts the 20 seconds once', async () => {
    const t = await hosting({ permission: 'granted' })
    await t.trip.startSharing()
    t.allow('granted')
    expect(t.deadlines.size).toBe(1)
  })

  it('paused too when the connection has been gone for five minutes', async () => {
    const t = await onTheMap()
    t.api.trip.mockImplementation(offline)
    t.api.putPosition.mockImplementation(offline)
    await t.tick(LOST_AFTER_MS - 1)
    expect(t.trip.switchState.value).toBe('on')
    await t.tick(1)
    expect(t.trip.switchState.value).toBe('paused')
  })

  it('sends the first position at once, then one every five seconds, whichever is the latest', async () => {
    const t = await hosting()
    await t.trip.startSharing()
    await t.tick()
    expect(t.api.putPosition).not.toHaveBeenCalled()
    t.fix()
    await settle()
    expect(t.api.putPosition).toHaveBeenCalledTimes(1)
    t.fix({ lat: 40.725, lng: -74.002, accuracyM: 9 })
    t.fix({ lat: 40.726, lng: -74.003, accuracyM: 8 })
    await t.tick()
    expect(t.api.putPosition).toHaveBeenCalledTimes(2)
    expect(t.api.putPosition).toHaveBeenLastCalledWith(CODE, 'pass-host', { lat: 40.726, lng: -74.003, accuracyM: 8 })
  })

  it('off erases the position on the server, not just the next ones', async () => {
    const t = await onTheMap()
    await t.trip.stopSharing()
    expect(t.api.stopSharing).toHaveBeenCalledWith(CODE, 'pass-host')
    expect(t.watching()).toBe(0)
    expect(t.trip.switchState.value).toBe('off')
    expect(t.trip.pins.value).toEqual([])
  })

  it('a position on its way is erased too', async () => {
    const t = await onTheMap()
    const slow = later<void>()
    t.api.putPosition.mockImplementationOnce(async (_code, _pass, position) => {
      await slow.promise
      t.server.place(position)
      return { trip: structuredClone(t.server.trip) }
    })
    t.fix()
    await t.tick()
    const stopping = t.trip.stopSharing()
    await settle()
    expect(t.api.stopSharing).not.toHaveBeenCalled() // it would be overtaken by the position
    slow.resolve()
    await stopping
    expect(t.server.yours()).toBeNull()
    expect(t.trip.switchState.value).toBe('off')
  })

  it('a refresh asked before switching off cannot put anybody back on the map', async () => {
    const t = await onTheMap()
    const slow = later<{ trip: Trip }>()
    t.api.trip.mockReturnValueOnce(slow.promise)
    const before = structuredClone(t.server.trip)
    const refreshing = t.trip.refresh()
    await t.trip.stopSharing()
    slow.resolve({ trip: before })
    await refreshing
    expect(t.trip.switchState.value).toBe('off')
  })

  it('waits as long as the browser\'s question is on screen, and 20 seconds after it is allowed', async () => {
    const t = await hosting({ permission: 'prompt' })
    await t.trip.startSharing()
    expect(t.deadlines.size).toBe(0)
    t.allow('granted')
    expect(t.deadlines.size).toBe(1)
    t.expire()
    expect(t.trip.switchState.value).toBe('off')
    expect(t.trip.error.value).toBe("I couldn't find where you are, so nobody sees you. Check that location is switched on for this device, then try again.")
    expect(t.watching()).toBe(0)
    await t.trip.retry()
    expect(t.trip.switchState.value).toBe('waiting')
  })

  // Some browsers do not say whether it is allowed. They only count down once it is.
  it('keeps waiting when the browser\'s own time limit passes, and counts from there', async () => {
    const t = await hosting({ permission: null })
    await t.trip.startSharing()
    t.lose(3, 'Timeout expired')
    expect(t.trip.switchState.value).toBe('waiting')
    expect(t.watching()).toBe(1)
    expect(t.deadlines.size).toBe(1)
    t.fix()
    await settle()
    expect(t.trip.switchState.value).toBe('on')
    expect(t.deadlines.size).toBe(0)
    // Later on it only means that nobody has moved.
    t.lose(3, 'Timeout expired')
    await t.tick()
    expect(t.api.putPosition).toHaveBeenCalledTimes(2)
    expect(t.trip.error.value).toBeNull()
  })

  it('a browser without location says so, and the switch works the second time as well', async () => {
    const t = await hosting()
    t.deps.watchPosition = vi.fn((_onFix, onError) => {
      // Before the call that asked has even returned.
      onError(new Error('Geolocation unavailable'))
      return () => {}
    })
    await t.trip.startSharing()
    await settle()
    await t.trip.startSharing()
    await settle()
    expect(t.deps.watchPosition).toHaveBeenCalledTimes(2)
    expect(t.trip.error.value).toBe('This browser cannot give Odyssey a position, so nobody sees you.')
    expect([t.timers.size, t.deadlines.size]).toEqual([1, 0]) // the refresh only
  })

  it('does not blame the device when it is the connection that is slow', async () => {
    const t = await hosting({ permission: 'granted' })
    t.api.putPosition.mockImplementation(offline)
    await t.trip.startSharing()
    t.fix()
    await settle()
    t.expire()
    expect(t.trip.error.value).toBe('You seem to be offline.')
    expect(t.trip.switchState.value).toBe('waiting')
  })

  it('stops while the page is hidden and goes on when it is back, because it was turned on here', async () => {
    const t = await onTheMap()
    t.trip.stopWatching()
    expect(t.watching()).toBe(0)
    expect(t.api.stopSharing).not.toHaveBeenCalled()
    t.trip.resumeSharing()
    expect(t.watching()).toBe(1)
    t.fix({ lat: 40.73, lng: -74.01, accuracyM: 5 })
    await settle()
    expect(t.api.putPosition).toHaveBeenLastCalledWith(CODE, 'pass-host', { lat: 40.73, lng: -74.01, accuracyM: 5 })
    expect(t.trip.switchState.value).toBe('on')

    await t.trip.stopSharing()
    t.trip.stopWatching()
    t.trip.resumeSharing()
    expect(t.watching()).toBe(0)
  })

  it('back without a position in time: it goes on looking, and says paused once the others have lost them', async () => {
    const t = await onTheMap({ permission: 'granted' })
    t.trip.stopWatching()
    t.trip.resumeSharing()
    t.expire()
    await settle()
    expect(t.watching()).toBe(1)
    t.server.goQuiet()
    await t.tick()
    expect(t.trip.switchState.value).toBe('paused')
  })

  // After a reload the server still has it for five minutes, and nobody sends a new one.
  it('anOldPositionIsNotOn', async () => {
    const t = setup()
    t.server.place(FIX)
    t.passes.set(CODE, 'pass-host')
    await t.trip.open(CODE)
    expect(t.trip.switchState.value).toBe('old')
    expect(t.trip.seenUntil.value).toMatch(/^\d{1,2}:35\s[AP]M$/)
    // Turned on, it is a new position again.
    await t.trip.startSharing()
    expect(t.trip.switchState.value).toBe('on')
    t.fix()
    await settle()
    expect(t.api.putPosition).toHaveBeenCalledTimes(1)
    await t.trip.stopSharing()
    expect(t.trip.switchState.value).toBe('off')
  })

  it('after a reload nothing starts by itself, and what the others still see can be erased', async () => {
    const t = setup()
    t.server.place(FIX)
    t.passes.set(CODE, 'pass-host')
    await t.trip.open(CODE)
    t.trip.stopWatching()
    t.trip.resumeSharing()
    await t.tick()
    expect(t.watching()).toBe(0)
    expect(t.api.putPosition).not.toHaveBeenCalled()

    await t.trip.stopSharing()
    expect(t.server.yours()).toBeNull()
    expect(t.trip.switchState.value).toBe('off')
  })

  it('after a reload, too old to be shown: off, not paused', async () => {
    const t = setup()
    t.server.place(FIX)
    t.passes.set(CODE, 'pass-host')
    await t.trip.open(CODE)
    t.server.goQuiet()
    await t.tick()
    expect(t.trip.switchState.value).toBe('off')
  })

  it('does not carry over to another trip', async () => {
    const t = await onTheMap()
    t.server.trip = makeTrip({ code: 'AAAA2222', name: 'Porto' })
    t.passes.set('AAAA2222', 'pass-9')
    t.api.putPosition.mockClear()
    await t.trip.open('AAAA2222')
    t.trip.resumeSharing()
    await t.tick()
    expect(t.trip.trip.value?.name).toBe('Porto')
    expect(t.trip.switchState.value).toBe('off')
    expect(t.watching()).toBe(0)
    expect(t.api.putPosition).not.toHaveBeenCalled()
  })

  // The position was already on its way when the browser said no.
  it('stays blocked when a position lands just after', async () => {
    const t = await onTheMap()
    const slow = later<void>()
    t.api.putPosition.mockImplementationOnce(async () => {
      await slow.promise
      return { trip: structuredClone(t.server.trip) }
    })
    t.fix()
    await t.tick()
    t.lose(1, 'User denied Geolocation')
    slow.resolve()
    await settle()
    expect(t.trip.switchState.value).toBe('blocked')
    expect(t.server.yours()).toBeNull()
  })
})

describe('the day of the group', () => {
  it('the next stop is the one the clock at the place says, with the way there', async () => {
    const t = await guest()
    expect(t.api.memberRoute).toHaveBeenCalledWith(CODE, 'pass-guest', { origin: HERE, mode: 'walk', localTime: `${DATE}T13:30`, stopIndex: 1 })
    expect(t.trip.card.value).toMatchObject({ number: 2, isNext: true, time: 'The group is there 1:42 – 3:12\u00a0PM.', way: '14 min walk for you.' })
    expect(t.trip.card.value!.stop.name).toBe('Museum of Design')
    expect(new URL(t.trip.card.value!.directions).searchParams.get('destination')).toBe('40.72483,-74.011453')
    expect(t.trip.stopRows.value.map((r) => [r.time, r.state, r.shown])).toEqual([
      ['11:50\u00a0AM', 'done', false], ['1:42\u00a0PM', 'next', true], ['3:29\u00a0PM', 'later', false],
    ])
    // Without roads, a straight line from them to the stop.
    expect(t.trip.routePath.value).toEqual([HERE, { lat: 40.72483, lng: -74.011453 }])
  })

  it('goes on to the next stop when the group does, and is done after the last', async () => {
    const t = await guest()
    await t.tick(105 * 60_000) // 15:15
    expect(t.trip.card.value?.stop.name).toBe('Market Hall')
    expect(t.api.memberRoute).toHaveBeenLastCalledWith(CODE, 'pass-guest', expect.objectContaining({ stopIndex: 2 }))
    await t.tick(60 * 60_000)
    expect(t.trip.dayDone.value).toBe(true)
    expect(t.trip.card.value).toBeNull()
    expect(t.trip.routePath.value).toBeNull()
    expect(t.trip.stopRows.value.every((r) => r.state === 'done')).toBe(true)
  })

  it('a tapped stop is the one in the card; tapping the next one follows the clock again', async () => {
    const t = await guest()
    await t.trip.showStop(2)
    expect(t.trip.card.value).toMatchObject({ number: 3, isNext: false, way: '14 min walk for you.' })
    expect(t.trip.nextIndex.value).toBe(1)
    await t.trip.showStop(1)
    expect(t.trip.card.value).toMatchObject({ number: 2, isNext: true })
    await t.tick(105 * 60_000)
    expect(t.trip.cardIndex.value).toBe(2)
  })

  it('"Go by car" changes this person\'s way and nobody\'s plan', async () => {
    const t = await guest()
    await t.trip.setMode('drive')
    expect(t.api.memberRoute).toHaveBeenLastCalledWith(CODE, 'pass-guest', expect.objectContaining({ mode: 'drive' }))
    expect(t.trip.card.value?.way).toBe('14 min drive for you.')
    expect(t.api.sharePlan).not.toHaveBeenCalled()
  })

  it('only the last stop tapped counts', async () => {
    const t = await guest()
    const slow = later<MemberRoute>()
    t.api.memberRoute.mockReturnValueOnce(slow.promise)
    const first = t.trip.showStop(0)
    await t.trip.showStop(2)
    slow.resolve({ stop: { index: 0, name: 'City Museum of Art', lat: 40.7, lng: -73.9, arrive: null, depart: null }, minutes: 3, distanceMeters: 200, encodedPolyline: null, estimated: true })
    await first
    expect(t.trip.route.value?.stop.index).toBe(2)
  })

  it('a stop that is not there, or the way they go already, asks nothing', async () => {
    const t = await guest()
    t.api.memberRoute.mockClear()
    await t.trip.showStop(9)
    await t.trip.setMode('walk')
    expect(t.trip.cardIndex.value).toBe(1)
    expect(t.api.memberRoute).not.toHaveBeenCalled()
  })

  it('does not ask while an answer is on its way, and says nothing about one nobody waits for', async () => {
    const t = await guest()
    const slow = later<void>()
    t.api.memberRoute.mockClear()
    t.api.memberRoute.mockImplementationOnce(async () => {
      await slow.promise
      return offline()
    })
    void t.trip.showStop(2)
    t.trip.keepRoute()
    t.trip.keepRoute()
    expect(t.api.memberRoute).toHaveBeenCalledTimes(1)
    await t.trip.showStop(0)
    slow.resolve()
    await settle()
    expect(t.trip.error.value).toBeNull()
    expect(t.trip.card.value?.way).not.toBeNull()
  })

  it('asks for the way again after 100 metres, not at every step', async () => {
    const t = await guest()
    t.where.here = { lat: HERE.lat + 0.0005, lng: HERE.lng } // 56 m
    t.trip.keepRoute()
    expect(t.api.memberRoute).toHaveBeenCalledTimes(1)
    t.where.here = { lat: HERE.lat + 0.001, lng: HERE.lng } // 111 m
    t.trip.keepRoute()
    await settle()
    expect(t.api.memberRoute).toHaveBeenCalledTimes(2)
  })

  it('asks nothing without a plan or without a position, and makes up for it once there is one', async () => {
    const t = await guest({ here: null })
    expect(t.api.memberRoute).not.toHaveBeenCalled()
    expect(t.trip.card.value?.way).toBeNull()
    t.where.here = HERE
    t.trip.keepRoute()
    await settle()
    expect(t.trip.card.value?.way).toBe('14 min walk for you.')

    const none = await guest({ trip: { sharedPlan: null } })
    none.trip.keepRoute()
    expect(none.api.memberRoute).not.toHaveBeenCalled()
    expect([none.trip.plan.value, none.trip.card.value, none.trip.dayDone.value]).toEqual([null, null, false])
  })

  it('a plan from an older app has no date: it is today\'s', async () => {
    const t = await guest({ trip: { sharedPlan: { ...PLAN, plan: { stops: DAY.stops } } } })
    expect(t.trip.card.value?.stop.name).toBeDefined()
    expect(t.trip.dayDone.value).toBe(false)
  })

  it('a way that could not be found does not cost the trip, and can be tried again', async () => {
    const t = setup({ trip: guestTrip() })
    t.api.memberRoute.mockImplementationOnce(fails('upstream_failed', 502))
    await t.trip.join(CODE, 'Ben')
    await settle()
    expect(t.trip.card.value).toMatchObject({ number: 2, way: null })
    expect(t.trip.canRetry.value).toBe(true)
    await t.trip.retry()
    expect(t.trip.card.value?.way).toBe('14 min walk for you.')
    expect(t.trip.error.value).toBeNull()
  })
})

describe('the day changes', () => {
  // The way to a museum was still on screen eleven seconds after the plan had been taken off.
  it('aRemovedPlanRemovesTheRoute', async () => {
    const byRefresh = await guest()
    byRefresh.server.trip.sharedPlan = null
    await byRefresh.tick()
    // Somebody who is sharing hears it from the answer to their own position.
    const byPosition = await guest()
    await byPosition.trip.startSharing()
    byPosition.server.trip.sharedPlan = null
    byPosition.fix()
    await settle()
    // The one who took it off.
    const byHand = await guest({ trip: { sharedPlan: { ...PLAN, setBy: 'Ben' } } })
    await byHand.trip.unsharePlan()

    for (const t of [byRefresh, byPosition, byHand]) {
      expect(t.trip.route.value).toBeNull()
      expect(t.trip.routePath.value).toBeNull()
      expect(t.trip.card.value).toBeNull()
      expect(t.trip.routing.value).toBe(false)
      expect(t.texts()).toEqual(['The day was taken off the trip.'])
    }
  })

  it('a way still being worked out is dropped with it', async () => {
    const t = await guest()
    const slow = later<MemberRoute>()
    t.api.memberRoute.mockReturnValueOnce(slow.promise)
    const asked = t.trip.showStop(0)
    t.server.trip.sharedPlan = null
    await t.trip.refresh()
    slow.resolve({ stop: { index: 0, name: 'City Museum of Art', lat: 40.7, lng: -73.9, arrive: null, depart: null }, minutes: 3, distanceMeters: 200, encodedPolyline: null, estimated: true })
    await asked
    expect(t.trip.route.value).toBeNull()
  })

  it('a tap that comes just too late is not an error', async () => {
    const t = await guest()
    t.server.trip.sharedPlan = null
    t.api.memberRoute.mockImplementationOnce(fails('no_shared_plan', 409, 'This trip has no plan to go to yet.'))
    await t.trip.showStop(0)
    await settle()
    expect(t.trip.error.value).toBeNull()
    expect(t.trip.plan.value).toBeNull()
  })

  it('another day is told by name, and the way to it asked at once', async () => {
    const t = await guest()
    await t.trip.showStop(2)
    t.server.trip.sharedPlan = { ...PLAN, setAt: '2026-12-23T18:31:00Z', plan: { ...DAY, stops: DAY.stops.slice(1) } }
    await t.tick()
    expect(t.texts()).toEqual(['Ana changed the day.'])
    // The tapped stop was one of the old day.
    expect(t.trip.card.value).toMatchObject({ number: 1, isNext: true, way: '14 min walk for you.' })
  })

  it('somebody new is told by name, yourself is not', async () => {
    const t = await hosting()
    t.server.trip.members = [...t.server.trip.members, { ...BEN, id: 'member-cleo', displayName: 'Cleo' }]
    await t.tick()
    await t.tick()
    expect(t.texts()).toEqual(['Cleo joined the trip.'])
  })

  it('may be taken off by the host and by whoever added it, and by nobody else', async () => {
    expect((await guest()).trip.canTakeOff.value).toBe(false)
    expect((await guest({ trip: { sharedPlan: { ...PLAN, setBy: 'Ben' } } })).trip.canTakeOff.value).toBe(true)
    expect((await hosting({ trip: { sharedPlan: { ...PLAN, setBy: 'Ben' } } })).trip.canTakeOff.value).toBe(true)
    expect((await hosting()).trip.canTakeOff.value).toBe(false)
  })

  it('sending one: the first is no news, a later one is', async () => {
    const t = await hosting()
    await t.trip.sharePlan('SoHo, Dec 23', DAY)
    expect(t.api.sharePlan).toHaveBeenCalledWith(CODE, 'pass-host', 'SoHo, Dec 23', DAY)
    expect(t.trip.plan.value).toEqual(DAY)
    expect(t.texts()).toEqual([])
    t.pass(60_000)
    await t.trip.sharePlan('SoHo, Dec 23', { ...DAY, mode: 'drive' })
    expect(t.texts()).toEqual(['The group sees this day now.'])
  })
})

describe('starting a trip', () => {
  it('around a day, in one step', async () => {
    const t = setup({ signedIn: true })
    expect(await t.trip.createAround('Museums with Ben', 'SoHo, Dec 23', DAY)).toBe(true)
    expect(t.api.createTrip).toHaveBeenCalledWith('Museums with Ben')
    expect(t.trip.plan.value).toEqual(DAY)
  })

  it('without a connection: nothing happened, and it can be tried again with what was given', async () => {
    const t = setup({ signedIn: true })
    t.api.createTrip.mockImplementationOnce(offline)
    expect(await t.trip.createAround('Museums with Ben', 'SoHo, Dec 23', DAY)).toBe(false)
    expect(t.trip.trip.value).toBeNull()
    await t.trip.retry()
    expect(t.api.createTrip).toHaveBeenLastCalledWith('Museums with Ben')
    expect(t.trip.plan.value).toEqual(DAY)
  })

  it('draws only those with something to draw', async () => {
    const t = await hosting({ trip: { members: [makeMember({ sharing: true, position: { ...HERE, accuracyM: 10, at: '2026-12-23T18:29:00Z' } }), BEN, { ...BEN, id: 'member-cleo', displayName: 'Cleo', sharing: true }] } })
    // Cleo has it on but has gone quiet: in the list, not on the map.
    expect(t.trip.members.value).toHaveLength(3)
    expect(t.trip.pins.value.map((m) => m.displayName)).toEqual(['Ana'])
  })
})

describe('leaving, and the end', () => {
  it('leavingTheViewKeepsTheTrip', async () => {
    const t = setup()
    t.passes.set(CODE, 'pass-host')
    await t.trip.open(CODE)
    await t.trip.startSharing()
    t.fix()
    await settle()
    t.trip.leaveView()
    expect(t.trip.viewing.value).toBe(false)
    expect(t.trip.trip.value?.code).toBe(CODE)
    expect(t.trip.trips.value.map((x) => x.code)).toEqual([CODE])
    await t.tick()
    expect(t.trip.switchState.value).toBe('on')
    expect(t.watching()).toBe(1)
    expect(t.passes.get(CODE)).toBe('pass-host')
    // Back in it, with no question asked and a fresh picture.
    const calls = t.api.trip.mock.calls.length
    await t.trip.open(CODE)
    expect(t.api.trip).toHaveBeenCalledTimes(calls + 1)
    expect(t.trip.viewing.value).toBe(true)
  })

  it('anEndedTripIsForgotten', async () => {
    const t = setup({ signedIn: true, mine: [makeTrip()] })
    await t.trip.restore()
    await t.trip.open(CODE)
    t.trip.leaveView()
    t.api.trip.mockImplementation(ended)
    await t.tick()
    expect(t.trip.trip.value).toBeNull()
    expect(t.trip.trips.value).toEqual([])
    expect(t.passes.size).toBe(0)
    expect(t.timers.size).toBe(0)
    // News, not an error, and it stays until it is read.
    expect(t.told).toEqual([{ text: 'The host ended this trip.', seconds: null }])
    expect(t.trip.error.value).toBeNull()

    // On its own page, the page says it, and the next visit does not invite.
    const onPage = await guest()
    onPage.trip.viewing.value = true
    onPage.api.trip.mockImplementation(ended)
    await onPage.tick()
    expect([onPage.trip.trip.value, onPage.trip.dead.value]).toEqual([null, true])
    onPage.api.tripIsOpen.mockResolvedValue(false)
    await onPage.trip.open(CODE)
    expect([onPage.trip.joining.value, onPage.trip.dead.value]).toEqual([null, true])
  })

  it('an ended trip is noticed whatever was asked', async () => {
    for (const ask of ['putPosition', 'sharePlan', 'memberRoute'] as const) {
      const t = await guest()
      t.api[ask].mockImplementation(ended)
      await t.trip.startSharing()
      t.fix()
      if (ask === 'sharePlan') await t.trip.sharePlan('x', DAY)
      if (ask === 'memberRoute') await t.trip.showStop(0)
      await settle()
      expect(t.trip.trip.value, ask).toBeNull()
      expect(t.texts(), ask).toContain('The host ended this trip.')
      expect(t.watching(), ask).toBe(0)
    }
  })

  // One failed request out of one every five seconds used to throw people out of a live trip.
  it('rides out a hiccup', async () => {
    const t = await hosting()
    t.api.trip.mockImplementation(fails('server_error', 503))
    await t.tick()
    expect(t.trip.trip.value).not.toBeNull()
    expect(t.trip.error.value).toBeNull()
    expect(t.passes.get(CODE)).toBe('pass-host')
  })

  it('leaving is remembered by name, and "Join again" goes back under the same name', async () => {
    const t = await guest()
    await t.trip.leave()
    expect(t.trip.trip.value).toBeNull()
    expect(t.passes.size).toBe(0)
    expect(t.left()).toEqual({ code: CODE, name: 'SoHo, Dec 23' })
    expect(t.told.at(-1)).toMatchObject({ text: 'You left the trip. The same link lets you back in.', seconds: null, action: { label: 'Join again' } })

    t.told.at(-1)!.action!.run()
    await settle()
    expect(t.api.joinTrip).toHaveBeenLastCalledWith(CODE, 'Ben')
    expect(t.trip.trip.value?.code).toBe(CODE)
    expect(t.deps.visit).toHaveBeenCalledWith(CODE)
    expect([t.trip.left.value, t.left()]).toEqual([null, null])
  })

  it('"Join again" without a connection keeps the offer', async () => {
    const t = await guest()
    await t.trip.leave()
    t.api.joinTrip.mockImplementationOnce(offline)
    await t.trip.rejoin('Ben')
    expect(t.trip.error.value).toBe('You seem to be offline.')
    expect(t.left()).not.toBeNull()
    expect(t.deps.visit).not.toHaveBeenCalled()
  })

  it('"Join again" for a trip that is over says so, and the offer goes', async () => {
    const t = await guest()
    await t.trip.leave()
    t.api.joinTrip.mockImplementationOnce(gone)
    await t.trip.rejoin('Ben')
    expect(t.texts().at(-1)).toBe('Your group trip is over.')
    expect([t.trip.left.value, t.left(), t.trip.dead.value]).toEqual([null, null, false])
    expect(t.deps.visit).not.toHaveBeenCalled()

    // By its link, its page says it.
    const byLink = await guest()
    await byLink.trip.leave()
    byLink.api.tripIsOpen.mockResolvedValue(false)
    await byLink.trip.open(CODE)
    expect([byLink.trip.dead.value, byLink.left()]).toEqual([true, null])
    expect(byLink.texts()).not.toContain('Your group trip is over.')
  })

  it('a trip nobody can say anything about any more is over as well', async () => {
    const t = await guest()
    t.api.trip.mockImplementation(gone)
    await t.tick()
    expect(t.trip.trip.value).toBeNull()
    expect(t.texts()).toEqual(['Your group trip is over.'])
    expect(t.passes.size).toBe(0)
  })

  it('ended just as the switch was turned off', async () => {
    const t = await onTheMap()
    t.api.stopSharing.mockImplementation(ended)
    await t.trip.stopSharing()
    expect(t.trip.trip.value).toBeNull()
    expect(t.texts()).toEqual(['The host ended this trip.'])
    expect(t.trip.switchState.value).toBe('off')
  })

  it('back to a trip that is open already shows it as it is', async () => {
    const t = await onTheMap()
    t.trip.leaveView()
    const opening = t.trip.open(CODE)
    expect(t.trip.opening.value).toBe(false)
    await opening
    expect(t.trip.viewing.value).toBe(true)
    expect(t.watching()).toBe(1)
  })

  it('with no trip open there is nothing to ask', async () => {
    const t = setup()
    await t.trip.leave()
    await t.trip.end()
    await t.trip.rejoin('Ben')
    await t.trip.sharePlan('x', DAY)
    await t.trip.unsharePlan()
    await t.trip.showStop(0)
    await t.trip.startSharing()
    await t.trip.stopSharing()
    await t.trip.refresh()
    t.trip.keepRoute()
    for (const [name, call] of Object.entries(t.api)) {
      if (vi.isMockFunction(call)) expect(call, name).not.toHaveBeenCalled()
    }
    expect([t.told, t.trip.error.value, t.watching()]).toEqual([[], null, 0])
  })

  it('coming back by the link takes the offer away too', async () => {
    const t = await guest()
    await t.trip.leave()
    await t.trip.join(CODE, 'Ben')
    expect(t.left()).toBeNull()
  })

  it('ending it is said, and leaves nothing to join again', async () => {
    const t = await hosting()
    await t.trip.end()
    expect(t.texts()).toEqual(['The trip has ended for everyone.'])
    expect([t.trip.trip.value, t.left(), t.passes.size]).toEqual([null, null, 0])
  })

  // Without a connection the person is still in it, and needs the pass to leave it with.
  it.each(['leave', 'end'] as const)('to %s keeps the trip until it has really happened', async (action) => {
    const t = await hosting()
    t.api.leaveTrip.mockImplementationOnce(offline)
    t.api.endTrip.mockImplementationOnce(offline)
    await t.trip[action]()
    expect(t.trip.trip.value).not.toBeNull()
    expect(t.passes.get(CODE)).toBe('pass-host')
    expect(t.trip.left.value).toBeNull()
    await t.trip.retry()
    expect(t.trip.trip.value).toBeNull()
  })

  it('out of it already is as good as leaving', async () => {
    const t = await guest()
    t.api.leaveTrip.mockImplementation(fails('not_a_member', 401))
    await t.trip.leave()
    expect(t.trip.trip.value).toBeNull()
    expect(t.trip.error.value).toBeNull()
  })
})

describe('a message stays until it has been dealt with', () => {
  it('through the refreshes that follow, and through what works about something else', async () => {
    const t = await guest({ trip: { sharedPlan: { ...PLAN, setBy: 'Ben' } } })
    t.api.unsharePlan.mockImplementationOnce(offline)
    await t.trip.unsharePlan()
    await t.tick()
    await t.trip.showStop(0)
    expect(t.trip.error.value).toBe('You seem to be offline.')
    t.trip.dismissError()
    expect(t.trip.error.value).toBeNull()
  })

  it('trouble in the background does not talk over it', async () => {
    const t = await onTheMap()
    t.api.sharePlan.mockImplementationOnce(fails('server_error', 500))
    await t.trip.sharePlan('x', DAY)
    const said = t.trip.error.value
    expect(said).not.toBeNull()
    t.api.putPosition.mockImplementation(offline)
    t.fix()
    await t.tick()
    expect(t.trip.error.value).toBe(said)
  })

  it('trouble sending a position is over once one gets through', async () => {
    const t = await hosting()
    await t.trip.startSharing()
    t.api.putPosition.mockImplementationOnce(offline)
    t.fix()
    await settle()
    expect(t.trip.error.value).toBe('You seem to be offline.')
    await t.tick()
    expect(t.trip.error.value).toBeNull()
    expect(t.trip.switchState.value).toBe('on')
  })
})

describe('after a reload', () => {
  /** The same browser, and the page loaded again. */
  async function again(before: ReturnType<typeof setup>, options: Options = {}, prepare: (t: ReturnType<typeof setup>) => void = () => {}) {
    const t = setup({ ...options, trip: before.server.trip })
    for (const [code, pass] of before.passes) t.passes.set(code, pass)
    t.deps.openTrip.write(before.last())
    prepare(t)
    void t.trip.restore()
    await settle()
    return t
  }

  it('aTripIsFoundAgainAfterAReload', async () => {
    for (const before of [await hosting(), await guest()]) {
      const t = await again(before)
      expect(t.trip.running.value).toEqual({ code: CODE, name: 'SoHo, Dec 23' })
      expect(t.trip.trips.value.map((trip) => trip.code)).toEqual([CODE])
      // Nobody asked for it: no page, no word, no way to pay for, and above all no position.
      expect([t.trip.viewing.value, t.texts(), t.trip.error.value, t.watching()]).toEqual([false, [], null, 0])
      expect(t.api.memberRoute).not.toHaveBeenCalled()
      await t.trip.open(CODE)
      expect([t.trip.trip.value?.code, t.trip.joining.value]).toEqual([CODE, null])
    }
    // Without a signal its name is known all the same, and the next look finds it.
    const offlineNow = await again(await hosting(), {}, (t) => t.api.trip.mockImplementationOnce(offline))
    expect([offlineNow.trip.running.value?.code, offlineNow.trip.trip.value, offlineNow.trip.error.value]).toEqual([CODE, null, null])
    await offlineNow.trip.refresh()
    expect(offlineNow.trip.trip.value?.code).toBe(CODE)
    // Left, or over meanwhile: there is nothing to find.
    const left = await hosting()
    await left.trip.leave()
    expect((await again(left)).trip.running.value).toBeNull()
    for (const answer of [ended, gone]) {
      const over = await again(await hosting(), {}, (t) => t.api.trip.mockImplementationOnce(answer))
      expect([over.trip.running.value, over.last(), over.passes.size, over.texts()]).toEqual([null, null, 0, []])
    }
  })

  it('aTripWhoseDayHasPassedIsNotRunning', async () => {
    const t = await guest()
    expect(t.trip.running.value?.code).toBe(CODE)
    t.pass(11 * 3_600_000) // half past midnight at the place
    await t.tick()
    expect(t.trip.running.value).toBeNull()
    // It is still in the list of trips, for somebody who wants to look.
    expect(t.trip.trips.value.map((trip) => trip.code)).toEqual([CODE])
    // After a reload it does not flash up either, before the server has said anything.
    const later = await again(t, {}, (next) => {
      next.pass(11 * 3_600_000)
      next.api.trip.mockImplementationOnce(offline)
    })
    expect(later.trip.running.value).toBeNull()
    // Another day for the group brings it back.
    later.server.trip.sharedPlan = { ...PLAN, setAt: '2026-12-24T09:00:00Z', plan: { ...DAY, date: '2026-12-24' } }
    await later.trip.refresh()
    expect(later.trip.running.value?.code).toBe(CODE)

    // A trip without a day has none that could pass.
    const open = await hosting()
    open.pass(48 * 3_600_000)
    await open.tick()
    expect(open.trip.running.value?.code).toBe(CODE)
  })

  it('aPassedTripIsLookedAtOnce', async () => {
    const t = await again(await guest(), {}, (next) => next.pass(11 * 3_600_000))
    expect(t.trip.running.value).toBeNull()
    const looks = () => t.api.trip.mock.calls.length
    expect(looks()).toBe(1)
    for (let i = 0; i < 3; i++) await t.tick()
    expect(looks()).toBe(1)
    // On its own page it is followed as any other, and no longer once that is closed.
    await t.trip.open(CODE)
    await t.tick()
    expect(looks()).toBe(3)
    t.trip.leaveView()
    await t.tick()
    expect(looks()).toBe(3)
    // Back on screen it is looked at again, and with a new day it goes on.
    t.server.trip.sharedPlan = { ...PLAN, setAt: '2026-12-24T09:00:00Z', plan: { ...DAY, date: '2026-12-24' } }
    await t.trip.refresh()
    await t.tick()
    expect([t.trip.running.value?.code, looks()]).toEqual([CODE, 5])
  })

  it('a position that could not be taken off is tried again, also when the day has passed', async () => {
    const t = await onTheMap({ trip: guestTrip() })
    t.pass(11 * 3_600_000)
    t.api.stopSharing.mockImplementationOnce(offline).mockImplementationOnce(offline)
    await t.trip.stopSharing()
    await t.tick()
    // By now it is known to be over, and nobody looks at it.
    expect([t.trip.switchState.value, t.trip.viewing.value, t.trip.running.value]).toEqual(['stuck', false, null])
    await t.tick()
    expect(t.api.stopSharing).toHaveBeenCalledTimes(3)
    expect(t.server.yours()).toBeNull()
  })

  it('the page of a trip asks for its own one only', async () => {
    const t = setup()
    t.passes.set('AAAA2222', 'pass-1').set(CODE, 'pass-2')
    t.deps.openTrip.write({ code: 'AAAA2222', name: 'Porto' })
    void t.trip.restore()
    await t.trip.open(CODE)
    await settle()
    expect(t.api.trip.mock.calls.map(([code]) => code)).toEqual([CODE])
    expect(t.last()?.code).toBe(CODE)
  })
})

describe('two trips, one after the other', () => {
  const PORTO = 'AAAA2222'
  const porto = () => ({ trip: makeTrip({ code: PORTO, name: 'Porto' }) })

  it('onlyTheTripOpenedLastCounts', async () => {
    const t = setup()
    t.passes.set(CODE, 'pass-1').set(PORTO, 'pass-2')
    const slow = later<{ trip: Trip }>()
    t.api.trip.mockImplementationOnce(() => slow.promise)
    const first = t.trip.open(CODE)
    t.api.trip.mockImplementation(async () => porto())
    await t.trip.open(PORTO)
    slow.resolve({ trip: makeTrip() })
    await first
    await settle()
    expect([t.trip.trip.value?.code, t.trip.opening.value, t.last()?.code]).toEqual([PORTO, false, PORTO])
  })

  it('nor does what went wrong with the first', async () => {
    for (const answer of [ended, gone, offline]) {
      const t = setup()
      t.passes.set(CODE, 'pass-1').set(PORTO, 'pass-2')
      const slow = later<void>()
      t.api.trip.mockImplementationOnce(() => slow.promise.then(answer))
      const first = t.trip.open(CODE)
      t.api.trip.mockImplementation(async () => porto())
      await t.trip.open(PORTO)
      slow.resolve()
      await first
      await settle()
      expect([t.trip.trip.value?.code, t.trip.dead.value, t.trip.joining.value, t.trip.error.value, t.texts()]).toEqual([PORTO, false, null, null, []])
      expect(t.passes.has(CODE)).toBe(answer === offline)
    }
  })

  it('joined all the same, after they had gone on to another: the pass is kept', async () => {
    const t = setup()
    t.passes.set(PORTO, 'pass-2')
    const slow = later<{ trip: Trip, tripToken: string }>()
    t.api.joinTrip.mockImplementationOnce(() => slow.promise)
    const first = t.trip.join(CODE, 'Ben')
    t.api.trip.mockImplementation(async () => porto())
    await t.trip.open(PORTO)
    slow.resolve({ trip: makeTrip(), tripToken: 'pass-guest' })
    await first
    expect(t.trip.trip.value?.code).toBe(PORTO)
    expect(t.passes.get(CODE)).toBe('pass-guest')
  })
})

describe('the account', () => {
  it('is picked up from the last visit, with its trips', async () => {
    const t = setup({ signedIn: true, mine: [makeTrip()] })
    await t.trip.restore()
    expect(t.trip.account.value).toEqual(ANA)
    expect(t.trip.isSignedIn.value).toBe(true)
    expect(t.trip.trips.value).toHaveLength(1)
  })

  it('a sign-in the server refuses is simply nobody; not reaching it is asked again', async () => {
    const refused = setup({ signedIn: true })
    refused.api.me.mockImplementation(fails('sign_in_required', 401))
    await refused.trip.restore()
    expect(refused.trip.account.value).toBeNull()

    const away = setup({ signedIn: true })
    away.api.me.mockImplementationOnce(offline)
    await away.trip.restore()
    expect(away.trip.account.value).toBeNull()
    await away.trip.restore()
    expect(away.trip.account.value).toEqual(ANA)
  })

  it('a sign-in that has run out is noticed when something is asked for', async () => {
    const t = setup({ signedIn: true })
    await t.trip.restore()
    expect(t.trip.isSignedIn.value).toBe(true)
    t.api.createTrip.mockImplementationOnce(async () => {
      t.api.isSignedIn = false // the client lets go of it by itself
      return fails('sign_in_required', 401, 'Sign in to do that.')()
    })
    await t.trip.create('Porto')
    expect(t.trip.isSignedIn.value).toBe(false)
    expect(t.trip.error.value).not.toBeNull()
  })

  it('offers only the ways of signing in this site has', async () => {
    for (const has of [['google'], ['apple', 'google'], []] as ('apple' | 'google')[][]) {
      const t = setup()
      t.api.signInProviders = has
      await t.trip.restore()
      expect(t.trip.providers.value).toEqual(has)
    }
  })

  // The client learns them from an anonymous session, and a visit that starts signed in never asks for one.
  it('still offers them after signing out, also when they were not known before', async () => {
    const t = setup({ signedIn: true })
    t.api.signInProviders = []
    t.api.loadSignInProviders.mockImplementation(offline)
    await t.trip.restore()
    expect(t.trip.providers.value).toEqual([])
    t.api.signInProviders = ['google']
    t.trip.signOut()
    expect(t.trip.providers.value).toEqual(['google'])
  })
})

// After "Sign out" the address still opened the live trip, with everyone on it, and the signed-out
// browser could end it for all of them.
describe('signing out leaves nothing behind for the next person', () => {
  async function signedInHost() {
    const t = setup({ signedIn: true, mine: [makeTrip()] })
    await t.trip.restore()
    await t.trip.create('SoHo, Dec 23')
    t.passes.set('AAAA2222', 'pass-of-another-trip')
    return t
  }

  it('signOutForgetsPassesAndClosesTheTrip', async () => {
    const t = await signedInHost()
    await t.trip.startSharing()
    t.fix()
    await settle()
    t.trip.signOut()
    expect(t.trip.account.value).toBeNull()
    expect(t.trip.trip.value).toBeNull()
    expect(t.trip.trips.value).toEqual([])
    expect(t.timers.size).toBe(0)
    expect(t.passes.size).toBe(0)
    expect(t.watching()).toBe(0)
    // The day that was being put together was theirs too.
    expect(t.deps.forgetDay).toHaveBeenCalledTimes(1)
    // Off the map while the pass is still in hand; its answer does not open the trip again.
    await settle()
    expect(t.api.stopSharing).toHaveBeenCalledWith(CODE, 'pass-host')
    expect(t.server.yours()).toBeNull()
    expect(t.trip.trip.value).toBeNull()

    // The same address again: a stranger to this trip.
    t.api.trip.mockClear()
    await t.trip.open(CODE)
    expect(t.api.trip).not.toHaveBeenCalled()
    expect(t.trip.joining.value).toBe(CODE)
    expect(t.trip.inviteName.value).toBe('')
  })

  it('forgets the trip it offered to go back to', async () => {
    const t = await signedInHost()
    await t.trip.leave()
    t.trip.signOut()
    expect([t.trip.left.value, t.left()]).toEqual([null, null])
  })

  it('answers still on their way bring nothing back', async () => {
    const t = await signedInHost()
    const picture = later<{ trip: Trip }>()
    t.api.trip.mockReturnValueOnce(picture.promise)
    const refreshing = t.trip.refresh()
    const list = later<{ trips: Trip[] }>()
    t.api.myTrips.mockReturnValueOnce(list.promise)
    const creating = t.trip.create('Porto')
    await settle()
    t.trip.signOut()
    picture.resolve({ trip: makeTrip() })
    list.resolve({ trips: [makeTrip()] })
    await Promise.all([refreshing, creating])
    expect(t.trip.trip.value).toBeNull()
    expect(t.trip.myTrips.value).toEqual([])
  })

  it('failures still on their way are nobody\'s any more', async () => {
    const t = await onTheMap({ signedIn: true })
    const slow = later<void>()
    const late = async (): Promise<never> => {
      await slow.promise
      return ended()
    }
    t.api.trip.mockImplementation(late)
    t.api.putPosition.mockImplementation(late)
    t.api.sharePlan.mockImplementation(late)
    t.fix()
    await t.tick()
    void t.trip.sharePlan('x', DAY)
    t.trip.signOut()
    slow.resolve()
    await settle()
    expect([t.trip.error.value, t.trip.dead.value, t.told]).toEqual([null, false, []])
  })

  it('in another tab, it does the same without telling the tabs again', async () => {
    const t = await signedInHost()
    t.trip.forgetPerson()
    expect([t.trip.account.value, t.trip.trip.value, t.passes.size]).toEqual([null, null, 0])
    expect(t.deps.forgetDay).not.toHaveBeenCalled()
  })

  it('deletingTheAccountLeavesEveryTrip', async () => {
    const t = await signedInHost()
    // Joined before signing in: the server does not know that this is the same person.
    t.passes.set('AAAA2222', 'pass-old')
    const order: string[] = []
    t.api.deleteAccount.mockImplementationOnce(async () => void order.push('account'))
    t.api.leaveTrip.mockImplementation(async (...[code, pass]: string[]) => {
      order.push(`${code} ${pass}`)
      if (code === CODE) await gone() // went with the account
      return { left: true }
    })
    await t.trip.deleteAccount()
    expect(order).toEqual(['account', `${CODE} pass-host`, 'AAAA2222 pass-old'])
    expect([t.passes.size, t.last(), t.trip.running.value, t.texts()]).toEqual([0, null, null, []])
  })

  it('so does deleting the account, once it has really happened', async () => {
    const t = await signedInHost()
    t.api.deleteAccount.mockImplementationOnce(offline)
    await t.trip.deleteAccount()
    expect(t.trip.account.value).toEqual(ANA)
    expect(t.deps.forgetDay).not.toHaveBeenCalled()
    await t.trip.retry()
    expect([t.trip.account.value, t.trip.trip.value, t.passes.size, t.timers.size]).toEqual([null, null, 0, 0])
    expect(t.deps.forgetDay).toHaveBeenCalledTimes(1)
  })
})
