<script setup lang="ts">
import { importLibrary, setOptions } from '@googlemaps/js-api-loader'
import { computed, h, onBeforeUnmount, onMounted, ref, render, watch, type VNode } from 'vue'
import MemberPin from '~/components/MemberPin.vue'
import PlacePin from '~/components/PlacePin.vue'
import RadarOverlay from '~/components/RadarOverlay.vue'
import UserPin from '~/components/UserPin.vue'
import { useFrame } from '~/composables/useFrame'
import { createCameraTracker, type Padding, type Point } from '~/lib/mapCamera'
import type { MapScene } from '~/lib/mapScene'
import type { PlacedPin } from '~/lib/pinLabels'
import { metersPerPixel, radiusToPixels } from '~/lib/radar'
import type { Coordinates } from '~/types/api'
import { NOCTURNE_MAP_STYLE } from '~/utils/mapStyle'
import { fitPadding, layoutPins, UNPLACED } from '~/utils/pin'

// The live Google map. Everything on it is anchored in geographic coordinates (HTML overlays for
// pins, people and the radar, polylines for the way), so it stays where it belongs while the person
// drags and zooms. The camera is never locked.
const props = defineProps<{ scene: MapScene; free: Padding; uncovered?: number | null; apiKey: string; mapId?: string }>()
const emit = defineEmits<{ moved: [moved: boolean]; failed: [] }>()

interface HtmlOverlay extends google.maps.OverlayView {
  readonly el: HTMLElement
  setPosition(position: google.maps.LatLngLiteral): void
  containerPixel(position: google.maps.LatLngLiteral): Point | null
}

const ACCENT = '#9184d9'
/** The least that is shown, across: two places next door to each other are not looked at from ten metres up. */
const CLOSEST_METERS = 300

const el = ref<HTMLElement | null>(null)
const { sideways } = useFrame()
/**
 * Google's logo and its line of text stand at the bottom of the map, and have to be seen. So the map
 * ends where a phone's sheet begins, instead of going on behind it. On a phone held sideways the panel
 * reaches down to the logo at the left, so there the map begins beside it.
 */
const cut = computed(() => ({ left: sideways.value ? props.free.left : 0, bottom: Math.min(props.free.bottom, props.uncovered ?? Infinity) }))
const inside = computed<Padding>(() => ({ ...props.free, bottom: 0 }))
const tracker = createCameraTracker()
let map: google.maps.Map | null = null
let Overlay: (new (position: google.maps.LatLngLiteral, el: HTMLElement) => HtmlOverlay) | null = null
let listeners: google.maps.MapsEventListener[] = []
let lines: google.maps.Polyline[] = []
let resized: ResizeObserver | undefined
/** By kind and id. Moved rather than made anew, so that nothing flickers when a trip is refreshed. */
const overlays = new Map<string, HtmlOverlay>()
let placed: Record<string, PlacedPin> = {}

const toLiteral = (c: Coordinates): google.maps.LatLngLiteral => ({ lat: c.lat, lng: c.lng })
/** Sizes and pixels count from the left edge of the page, as `free` does, wherever the map begins. */
const mapSize = () => ({ width: (el.value?.clientWidth ?? 0) + cut.value.left, height: el.value?.clientHeight ?? 0 })

function defineOverlay() {
  return class extends google.maps.OverlayView implements HtmlOverlay {
    constructor(private position: google.maps.LatLngLiteral, readonly el: HTMLElement) {
      super()
    }

    override onAdd() {
      // All in one pane, so that z-index alone orders them (see the components).
      this.getPanes()?.overlayMouseTarget.appendChild(this.el)
    }

    override draw() {
      const at = this.getProjection()?.fromLatLngToDivPixel(new google.maps.LatLng(this.position))
      const child = this.el.firstElementChild as HTMLElement | null
      if (at && child) child.style.transform = `translate(${at.x}px, ${at.y}px)`
    }

    override onRemove() {
      this.el.remove()
    }

    setPosition(position: google.maps.LatLngLiteral) {
      this.position = position
      this.draw()
    }

    containerPixel(position: google.maps.LatLngLiteral): Point | null {
      const at = this.getProjection()?.fromLatLngToContainerPixel(new google.maps.LatLng(position))
      return at ? { x: at.x + cut.value.left, y: at.y } : null
    }
  }
}

