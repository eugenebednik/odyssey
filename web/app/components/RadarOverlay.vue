<script setup lang="ts">
import { computed, onBeforeUnmount, onMounted, ref } from 'vue'
import { MAX_ANIMATED_RADIUS_PX, radarTurns } from '~/lib/radar'

// The area that is looked in, as a ring of `radiusPx` around this element's origin. Only while a
// search is under way, and somebody can see it, does the radar turn in it: at any other moment
// there is nothing here to animate at all.
const props = defineProps<{ radiusPx: number; searching?: boolean }>()

const pageVisible = ref(true)
const reducedMotion = ref(false)
const look = () => (pageVisible.value = document.visibilityState !== 'hidden')
onMounted(() => {
  look()
  reducedMotion.value = typeof window.matchMedia === 'function' && window.matchMedia('(prefers-reduced-motion: reduce)').matches
  document.addEventListener('visibilitychange', look)
})
onBeforeUnmount(() => document.removeEventListener('visibilitychange', look))

const turns = computed(() =>
  radarTurns({ searching: props.searching === true, pageVisible: pageVisible.value, reducedMotion: reducedMotion.value })
  && props.radiusPx <= MAX_ANIMATED_RADIUS_PX)
</script>

<template>
  <div class="ody-radar" :style="{ '--r': `${Math.max(0, radiusPx)}px` }" aria-hidden="true" data-test="radar">
    <div class="ody-radar-ring" />
    <div v-if="turns" class="ody-radar-sweep" data-test="sweep" />
  </div>
</template>

<style>
.ody-radar { position: absolute; width: 0; height: 0; pointer-events: none; }
.ody-radar > div { position: absolute; left: calc(var(--r) * -1); top: calc(var(--r) * -1); width: calc(var(--r) * 2); height: calc(var(--r) * 2); border-radius: 50%; }
.ody-radar-ring { border: 1.2px solid rgba(145, 132, 217, 0.55); background: rgba(145, 132, 217, 0.05); }
.ody-radar-sweep { background: conic-gradient(from 0deg, transparent 72%, rgba(145, 132, 217, 0.34)); animation: ody-sweep 3.2s linear infinite; }
@keyframes ody-sweep { to { transform: rotate(360deg); } }
</style>
