import { afterEach, describe, expect, it, vi } from 'vitest'
import { ApiError } from '~/lib/apiClient'
import { ref } from 'vue'
import { createGroupTrip, FIRST_FIX_DEADLINE_MS, LOST_AFTER_MS, REFRESH_INTERVAL_MS, type KnownTrip, type TripDeps } from '~/lib/groupTrip'
import type { Message, PermissionState } from '~/lib/planner'
import type { Account, AppleConfirmation, MemberRoute, SharedPlan, Trip, TripAnswer, TripMember, TripPlan } from '~/types/api'
import { ANA, DATE, LISBON_ZONE, makeMember, makeTrip, NEW_YORK_ZONE, SOHO } from '../fixtures'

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
/** An outing of one day: over at midnight in New York. */
const ONE_DAY = { lastDay: DATE, timeZone: NEW_YORK_ZONE, endsAt: '2026-12-24T05:00:00Z', expiresAt: '2027-01-23T05:00:00Z' }
/** Several days in Lisbon: over at midnight there, at the end of 28 December. */
const DAYS = { lastDay: '2026-12-28', timeZone: LISBON_ZONE, endsAt: '2026-12-29T00:00:00Z', expiresAt: '2027-01-28T00:00:00Z' }
const OFF_THE_MAP = "The trip is over, so you're off the map."
const BEN: TripMember = { id: 'member-ben', displayName: 'Ben', isHost: false, isYou: false, sharing: false, position: null }

const fails = (code: string, status: number, message = 'x') => async (): Promise<never> => {
  throw new ApiError({ code, status, message })
}
/** What the client throws when nothing answers. */
const offline = fails('network_error', 0, 'Network request failed.')
const ended = fails('trip_ended', 410, 'This trip has ended.')
const gone = fails('trip_not_found', 404, 'That trip link is not valid any more.')
const tripOver = fails('trip_over', 409, 'The trip is over. Nobody is on the map any more.')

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
  /** Other trips it has, found by their code. */
  others?: Trip[]
  signedIn?: boolean
  mine?: Trip[]
  permission?: PermissionState | null
  here?: { lat: number, lng: number } | null
  /** The zone this device is in. */
  zone?: string
}

