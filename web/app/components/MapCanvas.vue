<script setup lang="ts">
import { computed, ref } from 'vue'
import AppIcon from '~/components/AppIcon.vue'
import GoogleMap from '~/components/GoogleMap.vue'
import PlaceholderMap from '~/components/PlaceholderMap.vue'
import type { Padding } from '~/lib/mapCamera'
import type { MapScene } from '~/lib/mapScene'

// One map for the page, over both kinds: the live Google map when a browser key is configured, the
// drawn one otherwise, or if Google's does not load. Presses, pointing and the keyboard are heard
// here, so they work the same on either.
const props = defineProps<{
  scene: MapScene
  free: Padding
  /** A finger pulls the sheet down: from the bottom, how far down there has to be map meanwhile. */
  uncovered?: number | null
}>()
const emit = defineEmits<{ press: [id: string]; hot: [id: string | null] }>()

const config = useRuntimeConfig()
const failed = ref(false)
const live = computed(() => !!config.public.googleMapsKey && !failed.value)
const note = computed(() => {
  if (failed.value) return "The map didn't load. Everything else works without it."
  return import.meta.dev ? 'No NUXT_PUBLIC_GOOGLE_MAPS_KEY: this is the drawn map.' : undefined
})

const el = ref<HTMLElement | null>(null)
const map = ref<{ zoomIn: () => void; zoomOut: () => void; showAll: () => void } | null>(null)
const moved = ref(false)

const idOf = (event: Event) => (event.target as Element | null)?.closest?.('[data-pin]')?.getAttribute('data-pin') ?? null
function onClick(event: MouseEvent) {
  const id = idOf(event)
  if (id !== null) emit('press', id)
}
/** A mouse only: a finger has no "over", and would leave the row lit. */
function onOver(event: PointerEvent) {
  if (event.pointerType === 'mouse') emit('hot', idOf(event))
}

// The map is one stop for the Tab key. From there the arrow keys go from pin to pin, in the order
// of their numbers, and + and - zoom.
const NEXT: Record<string, number> = { ArrowRight: 1, ArrowDown: 1, ArrowLeft: -1, ArrowUp: -1 }
function onKey(event: KeyboardEvent) {
  if (event.altKey || event.ctrlKey || event.metaKey) return
  if (event.key === '+' || event.key === '=') map.value?.zoomIn()
  else if (event.key === '-') map.value?.zoomOut()
  else {
    const pins = [...(el.value?.querySelectorAll<HTMLElement>('[data-pin]') ?? [])]
    const step = NEXT[event.key]
    if (step === undefined || pins.length === 0) return
    const at = pins.indexOf(document.activeElement as HTMLElement)
    pins[at < 0 ? (step > 0 ? 0 : pins.length - 1) : (at + step + pins.length) % pins.length]!.focus({ preventScroll: true })
  }
  event.preventDefault()
}
function onFocus(event: FocusEvent) {
  const id = idOf(event)
  if (id !== null) emit('hot', id)
}

function showAll() {
  map.value?.showAll()
  // The button goes with the reason for it.
  el.value?.focus({ preventScroll: true })
}
/** Above the sheet on a phone. */
const lift = computed(() => ({ '--ody-map-lift': `${props.free.bottom}px` }))
</script>

<template>
  <div class="ody-map" :style="lift" data-test="map">
    <div
      ref="el" class="ody-map-pins" role="group" tabindex="0" aria-label="Map. The arrow keys go from place to place, plus and minus zoom." @click="onClick"
      @pointerover="onOver" @pointerleave="$emit('hot', null)" @focusin="onFocus" @focusout="$emit('hot', null)" @keydown="onKey"
    >
      <GoogleMap
        v-if="live" ref="map" :scene="scene" :free="free" :uncovered="uncovered" :api-key="config.public.googleMapsKey" :map-id="config.public.googleMapsMapId || undefined"
        @moved="moved = $event" @failed="failed = true"
      />
      <PlaceholderMap v-else ref="map" :scene="scene" :free="free" :note="note" @moved="moved = $event" />
    </div>
    <div class="ody-map-tools">
      <button v-if="moved" type="button" class="ody-glass is-wide" data-test="show-all" @click="showAll">Show all</button>
      <button type="button" class="ody-glass is-zoom" aria-label="Zoom in" tabindex="-1" @click="map?.zoomIn()"><AppIcon name="plus" /></button>
      <button type="button" class="ody-glass is-zoom" aria-label="Zoom out" tabindex="-1" @click="map?.zoomOut()"><AppIcon name="minus" /></button>
    </div>
  </div>
</template>

<style scoped>
.ody-map, .ody-map-pins { position: absolute; inset: 0; }
/* The pins have an order among themselves. None of them lies over a button. */
.ody-map-pins { isolation: isolate; }
.ody-map-tools { z-index: 1; }
.ody-map-pins:focus-visible { outline-offset: -4px; }
.ody-map-tools { position: absolute; right: 20px; bottom: 28px; display: flex; flex-direction: column; align-items: flex-end; gap: 8px; }
.ody-map-tools button {
  display: flex; align-items: center; justify-content: center; min-width: 44px; min-height: 44px; border-radius: 12px; font-size: 0.8125rem; font-weight: 500;
}
.ody-map-tools button:hover { color: var(--ody-accent-300); }
.ody-map-tools .is-wide { padding: 0 0.875rem; }
@media (max-width: 699px) {
  .ody-map-tools { right: 12px; bottom: calc(var(--ody-map-lift) + 12px); }
  .ody-map-tools .is-zoom { display: none; }
}
</style>
