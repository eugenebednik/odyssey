<script setup lang="ts">
import { computed, onBeforeUnmount, onMounted } from 'vue'
import ChoiceSheet from '~/components/ChoiceSheet.vue'
import OptionButton from '~/components/OptionButton.vue'
import { useLegal } from '~/composables/useLegal'
import { reasonsFor } from '~/lib/reports'
import { usePlannerStore } from '~/stores/planner'
import { useTripStore } from '~/stores/trip'
import type { ReportReason } from '~/types/api'

// Reporting a person or the day to whoever started the trip. One tap sends it.
const planner = usePlannerStore()
const trips = useTripStore()
const legal = useLegal()

const day = planner.sheet === 'reportDay'
const member = day ? null : trips.person
const reads = computed(() => `${trips.host?.displayName ?? 'Whoever started the trip'} sees this, but not who sent it.`)
const wrong = computed(() => (trips.error ? `That didn't work. ${trips.error}` : null))

onMounted(() => trips.dismissError())
onBeforeUnmount(() => trips.dismissError())

async function send(reason: ReportReason) {
  if (!trips.busy && await trips.report(member, reason)) planner.closeSheet()
}
</script>

<template>
  <ChoiceSheet :title="day ? 'What is wrong with this day?' : `What is wrong with ${member?.displayName}?`">
    <p class="ody-sub">{{ reads }}</p>
    <p v-if="wrong" class="ody-wrong" role="alert" data-test="report-wrong">{{ wrong }}</p>
    <div class="ody-options ody-person-can">
      <OptionButton v-for="{ reason, label } in reasonsFor(day)" :key="reason" :label="label" :aria-disabled="trips.busy || undefined" :data-test="`reason-${reason}`" @click="send(reason)" />
    </div>
    <p class="ody-mut ody-serious">Is it serious? <a class="ody-inline" :href="legal.contactUrl" target="_blank" rel="noopener noreferrer" data-test="write-to-us">Write to us</a> as well.</p>
  </ChoiceSheet>
</template>

<style>
.ody-serious { margin-top: 0.75rem; }
</style>
