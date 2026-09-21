import { mount } from '@vue/test-utils'
import { describe, expect, it } from 'vitest'
import RadarOverlay from '~/components/RadarOverlay.vue'
import { MAX_ANIMATED_RADIUS_PX } from '~/lib/radar'

const desktop = { radiusPx: 240, label: '2 km', interactive: true }

describe('RadarOverlay', () => {
  it('is as wide as the search radius: ring, sweep and ranging rings all size from --r', () => {
    const w = mount(RadarOverlay, { props: desktop })
    expect(w.get('[data-test=radar]').attributes('style')).toContain('--r: 240px')
    expect(w.find('[data-test=radar-edge]').exists()).toBe(true)
    expect(w.find('.ody-sweep').exists()).toBe(true)
    expect(w.findAll('.ody-ring')).toHaveLength(2)
  })

  it('follows the radius (map zoom or a resize) and drops the animated layers when enormous', async () => {
    const w = mount(RadarOverlay, { props: desktop })
    await w.setProps({ radiusPx: 480 })
    expect(w.get('[data-test=radar]').attributes('style')).toContain('--r: 480px')
    await w.setProps({ radiusPx: MAX_ANIMATED_RADIUS_PX + 1 })
    expect(w.find('.ody-sweep').exists()).toBe(false)
    expect(w.find('[data-test=radar-edge]').exists()).toBe(true)
  })

  it('desktop: a resize knob with the live label, and a centre handle', () => {
    const w = mount(RadarOverlay, { props: desktop })
    const knob = w.get('[data-test=radar-knob]')
    expect(knob.element.tagName).toBe('BUTTON')
    expect(knob.get('[data-test=radar-label]').text()).toBe('2 km')
    expect(knob.attributes('aria-valuetext')).toBe('2 km')
    expect(w.get('[data-test=radar-center]').element.tagName).toBe('BUTTON')
    expect(w.find('[data-test=radar-label-static]').exists()).toBe(false)
  })

  it('mobile: NO handles — only the non-interactive radius label on the edge', () => {
    const w = mount(RadarOverlay, { props: { radiusPx: 150, label: '1.2 mi', interactive: false, moved: true } })
    expect(w.find('[data-test=radar-knob]').exists()).toBe(false)
    expect(w.find('[data-test=radar-center]').exists()).toBe(false)
    expect(w.find('[data-test=radar-moved]').exists()).toBe(false)
    expect(w.findAll('button')).toHaveLength(0)
    expect(w.get('[data-test=radar-label-static]').text()).toBe('1.2 mi')
    expect(w.get('[data-test=radar-label-static]').classes()).toContain('is-static')
  })

  it('dragging the knob reports its distance from the centre, keeps the map from panning, commits on release', async () => {
    const w = mount(RadarOverlay, { props: desktop })
    const knob = w.get('[data-test=radar-knob]')
    let bubbled = 0
    w.element.parentElement?.addEventListener('pointerdown', () => bubbled++)

    await knob.trigger('pointermove', { clientX: 500, clientY: 0 }) // no press yet
    expect(w.emitted('resize')).toBeUndefined()

    await knob.trigger('pointerdown', { button: 0, clientX: 240, clientY: 0, pointerId: 1 })
    expect(w.get('[data-test=radar]').classes()).toContain('is-dragging')
    await knob.trigger('pointermove', { clientX: 300, clientY: 400, pointerId: 1 })
    expect(w.emitted('resize')).toEqual([[500]]) // hypot(300, 400) from the origin at 0,0
    expect(w.emitted('commit')).toBeUndefined()
    await knob.trigger('pointerup', { pointerId: 1 })
    expect(w.emitted('commit')).toHaveLength(1)
    expect(bubbled).toBe(0)
  })

  it('dragging the centre reports where it should go, relative to where it was grabbed', async () => {
    const w = mount(RadarOverlay, { props: desktop })
    const center = w.get('[data-test=radar-center]')
    await center.trigger('pointerdown', { button: 0, clientX: 4, clientY: -3, pointerId: 2 })
    await center.trigger('pointermove', { clientX: 104, clientY: 47, pointerId: 2 })
    expect(w.emitted('move')).toEqual([[{ x: 100, y: 50 }]])
    await center.trigger('pointercancel', { pointerId: 2 })
    expect(w.emitted('commit')).toHaveLength(1)
  })

  it('ignores secondary buttons', async () => {
    const w = mount(RadarOverlay, { props: desktop })
    await w.get('[data-test=radar-knob]').trigger('pointerdown', { button: 2, clientX: 0, clientY: 0 })
    await w.get('[data-test=radar-knob]').trigger('pointermove', { clientX: 90, clientY: 0 })
    expect(w.emitted('resize')).toBeUndefined()
  })

  it('keyboard: ←/→ step the radius, arrows nudge the centre; each commits', async () => {
    const w = mount(RadarOverlay, { props: desktop })
    await w.get('[data-test=radar-knob]').trigger('keydown', { key: 'ArrowRight' })
    await w.get('[data-test=radar-knob]').trigger('keydown', { key: 'ArrowLeft' })
    await w.get('[data-test=radar-knob]').trigger('keydown', { key: 'ArrowUp' }) // not a resize key
    expect(w.emitted('resize-step')).toEqual([[1], [-1]])

    await w.get('[data-test=radar-center]').trigger('keydown', { key: 'ArrowUp' })
    await w.get('[data-test=radar-center]').trigger('keydown', { key: 'ArrowRight' })
    await w.get('[data-test=radar-center]').trigger('keydown', { key: 'a' })
    expect(w.emitted('nudge')).toEqual([[{ x: 0, y: -1 }], [{ x: 1, y: 0 }]])
    expect(w.emitted('commit')).toHaveLength(4)
  })

  it('says so when the search area is moved off the user', async () => {
    const w = mount(RadarOverlay, { props: desktop })
    expect(w.find('[data-test=radar-moved]').exists()).toBe(false)
    await w.setProps({ moved: true })
    expect(w.get('[data-test=radar-moved]').text()).toBe('search area moved')
  })
})
