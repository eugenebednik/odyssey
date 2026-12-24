<script setup lang="ts">
import { computed } from 'vue'
import BottomBar from '~/components/BottomBar.vue'
import { usePlannerStore } from '~/stores/planner'
import { useTripStore } from '~/stores/trip'

// Step 3: the one next thing, as the planner sees it (`mainAction`).
const planner = usePlannerStore()
const trips = useTripStore()

const ICONS = { directions: 'go', directionsBack: 'go', share: 'share', sendToGroup: 'group', stop: undefined, retry: undefined, update: undefined, newDay: undefined } as const
const icon = computed(() => (planner.mainAction ? ICONS[planner.mainAction.kind] : undefined))

const text = computed(() => {
  const next = planner.mainAction!
  if (next.kind === 'retry' && planner.retryIn > 0) return `Try again in ${planner.retryIn} s`
  return next.kind === 'sendToGroup' && trips.sendingDay ? 'Sending the new day' : next.text
})

/** The trip store says how it went. */
function tellGroup() {
  planner.dismissMessage()
  void trips.sendDay()
}

function press() {
  switch (planner.mainAction?.kind) {
    case 'stop': return planner.stop()
    case 'retry': return planner.retry()
    case 'update': return void planner.makeDay()
    case 'newDay': return planner.clearDay()
    case 'share': return planner.openSheet('share')
    case 'sendToGroup': return tellGroup()
    case 'directions': case 'directionsBack': return planner.setOff()
  }
}
</script>

<template>
  <BottomBar
    v-if="planner.mainAction" :action="planner.mainAction.kind" :text="text"
    :detail="planner.mainAction.kind === 'directions' ? planner.mainAction.name : undefined" :href="'url' in planner.mainAction ? planner.mainAction.url : undefined"
    :icon="icon" :glow="planner.mainAction.kind !== 'stop'" :disabled="(planner.mainAction.kind === 'retry' && planner.retryIn > 0) || (planner.mainAction.kind === 'sendToGroup' && (trips.busy || trips.sendingDay))"
    @press="press"
  />
</template>
