import { computed, ref, shallowRef } from 'vue'
import type { Account, MemberRoute, TravelMode, Trip, TripMember, TripPlan, TripStop } from '~/types/api'
import { directionsUrl, travelText } from '~/utils/format'
import { datePart, formatClock, formatClockRange, isTimeZone, timePart, toLocalTime, type TimeFormat } from '~/utils/time'
import type { ApiClient } from './apiClient'
import { ApiError, canRetry as canHelpToRepeat, describeError } from './apiClient'
import { nextStopIndex } from './dayPlan'
import type { Message, PermissionState } from './planner'
import { decodePolyline } from './polyline'
import { distanceMeters } from './radar'

/**
 * Group trips: signing in, hosting, joining by link, and putting yourself on the map.
 *
 * Kept out of any component so it can be tested without a browser, the same way planner.ts is.
 * Everything that touches the outside world — the API, geolocation, timers, storage — arrives
 * through `deps`.
 *
 * Two behaviours here are promises rather than implementation details, and the privacy policy
 * says both out loud:
 *
 *  - Sharing only runs while Odyssey is actually on screen. `stopWatching` is called the moment
 *    the page is hidden, so a phone in a pocket is not quietly reporting its position. Back on
 *    screen it goes on (`resumeSharing`), but only when the person turned it on since the page
 *    was loaded: a reload never starts it.
 *  - Switching sharing off erases the position server-side rather than just stopping the sends.
 */

type Fix = { lat: number, lng: number, accuracyM?: number }
/** A trip as this browser remembers it: enough for a line with its name, and nothing that opens it. */
export interface KnownTrip {
  code: string
  name: string
  /** Its day was over when this browser last heard of it. */
  passed?: boolean
}

export interface TripDeps {
  api: Pick<ApiClient,
    'signIn' | 'signOut' | 'me' | 'deleteAccount' | 'isSignedIn' | 'signInProviders' | 'loadSignInProviders' |
    'createTrip' | 'myTrips' | 'joinTrip' | 'tripIsOpen' | 'trip' | 'putPosition' | 'stopSharing' | 'leaveTrip' | 'endTrip' |
    'sharePlan' | 'unsharePlan' | 'memberRoute'>
  /** Starts a continuous fix; returns a function that stops it. */
  watchPosition: (onFix: (fix: Fix) => void, onError: (err: unknown) => void) => () => void
  /** Whether the location may be used, as far as the browser says. Null = it does not say. */
  permission: () => PermissionState | null
  /** Remembers one trip pass per trip code, so a reload does not add a second pin. */
  passes: {
    read: (code: string) => string | null
    write: (code: string, pass: string | null) => void
    /** The trips there is a pass for. */
    codes: () => string[]
    /** Every pass on this device: the next person at this browser is not in any of these trips. */
    clear: () => void
  }
  /**
   * The last trip this browser left, so "you can join again" is a button rather than a hope
   * that somebody still has the link.
   */
  leftTrips: { read: () => KnownTrip | null, write: (trip: KnownTrip | null) => void }
  /** The trip that was open last, so that a reload does not lose the way back to it. */
  openTrip: { read: () => KnownTrip | null, write: (trip: KnownTrip | null) => void }
  /** Where this device is, for the way to the group. Null until there is a fix. */
  here: () => { lat: number, lng: number } | null
  /** Walk or drive, as the planner has it: what a member starts with. */
  travelMode: () => TravelMode
  timeFormat: () => TimeFormat
  now: () => Date
  /** The one message strip of the page. */
  tell: (message: Message) => void
  /** Signing out hands the browser to whoever is next: the day in it goes too, in every tab. */
  forgetDay: () => void
  /** Shows a trip's page. */
  visit?: (code: string) => void
  setInterval: (fn: () => void, ms: number) => number
  clearInterval: (handle: number) => void
  setTimeout: (fn: () => void, ms: number) => number
  clearTimeout: (handle: number) => void
}

/** How often we send our own position, and how often we ask where everyone else is. */
export const PING_INTERVAL_MS = 5_000
export const REFRESH_INTERVAL_MS = 5_000
/**
 * How long to wait for a first fix before giving up, once it is allowed. Granting permission is not
 * the same as having a position: a desktop with no location provider leaves watchPosition pending
 * forever, neither succeeding nor erroring, and the switch would sit there claiming to share.
 */
export const FIRST_FIX_DEADLINE_MS = 20_000
/** The server shows a position for this long after it was sent. */
export const LOST_AFTER_MS = 5 * 60_000
/** The way to the group is measured again once the person is this far from where it was measured. */
const NEW_ROUTE_METERS = 100
const MESSAGE_SECONDS = 6

/**
 * What a browser says when it has no position to give, by the number it gives each answer
 * (`GeolocationPositionError.code`). Only the first is final.
 */
const POSITION_DENIED = 1
const POSITION_UNAVAILABLE = 2
const POSITION_TIMED_OUT = 3

function positionErrorCode(err: unknown): number | null {
  if (typeof err !== 'object' || err === null) return null
  const code = (err as { code?: unknown }).code

  return typeof code === 'number' ? code : null
}

// Each says what happened and what to do about it. None of them is a fault in Odyssey.
const LOCATION_NOT_SUPPORTED = 'This browser cannot give Odyssey a position, so nobody sees you.'
const NO_POSITION_IN_TIME = "I couldn't find where you are, so nobody sees you. Check that location is switched on for this device, then try again."

/** What went wrong, and what it was about: only the same thing working again makes it old news. */
interface Trouble {
  message: string
  /** Something the person asked for; or a position or a route, which are also sent and asked for by themselves. */
  about: 'action' | 'position' | 'route'
  /** Does again what failed. Absent when the same thing would only fail the same way. */
  again?: () => Promise<void>
}

