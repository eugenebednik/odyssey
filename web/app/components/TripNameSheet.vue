<script setup lang="ts">
import { computed, onMounted, ref } from 'vue'
import ChoiceSheet from '~/components/ChoiceSheet.vue'
import { useLeaveSheet } from '~/composables/usePages'
import { sharedDayFrom } from '~/lib/dayPlan'
import { usePlannerStore } from '~/stores/planner'
import { useTripStore, type TripStart } from '~/stores/trip'

// The last question before a group trip: what it is called. It is filled in, so one tap is enough,
// and an emptied field means the name that was suggested.
const planner = usePlannerStore()
const trips = useTripStore()
const { leaveTo } = useLeaveSheet()

const start = computed<TripStart | null>(() => {
  if (trips.startWith) return trips.startWith
  const { day, dayTexts } = planner
  return day && dayTexts ? { name: dayTexts.title, title: dayTexts.title, plan: sharedDayFrom(day.response, day.basis.zone ?? planner.zone) } : null
})
const LONGEST = 60
const suggested = (start.value?.name ?? 'Our day').slice(0, LONGEST)
const name = ref(suggested)

onMounted(() => trips.dismissError())

async function submit() {
  if (trips.busy || !start.value) return
  if (!await trips.createAround(name.value.trim() || suggested, start.value.title, start.value.plan)) return
  await leaveTo(`/t/${encodeURIComponent(trips.trip!.code)}`)
}
</script>

<template>
  <ChoiceSheet title="What should we call the trip?" focus="#ody-trip-name">
    <form id="ody-trip-form" novalidate data-test="trip-form" @submit.prevent="submit">
      <p id="ody-trip-for" class="ody-sub ody-trip-for">Your friends see this name.</p>
      <input
        id="ody-trip-name" v-model="name" class="ody-input" :maxlength="LONGEST" :placeholder="suggested" autocomplete="off" enterkeyhint="go" aria-label="Name of the trip"
        aria-describedby="ody-trip-for" data-test="trip-name"
      >
      <p v-if="trips.error" class="ody-wrong" role="alert" data-test="trip-wrong">I couldn't start the trip. {{ trips.error }}</p>
    </form>
    <template #foot>
      <button type="submit" form="ody-trip-form" class="btn glow" :aria-disabled="trips.busy || undefined" data-test="trip-start">{{ trips.busy ? 'Starting the trip…' : 'Start the trip' }}</button>
    </template>
  </ChoiceSheet>
</template>

<style>
.ody-trip-for { margin-bottom: 0.75rem; }
</style>
