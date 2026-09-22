<script setup lang="ts">
import { computed } from 'vue'
import type { Units } from '~/lib/radar'
import type { ContextResponse, Radius, TravelMode } from '~/types/api'
import { formatDaylightLeft, formatTemperature, type TemperatureUnit } from '~/utils/format'
import { formatClock, type TimeFormat } from '~/utils/time'

const props = defineProps<{ context: ContextResponse | null; radius: Radius; nowMinutes: number; mode?: TravelMode; temperatureUnit?: TemperatureUnit; timeFormat?: TimeFormat }>()
defineEmits<{ 'update-radius': [radius: Radius]; 'preview-radius': [radius: Radius]; 'update-units': [units: Units]; 'update-temperature': [unit: TemperatureUnit] }>()

// Its own preference — °F is never inferred from miles.
const tempUnit = computed<TemperatureUnit>(() => props.temperatureUnit ?? 'c')
const temperature = computed(() => formatTemperature(props.context?.weather ?? null, tempUnit.value))
const condition = computed(() => props.context?.weather?.condition ?? '—')
// Daylight left follows the planned time, so it is derived here rather than taken from the API.
const daylight = computed(() => formatDaylightLeft(props.context?.daylight?.sunset, props.nowMinutes, props.context?.daylight?.sunrise))
const sunset = computed(() => (props.context?.daylight ? `Sunset ${formatClock(props.context.daylight.sunset, props.timeFormat ?? '24h')}` : '—'))
</script>

<template>
  <div style="margin-top: 20px; display: grid; grid-template-columns: minmax(0, 1.12fr) minmax(0, 1fr) minmax(0, 1fr); gap: 10px">
    <div class="ody-tile ody-tile-wx" data-test="tile-weather">
      <div class="ody-mono">Weather</div>
      <!-- Two ways to switch: tap the value, or pick a side. The switch is pinned to the tile
           corner (see .ody-seg.ody-temp) rather than sitting beside the number, so the number's
           width cannot move it — a three-digit °F reading used to shove it onto the next tile. -->
      <button
        type="button" class="ody-tile-value ody-tile-tap" data-test="temp-value"
        :aria-label="`${temperature} — switch to ${tempUnit === 'c' ? 'Fahrenheit' : 'Celsius'}`" @click="$emit('update-temperature', tempUnit === 'c' ? 'f' : 'c')"
      >
        {{ temperature }}
      </button>
      <div class="ody-seg ody-units ody-temp" role="group" aria-label="Temperature unit" data-test="temp-toggle">
        <button type="button" data-test="temp-c" :aria-pressed="tempUnit === 'c'" @click="$emit('update-temperature', 'c')">°C</button>
        <button type="button" data-test="temp-f" :aria-pressed="tempUnit === 'f'" @click="$emit('update-temperature', 'f')">°F</button>
      </div>
      <div class="ody-tile-sub">{{ condition }}</div>
    </div>
    <div class="ody-tile" data-test="tile-daylight">
      <div class="ody-mono">Daylight</div>
      <div class="ody-tile-value">{{ daylight }}</div>
      <div class="ody-tile-sub">{{ sunset }}</div>
    </div>
    <RadiusControl :radius="radius" :mode="mode" @update="$emit('update-radius', $event)" @preview="$emit('preview-radius', $event)" @units="$emit('update-units', $event)" />
  </div>
</template>
