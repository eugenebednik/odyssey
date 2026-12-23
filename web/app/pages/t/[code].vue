<script setup lang="ts">
import { computed, onMounted, watch } from 'vue'
import { useTripStore } from '~/stores/trip'

// A share link. The screen is the same as the planner — the trip opens over it — so the map,
// the search and everything else keep working while you are in a trip.
const route = useRoute()
const trips = useTripStore()

/** The trip this address is for has gone, or never was: left, ended, signed out of, declined. */
const nothingHere = computed(() => !trips.opening && !trips.trip && !trips.joining && !trips.canRetry)

onMounted(() => {
  void trips.restore()
  void trips.open(String(route.params.code ?? ''))

  // Then the address goes too, or the next reload would invite them to it. Written over in place:
  // going to "/" through the router would build the screen anew, and lose what is on it.
  watch(nothingHere, (gone) => {
    if (gone) window.history.replaceState({ ...window.history.state, current: '/' }, '', '/')
  })
})

useHead({ title: 'Odyssey | Group trip' })
</script>

<template>
  <PlannerScreen />
</template>
