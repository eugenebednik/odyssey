import { defineStore } from 'pinia'
import { onScopeDispose } from 'vue'
import { browserDeps } from '~/lib/browserDeps'
import { createPlanner } from '~/lib/planner'

// The state machine itself lives in lib/planner.ts (testable without Nuxt); this only wires
// it to the browser and the runtime config.
export const usePlannerStore = defineStore('planner', () => {
  const config = useRuntimeConfig()
  const planner = createPlanner(browserDeps(config.public.apiBase))

  // The pin follows the person while Odyssey is on screen and stops the moment it is not —
  // the same rule as sharing in a group trip, and for the same reason: a phone in a pocket
  // should not be running the GPS.
  if (typeof document !== 'undefined') {
    const onVisibility = () => {
      if (document.visibilityState === 'hidden') planner.stopFollowing()
      else if (planner.locSource.value === 'device' && planner.loc.value) planner.startFollowing()
    }
    document.addEventListener('visibilitychange', onVisibility)
    window.addEventListener('pagehide', planner.stopFollowing)
    onScopeDispose(() => {
      document.removeEventListener('visibilitychange', onVisibility)
      window.removeEventListener('pagehide', planner.stopFollowing)
    })
  }

  return planner
})
