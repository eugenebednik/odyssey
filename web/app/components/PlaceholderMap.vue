<script setup lang="ts">
import { computed, onBeforeUnmount, onMounted, ref, watch } from 'vue'
import { createPanZoom, fitPoints, revealDelta, type Padding } from '~/lib/mapCamera'
import type { VenueView } from '~/lib/planner'
import type { Coordinates } from '~/types/api'
import { moveByPixels, nudgeMeters, offsetCoordinates, radiusFromDrag, radiusToPixels, stepRadius } from '~/lib/radar'
import type { Radius } from '~/types/api'
import { formatRadius } from '~/utils/format'
import MemberPin from '~/components/MemberPin.vue'
import { DESKTOP_ANCHOR, MOBILE_ANCHOR, pixelsPerMeter, projectToCanvas } from '~/utils/geo'

// The mockup's CSS map, used when no Google Maps key is configured so the whole flow still runs
// locally. Everything is projected from real coordinates relative to the user, and the layer
// drags / zooms like the live map so behaviour stays consistent between the two.
const props = defineProps<{
  /** Group-trip members currently on the map. */
  members?: { id: string, displayName: string, isHost: boolean, position: { lat: number, lng: number } | null }[]
  user: Coordinates | null
  /** Centre of the search area — the user unless the radar was dragged away. */
  center: Coordinates | null
  venues: VenueView[]
  radius: Radius
  radiusMeters: number
  areaMoved?: boolean
  /** The day plan's loop, when one is showing. */
  planPath?: Coordinates[] | null
  padding: Padding
  mobile?: boolean
}>()
const emit = defineEmits<{
  select: [id: string]
  'update:panned': [panned: boolean]
  'preview-radius': [radius: Radius]
  'preview-center': [center: Coordinates]
  'commit-area': []
}>()

const el = ref<HTMLElement | null>(null)
const size = ref({ width: 1180, height: 720 })
const camera = createPanZoom()
let observer: ResizeObserver | undefined
let swallowClick = false

onMounted(() => {
  if (!el.value || typeof ResizeObserver === 'undefined') return
  observer = new ResizeObserver(([entry]) => {
    if (entry) size.value = { width: entry.contentRect.width, height: entry.contentRect.height }
  })
  observer.observe(el.value)
})
onBeforeUnmount(() => observer?.disconnect())

const anchor = computed(() => (props.mobile ? MOBILE_ANCHOR : DESKTOP_ANCHOR))
const anchorPx = computed(() => ({ x: (anchor.value.x / 100) * size.value.width, y: (anchor.value.y / 100) * size.value.height }))
// The scale is pinned to the radius the view was last framed for, so dragging the radar's knob
// grows the ring on a steady map instead of rescaling the map under a fixed ring.
const baseRadius = ref(props.radiusMeters)
const ppm = computed(() => pixelsPerMeter(baseRadius.value, size.value, camera.zoom.value))
const radiusPx = computed(() => radiusToPixels(props.radiusMeters, 1 / ppm.value))
const project = (point: Coordinates) => projectToCanvas(props.user!, point, baseRadius.value, size.value, anchor.value, camera.zoom.value)
const centerAt = computed(() => (props.user && props.center ? project(props.center) : anchor.value))
const pins = computed(() =>
  props.user
    ? props.venues.map((view) => ({
        view,
        at: project(view.venue.location),
      }))
    : [],
)
// The single selected-venue route hides while a plan's loop is on screen.
const route = computed(() => (props.planPath?.length ? null : (pins.value.find((p) => p.view.selected)?.at ?? null)))
/**
 * The people in a group trip, projected like everything else. Without this the panel says
 * someone is "on the map" and the map shows nothing — which is what anyone running Odyssey
 * without a Google Maps key would see.
 */
const memberPoints = computed(() =>
  props.user
    ? (props.members ?? [])
        .filter((m) => m.position !== null)
        .map((m) => ({ id: m.id, name: m.displayName, host: m.isHost, at: project(m.position as Coordinates) }))
    : [],
)

const planPoints = computed(() => (props.user && props.planPath?.length ? props.planPath.map((point) => project(point)).map((at) => `${at.x},${at.y}`).join(' ') : ''))

const layerStyle = computed(() => ({ transform: `translate(${camera.offset.value.x}px, ${camera.offset.value.y}px)` }))
// The grid slides and scales with the layer; the bloom and vignette stay put as atmosphere.
const gridStyle = computed(() => {
  const { x, y } = camera.offset.value
  const big = 120 * camera.zoom.value
  const small = 24 * camera.zoom.value
  const at = `${anchorPx.value.x + x}px ${anchorPx.value.y + y}px`
  return {
    backgroundPosition: `0 0, ${at}, ${at}, ${at}, ${at}`,
    backgroundSize: `100% 100%, ${big}px ${big}px, ${big}px ${big}px, ${small}px ${small}px, ${small}px ${small}px`,
    cursor: camera.dragging.value ? 'grabbing' : 'grab',
  }
})

