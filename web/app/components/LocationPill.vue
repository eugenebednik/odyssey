<script setup lang="ts">
import type { LocationSource } from '~/lib/planner'

// The location changer — present in every post-gate state. Tapping it reopens the gate:
// a detected location is never assumed correct.
// `coords` = no place name is known: the pill then shows the position itself, explicitly labelled.
defineProps<{ label: string; source: LocationSource; coords?: { lat: number; lng: number } | null; mobile?: boolean }>()
defineEmits<{ change: [] }>()
</script>

<template>
  <button
    type="button" class="ody-glass ody-pill"
    :title="source === 'manual' ? 'Change location (edited)' : 'Change location'"
    :aria-label="`Location: ${label}${source === 'manual' ? ', edited' : ''}. Change location`"
    @click="$emit('change')"
  >
    <span class="ody-pill-dot" />
    <span v-if="coords" class="ody-mono ody-pill-coords" :class="{ 'is-edited': source === 'manual' }" data-test="coords">
      <span>Lat</span> {{ coords.lat.toFixed(4) }} <span>·</span> <span>Lng</span> {{ coords.lng.toFixed(4) }}
    </span>
    <span v-else class="ody-pill-name" :class="{ 'is-edited': source === 'manual' }" data-test="name">{{ label }}</span>
    <!-- Amber on the name itself is the signal, as on the clock; the pencil is the hint that
         it can be changed. The state is spelled out in the button's label for screen readers. -->
    <span v-if="source === 'manual'" class="ody-mono is-edited" data-test="source" aria-hidden="true">✎</span>
    <span class="ody-pill-action"><template v-if="!mobile">Change </template>✎</span>
  </button>
</template>