/**
 * The switch "Show me on the map". Off, waiting for the first position, on, on without a signal, off
 * while the others still see where this person was before the page was loaded, not allowed by the
 * browser, and "I couldn't take you off".
 */
export type SwitchState = 'off' | 'waiting' | 'on' | 'paused' | 'old' | 'blocked' | 'stuck'

export interface TripStopRow {
  stop: TripStop
  index: number
  number: number
  /** "2:21 PM", or null when the plan has no times. */
  time: string | null
  state: 'done' | 'next' | 'later'
  /** It is the one in the card. */
  shown: boolean
}

const isEnded = (err: unknown) => err instanceof ApiError && err.code === 'trip_ended'
/** The pass opens nothing any more: the trip is gone, or this person is no longer in it. */
const isOut = (err: unknown) => err instanceof ApiError && (err.code === 'trip_not_found' || err.code === 'not_a_member')

export function createGroupTrip(deps: TripDeps) {
  const account = ref<Account | null>(null)
  const trip = ref<Trip | null>(null)
  const myTrips = ref<Trip[]>([])
  /** This page is sending where you are, or about to. */
  const sharing = ref(false)
  /** True between asking to share and a position actually reaching the server. */
  const awaitingFix = ref(false)
  /** The person turned sharing on since this page was loaded, and has not turned it off. */
  const wanted = ref(false)
  /** The browser does not let Odyssey use the location. */
  const blocked = ref(false)
  /** Turned off, but the server has not taken the position away yet. Tried again until it has. */
  const stuck = ref(false)
  /** A position is being taken off the map right now. */
  const switching = ref(false)
  /** When a position of this page last reached the server, and when the server last told us anything. */
  const reachedAt = ref<number | null>(null)
  const heardAt = ref(0)
  const clock = shallowRef(new Date(0))
  const busy = ref(false)
  const trouble = shallowRef<Trouble | null>(null)
  const error = computed(() => trouble.value?.message ?? null)
  /** What `error` is about, for a page that has to say so. */
  const errorAbout = computed(() => trouble.value?.about ?? null)
  /** `retry()` can help with what `error` says. */
  const canRetry = computed(() => trouble.value?.again !== undefined)
  /** A live invite was opened, and no name has been given yet. */
  const joining = ref<string | null>(null)
  /** The link that was opened leads nowhere (any more). */
  const dead = ref(false)
  /** A link is being looked into: who this is, and whether they are in the trip already. */
  const opening = ref(false)
  /** The trip's own page is on screen. Leaving it leaves the trip running. */
  const viewing = ref(false)
  /** This member's own way to the stop in the card. */
  const route = ref<MemberRoute | null>(null)
  const routing = ref(false)
  /** The stop somebody tapped. Null = the one that is next, whichever that is by now. */
  const picked = ref<number | null>(null)
  /** How this person gets there, once they have said so. */
  const ownMode = ref<TravelMode | null>(null)
  const left = ref<KnownTrip | null>(null)
  /** The trip that was open last. It stays after a reload, until the trip is left or over. */
  const last = ref<KnownTrip | null>(null)

  let pass: string | null = null
  let stopFix: (() => void) | null = null
  let refreshTimer: number | null = null
  let pingTimer: number | null = null
  let fixDeadline: number | null = null
  const latest = shallowRef<Fix | null>(null)
  /** The position on its way to the server. One at a time. */
  let sending: Promise<void> | null = null
  /** Counts what this page changed in the trip: a picture asked for before that is out of date. */
  let changes = 0
  /** Counts the trips that were asked for: only the answer for the last one may show itself. */
  let opens = 0
  /** Counts the people at this browser: an answer meant for the one before is dropped. */
  let person = 0
  /** Only the last route asked for counts. */
  let routeSeq = 0
  /** What the route on screen was measured for. */
  let routedFrom: { lat: number, lng: number } | null = null
  let routedTo: number | null = null

  const isSignedIn = computed(() => account.value !== null)
  /** Which sign-in providers this deployment can use; learned from the API at session time. */
  const providers = ref<('apple' | 'google')[]>([])
  const members = computed<TripMember[]>(() => trip.value?.members ?? [])
  /** Everyone with something worth drawing — the map shows nothing for the rest. */
  const pins = computed(() => members.value.filter((m) => m.position !== null))
  const you = computed(() => members.value.find((m) => m.isYou) ?? null)
  /** What the name field of an invite starts with. */
  const inviteName = computed(() => account.value?.displayName ?? '')
  /** Every trip there is something to open of: the ones this account started, and the one that is open. */
  const trips = computed(() => (trip.value && !myTrips.value.some((t) => t.code === trip.value!.code) ? [trip.value, ...myTrips.value] : myTrips.value))

  /**
   * What the switch shows is what the server says, not what this page would like: "You're on the
   * map" only while its last answer has the position in it, and is not so old that it no longer has.
   * One that this page does not send is from before it was loaded, and not where they are now.
   */
  const switchState = computed<SwitchState>(() => {
    if (stuck.value) return 'stuck'
    const onMap = you.value !== null && you.value.position !== null && clock.value.getTime() - heardAt.value < LOST_AFTER_MS
    if (onMap && (wanted.value || switching.value)) return 'on'
    if (wanted.value) return reachedAt.value === null ? 'waiting' : 'paused'
    if (blocked.value) return 'blocked'
    return onMap ? 'old' : 'off'
  })
  /** "4:26 PM": how long the others go on seeing that old position, by the clock of this device. */
  const seenUntil = computed(() => {
    const at = Date.parse(you.value?.position?.at ?? '')
    return Number.isNaN(at) ? null : formatClock(timePart(toLocalTime(new Date(at + LOST_AFTER_MS))), deps.timeFormat())
  })

  // ---- the plan, by the clock at its place ---------------------------------------

  const plan = computed<TripPlan | null>(() => trip.value?.sharedPlan?.plan ?? null)
  const zoneOf = (of: TripPlan) => (isTimeZone(of.timeZone) ? of.timeZone : null)
  /** The stop the group is at, or due at next. Null = no plan, or all of it is over. */
  const nextIndex = computed(() => (plan.value ? nextStopIndex(plan.value, toLocalTime(clock.value, zoneOf(plan.value))) : null))
  const cardIndex = computed(() => (picked.value !== null && plan.value?.stops[picked.value] ? picked.value : nextIndex.value))
  const dayDone = computed(() => plan.value !== null && cardIndex.value === null)
  /** Its day was yesterday, or before. Such a trip can still be opened, but nobody is in the middle of it. */
  const dayHasPassed = computed(() => {
    const day = plan.value
    if (!day?.date || datePart(toLocalTime(clock.value, zoneOf(day))) <= day.date) return false
    return nextIndex.value === null || !day.stops.some((stop) => stop.depart)
  })
  /** "You're in a group trip": the one that is open, or was before a reload. */
  const running = computed<KnownTrip | null>(() => {
    const known = trip.value ?? last.value
    if (known === null || (trip.value ? dayHasPassed.value : last.value!.passed)) return null
    return { code: known.code, name: known.name }
  })
  const mode = computed<TravelMode>(() => ownMode.value ?? deps.travelMode())
  const isNextShown = computed(() => cardIndex.value !== null && cardIndex.value === nextIndex.value)

  const stopRows = computed<TripStopRow[]>(() => (plan.value?.stops ?? []).map((stop, index) => ({
    stop, index, number: index + 1,
    time: stop.arrive ? formatClock(stop.arrive, deps.timeFormat()) : null,
    state: nextIndex.value === null || index < nextIndex.value ? 'done' : index === nextIndex.value ? 'next' : 'later',
    shown: index === cardIndex.value,
  })))

  /** "Next stop for everyone": where, when, and how far that is for this person. */
  const card = computed(() => {
    const index = cardIndex.value
    const stop = index === null ? undefined : plan.value?.stops[index]
    if (index === null || !stop) return null
    const way = route.value?.stop.index === index && routedTo === index ? route.value : null
    return {
      stop, index, number: index + 1, isNext: isNextShown.value,
      time: stop.arrive && stop.depart ? `The group is there ${formatClockRange(stop.arrive, stop.depart, deps.timeFormat())}.` : null,
      way: way ? `${travelText(way.minutes, mode.value)} for you.` : null,
      directions: directionsUrl(stop, mode.value),
    }
  })

  /** The host, and whoever put it there. Anybody else would be taking something from the group. */
  const canTakeOff = computed(() => {
    const shared = trip.value?.sharedPlan
    return !!trip.value && !!shared && (trip.value.youAreHost || shared.setBy === you.value?.displayName)
  })

  const hereNow = () => latest.value ?? deps.here()

  /** What failed by itself, in the background, does not talk over a message about something else. */
  function fail(err: unknown, about: Trouble['about'], again?: () => Promise<void>): void {
    if (about !== 'action' && trouble.value !== null && trouble.value.about !== about) return
    trouble.value = { message: describeError(err).message, about, again: canHelpToRepeat(err) ? again : undefined }
  }

  /** It works again, so the message about it can go. Any other message stays. */
  function works(about: Trouble['about']): void {
    if (trouble.value?.about === about) trouble.value = null
  }

  /** "Try again" on the message. */
  async function retry(): Promise<void> {
    const again = trouble.value?.again
    trouble.value = null
    await again?.()
  }

  function dismissError(): void {
    trouble.value = null
  }

  /** News, on the page's one message strip. */
  const tell = (text: string, more: Partial<Message> = {}) => deps.tell({ text, seconds: MESSAGE_SECONDS, ...more })

  /**
   * Everything the person asks for goes through here. `again` is the whole of it, with what they
   * gave the first time; `code` is the trip it is about. Null means it did not happen, and that
   * whatever there was to say about it has been said. `counts` = nobody has opened another trip since.
   */
  async function guard<T>(run: () => Promise<T>, again: () => Promise<void>, code: string | null = null, counts = () => true): Promise<T | null> {
    const asker = person
    busy.value = true
    trouble.value = null
    try {
      const result = await run()
      return asker === person ? result : null
    } catch (err) {
      if (asker !== person) return null
      // An ended trip is news, not a failed request, wherever it surfaces — reopening it from
      // the trip list, sending a position, or the five-second refresh.
      if (isEnded(err)) {
        noteEnded(code ?? trip.value?.code ?? null, counts())
        return null
      }
      if (!counts()) return null
      // The client has let go of a sign-in the server no longer takes, so the screen does too.
      if (!deps.api.isSignedIn && err instanceof ApiError && err.code === 'sign_in_required') account.value = null
      fail(err, 'action', again)
      return null
    } finally {
      busy.value = false
    }
  }

  /**
   * Every answer that carries the trip comes through here, whatever was asked, so a plan that was
   * changed or taken off is noticed no matter which request heard of it first. `asOf` is what
   * `changes` was when it was asked. `mine` = it is what this person just did, so it is no news.
   */
  function show(next: Trip, held: string, asOf = changes, mine = false): void {
    // Closed or signed out meanwhile, or asked before something we have changed since.
    if (pass !== held || asOf !== changes) return
    const before = trip.value
    trip.value = next
    heard()

    // Sharing is on and the others have lost you all the same: say that it is looking again.
    if (sharing.value && you.value?.position == null) awaitingFix.value = true
    // It has gone by itself, or on another device: there is nothing left to take off.
    if (you.value?.position == null) stuck.value = false
    keepLast()

    if (before !== null && !mine) {
      for (const member of next.members) {
        if (!member.isYou && !before.members.some((m) => m.id === member.id)) tell(`${member.displayName} joined the trip.`)
      }
    }

    // The plan changed under us: the old route goes to the wrong place, or to no place at all.
    if ((next.sharedPlan?.setAt ?? null) !== (before?.sharedPlan?.setAt ?? null)) {
      picked.value = null
      dropRoute()
      if (!mine && before !== null) tell(next.sharedPlan ? `${next.sharedPlan.setBy} changed the day.` : 'The day was taken off the trip.')
    }
    keepRoute()
  }

  function heard(): void {
    clock.value = deps.now()
    heardAt.value = clock.value.getTime()
  }

  // ---- account ------------------------------------------------------------------

  async function signIn(provider: 'apple' | 'google', idToken: string, name?: string): Promise<void> {
    await guard(async () => {
      account.value = await deps.api.signIn(provider, idToken, name)
      await loadMyTrips()
    }, () => signIn(provider, idToken, name))
  }

  let restoring: Promise<void> | null = null
  let providersAsked: Promise<void> | null = null
  let accountAsked: Promise<void> | null = null

  /**
   * Picks up a session kept from a previous visit, quietly — a failure just means signed out.
   * Several parts of the page call this as they appear; what is known is not asked for again.
   */
  function restore(): Promise<void> {
    left.value ??= deps.leftTrips.read()
    last.value ??= deps.openTrip.read()
    restoring ??= Promise.all([loadProviders(), loadAccount(), findAgain()]).then(() => {}).finally(() => {
      restoring = null
    })
    return restoring
  }

  /**
   * The trip that was open before a reload is open again: quietly, for nobody has asked for it. It
   * never starts sharing (`resumeSharing`), and a trip that is over is simply not there any more.
   */
  async function findAgain(): Promise<void> {
    // The page of a trip asks for its own one, in the same moment.
    await Promise.resolve()
    const code = last.value?.code
    if (code === undefined || trip.value !== null || viewing.value) return
    const held = deps.passes.read(code)
    if (held === null) return rememberLast(null)
    const seq = ++opens
    try {
      const found = await deps.api.trip(code, held)
      if (seq === opens) adopt(found.trip, held, true)
    } catch (err) {
      // No signal: its line stays, and says what is wrong once it is pressed.
      if (seq === opens && (isEnded(err) || isOut(err))) forgetTrip(code)
    }
  }

  /**
   * The provider list comes with an anonymous session. A visit that starts signed in never asks
   * for one by itself, so it is asked for here: otherwise signing out would find the list empty
   * and the panel would say that signing in is not set up on this deployment.
   */
  function loadProviders(): Promise<void> {
    providersAsked ??= deps.api.loadSignInProviders().then(
      (known) => {
        providers.value = known
      },
      () => {
        // The API cannot be reached: no buttons for now, which is the honest answer.
        providersAsked = null
      },
    )
    return providersAsked
  }

  async function loadAccount(): Promise<void> {
    if (account.value !== null) return
    try {
      await knowAccount()
      if (account.value !== null) await loadMyTrips()
    } catch {
      // Not reachable. Still signed in as far as anyone knows; the next question asks again.
    }
  }

  /**
   * Who is signed in, asked once however many need to know. Rejects only when it could not be
   * asked: a sign-in that has run out is an answer, and the answer is nobody.
   */
  function knowAccount(): Promise<void> {
    if (!deps.api.isSignedIn || account.value !== null) return Promise.resolve()
    const asker = person
    accountAsked ??= deps.api.me().then(
      (me) => {
        if (asker === person) account.value = me.account
      },
      (err) => {
        if (canHelpToRepeat(err)) throw err
      },
    ).finally(() => {
      accountAsked = null
    })
    return accountAsked
  }

  /**
   * Signing out hands this browser to whoever is next, so nothing that opens a trip stays on it:
   * not the open trip, and not a pass that would let them see everyone in it, or end it. Nor does
   * the day that was being put together.
   */
  function signOut(): void {
    const code = trip.value?.code
    const held = pass
    const seen = sharing.value || sending !== null || (you.value !== null && you.value.position !== null)
    forgetPerson()
    deps.forgetDay()
    // Off the map while the pass is still in hand. If it does not get through, the position goes
    // by itself in a few minutes, as it does for a page that was closed.
    if (code && held && seen) void takeOffMap(code, held).catch(() => {})
    // The buttons are about to be shown again: take what the client knows by now.
    providers.value = deps.api.signInProviders
  }

  /**
   * The server takes the account out of every trip it is in. A trip that was joined before signing in
   * does not know the account, only the pass this browser holds: that one is left here.
   */
  async function deleteAccount(): Promise<void> {
    const deleted = await guard(async () => {
      await deps.api.deleteAccount()
      return true
    }, deleteAccount)
    if (deleted === null) return
    const held = deps.passes.codes().map((code) => [code, deps.passes.read(code)] as const)
    forgetPerson()
    deps.forgetDay()
    await Promise.allSettled(held.map(([code, own]) => (own === null ? null : deps.api.leaveTrip(code, own))))
  }

  /** Whoever was here is gone: also when they signed out in another tab of this browser. */
  function forgetPerson(): void {
    person++
    opens++
    deps.api.signOut()
    account.value = null
    myTrips.value = []
    close()
    deps.passes.clear()
    remember(null)
    rememberLast(null)
    trouble.value = null
    joining.value = null
    dead.value = false
    ownMode.value = null
  }

  async function loadMyTrips(): Promise<void> {
    const asker = person
    let mine: Trip[] = []
    try {
      mine = (await deps.api.myTrips()).trips
    } catch {
      // Signed out, or not reachable: nothing to list.
    }
    if (asker === person) myTrips.value = mine
  }

  // ---- hosting and joining ------------------------------------------------------

  async function create(name: string): Promise<void> {
    await started(name, () => create(name))
  }

  /** False = it could not be started, or another trip has been opened since. */
  async function started(name: string, again: () => Promise<void>): Promise<boolean> {
    const seq = ++opens
    const created = await guard(() => deps.api.createTrip(name), again)
    if (created === null) return false
    const counts = take(seq, created)
    await loadMyTrips()
    return counts
  }

  /** Opens the trip that was asked for. After another one was opened, only its pass is kept. */
  function take(seq: number, { trip: next, tripToken }: { trip: Trip, tripToken: string }): boolean {
    if (seq !== opens) {
      deps.passes.write(next.code, tripToken)
      return false
    }
    adopt(next, tripToken)
    return true
  }

  /**
   * Opening a share link, or one of the trips in the menu.
   *
   * Whoever is in it already goes straight in: with the pass this browser holds, or because they
   * started it. Everybody else sees the invitation, but only once it is known to lead somewhere:
   * nobody types a name for a trip that is over, and none is asked for because a request failed.
   */
  async function open(code: string): Promise<void> {
    viewing.value = true
    const seq = ++opens
    if (trip.value?.code === code) {
      opening.value = false
      await refresh()
      return
    }
    opening.value = true
    try {
      await enter(code, seq)
    } finally {
      if (seq === opens) opening.value = false
    }
  }

  async function enter(code: string, seq: number): Promise<void> {
    joining.value = null
    dead.value = false
    const again = () => open(code)
    const counts = () => seq === opens
    const existing = deps.passes.read(code)

    if (existing !== null) {
      const opened = await guard(() => deps.api.trip(code, existing).catch((err: unknown) => {
        if (!isOut(err)) throw err
        deps.passes.write(code, null)
        return null
      }).then((answer) => ({ answer })), again, code, counts)
      // Over, or not reachable: said, and nothing to be invited to.
      if (opened === null || !counts()) return
      if (opened.answer !== null) {
        adopt(opened.answer.trip, existing)
        return
      }
    }

    // Who this is comes first: the host does not get invited to their own trip, and a name that
    // is known is filled in.
    const looked = await guard(async () => {
      await knowAccount()
      if (account.value !== null && myTrips.value.length === 0) await loadMyTrips()
      if (account.value !== null && myTrips.value.some((t) => t.code === code)) return 'mine' as const
      return (await deps.api.tripIsOpen(code)) ? 'open' as const : 'dead' as const
    }, again, code, counts)
    if (!counts()) return
    if (looked === 'mine') await join(code, account.value!.displayName, seq)
    else if (looked === 'open') joining.value = code
    else if (looked === 'dead') noteGone(code)
  }

  /** Whether an invite still leads anywhere. */
  const isOpen = (code: string) => deps.api.tripIsOpen(code)

  /** False = no name was given. */
  async function join(code: string, displayName: string, seq = ++opens): Promise<boolean> {
    const name = displayName.trim()
    if (!name) {
      trouble.value = { message: 'Type a name first. A nickname is fine.', about: 'action' }
      return false
    }
    const joined = await guard(() => deps.api.joinTrip(code, name).catch((err: unknown) => {
      if (!isOut(err)) throw err
      // It ended while they were typing.
      return null
    }).then((answer) => ({ answer })), () => join(code, name).then(() => {}), code, () => seq === opens)
    if (joined === null) return true
    if (seq === opens) joining.value = null
    if (joined.answer === null) noteGone(code, seq === opens)
    else take(seq, joined.answer)
    return true
  }

  function adopt(next: Trip, tripToken: string, quietly = false): void {
    // Sharing was turned on for the people in the other trip, not for these.
    if (next.code !== trip.value?.code) {
      wanted.value = false
      stopWatching()
      reachedAt.value = null
      stuck.value = false
      picked.value = null
    }
    dead.value = false
    dropRoute()
    trip.value = next
    heard()
    pass = tripToken
    deps.passes.write(next.code, tripToken)
    if (next.code === left.value?.code) remember(null)
    keepLast()
    startRefreshing()
    // Opening somebody else's trip, the first question is "where am I supposed to be?" — so it
    // is answered without waiting for a refresh tick or a tap.
    if (!quietly) void askRoute()
  }

  /** Already out of it: what was asked for is so, whoever did it. */
  const orAlreadyOut = (err: unknown) => {
    if (!isOut(err)) throw err
  }

  async function leave(): Promise<void> {
    const code = trip.value?.code
    const held = pass
    if (!code || !held) return
    const name = trip.value?.name ?? code
    const me = you.value?.displayName ?? inviteName.value
    // Still in it as long as the server has not heard: closing the trip here and dropping the
    // pass would leave them on everyone's map with nothing to leave by.
    if (await guard(() => deps.api.leaveTrip(code, held).catch(orAlreadyOut).then(() => true), leave, code) === null) return
    deps.passes.write(code, null)
    // Remembered so leaving is reversible from the app rather than only from whoever still has
    // the link. The row and the position are gone from the server either way.
    remember({ code, name })
    rememberLast(null)
    close()
    tell('You left the trip. The same link lets you back in.', { seconds: null, action: { label: 'Join again', run: () => void rejoin(me) } })
  }

  /**
   * Back into a trip this browser left. A fresh join: the old row and position went when they
   * left, so this is a new membership under the same name.
   */
  async function rejoin(displayName: string): Promise<void> {
    const code = left.value?.code
    if (!code) return
    await join(code, displayName)
    if (trip.value?.code !== code) {
      // "Try again" is all of it: joined once more, and then the trip itself.
      if (trouble.value?.again) trouble.value = { ...trouble.value, again: () => rejoin(displayName) }
      return
    }
    remember(null)
    deps.visit?.(code)
  }

  function remember(next: KnownTrip | null): void {
    left.value = next
    deps.leftTrips.write(next)
  }

  function rememberLast(next: KnownTrip | null): void {
    if (last.value?.code === next?.code && last.value?.passed === next?.passed) return
    last.value = next
    deps.openTrip.write(next)
  }

  /** The open trip is the one to come back to. */
  const keepLast = () => rememberLast({ code: trip.value!.code, name: trip.value!.name, ...(dayHasPassed.value ? { passed: true } : {}) })

  async function end(): Promise<void> {
    const code = trip.value?.code
    const held = pass
    if (!code || !held) return
    if (await guard(() => deps.api.endTrip(code, held).catch(orAlreadyOut).then(() => true), end, code) === null) return
    forgetTrip(code)
    tell('The trip has ended for everyone.')
    await loadMyTrips()
  }

  /**
   * Starts a trip around a day plan: the thing most people want after planning one.
   *
   * Created and filled in one step rather than making someone start a trip, find it, and come
   * back for the plan. True = the trip is there; its page is the next thing to show.
   */
  async function createAround(name: string, title: string, day: TripPlan): Promise<boolean> {
    if (!(await started(name, () => createAround(name, title, day).then(() => {})))) return false
    await sharePlan(title, day)
    return true
  }

  /**
   * Puts the day plan on the trip. One plan per trip: adding another replaces it, which is the
   * same thing the API does, so the panel never has to reconcile two.
   */
  async function sharePlan(title: string, day: TripPlan): Promise<void> {
    const first = trip.value?.sharedPlan == null
    if (await change((code, held) => deps.api.sharePlan(code, held, title, day), () => sharePlan(title, day)) && !first) {
      tell('The group sees this day now.')
    }
  }

  async function unsharePlan(): Promise<void> {
    if (await change((code, held) => deps.api.unsharePlan(code, held), unsharePlan)) tell('The day was taken off the trip.')
  }

  /** Something the person changes in the open trip. The answer is the trip as it is now. */
  async function change(ask: (code: string, held: string) => Promise<{ trip: Trip }>, again: () => Promise<void>): Promise<boolean> {
    const code = trip.value?.code
    const held = pass
    if (!code || !held) return false
    const changed = await guard(() => ask(code, held), again, code)
    if (changed === null) return false
    changes++
    show(changed.trip, held, changes, true)
    return true
  }

  // ---- the way to the group -------------------------------------------------------

  /**
   * The line to draw: this member's own way there. The trip's plan is a loop from whoever made it,
   * and its roads would be a path they are not on. When the router returned no geometry, a straight
   * line from them to the stop is the honest fallback.
   */
  const routePath = computed(() => {
    const here = hereNow()
    const current = route.value
    if (!current || !here || current.stop.index !== cardIndex.value) return null

    const road = decodePolyline(current.encodedPolyline)
    return road.length > 1 ? road : [here, { lat: current.stop.lat, lng: current.stop.lng }]
  })

  /** Tapping a stop makes it the one in the card; tapping the next one follows the clock again. */
  async function showStop(index: number): Promise<void> {
    if (!plan.value?.stops[index]) return
    picked.value = index === nextIndex.value ? null : index
    await askRoute()
  }

  /** "Go by car" / "Go on foot": this person's way only. */
  async function setMode(next: TravelMode): Promise<void> {
    if (next === mode.value) return
    ownMode.value = next
    dropRoute()
    await askRoute()
  }

  /**
   * Asks again when the answer on screen is about another stop than the card (the group has moved
   * on), or about somewhere this person no longer is. Called often, asks seldom: each is paid for.
   */
  function keepRoute(): void {
    const from = hereNow()
    if (from === null || cardIndex.value === null || routing.value) return
    if (routedFrom !== null && routedTo === cardIndex.value && distanceMeters(routedFrom, from) < NEW_ROUTE_METERS) return
    void askRoute()
  }

  async function askRoute(): Promise<void> {
    const code = trip.value?.code
    if (!code || !pass) return

    const from = hereNow()
    const to = cardIndex.value
    if (from === null || to === null || plan.value === null) {
      // Nowhere to route from, or to. Not an error: the device simply has not said where it is
      // yet, or the group has no plan, or has done it.
      dropRoute()
      return
    }

    const seq = ++routeSeq
    routedFrom = { lat: from.lat, lng: from.lng }
    routedTo = to
    routing.value = true
    try {
      const next = await deps.api.memberRoute(code, pass, {
        origin: routedFrom,
        mode: mode.value,
        localTime: toLocalTime(deps.now(), zoneOf(plan.value)),
        // Always named: the way has to be the way to the stop in the card.
        stopIndex: to,
      })
      if (seq !== routeSeq) return
      route.value = next
      works('route')
    } catch (err) {
      if (seq !== routeSeq) return
      if (isEnded(err)) {
        noteEnded(code)
        return
      }
      // Taken off a moment ago, and we have not heard yet. Nothing went wrong.
      if (err instanceof ApiError && err.code === 'no_shared_plan') {
        dropRoute()
        void refresh()
        return
      }
      // A route that failed is not worth throwing someone out of a trip for; the stops are
      // still on the map and the next attempt is a tap away.
      fail(err, 'route', askRoute)
    } finally {
      if (seq === routeSeq) routing.value = false
    }
  }

  /** There is nothing to go to any more, so neither is there a way to it, or a complaint about it. */
  function dropRoute(): void {
    routeSeq++
    route.value = null
    routedFrom = null
    routedTo = null
    routing.value = false
    works('route')
  }

  // ---- the trip's page, and the end of a trip ---------------------------------------

  /** Leaves the trip's page only: the trip goes on, everyone stays on the map, and so do you. */
  function leaveView(): void {
    viewing.value = false
    joining.value = null
    dead.value = false
    trouble.value = null
  }

  /** There is no trip here any more: after leaving or ending it, or because it is gone. */
  function close(): void {
    wanted.value = false
    stopWatching()
    stopRefreshing()
    dropRoute()
    trip.value = null
    pass = null
    picked.value = null
    reachedAt.value = null
    stuck.value = false
    blocked.value = false
  }

  /** A trip that is over is forgotten: no pass, no line in the menu, no "join again". */
  function forgetTrip(code: string): void {
    deps.passes.write(code, null)
    if (left.value?.code === code) remember(null)
    if (last.value?.code === code) rememberLast(null)
    myTrips.value = myTrips.value.filter((t) => t.code !== code)
    if (trip.value?.code === code) close()
  }

  /** The trip was ended while we were in it, or since we last looked. */
  function noteEnded(code: string | null, counts = true): void {
    const wasOpen = trip.value !== null && trip.value.code === code
    if (code !== null) forgetTrip(code)
    if (!counts) return
    trouble.value = null
    // Its page has nothing else to show; anywhere else the message is enough.
    dead.value = viewing.value
    if (wasOpen || !viewing.value) tell('The host ended this trip.', { seconds: null })
  }

  /** The link leads nowhere any more, and nobody can say why. */
  function noteGone(code: string, counts = true): void {
    forgetTrip(code)
    if (!counts) return
    dead.value = viewing.value
    if (!viewing.value) tell('Your group trip is over.')
  }

  // ---- sharing where you are ----------------------------------------------------

  async function startSharing(): Promise<void> {
    if (!trip.value || !pass || stopFix) return
    trouble.value = null
    wanted.value = true
    blocked.value = false
    stuck.value = false
    reachedAt.value = null
    startWatching()
  }

  /**
   * Back on screen: goes on with what the person turned on, and never with anything else. The
   * switch may have been on before a reload, or on another device; that is not this page's to
   * start again.
   */
  function resumeSharing(): void {
    if (!wanted.value || !trip.value || !pass || stopFix) return
    startWatching()
  }

  function startWatching(): void {
    sharing.value = true
    awaitingFix.value = true
    let refused = false

    const stop = deps.watchPosition(
      (fix) => {
        latest.value = fix
        // Send the first one at once rather than waiting out the interval: the point of
        // turning this on is appearing on the map, and five seconds of nothing reads as broken.
        if (awaitingFix.value) void flush()
        keepRoute()
      },
      (err) => {
        const code = positionErrorCode(err)

        // "Not within my time limit" is an answer, not the end of the watch: the browser keeps
        // it running and reports as soon as the device has something. Giving up on a first
        // fix is the deadline's job below, in words that say what happened. Once there is a
        // fix, a device with nothing new to say has not moved.
        if (code === POSITION_TIMED_OUT) {
          // The browser only counts once it is allowed to look. One that does not say whether it
          // is has said so with this.
          if (deps.permission() === null) startDeadline()
          return
        }

        // "Cannot tell right now": a tunnel, a lift, a phone between masts. The watch carries
        // on, but the last fix is no longer one to keep sending as though it were current.
        if (code === POSITION_UNAVAILABLE) {
          latest.value = null
          return
        }

        // A refusal, or a browser with no way to ask. Nothing more will come, so say which.
        // Neither is a fault in Odyssey, and "something went wrong, reload" would send the
        // person round the same loop.
        refused = true
        if (code === POSITION_DENIED) blocked.value = true
        else trouble.value = { message: LOCATION_NOT_SUPPORTED, about: 'position' }
        void withdraw()
      },
    )
    // A browser with no location at all says so before that call returns. There is nothing to
    // wait for then, and a stopper kept here would make the next press do nothing.
    if (refused) {
      stop()
      return
    }
    stopFix = stop

    // Sent on a timer rather than on every fix: a phone can report many times a second, and
    // the map does not move meaningfully between them.
    pingTimer = deps.setInterval(() => void flush(), PING_INTERVAL_MS)

    // While the browser is still asking, nothing runs out: `permissionChanged` starts it.
    if (deps.permission() === 'granted') startDeadline()
  }

  /**
   * Permission granted with no position forthcoming is silent by design in the browser, so it
   * needs its own deadline — otherwise the switch lies.
   */
  function startDeadline(): void {
    if (fixDeadline !== null) return
    fixDeadline = deps.setTimeout(() => {
      fixDeadline = null
      // With a position in hand it is the connection that is in the way, and `flush` says so.
      if (!awaitingFix.value || latest.value !== null) return
      // It was on before: that is "no signal", which the switch says, and it keeps looking.
      if (reachedAt.value !== null) return
      trouble.value = { message: NO_POSITION_IN_TIME, about: 'position', again: startSharing }
      // "Nobody sees you" has to be so: an older position may still be on everyone's map.
      if (you.value !== null && you.value.position !== null) {
        void withdraw()
        return
      }
      wanted.value = false
      stopWatching()
    }, FIRST_FIX_DEADLINE_MS)
  }

  /** The browser was asked, or somebody changed it in its settings. */
  function permissionChanged(state: PermissionState | null): void {
    if (state !== 'denied') blocked.value = false
    if (state === 'granted' && sharing.value && awaitingFix.value && latest.value === null) startDeadline()
  }

  async function flush(): Promise<void> {
    const code = trip.value?.code
    if (!code || !pass || !latest.value || sending) return
    const request = send(code, pass, latest.value).finally(() => {
      if (sending === request) sending = null
    })
    sending = request
    await request
  }

  async function send(code: string, held: string, position: Fix): Promise<void> {
    const asOf = changes
    try {
      const answer = await deps.api.putPosition(code, held, position)
      if (pass !== held) return
      show(answer.trip, held, asOf)
      changes++
      // Turned off, refused or hidden while this was on its way: what is said now is about that.
      if (!sharing.value) return
      works('position')
      reachedAt.value = deps.now().getTime()
      awaitingFix.value = false
      clearDeadline()
    } catch (err) {
      if (pass !== held) return
      if (isEnded(err)) {
        noteEnded(code)
        return
      }
      if (sharing.value) fail(err, 'position', flush)
    }
  }

  function clearDeadline(): void {
    if (fixDeadline !== null) {
      deps.clearTimeout(fixDeadline)
      fixDeadline = null
    }
  }

  /** Withdrawing consent: the position is erased on the server, not merely no longer sent. */
  async function stopSharing(): Promise<void> {
    trouble.value = null
    await withdraw()
  }

  async function withdraw(): Promise<void> {
    const code = trip.value?.code
    const held = pass
    wanted.value = false
    reachedAt.value = null
    stopWatching()
    if (!code || !held || switching.value) return
    switching.value = true
    try {
      const answer = await takeOffMap(code, held)
      if (pass !== held) return
      changes++
      stuck.value = false
      show(answer.trip, held)
    } catch (err) {
      if (pass !== held) return
      if (isEnded(err)) noteEnded(code)
      // Said by the switch itself, and tried again with the next look at the trip. Unless they
      // have turned it on again meanwhile.
      else stuck.value = !wanted.value
    } finally {
      switching.value = false
    }
  }

  async function takeOffMap(code: string, held: string): Promise<{ trip: Trip }> {
    // A position still on its way would arrive after the erasing and put them back.
    if (sending) await sending
    return deps.api.stopSharing(code, held)
  }

  /**
   * Stops the device reporting, without touching what the server holds. This is what the page
   * being hidden calls: closing the tab is not the same as withdrawing consent, and the
   * position we already sent ages out by itself within a few minutes.
   */
  function stopWatching(): void {
    stopFix?.()
    stopFix = null
    latest.value = null
    sharing.value = false
    awaitingFix.value = false
    clearDeadline()
    if (pingTimer !== null) {
      deps.clearInterval(pingTimer)
      pingTimer = null
    }
  }

  // ---- seeing everyone else -----------------------------------------------------

  function startRefreshing(): void {
    stopRefreshing()
    // No immediate call: adopt() has just been handed the current trip by the create or join
    // response, so one here would be a request that learns nothing.
    refreshTimer = deps.setInterval(() => {
      if (worthAsking()) void refresh()
    }, REFRESH_INTERVAL_MS)
  }

  /**
   * A trip whose day has passed is looked at once when the page is loaded and when it is back on screen.
   * In between only while its page is open, or while there is a position to take off the map.
   */
  const worthAsking = () => viewing.value || running.value !== null || stuck.value

  function stopRefreshing(): void {
    if (refreshTimer !== null) {
      deps.clearInterval(refreshTimer)
      refreshTimer = null
    }
  }

  async function refresh(): Promise<void> {
    const code = trip.value?.code
    const held = pass
    // Back on the page, and what a reload could not find for want of a signal may be found now.
    if (!code || !held) return last.value === null ? undefined : findAgain()
    clock.value = deps.now()
    if (stuck.value) {
      await withdraw()
      return
    }
    const asOf = changes
    try {
      show((await deps.api.trip(code, held)).trip, held, asOf)
      // Whatever the message on screen is about, it is not this: a refresh that works says nothing
      // about a location that is blocked or a plan that could not be shared.
    } catch (err) {
      if (pass !== held) return
      // Only a trip that is genuinely gone closes the view. Everything else — a blip, a cold
      // start, a 500 — is transient, and the next tick in five seconds will sort it out.
      // Closing on any failure meant one bad request threw someone out of a live trip and
      // deleted the pass that would have let them back in without rejoining.
      if (isEnded(err)) {
        noteEnded(code)
        return
      }
      if (!isOut(err)) return

      noteGone(code)
    }
  }

  return {
    // state
    account, trip, myTrips, trips, running, sharing, wanted, switching, switchState, seenUntil, busy, error, errorAbout, canRetry, joining, inviteName, dead, opening, viewing, providers,
    route, routing, mode, left,
    // derived
    isSignedIn, members, pins, you, plan, nextIndex, cardIndex, dayDone, card, stopRows, canTakeOff, routePath,
    // events
    signIn, restore, signOut, forgetPerson, deleteAccount, create, createAround, open, isOpen, join, leave, rejoin, end, leaveView, sharePlan, unsharePlan,
    showStop, setMode, keepRoute, startSharing, stopSharing, stopWatching, resumeSharing, permissionChanged, refresh, retry, dismissError,
  }
}
