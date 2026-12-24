<script lang="ts">
/** How high the sheet of a phone stands: only the map, half and half, or all of it. */
export type SheetSize = 'map' | 'half' | 'full'
</script>

<script setup lang="ts">
import { ref } from 'vue'

// The handle of the sheet: it follows the finger, and a tap goes between half and full. For a
// keyboard it is one button that does what the tap does. How it looks stands in AppFrame: a style
// that is not on the first screen would have to be fetched before that is drawn.
const props = defineProps<{ size: SheetSize; heights: () => Record<SheetSize, number> }>()
const emit = defineEmits<{ size: [size: SheetSize]; drag: [height: number | null] }>()

/** Less than this is a tap with an unsteady finger. */
const SLOP_PX = 6
/** px per ms: a flick goes on to the next height in its direction. */
const FLICK = 0.5

const dragging = ref(false)
let from: { y: number; height: number; heights: Record<SheetSize, number> } | null = null
let last = { y: 0, at: 0, speed: 0 }

function down(event: PointerEvent) {
  if (event.button !== 0) return
  const heights = props.heights()
  from = { y: event.clientY, height: heights[props.size], heights }
  last = { y: event.clientY, at: event.timeStamp, speed: 0 }
  ;(event.currentTarget as HTMLElement).setPointerCapture?.(event.pointerId)
}

const heightAt = (y: number) => Math.min(from!.heights.full, Math.max(from!.heights.map, from!.height + from!.y - y))

function move(event: PointerEvent) {
  if (!from) return
  if (!dragging.value && Math.abs(event.clientY - from.y) < SLOP_PX) return
  dragging.value = true
  const elapsed = event.timeStamp - last.at
  if (elapsed > 0) last = { y: event.clientY, at: event.timeStamp, speed: (last.y - event.clientY) / elapsed }
  emit('drag', heightAt(event.clientY))
}

const ORDER: SheetSize[] = ['map', 'half', 'full']
function up(event: PointerEvent) {
  if (from && dragging.value) {
    const height = heightAt(event.clientY)
    const { heights } = from
    // Where it was let go, or where it was thrown.
    const flicked = event.timeStamp - last.at < 80 && Math.abs(last.speed) > FLICK
    const ahead = flicked ? ORDER.filter((size) => (last.speed > 0 ? heights[size] > height : heights[size] < height)) : []
    const choices = ahead.length > 0 ? ahead : ORDER
    emit('size', choices.reduce((best, size) => (Math.abs(heights[size] - height) < Math.abs(heights[best] - height) ? size : best)))
    emit('drag', null)
  }
  from = null
  // The click that ends a drag is no tap.
  setTimeout(() => (dragging.value = false), 0)
}

function cancel() {
  if (dragging.value) emit('drag', null)
  from = null
  dragging.value = false
}

function tap() {
  if (!dragging.value) emit('size', props.size === 'full' ? 'half' : 'full')
}
</script>

<template>
  <button
    type="button" class="ody-handle" :aria-label="size === 'full' ? 'Show the map' : 'Show more of the list'" :aria-expanded="size === 'full'" data-test="handle"
    @pointerdown="down" @pointermove="move" @pointerup="up" @pointercancel="cancel" @click="tap"
  />
</template>
