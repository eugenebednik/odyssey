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

export interface Rect {
  left: number
  top: number
  right: number
  bottom: number
}

/** Screen area covered by the panels, in px from each edge. */
export interface Padding {
  top: number
  right: number
  bottom: number
  left: number
}

const NOTHING: Padding = { top: 0, right: 0, bottom: 0, left: 0 }

/**
 * What is left of the map beside the things that lie over it (the column or the sheet, the step
 * bar), from their real rectangles: they are as high and as wide as their content and the text size
 * make them. Every one of them stands at an edge, so each is cut off on the side that leaves the most.
 */
export function freeArea(map: Rect, covers: readonly Rect[], margin = 28): Padding {
  let free: Rect = { ...map }
  const area = (r: Rect) => Math.max(0, r.right - r.left) * Math.max(0, r.bottom - r.top)
  for (const cover of [...covers].sort((a, b) => area(b) - area(a))) {
    if (cover.left >= free.right || cover.right <= free.left || cover.top >= free.bottom || cover.bottom <= free.top) continue
    const cuts: Rect[] = [
      { ...free, left: cover.right }, { ...free, right: cover.left }, { ...free, top: cover.bottom }, { ...free, bottom: cover.top },
    ]
    free = cuts.reduce((best, cut) => (area(cut) > area(best) ? cut : best))
  }
  // All of it is covered: then the middle of the map is as good as any other place.
  if (area(free) === 0) return { ...NOTHING }
  return {
    top: free.top - map.top + margin, right: map.right - free.right + margin, bottom: map.bottom - free.bottom + margin, left: free.left - map.left + margin,
  }
}

/** The same area as a rectangle in px of the map, for the names on the pins. */
export function freeRect(size: Size, padding: Padding): Rect {
  return { left: padding.left, top: padding.top, right: size.width - padding.right, bottom: size.height - padding.bottom }
}

/** Offset of the unobstructed area's centre from the container's centre. */
export function safeCenterShift(padding: Padding): Point {
  return { x: (padding.left - padding.right) / 2, y: (padding.top - padding.bottom) / 2 }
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
    /**
     * Map `dragstart` / `zoom_changed`. `byHand` = it can only have been the person: after a fit
     * that changed nothing there is no `idle`, and what they do next would pass for the app's own.
     */
    onCameraChange(byHand = false) {
      if (byHand) programmatic = false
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

/** Fitting (a day's loop, everyone in a trip) may zoom far further out than the wheel lets the user go. */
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
    /** Programmatic framing (`fit`). */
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
 * The view that has all `points` in the free area. They are px offsets from `anchor` at zoom 1, and
 * one lands on screen at `anchor + point × zoom + offset`.
 */
export function fit(points: readonly Point[], size: Size, free: Padding, anchor: Point): { zoom: number; offset: Point } | null {
  if (points.length === 0) return null
  const xs = points.map((p) => p.x)
  const ys = points.map((p) => p.y)
  const box = { left: Math.min(...xs), right: Math.max(...xs), top: Math.min(...ys), bottom: Math.max(...ys) }
  const width = Math.max(40, size.width - free.left - free.right)
  const height = Math.max(40, size.height - free.top - free.bottom)
  const zoom = Math.min(MAX_ZOOM, Math.max(MIN_FIT_ZOOM, Math.min(width / Math.max(1, box.right - box.left), height / Math.max(1, box.bottom - box.top))))
  return {
    zoom,
    offset: {
      x: free.left + width / 2 - anchor.x - ((box.left + box.right) / 2) * zoom,
      y: free.top + height / 2 - anchor.y - ((box.top + box.bottom) / 2) * zoom,
    },
  }
}
