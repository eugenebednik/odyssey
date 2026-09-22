import { mount } from '@vue/test-utils'
import { readFileSync } from 'node:fs'
import { resolve } from 'node:path'
import { describe, expect, it } from 'vitest'
import PlaceholderMap from '~/components/PlaceholderMap.vue'
import { buildPinElement, updatePinElement } from '~/utils/pin'
import { LISBON, makeVenue, makeView } from '../fixtures'

const padding = { top: 84, right: 48, bottom: 56, left: 478 }
const views = () => [
  makeView(makeVenue()),
  makeView(makeVenue({ id: 'v2', name: 'Maritime Museum', location: { lat: 38.705, lng: -9.12 } }), 20 * 60, { index: 1, n2: '02' }),
]

function mountMap(extra: Record<string, unknown> = {}) {
  return mount(PlaceholderMap, {
    props: { user: LISBON, center: LISBON, venues: views(), radius: { value: 2, unit: 'km' }, radiusMeters: 2000, padding, ...extra },
  })
}

const drag = async (w: ReturnType<typeof mountMap>, from: [number, number], to: [number, number]) => {
  const root = w.get('[data-test=placeholder-map]')
  await root.trigger('pointerdown', { button: 0, clientX: from[0], clientY: from[1], pointerId: 1 })
  await root.trigger('pointermove', { clientX: to[0], clientY: to[1], pointerId: 1 })
  await root.trigger('pointerup', { clientX: to[0], clientY: to[1], pointerId: 1 })
}

describe('PlaceholderMap', () => {
  it('draws the user beacon, the radius ring and one labelled pin per venue', () => {
    const w = mountMap()
    expect(w.find('[data-test=user-pin] .ody-youpin-label').text()).toBe('You')
    expect(w.find('.ody-sweep').exists()).toBe(true)
    expect(w.findAll('.ody-ring')).toHaveLength(2)
    expect(w.find('[data-test=radar-edge]').exists()).toBe(true)
    expect(w.get('[data-test=radar-label]').text()).toBe('2 km')
    const pins = w.findAll('[data-test=pin]')
    expect(pins).toHaveLength(2)
    expect(pins[0]!.text()).toContain('01')
    expect(pins[0]!.text()).toContain('City Museum of Art')
    expect(pins[1]!.classes()).toContain('is-closed')
  })

  it('shows nothing positional before there is a location', () => {
    const w = mountMap({ user: null, center: null })
    expect(w.find('[data-test=user-pin]').exists()).toBe(false)
    expect(w.find('[data-test=radar]').exists()).toBe(false)
    expect(w.findAll('[data-test=pin]')).toHaveLength(0)
  })

  it('mobile pins are index badges', () => {
    const w = mountMap({ mobile: true })
    expect(w.find('.ody-pin-badge').text()).toBe('01')
    expect(w.find('.ody-pin-label').exists()).toBe(false)
    expect(w.find('[data-test=user-pin] .ody-youpin-badge').exists()).toBe(true)
  })

  it('pin click selects; the route line appears for the selected venue', async () => {
    const w = mountMap()
    await w.findAll('[data-test=pin]')[0]!.trigger('click')
    expect(w.emitted('select')).toEqual([['v1']])
    expect(w.find('.ody-route').exists()).toBe(false)

    const selected = views()
    selected[0] = { ...selected[0]!, selected: true }
    await w.setProps({ venues: selected })
    expect(w.find('.ody-route line').exists()).toBe(true)
    expect(w.findAll('[data-test=pin]')[0]!.classes()).toContain('is-selected')
  })

  it('drags like the live map: the projected layer translates and "panned" is reported', async () => {
    const w = mountMap()
    expect(w.emitted('update:panned')?.at(-1)).toEqual([false])
    await drag(w, [600, 400], [450, 520])
    expect(w.get('[data-test=layer]').attributes('style')).toContain('translate(-150px, 120px)')
    expect(w.emitted('update:panned')?.at(-1)).toEqual([true])
  })

  it('re-centre returns to the user; zoom controls scale the projection', async () => {
    const w = mountMap()
    await drag(w, [600, 400], [300, 300])
    const handle = w.vm as unknown as { recenter: () => void; zoomIn: () => void; zoomOut: () => void }
    handle.recenter()
    await w.vm.$nextTick()
    expect(w.get('[data-test=layer]').attributes('style')).toContain('translate(0px, 0px)')
    expect(w.emitted('update:panned')?.at(-1)).toEqual([false])

    const before = w.get('[data-test=radar]').attributes('style')
    handle.zoomIn()
    await w.vm.$nextTick()
    expect(w.get('[data-test=radar]').attributes('style')).not.toBe(before) // zooming the map scales the radar
    expect(w.emitted('update:panned')?.at(-1)).toEqual([true])
  })

  it('a press that does not move is still a click on the pin', async () => {
    const w = mountMap()
    const root = w.get('[data-test=placeholder-map]')
    await root.trigger('pointerdown', { button: 0, clientX: 10, clientY: 10, pointerId: 1 })
    await root.trigger('pointerup', { clientX: 11, clientY: 10, pointerId: 1 })
    await w.findAll('[data-test=pin]')[1]!.trigger('click')
    expect(w.emitted('select')).toEqual([['v2']])
  })

  it('swallows the click that ends a drag', async () => {
    const w = mountMap()
    await drag(w, [600, 400], [500, 400])
    await w.findAll('[data-test=pin]')[0]!.trigger('click')
    expect(w.emitted('select')).toBeUndefined()
  })

  it('selecting a venue hidden under the console slides it into view', async () => {
    const w = mountMap()
    // 3 km west of the user → projected left of the 478px console padding at the default 1180×720.
    const hidden = makeView(makeVenue({ id: 'west', name: 'West Dock', location: { lat: LISBON.lat, lng: LISBON.lng - 0.035 } }))
    await w.setProps({ venues: [hidden] })
    await w.setProps({ venues: [{ ...hidden, selected: true }] })
    expect(w.get('[data-test=layer]').attributes('style')).not.toContain('translate(0px, 0px)')
    expect(w.emitted('update:panned')?.at(-1)).toEqual([true])
  })

  it('selecting a venue that is already visible leaves the camera alone', async () => {
    const w = mountMap()
    const east = makeView(makeVenue({ id: 'east', location: { lat: LISBON.lat, lng: LISBON.lng + 0.004 } }))
    await w.setProps({ venues: [east] })
    await w.setProps({ venues: [{ ...east, selected: true }] })
    expect(w.get('[data-test=layer]').attributes('style')).toContain('translate(0px, 0px)')
  })
})

