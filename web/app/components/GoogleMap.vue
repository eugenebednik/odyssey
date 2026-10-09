<script setup lang="ts">
import { importLibrary, setOptions } from '@googlemaps/js-api-loader'
import { h, onBeforeUnmount, onMounted, ref, render, watch } from 'vue'
import RadarOverlay from '~/components/RadarOverlay.vue'
import MemberPin from '~/components/MemberPin.vue'
import StopPin from '~/components/StopPin.vue'
import UserPin from '~/components/UserPin.vue'
import { centerAfterReveal, createCameraTracker, isAway, revealDelta, type Padding, type Point } from '~/lib/mapCamera'
import type { VenueView } from '~/lib/planner'
import { metersPerPixel, moveByPixels, nudgeMeters, offsetCoordinates, radiusFromDrag, radiusToPixels, stepRadius } from '~/lib/radar'
import type { Coordinates, Radius } from '~/types/api'
import { formatRadius } from '~/utils/format'
import { NOCTURNE_MAP_STYLE } from '~/utils/mapStyle'
import { buildPinElement, updatePinElement } from '~/utils/pin'

// The live Google map. Every overlay is anchored in geographic coordinates — HTML overlays for the
// radar, the user pin and the venue pins, polylines for the route and the "moved" link — so it all
// stays glued to the map while the user pans and zooms. The camera is never locked.
const props = defineProps<{
  /** Other people in a group trip who are currently on the map. */
  members?: { id: string, displayName: string, isHost: boolean, position: { lat: number, lng: number } | null }[]
  /**
   * The stops of a trip's shared plan, for a member who has no venues of their own. The host
   * sees the same places through `venues`, having picked them.
   */
  stops?: { name: string, lat: number, lng: number }[]
  /** Which stop this member is heading for, drawn brighter than the rest. */
  headingFor?: number | null
  apiKey: string
  mapId?: string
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
  failed: []
  'update:panned': [panned: boolean]
  'preview-radius': [radius: Radius]
  'preview-center': [center: Coordinates]
  'commit-area': []
}>()

interface HtmlOverlay extends google.maps.OverlayView {
  readonly el: HTMLElement
  setPosition(position: google.maps.LatLngLiteral): void
  containerPixel(position: google.maps.LatLngLiteral): Point | null
  latLngAt(pixel: Point): google.maps.LatLng | null
}

const WORLD_VIEW = { center: { lat: 24, lng: 0 }, zoom: 3 }
const ACCENT = '#9184d9'
// Radar under everything, venue pins above it, the user pin above those, a selected venue on top.
const Z = { radar: 0, pin: 1, user: 2, selected: 3 }

let configured = false
const el = ref<HTMLElement | null>(null)
const tracker = createCameraTracker()
const zoom = ref(WORLD_VIEW.zoom)
let map: google.maps.Map | null = null
let Overlay: (new (position: google.maps.LatLngLiteral, el: HTMLElement, zIndex: number) => HtmlOverlay) | null = null
let radar: HtmlOverlay | null = null
let userPin: HtmlOverlay | null = null
let route: google.maps.Polyline | null = null

let areaLink: google.maps.Polyline | null = null
let planLines: google.maps.Polyline[] = []
let planTimer: ReturnType<typeof setInterval> | undefined
let hadPlan = false
/** A radar handle is mid-drag: re-framing now would move the map under the pointer. */
let radarDragging = false
let dashTimer: ReturnType<typeof setInterval> | undefined
const pins = new Map<string, HtmlOverlay>()
let listeners: google.maps.MapsEventListener[] = []
let pinSignature = ''

const reducedMotion = () => typeof window.matchMedia === 'function' && window.matchMedia('(prefers-reduced-motion: reduce)').matches
const toLiteral = (c: Coordinates): google.maps.LatLngLiteral => ({ lat: c.lat, lng: c.lng })
const mapSize = () => ({ width: el.value?.clientWidth ?? 0, height: el.value?.clientHeight ?? 0 })
const mpp = () => metersPerPixel(props.center?.lat ?? 0, zoom.value)

