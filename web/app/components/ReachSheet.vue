<script setup lang="ts">
import { computed } from 'vue'
import ChoiceSheet from '~/components/ChoiceSheet.vue'
import OptionButton from '~/components/OptionButton.vue'
import TravelGlyph from '~/components/TravelGlyph.vue'
import { REACHES, reachMeters, sameReach } from '~/lib/reach'
import { usePlannerStore } from '~/stores/planner'
import { formatDistance, TRAVEL_LABEL, unitFor, yourPlaces } from '~/utils/format'

// How far, in minutes: people know how long they want to walk, not how many miles. One tap says
// both the distance and how to get there, and looks for the same words again.
const planner = usePlannerStore()
const groups = computed(() => (['walk', 'drive'] as const).map((mode) => ({
  mode,
  reaches: REACHES.filter((reach) => reach.mode === mode).map((reach) => ({ reach, distance: formatDistance(reachMeters(reach), unitFor(planner.units)) })),
})))
</script>

<template>
  <ChoiceSheet title="How far can it be?">
    <section v-for="group in groups" :key="group.mode" class="ody-group" :aria-label="TRAVEL_LABEL[group.mode]">
      <h3 class="ody-h3"><TravelGlyph :mode="group.mode" :size="16" />{{ TRAVEL_LABEL[group.mode] }}</h3>
      <div class="ody-options ody-reaches">
        <OptionButton
          v-for="{ reach, distance } in group.reaches" :key="reach.minutes" :label="`${reach.minutes} min`" :detail="distance" :chosen="sameReach(reach, planner.reach)"
          :data-test="`reach-${reach.mode}-${reach.minutes}`" @click="planner.setReach(reach)"
        />
      </div>
    </section>
    <p v-if="planner.picks.length > 0" class="ody-mut ody-reach-foot">
      {{ yourPlaces(planner.picks.length, 'stays', 'stay') }} in your day.
    </p>
  </ChoiceSheet>
</template>

<style>
.ody-sheet-body > .ody-group:first-child { margin-top: 0.25rem; }
.ody-group > .ody-h3 { margin-top: 0; }
.ody-reaches { grid-template-columns: repeat(4, 1fr); }
.ody-reaches .ody-option { justify-content: center; padding: 0.375rem 0.125rem; text-align: center; }
/* The border says which one is chosen; there is no room for a tick as well. */
.ody-reaches .ody-option > svg { display: none; }
.ody-reach-foot { margin-top: 0.875rem; }
@container (max-width: 17.5rem) { .ody-reaches { grid-template-columns: 1fr 1fr; } }
</style>
