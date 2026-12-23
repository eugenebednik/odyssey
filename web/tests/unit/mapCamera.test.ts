import { describe, expect, it } from 'vitest'
import {
  fitPoints, MIN_FIT_ZOOM,
  DRAG_THRESHOLD, MAX_ZOOM, MIN_ZOOM, centerAfterReveal, createCameraTracker, createPanZoom, isAway, isInSafeArea, panelPadding,
  revealDelta, safeCenterShift,
} from '~/lib/mapCamera'

const size = { width: 1200, height: 800 }

describe('panel padding', () => {
  it('desktop clears the 410px console (+20 inset) and, when open, the detail card', () => {
    const base = panelPadding({ mobile: false, sheetHeight: 0, hasDetail: false, hasLocation: true })
    expect(base.left).toBeGreaterThanOrEqual(430)
    const withDetail = panelPadding({ mobile: false, sheetHeight: 0, hasDetail: true, hasLocation: true })
    expect(withDetail.right - base.right).toBe(340)
  })

  it('desktop clears the group-trip dock while it is open, and the card when that is showing instead', () => {
    const base = panelPadding({ mobile: false, sheetHeight: 0, hasDetail: false, hasLocation: true })
    const docked = panelPadding({ mobile: false, sheetHeight: 0, hasDetail: false, hasLocation: true, hasDock: true })
    expect(docked.right - base.right).toBe(360)
    // A venue card folds the dock away: the card's width is what the camera has to clear.
    const card = panelPadding({ mobile: false, sheetHeight: 0, hasDetail: true, hasLocation: true, hasDock: true })
    expect(card.right - base.right).toBe(340)
  })

  it('mobile clears the pills / prompt and follows the sheet height', () => {
    const half = panelPadding({ mobile: true, sheetHeight: 320, hasDetail: false, hasLocation: true })
    const selected = panelPadding({ mobile: true, sheetHeight: 440, hasDetail: true, hasLocation: true })
    expect(half.bottom).toBeGreaterThanOrEqual(320)
    expect(selected.bottom - half.bottom).toBe(120)
    expect(half.top).toBeGreaterThanOrEqual(170)
  })

  it('reserves nothing for panels that are not on screen (gate)', () => {
    expect(panelPadding({ mobile: false, sheetHeight: 0, hasDetail: false, hasLocation: false }).left).toBeLessThan(100)
    expect(panelPadding({ mobile: true, sheetHeight: 150, hasDetail: false, hasLocation: false }).bottom).toBeLessThan(100)
  })
})

describe('reveal', () => {
  const padding = { top: 80, right: 40, bottom: 40, left: 480 }

  it('leaves the camera alone when the point is already visible', () => {
    expect(isInSafeArea({ x: 700, y: 400 }, size, padding)).toBe(true)
    expect(revealDelta({ x: 700, y: 400 }, size, padding)).toBeNull()
  })

  it('slides a point hidden under the console to the middle of the free area', () => {
    const point = { x: 200, y: 400 }
    expect(isInSafeArea(point, size, padding)).toBe(false)
    const delta = revealDelta(point, size, padding)!
    const shift = safeCenterShift(padding)
    expect({ x: point.x + delta.x, y: point.y + delta.y }).toEqual({ x: size.width / 2 + shift.x, y: size.height / 2 + shift.y })
    expect(point.x + delta.x).toBe(820) // centre of 480…1160
  })

  it('handles points beyond the screen edge', () => {
    expect(revealDelta({ x: 1500, y: -200 }, size, padding)).not.toBeNull()
  })

  it('force (re-centre) moves even a visible point', () => {
    expect(revealDelta({ x: 700, y: 400 }, size, padding, true)).toEqual({ x: 120, y: 20 })
  })

  it('expresses the move as a new camera centre', () => {
    expect(centerAfterReveal({ x: 120, y: 20 }, size)).toEqual({ x: 480, y: 380 })
  })

  it('isAway: true once the user dot drifts off its framed spot', () => {
    expect(isAway({ x: 820, y: 420 }, size, padding)).toBe(false)
    expect(isAway({ x: 840, y: 430 }, size, padding)).toBe(false)
    expect(isAway({ x: 1000, y: 420 }, size, padding)).toBe(true)
    expect(isAway(null, size, padding)).toBe(true)
  })
})

describe('camera tracker (live map)', () => {
  it('shows re-centre only after a user gesture that leaves the user off-spot', () => {
    const t = createCameraTracker()
    t.onCameraChange() // dragstart
    t.onIdle(true)
    expect(t.panned.value).toBe(true)
  })

  it('ignores app-issued moves (fitBounds / panTo)', () => {
    const t = createCameraTracker()
    t.beginProgrammatic()
    t.onCameraChange() // zoom_changed fired by fitBounds
    t.onIdle(true)
    expect(t.panned.value).toBe(false)
  })

  it('a zoom that keeps the user in place does not count as panning away', () => {
    const t = createCameraTracker()
    t.onCameraChange()
    t.onIdle(false)
    expect(t.panned.value).toBe(false)
  })

  it('dragging back onto the user hides the control again', () => {
    const t = createCameraTracker()
    t.onCameraChange()
    t.onIdle(true)
    t.onCameraChange()
    t.onIdle(false)
    expect(t.panned.value).toBe(false)
  })

  it('reset (re-centre / new framing) clears it, and the following programmatic idle keeps it clear', () => {
    const t = createCameraTracker()
    t.onCameraChange()
    t.onIdle(true)
    t.reset()
    t.beginProgrammatic()
    t.onCameraChange()
    t.onIdle(true)
    expect(t.panned.value).toBe(false)
  })

  it('stays panned when a venue is selected after the user moved', () => {
    const t = createCameraTracker()
    t.onCameraChange()
    t.onIdle(true)
    t.beginProgrammatic() // reveal(venue)
    t.onIdle(true)
    expect(t.panned.value).toBe(true)
  })
})

