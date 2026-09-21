<script setup lang="ts">
import { computed, ref } from 'vue'
import { MAX_ANIMATED_RADIUS_PX } from '~/lib/radar'

// The radar IS the search area: ring, sweep and ranging rings are all `radiusPx` wide, so its edge
// is the search radius on whichever map hosts it. The host places this element's origin on the
// search centre; this component only knows pixels.
//
// Desktop (`interactive`): a knob on the east edge resizes, the centre ring-dot moves the area.
// Mobile: no handles — just the radius label on the edge; the slider does the resizing.
const props = defineProps<{ radiusPx: number; label: string; interactive?: boolean; moved?: boolean }>()
const emit = defineEmits<{
  /** Knob dragged: distance from the centre, px. */
  resize: [distancePx: number]
  /** Centre dragged: where it should go, as a px offset from where it is now. */
  move: [delta: { x: number; y: number }]
  /** Keyboard. */
  'resize-step': [direction: 1 | -1]
  nudge: [direction: { x: number; y: number }]
  /** A drag or key adjustment finished. */
  commit: []
}>()

const root = ref<HTMLElement | null>(null)
const dragging = ref<'resize' | 'move' | null>(null)
let grab = { x: 0, y: 0 }

const animated = computed(() => props.radiusPx <= MAX_ANIMATED_RADIUS_PX)
const vars = computed(() => ({ '--r': `${Math.max(0, props.radiusPx)}px` }))

function origin() {
  const rect = root.value?.getBoundingClientRect()
  return { x: rect?.left ?? 0, y: rect?.top ?? 0 }
}

function begin(kind: 'resize' | 'move', event: PointerEvent) {
  if (event.button !== 0) return
  // The map underneath must not start panning.
  event.stopPropagation()
  event.preventDefault()
  ;(event.currentTarget as HTMLElement).setPointerCapture?.(event.pointerId)
  const at = origin()
  grab = kind === 'move' ? { x: event.clientX - at.x, y: event.clientY - at.y } : { x: 0, y: 0 }
  dragging.value = kind
}

function drag(event: PointerEvent) {
  if (!dragging.value) return
  event.stopPropagation()
  const at = origin()
  if (dragging.value === 'resize') emit('resize', Math.hypot(event.clientX - at.x, event.clientY - at.y))
  else emit('move', { x: event.clientX - at.x - grab.x, y: event.clientY - at.y - grab.y })
}

function end(event: PointerEvent) {
  if (!dragging.value) return
  event.stopPropagation()
  ;(event.currentTarget as HTMLElement).releasePointerCapture?.(event.pointerId)
  dragging.value = null
  emit('commit')
}

const ARROWS: Record<string, { x: number; y: number }> = {
  ArrowLeft: { x: -1, y: 0 }, ArrowRight: { x: 1, y: 0 }, ArrowUp: { x: 0, y: -1 }, ArrowDown: { x: 0, y: 1 },
}

function onKnobKey(event: KeyboardEvent) {
  const dir = ARROWS[event.key]
  if (!dir || dir.x === 0) return
  event.preventDefault()
  event.stopPropagation()
  emit('resize-step', dir.x > 0 ? 1 : -1)
  emit('commit')
}

function onCenterKey(event: KeyboardEvent) {
  const dir = ARROWS[event.key]
  if (!dir) return
  event.preventDefault()
  event.stopPropagation()
  emit('nudge', dir)
  emit('commit')
}
</script>

<template>
  <div ref="root" class="ody-radar" :class="{ 'is-dragging': dragging }" :style="vars" data-test="radar">
    <div class="ody-radar-edge" data-test="radar-edge" />
    <template v-if="animated">
      <div class="ody-sweep"><div /></div>
      <div class="ody-ring" />
      <div class="ody-ring" style="animation-delay: 1.7s" />
    </template>

    <template v-if="interactive">
      <button
        type="button" class="ody-radar-center" data-test="radar-center" aria-label="Move search area — drag, or use the arrow keys"
        title="Drag to move the search area" @pointerdown="begin('move', $event)" @pointermove="drag" @pointerup="end" @pointercancel="end"
        @keydown="onCenterKey" @click.stop
      />
      <span v-if="moved" class="ody-mono ody-radar-tag" data-test="radar-moved">search area moved</span>
      <button
        type="button" class="ody-glass ody-radar-knob" data-test="radar-knob" role="slider" :aria-valuetext="label"
        aria-label="Search radius — drag, or use the left and right arrow keys" title="Drag to resize the search area"
        @pointerdown="begin('resize', $event)" @pointermove="drag" @pointerup="end" @pointercancel="end" @keydown="onKnobKey" @click.stop
      >
        <span class="ody-radar-grip" /><span class="ody-mono ody-radar-label" data-test="radar-label">{{ label }}</span>
      </button>
    </template>
    <span v-else class="ody-glass ody-radar-knob is-static" data-test="radar-label-static">
      <span class="ody-mono ody-radar-label" data-test="radar-label">{{ label }}</span>
    </span>
  </div>
</template>
