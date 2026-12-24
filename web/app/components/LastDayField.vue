<script setup lang="ts">
import { ref } from 'vue'
import { formatDate } from '~/utils/time'

// The last day of a group trip, asked for when it starts and when the host changes it. The system's
// own field: it can be typed into, so what is in it need not be one of the days.
const props = defineProps<{ days: { first: string; until: string } }>()
const day = defineModel<string>({ required: true })
const wrong = ref<string | null>(null)

/** False = it is no day a trip can end on, and says so. */
function check(): boolean {
  const { first, until } = props.days
  if (day.value >= first && day.value <= until) return true
  wrong.value = `Choose ${formatDate(first)} or a later day, at most a year ahead.`
  return false
}
defineExpose({ check })
</script>

<template>
  <div>
    <label><span class="ody-label">Last day</span>
      <input
        v-model="day" class="ody-input" type="date" :min="days.first" :max="days.until" :aria-invalid="wrong !== null || undefined" aria-describedby="ody-last-day-for"
        data-test="last-day-field" @input="wrong = null"
      >
    </label>
    <p id="ody-last-day-for" class="ody-mut ody-last-day-for">Going for several days? Choose the last one. After it, nobody is shown on the map.</p>
    <p v-if="wrong" class="ody-wrong" role="alert" data-test="last-day-wrong">{{ wrong }}</p>
  </div>
</template>

<style>
.ody-last-day-for { margin-top: 0.375rem; }
</style>
