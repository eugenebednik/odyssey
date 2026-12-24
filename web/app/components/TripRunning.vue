<script setup lang="ts">
import { onMounted } from 'vue'
import { RouterLink } from 'vue-router'
import { useTripStore } from '~/stores/trip'

// A trip goes on while somebody plans, and this is the way back to it. It also brings all that has to
// do with accounts and trips onto the page: after the first question, which needs none of it.
const trips = useTripStore()
onMounted(() => void trips.start())
</script>

<template>
  <div v-if="trips.running" class="ody-strip ody-running" data-test="trip-running">
    <span>{{ trips.isOnMap && trips.running.code === trips.trip?.code ? "You're on the group's map" : "You're in a group trip" }}: <b>{{ trips.running.name }}</b></span>
    <RouterLink :to="`/t/${encodeURIComponent(trips.running.code)}`" class="ody-link">Open it</RouterLink>
  </div>
</template>

<style>
.ody-running { margin-bottom: 0.75rem; }
.ody-running > span { min-width: 0; overflow-wrap: break-word; }
.ody-running b { font-weight: 500; }
</style>
