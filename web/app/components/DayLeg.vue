<script setup lang="ts">
import TravelGlyph from '~/components/TravelGlyph.vue'
import type { TravelMode } from '~/types/api'

// The way from one stop to the next: how long, how far, and Google's directions for just this part.
defineProps<{
  mode: TravelMode
  /** "11 min walk, 0.5 mi". */
  text: string
  /** Left out where the glowing button leads there already. */
  href?: string
  /** Where it leads, for whoever hears "Directions" five times in a row. */
  to: string
}>()
defineEmits<{ go: [] }>()
</script>

<template>
  <div class="ody-leg ody-thread" data-test="leg">
    <span><TravelGlyph :mode="mode" />{{ text }}</span>
    <a v-if="href" class="ody-link" :href="href" target="_blank" rel="noopener noreferrer" data-test="leg-directions" @click="$emit('go')">Directions<span class="ody-sr"> to {{ to }}</span></a>
  </div>
</template>

<style>
/* The line of the day runs down the middle of the numbers. Each piece of it draws its own part. */
.ody-thread { position: relative; }
.ody-thread::before { content: ""; position: absolute; left: 0.90625rem; top: 0; bottom: 0; width: 1px; background: rgba(145, 132, 217, 0.5); }
.ody-leg { display: flex; align-items: center; gap: 0.75rem; min-height: 2.75rem; padding-left: 2.75rem; font-size: 0.8125rem; color: var(--ody-text-3); }
.ody-leg > span { flex: 1; display: flex; align-items: center; gap: 0.4375rem; min-width: 0; }
.ody-leg svg { width: 0.9375rem; height: 0.9375rem; }
.ody-leg > .ody-link { flex: none; font-size: 0.84375rem; font-weight: 400; color: var(--ody-text-3); }
.ody-leg > .ody-link:hover { color: var(--ody-accent-300); }
/* Large text: the way first, its directions under it. */
@container (max-width: 15rem) {
  .ody-leg { flex-direction: column; align-items: flex-start; gap: 0; padding-top: 0.5rem; }
  .ody-leg > .ody-link { padding-left: 0; }
}
</style>