function defineOverlay() {
  return class extends google.maps.OverlayView implements HtmlOverlay {
    constructor(private position: google.maps.LatLngLiteral, readonly el: HTMLElement, zIndex: number) {
      super()
      this.el.style.position = 'absolute'
      this.el.style.zIndex = String(zIndex)
    }

    override onAdd() {
      // All overlays share the one pane so z-index alone orders radar < pins < user pin < selected.
      this.getPanes()?.overlayMouseTarget.appendChild(this.el)
    }

    override draw() {
      const at = this.getProjection()?.fromLatLngToDivPixel(new google.maps.LatLng(this.position))
      if (!at) return
      this.el.style.left = `${at.x}px`
      this.el.style.top = `${at.y}px`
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
      return at ? { x: at.x, y: at.y } : null
    }

    latLngAt(pixel: Point) {
      return this.getProjection()?.fromContainerPixelToLatLng(new google.maps.Point(pixel.x, pixel.y)) ?? null
    }
  }
}

function dashed(color: string, opacity: number, weight: number, repeat: string): google.maps.IconSequence {
  return { icon: { path: 'M 0,-1 0,1', strokeOpacity: opacity, strokeColor: color, strokeWeight: weight, scale: 3 }, offset: '0px', repeat }
}

/** Home framing: the whole search area, the user, and any results — clear of the glass panels. */
function frame() {
  if (!map || !props.user || !props.center) return
  tracker.beginProgrammatic()
  tracker.reset()
  const area = new google.maps.Circle({ center: toLiteral(props.center), radius: props.radiusMeters }).getBounds()
  const bounds = new google.maps.LatLngBounds()
  if (props.planPath?.length) {
    // A plan on screen: frame the loop (the YOU pin is its start and finish).
    for (const point of props.planPath) bounds.extend(toLiteral(point))
    bounds.extend(toLiteral(props.user))
  } else {
    if (area) bounds.union(area)
    bounds.extend(toLiteral(props.user))
    for (const view of props.venues) bounds.extend(toLiteral(view.venue.location))
  }
  map.fitBounds(bounds, { ...props.padding })
}

/** Slides `position` into the unobstructed area. `force` = the re-centre button. */
function reveal(position: google.maps.LatLngLiteral, force = false) {
  if (!map || !radar) return
  const at = radar.containerPixel(position)
  if (!at) return
  const delta = revealDelta(at, mapSize(), props.padding, force)
  if (!delta) return
  const center = radar.latLngAt(centerAfterReveal(delta, mapSize()))
  if (!center) return
  tracker.beginProgrammatic()
  map.panTo(center)
}

function drawRadar() {
  if (!radar || !props.center) return
  render(
    h(RadarOverlay, {
      radiusPx: radiusToPixels(props.radiusMeters, mpp()),
      label: formatRadius(props.radius),
      interactive: !props.mobile,
      moved: !!props.areaMoved,
      onResize: (distancePx: number) => {
        radarDragging = true
        emit('preview-radius', radiusFromDrag(distancePx, mpp(), props.radius.unit))
      },
      onMove: (delta: Point) => props.center && emit('preview-center', moveByPixels(props.center, delta.x, delta.y, mpp())),
      'onResize-step': (direction: 1 | -1) => emit('preview-radius', stepRadius(props.radius, direction)),
      onNudge: (dir: Point) => {
        const by = nudgeMeters(props.radiusMeters)
        if (props.center) emit('preview-center', offsetCoordinates(props.center, dir.x * by, -dir.y * by))
      },
      onCommit: () => {
        radarDragging = false
        emit('commit-area')
        // Idle: re-frame for the new area now. With results showing, the fresh result set re-frames.
        if (!props.venues.length) frame()
      },
    }),
    radar.el,
  )
}