/** Draws one thing, or moves and changes it when it is there already. */
function put(key: string, at: Coordinates, what: VNode): HtmlOverlay {
  let overlay = overlays.get(key)
  if (!overlay) {
    overlay = new Overlay!(toLiteral(at), document.createElement('div'))
    overlay.setMap(map)
    overlays.set(key, overlay)
  }
  render(what, overlay.el)
  overlay.setPosition(toLiteral(at))
  return overlay
}

function drop(key: string) {
  const overlay = overlays.get(key)
  if (!overlay) return
  render(null, overlay.el)
  overlay.setMap(null)
  overlays.delete(key)
}

function draw() {
  if (!map || !Overlay) return
  const { scene } = props
  const wanted = new Set<string>()
  const show = (key: string, at: Coordinates, what: VNode) => {
    wanted.add(key)
    put(key, at, what)
  }
  if (scene.ring) {
    const radiusPx = radiusToPixels(scene.ring.meters, metersPerPixel(scene.ring.center.lat, map.getZoom() ?? 14))
    show('ring', scene.ring.center, h(RadarOverlay, { radiusPx, searching: scene.searching }))
  }
  for (const pin of scene.pins) show(`pin ${pin.id}`, pin, h(PlacePin, { pin, placed: placed[pin.id] ?? UNPLACED, hot: scene.hot === pin.id }))
  for (const mark of scene.marks) show(`mark ${mark.label}`, mark.at, h(UserPin, { label: mark.label }))
  for (const person of scene.people) show(`person ${person.id}`, person, h(MemberPin, { id: person.id, name: person.name, hot: scene.hot === person.id }))
  for (const key of [...overlays.keys()]) if (!wanted.has(key)) drop(key)
}

/** Names and dots depend on where the pins are on screen, so they are settled when the map stands still. */
function place() {
  const any = overlays.values().next().value
  if (!any) return
  const { scene } = props
  const pixel = (at: Coordinates | undefined) => (at ? any.containerPixel(toLiteral(at)) : null)
  placed = layoutPins(scene, (i) => pixel(scene.pins[i]), pixel(scene.marks[0]?.at), mapSize(), inside.value)
  draw()
}

function drawPath() {
  for (const line of lines) line.setMap(null)
  lines = []
  const { path, sketch } = props.scene
  if (!map || !path || path.length < 2) return
  const base = { map, path: path.map(toLiteral), clickable: false, geodesic: true }
  if (sketch) {
    const dash: google.maps.IconSequence = { icon: { path: 'M 0,-1 0,1', strokeOpacity: 1, strokeColor: ACCENT, strokeWeight: 2, scale: 2.5 }, offset: '0', repeat: '11px' }
    lines = [new google.maps.Polyline({ ...base, strokeOpacity: 0, icons: [dash] })]
  } else {
    lines = [
      new google.maps.Polyline({ ...base, strokeColor: ACCENT, strokeOpacity: 0.28, strokeWeight: 8, zIndex: 1 }),
      new google.maps.Polyline({ ...base, strokeColor: ACCENT, strokeOpacity: 1, strokeWeight: 3, zIndex: 2 }),
    ]
  }
}

/** Shows all there is to see, clear of the panels. */
function frame() {
  if (!map || props.scene.fit.length === 0) return
  const bounds = new google.maps.LatLngBounds()
  for (const point of props.scene.fit) bounds.extend(toLiteral(point))
  const least = new google.maps.Circle({ center: bounds.getCenter(), radius: CLOSEST_METERS / 2 }).getBounds()
  if (least) bounds.union(least)
  tracker.beginProgrammatic()
  tracker.reset()
  const padding = fitPadding(inside.value, mapSize())
  map.fitBounds(bounds, { ...padding, left: padding.left - cut.value.left })
}

