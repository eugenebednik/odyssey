import { defineStore } from 'pinia'
import { computed, getCurrentScope, onScopeDispose, ref, shallowRef, watch } from 'vue'
import { useRouter } from 'vue-router'
import { browserApi, browserDayStore, leftTrips, onForgottenElsewhere, openTrips, tripPasses, watchDevicePosition } from '~/lib/browserDeps'
import { sharedDayFrom } from '~/lib/dayPlan'
import { createGroupTrip } from '~/lib/groupTrip'
import { usePlannerStore } from '~/stores/planner'
import type { TripPlan } from '~/types/api'
import { deviceZone } from '~/utils/time'

/** What a trip is started with: what to call it at first, and the day everybody sees. */
export interface TripStart {
  name: string
  title: string
  plan: TripPlan
  /** Waits, briefly, for the clock at the place: the end of the trip is read by it. `plan` has it then. */
  clock: () => Promise<unknown>
}

/**
 * Wires the group-trip state machine (lib/groupTrip.ts, testable without a browser) to the
 * browser, and enforces the one rule the machine cannot enforce for itself: sharing runs only
 * while Odyssey is on screen.
 *
 * A hidden tab, a locked phone or a switched app all stop the device reporting. That is the
 * difference between "share where I am while I am using this" and background tracking, which
 * Odyssey deliberately does not do. Back on screen it goes on with what was turned on here, and
 * asks at once what the others see by now.
 */
export const useTripStore = defineStore('trip', () => {
  const config = useRuntimeConfig()
  const router = useRouter()
  // Where the person is, what they travel by, how they read a clock, and the page's one message
  // strip: the planner has all four.
  const planner = usePlannerStore()

  const trip = createGroupTrip({
    api: browserApi(config.public.apiBase),
    watchPosition: watchDevicePosition,
    permission: () => planner.permission,
    passes: tripPasses,
    leftTrips,
    openTrip: openTrips,
    here: () => planner.here,
    travelMode: () => planner.mode,
    timeFormat: () => planner.timeFormat,
    units: () => planner.units,
    now: () => new Date(),
    zone: deviceZone,
    tell: planner.tell,
    forgetDay: () => {
      planner.forgetDay()
      browserDayStore.clearEverywhere()
    },
    visit: (code) => void router.push(`/t/${encodeURIComponent(code)}`),
    setInterval: (fn, ms) => window.setInterval(fn, ms),
    clearInterval: (handle) => window.clearInterval(handle),
    setTimeout: (fn, ms) => window.setTimeout(fn, ms),
    clearTimeout: (handle) => window.clearTimeout(handle),
  })

  /**
   * The day a trip would be started with, on a page that shows somebody else's (/p/{id}): it is set
   * while that page is on screen. Null = the planner's own day. Read by SignInSheet and TripNameSheet.
   */
  const startWith = shallowRef<TripStart | null>(null)

  /** "Your day" is on its way to the group, or waits for the clock it goes by. */
  const sendingDay = ref(false)
  /** False = it did not work, which `error` says, or another trip has been opened meanwhile. */
  async function sendDay(): Promise<boolean> {
    const { day, dayTexts } = planner
    const code = trip.trip.value?.code
    if (!day || !dayTexts || sendingDay.value || trip.busy.value) return false
    sendingDay.value = true
    try {
      const zone = await planner.dayZone()
      return trip.trip.value?.code === code && await trip.sharePlan(dayTexts.title, sharedDayFrom(day.response, zone))
    } finally {
      sendingDay.value = false
    }
  }

  // What `start()` sets going belongs to the store, not to the page that happened to call it.
  const scope = getCurrentScope()!
  let started = false

  /** Once, when a page is mounted. Asks who is signed in and finds the trip that was open; it shares nothing. */
  function start(): Promise<void> {
    if (!started) {
      started = true
      scope.run(listen)
    }
    return trip.restore()
  }

  function listen() {
    watch(() => planner.permission, trip.permissionChanged)
    // The way to the group is measured from where they are, so it cannot be asked for until they
    // are somewhere; and again once they are somewhere else.
    watch(() => planner.here, trip.keepRoute)
    // Seeing a trip is reason enough to know the way to it, but not to ask for the location: only
    // where that is allowed already. Afterwards nobody looks where they are, unless the planner's place is
    // just that. Sharing has a watch of its own.
    const needsWay = computed(() => trip.trip.value !== null && trip.viewing.value && !trip.over.value && planner.permission === 'granted')
    const followForWay = () => {
      if (needsWay.value) planner.follow()
      else if (planner.place === null || planner.placeSource !== 'device') planner.unfollow()
    }
    watch(needsWay, followForWay, { immediate: true })
    // What the group sees, for "Send the new day to the group". Only the host is asked to, and only
    // while the trip goes on.
    watch([trip.trip, trip.running], ([open, running]) => {
      planner.groupPlan = open?.youAreHost && running ? { plan: open.sharedPlan?.plan ?? null, lastDay: open.lastDay } : null
    }, { immediate: true })

    // What went wrong is said on the trip's page, or in the sheet it was asked in. Anywhere else (a day
    // sent to the group, "Join again") it goes on the message strip. Only what somebody asked for, which
    // is still being worked on (`busy`) at that moment: a position that is not sent right now would talk
    // over other messages every few seconds.
    watch(trip.error, (error) => {
      if (error === null || !trip.busy.value || trip.viewing.value || planner.sheet !== null) return
      planner.tell({ text: error, seconds: null, retry: trip.canRetry.value ? () => { planner.dismissMessage(); void trip.retry() } : undefined })
    }, { flush: 'sync' })

    // Backgrounding an iPhone fires pagehide rather than visibilitychange in some cases, and coming back
    // fires both: once is enough. A page can also be opened in a tab nobody looks at yet.
    let gone = document.visibilityState === 'hidden'
    const hidden = () => {
      gone = true
      trip.offScreen()
    }
    const visible = () => {
      if (gone) {
        void trip.backOnScreen()
        followForWay()
      }
      gone = false
    }
    const onVisibility = () => (document.visibilityState === 'hidden' ? hidden() : visible())
    document.addEventListener('visibilitychange', onVisibility)
    window.addEventListener('pagehide', hidden)
    window.addEventListener('pageshow', visible)
    const stopListening = onForgottenElsewhere(trip.forgetPerson)
    onScopeDispose(() => {
      document.removeEventListener('visibilitychange', onVisibility)
      window.removeEventListener('pagehide', hidden)
      window.removeEventListener('pageshow', visible)
      stopListening()
    })
  }

  return { ...trip, startWith, start, sendingDay, sendDay }
})
