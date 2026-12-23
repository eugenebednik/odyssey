<script setup lang="ts">
import ChoiceSheet from '~/components/ChoiceSheet.vue'
import AppIcon from '~/components/AppIcon.vue'
import TravelGlyph from '~/components/TravelGlyph.vue'
import { usePlannerStore } from '~/stores/planner'
import { TRAVEL_LABEL } from '~/utils/format'

// On foot or by car, for the day on screen. It gets new times at once.
const planner = usePlannerStore()
</script>

<template>
  <ChoiceSheet title="How do you get around?">
    <div class="ody-options ody-modes">
      <button
        v-for="mode in (['walk', 'drive'] as const)" :key="mode" type="button" class="ody-option" :aria-pressed="planner.mode === mode" :data-test="`mode-${mode}`"
        @click="planner.setDayMode(mode)"
      >
        <TravelGlyph :mode="mode" :size="20" /><span>{{ TRAVEL_LABEL[mode] }}</span><AppIcon v-if="planner.mode === mode" name="check" small />
      </button>
    </div>
  </ChoiceSheet>
</template>

<style>
.ody-modes { grid-template-columns: 1fr 1fr; }
@container (max-width: 17.5rem) { .ody-modes { grid-template-columns: 1fr; } }
</style>
