<script setup lang="ts">
/**
 * A stop on a trip's shared plan, for a member looking at somebody else's day.
 *
 * Numbered to match the itinerary beside it, and brighter when it is the one they are heading
 * for — the map and the list have to agree about where "next" is, or neither is trusted.
 */
defineProps<{ name: string, index: number, heading?: boolean }>()
</script>

<template>
  <div class="ody-stoppin" :class="{ 'is-heading': heading }">
    <span class="ody-mono ody-stoppin-index">{{ String(index).padStart(2, '0') }}</span>
    <span class="ody-stoppin-name">{{ name }}</span>
  </div>
</template>