function setup(options: Options = {}) {
  // A day without a zone goes by the clock of the device, whatever the machine that runs this has.
  vi.stubEnv('TZ', options.zone ?? NEW_YORK_ZONE)
  let now = new Date('2026-12-23T18:30:00Z').getTime() // 13:30 in New York
  let permission: PermissionState | null = options.permission ?? null
  /** How far this device's clock is off. */
  let wrongBy = 0
  /** What one call changes, the next one sees, as on the real server. */
  const server = {
    trip: makeTrip(options.trip),
    find: (code: string): Trip => options.others?.find((other) => other.code === code) ?? server.trip,
    place(position: { lat: number, lng: number, accuracyM?: number } | null, other?: Trip) {
      const trip = other ?? server.trip
      trip.members = trip.members.map((m) => (m.isYou
        ? { ...m, sharing: position !== null, position: position && { lat: position.lat, lng: position.lng, accuracyM: position.accuracyM ?? null, at: new Date(now).toISOString() } }
        : m))
    },
    /** Five minutes without a word from this device: the pin is no longer shown, `sharing` stays. */
    goQuiet() {
      server.trip.members = server.trip.members.map((m) => (m.isYou ? { ...m, position: null } : m))
    },
    yours: (other?: Trip) => (other ?? server.trip).members.find((m) => m.isYou)!.position,
  }
  const isOver = (trip: Trip) => now >= Date.parse(trip.endsAt)
  /** Every answer carries the server's time. Nobody is on the map of a trip that is over, nor after it goes on again. */
  const stamped = (trip: Trip): Trip => {
    if (isOver(trip)) trip.members = trip.members.map((m) => ({ ...m, sharing: false, position: null }))
    return { ...structuredClone(trip), over: isOver(trip), now: new Date(now).toISOString() }
  }
  const answer = (code = server.trip.code): TripAnswer => ({ trip: stamped(server.find(code)) })
  const signedIn = ref(options.signedIn ?? false)
  const api = {
    get isSignedIn() {
      return signedIn.value
    },
    set isSignedIn(held) {
      signedIn.value = held
    },
    signInProviders: ['apple', 'google'] as ('apple' | 'google')[],
    loadSignInProviders: vi.fn(async (): Promise<('apple' | 'google')[]> => api.signInProviders),
    signIn: vi.fn(async (): Promise<{ account: Account }> => {
      api.isSignedIn = true
      return { account: ANA }
    }),
    signOut: vi.fn(() => {
      api.isSignedIn = false
    }),
    me: vi.fn(async () => ({ account: ANA })),
    deleteAccount: vi.fn(async (_passes: string[], _apple?: AppleConfirmation) => true),
    createTrip: vi.fn(async (_name: string, _lastDay: string, _timeZone: string) => ({ ...answer(), tripToken: 'pass-host' })),
    changeLastDay: vi.fn(async (code: string, _pass: string, lastDay: string, _timeZone: string) => {
      server.find(code).lastDay = lastDay
      return answer(code)
    }),
    myTrips: vi.fn(async () => ({ trips: (options.mine ?? []).map(stamped) })),
    joinTrip: vi.fn(async (code: string, _name: string) => ({ ...answer(code), tripToken: 'pass-guest' })),
    tripIsOpen: vi.fn(async (_code: string) => true),
    trip: vi.fn(async (code: string, _pass: string) => answer(code)),
    putPosition: vi.fn(async (code: string, _pass: string, position: { lat: number, lng: number, accuracyM?: number }) => {
      if (isOver(server.find(code))) return tripOver()
      server.place(position, server.find(code))
      return answer(code)
    }),
    stopSharing: vi.fn(async (code: string, _pass: string) => {
      server.place(null, server.find(code))
      return answer(code)
    }),
    leaveTrip: vi.fn(async (..._: string[]) => ({ left: true })),
    endTrip: vi.fn(async () => ({ ended: true })),
    sharePlan: vi.fn(async (code: string, _pass: string, title: string, plan: TripPlan) => {
      const trip = server.find(code)
      trip.sharedPlan = { title, setBy: 'Ana', setAt: new Date(now).toISOString(), plan: JSON.parse(JSON.stringify(plan)) }
      // A later day moves the last day there, and an earlier one never makes a trip shorter.
      if (trip.lastDay && plan.date && plan.date > trip.lastDay) trip.lastDay = plan.date
      return answer(code)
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
        minutes: 14, distanceMeters: 1120, encodedPolyline: null, estimated: false,
      }
    }),
  }

  const passes = new Map<string, string>()
  let left: { code: string, name: string } | null = null
  let known: KnownTrip[] = []
  const watches = new Set<{ onFix: (fix: typeof FIX) => void, onError: (err: unknown) => void }>()
  const timers = new Map<number, () => void>()
  const deadlines = new Map<number, () => void>()
  /** The one timer that waits for the end of the trip. */
  const ends = new Map<number, { at: number, ring: () => void }>()
  /** What did not work and is tried once more, in five seconds. */
  const tries = new Map<number, () => void>()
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
    openTrips: { read: () => known, write: (trips) => void (known = trips) },
    here: () => where.here,
    travelMode: () => 'walk',
    timeFormat: () => '12h',
    units: () => 'metric',
    now: () => new Date(now + wrongBy),
    zone: () => options.zone ?? NEW_YORK_ZONE,
    tell: (message) => void told.push(message),
    forgetDay: vi.fn(),
    visit: vi.fn(),
    setInterval: (fn) => {
      timers.set(handle, fn)
      return handle++
    },
    clearInterval: (h) => void timers.delete(h),
    setTimeout: (fn, ms) => {
      if (ms === FIRST_FIX_DEADLINE_MS) deadlines.set(handle, fn)
      else if (ms === REFRESH_INTERVAL_MS) tries.set(handle, fn)
      else ends.set(handle, { at: now + ms, ring: fn })
      return handle++
    },
    clearTimeout: (h) => {
      deadlines.delete(h)
      ends.delete(h)
      tries.delete(h)
    },
  }
  const trip = createGroupTrip(deps)

  return {
    trip, api, deps, server, passes, told, timers, deadlines, where, answer,
    texts: () => told.map((m) => m.text),
    left: () => left,
    known: () => known,
    last: () => known[0] ?? null,
    watching: () => watches.size,
    fix: (fix = FIX) => watches.forEach((w) => w.onFix(fix)),
    lose: (code: number, message = 'x') => watches.forEach((w) => w.onError({ code, message })),
    /** Five seconds later: a refresh, and a position if there is one. */
    async tick(ms = 5_000) {
      now += ms
      timers.forEach((fn) => fn())
      for (const [h, fn] of [...tries]) if (tries.delete(h)) fn()
      await settle()
    },
    pass: (ms: number) => void (now += ms),
    /** That moment comes, and with it the timer that waits for it. Nothing else happens. */
    async until(moment: string) {
      now = Date.parse(moment)
      for (const [h, end] of [...ends]) if (end.at <= now && ends.delete(h)) end.ring()
      await settle()
    },
    setClockWrong: (ms: number) => void (wrongBy = ms),
    waitsForTheEnd: () => ends.size,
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

/** Ben, who came by the link, in a trip that has a day. Its page is on screen. */
async function guest(options: Options = {}) {
  const t = setup({ ...options, trip: guestTrip(options.trip) })
  await t.trip.open(CODE)
  await t.trip.join(CODE, 'Ben')
  await settle()
  return t
}

/** Seconds before the end of a trip of one day, with the server heard from until then, as on a page that is open. */
async function almostOver(t: ReturnType<typeof setup>) {
  await t.until('2026-12-24T04:59:48Z')
  await t.tick()
}

async function onTheMap(options: Options = {}) {
  const t = await hosting(options)
  await t.trip.startSharing()
  t.fix()
  await settle()
  expect(t.trip.switchState.value).toBe('on')
  return t
}

afterEach(() => void vi.unstubAllEnvs())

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

  it('offAndOnAgainStaysOn', async () => {
    // A position is under way when it is switched off, and it is on again before either has been answered.
    const t = await onTheMap()
    const slow = later<void>()
    const put = t.api.putPosition.getMockImplementation()!
    t.api.putPosition.mockImplementationOnce(async (...sent) => {
      await slow.promise
      return put(...sent)
    })
    await t.tick()
    void t.trip.stopSharing()
    await t.trip.startSharing()
    t.fix()
    slow.resolve()
    await settle()
    expect([t.trip.switchState.value, t.trip.wanted.value, t.watching()]).toEqual(['on', true, 1])
    expect(t.server.yours()).not.toBeNull()
    // And the other way round: the last press counts.
    void t.trip.stopSharing()
    await t.trip.startSharing()
    void t.trip.stopSharing()
    await settle()
    expect([t.trip.switchState.value, t.watching(), t.server.yours()]).toEqual(['off', 0, null])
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

  it('offAtTheEndIsOffOnTheServer', async () => {
    const t = await hosting()
    /** The server gets to each question when it likes, and answers then. */
    const underWay: { what: string, run: () => void }[] = []
    const slowly = (what: 'putPosition' | 'stopSharing') => {
      const answer = t.api[what].getMockImplementation()! as (...asked: unknown[]) => Promise<TripAnswer>
      t.api[what].mockImplementation(((...asked: unknown[]) => new Promise<TripAnswer>((resolve) => {
        underWay.push({ what, run: () => resolve(answer(...asked)) })
      })) as never)
    }
    slowly('putPosition')
    slowly('stopSharing')
    const arrive = async () => {
      underWay.shift()!.run()
      await settle()
    }
    await t.trip.startSharing()
    t.fix()
    void t.trip.stopSharing()
    await t.trip.startSharing()
    t.fix()
    await t.tick()
    await arrive() // the first position
    expect(underWay.map((one) => one.what)).toEqual(['stopSharing'])
    // Whatever is pressed now, no position can overtake this.
    t.fix()
    await t.tick()
    void t.trip.stopSharing()
    await t.trip.startSharing()
    t.fix()
    expect(underWay).toHaveLength(1)
    const off = t.trip.stopSharing()
    while (underWay.length > 0) await arrive()
    await off
    expect([t.server.yours(), t.trip.switchState.value, t.trip.switching.value, t.watching()]).toEqual([null, 'off', false, 0])

    // On in the end is on: the position goes out as soon as the one before is off.
    await t.trip.startSharing()
    t.fix()
    await arrive()
    void t.trip.stopSharing()
    await t.trip.startSharing()
    t.fix()
    while (underWay.length > 0) await arrive()
    expect(t.trip.switchState.value).toBe('on')
    expect(t.server.yours()).not.toBeNull()
  })

  it('out of the trip already: it is shown as gone, and nothing is tried again', async () => {
    for (const ask of ['putPosition', 'stopSharing'] as const) {
      const t = await onTheMap()
      t.api[ask].mockImplementation(fails('not_a_member', 401))
      t.api.trip.mockImplementation(offline)
      if (ask === 'stopSharing') await t.trip.stopSharing()
      t.fix()
      await t.tick()
      const calls = t.api[ask].mock.calls.length
      for (let i = 0; i < 3; i++) await t.tick()
      expect(t.api[ask], ask).toHaveBeenCalledTimes(calls)
      expect([t.trip.trip.value, t.watching(), t.passes.size, t.texts()], ask).toEqual([null, 0, 0, ['Your group trip is over.']])
    }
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
    t.trip.offScreen()
    expect(t.watching()).toBe(0)
    expect(t.api.stopSharing).not.toHaveBeenCalled()
    await t.trip.backOnScreen()
    expect(t.watching()).toBe(1)
    t.fix({ lat: 40.73, lng: -74.01, accuracyM: 5 })
    await settle()
    expect(t.api.putPosition).toHaveBeenLastCalledWith(CODE, 'pass-host', { lat: 40.73, lng: -74.01, accuracyM: 5 })
    expect(t.trip.switchState.value).toBe('on')

    await t.trip.stopSharing()
    t.trip.offScreen()
    await t.trip.backOnScreen()
    expect(t.watching()).toBe(0)
  })

  it('back without a position in time: it goes on looking, and says paused once the others have lost them', async () => {
    const t = await onTheMap({ permission: 'granted' })
    t.trip.offScreen()
    await t.trip.backOnScreen()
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
    t.trip.offScreen()
    await t.trip.backOnScreen()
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
    await t.trip.backOnScreen()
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
    slow.resolve({ stop: { index: 0, name: 'City Museum of Art', lat: 40.7, lng: -73.9, arrive: null, depart: null }, minutes: 3, distanceMeters: 200, encodedPolyline: null, estimated: false })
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

  it('theWayIsAskedForOnTheTripScreenOnly', async () => {
    const t = await guest()
    t.trip.leaveView()
    t.api.memberRoute.mockClear()
    // A kilometre on, the next stop, another day: nobody looks at it.
    t.where.here = { lat: HERE.lat + 0.01, lng: HERE.lng }
    t.trip.keepRoute()
    await t.tick(105 * 60_000)
    t.server.trip.sharedPlan = { ...PLAN, setAt: '2026-12-23T20:15:00Z' }
    await t.tick()
    expect(t.api.memberRoute).not.toHaveBeenCalled()
    await t.trip.open(CODE)
    await settle()
    expect(t.api.memberRoute).toHaveBeenCalledTimes(1)
    expect(t.trip.card.value?.way).toBe('14 min walk for you.')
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
    await t.trip.open(CODE)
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
    slow.resolve({ stop: { index: 0, name: 'City Museum of Art', lat: 40.7, lng: -73.9, arrive: null, depart: null }, minutes: 3, distanceMeters: 200, encodedPolyline: null, estimated: false })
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

  it('aDayWithoutAClockKeepsTheTripsClock', async () => {
    const t = await hosting({ trip: DAYS })
    const { timeZone: _, ...unknown } = DAY
    for (const day of [unknown, { ...DAY, timeZone: null }]) {
      await t.trip.sharePlan('x', day)
      expect(t.api.sharePlan.mock.lastCall![3]).toEqual({ ...DAY, timeZone: LISBON_ZONE })
    }
  })

  it('sending one is said, and it always goes with a clock', async () => {
    const t = await hosting({ zone: 'Europe/Lisbon' })
    await t.trip.sharePlan('SoHo, Dec 23', DAY)
    expect(t.api.sharePlan).toHaveBeenCalledWith(CODE, 'pass-host', 'SoHo, Dec 23', DAY)
    expect(t.trip.plan.value).toEqual(DAY)
    expect(t.texts()).toEqual(['The group sees this day now.'])
    // The one at the place is not known: then this device's.
    await t.trip.sharePlan('SoHo, Dec 23', { ...DAY, timeZone: null })
    expect(t.api.sharePlan).toHaveBeenLastCalledWith(CODE, 'pass-host', 'SoHo, Dec 23', { ...DAY, timeZone: 'Europe/Lisbon' })
  })
})

describe('starting a trip', () => {
  it('around a day, in one step', async () => {
    const t = setup({ signedIn: true })
    expect(await t.trip.createAround('Museums with Ben', 'SoHo, Dec 23', DAY)).toBe(true)
    expect(t.api.createTrip).toHaveBeenCalledWith('Museums with Ben', DATE, NEW_YORK_ZONE)
    expect(t.trip.plan.value).toEqual(DAY)
    // Its own page is about to show it.
    expect(t.texts()).toEqual([])
  })

  it('without a connection: nothing happened, and it can be tried again with what was given', async () => {
    const t = setup({ signedIn: true })
    t.api.createTrip.mockImplementationOnce(offline)
    expect(await t.trip.createAround('Museums with Ben', 'SoHo, Dec 23', DAY, '2026-12-28')).toBe(false)
    expect(t.trip.trip.value).toBeNull()
    await t.trip.retry()
    expect(t.api.createTrip).toHaveBeenLastCalledWith('Museums with Ben', '2026-12-28', NEW_YORK_ZONE)
    expect(t.trip.plan.value).toEqual(DAY)
  })

  it.each([
    ['no connection', offline],
    ['that trip has ended', ended],
  ])('whatWentWrongInAnotherTripIsNotSaidInThisOne: %s', async (_, wrong) => {
    const t = await hosting()
    let answer = () => {}
    t.api.sharePlan.mockImplementationOnce(() => new Promise<never>((_, no) => { answer = () => void wrong().catch(no) }))
    const sent = t.trip.sharePlan('SoHo', DAY)
    t.api.trip.mockResolvedValue({ trip: makeTrip({ code: 'AAAABBBB', name: 'The other one' }) })
    t.passes.set('AAAABBBB', 'pass-other')
    await t.trip.open('AAAABBBB')
    answer()
    expect(await sent).toBe(false)
    expect(t.trip.trip.value?.name).toBe('The other one')
    expect(t.trip.error.value).toBeNull()
    expect(t.trip.dead.value).toBe(false)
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
    expect(t.left()).toEqual({ code: CODE, name: 'SoHo, Dec 23', endsAt: t.server.trip.endsAt })
    expect(t.told.at(-1)).toMatchObject({ text: 'You left the trip. The same link lets you back in.', seconds: null, action: { label: 'Join again' } })

    t.told.at(-1)!.action!.run()
    await settle()
    expect(t.api.joinTrip).toHaveBeenLastCalledWith(CODE, 'Ben')
    expect(t.trip.trip.value?.code).toBe(CODE)
    expect(t.deps.visit).toHaveBeenCalledWith(CODE)
    expect([t.trip.left.value, t.left()]).toEqual([null, null])
  })

  it('aTripThatWasLeftIsForgottenAtItsEnd', async () => {
    const t = await guest({ trip: DAYS })
    await t.trip.leave()
    t.trip.leaveView()
    await t.trip.backOnScreen()
    expect(t.trip.left.value?.code).toBe(CODE)
    t.pass(6 * 24 * 3_600_000)
    await t.trip.backOnScreen()
    expect([t.trip.left.value, t.left()]).toEqual([null, null])
    // After a reload as well; and one that an earlier version kept without its end stays, as it always did.
    for (const [endsAt, stays] of [['2026-12-23T18:00:00Z', false], ['2026-12-24T18:00:00Z', true], [undefined, true]] as const) {
      const again = setup()
      again.deps.leftTrips.write({ code: CODE, name: 'SoHo, Dec 23', ...(endsAt ? { endsAt } : {}) })
      await again.trip.restore()
      expect([endsAt, again.trip.left.value !== null]).toEqual([endsAt, stays])
    }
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
    t.trip.leaveView()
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
    t.trip.leaveView()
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
    t.deps.openTrips.write(before.known())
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
      next.pass(12 * 3_600_000)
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
    // Nobody looks at it, but this person is on its map: until they are not, it goes on.
    expect([t.trip.switchState.value, t.trip.viewing.value, t.trip.running.value?.code]).toEqual(['stuck', false, CODE])
    await t.tick()
    expect(t.api.stopSharing).toHaveBeenCalledTimes(3)
    expect(t.server.yours()).toBeNull()
    expect(t.trip.running.value).toBeNull()
  })

  it('aRememberedTripIsAskedForAtEveryReturn', async () => {
    const t = await again(await guest({ trip: DAYS }), {}, (next) => next.api.trip.mockImplementation(offline))
    const looks = () => t.api.trip.mock.calls.length
    const awake = async () => {
      t.trip.offScreen()
      await t.trip.backOnScreen()
    }
    expect([looks(), t.trip.running.value?.code]).toEqual([1, CODE])
    await awake()
    expect([looks(), t.trip.running.value?.code]).toEqual([2, CODE])
    // Its end is remembered, so the line goes with it, and it is still asked for: it may have been made longer.
    t.pass(6 * 24 * 3_600_000)
    await awake()
    expect([looks(), t.trip.running.value]).toEqual([3, null])
    Object.assign(t.server.trip, { lastDay: '2027-01-02', endsAt: '2027-01-03T00:00:00Z' })
    t.api.trip.mockImplementation(async (code) => t.answer(code))
    await awake()
    expect([looks(), t.trip.running.value?.code, t.last()?.endsAt]).toEqual([4, CODE, '2027-01-03T00:00:00Z'])
  })

  it('theMenuShowsTheTripAsItIs', async () => {
    const t = setup({ signedIn: true, mine: [makeTrip({ ...ONE_DAY, members: [makeMember()] })], trip: { ...ONE_DAY, members: [makeMember(), BEN] } })
    await t.trip.restore()
    await t.trip.open(CODE)
    // The open one is newer than its copy in the list.
    expect([t.trip.myTrips.value[0]?.members.length, t.trip.trips.value.map((one) => one.members.length)]).toEqual([1, [2]])
    // Asked for again, and what is known stays when nobody answers.
    t.api.myTrips.mockImplementationOnce(offline)
    await t.trip.loadMyTrips()
    expect(t.trip.myTrips.value).toHaveLength(1)
    t.api.myTrips.mockResolvedValueOnce({ trips: [] })
    await t.trip.loadMyTrips()
    expect(t.trip.myTrips.value).toEqual([])
  })

  it('the page of a trip asks for its own one only', async () => {
    const t = setup()
    t.passes.set('AAAA2222', 'pass-1').set(CODE, 'pass-2')
    t.deps.openTrips.write([{ code: 'AAAA2222', name: 'Porto' }])
    void t.trip.restore()
    await t.trip.open(CODE)
    await settle()
    expect(t.api.trip.mock.calls.map(([code]) => code)).toEqual([CODE])
    expect(t.last()?.code).toBe(CODE)
  })
})

describe('when the trip is over', () => {
  it('sharingStopsTheMomentTheTripIsOver', async () => {
    for (const signal of [true, false]) {
      const t = await onTheMap({ trip: { ...ONE_DAY, members: [makeMember(), { ...BEN, sharing: true, position: { ...HERE, accuracyM: 9, at: '2026-12-24T04:59:00Z' } }] } })
      await almostOver(t)
      if (!signal) for (const ask of ['trip', 'putPosition'] as const) t.api[ask].mockImplementation(offline)
      await t.until('2026-12-24T04:59:59Z')
      expect([t.watching(), t.trip.over.value, t.trip.isOnMap.value]).toEqual([1, false, true])
      const sent = t.api.putPosition.mock.calls.length
      // Nothing but the moment itself: no answer of the server, no position, nobody looking at the page.
      await t.until(ONE_DAY.endsAt)
      expect([t.watching(), t.trip.over.value, t.trip.isOnMap.value, t.trip.switchState.value]).toEqual([0, true, false, 'off'])
      expect(t.trip.pins.value).toEqual([])
      expect(t.trip.running.value).toBeNull()
      expect(t.texts()).toEqual([OFF_THE_MAP])
      expect(t.trip.error.value).toBeNull()
      // Neither by itself nor by hand does anybody get back on it.
      await t.trip.startSharing()
      t.fix()
      for (let i = 0; i < 3; i++) await t.tick()
      expect(t.api.putPosition).toHaveBeenCalledTimes(sent)
      expect(t.texts()).toEqual([OFF_THE_MAP])
      // The pass stays until the trip is deleted: the Menu still opens it.
      expect(t.passes.get(CODE)).toBe('pass-host')
      expect(t.trip.trips.value.map((trip) => trip.code)).toEqual([CODE])
    }
  })

  it('its own page says it itself, and whoever was not on the map hears nothing', async () => {
    const onPage = await onTheMap({ trip: ONE_DAY })
    onPage.trip.viewing.value = true
    const notOnMap = await hosting({ trip: ONE_DAY })
    for (const t of [onPage, notOnMap]) {
      await t.until(ONE_DAY.endsAt)
      expect([t.trip.over.value, t.texts()]).toEqual([true, []])
    }
  })

  it('the server says it first: that is no error, and the trip is asked for', async () => {
    const t = await onTheMap({ trip: ONE_DAY })
    // The host has made it shorter, and nobody here has heard yet.
    t.server.trip.endsAt = '2026-12-23T18:30:01Z'
    // The look at the trip does not get through, the position does: that is refused.
    t.api.trip.mockClear()
    t.api.trip.mockImplementationOnce(offline)
    t.fix()
    await t.tick(2_000)
    expect([t.watching(), t.trip.over.value, t.trip.error.value, t.trip.switchState.value]).toEqual([0, true, null, 'off'])
    expect(t.api.trip).toHaveBeenCalledTimes(2)
    expect(t.texts()).toEqual([OFF_THE_MAP])
  })

  it('notOnePositionAfterTheEndWhenComingBack', async () => {
    const away = async (trip: Partial<Trip>, change: (t: ReturnType<typeof setup>) => void = () => {}) => {
      const t = await onTheMap({ trip })
      t.api.putPosition.mockClear()
      t.trip.offScreen()
      expect(t.waitsForTheEnd()).toBe(0) // the device sleeps
      t.pass(24 * 3_600_000)
      change(t)
      const slow = later<void>()
      const { trip: ask } = t.api
      const answer = ask.getMockImplementation()!
      ask.mockImplementationOnce(async (...asked) => {
        await slow.promise
        return answer(...asked)
      })
      const back = t.trip.backOnScreen()
      t.fix()
      await settle()
      // Not before the server has said how things are.
      expect([t.watching(), t.api.putPosition.mock.calls.length]).toEqual([0, 0])
      slow.resolve()
      await back
      await settle()
      return t
    }
    const over = await away(ONE_DAY)
    expect([over.trip.over.value, over.watching(), over.texts()]).toEqual([true, 0, [OFF_THE_MAP]])
    // As far as this page knows it goes on until the 28th, but the host has made it shorter.
    const shorter = await away(DAYS, (t) => Object.assign(t.server.trip, ONE_DAY))
    expect([shorter.trip.over.value, shorter.watching()]).toEqual([true, 0])
    // It was over, and goes on again since: the server has taken everyone off, and that is said.
    const goesOn = await away(ONE_DAY, (t) => {
      t.server.place(null)
      Object.assign(t.server.trip, DAYS)
    })
    expect([goesOn.trip.over.value, goesOn.trip.running.value?.code, goesOn.trip.switchState.value, goesOn.watching()]).toEqual([false, CODE, 'off', 0])
    expect(goesOn.texts()).toEqual(["The trip was over, so you're off the map. The last day is now Mon, Dec 28."])
    expect(goesOn.server.yours()).toBeNull()
  })

  it('aTripMadeLongerWhileAsleepGoesOn', async () => {
    const t = await onTheMap({ trip: { ...ONE_DAY, sharedPlan: PLAN } })
    await t.trip.open(CODE)
    t.api.putPosition.mockClear()
    t.api.memberRoute.mockClear()
    t.trip.offScreen()
    t.server.goQuiet()
    // Before the end, so nobody was ever taken off.
    Object.assign(t.server.trip, DAYS)
    t.pass(12 * 3_600_000)
    const slow = later<void>()
    const answer = async (code: string) => {
      await slow.promise
      return t.answer(code)
    }
    t.api.trip.mockImplementationOnce(answer).mockImplementationOnce(answer)
    const back = t.trip.backOnScreen()
    t.where.here = { lat: 40.73, lng: -74.01 }
    t.trip.keepRoute()
    await t.tick(1_000)
    // Neither the end this page remembers nor where this device is counts before the server has answered.
    expect([t.trip.over.value, t.trip.wanted.value, t.watching(), t.api.memberRoute.mock.calls.length]).toEqual([false, true, 0, 0])
    slow.resolve()
    await back
    t.fix()
    await settle()
    expect([t.trip.over.value, t.trip.switchState.value, t.watching(), t.api.putPosition.mock.calls.length]).toEqual([false, 'on', 1, 1])
    expect(t.texts()).toEqual(['The last day is now Mon, Dec 28.'])
    // It was never over, and nothing changed: the same.
    t.trip.offScreen()
    await t.trip.backOnScreen()
    expect([t.trip.wanted.value, t.watching()]).toEqual([true, 1])
  })

  it('oneFailedRequestAfterWakingDecidesNothing', async () => {
    const meanwhile = {
      longer: { change: DAYS, state: [false, 'on', CODE, ['The last day is now Mon, Dec 28.']] },
      over: { change: {}, state: [true, 'off', undefined, [OFF_THE_MAP]] },
      'over, and going on since': { change: DAYS, off: true, state: [false, 'off', CODE, ["The trip was over, so you're off the map. The last day is now Mon, Dec 28."]] },
    }
    for (const [how, { change, state, ...more }] of Object.entries(meanwhile)) {
      const t = await onTheMap({ trip: ONE_DAY })
      t.trip.offScreen()
      t.server.goQuiet()
      Object.assign(t.server.trip, change)
      if ('off' in more) t.server.place(null)
      t.pass(24 * 3_600_000)
      const answers = t.api.trip.getMockImplementation()!
      t.api.trip.mockImplementation(offline)
      for (const ask of ['putPosition', 'stopSharing', 'memberRoute'] as const) t.api[ask].mockClear()
      await t.trip.backOnScreen()
      for (let i = 0; i < 3; i++) await t.tick()
      t.fix()
      await settle()
      // Nobody is shown and nothing sent, but nothing is said or switched off either: it is asked again.
      expect([how, t.trip.over.value, t.trip.wanted.value, t.watching(), t.trip.pins.value, t.trip.running.value, t.texts()]).toEqual([how, true, true, 0, [], null, []])
      expect([how, t.api.putPosition.mock.calls.length, t.api.stopSharing.mock.calls.length, t.api.memberRoute.mock.calls.length]).toEqual([how, 0, 0, 0])
      t.api.trip.mockImplementation(answers)
      await t.tick()
      t.fix()
      await settle()
      expect([how, t.trip.over.value, t.trip.switchState.value, t.trip.running.value?.code, t.texts()]).toEqual([how, ...state])
      // Once it is known to be over, it is not asked for again.
      const asked = t.api.trip.mock.calls.length
      await t.tick()
      expect([how, t.api.trip.mock.calls.length - asked]).toEqual([how, how === 'over' ? 0 : 1])
    }

    // An answer from before the sleep does not take the place of the one that is waited for.
    const late = await onTheMap({ trip: ONE_DAY })
    const slow = later<TripAnswer>()
    late.api.putPosition.mockReturnValueOnce(slow.promise)
    const before = late.answer()
    await late.tick()
    late.trip.offScreen()
    late.server.goQuiet()
    Object.assign(late.server.trip, DAYS)
    late.pass(24 * 3_600_000)
    const asked = later<void>()
    late.api.trip.mockImplementationOnce(async (code: string) => {
      await asked.promise
      return late.answer(code)
    })
    const back = late.trip.backOnScreen()
    slow.resolve(before)
    await settle()
    asked.resolve()
    await back
    expect([late.trip.over.value, late.trip.wanted.value, late.watching()]).toEqual([false, true, 1])

    // Before its end nobody is taken off, but nothing is sent either until there is an answer.
    const early = await onTheMap({ trip: ONE_DAY })
    early.api.putPosition.mockClear()
    early.trip.offScreen()
    early.api.trip.mockImplementationOnce(offline)
    await early.trip.backOnScreen()
    // Not by pressing the switch either.
    await early.trip.startSharing()
    early.fix()
    await settle()
    expect([early.trip.wanted.value, early.api.putPosition.mock.calls.length]).toEqual([true, 0])
    await early.tick()
    early.fix()
    await settle()
    expect([early.trip.switchState.value, early.api.putPosition.mock.calls.length]).toEqual(['on', 1])
  })

  it('aSlowAnswerFromBeforeTheEndChangesNothing', async () => {
    const BEN_THERE = { ...BEN, sharing: true, position: { ...HERE, accuracyM: 9, at: '2026-12-24T04:59:00Z' } }
    const asks = {
      trip: (t: ReturnType<typeof setup>) => t.trip.refresh(),
      putPosition: async (t: ReturnType<typeof setup>) => t.fix(),
      sharePlan: (t: ReturnType<typeof setup>) => t.trip.sharePlan('x', DAY),
    }
    for (const ask of Object.keys(asks) as (keyof typeof asks)[]) {
      for (const slept of [false, true]) {
        const t = await onTheMap({ trip: { ...ONE_DAY, members: [makeMember(), BEN_THERE] } })
        await almostOver(t)
        const slow = later<TripAnswer>()
        // How it was ten seconds before the end.
        const before = { ...t.answer(), tripToken: 'pass-longer' }
        if (ask === 'putPosition') await t.trip.stopSharing()
        t.api[ask].mockReturnValueOnce(slow.promise)
        if (ask === 'putPosition') await t.trip.startSharing()
        void asks[ask](t)
        await settle()
        if (slept) t.trip.offScreen()
        await t.until('2026-12-24T05:00:10Z')
        if (slept) await t.trip.backOnScreen()
        expect([ask, slept, t.trip.over.value]).toEqual([ask, slept, true])
        // Nobody else gets through, so there is nothing that could put it right again.
        t.api.trip.mockImplementation(offline)
        slow.resolve(before)
        await settle()
        expect([ask, slept, t.trip.over.value, t.trip.pins.value, t.watching(), t.trip.isOnMap.value]).toEqual([ask, slept, true, [], 0, false])
        // Past midnight, by the clock of the server and not of that answer.
        expect([ask, slept, t.trip.lastDaysWith(null).first]).toEqual([ask, slept, '2026-12-24'])
        // The new pass in it is the only word of it there is.
        expect(t.passes.get(CODE)).toBe('pass-longer')
      }
    }
  })

  it('anAnswerFromBeforeTheSleepIsNotHowThingsAre', async () => {
    // A trip opened from the Menu, and the device goes to sleep before it is there.
    const t = setup({ trip: guestTrip(ONE_DAY) })
    t.passes.set(CODE, 'pass-guest')
    const slow = later<TripAnswer>()
    t.api.trip.mockReturnValueOnce(slow.promise)
    const before = t.answer()
    const opening = t.trip.open(CODE)
    t.trip.offScreen()
    t.pass(24 * 3_600_000)
    await t.trip.backOnScreen()
    slow.resolve(before)
    await opening
    await settle()
    expect([t.trip.trip.value?.code, t.trip.over.value]).toEqual([CODE, true])
    expect(t.api.memberRoute).not.toHaveBeenCalled()
  })

  it('theEndIsSaidOnce', async () => {
    const t = await onTheMap({ trip: ONE_DAY })
    // The moment itself, a position that is refused, a way that is, and the look at the trip: all of them say so.
    const slow = later<void>()
    t.api.putPosition.mockImplementationOnce(() => slow.promise.then(tripOver))
    const asked = t.api.trip.getMockImplementation()!
    t.api.trip.mockImplementationOnce(async (...of) => {
      await slow.promise
      return asked(...of)
    })
    t.fix()
    await t.tick()
    await t.until(ONE_DAY.endsAt)
    slow.resolve()
    await settle()
    t.trip.offScreen()
    await t.trip.backOnScreen()
    for (let i = 0; i < 3; i++) await t.tick()
    expect(t.texts()).toEqual([OFF_THE_MAP])
  })

  it('leavingATripThatIsOverPromisesNothing', async () => {
    const t = await guest({ trip: ONE_DAY })
    await t.until(ONE_DAY.endsAt)
    await t.trip.leave()
    expect([t.told.at(-1), t.told.at(-1)?.action]).toMatchObject([{ text: 'You left the trip.' }, undefined])
    expect([t.trip.left.value, t.left(), t.last(), t.passes.size, t.trip.trip.value]).toEqual([null, null, null, 0, null])
  })

  it('aTripThatIsOverCanGoOn', async () => {
    const can = async (options: Options, at: string) => {
      const t = options.trip?.youAreHost === false ? await guest(options) : await hosting(options)
      await t.until(at)
      return t.trip.canGoOn.value
    }
    expect(await can({ trip: ONE_DAY }, '2026-12-24T04:59:00Z')).toBe(false)
    expect(await can({ trip: ONE_DAY }, ONE_DAY.endsAt)).toBe(true)
    expect(await can({ trip: ONE_DAY }, '2026-12-31T05:00:00Z')).toBe(true)
    expect(await can({ trip: ONE_DAY }, '2026-12-31T05:00:01Z')).toBe(false)
    // Only its host has a say in that, and one without a last day has none to move.
    expect(await can({ trip: guestTrip(ONE_DAY) }, ONE_DAY.endsAt)).toBe(false)
    expect(await can({}, '2027-01-22T17:40:00Z')).toBe(false)
  })

  it('theNextDayIsPlannedForTheNextDay', async () => {
    const t = await hosting({ trip: { ...DAYS, sharedPlan: { ...PLAN, plan: { ...DAY, timeZone: LISBON_ZONE } } } })
    // The evening of the 23rd, and past midnight: the 24th, at ten.
    for (const at of ['2026-12-23T21:00:00Z', '2026-12-24T01:00:00Z']) {
      await t.until(at)
      expect(t.trip.nextWhen.value).toEqual({ kind: 'at', local: '2026-12-24T10:00' })
    }
    // It has passed there, though not yet on this device.
    await t.until('2026-12-24T10:30:00Z')
    await t.tick()
    expect(t.trip.nextWhen.value).toEqual({ kind: 'now' })
  })

  it('theTimesThereAreExplained', async () => {
    const t = await guest({ trip: DAYS })
    // The day goes by the clock of New York, where this device is, whatever the trip's is.
    expect(t.trip.clockThere.value).toBeNull()
    t.server.trip.sharedPlan = { ...PLAN, setAt: '2026-12-23T18:31:00Z', plan: { ...DAY, timeZone: LISBON_ZONE } }
    await t.tick()
    expect(t.trip.clockThere.value).toBe('6:30\u00a0PM')
    // Another zone with the same clock is nothing to explain.
    const madeira = await guest({ trip: { ...DAYS, sharedPlan: null }, zone: 'Atlantic/Madeira' })
    expect(madeira.trip.clockThere.value).toBeNull()
    // Nobody knows the clock there: then nothing is claimed.
    expect((await guest({ trip: { sharedPlan: { ...PLAN, plan: { ...DAY, timeZone: null } } }, zone: 'Asia/Tokyo' })).trip.clockThere.value).toBeNull()
  })

  it('aTripGoesOnBetweenTwoDays', async () => {
    const t = await guest({ trip: { ...DAYS, sharedPlan: { ...PLAN, plan: { ...DAY, timeZone: LISBON_ZONE } } } })
    t.trip.leaveView()
    await t.until('2026-12-24T10:00:00Z')
    await t.tick()
    // Also for somebody who is not on the map.
    expect(t.trip.running.value?.code).toBe(CODE)
    await t.trip.startSharing()
    t.fix()
    await t.tick()
    expect([t.trip.over.value, t.trip.dayDone.value, t.trip.awaitsNextDay.value, t.trip.running.value?.code, t.trip.switchState.value]).toEqual([false, true, true, CODE, 'on'])
    expect(t.last()).toEqual({ code: CODE, name: 'SoHo, Dec 23', endsAt: DAYS.endsAt })
    // The next day arrives by itself, on any page.
    t.server.trip.sharedPlan = { ...PLAN, setAt: '2026-12-24T09:59:00Z', plan: { ...DAY, date: '2026-12-24', timeZone: LISBON_ZONE } }
    await t.tick()
    expect([t.trip.awaitsNextDay.value, t.trip.card.value?.number, t.texts()]).toEqual([false, 1, ['Ana added a new day.']])
  })

  it('theLastDayAsksForNoNextDay', async () => {
    const t = await guest({ trip: { ...ONE_DAY } })
    await t.until('2026-12-23T22:00:00Z') // after the last stop, before midnight
    await t.tick()
    expect([t.trip.over.value, t.trip.dayDone.value, t.trip.awaitsNextDay.value]).toEqual([false, true, false])
  })

  it('aNightOutOnTheLastDayCounts', async () => {
    const night: TripPlan = { ...DAY, startTime: '22:30', stops: [{ ...DAY.stops[0]!, arrive: '23:00', depart: '01:30' }] }
    const t = await guest({ trip: { ...ONE_DAY, endsAt: '2026-12-24T06:30:00Z', sharedPlan: { ...PLAN, plan: night } } })
    await t.trip.startSharing()
    await t.until('2026-12-24T05:30:00Z') // half past midnight
    t.fix()
    await settle()
    await t.tick()
    expect([t.trip.over.value, t.trip.card.value?.number, t.trip.switchState.value]).toEqual([false, 1, 'on'])
    await t.until('2026-12-24T06:30:00Z')
    expect([t.trip.over.value, t.watching()]).toEqual([true, 0])
  })

  it('aLaterDayMovesTheLastDay', async () => {
    const t = await guest({ trip: DAYS })
    t.server.trip.sharedPlan = { ...PLAN, setAt: '2026-12-23T18:31:00Z', plan: { ...DAY, date: '2026-12-30' } }
    Object.assign(t.server.trip, { lastDay: '2026-12-30', endsAt: '2026-12-31T00:00:00Z' })
    await t.tick()
    // The host moves it, and the day stays as it is.
    Object.assign(t.server.trip, { lastDay: '2026-12-31', endsAt: '2027-01-01T00:00:00Z' })
    await t.tick()
    // Another plan for the same day is no new day.
    t.server.trip.sharedPlan = { ...t.server.trip.sharedPlan!, setAt: '2026-12-23T18:32:00Z' }
    await t.tick()
    expect(t.texts()).toEqual(['Ana added a new day. The last day is now Wed, Dec 30.', 'The last day is now Thu, Dec 31.', 'Ana changed the day.'])
    // It is over by the new end, not by the one before.
    await t.until(DAYS.endsAt)
    expect(t.trip.over.value).toBe(false)
    await t.until('2027-01-01T00:00:00Z')
    expect(t.trip.over.value).toBe(true)
  })

  it('whoever moves the last day reads the same', async () => {
    const t = await hosting({ trip: DAYS })
    t.api.sharePlan.mockImplementationOnce(async (_code, _pass, title, plan) => {
      Object.assign(t.server.trip, { lastDay: '2026-12-30', sharedPlan: { title, setBy: 'Ana', setAt: '2026-12-23T18:31:00Z', plan } })
      return { trip: structuredClone(t.server.trip) }
    })
    await t.trip.sharePlan('x', { ...DAY, date: '2026-12-30' })
    expect(await t.trip.changeLastDay('2026-12-31')).toBe(true)
    expect(t.api.changeLastDay).toHaveBeenCalledWith(CODE, 'pass-host', '2026-12-31', LISBON_ZONE)
    expect(t.texts()).toEqual(['The group sees this day now. The last day is now Wed, Dec 30.', 'The last day is now Thu, Dec 31.'])
  })

  it('nobodyIsPutBackOnTheMap', async () => {
    const t = await onTheMap({ trip: ONE_DAY })
    await t.until(ONE_DAY.endsAt)
    t.api.putPosition.mockClear()
    await t.trip.open(CODE)
    Object.assign(t.server.trip, { lastDay: '2026-12-24', endsAt: '2026-12-25T05:00:00Z' })
    t.fix()
    await t.tick()
    expect([t.trip.over.value, t.trip.running.value?.code, t.trip.switchState.value, t.watching()]).toEqual([false, CODE, 'off', 0])
    await t.tick()
    expect(t.api.putPosition).not.toHaveBeenCalled()
    // By hand it goes on again.
    await t.trip.startSharing()
    t.fix()
    await settle()
    expect(t.trip.switchState.value).toBe('on')

    // Over and made longer while this page had no signal: the server has taken everyone off since.
    const unheard = await onTheMap({ trip: DAYS })
    unheard.server.place(null)
    await unheard.trip.refresh()
    expect([unheard.trip.switchState.value, unheard.watching()]).toEqual(['off', 0])

    // Made longer in the last seconds, and this page had not heard: it is off, so the position goes as well.
    const late = await onTheMap({ trip: ONE_DAY })
    await almostOver(late)
    late.server.trip.endsAt = '2026-12-25T05:00:00Z'
    await late.until(ONE_DAY.endsAt)
    expect([late.trip.over.value, late.trip.switchState.value, late.server.yours(), late.texts()]).toEqual([false, 'off', null, []])
  })

  it('thePhonesOwnClockZoneDoesNotMatter', async () => {
    const t = await guest({ trip: DAYS, zone: 'Asia/Tokyo' })
    await t.trip.startSharing()
    await t.until('2026-12-28T20:00:00Z') // the 29th in Tokyo, the 28th in Lisbon
    expect([t.trip.over.value, t.watching()]).toEqual([false, 1])
    await t.until(DAYS.endsAt)
    expect([t.trip.over.value, t.watching()]).toEqual([true, 0])

    // "Today" is asked at the place, too; and where it is not known, on this device.
    const evening = setup({ zone: 'Asia/Tokyo' })
    expect(evening.trip.lastDaysWith(null, LISBON_ZONE)).toEqual({ first: '2026-12-23', until: '2027-12-23' })
    expect(evening.trip.lastDaysWith(null).first).toBe('2026-12-24')
    await evening.trip.createAround('x', 'x', { ...DAY, date: '2026-12-26', timeZone: null })
    expect(evening.api.createTrip).toHaveBeenCalledWith('x', '2026-12-26', 'Asia/Tokyo')
  })

  it('aWrongPhoneClockChangesNothing', async () => {
    for (const hours of [5, -5]) {
      const t = setup({ trip: { ...guestTrip(), ...ONE_DAY } })
      t.setClockWrong(hours * 3_600_000)
      await t.trip.open(CODE)
      await t.trip.join(CODE, 'Ben')
      await t.trip.startSharing()
      t.fix()
      await settle()
      expect([t.trip.card.value?.number, t.trip.switchState.value]).toEqual([2, 'on'])
      await t.until('2026-12-24T04:59:59Z')
      expect([t.trip.over.value, t.watching()]).toEqual([false, 1])
      await t.until(ONE_DAY.endsAt)
      expect([t.trip.over.value, t.watching()]).toEqual([true, 0])
    }
  })

  it('aTripWithoutALastDay', async () => {
    const t = await guest()
    t.trip.leaveView()
    await t.tick()
    expect(t.trip.running.value?.code).toBe(CODE)
    // The strip goes with its day, but the trip is not over, and its page still opens.
    await t.until('2026-12-24T06:00:00Z')
    await t.tick()
    expect([t.trip.running.value, t.trip.over.value, t.trip.awaitsNextDay.value]).toEqual([null, false, false])
    // Thirty days are longer than a browser can wait in one go.
    await t.until('2027-01-20T00:00:00Z')
    expect([t.trip.over.value, t.waitsForTheEnd()]).toEqual([false, 1])
    await t.until('2027-01-22T17:40:00Z')
    expect(t.trip.over.value).toBe(true)

    // The host can give it one. Its clock is not known yet: then this device's.
    const host = await hosting({ zone: LISBON_ZONE })
    await host.trip.changeLastDay('2026-12-25')
    expect(host.api.changeLastDay).toHaveBeenCalledWith(CODE, 'pass-host', '2026-12-25', LISBON_ZONE)
  })

  it('aNewPassIsKeptWhenTheTripLivesLonger', async () => {
    const t = await guest({ trip: DAYS })
    t.api.trip.mockImplementationOnce(async () => ({ trip: structuredClone(t.server.trip), tripToken: 'pass-longer' }))
    await t.tick()
    expect(t.passes.get(CODE)).toBe('pass-longer')
    // It is the one that is sent from now on, and what was asked with the old one still counts.
    const slow = later<TripAnswer>()
    t.api.trip.mockReturnValueOnce(slow.promise)
    const asked = t.trip.refresh()
    expect(t.api.trip).toHaveBeenLastCalledWith(CODE, 'pass-longer')
    await t.trip.startSharing()
    t.api.putPosition.mockImplementationOnce(async (_code, _pass, position) => {
      t.server.place(position)
      return { trip: structuredClone(t.server.trip), tripToken: 'pass-longest' }
    })
    t.fix()
    await settle()
    expect([t.passes.get(CODE), t.trip.switchState.value]).toEqual(['pass-longest', 'on'])
    // An answer that is out of date brings no old picture, but its pass is the only word of it there is.
    slow.resolve({ trip: makeTrip(), tripToken: 'pass-last' })
    await asked
    expect([t.passes.get(CODE), t.trip.switchState.value]).toEqual(['pass-last', 'on'])
    await t.trip.stopSharing()
    expect(t.api.stopSharing).toHaveBeenCalledWith(CODE, 'pass-last')
    // The one that comes when a trip is opened, too.
    const again = setup({ trip: guestTrip() })
    again.passes.set(CODE, 'pass-guest')
    again.api.trip.mockImplementationOnce(async () => ({ trip: structuredClone(again.server.trip), tripToken: 'pass-new' }))
    await again.trip.open(CODE)
    expect(again.passes.get(CODE)).toBe('pass-new')
  })

  it('theStripSaysWhoSeesMe', async () => {
    const t = await hosting({ trip: DAYS })
    const seen: boolean[] = []
    const note = () => void seen.push(t.trip.isOnMap.value)
    note()
    await t.trip.startSharing()
    note() // still looking for them
    t.fix()
    await settle()
    note()
    t.server.goQuiet()
    await t.trip.refresh()
    note() // no signal: they are on it again with the next one
    t.fix()
    await settle()
    t.api.stopSharing.mockImplementationOnce(offline)
    await t.trip.stopSharing()
    note() // it did not get through: they are still on it
    await t.tick()
    note()
    expect(seen).toEqual([false, false, true, true, true, false])
  })

  it('a trip that was over and is deleted has ended; only one that was going on was ended by its host', async () => {
    for (const viewing of [true, false]) {
      const t = await hosting({ trip: ONE_DAY })
      await t.until(ONE_DAY.endsAt)
      t.trip.viewing.value = viewing
      t.api.trip.mockImplementation(ended)
      await t.trip.refresh()
      expect([t.texts(), t.trip.endedByHost.value]).toEqual([['This trip has ended.'], false])
      const goingOn = await hosting({ trip: ONE_DAY })
      goingOn.trip.viewing.value = viewing
      goingOn.api.trip.mockImplementation(ended)
      await goingOn.trip.refresh()
      expect([goingOn.texts(), goingOn.trip.endedByHost.value]).toEqual([['The host ended this trip.'], true])
    }
  })
})

describe('somebody far away', () => {
  it('reads how far, not how long, and Google Maps finds the way of travelling', async () => {
    const t = setup({ trip: guestTrip() })
    const way = { minutes: 14, distanceMeters: 5_568_000, encodedPolyline: null, estimated: false }
    const answer = (more: Partial<MemberRoute>) => async (): Promise<MemberRoute> => ({ stop: { index: 1, name: 'x', lat: 1, lng: 2, arrive: null, depart: null }, ...way, ...more })
    await t.trip.open(CODE)
    await t.trip.join(CODE, 'Ben')
    const read = async (more: Partial<MemberRoute>) => {
      t.api.memberRoute.mockImplementationOnce(answer(more))
      await t.trip.showStop(1)
      const card = t.trip.card.value!
      return [card.way, card.far, new URL(card.directions).searchParams.get('travelmode')]
    }
    expect(await read({ minutes: 180 })).toEqual(['3 h walk for you.', false, 'walking'])
    expect(await read({ minutes: 181 })).toEqual(["You're about 5,570 km away.", true, null])
    // No way was found: the time is a guess across the sea.
    expect(await read({ estimated: true, distanceMeters: 17_400 })).toEqual(["You're about 17 km away.", true, null])
  })
})

describe('the day of the group', () => {
  const NEXT: TripPlan = { ...DAY, date: '2026-12-25' }

  it('replacingADayThatGoesOnCanBeUndone', async () => {
    const t = await hosting({ trip: { ...ONE_DAY, sharedPlan: PLAN } })
    await t.trip.sharePlan('SoHo, Dec 25', NEXT)
    expect(t.texts()).toEqual(['The group sees Fri, Dec 25 now, instead of Wed, Dec 23. The last day is now Fri, Dec 25.'])
    expect(t.told[0]?.seconds).toBe(12)
    t.told[0]!.undo!()
    await settle()
    // The day that was there, and the end of the trip as it was: it must not go on because of a day that is gone.
    expect([t.server.trip.sharedPlan?.title, t.server.trip.sharedPlan?.plan, t.server.trip.lastDay]).toEqual([PLAN.title, DAY, DATE])
    expect(t.texts().at(-1)).toBe('The group sees Wed, Dec 23 again. The last day is now Wed, Dec 23.')

    // The trip goes on longer than that anyway: then its last day is left alone.
    const long = await hosting({ trip: { ...DAYS, sharedPlan: PLAN } })
    await long.trip.sharePlan('SoHo, Dec 25', NEXT)
    long.told[0]!.undo!()
    await settle()
    expect([long.server.trip.sharedPlan?.plan, long.api.changeLastDay.mock.calls, long.texts().at(-1)]).toEqual([DAY, [], 'The group sees Wed, Dec 23 again.'])

    // The same day changed, or one after a day that is over: nothing is lost, so there is nothing to undo.
    const same = await hosting({ trip: { ...DAYS, sharedPlan: PLAN } })
    await same.trip.sharePlan('SoHo, Dec 23', { ...DAY, stops: DAY.stops.slice(0, 1) })
    same.pass(10 * 3_600_000)
    await same.tick()
    await same.trip.sharePlan('SoHo, Dec 25', NEXT)
    expect(same.told).toEqual([expect.objectContaining({ text: 'The group sees this day now.' }), expect.objectContaining({ text: 'The group sees this day now.' })])
    expect(same.told.some((message) => message.undo)).toBe(false)
  })

  it('tryingAgainSendsTheSameDayToTheSameTrip', async () => {
    const PORTO = 'AAAA2222'
    const t = await hosting({ trip: { ...DAYS, sharedPlan: null }, others: [makeTrip({ code: PORTO, name: 'Porto' })] })
    t.passes.set(PORTO, 'pass-2')
    t.api.sharePlan.mockImplementationOnce(offline)
    expect(await t.trip.sharePlan('SoHo, Dec 25', NEXT)).toBe(false)
    await t.trip.retry()
    expect(t.api.sharePlan.mock.calls.map(([code, , title, plan]) => [code, title, plan.date])).toEqual([[CODE, 'SoHo, Dec 25', '2026-12-25'], [CODE, 'SoHo, Dec 25', '2026-12-25']])

    // Another trip is opened: there is nothing left to try again, in that one least of all.
    t.api.sharePlan.mockImplementationOnce(offline)
    await t.trip.sharePlan('SoHo, Dec 25', NEXT)
    expect(t.trip.canRetry.value).toBe(true)
    await t.trip.open(PORTO)
    expect([t.trip.error.value, t.trip.canRetry.value]).toEqual([null, false])
    await t.trip.retry()
    expect([t.api.sharePlan.mock.calls.length, t.server.find(PORTO).sharedPlan]).toEqual([3, null])

    // Taken back after another trip was opened, it is still the first one that gets its day back.
    const undone = await hosting({ trip: { ...ONE_DAY, sharedPlan: PLAN }, others: [makeTrip({ code: PORTO, name: 'Porto' })] })
    undone.passes.set(PORTO, 'pass-2')
    await undone.trip.sharePlan('SoHo, Dec 25', NEXT)
    await undone.trip.open(PORTO)
    undone.told[0]!.undo!()
    await settle()
    expect([undone.server.trip.sharedPlan?.plan, undone.server.trip.lastDay, undone.server.find(PORTO).sharedPlan, undone.trip.trip.value?.code]).toEqual([DAY, DATE, null, PORTO])
  })

  it('lookingAtAStopDoesNotUndoTheEndOfTheDay', async () => {
    const t = await hosting({ trip: { ...DAYS, sharedPlan: PLAN } })
    t.pass(10 * 3_600_000)
    await t.tick()
    expect([t.trip.dayDone.value, t.trip.awaitsNextDay.value, t.trip.card.value]).toEqual([true, true, null])
    await t.trip.showStop(0)
    expect([t.trip.dayDone.value, t.trip.awaitsNextDay.value, t.trip.card.value?.number]).toEqual([true, true, 1])
  })

  it('nobodyStaysOnTheMapWithoutASignal', async () => {
    const t = await onTheMap({ trip: { ...DAYS, members: [makeMember(), { ...BEN, sharing: true, position: { ...HERE, accuracyM: 9, at: '2026-12-23T18:30:00Z' } }] } })
    const answers = t.api.trip.getMockImplementation()!
    for (const ask of ['trip', 'putPosition'] as const) t.api[ask].mockImplementation(offline)
    await t.tick(4 * 60_000)
    expect([t.trip.pins.value.length, t.trip.members.value.every((m) => m.position !== null)]).toEqual([2, true])
    await t.tick(61_000)
    expect([t.trip.pins.value, t.trip.members.value.map((m) => m.position), t.trip.switchState.value]).toEqual([[], [null, null], 'paused'])
    // Also when nobody looked meanwhile, and before the first answer.
    t.api.trip.mockImplementation(answers)
    await t.tick()
    expect(t.trip.pins.value).toHaveLength(2)
    t.trip.offScreen()
    t.pass(6 * 60_000)
    const slow = later<void>()
    t.api.trip.mockImplementationOnce(async (code) => {
      await slow.promise
      return t.answer(code)
    })
    const back = t.trip.backOnScreen()
    expect(t.trip.pins.value).toEqual([])
    slow.resolve()
    await back
    expect(t.trip.pins.value).toHaveLength(2)
  })
})

describe('two trips, one after the other', () => {
  const PORTO = 'AAAA2222'
  /** On the map of the first trip, and in a second one. */
  const inTwo = async (options: Options = {}) => {
    const t = await onTheMap({ others: [makeTrip({ code: PORTO, name: 'Porto', members: [makeMember(), BEN] })], ...options })
    t.passes.set(PORTO, 'pass-2')
    return t
  }

  it('anotherTripTakesMeOffTheFirstMap', async () => {
    const go = {
      open: (t: ReturnType<typeof setup>) => t.trip.open(PORTO),
      join: (t: ReturnType<typeof setup>) => t.trip.join(PORTO, 'Ana'),
      start: (t: ReturnType<typeof setup>) => {
        t.api.createTrip.mockImplementationOnce(async () => ({ ...t.answer(PORTO), tripToken: 'pass-2' }))
        return t.trip.create('Porto')
      },
    }
    for (const how of Object.keys(go) as (keyof typeof go)[]) {
      const t = await inTwo()
      // One more position is on its way: it would put them back if it came after the stop.
      const slow = later<void>()
      const { putPosition } = t.api
      const put = putPosition.getMockImplementation()!
      putPosition.mockImplementationOnce(async (...sent) => {
        await slow.promise
        return put(...sent)
      })
      await t.tick()
      await go[how](t)
      await settle()
      expect([how, t.trip.trip.value?.code, t.trip.switchState.value, t.api.stopSharing.mock.calls.length]).toEqual([how, PORTO, 'off', 0])
      slow.resolve()
      await settle()
      expect([how, t.api.stopSharing.mock.calls, t.server.yours()]).toEqual([how, [[CODE, 'pass-host']], null])
      // The answer about the first trip is not shown in the second, and that is all there is to do.
      await t.tick()
      expect([how, t.trip.trip.value?.code, t.trip.switchState.value, t.api.stopSharing.mock.calls.length]).toEqual([how, PORTO, 'off', 1])
    }

    // Not shared from this page, but the server still has them on the map.
    const old = await hosting({ others: [makeTrip({ code: PORTO, name: 'Porto' })] })
    old.passes.set(PORTO, 'pass-2')
    old.server.place(FIX)
    await old.trip.refresh()
    await old.trip.open(PORTO)
    await settle()
    expect([old.api.stopSharing.mock.calls, old.server.yours()]).toEqual([[[CODE, 'pass-host']], null])

    // The first trip is only remembered from before a reload: nobody here knows, so it is told to.
    const reloaded = setup({ others: [makeTrip({ code: PORTO, name: 'Porto' })] })
    reloaded.server.place(FIX)
    reloaded.passes.set(CODE, 'pass-host').set(PORTO, 'pass-2')
    reloaded.deps.openTrips.write([{ code: CODE, name: 'SoHo, Dec 23', endsAt: '2027-01-22T17:40:00Z' }])
    await Promise.all([reloaded.trip.open(PORTO), reloaded.trip.restore()])
    await settle()
    expect([reloaded.api.stopSharing.mock.calls, reloaded.server.yours()]).toEqual([[[CODE, 'pass-host']], null])

    // Nobody saw them there: nothing to undo.
    const quiet = await hosting({ others: [makeTrip({ code: PORTO, name: 'Porto' })] })
    quiet.passes.set(PORTO, 'pass-2')
    await quiet.trip.open(PORTO)
    await settle()
    expect(quiet.api.stopSharing).not.toHaveBeenCalled()
  })

  it('goingToAnotherTripIsSaid', async () => {
    const SAID = "You're off the map of SoHo, Dec 23."
    const t = await inTwo()
    // Once it is true, and once.
    t.api.stopSharing.mockImplementationOnce(offline)
    await t.trip.open(PORTO)
    await settle()
    expect(t.texts()).toEqual([])
    for (let i = 0; i < 3; i++) await t.tick()
    expect(t.texts()).toEqual([SAID])

    // Nobody saw them there, or signing out: nothing to say.
    const quiet = await hosting({ others: [makeTrip({ code: PORTO, name: 'Porto' })] })
    quiet.passes.set(PORTO, 'pass-2')
    await quiet.trip.open(PORTO)
    await settle()
    expect(quiet.texts()).toEqual([])
    const out = await inTwo()
    await out.trip.signOut()
    await settle()
    expect(out.texts()).not.toContain(SAID)
  })

  it('aTripThatIsOverDoesNotHideOneThatGoesOn', async () => {
    // A guest without an account, on the map of a trip of several days, taps last month's invite.
    const over = makeTrip({ ...ONE_DAY, code: PORTO, name: 'Porto', youAreHost: false, endsAt: '2026-11-20T00:00:00Z', lastDay: '2026-11-19', members: [makeMember({ isYou: false }), { ...BEN, isYou: true }] })
    const t = await guest({ trip: DAYS, others: [over] })
    t.passes.set(PORTO, 'pass-2')
    await t.trip.startSharing()
    t.fix()
    await settle()
    await t.trip.open(PORTO)
    await settle()
    expect(t.texts()).toEqual(["You're off the map of SoHo, Dec 23."])
    // The strip and the Menu still lead to the one that goes on.
    expect(t.trip.running.value).toEqual({ code: CODE, name: 'SoHo, Dec 23' })
    expect([t.trip.trips.value.map((one) => one.code), t.trip.alsoIn.value.map((one) => one.code)]).toEqual([[PORTO], [CODE]])
    // Nobody is asked about it every five seconds, and the one that is over is not asked about either.
    t.trip.leaveView()
    const asked = t.api.trip.mock.calls.length
    await t.tick()
    expect(t.api.trip).toHaveBeenCalledTimes(asked)
    // After a reload that is the one that is found again.
    const reloaded = setup({ trip: t.server.trip, others: [over] })
    for (const [code, pass] of t.passes) reloaded.passes.set(code, pass)
    reloaded.deps.openTrips.write(t.known())
    await reloaded.trip.restore()
    await settle()
    expect([reloaded.trip.trip.value?.code, reloaded.trip.running.value?.code]).toEqual([CODE, CODE])

    // Two that go on: the newer one is the strip's, and the Menu has both. Left, it is no longer named.
    const two = await guest({ trip: DAYS, others: [makeTrip({ ...DAYS, code: PORTO, name: 'Porto', youAreHost: false, members: over.members })] })
    await two.trip.join(PORTO, 'Ben')
    await settle()
    expect([two.trip.running.value?.name, two.trip.alsoIn.value.map((one) => one.name)]).toEqual(['Porto', ['SoHo, Dec 23']])
    await two.trip.leave()
    expect([two.trip.running.value?.name, two.trip.alsoIn.value.map((one) => one.name), two.known().length]).toEqual(['SoHo, Dec 23', ['SoHo, Dec 23'], 1])
    // The day after its last one it is not named any more.
    two.pass(8 * 24 * 3_600_000)
    await two.trip.backOnScreen()
    expect([two.trip.running.value, two.trip.alsoIn.value]).toEqual([null, []])
  })

  it('anInviteShowsAlsoInAnotherTrip', async () => {
    const t = await onTheMap({ others: [makeTrip({ code: PORTO, name: 'Porto' })] })
    await t.trip.open(PORTO)
    expect([t.trip.joining.value, t.trip.dead.value, t.trip.switchState.value]).toEqual([PORTO, false, 'on'])
    expect(t.api.stopSharing).not.toHaveBeenCalled()
  })

  it('aFailedSwitchOffIsTriedAgainFromAnotherTrip', async () => {
    // Before going on to the other trip, or because of it.
    for (const pressed of [true, false]) {
      const t = await inTwo()
      t.api.stopSharing.mockImplementation(offline)
      if (pressed) await t.trip.stopSharing()
      await t.trip.open(PORTO)
      await settle()
      // "I couldn't take you off" is about the other trip.
      expect([t.trip.switchState.value, t.trip.isOnMap.value, t.trip.switching.value]).toEqual(['off', false, false])
      await t.tick()
      expect(t.server.yours()).not.toBeNull()
      // They can go on the map of this one meanwhile.
      await t.trip.startSharing()
      t.fix()
      await settle()
      expect(t.trip.switchState.value).toBe('on')
      t.api.stopSharing.mockImplementation(async (code) => {
        t.server.place(null, t.server.find(code))
        return t.answer(code)
      })
      await t.tick()
      expect([t.server.yours(), t.trip.switchState.value]).toEqual([null, 'on'])
      expect(new Set(t.api.stopSharing.mock.calls.map(([code, pass]) => `${code} ${pass}`))).toEqual(new Set([`${CODE} pass-host`]))
      const tried = t.api.stopSharing.mock.calls.length
      await t.tick()
      expect(t.api.stopSharing).toHaveBeenCalledTimes(tried)
    }

    // That trip is gone, or they are no longer in it: nobody sees them there, and it is not tried again.
    for (const answer of [ended, gone]) {
      const t = await inTwo()
      t.api.stopSharing.mockImplementation(answer)
      await t.trip.open(PORTO)
      for (let i = 0; i < 3; i++) await t.tick()
      expect(t.api.stopSharing).toHaveBeenCalledTimes(1)
      expect([t.trip.trip.value?.code, t.texts(), t.trip.error.value]).toEqual([PORTO, ["You're off the map of SoHo, Dec 23."], null])
    }

    // Back in the first one before it worked: its switch says so, and that it is tried again.
    const back = await inTwo()
    back.api.stopSharing.mockImplementationOnce(offline)
    await back.trip.open(PORTO)
    await settle()
    await back.trip.open(CODE)
    expect(back.trip.switchState.value).toBe('stuck')
    await back.tick()
    expect([back.trip.switchState.value, back.server.yours()]).toEqual(['off', null])
  })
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

  it('theAccountIsLoadedWhenOdysseyComesBack', async () => {
    const t = setup({ signedIn: true, mine: [makeTrip()] })
    t.api.me.mockImplementationOnce(offline)
    await t.trip.restore()
    // Nobody knows whose sign-in it is, but there is one: to be used, and to be signed out of.
    expect([t.trip.account.value, t.trip.isSignedIn.value]).toEqual([null, true])
    t.trip.offScreen()
    await t.trip.backOnScreen()
    expect([t.trip.account.value, t.trip.trips.value.map((trip) => trip.code)]).toEqual([ANA, [CODE]])
    t.trip.signOut()
    expect(t.trip.isSignedIn.value).toBe(false)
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
  it('signingOutTakesTheLastPositionOffTheMap', async () => {
    // The page was loaded again without a signal: the trip is known by name only, and its page was not opened.
    const t = setup({ signedIn: true })
    t.server.place(FIX)
    t.passes.set(CODE, 'pass-host')
    t.deps.openTrips.write([{ code: CODE, name: 'SoHo, Dec 23' }])
    t.api.trip.mockImplementation(offline)
    await t.trip.restore()
    expect([t.trip.trip.value, t.trip.running.value?.code]).toEqual([null, CODE])
    t.trip.signOut()
    await settle()
    expect(t.api.stopSharing).toHaveBeenCalledWith(CODE, 'pass-host')
    expect(t.server.yours()).toBeNull()
    expect([t.passes.size, t.last()]).toEqual([0, null])
  })

  it('signingOutStopsEveryTrip', async () => {
    const PORTO = makeTrip({ code: 'AAAA2222', name: 'Porto' })
    const t = setup({ signedIn: true, others: [PORTO] })
    // Neither switch is on here, and yet the others may see where this device was last.
    await t.trip.create('SoHo, Dec 23')
    t.passes.set('AAAA2222', 'pass-2')
    t.server.place(FIX)
    t.server.place(FIX, PORTO)
    t.api.stopSharing.mockImplementationOnce(offline)
    t.trip.signOut()
    await settle()
    expect(t.api.stopSharing.mock.calls).toEqual([[CODE, 'pass-host'], ['AAAA2222', 'pass-2']])
    expect(t.passes.size).toBe(0)
    // What did not get through is tried until it does.
    await t.tick()
    expect([t.server.yours(), t.server.yours(PORTO), t.api.stopSharing.mock.calls.length]).toEqual([null, null, 3])
    await t.tick()
    expect([t.api.stopSharing.mock.calls.length, t.passes.size, t.trip.trip.value]).toEqual([3, 0, null])
  })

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
    // Joined before signing in: only the pass says that this is the same person.
    t.passes.set('AAAA2222', 'pass-old')
    await t.trip.deleteAccount()
    expect(t.api.deleteAccount.mock.calls).toEqual([[['pass-host', 'pass-old'], undefined]])
    // The server does all of it in one step. There is nothing left to leave.
    expect([t.api.leaveTrip, t.api.stopSharing].flatMap((call) => call.mock.calls)).toEqual([])
    expect([t.trip.account.value, t.trip.trip.value, t.passes.size, t.last(), t.trip.running.value, t.timers.size, t.texts()]).toEqual([null, null, 0, null, null, 0, []])
    expect(t.deps.forgetDay).toHaveBeenCalledTimes(1)
  })

  it('aLostAnswerToTheDeletionIsADeletion', async () => {
    const t = await signedInHost()
    t.api.deleteAccount.mockImplementationOnce(offline)
    await t.trip.deleteAccount()
    // It got through, and nobody here knows. The next try is told that there is no such account.
    expect([t.trip.account.value, t.trip.error.value]).toEqual([ANA, 'You seem to be offline.'])
    t.api.deleteAccount.mockImplementationOnce(fails('sign_in_required', 401))
    await t.trip.retry()
    expect([t.trip.account.value, t.trip.isSignedIn.value, t.trip.trip.value, t.passes.size, t.last(), t.trip.error.value]).toEqual([null, false, null, 0, null, null])
    expect(t.deps.forgetDay).toHaveBeenCalledTimes(1)
  })

  it('aFailedDeletionKeepsEverything', async () => {
    const runOut = (t: Awaited<ReturnType<typeof signedInHost>>) => async (): Promise<never> => {
      t.api.isSignedIn = false // the client lets go of it by itself
      return fails('token_expired', 401)()
    }
    const cases = [
      [() => offline, 'You seem to be offline.'],
      [() => fails('server_error', 500), 'Something went wrong on our side. Try again in a moment.'],
      // The same words from the server with nobody signed in say nothing about an account.
      [(t: Awaited<ReturnType<typeof signedInHost>>) => {
        t.api.isSignedIn = false
        return fails('sign_in_required', 401)
      }, 'Sign in to start a group trip.'],
      [runOut, 'Your sign-in has run out. Sign in again, then try once more.'],
    ] as const
    for (const [answer, words] of cases) {
      const t = await signedInHost()
      t.api.deleteAccount.mockImplementationOnce(answer(t))
      await t.trip.deleteAccount()
      expect(t.trip.error.value).toBe(words)
      expect([t.trip.trip.value?.code, t.passes.size, t.last()?.code]).toEqual([CODE, 2, CODE])
      expect(t.deps.forgetDay).not.toHaveBeenCalled()
    }
  })
})

describe('reports, blocks and removals', () => {
  const reported = (reasons: string[]): Partial<Trip> => ({ members: [makeMember(), { ...BEN, reports: reasons }] })

  it('theOrganizerIsToldWhatAndNotByWhom: each report once, a new reason again', async () => {
    const t = await hosting()
    t.server.trip.members = reported(['offensive']).members!
    await t.tick()
    await t.tick()
    expect(t.texts().filter((text) => text.includes('reported'))).toEqual(['Somebody reported Ben.'])
    t.server.trip.members = reported(['offensive', 'unkind']).members!
    await t.tick()
    expect(t.texts().filter((text) => text.includes('reported'))).toHaveLength(2)
  })

  it('nobody else is told, whatever an answer says', async () => {
    const t = await guest()
    t.server.trip.members = t.server.trip.members.map((m) => ({ ...m, reports: ['unkind'] }))
    await t.tick()
    expect(t.texts().some((text) => text.includes('reported'))).toBe(false)
  })

  it('whoWasRemovedIsToldSo, and is off the map at once', async () => {
    const t = await onTheMap()
    t.trip.leaveView()
    t.api.trip.mockImplementation(fails('not_a_member', 404))
    t.api.putPosition.mockImplementation(fails('not_a_member', 404))
    await t.tick()
    expect([t.trip.trip.value, t.watching(), t.passes.size, t.texts().at(-1)]).toEqual([null, 0, 0, "You're not in the group trip any more."])
    expect(t.trip.removed.value).toBe(true)
  })

  it('a report that did not get there can be sent again', async () => {
    const t = await guest()
    const report = vi.fn(offline as () => Promise<TripAnswer>)
    Object.assign(t.api, { report })
    const ana = t.trip.host.value!
    expect(await t.trip.report(ana, 'unkind')).toBe(false)
    expect(t.trip.canRetry.value).toBe(true)
    report.mockImplementation(async () => t.answer())
    await t.trip.retry()
    expect(report).toHaveBeenLastCalledWith(CODE, 'pass-guest', ana.id, 'unkind')
    expect(t.trip.error.value).toBeNull()
  })

  it('an old server says nothing about the invite: it is open', async () => {
    const t = await hosting()
    expect(t.trip.inviteOpen.value).toBe(true)
    t.server.trip.inviteOpen = false
    await t.tick()
    expect(t.trip.inviteOpen.value).toBe(false)
  })
})
