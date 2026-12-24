import { flushPromises, mount } from '@vue/test-utils'
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import MapCanvas from '~/components/MapCanvas.vue'
import RadarOverlay from '~/components/RadarOverlay.vue'
import { EMPTY_SCENE, type MapScene, type ScenePin } from '~/lib/mapScene'
import { offsetCoordinates } from '~/lib/radar'
import { SOHO } from '../fixtures'

const google = vi.hoisted(() => ({ fails: false }))
vi.mock('@googlemaps/js-api-loader', () => ({
  setOptions: vi.fn(),
  importLibrary: vi.fn(async () => {
    if (google.fails) throw new Error('blocked')
    return { Map: FakeMap, ColorScheme: { DARK: 'DARK' } }
  }),
}))

/** As much of Google's map as we use. A degree is 10,000 px, the middle of the first camera is at 500, 400. */
class FakeMap {
  static last: FakeMap
  zoom = 14
  fits: { points: { lat: number; lng: number }[]; padding: { top: number; right: number; bottom: number; left: number } }[] = []
  center: { lat: number; lng: number } = SOHO
  private heard: Record<string, () => void> = {}
  private view = ''
  constructor(readonly el: HTMLElement, readonly options: Record<string, unknown>) {
    FakeMap.last = this
  }

  addListener(type: string, listener: () => void) {
    this.heard[type] = listener
    return { remove: () => delete this.heard[type] }
  }

  say(type: string) { this.heard[type]?.() }
  getZoom() { return this.zoom }
  getCenter() { return this.center }
  setCenter(center: { lat: number; lng: number }) { this.center = center }
  /** Flat: one degree is one of the 256 px the world is wide at zoom 0. */
  getProjection() { return { fromLatLngToPoint: (at: typeof this.center) => ({ x: at.lng, y: -at.lat }), fromPointToLatLng: (at: { x: number; y: number }) => ({ lat: -at.y, lng: at.x }) } }
  setZoom(zoom: number) {
    this.zoom = zoom
    this.say('zoom_changed')
    this.say('idle')
  }

  drag() {
    this.view = 'dragged'
    this.say('dragstart')
    this.say('idle')
  }

  /** A fit that changes nothing is not announced: the map was idle, and stays so. */
  fitBounds(bounds: Bounds, padding: FakeMap['fits'][number]['padding']) {
    this.fits.push({ points: bounds.points, padding })
    const view = JSON.stringify(this.fits.at(-1))
    if (view === this.view) return
    this.view = view
    this.say('zoom_changed')
    this.say('idle')
  }
}
class Bounds {
  points: { lat: number; lng: number }[] = []
  extend(point: { lat: number; lng: number }) { this.points.push(point) }
  getCenter() { return this.points[0] }
  union() {}
}
const lines: { map: unknown; options: Record<string, unknown> }[] = []
const pixel = (at: { lat: number; lng: number }) => ({ x: 500 + (at.lng - SOHO.lng) * 10_000, y: 400 - (at.lat - SOHO.lat) * 10_000 })
const maps = {
  OverlayView: class {
    setMap(map: FakeMap | null) {
      const self = this as unknown as { onAdd: () => void; draw: () => void; onRemove: () => void }
      if (!map) return self.onRemove()
      self.onAdd()
      self.draw()
    }

    getPanes() { return { overlayMouseTarget: FakeMap.last.el } }
    getProjection() { return { fromLatLngToDivPixel: pixel, fromLatLngToContainerPixel: pixel } }
  },
  LatLng: class {
    lat: number
    lng: number
    constructor(at: { lat: number; lng: number }) {
      this.lat = at.lat
      this.lng = at.lng
    }
  },
  LatLngBounds: Bounds,
  Point: class { constructor(readonly x: number, readonly y: number) {} },
  Circle: class { getBounds() { return null } },
  Polyline: class {
    line: (typeof lines)[number]
    constructor(options: Record<string, unknown>) { lines.push(this.line = { map: options.map, options }) }
    setMap(map: unknown) { this.line.map = map }
  },
}

