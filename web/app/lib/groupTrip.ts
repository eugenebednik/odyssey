import { computed, ref, shallowReactive, shallowRef } from 'vue'
import type { Account, AppleConfirmation, MemberRoute, ReportReason, SignInResponse, TravelMode, Trip, TripAnswer, TripMember, TripPlan, TripResponse, TripStop } from '~/types/api'
import { directionsUrl, roughDistance, travelText, unitFor, type Units } from '~/utils/format'
import { datePart, formatClock, formatClockRange, formatDate, hasPassed, isTimeZone, joinLocalTime, timePart, toLocalTime, tomorrowMorning, type TimeFormat } from '~/utils/time'
import type { ApiClient } from './apiClient'
import { ApiError, canRetry as canHelpToRepeat, describeError } from './apiClient'
import { dayHasPassed, lastDays, nextStopIndex } from './dayPlan'
import type { Message, PermissionState, When } from './planner'
import { decodePolyline } from './polyline'
import { distanceMeters } from './radar'

/**
 * Group trips: signing in, hosting, joining by link, and putting yourself on the map.
 *
 * Kept out of any component so it can be tested without a browser, the same way planner.ts is.
 * Everything that touches the outside world — the API, geolocation, timers, storage — arrives
 * through `deps`.
 *
 * Three behaviours here are promises rather than implementation details, and the privacy policy
 * says them out loud:
 *
 *  - Sharing only runs while Odyssey is actually on screen. `offScreen` is called the moment
 *    the page is hidden, so a phone in a pocket is not quietly reporting its position. Back on
 *    screen it goes on (`backOnScreen`), but only when the person turned it on since the page
 *    was loaded: a reload never starts it.
 *  - Switching sharing off erases the position server-side rather than just stopping the sends.
 *  - The moment the trip is over nobody is on the map any more, and nothing is sent: by itself, on
 *    any page, with or without a signal. Only the person's own hand turns it on again.
 */

type Fix = { lat: number, lng: number, accuracyM?: number }
/** A trip as this browser remembers it: enough for a line with its name, and nothing that opens it. */
export interface KnownTrip {
  code: string
  name: string
  /** The moment it is over. From then on nobody is in the middle of it, also when there is no signal to ask with. */
  endsAt?: string
}

