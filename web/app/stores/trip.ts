import { defineStore } from 'pinia'
import { onScopeDispose, watch } from 'vue'
import { browserApi, leftTrips, tripPasses, watchDevicePosition } from '~/lib/browserDeps'
import { createGroupTrip } from '~/lib/groupTrip'
import { usePlannerStore } from '~/stores/planner'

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
  // Where the person is, what they travel by, and what time it is where they are standing:
  // the planner already knows all three, and a member's route is asked in exactly those terms.
  const planner = usePlannerStore()

  const trip = createGroupTrip({
    api: browserApi(config.public.apiBase),
    watchPosition: watchDevicePosition,
    passes: tripPasses,
    leftTrips,
    here: () => (planner.loc ? { lat: planner.loc.lat, lng: planner.loc.lng } : null),
    travelMode: () => planner.travelMode,
    localTime: () => planner.localTime,
    setInterval: (fn, ms) => window.setInterval(fn, ms),
    clearInterval: (handle) => window.clearInterval(handle),
    setTimeout: (fn, ms) => window.setTimeout(fn, ms),
    clearTimeout: (handle) => window.clearTimeout(handle),
  })

  /**
   * A member's route is measured from where they are, so it cannot be asked for until they are
   * somewhere. Opening an invite link before the location is known is the ordinary case — the
   * gate is still up — and without this the card sat on "Odyssey needs to know where you are"
   * long after it did.
   */
  watch(
    () => [planner.loc?.lat, planner.loc?.lng, planner.travelMode] as const,
    ([lat, lng]) => {
      if (lat === undefined || lng === undefined || !trip.isMember.value) return
      void trip.routeToStop(trip.route.value?.stop.index)
    },
  )

  if (typeof document !== 'undefined') {
    const onVisibility = () => {
      if (document.visibilityState === 'hidden') {
        trip.stopWatching()
        return
      }
      trip.resumeSharing()
      void trip.refresh()
    }
    document.addEventListener('visibilitychange', onVisibility)
    // Backgrounding an iPhone fires pagehide rather than visibilitychange in some cases.
    window.addEventListener('pagehide', trip.stopWatching)
    window.addEventListener('pageshow', trip.resumeSharing)
    onScopeDispose(() => {
      document.removeEventListener('visibilitychange', onVisibility)
      window.removeEventListener('pagehide', trip.stopWatching)
      window.removeEventListener('pageshow', trip.resumeSharing)
    })
  }

  return trip
})
