<script setup lang="ts">
import { onMounted } from 'vue'
import { useTripStore } from '~/stores/trip'

// A share link. The screen is the same as the planner — the trip opens over it — so the map,
// the search and everything else keep working while you are in a trip.
const route = useRoute()
const trips = useTripStore()

onMounted(() => {
  void trips.restore()
  void trips.open(String(route.params.code ?? ''))
})

useHead({ title: 'Odyssey | Group trip' })
</script>

<template>
  <PlannerScreen />
</template>
