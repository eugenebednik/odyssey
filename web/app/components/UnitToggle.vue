<script setup lang="ts">
import type { Units } from '~/lib/radar'

// KM · MI — every distance, the radius, its limits and the temperature follow this.
defineProps<{ units: Units }>()
defineEmits<{ change: [units: Units] }>()
</script>

<template>
  <div class="ody-seg ody-units" role="group" aria-label="Units" data-test="unit-toggle">
    <button type="button" data-test="units-metric" :aria-pressed="units === 'metric'" title="Kilometres · °C" @click="$emit('change', 'metric')">km</button>
    <button type="button" data-test="units-imperial" :aria-pressed="units === 'imperial'" title="Miles · °F" @click="$emit('change', 'imperial')">mi</button>
  </div>
</template>
