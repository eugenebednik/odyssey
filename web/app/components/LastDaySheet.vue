<script setup lang="ts">
import { computed, onBeforeUnmount, onMounted, ref } from 'vue'
import ChoiceSheet from '~/components/ChoiceSheet.vue'
import LastDayField from '~/components/LastDayField.vue'
import { usePlannerStore } from '~/stores/planner'
import { useTripStore } from '~/stores/trip'

// "Change", beside the last day of a trip. Only its host has it, and also once the trip is over: then a
// later day is what makes it go on.
const planner = usePlannerStore()
const trips = useTripStore()

const days = trips.lastDaysWith(trips.plan, trips.trip?.timeZone)
const now = trips.trip?.lastDay
const day = ref(now && now >= days.first ? now : days.first)
const field = ref<InstanceType<typeof LastDayField> | null>(null)
const wrong = computed(() => (trips.error ? `That didn't work. ${trips.error}` : null))

// What went wrong here is said here, and nowhere else.
onMounted(() => trips.dismissError())
onBeforeUnmount(() => trips.dismissError())

async function save() {
  if (trips.busy || !field.value?.check()) return
  if (day.value === now || await trips.changeLastDay(day.value)) planner.closeSheet()
}
</script>

<template>
  <ChoiceSheet title="When does the trip end?">
    <form id="ody-last-day-form" novalidate data-test="last-day-form" @submit.prevent="save">
      <LastDayField ref="field" v-model="day" :days="days" />
      <p v-if="wrong" class="ody-wrong" role="alert" data-test="last-day-failed">{{ wrong }}</p>
    </form>
    <template #foot>
      <button type="submit" form="ody-last-day-form" class="btn glow" :aria-disabled="trips.busy || undefined" data-test="last-day-save">Save</button>
    </template>
  </ChoiceSheet>
</template>
