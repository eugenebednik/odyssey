<script setup lang="ts">
import { computed } from 'vue'
import type { Sheet } from '~/lib/trail'
import { usePlannerStore } from '~/stores/planner'
import { TRAVEL_LABEL } from '~/utils/format'

// What it is all about: where, when, how far. Each cell says it, and opens one short list. On "Your
// day" the distance no longer matters, so there are two: when, and how to get around.
const props = defineProps<{ day?: boolean }>()
const planner = usePlannerStore()

const cells = computed<{ sheet: Sheet; name: string; value: string; planned?: boolean }[]>(() => {
  const { text, planned } = props.day ? planner.dayCell : planner.whenCell
  const when = { sheet: 'when' as const, name: 'When', value: text, planned }
  if (props.day) return [when, { sheet: 'mode', name: 'Getting around', value: TRAVEL_LABEL[planner.mode] }]
  return [{ sheet: 'where', name: 'Where', value: planner.whereText || 'Near you' }, when, { sheet: 'reach', name: 'How far', value: planner.howFarText }]
})
</script>

<template>
  <div class="ody-cells" :class="{ 'is-day': day }">
    <div>
      <button
        v-for="cell in cells" :key="cell.sheet" type="button" aria-haspopup="dialog" :class="{ 'is-planned': cell.planned }" :data-test="`cell-${cell.sheet}`"
        @click="planner.openSheet(cell.sheet)"
      >
        <small>{{ cell.name }}</small><span class="ody-sr">: </span><b>{{ cell.value }}</b>
      </button>
    </div>
  </div>
</template>

<style>
.ody-cells { container-type: inline-size; }
.ody-cells > div {
  display: grid; grid-template-columns: 1fr 1.25fr 1fr; border-radius: 13px; background: rgba(233, 233, 237, 0.03); box-shadow: inset 0 0 0 1px rgba(233, 233, 237, 0.12);
}
.ody-cells.is-day > div { grid-template-columns: 1.25fr 1fr; }
.ody-cells button { min-width: 0; min-height: 3.125rem; padding: 0.375rem 0.25rem 0.375rem 0.75rem; border-radius: 13px; }
.ody-cells button + button { border-left: 1px solid var(--ody-hair); border-top-left-radius: 0; border-bottom-left-radius: 0; }
.ody-cells button:not(:last-child) { border-top-right-radius: 0; border-bottom-right-radius: 0; }
.ody-cells button:hover { background: rgba(145, 132, 217, 0.1); }
.ody-cells small { display: block; font-size: 0.75rem; line-height: 1.3; color: var(--ody-muted); }
.ody-cells b { display: block; font-size: 0.84375rem; font-weight: 500; line-height: 1.25; color: var(--ody-accent-300); overflow-wrap: anywhere; }
/* Not now but later. The words say it as well. */
.ody-cells .is-planned b { color: var(--ody-warn); }
@container (max-width: 20.5rem) {
  .ody-cells button { padding-left: 0.5625rem; }
  .ody-cells b { font-size: 0.8125rem; }
}
/* Large text: under each other, what it is on the left and what is chosen on the right. */
@container (max-width: 17.5rem) {
  .ody-cells > div, .ody-cells.is-day > div { grid-template-columns: 1fr; }
  .ody-cells button { display: flex; align-items: center; justify-content: space-between; gap: 0.75rem; min-height: 2.75rem; padding: 0.375rem 0.75rem; }
  .ody-cells button + button { border-left: 0; border-top: 1px solid var(--ody-hair); border-radius: 0; }
  .ody-cells b { text-align: right; }
}
@media (min-width: 700px) and (max-height: 520px) { .ody-cells button { min-height: 2.75rem; padding-top: 0.25rem; padding-bottom: 0.25rem; } }
</style>