function syncArea() {
  if (!map || !Overlay) return
  if (!props.user || !props.center) {
    for (const overlay of [radar, userPin]) overlay?.el.style.setProperty('display', 'none')
    areaLink?.setMap(null)
    return
  }
  if (!radar) {
    const node = document.createElement('div')
    // Only the radar's own handles may take gestures away from the map.
    google.maps.OverlayView.preventMapHitsAndGesturesFrom(node)
    node.style.pointerEvents = 'none'
    radar = new Overlay(toLiteral(props.center), node, Z.radar)
    radar.setMap(map)
  }
  if (!userPin) {
    const node = document.createElement('div')
    node.style.pointerEvents = 'none'
    userPin = new Overlay(toLiteral(props.user), node, Z.user)
    userPin.setMap(map)
  }
  radar.el.style.removeProperty('display')
  userPin.el.style.removeProperty('display')
  radar.setPosition(toLiteral(props.center))
  userPin.setPosition(toLiteral(props.user))
  render(h(UserPin, { mobile: !!props.mobile }), userPin.el)
  drawRadar()

  // Faint dashed hairline from the user to a moved search area.
  if (props.areaMoved) {
    areaLink ??= new google.maps.Polyline({ strokeOpacity: 0, clickable: false, geodesic: true, zIndex: 0 })
    areaLink.setOptions({ map, path: [toLiteral(props.user), toLiteral(props.center)], icons: [dashed(ACCENT, 0.55, 1, '10px')] })
  } else {
    areaLink?.setMap(null)
  }
}

/**
 * One overlay per person, reused across refreshes and removed when they stop sharing or leave.
 * Rebuilding them every five seconds would make the pins flicker as the trip refreshes.
 */
const memberPins = new Map<string, HtmlOverlay>()
const stopPins = new Map<number, HtmlOverlay>()

function syncMembers() {
  if (!map || !Overlay) return

  const live = (props.members ?? []).filter((m) => m.position !== null)
  const seen = new Set(live.map((m) => m.id))

  for (const [id, overlay] of memberPins) {
    if (!seen.has(id)) {
      overlay.setMap(null)
      memberPins.delete(id)
    }
  }

  for (const member of live) {
    let overlay = memberPins.get(member.id)
    if (!overlay) {
      const node = document.createElement('div')
      node.style.pointerEvents = 'none'
      overlay = new Overlay(member.position as google.maps.LatLngLiteral, node, Z.user - 1)
      overlay.setMap(map)
      memberPins.set(member.id, overlay)
    }
    overlay.setPosition(member.position as google.maps.LatLngLiteral)
    render(h(MemberPin, { name: member.displayName, host: member.isHost }), overlay.el)
  }
}

/**
 * The shared plan's stops, for somebody who joined the trip rather than planned it. They are
 * numbered the way the itinerary numbers them, so "02" on the map is "02" in the list.
 */
function syncStops() {
  if (!map || !Overlay) return

  const stops = props.stops ?? []

  for (const [index, overlay] of stopPins) {
    if (index >= stops.length) {
      overlay.setMap(null)
      stopPins.delete(index)
    }
  }

  const Build = Overlay
  stops.forEach((stop, index) => {
    let overlay = stopPins.get(index)
    if (!overlay) {
      const node = document.createElement('div')
      node.style.pointerEvents = 'none'
      overlay = new Build({ lat: stop.lat, lng: stop.lng }, node, Z.user - 2)
      overlay.setMap(map)
      stopPins.set(index, overlay)
    }
    overlay.setPosition({ lat: stop.lat, lng: stop.lng })
    render(h(StopPin, {
      name: stop.name,
      index: index + 1,
      heading: props.headingFor === index,
    }), overlay.el)
  })
}

function onUserChanged() {
  if (!map) return
  syncArea()
  if (props.user) frame()
  else {
    tracker.beginProgrammatic()
    tracker.reset()
    map.setOptions(WORLD_VIEW)
  }
}