describe('PlaceholderMap — radar = search area', () => {
  const radarR = (w: ReturnType<typeof mountMap>) => Number(/--r: ([\d.]+)px/.exec(w.get('[data-test=radar]').attributes('style') ?? '')![1])

  it('the radar edge is the search radius: doubling the radius doubles the radar on a steady map', async () => {
    const w = mountMap()
    const r = radarR(w)
    await w.setProps({ radius: { value: 2.2, unit: 'km' }, radiusMeters: 2200 })
    expect(radarR(w)).toBeCloseTo(r * 1.1)
    expect(w.get('[data-test=radar-label]').text()).toBe('2.2 km')
    expect(w.emitted('update:panned')?.at(-1)).toEqual([true]) // off its home framing → re-centre offered
  })

  it('a radius grown past the viewport (slider) zooms the map out so the whole radar fits again', async () => {
    const w = mountMap()
    const r = radarR(w)
    await w.setProps({ radius: { value: 100, unit: 'km' }, radiusMeters: 100_000 })
    expect(radarR(w)).toBeCloseTo(r) // re-framed: same size on screen, 50× the ground
    expect(w.get('[data-test=radar-label]').text()).toBe('100 km')
    expect(w.emitted('update:panned')?.at(-1)).toEqual([false])
  })

  it('desktop: knob drag previews a snapped radius and commits; the map itself does not pan', async () => {
    const w = mountMap()
    const r = radarR(w)
    const knob = w.get('[data-test=radar-knob]')
    await knob.trigger('pointerdown', { button: 0, clientX: r, clientY: 0, pointerId: 1 })
    await knob.trigger('pointermove', { clientX: r * 1.5, clientY: 0, pointerId: 1 })
    await knob.trigger('pointerup', { pointerId: 1 })
    expect(w.emitted('preview-radius')).toEqual([[{ value: 3, unit: 'km' }]])
    expect(w.emitted('commit-area')).toHaveLength(1)
    expect(w.get('[data-test=layer]').attributes('style')).toContain('translate(0px, 0px)')
  })

  it('desktop: dragging the centre previews new coordinates — right is east, down is south', async () => {
    const w = mountMap()
    const center = w.get('[data-test=radar-center]')
    await center.trigger('pointerdown', { button: 0, clientX: 0, clientY: 0, pointerId: 1 })
    await center.trigger('pointermove', { clientX: 60, clientY: 40, pointerId: 1 })
    await center.trigger('pointerup', { pointerId: 1 })
    const [next] = w.emitted('preview-center')![0] as [{ lat: number; lng: number }]
    expect(next.lng).toBeGreaterThan(LISBON.lng)
    expect(next.lat).toBeLessThan(LISBON.lat)
    expect(w.emitted('commit-area')).toHaveLength(1)
  })

  it('keyboard: knob arrows step the radius, centre arrows nudge the area', async () => {
    const w = mountMap()
    await w.get('[data-test=radar-knob]').trigger('keydown', { key: 'ArrowRight' })
    expect(w.emitted('preview-radius')).toEqual([[{ value: 2.1, unit: 'km' }]])
    await w.get('[data-test=radar-center]').trigger('keydown', { key: 'ArrowUp' })
    const [next] = w.emitted('preview-center')![0] as [{ lat: number; lng: number }]
    expect(next.lat).toBeGreaterThan(LISBON.lat)
    expect(next.lng).toBeCloseTo(LISBON.lng)
  })

  it('a moved area: the radar leaves, the user pin stays, a dashed link joins them, the route still starts at the user', async () => {
    const w = mountMap()
    const pinAt = w.get('[data-test=user-pin]').attributes('style')
    const radarAt = w.get('[data-test=radar]').attributes('style')
    const selected = views()
    selected[0] = { ...selected[0]!, selected: true }
    await w.setProps({ center: { lat: LISBON.lat + 0.01, lng: LISBON.lng + 0.01 }, areaMoved: true, venues: selected })

    expect(w.get('[data-test=user-pin]').attributes('style')).toBe(pinAt)
    expect(w.get('[data-test=radar]').attributes('style')).not.toBe(radarAt)
    expect(w.get('[data-test=radar-moved]').text()).toBe('search area moved')
    const link = w.get('[data-test=area-link] line')
    const route = w.get('.ody-route:not(.ody-area-link) line')
    expect(link.attributes('x1')).toBe('56')
    expect(route.attributes('x1')).toBe('56') // from the USER, not the radar centre
    expect(route.attributes('y1')).toBe('54')
  })

  it('mobile: no handles at all, just the radius label', () => {
    const w = mountMap({ mobile: true })
    expect(w.find('[data-test=radar-knob]').exists()).toBe(false)
    expect(w.find('[data-test=radar-center]').exists()).toBe(false)
    expect(w.get('[data-test=radar-label-static]').text()).toBe('2 km')
  })

  it('the user pin sits above the radar and venue pins, below a selected venue', async () => {
    const selected = views()
    selected[0] = { ...selected[0]!, selected: true }
    const w = mountMap({ venues: selected })
    const z = (style?: string) => Number(/z-index: (\d+)/.exec(style ?? '')?.[1])
    const [first, second] = w.findAll('[data-test=pin]')
    expect(z(w.get('[data-test=user-pin]').attributes('style'))).toBe(2)
    expect(z(second!.attributes('style'))).toBe(1)
    expect(z(first!.attributes('style'))).toBe(3)
  })
})

