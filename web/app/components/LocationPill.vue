<script setup lang="ts">
import type { LocationSource } from '~/lib/planner'

// The location changer — present in every post-gate state. Tapping it reopens the gate:
// a detected location is never assumed correct.
// `coords` = no place name is known: the pill then shows the position itself, explicitly labelled.
defineProps<{ label: string; source: LocationSource; coords?: { lat: number; lng: number } | null; mobile?: boolean }>()
defineEmits<{ change: [] }>()
</script>

<template>
  <button type="button" class="ody-glass ody-pill" title="Change location" @click="$emit('change')">
    <span class="ody-pill-dot" />
    <span v-if="coords" class="ody-mono ody-pill-coords" data-test="coords">
      <span>Lat</span> {{ coords.lat.toFixed(4) }} <span>·</span> <span>Lng</span> {{ coords.lng.toFixed(4) }}
    </span>
    <span v-else class="ody-pill-name" data-test="name">{{ label }}</span>
    <span class="ody-mono" :class="source === 'manual' ? 'ody-src-manual' : 'ody-src-device'" data-test="source">
      {{ source === 'manual' ? 'set by you' : 'device' }}
    </span>
    <span class="ody-pill-action"><template v-if="!mobile">Change </template>✎</span>
  </button>
</template>