// Off the home framing = panned / zoomed, or the radius has outgrown the scale it was framed for.
const away = computed(() => camera.panned.value || Math.abs(baseRadius.value - props.radiusMeters) > 1)
watch(away, (panned) => emit('update:panned', panned), { immediate: true })
// A new place or a fresh result set starts from the home framing.
let radarDragging = false

/** Offsets (px from the user anchor, at zoom 1) of `points` — the input fitPoints() wants. */
function offsetsAtZoomOne(points: Coordinates[]) {
  return points.map((point) => {
    const at = projectToCanvas(props.user!, point, baseRadius.value, size.value, anchor.value, 1)
    return { x: ((at.x - anchor.value.x) / 100) * size.value.width, y: ((at.y - anchor.value.y) / 100) * size.value.height }
  })
}

/** Frame the day's loop inside the area the panels leave free. */
function framePlan() {
  if (!props.user || !props.planPath?.length) return
  const view = fitPoints([{ x: 0, y: 0 }, ...offsetsAtZoomOne(props.planPath)], size.value, props.padding, anchorPx.value)
  if (view) camera.setView({ zoom: Math.min(view.zoom, 3), offset: view.offset })
}
watch(() => props.planPath, (path) => (path?.length ? framePlan() : home()))

// The slider grew the radius past the viewport: re-frame so the whole radar is visible again.
watch(() => props.radiusMeters, () => {
  if (radarDragging || props.planPath?.length) return
  if (radiusPx.value > Math.min(size.value.width, size.value.height) * 0.48) home()
})

/** Home framing: the whole search area at the design's scale — and the user too, if the area was moved off them. */
function home() {
  baseRadius.value = props.radiusMeters
  camera.recenter()
  if (!props.areaMoved || !props.user || !props.center) return
  const at = project(props.center)
  const offset = { x: ((at.x - anchor.value.x) / 100) * size.value.width, y: ((at.y - anchor.value.y) / 100) * size.value.height }
  const d = Math.hypot(offset.x, offset.y)
  const r = radiusPx.value
  if (d === 0) return
  // Smallest circle holding the radar and the user; its centre sits on the line between them.
  const bound = Math.max(r, (d + r) / 2)
  const along = (d - (bound - r)) / d
  const zoom = r / bound
  camera.zoomBy(zoom)
  camera.panTo({ x: -offset.x * along * zoom, y: -offset.y * along * zoom })
}
watch([() => props.user?.lat, () => props.user?.lng, () => props.venues.map((v) => v.venue.id).join('|')], home)

// — radar handles → search area —
const mpp = () => 1 / ppm.value
function onResize(distancePx: number) {
  radarDragging = true
  emit('preview-radius', radiusFromDrag(distancePx, mpp(), props.radius.unit))
}
function onMove(delta: { x: number; y: number }) {
  if (props.center) emit('preview-center', moveByPixels(props.center, delta.x, delta.y, mpp()))
}
function onCommit() {
  radarDragging = false
  emit('commit-area')
}
function onNudge(dir: { x: number; y: number }) {
  const by = nudgeMeters(props.radiusMeters)
  if (props.center) emit('preview-center', offsetCoordinates(props.center, dir.x * by, -dir.y * by))
}

// Selecting a venue slides it into the unobstructed area if it is off-screen or under a panel.
watch(
  () => props.venues.find((v) => v.selected)?.venue.id,
  (id) => {
    const pin = id ? pins.value.find((p) => p.view.venue.id === id) : null
    if (!pin) return
    const at = {
      x: (pin.at.x / 100) * size.value.width + camera.offset.value.x,
      y: (pin.at.y / 100) * size.value.height + camera.offset.value.y,
    }
    const delta = revealDelta(at, size.value, props.padding)
    if (delta) camera.panTo({ x: camera.offset.value.x + delta.x, y: camera.offset.value.y + delta.y })
  },
)

function onPointerDown(event: PointerEvent) {
  if (event.button !== 0) return
  camera.dragStart({ x: event.clientX, y: event.clientY })
}

function onPointerMove(event: PointerEvent) {
  const before = camera.dragging.value
  camera.dragMove({ x: event.clientX, y: event.clientY })
  // Capture only once it is a real drag, so plain clicks still reach the pins.
  if (!before && camera.dragging.value) el.value?.setPointerCapture?.(event.pointerId)
}

function onPointerUp(event: PointerEvent) {
  if (camera.dragEnd()) {
    el.value?.releasePointerCapture?.(event.pointerId)
    swallowClick = true
    setTimeout(() => (swallowClick = false), 0)
  }
}

