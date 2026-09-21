<script setup lang="ts">
import type { TravelMode } from '~/types/api'

// WALK · DRIVE — re-times the venues on screen; it never re-runs the search.
defineProps<{ mode: TravelMode }>()
defineEmits<{ change: [mode: TravelMode] }>()
</script>

<template>
  <div class="ody-seg ody-units" role="group" aria-label="Travel mode" data-test="travel-toggle">
    <button type="button" data-test="travel-walk" :aria-pressed="mode === 'walk'" aria-label="Walking times" title="Walking times" @click="$emit('change', 'walk')">
      <TravelGlyph mode="walk" :size="13" />
    </button>
    <button type="button" data-test="travel-drive" :aria-pressed="mode === 'drive'" aria-label="Driving times" title="Driving times" @click="$emit('change', 'drive')">
      <TravelGlyph mode="drive" :size="13" />
    </button>
  </div>
</template>
