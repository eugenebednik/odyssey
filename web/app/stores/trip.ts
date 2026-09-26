import { defineStore } from 'pinia'
import { onScopeDispose } from 'vue'
import { ApiClient } from '~/lib/apiClient'
import { tripPasses, watchDevicePosition } from '~/lib/browserDeps'
import { createGroupTrip } from '~/lib/groupTrip'

/**
 * Wires the group-trip state machine (lib/groupTrip.ts, testable without a browser) to the
 * browser, and enforces the one rule the machine cannot enforce for itself: sharing runs only
 * while Odyssey is on screen.
 *
 * A hidden tab, a locked phone or a switched app all stop the device reporting. That is the
 * difference between "share where I am while I am using this" and background tracking, which
 * Odyssey deliberately does not do.
 */
export const useTripStore = defineStore('trip', () => {
  const config = useRuntimeConfig()
  const api = new ApiClient({ baseUrl: config.public.apiBase })

  const trip = createGroupTrip({
    api,
    watchPosition: watchDevicePosition,
    passes: tripPasses,
    setInterval: (fn, ms) => window.setInterval(fn, ms),
    clearInterval: (handle) => window.clearInterval(handle),
    setTimeout: (fn, ms) => window.setTimeout(fn, ms),
    clearTimeout: (handle) => window.clearTimeout(handle),
  })

  if (typeof document !== 'undefined') {
    const onVisibility = () => {
      if (document.visibilityState === 'hidden') trip.stopWatching()
    }
    document.addEventListener('visibilitychange', onVisibility)
    // Backgrounding an iPhone fires pagehide rather than visibilitychange in some cases.
    window.addEventListener('pagehide', trip.stopWatching)
    onScopeDispose(() => {
      document.removeEventListener('visibilitychange', onVisibility)
      window.removeEventListener('pagehide', trip.stopWatching)
    })
  }

  return trip
})
