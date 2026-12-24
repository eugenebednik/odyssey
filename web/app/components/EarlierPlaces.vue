<script setup lang="ts">
import { ref, watch } from 'vue'
import AppIcon from '~/components/AppIcon.vue'
import PlaceRow from '~/components/PlaceRow.vue'
import { focusFirst, reveal } from '~/composables/useFocus'
import type { PlaceRow as Row } from '~/lib/planner'
import { usePlannerStore } from '~/stores/planner'

// What is picked and in no list on screen: one line (the slot), and behind "Show" the places, to look
// at or to take out. "Undo" in the message brings one back.
defineProps<{ rows: Row[]; hot: string | null }>()
defineEmits<{ hot: [id: string | null] }>()

const planner = usePlannerStore()
const root = ref<HTMLElement | null>(null)

/** "Show my places", in the message about a full day: that button is gone, and this is where it led. */
watch(() => planner.earlierOpen, (open) => {
  if (open) void focusFirst(() => root.value, '[data-test=earlier]').then(() => reveal(root.value))
})
/** Its row goes, and the focus would go with it. */
function takeOut(row: Row) {
  planner.togglePick(row.venue)
  void focusFirst(() => root.value, '[data-test=earlier]')
}
</script>

<template>
  <section ref="root" class="ody-earlier" aria-label="Picked before">
    <button type="button" :aria-expanded="planner.earlierOpen" data-test="earlier" @click="planner.earlierOpen = !planner.earlierOpen">
      <AppIcon name="check" small /><span><slot /></span><em>{{ planner.earlierOpen ? 'Hide' : 'Show' }}</em>
    </button>
    <ol v-if="planner.earlierOpen">
      <PlaceRow
        v-for="row in rows" :key="row.venue.id" :row="row" earlier :hot="hot === row.venue.id" @open="planner.openRow(row.venue.id)" @toggle="takeOut(row)"
        @hot="$emit('hot', $event ? row.venue.id : null)"
      />
    </ol>
  </section>
</template>

<style>
.ody-earlier { margin-top: 0.625rem; }
.ody-earlier > button {
  display: flex; align-items: center; gap: 0.5625rem; width: 100%; min-height: 2.75rem; padding: 0.375rem 0.75rem; border-radius: 12px; background: rgba(145, 132, 217, 0.09);
  font-size: 0.84375rem; color: var(--ody-text-2);
}
.ody-earlier > button > svg { color: var(--ody-accent-400); }
.ody-earlier > button > span { flex: 1; min-width: 0; }
.ody-earlier b { font-weight: 500; color: var(--ody-text); }
.ody-earlier em { font-style: normal; font-weight: 500; color: var(--ody-accent-400); }
.ody-earlier > ol { margin-top: 7px; }
</style>