describe('pan / zoom (placeholder map)', () => {
  it('starts centred on the user', () => {
    const c = createPanZoom()
    expect(c.panned.value).toBe(false)
    expect(c.offset.value).toEqual({ x: 0, y: 0 })
  })

  it('treats sub-threshold movement as a click', () => {
    const c = createPanZoom()
    c.dragStart({ x: 100, y: 100 })
    c.dragMove({ x: 100 + DRAG_THRESHOLD - 1, y: 100 })
    expect(c.dragging.value).toBe(false)
    expect(c.dragEnd()).toBe(false)
    expect(c.panned.value).toBe(false)
  })

  it('drags freely, accumulating across gestures — the camera is never locked', () => {
    const c = createPanZoom()
    c.dragStart({ x: 100, y: 100 })
    c.dragMove({ x: 400, y: 50 })
    expect(c.dragging.value).toBe(true)
    expect(c.offset.value).toEqual({ x: 300, y: -50 })
    expect(c.dragEnd()).toBe(true)
    expect(c.dragging.value).toBe(false)

    c.dragStart({ x: 0, y: 0 })
    c.dragMove({ x: 5000, y: 5000 })
    c.dragEnd()
    expect(c.offset.value).toEqual({ x: 5300, y: 4950 })
    expect(c.panned.value).toBe(true)
  })

  it('ignores moves without a press', () => {
    const c = createPanZoom()
    c.dragMove({ x: 500, y: 500 })
    expect(c.offset.value).toEqual({ x: 0, y: 0 })
  })

  it('re-centre returns to the user at the default zoom', () => {
    const c = createPanZoom()
    c.dragStart({ x: 0, y: 0 })
    c.dragMove({ x: 200, y: 200 })
    c.dragEnd()
    c.zoomBy(2)
    c.recenter()
    expect(c.offset.value).toEqual({ x: 0, y: 0 })
    expect(c.zoom.value).toBe(1)
    expect(c.panned.value).toBe(false)
  })

  it('zooms about the pointer: the point under it stays put', () => {
    const c = createPanZoom()
    c.panTo({ x: 40, y: -10 })
    const about = { x: 200, y: 100 }
    const worldBefore = { x: (about.x - c.offset.value.x) / c.zoom.value, y: (about.y - c.offset.value.y) / c.zoom.value }
    c.zoomBy(2, about)
    expect(c.zoom.value).toBe(2)
    expect(worldBefore.x * c.zoom.value + c.offset.value.x).toBeCloseTo(about.x)
    expect(worldBefore.y * c.zoom.value + c.offset.value.y).toBeCloseTo(about.y)
    expect(c.panned.value).toBe(true)
  })

  it('clamps zoom', () => {
    const c = createPanZoom()
    for (let i = 0; i < 20; i++) c.zoomBy(2)
    expect(c.zoom.value).toBe(MAX_ZOOM)
    for (let i = 0; i < 40; i++) c.zoomBy(0.5)
    expect(c.zoom.value).toBe(MIN_ZOOM)
  })
})

describe('fitPoints (framing a day loop / a big radar on the placeholder map)', () => {
  const padding = { top: 80, right: 40, bottom: 40, left: 480 }
  const anchor = { x: 672, y: 432 }
  const onScreen = (p: { x: number; y: number }, view: { zoom: number; offset: { x: number; y: number } }) => ({
    x: anchor.x + p.x * view.zoom + view.offset.x,
    y: anchor.y + p.y * view.zoom + view.offset.y,
  })

  it('puts every point inside the area the panels leave free, centred', () => {
    const points = [{ x: 0, y: 0 }, { x: 900, y: -300 }, { x: -1200, y: 650 }]
    const view = fitPoints(points, size, padding, anchor)!
    for (const p of points.map((point) => onScreen(point, view))) {
      expect(p.x).toBeGreaterThanOrEqual(padding.left - 0.01)
      expect(p.x).toBeLessThanOrEqual(size.width - padding.right + 0.01)
      expect(p.y).toBeGreaterThanOrEqual(padding.top - 0.01)
      expect(p.y).toBeLessThanOrEqual(size.height - padding.bottom + 0.01)
    }
    const xs = points.map((point) => onScreen(point, view).x)
    expect((Math.min(...xs) + Math.max(...xs)) / 2).toBeCloseTo((padding.left + size.width - padding.right) / 2)
  })

  it('zooms far out for a huge loop, caps the zoom for a tiny one, and needs points', () => {
    expect(fitPoints([{ x: 0, y: 0 }, { x: 400_000, y: 0 }], size, padding, anchor)!.zoom).toBeLessThan(0.01)
    expect(fitPoints([{ x: 0, y: 0 }, { x: 4e9, y: 0 }], size, padding, anchor)!.zoom).toBe(MIN_FIT_ZOOM)
    expect(fitPoints([{ x: 0, y: 0 }, { x: 1, y: 1 }], size, padding, anchor)!.zoom).toBe(MAX_ZOOM)
    expect(fitPoints([], size, padding, anchor)).toBeNull()
  })

  it('a fitted view below the wheel minimum can still be zoomed back in', () => {
    const c = createPanZoom()
    c.setView({ zoom: 0.05, offset: { x: 10, y: 10 } })
    c.zoomBy(0.5)
    expect(c.zoom.value).toBe(0.05) // not further out…
    c.zoomBy(2)
    expect(c.zoom.value).toBe(0.1) // …but freely back in
    expect(c.panned.value).toBe(true)
  })
})