describe('PlaceholderMap — day plan', () => {
  const home = { lat: LISBON.lat, lng: LISBON.lng }
  const planned = () => {
    const [a, b] = views()
    return [{ ...a!, picked: true, planOrder: 2 }, { ...b!, picked: true, planOrder: 1 }, makeView(makeVenue({ id: 'v3', name: 'Elsewhere', location: { lat: 38.72, lng: -9.14 } }), 860, { index: 2, n2: '03', dimmed: true })]
  }

  it('a ticked venue gets a tick on its pin', () => {
    const [a, b] = views()
    const w = mountMap({ venues: [{ ...a!, picked: true }, b!] })
    const pins = w.findAll('[data-test=pin]')
    expect(pins[0]!.classes()).toContain('is-picked')
    expect(pins[1]!.classes()).not.toContain('is-picked')
  })

  it('draws the loop, turns planned pins into order badges, dims the rest and frames it', async () => {
    const w = mountMap()
    expect(w.find('[data-test=plan-route]').exists()).toBe(false)
    const path = [home, planned()[1]!.venue.location, planned()[0]!.venue.location, home]
    await w.setProps({ venues: planned(), planPath: path })

    const route = w.get('[data-test=plan-route]')
    expect(route.findAll('polyline')).toHaveLength(3) // glow, solid accent, flowing dashes
    expect(route.get('.is-line').attributes('points')!.split(' ')).toHaveLength(4)
    const pins = w.findAll('[data-test=pin]')
    expect(pins.map((p) => p.get('.ody-pin-n').text())).toEqual(['02', '01', '03'])
    expect(pins.map((p) => p.classes().includes('is-planned'))).toEqual([true, true, false])
    expect(pins[2]!.classes()).toContain('is-dimmed')
    expect(pins[1]!.classes()).not.toContain('is-closed') // a planned stop keeps its badge even when closed
    expect(pins[0]!.attributes('aria-label')).toContain('City Museum of Art')
    expect(w.emitted('update:panned')?.at(-1)).toEqual([true]) // camera moved to frame the loop
  })

  it('hides the single selected-venue route while the plan shows, and restores it afterwards', async () => {
    const venues = planned()
    venues[0] = { ...venues[0]!, selected: true }
    const w = mountMap({ venues, planPath: [home, venues[0]!.venue.location, home] })
    expect(w.find('.ody-route:not(.ody-plan-route):not(.ody-area-link)').exists()).toBe(false)
    await w.setProps({ planPath: null })
    expect(w.find('.ody-route:not(.ody-plan-route):not(.ody-area-link) line').exists()).toBe(true)
    expect(w.find('[data-test=plan-route]').exists()).toBe(false)
  })
})