function onWheel(event: WheelEvent) {
  const rect = el.value?.getBoundingClientRect()
  const about = rect
    ? { x: event.clientX - rect.left - anchorPx.value.x, y: event.clientY - rect.top - anchorPx.value.y }
    : { x: 0, y: 0 }
  camera.zoomBy(Math.exp(-event.deltaY * 0.0015), about)
}

const pinNumber = (view: VenueView) => (view.planOrder !== null ? String(view.planOrder).padStart(2, '0') : view.n2)

function onPin(id: string) {
  if (!swallowClick) emit('select', id)
}

defineExpose({
  zoomIn: () => camera.zoomBy(1.4),
  zoomOut: () => camera.zoomBy(1 / 1.4),
  recenter: home,
  camera,
})
</script>

<template>
  <div
    ref="el" class="ody-map2" data-test="placeholder-map" :style="gridStyle" style="touch-action: none; user-select: none; overflow: hidden"
    @pointerdown="onPointerDown" @pointermove="onPointerMove" @pointerup="onPointerUp" @pointercancel="onPointerUp" @wheel.prevent="onWheel"
  >
    <div data-test="layer" style="position: absolute; inset: 0" :style="layerStyle">
      <template v-if="user">
        <svg v-if="areaMoved" class="ody-route ody-area-link" viewBox="0 0 100 100" preserveAspectRatio="none" aria-hidden="true" style="overflow: visible" data-test="area-link">
          <line :x1="anchor.x" :y1="anchor.y" :x2="centerAt.x" :y2="centerAt.y" vector-effect="non-scaling-stroke" />
        </svg>
        <RadarOverlay
          :radius-px="radiusPx" :label="formatRadius(radius)" :interactive="!mobile" :moved="areaMoved"
          :style="{ left: `${centerAt.x}%`, top: `${centerAt.y}%` }" @pointerdown.stop @resize="onResize" @move="onMove"
          @resize-step="emit('preview-radius', stepRadius(radius, $event))" @nudge="onNudge" @commit="onCommit"
        />
      </template>

      <svg v-if="planPoints" class="ody-route ody-plan-route" viewBox="0 0 100 100" preserveAspectRatio="none" aria-hidden="true" style="overflow: visible" data-test="plan-route">
        <polyline class="is-glow" :points="planPoints" vector-effect="non-scaling-stroke" />
        <polyline class="is-line" :points="planPoints" vector-effect="non-scaling-stroke" />
        <polyline class="is-flow" :points="planPoints" vector-effect="non-scaling-stroke" />
      </svg>

      <svg v-if="route" class="ody-route" viewBox="0 0 100 100" preserveAspectRatio="none" aria-hidden="true" style="overflow: visible">
        <line :x1="anchor.x" :y1="anchor.y" :x2="route.x" :y2="route.y" vector-effect="non-scaling-stroke" />
      </svg>

      <button
        v-for="pin in pins" :key="pin.view.venue.id" type="button" class="ody-pin ody-fx" data-test="pin"
        :class="{
          'is-selected': pin.view.selected, 'is-closed': pin.view.status.isClosed && !pin.view.selected && pin.view.planOrder === null,
          'is-picked': pin.view.picked, 'is-planned': pin.view.planOrder !== null, 'is-dimmed': pin.view.dimmed,
        }"
        :style="{ left: `${pin.at.x}%`, top: `${pin.at.y}%`, animationDelay: `${pin.view.index * 70}ms`, zIndex: pin.view.selected ? 3 : 1 }"
        :aria-label="`${pin.view.venue.name} — ${pin.view.status.statusText}`" :aria-pressed="pin.view.selected"
        @click="onPin(pin.view.venue.id)"
      >
        <span v-if="mobile" class="ody-pin-badge">{{ pinNumber(pin.view) }}</span>
        <span v-else class="ody-pin-label">
          <span class="ody-pin-n">{{ pinNumber(pin.view) }}</span>{{ pin.view.venue.name }}
          <span class="ody-pin-dot" :style="{ background: pin.view.selected ? '#161826' : pin.view.status.dot, boxShadow: `0 0 6px ${pin.view.selected ? '#161826' : pin.view.status.dot}` }" />
        </span>
        <span v-if="!mobile && pin.view.venue.knownFor" class="ody-glass ody-pin-tip" data-test="pin-tip">{{ pin.view.venue.name }} · {{ pin.view.venue.knownFor }}</span>
        <span class="ody-pin-stem" />
      </button>

      <MemberPin
        v-for="member in memberPoints" :key="member.id" :name="member.name" :host="member.host"
        :style="{ position: 'absolute', left: `${member.at.x}%`, top: `${member.at.y}%`, zIndex: 1 }"
      />

      <UserPin v-if="user" :mobile="mobile" :style="{ left: `${anchor.x}%`, top: `${anchor.y}%`, zIndex: 2 }" />
    </div>

    <div v-if="!mobile && user" class="ody-map-note" style="left: 450px">Map preview · add a Google Maps key for the live map</div>
  </div>
</template>