/**
 * What will be in the middle once the map has its new height. With it, nothing on the map moves while a
 * sheet is pulled off it, nor when somebody has moved the map. Null = it is framed anew.
 */
let middle: google.maps.LatLng | null = null
watch(() => cut.value.bottom, (end, before) => {
  const [center, projection] = [map?.getCenter(), map?.getProjection()]
  middle = null
  if ((props.uncovered == null && !tracker.panned.value) || !center || !projection) return
  const at = projection.fromLatLngToPoint(center)!
  // The world is 256 px wide at zoom 0, and twice as wide with each level.
  middle = projection.fromPointToLatLng(new google.maps.Point(at.x, at.y + (before - end) / 2 / 2 ** (map!.getZoom() ?? 14)))
}, { flush: 'pre' })

function zoomBy(levels: number) {
  tracker.onCameraChange(true)
  map?.setZoom((map.getZoom() ?? 14) + levels)
}

onMounted(async () => {
  try {
    setOptions({ key: props.apiKey, v: 'weekly' })
    ;(window as unknown as { gm_authFailure?: () => void }).gm_authFailure = () => emit('failed')
    const [{ Map: GoogleMapCtor }, { ColorScheme }] = await Promise.all([importLibrary('maps'), importLibrary('core')])
    if (!el.value) return
    Overlay = defineOverlay()
    map = new GoogleMapCtor(el.value, {
      center: toLiteral(props.scene.fit[0] ?? { lat: 24, lng: 0 }),
      zoom: 14,
      // A cloud map id brings its own styling; without one the Nocturne JSON style applies.
      ...(props.mapId ? { mapId: props.mapId, colorScheme: ColorScheme.DARK } : { styles: NOCTURNE_MAP_STYLE }),
      backgroundColor: '#0d0f19',
      disableDefaultUI: true, // zoom and "Show all" are ours
      gestureHandling: 'greedy',
      clickableIcons: false,
      // The arrow keys go from pin to pin, and the map is one stop for the Tab key (MapCanvas).
      keyboardShortcuts: false,
      minZoom: 2,
    })
    listeners = [
      map.addListener('dragstart', () => tracker.onCameraChange(true)),
      map.addListener('zoom_changed', () => {
        tracker.onCameraChange()
        // The ring stays on the distance it stands for.
        draw()
      }),
      map.addListener('idle', () => {
        tracker.onIdle(true)
        place()
      }),
    ]
    if (typeof ResizeObserver !== 'undefined') {
      resized = new ResizeObserver(() => {
        const still = middle
        middle = null
        if (still) map?.setCenter(still)
        else if (!tracker.panned.value) frame()
      })
      resized.observe(el.value)
    }
    draw()
    drawPath()
    frame()
  } catch {
    emit('failed')
  }
})

watch(tracker.panned, (panned) => emit('moved', panned))
// The camera first: names are placed once it stands still.
watch(() => props.scene.step, frame)
watch(() => props.scene.focus, (focus) => {
  if (focus !== null || !tracker.panned.value) frame()
})
watch(() => props.free, () => (tracker.panned.value ? place() : frame()), { flush: 'post' })
watch(() => props.scene, (scene, before) => {
  if (scene.path !== before.path || scene.sketch !== before.sketch) drawPath()
  // What is new or more important than it was gets its place at once.
  place()
  draw()
})

onBeforeUnmount(() => {
  resized?.disconnect()
  for (const listener of listeners) listener.remove()
  for (const line of lines) line.setMap(null)
  for (const key of [...overlays.keys()]) drop(key)
  map = null
})

defineExpose({
  zoomIn: () => zoomBy(1),
  zoomOut: () => zoomBy(-1),
  showAll: frame,
})
</script>

<template>
  <div ref="el" class="ody-live" :style="{ left: `${cut.left}px`, bottom: `${cut.bottom}px` }" data-test="google-map" />
</template>

<style scoped>
.ody-live { position: absolute; inset: 0; background: var(--ody-ground); }
</style>
