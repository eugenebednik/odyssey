import { computed, ref } from 'vue'

// Camera logic shared by the live Google map and the keyless placeholder, kept free of the DOM
// and of google.maps so it can be unit-tested. The camera is never locked: the user can always
// pan and zoom, and a re-centre control appears once they have moved away.

export interface Point {
  x: number
  y: number
}

export interface Size {
  width: number
  height: number
}

/** Screen area covered by the glass panels, in px from each edge. */
export interface Padding {
  top: number
  right: number
  bottom: number
  left: number
}

const CONSOLE_WIDTH = 410 + 20
const DETAIL_WIDTH = 320 + 20
const DOCK_WIDTH = 340 + 20

/**
 * Keeps pins out from under the panels: left console (+ detail card or group-trip dock) on
 * desktop, pills + sheet on mobile. The card and the dock share the right-hand column (the dock
 * folds away while a card is open), so the one showing is what counts.
 */
export function panelPadding(options: { mobile: boolean; sheetHeight: number; hasDetail: boolean; hasLocation: boolean; hasDock?: boolean }): Padding {
  if (options.mobile) {
    return { top: 190, right: 28, bottom: (options.hasLocation ? options.sheetHeight : 0) + 28, left: 28 }
  }
  return {
    top: 84,
    right: (options.hasDetail ? DETAIL_WIDTH : options.hasDock ? DOCK_WIDTH : 0) + 48,
    bottom: 56,
    left: (options.hasLocation ? CONSOLE_WIDTH : 0) + 48,
  }
}

/** Offset of the unobstructed area's centre from the container's centre. */
export function safeCenterShift(padding: Padding): Point {
  return { x: (padding.left - padding.right) / 2, y: (padding.top - padding.bottom) / 2 }
}

export function isInSafeArea(point: Point, size: Size, padding: Padding): boolean {
  return (
    point.x >= padding.left &&
    point.x <= size.width - padding.right &&
    point.y >= padding.top &&
    point.y <= size.height - padding.bottom
  )
}

/**
 * How far the map content has to slide (px) so that `point` lands in the middle of the
 * unobstructed area. `null` when it is already visible there — selecting an on-screen venue
 * must not move the camera. `force` is the re-centre button.
 */
export function revealDelta(point: Point, size: Size, padding: Padding, force = false): Point | null {
  if (!force && isInSafeArea(point, size, padding)) return null
  const shift = safeCenterShift(padding)
  return { x: size.width / 2 + shift.x - point.x, y: size.height / 2 + shift.y - point.y }
}

/** The same move expressed for a camera API: the container pixel that must become the new centre. */
export function centerAfterReveal(delta: Point, size: Size): Point {
  return { x: size.width / 2 - delta.x, y: size.height / 2 - delta.y }
}

/** Has `point` (the user's position on screen) drifted from the middle of the unobstructed area? */
export function isAway(point: Point | null, size: Size, padding: Padding, tolerance = 48): boolean {
  if (!point) return true
  const shift = safeCenterShift(padding)
  return Math.hypot(point.x - (size.width / 2 + shift.x), point.y - (size.height / 2 + shift.y)) > tolerance
}

/**
 * Decides when the live map shows its re-centre control: only after the *user* moved the camera
 * and the user's position is no longer where the app framed it. fitBounds / panTo fire the same
 * camera events as a drag, so app-issued moves are bracketed and ignored until the map is idle.
 */
export function createCameraTracker() {
  const panned = ref(false)
  let programmatic = false
  let userMoved = false

  return {
    panned,
    /** Call right before fitBounds / panTo / setZoom issued by the app. */
    beginProgrammatic() {
      programmatic = true
    },
    /** Map `dragstart` / `zoom_changed`. */
    onCameraChange() {
      if (!programmatic) userMoved = true
    },
    /** Map `idle`. `away` = the user's dot is off its framed spot (see `isAway`). */
    onIdle(away: boolean) {
      programmatic = false
      if (userMoved) panned.value = away
    },
    /** The app re-centred or re-framed: the control hides again. */
    reset() {
      userMoved = false
      panned.value = false
    },
  }
}