const pin = (id: string, east: number, north: number, more: Partial<ScenePin> = {}): ScenePin => ({
  id, label: id, name: `Place ${id}`, status: 'Open until 6 PM', rank: 'other', picked: false, closed: false, ...offsetCoordinates(SOHO, east, north), ...more,
})
const PINS = [pin('1', 900, 500), pin('2', -800, 300, { picked: true, rank: 'picked' }), pin('3', 200, -900, { closed: true, rank: 'closed' })]
const scene = (more: Partial<MapScene> = {}): MapScene => ({
  ...EMPTY_SCENE, step: 'pick 1', fit: [SOHO, ...PINS], pins: PINS, marks: [{ label: 'You', at: SOHO }], ring: { center: SOHO, meters: 1850 }, ...more,
})
const FREE = { top: 60, right: 0, bottom: 0, left: 420 }

function openMap(key: string, props: Partial<InstanceType<typeof MapCanvas>['$props']> = {}) {
  vi.stubGlobal('useRuntimeConfig', () => ({ public: { googleMapsKey: key, googleMapsMapId: '' } }))
  return mount(MapCanvas, { props: { scene: scene(), free: FREE, ...props }, attachTo: document.body })
}

beforeEach(() => {
  google.fails = false
  lines.length = 0
  vi.stubGlobal('google', { maps })
  vi.spyOn(HTMLElement.prototype, 'clientWidth', 'get').mockReturnValue(1180)
  vi.spyOn(HTMLElement.prototype, 'clientHeight', 'get').mockReturnValue(720)
})
afterEach(() => {
  vi.unstubAllGlobals()
  document.body.innerHTML = ''
})

/** The same for both: what is on it, and what a press, a mouse and the keyboard do. */
describe.each([['the drawn map', ''], ["Google's map", 'key']])('%s', (_, key) => {
  const open = async (props = {}) => {
    const map = openMap(key, props)
    await flushPromises()
    return map
  }
  const pins = () => [...document.querySelectorAll<HTMLElement>('[data-pin]')]
  const focus = () => (document.activeElement as HTMLElement).dataset.pin ?? null

  it('has each place with its number, and says its name and hours', async () => {
    await open()
    expect(pins().map((el) => [el.textContent, el.getAttribute('aria-label')])).toEqual([
      ['1', 'Place 1, Open until 6 PM'], ['2', 'Place 2, Open until 6 PM'], ['3', 'Place 3, Open until 6 PM'],
    ].map(([label, name], i) => [expect.stringMatching(new RegExp(`^${label}(Place ${i + 1})?$`)), name]))
    expect(pins().map((el) => el.parentElement!.className)).toEqual(['ody-pin', 'ody-pin is-picked', 'ody-pin is-closed'])
    expect(document.querySelector('[data-test="mark"]')!.textContent).toBe('You')
  })

  it('a press on a pin is passed on, one beside it is not', async () => {
    const map = await open()
    pins()[1]!.click()
    ;(map.get('.ody-map-pins').element as HTMLElement).click()
    expect(map.emitted('press')).toEqual([['2']])
  })

  it('only a mouse points at a place', async () => {
    const map = await open()
    const over = (pointerType: string) => {
      const event = new MouseEvent('pointerover', { bubbles: true })
      Object.defineProperty(event, 'pointerType', { value: pointerType })
      pins()[0]!.dispatchEvent(event)
    }
    over('touch')
    expect(map.emitted('hot')).toBeUndefined()
    over('mouse')
    expect(map.emitted('hot')).toEqual([['1']])
  })

  it('is one stop for the Tab key; the arrow keys go from place to place and round', async () => {
    const map = await open()
    expect(pins().every((el) => el.tabIndex === -1)).toBe(true)
    const group = map.get('.ody-map-pins')
    ;(group.element as HTMLElement).focus()
    const went: (string | null)[] = []
    for (const arrow of ['ArrowRight', 'ArrowDown', 'ArrowRight', 'ArrowRight', 'ArrowLeft']) {
      await group.trigger('keydown', { key: arrow })
      went.push(focus())
    }
    expect(went).toEqual(['1', '2', '3', '1', '3'])
  })

  it('"Show all" is there only after the map was moved by hand, and goes with a new step', async () => {
    const map = await open()
    const all = () => map.find('[data-test="show-all"]').exists()
    expect(all()).toBe(false)
    await map.get('[aria-label="Zoom in"]').trigger('click')
    await flushPromises()
    expect(all()).toBe(true)
    await map.get('[data-test="show-all"]').trigger('click')
    await flushPromises()
    expect(all()).toBe(false)
    expect(document.activeElement).toBe(map.get('.ody-map-pins').element)

    await map.get('.ody-map-pins').trigger('keydown', { key: '-' })
    await flushPromises()
    expect(all()).toBe(true)
    await map.setProps({ scene: scene({ step: 'pick 2' }) })
    await flushPromises()
    expect(all()).toBe(false)
  })

  it('people have their name on it, and are pressed like a place', async () => {
    const map = await open({ scene: scene({ people: [{ id: 'person 7', name: 'Ana', ...offsetCoordinates(SOHO, 300, 300) }] }) })
    const ana = pins().find((el) => el.dataset.pin === 'person 7')!
    expect(ana.getAttribute('aria-label')).toBe('Ana, on the map')
    expect(ana.parentElement!.textContent).toBe('AAna')
    ana.click()
    expect(map.emitted('press')).toEqual([['person 7']])
  })

  it('shows only what is in the scene now', async () => {
    const map = await open()
    await map.setProps({ scene: scene({ pins: [PINS[1]!], ring: null }) })
    await flushPromises()
    expect(pins().map((el) => el.dataset.pin)).toEqual(['2'])
    expect(document.querySelector('[data-test="radar"]')).toBeNull()
  })
})