describe('pin tooltips', () => {
  it('desktop pins keep their label and explain the place on hover / focus', () => {
    const w = mountMap()
    const tip = w.findAll('[data-test=pin]')[0]!.get('[data-test=pin-tip]')
    expect(tip.text()).toBe('City Museum of Art · Impressionist collection and rooftop view')
    expect(tip.classes()).toContain('ody-glass')
    expect(w.findAll('[data-test=pin]')[0]!.get('.ody-pin-label').text()).not.toContain('Impressionist') // the pin itself stays short
  })

  it('a dimmed pin (one outside the plan) keeps its tooltip hidden, not ghosted onto the map', () => {
    // The dim rule must not touch the tooltip's own opacity, which is what reveals it on hover.
    const css = readFileSync(resolve(process.cwd(), 'app/assets/css/odyssey.css'), 'utf8')
    const dim = /\.ody-pin\.is-dimmed\s*>\s*([^{]+)\{/.exec(css)?.[1] ?? ''
    expect(dim).toContain(':not(.ody-pin-tip)')
  })

  it('no tooltip on mobile, or when the venue has nothing to say', () => {
    expect(mountMap({ mobile: true }).find('[data-test=pin-tip]').exists()).toBe(false)
    const quiet = mountMap({ venues: [makeView(makeVenue({ knownFor: null }))] })
    expect(quiet.find('[data-test=pin-tip]').exists()).toBe(false)
  })

  it('the live map builds the same tooltip, as text, and makes the pin focusable', () => {
    const el = buildPinElement(makeView(), false)
    const tip = el.querySelector('.ody-pin-tip')
    expect(tip?.textContent).toBe('City Museum of Art · Impressionist collection and rooftop view')
    expect(el.tabIndex).toBe(0)

    const scripted = buildPinElement(makeView(makeVenue({ knownFor: '<b>bold</b>' })), false)
    expect(scripted.querySelector('b')).toBeNull()
    expect(buildPinElement(makeView(), true).querySelector('.ody-pin-tip')).toBeNull()
    expect(buildPinElement(makeView(makeVenue({ knownFor: null })), false).querySelector('.ody-pin-tip')).toBeNull()
  })
})

describe('live-map pin element', () => {
  it('plan states: order number, accent outline class, dimming, and a tick for picked venues', () => {
    const el = buildPinElement(makeView(makeVenue(), 20 * 60, { picked: true }), false)
    expect(el.classList.contains('is-picked')).toBe(true)
    updatePinElement(el, makeView(makeVenue(), 20 * 60, { picked: true, planOrder: 3 }))
    expect(el.querySelector('.ody-pin-n')?.textContent).toBe('03')
    expect(el.classList.contains('is-planned')).toBe(true)
    expect(el.classList.contains('is-closed')).toBe(false)
    expect(el.getAttribute('aria-label')).toContain('Stop 3')
    updatePinElement(el, makeView(makeVenue(), 860, { dimmed: true }))
    expect(el.classList.contains('is-dimmed')).toBe(true)
    expect(el.querySelector('.ody-pin-n')?.textContent).toBe('01')

    const badge = buildPinElement(makeView(makeVenue(), 860, { planOrder: 2 }), true)
    expect(badge.querySelector('.ody-pin-badge')?.textContent).toBe('02')
  })

  it('matches the pin spec and uses textContent for untrusted names', () => {
    const el = buildPinElement(makeView(makeVenue({ name: '<b>Bold</b> Café' })), false)
    expect(el.querySelector('b')).toBeNull()
    expect(el.textContent).toContain('<b>Bold</b> Café')
    expect(el.querySelector('.ody-pin-n')?.textContent).toBe('01')
    expect(el.querySelector('.ody-pin-stem')).not.toBeNull()
    expect(buildPinElement(makeView(), true).querySelector('.ody-pin-badge')?.textContent).toBe('01')
  })

  it('reflects selection and closed state', () => {
    const el = buildPinElement(makeView(makeVenue(), 20 * 60), false)
    expect(el.classList.contains('is-closed')).toBe(true)
    updatePinElement(el, makeView(makeVenue(), 20 * 60, { selected: true }))
    expect(el.classList.contains('is-selected')).toBe(true)
    expect(el.classList.contains('is-closed')).toBe(false)
    expect(el.getAttribute('aria-pressed')).toBe('true')
  })
})
