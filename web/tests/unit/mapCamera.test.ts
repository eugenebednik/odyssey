import { describe, expect, it } from 'vitest'
import {
  createCameraTracker, createPanZoom, DRAG_THRESHOLD, fit, freeArea, freeRect, isAway, MAX_ZOOM, MIN_FIT_ZOOM, MIN_ZOOM,
  safeCenterShift,
} from '~/lib/mapCamera'

const size = { width: 1200, height: 800 }

describe('the part of the map nothing lies over', () => {
  const map = { left: 0, top: 0, right: 1200, bottom: 800 }

  it('beside a column, however wide the text makes it', () => {
    expect(freeArea(map, [{ left: 0, top: 0, right: 440, bottom: 800 }])).toEqual({ top: 28, right: 28, bottom: 28, left: 468 })
    expect(freeArea(map, [{ left: 0, top: 0, right: 560, bottom: 800 }], 10).left).toBe(570)
  })

  it('between the bar at the top and the sheet at the bottom of a phone', () => {
    const phone = { left: 0, top: 0, right: 390, bottom: 844 }
    const bar = { left: 12, top: 12, right: 378, bottom: 60 }
    const sheet = { left: 0, top: 460, right: 390, bottom: 844 }
    expect(freeArea(phone, [bar, sheet], 20)).toEqual({ top: 80, right: 20, bottom: 404, left: 20 })
    // The order they are given in makes no difference.
    expect(freeArea(phone, [sheet, bar], 20)).toEqual(freeArea(phone, [bar, sheet], 20))
  })

  it('on a map that does not begin at the corner of the page', () => {
    const map = { left: 100, top: 50, right: 1100, bottom: 750 }
    expect(freeArea(map, [{ left: 0, top: 0, right: 400, bottom: 900 }], 0)).toEqual({ top: 0, right: 0, bottom: 0, left: 300 })
  })

  it('is the whole map when nothing covers it, and when everything does', () => {
    expect(freeArea(map, [], 0)).toEqual({ top: 0, right: 0, bottom: 0, left: 0 })
    expect(freeArea(map, [{ left: 0, top: -50, right: 1200, bottom: 0 }], 0)).toEqual({ top: 0, right: 0, bottom: 0, left: 0 })
    expect(freeArea(map, [{ left: -10, top: -10, right: 1300, bottom: 900 }])).toEqual({ top: 0, right: 0, bottom: 0, left: 0 })
  })

  it('and as a rectangle, for the names on the pins', () => {
    expect(freeRect(size, { top: 80, right: 40, bottom: 40, left: 480 })).toEqual({ left: 480, top: 80, right: 1160, bottom: 760 })
  })
})

describe('away', () => {
  const padding = { top: 80, right: 40, bottom: 40, left: 480 }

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

  it('a drag is never the app, even while an idle is still missing', () => {
    const t = createCameraTracker()
    t.beginProgrammatic() // a fit that changed nothing: no idle follows
    t.onCameraChange(true)
    t.onIdle(true)
    expect(t.panned.value).toBe(true)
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

describe('fit (framing a day or everyone in a trip on the placeholder map)', () => {
  const padding = { top: 80, right: 40, bottom: 40, left: 480 }
  const anchor = { x: 672, y: 432 }
  const onScreen = (p: { x: number; y: number }, view: { zoom: number; offset: { x: number; y: number } }) => ({
    x: anchor.x + p.x * view.zoom + view.offset.x,
    y: anchor.y + p.y * view.zoom + view.offset.y,
  })

  it('puts every point inside the area the panels leave free, centred', () => {
    const points = [{ x: 0, y: 0 }, { x: 900, y: -300 }, { x: -1200, y: 650 }]
    const view = fit(points, size, padding, anchor)!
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
    expect(fit([{ x: 0, y: 0 }, { x: 400_000, y: 0 }], size, padding, anchor)!.zoom).toBeLessThan(0.01)
    expect(fit([{ x: 0, y: 0 }, { x: 4e9, y: 0 }], size, padding, anchor)!.zoom).toBe(MIN_FIT_ZOOM)
    expect(fit([{ x: 0, y: 0 }, { x: 1, y: 1 }], size, padding, anchor)!.zoom).toBe(MAX_ZOOM)
    expect(fit([], size, padding, anchor)).toBeNull()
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
