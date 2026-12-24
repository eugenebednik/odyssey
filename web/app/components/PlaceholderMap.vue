<script setup lang="ts">
import { computed, onBeforeUnmount, onMounted, ref, watch } from 'vue'
import MemberPin from '~/components/MemberPin.vue'
import PlacePin from '~/components/PlacePin.vue'
import RadarOverlay from '~/components/RadarOverlay.vue'
import UserPin from '~/components/UserPin.vue'
import { createPanZoom, fit, type Padding, type Point } from '~/lib/mapCamera'
import type { MapScene } from '~/lib/mapScene'
import type { Coordinates } from '~/types/api'
import { offsetMeters } from '~/utils/geo'
import { fitPadding, layoutPins, UNPLACED } from '~/utils/pin'

// A map without tiles, for when there is no Google Maps key or Google's map does not load. It draws
// the same scene from the same coordinates, and is dragged and zoomed the same way.
const props = defineProps<{ scene: MapScene; free: Padding; note?: string }>()
const emit = defineEmits<{ moved: [moved: boolean] }>()

/** At zoom 1: a kilometre is 100 px. */
const PX_PER_METER = 0.1
/** Two places next door to each other are not shown from ten metres up. */
const CLOSEST = 4
const GLIDE_MS = 280

const el = ref<HTMLElement | null>(null)
const size = ref({ width: 1180, height: 720 })
const camera = createPanZoom()
/** Everything is measured from here; it changes only with the place, so that nothing jumps in between. */
const origin = ref<Coordinates>(props.scene.fit[0] ?? { lat: 0, lng: 0 })

let observer: ResizeObserver | undefined
let glide = 0
onMounted(() => {
  const box = el.value?.getBoundingClientRect()
  if (box && box.width > 0) size.value = { width: box.width, height: box.height }
  if (typeof ResizeObserver !== 'undefined') {
    observer = new ResizeObserver(([entry]) => {
      if (entry) size.value = { width: entry.contentRect.width, height: entry.contentRect.height }
    })
    observer.observe(el.value!)
  }
  frame()
})
onBeforeUnmount(() => {
  observer?.disconnect()
  cancelAnimationFrame(glide)
})

const center = computed(() => ({ x: size.value.width / 2, y: size.value.height / 2 }))
const flat = (at: Coordinates): Point => {
  const { east, north } = offsetMeters(origin.value, at)
  return { x: east * PX_PER_METER, y: -north * PX_PER_METER }
}
const project = (at: Coordinates): Point => {
  const from = flat(at)
  return {
    x: center.value.x + from.x * camera.zoom.value + camera.offset.value.x,
    y: center.value.y + from.y * camera.zoom.value + camera.offset.value.y,
  }
}
const at = (point: Point) => ({ transform: `translate(${point.x.toFixed(1)}px, ${point.y.toFixed(1)}px)` })

const spots = computed(() => props.scene.pins.map(project))
const marks = computed(() => props.scene.marks.map((mark) => ({ label: mark.label, at: project(mark.at) })))
const placed = computed(() => layoutPins(props.scene, (i) => spots.value[i]!, marks.value[0]?.at ?? null, size.value, props.free))
const line = computed(() => props.scene.path?.map(project).map((p) => `${p.x.toFixed(1)},${p.y.toFixed(1)}`).join(' ') ?? '')

/** The grid slides and grows with the map; without it a drag would seem to move the pins alone. */
const ground = computed(() => {
  const { x, y } = project(origin.value)
  // Powers of two, so that the lines stay about as far apart at any zoom.
  const step = 100 * 2 ** (Math.log2(camera.zoom.value) % 1)
  return { backgroundPosition: `${x}px ${y}px`, backgroundSize: `${step}px ${step}px`, cursor: camera.dragging.value ? 'grabbing' : 'grab' }
})

/** Shows all there is to see. */
function frame(smooth = false) {
  const { fit: points } = props.scene
  if (points.length === 0) return
  const view = fit(points.map(flat), size.value, fitPadding(props.free, size.value), center.value)
  if (!view) return
  const zoom = Math.min(CLOSEST, view.zoom)
  const shrink = zoom / view.zoom
  // Around the middle of the free area, when it is not to come as near as it could.
  const pad = fitPadding(props.free, size.value)
  const middle = { x: (pad.left + size.value.width - pad.right) / 2 - center.value.x, y: (pad.top + size.value.height - pad.bottom) / 2 - center.value.y }
  moved(false)
  goTo({ zoom, offset: { x: middle.x + (view.offset.x - middle.x) * shrink, y: middle.y + (view.offset.y - middle.y) * shrink } }, smooth)
}

function goTo(to: { zoom: number; offset: Point }, smooth: boolean) {
  cancelAnimationFrame(glide)
  if (!smooth || window.matchMedia?.('(prefers-reduced-motion: reduce)').matches) return camera.setView(to)
  const from = { zoom: camera.zoom.value, offset: { ...camera.offset.value } }
  const began = performance.now()
  const step = (now: number) => {
    const t = Math.min(1, Math.max(0, (now - began) / GLIDE_MS))
    const eased = 1 - (1 - t) ** 3
    camera.setView({
      zoom: from.zoom * (to.zoom / from.zoom) ** eased,
      offset: { x: from.offset.x + (to.offset.x - from.offset.x) * eased, y: from.offset.y + (to.offset.y - from.offset.y) * eased },
    })
    if (t < 1) glide = requestAnimationFrame(step)
  }
  glide = requestAnimationFrame(step)
}

