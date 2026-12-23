<script setup lang="ts">
import { computed, nextTick, ref } from 'vue'
import ChoiceSheet from '~/components/ChoiceSheet.vue'
import OptionButton from '~/components/OptionButton.vue'
import type { When } from '~/lib/planner'
import { usePlannerStore } from '~/stores/planner'
import { addDays, anotherTime, datePart, formatClock, joinLocalTime, thisEvening, timePart, tomorrowMorning } from '~/utils/time'
import { whenInSentence } from '~/utils/format'

// Always the clock of the place. Three choices are one tap; any other day or time has the system's
// own fields, and one button.
const planner = usePlannerStore()
const clock = (time: string) => formatClock(timePart(time), planner.timeFormat)

const evening = computed(() => thisEvening(planner.localNow))
const morning = computed(() => tomorrowMorning(planner.localNow))
const at = computed(() => (planner.when.kind === 'at' ? planner.when.local : null))
/** Neither of the ones with a name. */
const own = at.value !== null && at.value !== evening.value && at.value !== morning.value

const other = ref(own)
const start = at.value ?? anotherTime(planner.localNow)
const day = ref(datePart(own ? start : anotherTime(planner.localNow)))
const time = ref(timePart(own ? start : anotherTime(planner.localNow)))
const wrong = ref<string | null>(null)
const dayField = ref<HTMLInputElement | null>(null)

function choose(next: When) {
  const pick = planner.screen === 'pick'
  if (!planner.setWhen(next)) return void (wrong.value = 'That time has passed. Choose a later one.')
  // On the list only the hours change, which nobody hears.
  if (pick) planner.announcement = next.kind === 'at' ? `Hours are now for ${whenInSentence(next.local, planner.localNow, planner.timeFormat)}.` : 'Hours are now for this moment.'
}

function showFields() {
  other.value = true
  void nextTick(() => dayField.value?.focus())
}

function use() {
  if (!day.value || !time.value) return void (wrong.value = 'Choose a day and a time.')
  choose({ kind: 'at', local: joinLocalTime(day.value, time.value) })
}
</script>

<template>
  <ChoiceSheet title="When do you want to go?">
    <p v-if="planner.zoneDiffers" class="ody-sub ody-when-zone" data-test="zone">
      Times are {{ planner.placeName ? `${planner.placeName} time` : 'the time there' }}. It's {{ clock(planner.localNow) }} there now.
    </p>
    <div class="ody-options ody-whens" :class="{ 'is-own': other }">
      <OptionButton label="Now" :detail="clock(planner.localNow)" :chosen="at === null && !other" data-test="when-now" @click="choose({ kind: 'now' })" />
      <OptionButton
        v-if="evening" label="This evening" :detail="clock(evening)" :chosen="at === evening && !other" data-test="when-evening" @click="choose({ kind: 'at', local: evening })"
      />
      <OptionButton label="Tomorrow morning" :detail="clock(morning)" :chosen="at === morning && !other" data-test="when-tomorrow" @click="choose({ kind: 'at', local: morning })" />
      <OptionButton v-if="!other" label="Another day or time" detail="Choose from the calendar" data-test="when-other" @click="showFields" />
    </div>
    <form v-if="other" class="ody-when" novalidate @submit.prevent="use">
      <div>
        <label><span class="ody-label">Day</span>
          <input ref="dayField" v-model="day" class="ody-input" type="date" :min="planner.today" :max="addDays(planner.today, 365)" data-test="when-day" @input="wrong = null">
        </label>
        <label><span class="ody-label">Time</span>
          <input v-model="time" class="ody-input" type="time" step="900" data-test="when-time" @input="wrong = null">
        </label>
      </div>
      <p v-if="wrong" class="ody-wrong" role="alert" data-test="when-wrong">{{ wrong }}</p>
      <button type="submit" class="btn glow" data-test="when-use">Use this time</button>
    </form>
  </ChoiceSheet>
</template>

<style>
.ody-when-zone { margin-bottom: 0.75rem; }
.ody-when { margin-top: 0.875rem; }
.ody-when > div { display: grid; grid-template-columns: 1.2fr 1fr; gap: 8px; }
.ody-when .ody-input { min-width: 0; padding: 0.75rem 0.625rem 0.75rem 0.8125rem; }
.ody-when > .btn { margin-top: 0.75rem; }
@container (max-width: 17.5rem) { .ody-when > div { grid-template-columns: 1fr; } }
/* Sideways they stand side by side, so that "Use this time" is on screen with the fields. */
@media (min-width: 700px) and (max-height: 520px) {
  .ody-whens { grid-template-columns: 1fr 1fr; }
  .ody-whens.is-own { grid-template-columns: none; grid-auto-flow: column; grid-auto-columns: 1fr; }
  .ody-when-zone { margin-bottom: 0.5rem; }
  .ody-when { margin-top: 0.5rem; }
}
</style>
