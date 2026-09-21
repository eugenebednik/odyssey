import { defineStore } from 'pinia'
import { browserDeps } from '~/lib/browserDeps'
import { createPlanner } from '~/lib/planner'

// The state machine itself lives in lib/planner.ts (testable without Nuxt); this only wires
// it to the browser and the runtime config.
export const usePlannerStore = defineStore('planner', () => {
  const config = useRuntimeConfig()
  return createPlanner(browserDeps(config.public.apiBase))
})