/** Fitting (a day's loop, a 160 km radar) may zoom far further out than the wheel lets the user go. */
export const MIN_FIT_ZOOM = 0.002
export const MIN_ZOOM = 0.5
export const MAX_ZOOM = 6
/** Pointer travel below this is a click, not a drag. */
export const DRAG_THRESHOLD = 4

/** Pan + zoom state for the placeholder map, which translates / scales its projected layer. */
export function createPanZoom() {
  const offset = ref<Point>({ x: 0, y: 0 })
  const zoom = ref(1)
  const dragging = ref(false)
  let start: Point | null = null
  let origin: Point = { x: 0, y: 0 }
  let moved = false

  const panned = computed(() => Math.abs(offset.value.x) > 0.5 || Math.abs(offset.value.y) > 0.5 || zoom.value !== 1)

  return {
    offset,
    zoom,
    dragging,
    panned,
    dragStart(at: Point) {
      start = at
      origin = { ...offset.value }
      moved = false
    },
    dragMove(at: Point) {
      if (!start) return
      const dx = at.x - start.x
      const dy = at.y - start.y
      if (!moved && Math.hypot(dx, dy) < DRAG_THRESHOLD) return
      moved = true
      dragging.value = true
      offset.value = { x: origin.x + dx, y: origin.y + dy }
    },
    /** Returns true when the gesture was a drag, so the caller can swallow the click that follows. */
    dragEnd(): boolean {
      const wasDrag = moved
      start = null
      moved = false
      dragging.value = false
      return wasDrag
    },
    /** Zooms about `about` (px from the layer's zoom origin — the user anchor), keeping it under the pointer. */
    zoomBy(factor: number, about: Point = { x: 0, y: 0 }) {
      // A fitted view may already sit below MIN_ZOOM: zooming in from there is free, zooming out is not.
      const floor = Math.min(MIN_ZOOM, zoom.value)
      const next = Math.min(MAX_ZOOM, Math.max(floor, zoom.value * factor))
      const applied = next / zoom.value
      if (applied === 1) return
      offset.value = {
        x: about.x - (about.x - offset.value.x) * applied,
        y: about.y - (about.y - offset.value.y) * applied,
      }
      zoom.value = next
    },
    panTo(next: Point) {
      offset.value = { ...next }
    },
    /** Programmatic framing (fitPoints). */
    setView(view: { zoom: number; offset: Point }) {
      zoom.value = view.zoom
      offset.value = { ...view.offset }
    },
    /** Back to the user's position at the default zoom. */
    recenter() {
      offset.value = { x: 0, y: 0 }
      zoom.value = 1
    },
  }
}

/**
 * View for the placeholder map that fits `points` (px offsets from the user anchor at zoom 1) into
 * the area the panels leave free. A point lands on screen at `anchor + point × zoom + offset`.
 */
export function fitPoints(points: Point[], size: Size, padding: Padding, anchor: Point): { zoom: number; offset: Point } | null {
  if (points.length === 0) return null
  const xs = points.map((p) => p.x)
  const ys = points.map((p) => p.y)
  const box = { left: Math.min(...xs), right: Math.max(...xs), top: Math.min(...ys), bottom: Math.max(...ys) }
  const free = { width: Math.max(40, size.width - padding.left - padding.right), height: Math.max(40, size.height - padding.top - padding.bottom) }
  const zoom = Math.min(MAX_ZOOM, Math.max(MIN_FIT_ZOOM, Math.min(free.width / Math.max(1, box.right - box.left), free.height / Math.max(1, box.bottom - box.top))))
  const middle = { x: padding.left + free.width / 2, y: padding.top + free.height / 2 }
  return {
    zoom,
    offset: { x: middle.x - anchor.x - ((box.left + box.right) / 2) * zoom, y: middle.y - anchor.y - ((box.top + box.bottom) / 2) * zoom },
  }
}

export type PanZoom = ReturnType<typeof createPanZoom>
