<script setup lang="ts">
import { computed } from 'vue'
import type { Units } from '~/lib/radar'
import type { ContextResponse, Radius } from '~/types/api'
import { formatDaylightLeft, formatTemperature } from '~/utils/format'

const props = defineProps<{ context: ContextResponse | null; radius: Radius; nowMinutes: number }>()
defineEmits<{ 'update-radius': [radius: Radius]; 'preview-radius': [radius: Radius]; 'update-units': [units: Units] }>()

const temperature = computed(() => formatTemperature(props.context?.weather ?? null, props.radius.unit))
const condition = computed(() => props.context?.weather?.condition ?? '—')
// Daylight left follows the planned time, so it is derived here rather than taken from the API.
const daylight = computed(() => formatDaylightLeft(props.context?.daylight?.sunset, props.nowMinutes, props.context?.daylight?.sunrise))
const sunset = computed(() => (props.context?.daylight ? `Sunset ${props.context.daylight.sunset}` : '—'))
</script>

<template>
  <div style="margin-top: 20px; display: grid; grid-template-columns: repeat(3, minmax(0, 1fr)); gap: 10px">
    <div class="ody-tile" data-test="tile-weather">
      <div class="ody-mono">Weather</div>
      <div class="ody-tile-value">{{ temperature }}</div>
      <div class="ody-tile-sub">{{ condition }}</div>
    </div>
    <div class="ody-tile" data-test="tile-daylight">
      <div class="ody-mono">Daylight</div>
      <div class="ody-tile-value">{{ daylight }}</div>
      <div class="ody-tile-sub">{{ sunset }}</div>
    </div>
    <RadiusControl :radius="radius" @update="$emit('update-radius', $event)" @preview="$emit('preview-radius', $event)" @units="$emit('update-units', $event)" />
  </div>
</template>
