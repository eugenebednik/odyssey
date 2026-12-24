import { defineStore } from 'pinia'
import { getCurrentScope, onScopeDispose } from 'vue'
import { useRouter } from 'vue-router'
import { browserDeps, onChangedElsewhere, onForgottenElsewhere } from '~/lib/browserDeps'
import { createPlanner } from '~/lib/planner'
import { browserTrail } from '~/lib/trail'

const TICK_MS = 10_000

/**
 * The state machine itself lives in lib/planner.ts (testable without Nuxt); this only wires it to
 * the browser and the runtime config.
 *
 * Nothing happens until a page calls `start()`, once it is mounted. On a server, where one process
 * answers many people, the store is only ever its empty beginning.
 */
export const usePlannerStore = defineStore('planner', () => {
  const config = useRuntimeConfig()
  const planner = createPlanner(browserDeps(config.public.apiBase, browserTrail(useRouter())))

  // Whoever calls `start()` is a page, and pages go. What it starts belongs to the store.
  const scope = getCurrentScope()!
  const start = () => scope.run(begin)

  function begin() {
    if (planner.ready.value) return
    planner.start()

    let clock: number | undefined
    const visible = () => {
      planner.backOnScreen()
      clearInterval(clock)
      clock = window.setInterval(() => planner.tick(), TICK_MS)
      if (planner.placeSource.value === 'device' && planner.here.value) planner.follow()
    }
    // The pin follows the person while Odyssey is on screen and stops the moment it is not — the
    // same rule as sharing in a group trip, and for the same reason: a phone in a pocket should
    // not be running the GPS.
    const hidden = () => {
      clearInterval(clock)
      planner.offScreen()
      planner.unfollow()
    }
    const onVisibility = () => (document.visibilityState === 'hidden' ? hidden() : visible())
    document.addEventListener('visibilitychange', onVisibility)
    window.addEventListener('pagehide', hidden)
    window.addEventListener('pageshow', visible)
    // Somebody signed out in another tab. What this one has in memory was theirs too.
    const stops = [onForgottenElsewhere(planner.forgetDay), onChangedElsewhere(planner.changedElsewhere)]
    onVisibility()
    onScopeDispose(() => {
      hidden()
      document.removeEventListener('visibilitychange', onVisibility)
      window.removeEventListener('pagehide', hidden)
      window.removeEventListener('pageshow', visible)
      for (const stop of stops) stop()
    })
  }

  return { ...planner, start }
})