function syncPins() {
  if (!map || !Overlay) return
  const signature = `${props.mobile ? 'm' : 'd'}:${props.venues.map((v) => v.venue.id).join('|')}`
  if (signature !== pinSignature) {
    pinSignature = signature
    for (const pin of pins.values()) pin.setMap(null)
    pins.clear()
    for (const view of props.venues) {
      const node = buildPinElement(view, !!props.mobile)
      node.classList.remove('is-marker')
      node.classList.add('ody-fx')
      node.style.animationDelay = `${view.index * 70}ms`
      // A drag that starts on a pin still ends in a click — only treat a still pointer as a tap.
      let down: Point | null = null
      node.addEventListener('pointerdown', (event) => (down = { x: event.clientX, y: event.clientY }))
      node.addEventListener('click', (event) => {
        if (down && Math.hypot(event.clientX - down.x, event.clientY - down.y) > 5) return
        emit('select', view.venue.id)
      })
      const pin = new Overlay(toLiteral(view.venue.location), node, Z.pin)
      pin.setMap(map)
      pins.set(view.venue.id, pin)
    }
    if (props.user) frame()
  }
  for (const view of props.venues) {
    const pin = pins.get(view.venue.id)
    if (!pin) continue
    updatePinElement(pin.el, view)
    pin.el.style.zIndex = String(view.selected ? Z.selected : Z.pin)
  }
}

/** The slider grew the radius past the viewport: zoom out so the whole radar is visible again. */
function fitGrownRadar() {
  if (!map || !props.center || radarDragging || props.planPath?.length) return
  const view = map.getBounds()
  const area = new google.maps.Circle({ center: toLiteral(props.center), radius: props.radiusMeters }).getBounds()
  if (view && area && !(view.contains(area.getNorthEast()) && view.contains(area.getSouthWest()))) frame()
}

/**
 * The day's loop: a soft glow, the solid accent line, and light dashes flowing in travel direction.
 * While it shows, the single "selected venue" route is hidden.
 */
function syncPlan() {
  if (!map) return
  clearInterval(planTimer)
  for (const line of planLines) line.setMap(null)
  planLines = []
  const path = props.planPath?.map(toLiteral)
  if (!path || path.length < 2) {
    syncRoute(false)
    // The plan was closed: back from the loop's framing to the search area's.
    if (hadPlan) frame()
    hadPlan = false
    return
  }
  hadPlan = true
  route?.setMap(null)
  clearInterval(dashTimer)
  const flow: google.maps.IconSequence = {
    icon: { path: 'M 0,-1 0,1', strokeOpacity: 0.9, strokeColor: '#e7e5fe', strokeWeight: 1.2, scale: 2 },
    offset: '0px',
    repeat: '24px',
  }
  const base = { map, path, clickable: false, geodesic: true }
  const flowLine = new google.maps.Polyline({ ...base, strokeOpacity: 0, icons: [flow], zIndex: 4 })
  planLines = [
    new google.maps.Polyline({ ...base, strokeColor: ACCENT, strokeOpacity: 0.28, strokeWeight: 8, zIndex: 2 }),
    new google.maps.Polyline({ ...base, strokeColor: ACCENT, strokeOpacity: 1, strokeWeight: 2.5, zIndex: 3 }),
    flowLine,
  ]
  if (!reducedMotion()) {
    let step = 0
    planTimer = setInterval(() => {
      step = (step + 1) % 24
      flowLine.set('icons', [{ ...flow, offset: `${step}px` }])
    }, 60)
  }
  frame()
}

/** The route always runs from the USER (not the radar centre) to the selected venue. */
function syncRoute(panIntoView: boolean) {
  if (!map) return
  clearInterval(dashTimer)
  const selected = props.venues.find((v) => v.selected)
  if (!selected || !props.user || props.planPath?.length) {
    route?.setMap(null)
    // In a plan, focusing a stop still brings it into view.
    if (selected && panIntoView && props.planPath?.length) reveal(toLiteral(selected.venue.location))
    return
  }
  const dash = dashed(ACCENT, 1, 1.5, '12px')
  route ??= new google.maps.Polyline({ strokeOpacity: 0, clickable: false, geodesic: true, zIndex: 1 })
  route.setOptions({ map, path: [toLiteral(props.user), toLiteral(selected.venue.location)], icons: [dash] })
  if (!reducedMotion()) {
    let step = 0
    dashTimer = setInterval(() => {
      step = (step + 1) % 12
      route?.set('icons', [{ ...dash, offset: `${step}px` }])
    }, 80)
  }
  if (panIntoView) reveal(toLiteral(selected.venue.location))
}