const movedByHand = ref(false)
function moved(byHand: boolean) {
  if (byHand) cancelAnimationFrame(glide)
  if (movedByHand.value === byHand) return
  movedByHand.value = byHand
  emit('moved', byHand)
}

// A new step fits anew. So does opening a row; closing one, or a panel that changes its size, only
// while the person has not moved the map themselves.
watch(() => props.scene.step, () => {
  const place = props.scene.fit[0]
  const far = place && Math.abs(offsetMeters(origin.value, place).east) + Math.abs(offsetMeters(origin.value, place).north) > 50_000
  if (far) origin.value = place
  frame(!far)
})
watch(() => props.scene.focus, (focus) => {
  if (focus !== null || !movedByHand.value) frame(true)
})
watch(() => [props.free, size.value], () => {
  if (!movedByHand.value) frame()
})

function onPointerDown(event: PointerEvent) {
  if (event.button === 0) camera.dragStart({ x: event.clientX, y: event.clientY })
}
function onPointerMove(event: PointerEvent) {
  const before = camera.dragging.value
  camera.dragMove({ x: event.clientX, y: event.clientY })
  if (!camera.dragging.value) return
  // Captured only once it is a real drag, so that a plain press still reaches the pins.
  if (!before) el.value?.setPointerCapture?.(event.pointerId)
  moved(true)
}
function onPointerUp(event: PointerEvent) {
  if (camera.dragEnd()) el.value?.releasePointerCapture?.(event.pointerId)
}
function zoomAt(factor: number, about: Point) {
  camera.zoomBy(factor, { x: about.x - center.value.x, y: about.y - center.value.y })
  moved(true)
}
function onWheel(event: WheelEvent) {
  const box = el.value?.getBoundingClientRect()
  zoomAt(Math.exp(-event.deltaY * 0.0015), { x: event.clientX - (box?.left ?? 0), y: event.clientY - (box?.top ?? 0) })
}

defineExpose({
  zoomIn: () => zoomAt(1.5, center.value),
  zoomOut: () => zoomAt(1 / 1.5, center.value),
  showAll: () => frame(true),
})
</script>

<template>
  <div
    ref="el" class="ody-ground" :style="ground" data-test="placeholder-map" @pointerdown="onPointerDown"
    @pointermove="onPointerMove" @pointerup="onPointerUp" @pointercancel="onPointerUp" @wheel.prevent="onWheel"
  >
    <RadarOverlay
      v-if="scene.ring" :style="at(project(scene.ring.center))" :radius-px="scene.ring.meters * PX_PER_METER * camera.zoom.value" :searching="scene.searching"
    />
    <svg v-if="line" class="ody-way" :class="{ 'is-sketch': scene.sketch }" aria-hidden="true" data-test="path">
      <polyline v-if="!scene.sketch" class="is-glow" :points="line" />
      <polyline class="is-line" :points="line" />
    </svg>
    <PlacePin
      v-for="(pin, i) in scene.pins" :key="pin.id" :pin="pin" :placed="placed[pin.id] ?? UNPLACED" :hot="scene.hot === pin.id" :style="at(spots[i]!)"
    />
    <UserPin v-for="mark in marks" :key="mark.label" :label="mark.label" :style="at(mark.at)" />
    <MemberPin v-for="person in scene.people" :id="person.id" :key="person.id" :name="person.name" :hot="scene.hot === person.id" :style="at(project(person))" />
    <p v-if="note" class="ody-ground-note">{{ note }}</p>
  </div>
</template>

<style scoped>
.ody-ground {
  position: absolute; inset: 0; overflow: hidden; touch-action: none; user-select: none; background-color: var(--ody-ground);
  background-image: linear-gradient(rgba(145, 132, 217, 0.09) 1px, transparent 1px), linear-gradient(90deg, rgba(145, 132, 217, 0.09) 1px, transparent 1px);
}
.ody-way { position: absolute; inset: 0; width: 100%; height: 100%; pointer-events: none; }
.ody-way polyline { fill: none; stroke-linejoin: round; stroke-linecap: round; }
.ody-way .is-glow { stroke: rgba(145, 132, 217, 0.28); stroke-width: 8; }
.ody-way .is-line { stroke: var(--ody-accent); stroke-width: 3; filter: drop-shadow(0 0 5px rgba(145, 132, 217, 0.8)); }
.ody-way.is-sketch .is-line { stroke-width: 2; stroke-dasharray: 5 6; }
.ody-ground-note { position: absolute; right: 80px; bottom: 14px; font-size: 0.75rem; color: var(--ody-muted); pointer-events: none; }
@media (max-width: 699px) { .ody-ground-note { display: none; } }
</style>