describe("Google's map", () => {
  const open = async (props = {}) => {
    const map = openMap('key', props)
    await flushPromises()
    return map
  }

  it('fits all there is to see beside the panel, clear of the zoom buttons', async () => {
    await open()
    const { points, padding } = FakeMap.last.fits.at(-1)!
    expect(points).toHaveLength(4)
    expect(padding.left).toBeGreaterThan(FREE.left)
    expect(padding.right).toBeGreaterThanOrEqual(84)
    expect(FakeMap.last.options).toMatchObject({ disableDefaultUI: true, gestureHandling: 'greedy', keyboardShortcuts: false })
  })

  it("ends where the sheet of a phone begins, so that Google's logo can be seen", async () => {
    const map = await open({ free: { top: 62, right: 0, bottom: 480, left: 0 } })
    expect(FakeMap.last.el.style.bottom).toBe('480px')
    // The sheet is not on this map, so no room is kept for it a second time.
    expect(FakeMap.last.fits.at(-1)!.padding.bottom).toBeLessThan(60)
    await map.setProps({ free: { top: 62, right: 0, bottom: 230, left: 0 } })
    expect(FakeMap.last.el.style.bottom).toBe('230px')
  })

  it('goes on under a sheet that is pulled down, and nothing on it moves for that', async () => {
    let resize = () => {}
    vi.stubGlobal('ResizeObserver', class {
      constructor(run: () => void) { resize = run }
      observe() {}
      disconnect() {}
    })
    const sheet = { top: 62, right: 0, bottom: 566, left: 0 }
    const map = await open({ free: sheet })
    const last = FakeMap.last
    const before = last.fits.length
    await map.setProps({ uncovered: 230 })
    expect(last.el.style.bottom).toBe('230px')
    resize()
    expect(last.fits).toHaveLength(before)
    // 336 px more at the bottom: what was 168 px under the middle is the middle now.
    expect(last.center.lng).toBe(SOHO.lng)
    expect(last.center.lat).toBeCloseTo(SOHO.lat - 168 / 2 ** 14, 9)
    // Let go: it ends where the sheet begins, and shows all there is again.
    await map.setProps({ uncovered: null, free: { ...sheet, bottom: 400 } })
    expect(last.el.style.bottom).toBe('400px')
    resize()
    expect(last.fits.length).toBeGreaterThan(before)
  })

  it("begins beside the panel on a phone held sideways, so that Google's logo can be seen", async () => {
    const list = Object.assign(new EventTarget(), { matches: false })
    vi.stubGlobal('matchMedia', (query: string) => (query.includes('max-height: 520px') ? list : { matches: false, addEventListener() {}, removeEventListener() {} }))
    await open({ free: { top: 0, right: 0, bottom: 0, left: 440 } })
    // On a computer it goes on behind the panel, which leaves the logo free.
    expect(FakeMap.last.el.style.left).toBe('0px')
    const wide = FakeMap.last.fits.at(-1)!.padding
    list.matches = true
    list.dispatchEvent(new Event('change'))
    await flushPromises()
    expect(FakeMap.last.el.style.left).toBe('440px')

    document.body.innerHTML = ''
    vi.spyOn(HTMLElement.prototype, 'clientWidth', 'get').mockReturnValue(1180 - 440)
    await open({ free: { top: 0, right: 0, bottom: 0, left: 440 } })
    // The same view: room for the panel is not kept a second time, and there is still some for the zoom buttons.
    expect(FakeMap.last.fits.at(-1)!.padding).toEqual({ ...wide, left: wide.left - 440 })
  })

  it('stays where somebody moved it, until something is opened', async () => {
    const map = await open()
    FakeMap.last.drag()
    const before = FakeMap.last.fits.length
    await map.setProps({ free: { ...FREE, bottom: 300 } })
    await map.setProps({ scene: scene({ hot: '1' }) })
    expect(FakeMap.last.fits).toHaveLength(before)
    await map.setProps({ scene: scene({ focus: '1' }) })
    expect(FakeMap.last.fits).toHaveLength(before + 1)
  })

  it('notices a drag, and its own zoom buttons, also right after a fit that changed nothing', async () => {
    const map = await open()
    const again = async (step: string) => {
      await map.setProps({ scene: scene({ step }) })
      await flushPromises()
    }
    await again('pick 2')
    FakeMap.last.drag()
    await flushPromises()
    expect(map.find('[data-test="show-all"]').exists()).toBe(true)
    await again('pick 3')
    await again('pick 4')
    expect(map.find('[data-test="show-all"]').exists()).toBe(false)
    await map.get('[aria-label="Zoom out"]').trigger('click')
    await flushPromises()
    expect(map.find('[data-test="show-all"]').exists()).toBe(true)
  })

  it('a way that is settled is a line, one that is not is dashes', async () => {
    const path = [SOHO, PINS[0]!]
    const map = await open({ scene: scene({ path, sketch: true }) })
    expect(lines.filter((line) => line.map).map((line) => line.options.strokeOpacity)).toEqual([0])
    await map.setProps({ scene: scene({ path, sketch: false }) })
    expect(lines.filter((line) => line.map).map((line) => line.options.strokeOpacity)).toEqual([0.28, 1])
    await map.setProps({ scene: scene() })
    expect(lines.filter((line) => line.map)).toEqual([])
  })

  it.each<[string, () => void]>([
    ['its code does not load', () => (google.fails = true)],
    ['the key is refused', () => {}],
  ])('%s: the drawn map takes over, and says so', async (_, happens) => {
    happens()
    const map = await open()
    if (!google.fails) (window as unknown as { gm_authFailure: () => void }).gm_authFailure()
    await flushPromises()
    expect(map.find('[data-test="placeholder-map"]').exists()).toBe(true)
    expect(map.text()).toContain("The map didn't load. Everything else works without it.")
    expect(document.querySelectorAll('[data-pin]')).toHaveLength(3)
  })
})

describe('the radar', () => {
  const still = (matches: boolean) => vi.stubGlobal('matchMedia', () => ({ matches }))

  it('turns only while something is being looked for', async () => {
    still(false)
    const radar = mount(RadarOverlay, { props: { radiusPx: 120 } })
    await flushPromises()
    expect(radar.find('[data-test="sweep"]').exists()).toBe(false)
    await radar.setProps({ searching: true })
    expect(radar.find('[data-test="sweep"]').exists()).toBe(true)
  })

  it('stands still for somebody who asked for less motion', async () => {
    still(true)
    const radar = mount(RadarOverlay, { props: { radiusPx: 120, searching: true } })
    await flushPromises()
    expect(radar.find('[data-test="sweep"]').exists()).toBe(false)
  })
})
