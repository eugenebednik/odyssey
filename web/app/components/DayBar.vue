<script setup lang="ts">
import { computed } from 'vue'
import BottomBar from '~/components/BottomBar.vue'
import { usePlannerStore } from '~/stores/planner'
import { useTripStore } from '~/stores/trip'
import { sharedDayFrom } from '~/lib/dayPlan'

// Step 3: the one next thing, as the planner sees it (`mainAction`).
const planner = usePlannerStore()
const trips = useTripStore()

const ICONS = { directions: 'go', directionsBack: 'go', share: 'share', sendToGroup: 'group', stop: undefined, retry: undefined, update: undefined, newDay: undefined } as const
const icon = computed(() => (planner.mainAction ? ICONS[planner.mainAction.kind] : undefined))

/** The trip store says how it went, except for the first day of a trip, which its own page shows. */
async function tellGroup() {
  const { day, dayTexts } = planner
  if (!day || trips.busy) return
  const first = !trips.trip?.sharedPlan
  planner.dismissMessage()
  await trips.sharePlan(dayTexts!.title, sharedDayFrom(day.response, day.basis.zone ?? planner.zone))
  if (first && trips.trip?.sharedPlan) planner.tell({ text: 'The group sees this day now.', seconds: 6 })
}

function press() {
  switch (planner.mainAction?.kind) {
    case 'stop': return planner.stop()
    case 'retry': return planner.retry()
    case 'update': return void planner.makeDay()
    case 'newDay': return planner.clearDay()
    case 'share': return planner.openSheet('share')
    case 'sendToGroup': return void tellGroup()
    case 'directions': case 'directionsBack': return planner.setOff()
  }
}
</script>

<template>
  <BottomBar
    v-if="planner.mainAction" :action="planner.mainAction.kind" :text="planner.retryIn > 0 && planner.mainAction.kind === 'retry' ? `Try again in ${planner.retryIn} s` : planner.mainAction.text"
    :detail="planner.mainAction.kind === 'directions' ? planner.mainAction.name : undefined" :href="'url' in planner.mainAction ? planner.mainAction.url : undefined"
    :icon="icon" :glow="planner.mainAction.kind !== 'stop'" :disabled="(planner.mainAction.kind === 'retry' && planner.retryIn > 0) || (planner.mainAction.kind === 'sendToGroup' && trips.busy)"
    @press="press"
  />
</template>
