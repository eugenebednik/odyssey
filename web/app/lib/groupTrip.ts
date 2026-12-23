import { computed, ref, shallowRef } from 'vue'
import type { Account, MemberRoute, PlanResponse, SavedPlanPayload, Trip, TripMember } from '~/types/api'
import type { ApiClient } from './apiClient'
import { ApiError, canRetry as canHelpToRepeat, describeError } from './apiClient'
import { decodePolyline } from './polyline'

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

export interface TripDeps {
  api: Pick<ApiClient,
    'signIn' | 'signOut' | 'me' | 'deleteAccount' | 'isSignedIn' | 'signInProviders' | 'loadSignInProviders' |
    'createTrip' | 'myTrips' | 'joinTrip' | 'trip' | 'putPosition' | 'stopSharing' | 'leaveTrip' | 'endTrip' |
    'sharePlan' | 'unsharePlan' | 'memberRoute'>
  /** Starts a continuous fix; returns a function that stops it. */
  watchPosition: (onFix: (fix: { lat: number, lng: number, accuracyM?: number }) => void, onError: (err: unknown) => void) => () => void
  /** Remembers one trip pass per trip code, so a reload does not add a second pin. */
  passes: {
    read: (code: string) => string | null
    write: (code: string, pass: string | null) => void
    /** Every pass on this device: the next person at this browser is not in any of these trips. */
    clear: () => void
  }
  /**
   * The last trip this browser left, so "you can rejoin later" is a button rather than a hope
   * that somebody still has the link.
   */
  leftTrips: { read: () => { code: string, name: string } | null, write: (trip: { code: string, name: string } | null) => void }
  /** Where this device is, for routing a member to the group. Null until there is a fix. */
  here: () => { lat: number, lng: number } | null
  /** Walk or drive, as the planner has it. */
  travelMode: () => 'walk' | 'drive'
  /** The member's own clock, "YYYY-MM-DDTHH:MM". */
  localTime: () => string
  setInterval: (fn: () => void, ms: number) => number
  clearInterval: (handle: number) => void
  setTimeout: (fn: () => void, ms: number) => number
  clearTimeout: (handle: number) => void
}

/** How often we send our own position, and how often we ask where everyone else is. */
export const PING_INTERVAL_MS = 5_000
export const REFRESH_INTERVAL_MS = 5_000
/**
 * How long to wait for a first fix before giving up. Granting permission is not the same as
 * having a position: a desktop with no location provider leaves watchPosition pending forever,
 * neither succeeding nor erroring, and the switch would sit there claiming to share.
 */
export const FIRST_FIX_DEADLINE_MS = 20_000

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
const LOCATION_NOT_ALLOWED = 'Odyssey is not allowed to use this device’s location, so nothing was shared. Allow location for this site in the browser’s settings, then try again.'
const LOCATION_NOT_SUPPORTED = 'This browser cannot give Odyssey a position, so nothing was shared.'
const NO_POSITION_IN_TIME = 'Could not get a position from this device, so nothing was shared. Check that location is switched on for this browser in the device’s settings, then try again.'

/**
 * The stops as a trip stores them: order, names and where they are, which is all a group needs
 * from someone else's plan.
 *
 * Spelled out rather than handing over the plan as it arrives. The planner's stops carry their
 * coordinates under `location`, and the shape a trip keeps has them at the top level — a cast
 * between the two typechecks and then fails at the API with "the plan.stops.0.lat field is
 * required", which is exactly what it did.
 */
export function sharedStopsFrom(plan: PlanResponse): SavedPlanPayload {
  return {
    stops: plan.stops.map((stop) => ({
      name: stop.name,
      lat: stop.location.lat,
      lng: stop.location.lng,
      // Carried so a member arriving late can be sent to the stop the group is at now rather
      // than to the start of a day that is half over.
      arrive: stop.arrive,
      depart: stop.depart,
    })),
  }
}

/** What went wrong, and what it was about: only the same thing working again makes it old news. */
interface Trouble {
  message: string
  /** Something the person asked for; or a position or a route, which are also sent and asked for by themselves. */
  about: 'action' | 'position' | 'route'
  /** Does again what failed. Absent when the same thing would only fail the same way. */
  again?: () => Promise<void>
}

