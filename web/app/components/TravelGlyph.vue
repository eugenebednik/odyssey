<script setup lang="ts">
import type { TravelMode } from '~/types/api'

// Tiny mode glyphs, drawn as hairlines to sit beside mono text.
defineProps<{ mode: TravelMode; size?: number }>()
</script>

<template>
  <svg
    :width="size ?? 11" :height="size ?? 11" viewBox="0 0 16 16" fill="none" stroke="currentColor" stroke-width="1.4" stroke-linecap="round"
    stroke-linejoin="round" aria-hidden="true" :data-mode="mode" style="flex: none; vertical-align: -1px"
  >
    <template v-if="mode === 'walk'">
      <circle cx="9" cy="2.6" r="1.4" />
      <path d="M8.6 5.4 6.4 9.2l2.4 1.6.6 3.8M8.6 5.4l2.2 2 2 .6M6.4 9.2l-.6 2.4-2 2.8M8.2 6 5.6 7l-.8 2" />
    </template>
    <template v-else>
      <path d="M2 10.6V8.4l1.6-3.6h8.8L14 8.4v2.2M2 10.6h12M2 10.6v1.8M14 10.6v1.8M3 8.2h10" />
      <circle cx="4.8" cy="10.6" r=".5" /><circle cx="11.2" cy="10.6" r=".5" />
    </template>
  </svg>
</template>