export interface TripDeps {
  api: Pick<ApiClient,
    'signIn' | 'signOut' | 'me' | 'deleteAccount' | 'isSignedIn' | 'signInProviders' | 'loadSignInProviders' |
    'createTrip' | 'changeLastDay' | 'report' | 'dismissReports' | 'setBlocked' | 'removeMember' | 'openInvite' | 'myTrips' | 'joinTrip' | 'tripIsOpen' | 'trip' | 'putPosition' | 'stopSharing' | 'leaveTrip' | 'endTrip' |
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
  /** The trips this browser is in, the one opened last first, so that neither a reload nor another trip loses the way back. */
  openTrips: { read: () => KnownTrip[], write: (trips: KnownTrip[]) => void }
  /** Where this device is, for the way to the group. Null until there is a fix. */
  here: () => { lat: number, lng: number } | null
  /** Walk or drive, as the planner has it: what a member starts with. */
  travelMode: () => TravelMode
  timeFormat: () => TimeFormat
  units: () => Units
  now: () => Date
  /** The zone this device is in. */
  zone: () => string
  /** The one message strip of the page. */
  tell: (message: Message) => void
  /** Signing out hands the browser to whoever is next: the day in it goes too, in every tab. */
  forgetDay: () => void
  /** Shows a trip's page. */
  visit?: (code: string) => void
  /** Shows what was reported: a person, or with null the day. */
  lookInto?: (code: string, memberId: string | null) => void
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
/** Longer than this, a time says less than how far away somebody is. */
const FAR_MINUTES = 180
const MESSAGE_SECONDS = 6
/** Long enough to read which day took the place of which, and to take it back. */
const UNDO_SECONDS = 12
/** A browser counts a wait in 32 bits. A longer one would be over at once. */
const LONGEST_WAIT_MS = 2 ** 31 - 1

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
const SEEN_NOW: Said = { text: 'The group sees this day now.' }
const OFF_AT_THE_END = "The trip is over, so you're off the map."
/** It goes on again, and was over in between. */
const OFF_SINCE_THE_END = "The trip was over, so you're off the map."
/** This long after a trip its host is still offered to go on with the same people. */
const GOES_ON_WITHIN_MS = 7 * 86_400_000

/**
 * This person's place in one trip, and what is under way about their position there. The server can hand
 * out a new pass for it while a question is on its way. After another trip was opened it lives on until
 * they are off the map of this one.
 */
interface Seat {
  readonly code: string
  pass: string
  /** The position on its way to the server. One at a time. */
  sending: Promise<void> | null
  /** The position on its way off the map. The same. */
  withdrawing: Promise<void> | null
  /** Turned off, but the server has not taken the position away yet. Tried again until it has. */
  stuck: boolean
  /** The name of the trip whose map they were on when they went on to another one. */
  shownIn?: string
}
const newSeat = (code: string, pass: string): Seat => shallowReactive({ code, pass, sending: null, withdrawing: null, stuck: false })

/** What there is to say about something this person did, and the way to take it back. */
interface Said { text: string; undo?: () => void; action?: Message['action'] }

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

const says = (err: unknown, ...codes: string[]) => err instanceof ApiError && codes.includes(err.code)
const isEnded = (err: unknown) => says(err, 'trip_ended')
/** The pass opens nothing any more: the trip is gone, or this person is no longer in it. */
const isOut = (err: unknown) => says(err, 'trip_not_found', 'not_a_member')
/** The pass is good and the trip goes on, but they are not in it. With a 401 it is the pass that is bad. */
const isRemoved = (err: unknown) => says(err, 'not_a_member') && (err as ApiError).status === 404

export function createGroupTrip(deps: TripDeps) {
  const account = ref<Account | null>(null)
  /** Deleting the account starts with Apple asking once more who this is, so that its sign-in ends there as well. */
  const confirmsWithApple = ref(false)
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
  const seat = shallowRef<Seat | null>(null)
  const stuck = computed(() => seat.value !== null && seat.value.stuck)
  /** A position is being taken off the map right now. */
  const switching = computed(() => seat.value !== null && seat.value.withdrawing !== null)
  /** When a position of this page last reached the server, and when the server last told us anything. */
  const reachedAt = ref<number | null>(null)
  const heardAt = ref(0)
  /** That was too long ago for anybody's position: an old pin sends the group to the wrong place. */
  const lost = ref(false)
  /** The time, by the server's clock: this device's may be wrong, and a trip is over for everybody at once. */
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
  /** The trip that is gone was still going on, so it was the host who ended it. */
  const endedByHost = ref(false)
  /** The trip goes on, without this person: the host has removed them, or they have left it on another device. */
  const removed = ref(false)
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
  /** The trips this browser is in, the one opened last first. They stay after a reload, until they are left or over. */
  const known = ref<KnownTrip[]>([])

  /** Places in trips that are not open any more, on whose maps this person may still be. */
  const behind = new Set<Seat>()
  let behindTimer: number | null = null
  /** So many milliseconds the server's clock is ahead of this device's. */
  let ahead = 0
  /** The page is not on screen. */
  let away = false
  /** Back on screen, and the server is being asked: what it says counts, and not what this page remembers. */
  let waking: object | null = null
  /**
   * The server has said nothing since the page was away, or since before the trip was due to end. Nobody is
   * told where this device is until it has, and what was turned on here is neither used nor turned off.
   */
  let silent = false
  let stopFix: (() => void) | null = null
  let refreshTimer: number | null = null
  let pingTimer: number | null = null
  let fixDeadline: number | null = null
  /** Rings at the moment the open trip is over. */
  let endTimer: number | null = null
  const latest = shallowRef<Fix | null>(null)
  /** Counts what this page changed in the trip: a picture asked for before that is out of date. */
  let changes = 0
  /** Counts the ends, and the times the page was away. After one, even the answer to a change says how things were before. */
  let breaks = 0
  /** Counts the trips that were asked for: only the answer for the last one may show itself. */
  let opens = 0
  /** Counts the people at this browser: an answer meant for the one before is dropped. */
  let person = 0
  /** Only the last route asked for counts. */
  let routeSeq = 0
  /** What the route on screen was measured for. */
  let routedFrom: { lat: number, lng: number } | null = null
  let routedTo: number | null = null

  /** Also while nobody could be asked yet whose sign-in it is: it can be used, and there is something to sign out of. */
  const isSignedIn = computed(() => account.value !== null || deps.api.isSignedIn)
  /** Which sign-in providers this deployment can use; learned from the API at session time. */
  const providers = ref<('apple' | 'google')[]>([])
  /** As they are shown: nobody is where they were when the server was last heard from, five minutes ago. */
  const members = computed<TripMember[]>(() => {
    const all = trip.value?.members ?? []
    return lost.value || over.value ? all.map((m) => (m.position === null ? m : { ...m, position: null })) : all
  })
  /** Everyone with something worth drawing — the map shows nothing for the rest. */
  const pins = computed(() => members.value.filter((m) => m.position !== null))
  /** Whoever started the trip, and reads what is reported. */
  const host = computed(() => trip.value?.members.find((m) => m.isHost) ?? null)
  /** After somebody was removed the link lets nobody new in, until the host opens it again. */
  const inviteOpen = computed(() => trip.value?.inviteOpen !== false)
  const you = computed(() => trip.value?.members.find((m) => m.isYou) ?? null)
  /** What the name field of an invite starts with. */
  const inviteName = computed(() => account.value?.displayName ?? '')
  /** Every trip there is something to open of: the ones this account started, and the one that is open. */
  const trips = computed(() => {
    const open = trip.value
    if (open === null) return myTrips.value
    return myTrips.value.some((t) => t.code === open.code) ? myTrips.value.map((t) => (t.code === open.code ? open : t)) : [open, ...myTrips.value]
  })

  const rightNow = () => new Date(deps.now().getTime() + ahead)
  const hasEnded = (known: KnownTrip) => clock.value.getTime() >= Date.parse(known.endsAt ?? '')
  const isOver = (of: Trip) => of.over || hasEnded(of)
  /** The one to come back to. One that goes on comes before one that is over, whichever was opened last. */
  const last = computed(() => known.value.find((one) => !hasEnded(one)) ?? known.value[0] ?? null)
  /** The open trip is over: nobody is on the map, and nobody can be. */
  const over = computed(() => trip.value !== null && isOver(trip.value))
  /** Only by the end this page remembers. The host may have moved it, and the server has not said yet. */
  const unsure = computed(() => over.value && !trip.value!.over)
  /** Everyone is off, and the server has not answered since. It is asked until it has. */
  let unconfirmed = false

  /**
   * What the switch shows is what the server says, not what this page would like: "You're on the
   * map" only while its last answer has the position in it, and is not so old that it no longer has.
   * One that this page does not send is from before it was loaded, and not where they are now.
   */
  const switchState = computed<SwitchState>(() => {
    if (stuck.value) return 'stuck'
    const onMap = you.value !== null && you.value.position !== null && !lost.value
    if (onMap && (wanted.value || switching.value)) return 'on'
    if (wanted.value) return reachedAt.value === null ? 'waiting' : 'paused'
    if (blocked.value) return 'blocked'
    return onMap ? 'old' : 'off'
  })
  /** "4:26 PM": how long the others go on seeing that old position, by the clock of this device. */
  const seenUntil = computed(() => {
    const at = Date.parse(you.value?.position?.at ?? '')
    if (Number.isNaN(at)) return null
    return formatClock(timePart(toLocalTime(new Date(Math.min(at + LOST_AFTER_MS, Date.parse(trip.value!.endsAt))))), deps.timeFormat())
  })
  /** The others see where this person is, or will again with the next signal. The strip on the three steps says so. */
  const isOnMap = computed(() => stuck.value || (wanted.value && (reachedAt.value !== null || (you.value !== null && you.value.position !== null))))

  // ---- the plan, by the clock at its place ---------------------------------------

  const plan = computed<TripPlan | null>(() => trip.value?.sharedPlan?.plan ?? null)
  /** The clock the times on screen are by. Null = not known: then this device's has to do. */
  const zone = computed(() => [plan.value?.timeZone, trip.value?.timeZone].find(isTimeZone) ?? null)
  const nowThere = computed(() => toLocalTime(clock.value, zone.value))
  /** "11 PM": the time there, when this device says another. */
  const clockThere = computed(() => (zone.value === null || nowThere.value === toLocalTime(clock.value, deps.zone()) ? null : formatClock(timePart(nowThere.value), deps.timeFormat())))
  /** The stop the group is at, or due at next. Null = no plan, or all of it is over. */
  const nextIndex = computed(() => (plan.value ? nextStopIndex(plan.value, nowThere.value) : null))
  const cardIndex = computed(() => (picked.value !== null && plan.value?.stops[picked.value] ? picked.value : nextIndex.value))
  /** By the clock alone: looking back at one of its stops does not bring the day back. */
  const dayDone = computed(() => plan.value !== null && nextIndex.value === null)
  /** The day on the trip is done, and it is not the last one. */
  const awaitsNextDay = computed(() => {
    const until = trip.value?.lastDay
    return !!until && !over.value && dayDone.value && (plan.value!.date ?? datePart(nowThere.value)) < until
  })
  /** What "Plan the next day" is for: the morning after the day on the trip. When that has passed, now. */
  const nextWhen = computed<When>(() => {
    const local = tomorrowMorning(joinLocalTime(plan.value?.date ?? datePart(nowThere.value), '00:00'))
    return hasPassed(local, nowThere.value) ? { kind: 'now' } : { kind: 'at', local }
  })
  /** A trip of one's own that has only just been: a later day makes it go on, with the same people. */
  const canGoOn = computed(() => {
    const own = trip.value
    return own !== null && own.youAreHost && own.lastDay !== null && over.value && clock.value.getTime() - Date.parse(own.endsAt) <= GOES_ON_WITHIN_MS
  })
  /**
   * The open trip goes on, also between two of its days. One without a last day goes with its day: it can
   * still be opened, but nobody is in the middle of it. Never while this page is on its map.
   */
  const goesOn = computed(() => {
    const day = plan.value
    if (trip.value === null || over.value) return false
    return trip.value.lastDay !== null || wanted.value || stuck.value || day === null || !dayHasPassed(day, nowThere.value)
  })
  /** "You're in a group trip": the one that is open, or else the last one this browser is in that goes on. */
  const running = computed<KnownTrip | null>(() => {
    const one = goesOn.value ? trip.value : last.value
    if (one === null || (one !== trip.value && (one.code === trip.value?.code || hasEnded(one)))) return null
    return { code: one.code, name: one.name }
  })
  /** The other trips this browser is in and has only the name of. */
  const alsoIn = computed(() => known.value.filter((one) => !hasEnded(one) && !trips.value.some((t) => t.code === one.code)))
  /** The days a trip with this day on it can end on. Which one is today is asked on the clock of the trip. */
  function lastDaysWith(day: TripPlan | null, timeZone: string | null = null) {
    const there = timeZone ?? day?.timeZone
    return lastDays(day, toLocalTime(rightNow(), isTimeZone(there) ? there : deps.zone()))
  }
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
    // Too far to walk or drive to it today, or there is no way at all.
    const far = way !== null && (way.estimated || way.minutes > FAR_MINUTES)
    return {
      stop, index, number: index + 1, isNext: isNextShown.value,
      time: stop.arrive && stop.depart ? `The group is there ${formatClockRange(stop.arrive, stop.depart, deps.timeFormat())}.` : null,
      way: way && (far ? `You're about ${roughDistance(way.distanceMeters, unitFor(deps.units()))} away.` : `${travelText(way.minutes, mode.value)} for you.`),
      far,
      directions: directionsUrl(stop, far ? null : mode.value),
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

  /** That the trip is gone, or over, is news and not a failed request, whatever was asked. False = it is something else. */
  function isNews(err: unknown, code: string, counts = true): boolean {
    if (isEnded(err)) noteEnded(code, counts)
    else if (isOut(err)) noteGone(code, counts, isRemoved(err))
    else if (says(err, 'trip_over')) void (seat.value?.code === code && atTheEnd())
    else return false
    return true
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
      if ((code !== null && isNews(err, code, counts())) || !counts()) return null
      // The client has let go of a sign-in the server no longer takes, so the screen does too.
      if (!deps.api.isSignedIn) account.value = null
      fail(err, 'action', again)
      return null
    } finally {
      busy.value = false
    }
  }

  /**
   * Every answer that carries the trip comes through here, whatever was asked, so a plan that was
   * changed or taken off is noticed no matter which request heard of it first. `asOf` is what
   * `changes` was when it was asked. `mine` = it is what this person just did, so it is no news:
   * `said` is what there is to say about it.
   */
  function show(answer: TripAnswer, held: Seat, asOf = changes, mine = false, said: Said | null = null): void {
    keepPass(held, answer.tripToken)
    // Closed or signed out meanwhile.
    if (seat.value !== held) return
    // Asked before something we have changed since, before the end, or before the page was away. What comes
    // while it is away can be as old: it was held back until the device woke up.
    if (asOf !== changes || away) return
    const before = trip.value
    const wasOnMap = isSeen()
    const next = answer.trip
    trip.value = next
    heard(next)
    // The host may have made it shorter: the end is not only a matter of the clock.
    const ended = over.value
    if (ended) takeEveryoneOff()
    else watchEnd()
    // The server had taken everyone off, and the trip goes on since. That puts nobody back on the map.
    let off: string | null = null
    const wasOver = before !== null && hasEnded(before)
    if (wanted.value && (reachedAt.value !== null || wasOver) && you.value !== null && !you.value.sharing) {
      if (wasOnMap && wasOver) off = OFF_SINCE_THE_END
      switchOff()
    }

    // Sharing is on and the others have lost you all the same: say that it is looking again.
    if (sharing.value && you.value?.position == null) awaitingFix.value = true
    // It has gone by itself, or on another device: there is nothing left to take off.
    if (you.value?.position == null) held.stuck = false
    keepLast()

    if (before !== null && !mine) {
      for (const member of next.members) {
        if (!member.isYou && !before.members.some((m) => m.id === member.id)) tell(`${member.displayName} joined the trip.`)
      }
    }

    // The plan changed under us: the old route goes to the wrong place, or to no place at all.
    const changed = (next.sharedPlan?.setAt ?? null) !== (before?.sharedPlan?.setAt ?? null)
    if (changed) {
      picked.value = null
      dropRoute()
    }
    const news = [off, mine ? said?.text : changed ? dayNews(next, before) : null, next.lastDay !== null && next.lastDay !== before?.lastDay ? `The last day is now ${formatDate(next.lastDay)}.` : null]
    if (before !== null && news.some(Boolean)) tell(news.filter(Boolean).join(' '), mine && (said?.undo || said?.action) ? { undo: said.undo, action: said.action, seconds: UNDO_SECONDS } : {})
    if (ended && wasOnMap && !viewing.value) tell(OFF_AT_THE_END)
    tellReports(next)
    const waited = silent
    silent = false
    unconfirmed = false
    waking = null
    keepRoute()
    if (waited) resumeSharing()
  }

  /** What the host has been told of already, so that each report is said once, also by the first answer after a reload. */
  const toldReports = new Set<string>()
  function tellReports(of: Trip): void {
    if (!of.youAreHost) return
    const about: [id: string | null, name: string, reasons: string[]][] = [
      [null, 'the day', of.sharedPlan?.reports ?? []], ...of.members.map((m): [string, string, string[]] => [m.id, m.displayName, m.reports ?? []]),
    ]
    for (const [id, name, reasons] of about) {
      const news = reasons.map((reason) => `${of.code} ${id} ${reason}`).filter((one) => !toldReports.has(one))
      news.forEach((one) => toldReports.add(one))
      if (news.length > 0) tell(`Somebody reported ${name}.`, { seconds: null, action: { label: 'Look', run: () => deps.lookInto?.(of.code, id) } })
    }
  }

  /** The new pass counts whatever else is in the answer. Not after leaving or signing out: then there is none here any more. */
  function keepPass(held: Seat, next: string | undefined): void {
    if (!next) return
    if (seat.value === held || deps.passes.read(held.code) === held.pass) deps.passes.write(held.code, next)
    held.pass = next
  }

  /** From here on, what was asked before says how things were, and not how they are. */
  function outdate(): void {
    changes++
    breaks++
  }

  /** The answer to something this person did. When it is from before a break, the trip is asked for as it is now. */
  async function took(answer: TripAnswer, held: Seat, since: number, mine: boolean, said: Said | null = null): Promise<void> {
    changes++
    const old = since !== breaks
    show(answer, held, old ? -1 : changes, mine, said)
    if (old && !away && seat.value === held) await refresh(mine, said)
  }

  function dayNews(next: Trip, before: Trip | null): string {
    const day = next.sharedPlan
    if (day === null) return 'The day was taken off the trip.'
    return day.plan.date && day.plan.date !== before?.sharedPlan?.plan.date ? `${day.setBy} added a new day.` : `${day.setBy} changed the day.`
  }

  function heard(from: Trip): void {
    learnTime(from)
    clock.value = rightNow()
    heardAt.value = clock.value.getTime()
    lost.value = false
  }

  const listenForLoss = () => (lost.value = trip.value !== null && rightNow().getTime() - heardAt.value >= LOST_AFTER_MS)

  function learnTime(from: Trip): void {
    const theirs = Date.parse(from.now)
    if (!Number.isNaN(theirs)) ahead = theirs - deps.now().getTime()
  }

  // ---- account ------------------------------------------------------------------

  function signedInAs(me: Pick<SignInResponse, 'account' | 'confirmsWithApple'>): void {
    account.value = me.account
    confirmsWithApple.value = me.confirmsWithApple === true
  }

  async function signIn(provider: 'apple' | 'google', idToken: string, name?: string): Promise<void> {
    await guard(async () => {
      signedInAs(await deps.api.signIn(provider, idToken, name))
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
    if (known.value.length === 0) known.value = deps.openTrips.read()
    // Whether they are over by now. Nobody gets back into one that is.
    if (trip.value === null) clock.value = rightNow()
    if (left.value !== null && Date.parse(left.value.endsAt ?? '') <= rightNow().getTime()) remember(null)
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
    if (held === null) return forgetKnown(code)
    const seq = ++opens
    const since = breaks
    try {
      const found = await deps.api.trip(code, held)
      if (seq === opens) adopt(found, held, since)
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
        if (asker === person) signedInAs(me)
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
    // Of every trip there is a pass for, whatever the switch says: the others may still see where this
    // device was last, and once the passes are gone nobody here can change that.
    const held = [...behind, ...(seat.value ? [seat.value] : [])]
    for (const code of deps.passes.codes()) {
      const pass = deps.passes.read(code)
      if (pass !== null && !held.some((one) => one.code === code)) held.push(newSeat(code, pass))
    }
    forgetPerson()
    deps.forgetDay()
    takeOff(held)
    // The buttons are about to be shown again: take what the client knows by now.
    providers.value = deps.api.signInProviders
  }

  /**
   * The passes go along: a trip joined before signing in is known only to this browser, and the server
   * takes the person out of it in the same step. Everything goes, or nothing does.
   */
  /** Null = it was not deleted, which `error` says. False = Odyssey may still be in the list of apps at Apple. */
  async function deleteAccount(apple?: AppleConfirmation): Promise<boolean | null> {
    const deleted = await guard(async () => {
      const { isSignedIn: signedIn } = deps.api
      const held = [seat.value?.pass, ...deps.passes.codes().map(deps.passes.read)].filter((own) => own != null)
      return await deps.api.deleteAccount([...new Set(held)], apple).catch((err: unknown) => {
        // There is no such account any more: an earlier try got through, and its answer was lost.
        if (!signedIn || !says(err, 'sign_in_required')) throw err
        return true
      })
    }, () => deleteAccount(apple).then(() => {}))
    if (deleted === null) return null
    forgetPerson()
    deps.forgetDay()
    return deleted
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
    setKnown([])
    trouble.value = null
    joining.value = null
    dead.value = false
    ownMode.value = null
  }

  async function loadMyTrips(): Promise<void> {
    const asker = person
    const asOf = changes
    let mine: Trip[]
    try {
      mine = (await deps.api.myTrips()).trips
    } catch {
      // Not reachable: what is known stays. Signed out: nothing to list.
      if (asker === person && !deps.api.isSignedIn) myTrips.value = []
      return
    }
    if (asker !== person) return
    if (mine[0] && asOf === changes && !away && waking === null) {
      learnTime(mine[0])
      clock.value = rightNow()
    }
    myTrips.value = mine
  }

  // ---- hosting and joining ------------------------------------------------------

  /** One without a day yet, and only for today. */
  async function create(name: string): Promise<void> {
    await started(name, lastDaysWith(null).first, null, () => create(name))
  }

  /** The place in it. Null = it could not be started, or another trip has been opened since. */
  async function started(name: string, lastDay: string, day: TripPlan | null, again: () => Promise<void>): Promise<Seat | null> {
    const seq = ++opens
    const since = breaks
    const created = await guard(() => deps.api.createTrip(name, lastDay, day?.timeZone ?? deps.zone()), again)
    if (created === null) return null
    const held = take(seq, created, since) ? seat.value : null
    await loadMyTrips()
    return held
  }

  /** Opens the trip that was asked for. After another one was opened, only its pass is kept. */
  function take(seq: number, answer: TripResponse, since: number): boolean {
    if (seq !== opens) {
      deps.passes.write(answer.trip.code, answer.tripToken)
      return false
    }
    adopt(answer, answer.tripToken, since)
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
    endedByHost.value = false
    removed.value = false
    const again = () => open(code)
    const counts = () => seq === opens
    const since = breaks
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
        adopt(opened.answer, existing, since)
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
    const since = breaks
    const joined = await guard(() => deps.api.joinTrip(code, name).catch((err: unknown) => {
      if (!isOut(err)) throw err
      // It ended while they were typing.
      return null
    }).then((answer) => ({ answer })), () => join(code, name).then(() => {}), code, () => seq === opens)
    if (joined === null) return true
    if (seq === opens) joining.value = null
    if (joined.answer === null) noteGone(code, seq === opens)
    else take(seq, joined.answer, since)
    return true
  }

  /** `since` is what `breaks` was when it was asked for. */
  function adopt({ trip: next, tripToken }: TripAnswer, pass: string, since: number): void {
    // Sharing was turned on for the people in the other trip, not for these: and those do not see them any more.
    if (next.code !== trip.value?.code) {
      const seen = seenBefore(next.code)
      if (seat.value !== null && trip.value !== null && isSeen()) seat.value.shownIn = trip.value.name
      switchOff()
      picked.value = null
      if (seen.length > 0) takeOff(seen)
    }
    dead.value = false
    dropRoute()
    const old = since !== breaks
    // Back in one they are still being taken off: that goes on.
    const held = [...behind].find((one) => one.code === next.code && one.pass === pass) ?? newSeat(next.code, pass)
    behind.delete(held)
    held.pass = tripToken ?? pass
    seat.value = held
    trip.value = next
    // Asked before the end of another one, or before the page was away: it does not know what time it is.
    if (old) clock.value = rightNow()
    else heard(next)
    waking = null
    silent = old || away
    if (you.value?.position == null) held.stuck = false
    deps.passes.write(next.code, held.pass)
    if (next.code === left.value?.code) remember(null)
    startRefreshing()
    if (over.value) takeEveryoneOff()
    else watchEnd()
    keepLast()
    // Opening somebody else's trip, the first question is "where am I supposed to be?" — so it
    // is answered without waiting for a refresh tick or a tap.
    keepRoute()
    tellReports(next)
    if (old && !away) void refresh()
  }

  /**
   * The place in the trip that `code` takes the place of, when the others there may still see this person. Of
   * those that are only remembered from before the page was loaded nobody knows, so they are taken to.
   */
  function seenBefore(code: string): Seat[] {
    const held = seat.value
    if (held !== null) return !over.value && (isSeen() || wanted.value || you.value?.sharing || held.sending || held.withdrawing) ? [held] : []
    return known.value.flatMap((one) => {
      const pass = one.code === code || hasEnded(one) ? null : deps.passes.read(one.code)
      return pass === null ? [] : [newSeat(one.code, pass)]
    })
  }

  /** Already out of it: what was asked for is so, whoever did it. */
  const orAlreadyOut = (err: unknown) => {
    if (!isOut(err)) throw err
  }

  async function leave(): Promise<void> {
    const held = seat.value
    if (!held) return
    const { code } = held
    const { name = code, endsAt } = trip.value ?? {}
    const me = you.value?.displayName ?? inviteName.value
    // Still in it as long as the server has not heard: closing the trip here and dropping the
    // pass would leave them on everyone's map with nothing to leave by.
    if (await guard(() => deps.api.leaveTrip(code, held.pass).catch(orAlreadyOut).then(() => true), leave, code) === null) return
    deps.passes.write(code, null)
    forgetKnown(code)
    // Nobody gets into a trip that is over, so there is no way back to promise.
    if (over.value) {
      close()
      return tell('You left the trip.')
    }
    // Remembered so leaving is reversible from the app rather than only from whoever still has
    // the link. The row and the position are gone from the server either way.
    remember({ code, name, ...(endsAt ? { endsAt } : {}) })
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

  function setKnown(next: KnownTrip[]): void {
    known.value = next
    deps.openTrips.write(next)
  }

  function forgetKnown(code: string): void {
    if (known.value.some((one) => one.code === code)) setKnown(known.value.filter((one) => one.code !== code))
  }

  /** First in the list. Of the others, those that are over by now go. */
  function rememberFirst(next: KnownTrip): void {
    const [first] = known.value
    if (first?.code === next.code && first.endsAt === next.endsAt) return
    setKnown([next, ...known.value.filter((one) => one.code !== next.code && !hasEnded(one))])
  }

  /**
   * The open trip is the one to come back to, until it is over. One without a last day goes with its day,
   * so for this it ends then; and one the host has just made shorter ends before the moment known here.
   */
  function keepLast(): void {
    const { code, name, endsAt } = trip.value!
    const [first] = known.value
    if (goesOn.value) rememberFirst({ code, name, endsAt })
    else if (first?.code !== code || !hasEnded(first)) rememberFirst({ code, name, endsAt: new Date(Math.min(Date.parse(endsAt), clock.value.getTime())).toISOString() })
  }

  async function end(): Promise<void> {
    const held = seat.value
    if (!held) return
    if (await guard(() => deps.api.endTrip(held.code, held.pass).catch(orAlreadyOut).then(() => true), end, held.code) === null) return
    forgetTrip(held.code)
    tell('The trip has ended for everyone.')
    await loadMyTrips()
  }

  /**
   * Starts a trip around a day plan: the thing most people want after planning one.
   *
   * Created and filled in one step rather than making someone start a trip, find it, and come
   * back for the plan. True = the trip is there; its page is the next thing to show.
   */
  async function createAround(name: string, title: string, day: TripPlan, lastDay = lastDaysWith(day).first): Promise<boolean> {
    const held = await started(name, lastDay, day, () => createAround(name, title, day, lastDay).then(() => {}))
    if (held === null) return false
    // Its own page shows it, so there is nothing to say about it.
    await putDay(title, day, null, held)
    return true
  }

  /** The host moves the end of the trip, in either direction, also once it is over. False = it did not work. */
  function changeLastDay(lastDay: string): Promise<boolean> {
    return putLastDay(lastDay, trip.value?.timeZone ?? plan.value?.timeZone ?? deps.zone(), seat.value)
  }

  function putLastDay(lastDay: string, zone: string, to: Seat | null, said: Said | null = null): Promise<boolean> {
    return change((held) => deps.api.changeLastDay(held.code, held.pass, lastDay, zone), () => putLastDay(lastDay, zone, to, said).then(() => {}), said, to)
  }

  /**
   * Puts the day plan on the trip. One plan per trip: adding another replaces it, which is the
   * same thing the API does, so the panel never has to reconcile two. False = it did not work.
   */
  function sharePlan(title: string, day: TripPlan): Promise<boolean> {
    const held = seat.value
    const { sharedPlan: before, lastDay, timeZone } = trip.value ?? {}
    const replaces = before?.plan.date && day.date && before.plan.date !== day.date && !dayDone.value
    if (!replaces) return putDay(title, day, SEEN_NOW, held)
    // The group sees one day at a time, and nobody else has the one that goes: so it can be put back, and
    // the last day with it, or the trip would go on for a day that is not there any more.
    async function putBack(): Promise<void> {
      const back = { text: `The group sees ${formatDate(before!.plan.date!)} again.` }
      if (await putDay(before!.title, before!.plan, back, held) && lastDay && lastDay < day.date!) await putLastDay(lastDay, timeZone ?? deps.zone(), held, back)
    }
    return putDay(title, day, { text: `The group sees ${formatDate(day.date!)} now, instead of ${formatDate(before.plan.date!)}.`, undo: () => void putBack() }, held)
  }

  /** To the trip it was meant for, also when it is tried again and another one is open by then. */
  function putDay(title: string, day: TripPlan, said: Said | null, to: Seat | null): Promise<boolean> {
    // Its clock is what "today" and the end of the trip are read by, so there is always one. A guess
    // never replaces the one the trip has.
    const sent = { ...day, timeZone: day.timeZone ?? trip.value?.timeZone ?? deps.zone() }
    return change((held) => deps.api.sharePlan(held.code, held.pass, title, sent), () => putDay(title, day, said, to).then(() => {}), said, to)
  }

  async function unsharePlan(): Promise<void> {
    await change((held) => deps.api.unsharePlan(held.code, held.pass), unsharePlan, { text: 'The day was taken off the trip.' })
  }

  /** To the person who started the trip. Null = the day on it. False = it did not get there. */
  function report(member: TripMember | null, reason: ReportReason): Promise<boolean> {
    const said = {
      text: `${host.value?.displayName ?? 'Whoever started the trip'} sees this now.`,
      ...(member && !member.blocked ? { action: { label: `Block ${member.displayName}`, run: () => void setBlocked(member, true) } } : {}),
    }
    return change((held) => deps.api.report(held.code, held.pass, member?.id ?? null, reason), () => report(member, reason).then(() => {}), said)
  }

  /** The host has looked at it, and everything is fine. */
  function dismissReports(member: TripMember | null): Promise<boolean> {
    return change((held) => deps.api.dismissReports(held.code, held.pass, member?.id ?? null), () => dismissReports(member).then(() => {}))
  }

  function setBlocked(member: TripMember, blocked: boolean): Promise<boolean> {
    const text = blocked ? `You and ${member.displayName} don't see each other on the map any more.` : `You and ${member.displayName} see each other on the map again.`
    return change((held) => deps.api.setBlocked(held.code, held.pass, member.id, blocked), () => setBlocked(member, blocked).then(() => {}), { text })
  }

  function removeMember(member: TripMember): Promise<boolean> {
    return change((held) => deps.api.removeMember(held.code, held.pass, member.id), () => removeMember(member).then(() => {}), { text: `${member.displayName} is out of the trip.` })
  }

  function openInvite(): Promise<boolean> {
    return change((held) => deps.api.openInvite(held.code, held.pass), () => openInvite().then(() => {}), { text: 'The link lets people in again.' })
  }

  /** Something the person changes in a trip, as a rule the open one. The answer is the trip as it is now. */
  async function change(ask: (held: Seat) => Promise<TripAnswer>, again: () => Promise<void>, said: Said | null = null, held = seat.value): Promise<boolean> {
    if (!held) return false
    const since = breaks
    // What went wrong in a trip that is not open any more is not said on the page of another one.
    const changed = await guard(() => ask(held), again, held.code, () => seat.value === null || seat.value.code === held.code)
    if (changed === null) return false
    await took(changed, held, since, true, said)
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
   * on), or about somewhere this person no longer is. Called often, asks seldom: each is paid for, and
   * says where this person is. So only while the trip's page is open.
   */
  function keepRoute(): void {
    if (!viewing.value || over.value) return
    const from = hereNow()
    if (from === null || cardIndex.value === null || routing.value) return
    if (routedFrom !== null && routedTo === cardIndex.value && distanceMeters(routedFrom, from) < NEW_ROUTE_METERS) return
    void askRoute()
  }

  async function askRoute(): Promise<void> {
    const held = seat.value
    // Just back, and it is not known yet whether there is a trip to go to.
    if (!held || silent) return

    const from = hereNow()
    const to = cardIndex.value
    if (from === null || to === null || plan.value === null || over.value) {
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
      const next = await deps.api.memberRoute(held.code, held.pass, {
        origin: routedFrom,
        mode: mode.value,
        localTime: toLocalTime(rightNow(), zone.value),
        // Always named: the way has to be the way to the stop in the card.
        stopIndex: to,
      })
      if (seq !== routeSeq) return
      route.value = next
      works('route')
    } catch (err) {
      if (seq !== routeSeq || isNews(err, held.code)) return
      // Taken off a moment ago, and we have not heard yet. Nothing went wrong.
      if (says(err, 'no_shared_plan')) {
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
    switchOff()
    stopRefreshing()
    dropRoute()
    trip.value = null
    seat.value = null
    picked.value = null
    blocked.value = false
    waking = null
  }

  /** A trip that is gone is forgotten: no pass, no line in the menu, no "join again". */
  function forgetTrip(code: string): void {
    deps.passes.write(code, null)
    if (left.value?.code === code) remember(null)
    forgetKnown(code)
    myTrips.value = myTrips.value.filter((t) => t.code !== code)
    if (trip.value?.code === code) close()
  }

  /** The trip was deleted while we were in it, or since we last looked. */
  function noteEnded(code: string, counts = true): void {
    const wasOpen = trip.value?.code === code
    const known = trips.value.find((t) => t.code === code)
    forgetTrip(code)
    if (!counts) return
    trouble.value = null
    // Of one that was over, or that nothing is known of, nobody can say that it was the host.
    endedByHost.value = known !== undefined && !isOver(known)
    // Its page has nothing else to show; anywhere else the message is enough.
    removed.value = false
    dead.value = viewing.value
    if (wasOpen || !viewing.value) tell(endedByHost.value ? 'The host ended this trip.' : 'This trip has ended.', { seconds: null })
  }

  /** The link leads nowhere any more, and nobody can say why. */
  function noteGone(code: string, counts = true, goesOnWithoutThem = false): void {
    forgetTrip(code)
    if (!counts) return
    endedByHost.value = false
    removed.value = goesOnWithoutThem
    dead.value = viewing.value
    if (!viewing.value) tell(goesOnWithoutThem ? "You're not in the group trip any more." : 'Your group trip is over.', goesOnWithoutThem ? { seconds: null } : {})
  }

  /** The others see this person, as far as this page knows. */
  const isSeen = () => isOnMap.value || (you.value !== null && you.value.position !== null)

  /**
   * The end this page remembers has come, but it has not heard from the server for a while: it was away, or
   * without a signal. The host may have made the trip longer. Until the server has answered (`worthAsking`)
   * nothing is sent and nobody is shown, and only its answer turns the switch off, or goes on with it.
   */
  function hold(): void {
    silent = true
    stopWatching()
    stopWaiting()
    dropRoute()
    keepLast()
  }

  /** The moment has come, by the server's clock or because it says so itself. Nobody has to be asked for this. */
  async function atTheEnd(): Promise<void> {
    const held = seat.value
    const wasOnMap = isSeen()
    if (held === null) return
    outdate()
    takeEveryoneOff()
    unconfirmed = true
    keepLast()
    // The host may have made it longer a moment ago. That puts nobody back on the map.
    await refresh()
    if (seat.value !== held) return
    if (over.value && wasOnMap && !viewing.value) tell(OFF_AT_THE_END)
    if (!over.value && you.value?.position && !wanted.value) await withdraw()
  }

  /** Nobody is on the map of a trip that is over, and nothing more is sent. */
  function takeEveryoneOff(): void {
    switchOff()
    seat.value!.stuck = false
    dropRoute()
    works('position')
    stopWaiting()
    const open = trip.value!
    trip.value = { ...open, over: true, members: open.members.map((member) => ({ ...member, sharing: false, position: null })) }
  }

  /** To the moment. Should the device sleep through it, `tick` sees it, and so does every position before it is sent. */
  function watchEnd(): void {
    stopWaiting()
    const left = Date.parse(trip.value?.endsAt ?? '') - rightNow().getTime()
    if (left > 0 && !away) endTimer = deps.setTimeout(tick, Math.min(left, LONGEST_WAIT_MS))
  }

  function stopWaiting(): void {
    if (endTimer !== null) deps.clearTimeout(endTimer)
    endTimer = null
  }

  /** The clock moves on, and a trip that is over by now is over here as well. */
  function tick(): void {
    if (waking !== null) return
    clock.value = rightNow()
    listenForLoss()
    if (trip.value === null) return
    if (unsure.value) {
      if (silent || lost.value) hold()
      else void atTheEnd()
    } else {
      keepLast()
      if (!over.value) watchEnd()
    }
  }

  // ---- sharing where you are ----------------------------------------------------

  async function startSharing(): Promise<void> {
    if (!seat.value || stopFix || over.value) return
    trouble.value = null
    wanted.value = true
    blocked.value = false
    seat.value.stuck = false
    reachedAt.value = null
    startWatching()
  }

  /**
   * Back on screen: goes on with what the person turned on, and never with anything else. The
   * switch may have been on before a reload, or on another device; that is not this page's to
   * start again.
   */
  function resumeSharing(): void {
    if (!wanted.value || !seat.value || over.value) return
    // Turned on while the answer was still on its way.
    if (stopFix) void flush()
    else startWatching()
  }

  /** Off screen nobody looks, and nobody is told where this device is. */
  function offScreen(): void {
    away = true
    silent = true
    waking = null
    outdate()
    stopWatching()
    stopWaiting()
  }

  /**
   * Asks at once how things are, and only the answer goes on with what was turned on here (`show`). The
   * trip can have ended meanwhile, or have been made longer: this page's own idea of the end decides nothing.
   * And whose sign-in this is, where there was no connection to ask with.
   */
  async function backOnScreen(): Promise<void> {
    away = false
    outdate()
    listenForLoss()
    const restored = restore()
    if (seat.value === null) return restored
    const turn = (waking = {})
    await refresh()
    if (waking !== turn) return
    waking = null
    tick()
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
    // When the trip is over by now, this stops the watch, and there is no position left to send.
    tick()
    const held = seat.value
    // Sent while the one before is being taken off, it could be on the map in the end though this is off.
    if (!held || !latest.value || silent || held.sending || held.withdrawing) return
    held.sending = send(held, latest.value).finally(() => (held.sending = null))
    await held.sending
  }

  async function send(held: Seat, position: Fix): Promise<void> {
    const asOf = changes
    const since = breaks
    try {
      show(await deps.api.putPosition(held.code, held.pass, position), held, asOf)
      // From before the page was away: it must not make the answer that is being waited for look old.
      if (seat.value !== held || since !== breaks) return
      changes++
      if (wanted.value) reachedAt.value = deps.now().getTime()
      // Turned off, refused or hidden while this was on its way: what is said now is about that.
      if (!sharing.value) return
      works('position')
      awaitingFix.value = false
      clearDeadline()
    } catch (err) {
      if (seat.value !== held || isNews(err, held.code)) return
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

  function switchOff(): void {
    wanted.value = false
    reachedAt.value = null
    stopWatching()
  }

  /** One at a time, and no position is sent meanwhile: whatever was pressed since, the last press counts. */
  function withdraw(held = seat.value): Promise<void> {
    if (held === seat.value) switchOff()
    if (held === null) return Promise.resolve()
    return (held.withdrawing ??= erase(held).finally(() => {
      held.withdrawing = null
      // Turned on again meanwhile.
      if (seat.value === held && wanted.value) void flush()
    }))
  }

  async function erase(held: Seat): Promise<void> {
    const since = breaks
    try {
      // A position still on its way would arrive after the erasing and put them back.
      if (held.sending) await held.sending
      const answer = await deps.api.stopSharing(held.code, held.pass)
      held.stuck = false
      if (seat.value !== held) return keepPass(held, answer.tripToken)
      // Turned on again meanwhile: what this took away was the position from before, and not that press.
      reachedAt.value = null
      await took(answer, held, since, false)
    } catch (err) {
      // Said by the switch itself, and tried again with the next look at the trip. Unless they
      // have turned it on again meanwhile, or are not in it any more.
      if (seat.value !== held) held.stuck = !isEnded(err) && !isOut(err)
      else if (!isNews(err, held.code)) held.stuck = !wanted.value
    }
  }

  /** Off the maps of trips that are not open any more, for as long as it takes. */
  function takeOff(places: Seat[]): void {
    for (const held of places) behind.add(held)
    void takeOffBehind()
  }

  async function takeOffBehind(): Promise<void> {
    await Promise.all([...behind].map((held) => withdraw(held)))
    for (const held of behind) {
      if (held.stuck) continue
      behind.delete(held)
      if (held.shownIn) tell(`You're off the map of ${held.shownIn}.`)
    }
    if (behind.size === 0 || behindTimer !== null) return
    behindTimer = deps.setTimeout(() => {
      behindTimer = null
      void takeOffBehind()
    }, REFRESH_INTERVAL_MS)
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
      // Nobody looks. Only what has to come off the map does not wait.
      if (away) return void (stuck.value && withdraw())
      tick()
      if (worthAsking()) void refresh()
    }, REFRESH_INTERVAL_MS)
  }

  /**
   * A trip that is over is looked at once when the page is loaded and when it is back on screen.
   * In between only while its page is open, or while there is a position to take off the map, or until
   * the server has said that it is over.
   */
  const worthAsking = () => viewing.value || goesOn.value || stuck.value || unsure.value || unconfirmed

  function stopRefreshing(): void {
    if (refreshTimer !== null) {
      deps.clearInterval(refreshTimer)
      refreshTimer = null
    }
    stopWaiting()
  }

  async function refresh(mine = false, said: Said | null = null): Promise<void> {
    const held = seat.value
    // Back on the page, and what a reload could not find for want of a signal may be found now.
    if (!held) return last.value === null ? undefined : findAgain()
    if (waking === null) {
      clock.value = rightNow()
      if (held.stuck) return withdraw()
    }
    const asOf = changes
    try {
      show(await deps.api.trip(held.code, held.pass), held, asOf, mine, said)
      // Whatever the message on screen is about, it is not this: a refresh that works says nothing
      // about a location that is blocked or a plan that could not be shared.
    } catch (err) {
      // Only a trip that is genuinely gone closes the view. Everything else — a blip, a cold
      // start, a 500 — is transient, and the next tick in five seconds will sort it out.
      // Closing on any failure meant one bad request threw someone out of a live trip and
      // deleted the pass that would have let them back in without rejoining.
      if (seat.value !== held || isNews(err, held.code)) return
      // Turned on since the page is back, and no position goes out before this has worked.
      if (silent && sharing.value) fail(err, 'position', () => refresh())
    }
  }

  return {
    // state
    account, confirmsWithApple, trip, myTrips, trips, running, alsoIn, sharing, wanted, switching, switchState, seenUntil, busy, error, errorAbout, canRetry, joining, inviteName, dead, endedByHost, opening, viewing, providers,
    route, routing, mode, left,
    // derived
    isSignedIn, isOnMap, over, isOver, members, pins, you, plan, clockThere, nextIndex, cardIndex, dayDone, awaitsNextDay, nextWhen, canGoOn, lastDaysWith, card, stopRows, canTakeOff, routePath, host, inviteOpen, removed,
    // events
    signIn, restore, loadMyTrips, signOut, forgetPerson, deleteAccount, create, createAround, changeLastDay, open, isOpen, join, leave, rejoin, end, leaveView, sharePlan, unsharePlan, report, dismissReports, setBlocked, removeMember, openInvite,
    showStop, setMode, keepRoute, startSharing, stopSharing, offScreen, backOnScreen, permissionChanged, refresh, retry, dismissError,
  }
}