const isEnded = (err: unknown) => err instanceof ApiError && err.code === 'trip_ended'
/** The pass opens nothing any more: the trip is gone, or this person is no longer in it. */
const isOut = (err: unknown) => err instanceof ApiError && (err.code === 'trip_not_found' || err.code === 'not_a_member')

export function createGroupTrip(deps: TripDeps) {
  const account = ref<Account | null>(null)
  const trip = ref<Trip | null>(null)
  const myTrips = ref<Trip[]>([])
  /**
   * This page is sending where you are, or about to. Never copied from the server's flag, which
   * stays on after a reload or an app switch, while nothing is being sent.
   */
  const sharing = ref(false)
  /** True between asking to share and a position actually reaching the server. */
  const awaitingFix = ref(false)
  /** A position is being taken off the map right now. */
  const erasing = ref(false)
  /** The person turned sharing on since this page was loaded, and has not turned it off. */
  let wanted = false
  const busy = ref(false)
  const trouble = shallowRef<Trouble | null>(null)
  const error = computed(() => trouble.value?.message ?? null)
  /** `retry()` can help with what `error` says. */
  const canRetry = computed(() => trouble.value?.again !== undefined)
  /** Set when a link was opened but no name has been given yet. */
  const joining = ref<string | null>(null)
  /** A link is being looked into: who this is, and whether they are in the trip already. */
  const opening = ref(false)
  /**
   * The panel is collapsed, but the trip is still open and still refreshing.
   *
   * These used to be the same thing: "Hide" called close(), which cleared the trip — so everyone
   * else's pins vanished off the map and the refresh stopped, which is the opposite of what the
   * button says it does.
   */
  const panelHidden = ref(false)
  /**
   * What became of a trip that is no longer here, for the people who were in it.
   *
   * Separate from `error` because this is not a failure and must not read like one: the request
   * worked, and the answer was that the trip is over. It also has to outlive `close()`, since
   * the whole point is that it is still on screen after the panel has let go of the trip.
   */
  const notice = ref<string | null>(null)
  /**
   * This member's own way to where the group is going.
   *
   * Null for the host, who has their own plan on screen, and null before anyone has shared one.
   * The trip's plan is a loop from whoever made it — handing its geometry to someone standing
   * across town would draw them a path they are not on, from a place they are not at.
   */
  const left = ref<{ code: string, name: string } | null>(deps.leftTrips.read())
  const route = ref<MemberRoute | null>(null)
  const routing = ref(false)

  let pass: string | null = null
  let stopFix: (() => void) | null = null
  let refreshTimer: number | null = null
  let pingTimer: number | null = null
  let fixDeadline: number | null = null
  let latest: { lat: number, lng: number, accuracyM?: number } | null = null
  /** The position on its way to the server. One at a time. */
  let sending: Promise<void> | null = null
  /** Counts what this page changed in the trip: a picture asked for before that is out of date. */
  let changes = 0
  /** Counts the people at this browser: an answer meant for the one before is dropped. */
  let person = 0
  /** Only the last route asked for counts. */
  let routeSeq = 0

  const isSignedIn = computed(() => account.value !== null)
  /** Which sign-in buttons are worth showing; learned from the API at session time. */
  const providers = ref<('apple' | 'google')[]>([])
  const members = computed<TripMember[]>(() => trip.value?.members ?? [])
  /** Everyone with something worth drawing — the map shows nothing for the rest. */
  const pins = computed(() => members.value.filter((m) => m.position !== null))
  const you = computed(() => members.value.find((m) => m.isYou) ?? null)

  /**
   * The others can see where you are, or were a moment ago, and this page is not what keeps it
   * current: after a reload, or while the device is still looking for a position. The server
   * stops showing a position a few minutes after the last word from this device.
   */
  const stillOnMap = computed(() => you.value !== null && you.value.position !== null
    && !erasing.value && (!sharing.value || awaitingFix.value))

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

  /**
   * Everything the person asks for goes through here. `again` is the whole of it, with what they
   * gave the first time; `code` is the trip it is about. Null means it did not happen, and that
   * whatever there was to say about it has been said.
   */
  async function guard<T>(run: () => Promise<T>, again: () => Promise<void>, code: string | null = null): Promise<T | null> {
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
        noteEnded(code ?? trip.value?.code ?? null)
        return null
      }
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
   * `changes` was when it was asked.
   */
  function show(next: Trip, held: string, asOf = changes): void {
    // Closed or signed out meanwhile, or asked before something we have changed since.
    if (pass !== held || asOf !== changes) return
    const before = trip.value?.sharedPlan?.setAt ?? null
    trip.value = next

    // Sharing is on and the others have lost you all the same: say that it is looking again.
    if (sharing.value && you.value?.position == null) awaitingFix.value = true

    // The plan changed under us: the old route goes to the wrong place, or to no place at all.
    if ((next.sharedPlan?.setAt ?? null) === before) return
    dropRoute()
    void routeToStop()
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
    restoring ??= Promise.all([loadProviders(), loadAccount()]).then(() => {}).finally(() => {
      restoring = null
    })
    return restoring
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
   * not the open trip, and not a pass that would let them see everyone in it, or end it.
   */
  function signOut(): void {
    const code = trip.value?.code
    const held = pass
    const shown = sharing.value || sending !== null || (you.value !== null && you.value.position !== null)
    deps.api.signOut()
    forgetPerson()
    // Off the map while the pass is still in hand. If it does not get through, the position goes
    // by itself in a few minutes, as it does for a page that was closed.
    if (code && held && shown) void takeOffMap(code, held).catch(() => {})
    // The buttons are about to be shown again: take what the client knows by now.
    providers.value = deps.api.signInProviders
  }

  async function deleteAccount(): Promise<void> {
    const deleted = await guard(async () => {
      await deps.api.deleteAccount()
      return true
    }, deleteAccount)
    if (deleted !== null) forgetPerson()
  }

  function forgetPerson(): void {
    person++
    account.value = null
    myTrips.value = []
    close()
    deps.passes.clear()
    remember(null)
    trouble.value = null
    notice.value = null
  }

  async function loadMyTrips(): Promise<void> {
    const asker = person
    let trips: Trip[] = []
    try {
      trips = (await deps.api.myTrips()).trips
    } catch {
      // Signed out, or not reachable: nothing to list.
    }
    if (asker === person) myTrips.value = trips
  }

  // ---- hosting and joining ------------------------------------------------------

  async function create(name: string): Promise<void> {
    const created = await guard(() => deps.api.createTrip(name), () => create(name))
    if (created === null) return
    adopt(created.trip, created.tripToken)
    await loadMyTrips()
  }

  /**
   * Opening a share link, or reopening one of your own trips.
   *
   * A pass held on this device rejoins silently. Without one, someone signed in is rejoined
   * under their account name rather than being asked for one — the API hands a signed-in
   * person their existing membership back, so a host does not get asked to join their own
   * trip, and returning on a second device does not add a second pin. Only a guest with no
   * account and no pass has to say what to call them.
   *
   * The invitation is therefore the last resort: not while we are still finding out who this is,
   * not because a request failed, and not for a trip that is known to be over.
   */
  async function open(code: string): Promise<void> {
    opening.value = true
    try {
      await enter(code)
    } finally {
      opening.value = false
    }
  }

  async function enter(code: string): Promise<void> {
    notice.value = null
    joining.value = null
    const again = () => open(code)
    const existing = deps.passes.read(code)

    if (existing !== null) {
      const opened = await guard(() => deps.api.trip(code, existing).catch((err: unknown) => {
        if (!isOut(err)) throw err
        deps.passes.write(code, null)
        // A dead link stays dead whatever name is given. A dead pass is only a reason to join again.
        if ((err as ApiError).code === 'trip_not_found') throw err
        return null
      }).then((answer) => ({ answer })), again, code)
      // Ended, not valid any more, or not reachable: said, and nothing to be invited to.
      if (opened === null) return
      if (opened.answer !== null) {
        adopt(opened.answer.trip, existing)
        return
      }
    }

    if (deps.api.isSignedIn && account.value === null) {
      const known = await guard(() => knowAccount().then(() => true), again, code)
      if (known === null) return
    }

    if (account.value !== null) {
      await join(code, account.value.displayName)
      return
    }

    joining.value = code
  }

  /** "Not now" on an invite: nothing was joined, so nothing is sent and nothing is left half-done. */
  function cancelJoining(): void {
    joining.value = null
  }

  async function join(code: string, displayName: string): Promise<void> {
    const joined = await guard(() => deps.api.joinTrip(code, displayName), () => join(code, displayName), code)
    if (joined === null) return
    adopt(joined.trip, joined.tripToken)
    joining.value = null
  }

  function adopt(next: Trip, tripToken: string): void {
    // Sharing was turned on for the people in the other trip, not for these.
    if (next.code !== trip.value?.code) {
      wanted = false
      stopWatching()
    }
    dropRoute()
    trip.value = next
    pass = tripToken
    deps.passes.write(next.code, tripToken)
    if (next.code === left.value?.code) remember(null)
    startRefreshing()
    // Opening somebody else's trip, the first question is "where am I supposed to be?" — so it
    // is answered without waiting for a refresh tick or a tap.
    void routeToStop()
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
    // Still in it as long as the server has not heard: closing the trip here and dropping the
    // pass would leave them on everyone's map with nothing to leave by.
    if (await guard(() => deps.api.leaveTrip(code, held).catch(orAlreadyOut).then(() => true), leave, code) === null) return
    deps.passes.write(code, null)
    // Remembered so leaving is reversible from the app rather than only from whoever still has
    // the link. The row and the position are gone from the server either way.
    remember({ code, name })
    close()
  }

  /**
   * Back into a trip this browser left. A fresh join: the old row and position went when they
   * left, so this is a new membership under the same name.
   */
  async function rejoin(displayName: string): Promise<void> {
    const code = left.value?.code
    if (!code) return
    await join(code, displayName)
    if (trip.value !== null) remember(null)
  }

  function forgetLeftTrip(): void {
    remember(null)
  }

  function remember(next: { code: string, name: string } | null): void {
    left.value = next
    deps.leftTrips.write(next)
  }

  async function end(): Promise<void> {
    const code = trip.value?.code
    const held = pass
    if (!code || !held) return
    if (await guard(() => deps.api.endTrip(code, held).catch(orAlreadyOut).then(() => true), end, code) === null) return
    deps.passes.write(code, null)
    close()
    await loadMyTrips()
  }

  /**
   * Starts a trip around a day plan: the thing most people want after planning one.
   *
   * Created and filled in one step rather than making someone start a trip, find it, and come
   * back for the plan. The trip takes the plan's name, because that is what the group is being
   * invited to.
   */
  async function createAround(title: string, plan: SavedPlanPayload): Promise<void> {
    const created = await guard(() => deps.api.createTrip(title), () => createAround(title, plan))
    if (created === null) return
    adopt(created.trip, created.tripToken)
    await loadMyTrips()
    await sharePlan(title, plan)
  }

  /**
   * Puts the day plan on the trip. One plan per trip: adding another replaces it, which is the
   * same thing the API does, so the panel never has to reconcile two.
   */
  async function sharePlan(title: string, plan: SavedPlanPayload): Promise<void> {
    await change((code, held) => deps.api.sharePlan(code, held, title, plan), () => sharePlan(title, plan))
  }

  async function unsharePlan(): Promise<void> {
    await change((code, held) => deps.api.unsharePlan(code, held), unsharePlan)
  }

  /** Something the person changes in the open trip. The answer is the trip as it is now. */
  async function change(ask: (code: string, held: string) => Promise<{ trip: Trip }>, again: () => Promise<void>): Promise<void> {
    const code = trip.value?.code
    const held = pass
    if (!code || !held) return
    const changed = await guard(() => ask(code, held), again, code)
    if (changed === null) return
    changes++
    show(changed.trip, held)
  }

  /**
   * You are on somebody else's trip: the planner is not yours to use, and the map should show
   * your way to the group rather than the host's loop.
   */
  const isMember = computed(() => trip.value !== null && !trip.value.youAreHost)

  /**
   * The line to draw for a member: their own way there. When the router returned no geometry,
   * a straight line from them to the stop is the honest fallback — it is what the plan view
   * does for the host in the same situation.
   */
  const routePath = computed(() => {
    const here = deps.here()
    const current = route.value
    if (!current || !here) return null

    const road = decodePolyline(current.encodedPolyline)
    return road.length > 1 ? road : [here, { lat: current.stop.lat, lng: current.stop.lng }]
  })
  const sharedStops = computed(() => trip.value?.sharedPlan?.plan.stops ?? [])

  /**
   * Asks for your route to where the group is going. `stopIndex` is what tapping a stop in the
   * itinerary sends; without it the server reads the plan's timetable.
   */
  async function routeToStop(stopIndex?: number): Promise<void> {
    const code = trip.value?.code
    if (!code || !pass || !isMember.value) return

    const from = deps.here()
    if (from === null || trip.value?.sharedPlan == null) {
      // Nowhere to route from, or to. Not an error: the device simply has not said where it is
      // yet, or the group has no plan.
      dropRoute()
      return
    }

    const seq = ++routeSeq
    routing.value = true
    try {
      const next = await deps.api.memberRoute(code, pass, {
        origin: from,
        mode: deps.travelMode(),
        localTime: deps.localTime(),
        ...(stopIndex === undefined ? {} : { stopIndex }),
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
      fail(err, 'route', () => routeToStop(stopIndex))
    } finally {
      if (seq === routeSeq) routing.value = false
    }
  }

  /** There is nothing to go to any more, so neither is there a way to it, or a complaint about it. */
  function dropRoute(): void {
    routeSeq++
    route.value = null
    routing.value = false
    works('route')
  }

  /** Collapses the panel. The trip stays open and the pins keep moving. */
  function hidePanel(): void {
    panelHidden.value = true
  }

  function showPanel(): void {
    panelHidden.value = false
    // Worth a request here: the tab may have been in the background, where browsers throttle
    // timers to about once a minute, so the picture on screen could be a minute old.
    void refresh()
  }

  /**
   * Leaves the trip *view*: used when the trip is gone, or after leaving or ending it. This does
   * stop the pins, because there is no longer a trip to draw.
   */
  function close(): void {
    wanted = false
    stopWatching()
    stopRefreshing()
    dropRoute()
    trip.value = null
    pass = null
    panelHidden.value = false
    // `notice` is deliberately left alone: ending a trip is the one case where something has to
    // survive the close and tell the person what happened to the map they were just watching.
  }

  function dismissNotice(): void {
    notice.value = null
  }

  /**
   * The trip was ended while we were in it. Says so by name, because "this trip has ended" on
   * its own is thin when someone is holding a phone that was showing a map a second ago.
   */
  function noteEnded(code: string | null): void {
    const open = trip.value !== null && trip.value.code === code
    const name = open ? trip.value?.name : myTrips.value.find((t) => t.code === code)?.name
    notice.value = name
      ? `“${name}” has ended. The host closed it, and everyone’s pins are gone.`
      : 'That trip has ended. The host closed it, and everyone’s pins are gone.'
    trouble.value = null
    // The pass is kept. It opens nothing any more, but it is how the API knows to say "ended"
    // rather than "no such trip", so the same address does not turn into an invitation later.
    if (open) close()
    void loadMyTrips()
  }

  // ---- sharing where you are ----------------------------------------------------

  async function startSharing(): Promise<void> {
    if (!trip.value || !pass || stopFix) return
    trouble.value = null
    wanted = true
    startWatching()
  }

  /**
   * Back on screen: goes on with what the person turned on, and never with anything else. The
   * switch may have been on before a reload, or on another device; that is not this page's to
   * start again.
   */
  function resumeSharing(): void {
    if (!wanted || !trip.value || !pass || stopFix) return
    startWatching()
  }

  function startWatching(): void {
    sharing.value = true
    awaitingFix.value = true
    let refused = false

    const stop = deps.watchPosition(
      (fix) => {
        latest = fix
        // Send the first one at once rather than waiting out the interval: the point of
        // turning this on is appearing on the map, and five seconds of nothing reads as broken.
        if (awaitingFix.value) void flush()
      },
      (err) => {
        const code = positionErrorCode(err)

        // "Not within my time limit" is an answer, not the end of the watch: the browser keeps
        // it running and reports as soon as the device has something. Giving up on a first
        // fix is the deadline's job below, in words that say what happened. Once there is a
        // fix, a device with nothing new to say has not moved.
        if (code === POSITION_TIMED_OUT) return

        // "Cannot tell right now": a tunnel, a lift, a phone between masts. The watch carries
        // on, but the last fix is no longer one to keep sending as though it were current.
        if (code === POSITION_UNAVAILABLE) {
          latest = null
          return
        }

        // A refusal, or a browser with no way to ask. Nothing more will come, so say which.
        // Neither is a fault in Odyssey, and "something went wrong, reload" would send the
        // person round the same loop.
        refused = true
        trouble.value = { message: code === POSITION_DENIED ? LOCATION_NOT_ALLOWED : LOCATION_NOT_SUPPORTED, about: 'position' }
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

    // Permission granted with no position forthcoming is silent by design in the browser, so
    // it needs its own deadline — otherwise the switch lies.
    fixDeadline = deps.setTimeout(() => {
      // With a position in hand it is the connection that is in the way, and `flush` says so.
      if (!awaitingFix.value || latest !== null) return
      trouble.value = { message: NO_POSITION_IN_TIME, about: 'position', again: startSharing }
      // "Nothing was shared" has to be so: an older position may still be on everyone's map.
      if (you.value !== null && you.value.position !== null) {
        void withdraw()
        return
      }
      wanted = false
      stopWatching()
    }, FIRST_FIX_DEADLINE_MS)
  }

  async function flush(): Promise<void> {
    const code = trip.value?.code
    if (!code || !pass || !latest || sending) return
    const request = send(code, pass, latest).finally(() => {
      if (sending === request) sending = null
    })
    sending = request
    await request
  }

  async function send(code: string, held: string, position: { lat: number, lng: number, accuracyM?: number }): Promise<void> {
    const asOf = changes
    try {
      const answer = await deps.api.putPosition(code, held, position)
      if (pass !== held) return
      show(answer.trip, held, asOf)
      changes++
      // Turned off, refused or hidden while this was on its way: what is said now is about that.
      if (!sharing.value) return
      works('position')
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
    wanted = false
    stopWatching()
    if (!code || !held) return
    erasing.value = true
    try {
      const answer = await takeOffMap(code, held)
      if (pass !== held) return
      changes++
      show(answer.trip, held)
    } catch (err) {
      if (pass !== held) return
      if (isEnded(err)) noteEnded(code)
      else fail(err, 'action', stopSharing)
    } finally {
      erasing.value = false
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
    latest = null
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
    refreshTimer = deps.setInterval(() => void refresh(), REFRESH_INTERVAL_MS)
  }

  function stopRefreshing(): void {
    if (refreshTimer !== null) {
      deps.clearInterval(refreshTimer)
      refreshTimer = null
    }
  }

  async function refresh(): Promise<void> {
    const code = trip.value?.code
    const held = pass
    if (!code || !held) return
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

      deps.passes.write(code, null)
      close()
      fail(err, 'action')
    }
  }

  return {
    account, trip, myTrips, sharing, awaitingFix, stillOnMap, busy, error, canRetry, notice, joining, opening, providers, panelHidden,
    route, routing, isMember, sharedStops, routePath, left,
    isSignedIn, members, pins, you,
    signIn, restore, signOut, deleteAccount,
    create, open, join, cancelJoining, leave, end, close, hidePanel, showPanel, dismissNotice, retry, dismissError,
    sharePlan, unsharePlan, createAround, routeToStop, rejoin, forgetLeftTrip,
    startSharing, stopSharing, stopWatching, resumeSharing, refresh,
  }
}

export type GroupTrip = ReturnType<typeof createGroupTrip>