onMounted(async () => {
  try {
    if (!configured) {
      setOptions({ key: props.apiKey, v: 'weekly' })
      configured = true
    }
    ;(window as unknown as { gm_authFailure?: () => void }).gm_authFailure = () => emit('failed')
    const [{ Map: GoogleMapCtor }, { ColorScheme }] = await Promise.all([importLibrary('maps'), importLibrary('core')])
    if (!el.value) return
    Overlay = defineOverlay()
    map = new GoogleMapCtor(el.value, {
      ...WORLD_VIEW,
      // A cloud map id brings its own styling; without one the Nocturne JSON style applies.
      ...(props.mapId ? { mapId: props.mapId, colorScheme: ColorScheme.DARK } : { styles: NOCTURNE_MAP_STYLE }),
      backgroundColor: '#12141f',
      disableDefaultUI: true, // zoom + re-centre are our own glass controls
      gestureHandling: 'greedy',
      draggable: true,
      scrollwheel: true,
      clickableIcons: false,
      keyboardShortcuts: true,
      minZoom: 2,
    })
    listeners = [
      map.addListener('dragstart', () => tracker.onCameraChange()),
      map.addListener('zoom_changed', () => {
        tracker.onCameraChange()
        // Zooming the map scales the radar: its edge stays on the search radius.
        zoom.value = map?.getZoom() ?? zoom.value
        drawRadar()
      }),
      map.addListener('idle', () => {
        const at = props.user && radar ? radar.containerPixel(toLiteral(props.user)) : null
        tracker.onIdle(!!props.user && isAway(at, mapSize(), props.padding))
      }),
    ]
    onUserChanged()
    syncPins()
    syncRoute(false)
    syncPlan()
  } catch {
    emit('failed')
  }
})

watch(tracker.panned, (panned) => emit('update:panned', panned), { immediate: true })
watch([() => props.user?.lat, () => props.user?.lng], onUserChanged)
watch([() => props.center?.lat, () => props.center?.lng, () => props.radiusMeters, () => props.radius.unit, () => props.areaMoved, () => props.mobile], syncArea)
watch(() => [props.venues, props.mobile], syncPins, { deep: false })
watch(() => props.planPath, syncPlan)
// Deep, because the refresh replaces positions inside the same member objects.
watch(() => props.members, syncMembers, { deep: true })
watch(() => [props.stops, props.headingFor], syncStops, { deep: true })
watch(() => props.radiusMeters, fitGrownRadar)
watch(() => props.venues.find((v) => v.selected)?.venue.id, () => syncRoute(true))

onBeforeUnmount(() => {
  clearInterval(dashTimer)
  clearInterval(planTimer)
  for (const line of planLines) line.setMap(null)
  for (const listener of listeners) listener.remove()
  for (const pin of pins.values()) pin.setMap(null)
  pins.clear()
  for (const overlay of [radar, userPin]) {
    if (overlay) render(null, overlay.el)
    overlay?.setMap(null)
  }
  route?.setMap(null)
  areaLink?.setMap(null)
  map = null
})

defineExpose({
  zoomIn: () => map?.setZoom((map.getZoom() ?? 14) + 1),
  zoomOut: () => map?.setZoom((map.getZoom() ?? 14) - 1),
  recenter: () => {
    if (!props.user) return
    tracker.reset()
    reveal(toLiteral(props.user), true)
  },
  /** The slider (not a radar handle) changed the radius while idle: frame the new area. */
  frame,
})
</script>

<template>
  <div ref="el" class="ody-gmap" data-test="google-map" />
</template>
