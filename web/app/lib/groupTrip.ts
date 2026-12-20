import { computed, ref } from 'vue'
import type { Account, MemberRoute, PlanResponse, SavedPlanPayload, Trip, TripMember } from '~/types/api'
import type { ApiClient } from './apiClient'
import { ApiError, describeError } from './apiClient'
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
 *    the page is hidden, so a phone in a pocket is not quietly reporting its position.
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
  passes: { read: (code: string) => string | null, write: (code: string, pass: string | null) => void }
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

export function createGroupTrip(deps: TripDeps) {
  const account = ref<Account | null>(null)
  const trip = ref<Trip | null>(null)
  const myTrips = ref<Trip[]>([])
  const sharing = ref(false)
  /** True between asking to share and the first position actually reaching the server. */
  const awaitingFix = ref(false)
  const busy = ref(false)
  const error = ref<string | null>(null)
  /** Set when a link was opened but no name has been given yet. */
  const joining = ref<string | null>(null)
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

  const isSignedIn = computed(() => account.value !== null)
  /** Which sign-in buttons are worth showing; learned from the API at session time. */
  const providers = ref<('apple' | 'google')[]>([])
  const members = computed<TripMember[]>(() => trip.value?.members ?? [])
  /** Everyone with something worth drawing — the map shows nothing for the rest. */
  const pins = computed(() => members.value.filter((m) => m.position !== null))
  const you = computed(() => members.value.find((m) => m.isYou) ?? null)

  function fail(err: unknown): void {
    error.value = describeError(err).message
  }

  /** Which code the call in flight is about: a 410 does not carry one. */
  let endedCode: string | null = null

  async function guard<T>(run: () => Promise<T>): Promise<T | null> {
    busy.value = true
    error.value = null
    try {
      return await run()
    } catch (err) {
      // An ended trip is news, not a failed request, wherever it surfaces — reopening it from
      // the trip list, sending a position, or the five-second refresh.
      if (ended(err)) {
        noteEnded(endedCode ?? trip.value?.code ?? null)
        return null
      }
      fail(err)
      return null
    } finally {
      busy.value = false
      endedCode = null
    }
  }

  function ended(err: unknown): boolean {
    return err instanceof ApiError && err.code === 'trip_ended'
  }

  // ---- account ------------------------------------------------------------------

  async function signIn(provider: 'apple' | 'google', idToken: string, name?: string): Promise<void> {
    await guard(async () => {
      account.value = await deps.api.signIn(provider, idToken, name)
      await loadMyTrips()
    })
  }

  /** Picks up a session kept from a previous visit, quietly — a failure just means signed out. */
  async function restore(): Promise<void> {
    // The provider list comes with an anonymous session. A visit that starts signed in never asks
    // for one by itself, so it is asked for here: otherwise signing out would find the list empty
    // and the panel would say that signing in is not set up on this deployment.
    try {
      providers.value = await deps.api.loadSignInProviders()
    } catch {
      // The API cannot be reached: no buttons for now, which is the honest answer.
    }

    if (!deps.api.isSignedIn) return
    try {
      account.value = (await deps.api.me()).account
      await loadMyTrips()
    } catch {
      account.value = null
    }
  }

  function signOut(): void {
    deps.api.signOut()
    account.value = null
    myTrips.value = []
    // The buttons are about to be shown again: take what the client knows by now.
    providers.value = deps.api.signInProviders
  }

  async function deleteAccount(): Promise<void> {
    await guard(async () => {
      await deps.api.deleteAccount()
      stopWatching()
      account.value = null
      myTrips.value = []
      trip.value = null
      pass = null
    })
  }

  async function loadMyTrips(): Promise<void> {
    try {
      myTrips.value = (await deps.api.myTrips()).trips
    } catch {
      myTrips.value = []
    }
  }

  // ---- hosting and joining ------------------------------------------------------

  async function create(name: string): Promise<void> {
    await guard(async () => {
      const created = await deps.api.createTrip(name)
      adopt(created.trip, created.tripToken)
      await loadMyTrips()
    })
  }

  /**
   * Opening a share link, or reopening one of your own trips.
   *
   * A pass held on this device rejoins silently. Without one, someone signed in is rejoined
   * under their account name rather than being asked for one — the API hands a signed-in
   * person their existing membership back, so a host does not get asked to join their own
   * trip, and returning on a second device does not add a second pin. Only a guest with no
   * account and no pass has to say what to call them.
   */
  async function open(code: string): Promise<void> {
    notice.value = null
    const existing = deps.passes.read(code)

    if (existing !== null) {
      endedCode = code
      const opened = await guard(() => deps.api.trip(code, existing))
      if (opened !== null) {
        adopt(opened.trip, existing)
        return
      }
      // Ended means ended: there is nothing to rejoin, and trying would only replace a clear
      // explanation with "that trip link is not valid any more".
      if (notice.value !== null) return
      // Otherwise the pass is dead; fall through and start again.
      deps.passes.write(code, null)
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
    await guard(async () => {
      const joined = await deps.api.joinTrip(code, displayName)
      adopt(joined.trip, joined.tripToken)
      joining.value = null
    })
  }

  function adopt(next: Trip, tripToken: string): void {
    trip.value = next
    pass = tripToken
    deps.passes.write(next.code, tripToken)
    sharing.value = next.members.find((m) => m.isYou)?.sharing ?? false
    if (next.code === left.value?.code) remember(null)
    startRefreshing()
    // Opening somebody else's trip, the first question is "where am I supposed to be?" — so it
    // is answered without waiting for a refresh tick or a tap.
    if (isMember.value && next.sharedPlan !== null) void routeToStop()
  }

  async function leave(): Promise<void> {
    const code = trip.value?.code
    if (!code || !pass) return
    const name = trip.value?.name ?? code
    await guard(() => deps.api.leaveTrip(code, pass as string))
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
    if (!code || !pass) return
    await guard(() => deps.api.endTrip(code, pass as string))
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
    const created = await guard(() => deps.api.createTrip(title))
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
    const code = trip.value?.code
    if (!code || !pass) return
    endedCode = code
    const shared = await guard(() => deps.api.sharePlan(code, pass as string, title, plan))
    if (shared !== null) trip.value = shared.trip
  }

  async function unsharePlan(): Promise<void> {
    const code = trip.value?.code
    if (!code || !pass) return
    endedCode = code
    const cleared = await guard(() => deps.api.unsharePlan(code, pass as string))
    if (cleared !== null) trip.value = cleared.trip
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
    if (!code || !pass || !isMember.value || trip.value?.sharedPlan == null) return

    const from = deps.here()
    if (from === null) {
      // Nowhere to route from. Not an error: the device simply has not said where it is yet.
      route.value = null
      return
    }

    routing.value = true
    try {
      route.value = await deps.api.memberRoute(code, pass, {
        origin: from,
        mode: deps.travelMode(),
        localTime: deps.localTime(),
        ...(stopIndex === undefined ? {} : { stopIndex }),
      })
      error.value = null
    } catch (err) {
      if (ended(err)) {
        noteEnded(code)
        return
      }
      // A route that failed is not worth throwing someone out of a trip for; the stops are
      // still on the map and the next attempt is a tap away.
      fail(err)
    } finally {
      routing.value = false
    }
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
    stopWatching()
    stopRefreshing()
    trip.value = null
    pass = null
    sharing.value = false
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
    const name = trip.value?.name
    notice.value = name
      ? `“${name}” has ended. The host closed it, and everyone’s pins are gone.`
      : 'That trip has ended. The host closed it, and everyone’s pins are gone.'
    error.value = null
    if (code !== null) deps.passes.write(code, null)
    close()
    void loadMyTrips()
  }

  // ---- sharing where you are ----------------------------------------------------

  async function startSharing(): Promise<void> {
    if (!trip.value || !pass || stopFix) return
    sharing.value = true
    awaitingFix.value = true
    error.value = null

    stopFix = deps.watchPosition(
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
        error.value = code === POSITION_DENIED ? LOCATION_NOT_ALLOWED : LOCATION_NOT_SUPPORTED
        void stopSharing()
      },
    )

    // Sent on a timer rather than on every fix: a phone can report many times a second, and
    // the map does not move meaningfully between them.
    pingTimer = deps.setInterval(() => void flush(), PING_INTERVAL_MS)

    // Permission granted with no position forthcoming is silent by design in the browser, so
    // it needs its own deadline — otherwise the switch lies.
    fixDeadline = deps.setTimeout(() => {
      if (!awaitingFix.value) return
      stopWatching()
      error.value = NO_POSITION_IN_TIME
    }, FIRST_FIX_DEADLINE_MS)
  }

  async function flush(): Promise<void> {
    const code = trip.value?.code
    if (!code || !pass || !latest) return
    try {
      trip.value = (await deps.api.putPosition(code, pass, latest)).trip
      awaitingFix.value = false
      clearDeadline()
    } catch (err) {
      if (ended(err)) {
        noteEnded(code)
        return
      }
      fail(err)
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
    const code = trip.value?.code
    stopWatching()
    if (!code || !pass) return
    try {
      trip.value = (await deps.api.stopSharing(code, pass)).trip
    } catch (err) {
      fail(err)
    }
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
    if (!code || !pass) return
    try {
      const before = trip.value?.sharedPlan?.setAt ?? null
      trip.value = (await deps.api.trip(code, pass)).trip
      // A refresh that works clears a complaint from one that did not.
      error.value = null

      // The host changed the plan under us: the old route goes to the wrong place.
      const after = trip.value?.sharedPlan?.setAt ?? null
      if (isMember.value && after !== before) void routeToStop()
    } catch (err) {
      // Only a trip that is genuinely gone closes the view. Everything else — a blip, a cold
      // start, a 500 — is transient, and the next tick in five seconds will sort it out.
      // Closing on any failure meant one bad request threw someone out of a live trip and
      // deleted the pass that would have let them back in without rejoining.
      if (ended(err)) {
        noteEnded(code)
        return
      }

      const gone = err instanceof ApiError && (err.code === 'trip_not_found' || err.code === 'not_a_member')
      if (!gone) return

      fail(err)
      deps.passes.write(code, null)
      close()
    }
  }

  return {
    account, trip, myTrips, sharing, awaitingFix, busy, error, notice, joining, providers, panelHidden,
    route, routing, isMember, sharedStops, routePath, left,
    isSignedIn, members, pins, you,
    signIn, restore, signOut, deleteAccount,
    create, open, join, cancelJoining, leave, end, close, hidePanel, showPanel, dismissNotice,
    sharePlan, unsharePlan, createAround, routeToStop, rejoin, forgetLeftTrip,
    startSharing, stopSharing, stopWatching, refresh,
  }
}

export type GroupTrip = ReturnType<typeof createGroupTrip>
