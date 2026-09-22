import { mount } from '@vue/test-utils'
import { describe, expect, it } from 'vitest'
import RadiusControl from '~/components/RadiusControl.vue'
import { radiusScale, radiusToSlider } from '~/lib/radar'

const km2 = { value: 2, unit: 'km' as const }

async function open(props: Record<string, unknown> = {}) {
  const w = mount(RadiusControl, { props: { radius: km2, ...props } })
  await w.get('[data-test=radius-trigger]').trigger('click')
  return w
}

describe('RadiusControl', () => {
  it('tile: value, walking estimate and "adjustable"', () => {
    const w = mount(RadiusControl, { props: { radius: km2 } })
    expect(w.get('[data-test=radius-trigger]').classes()).toContain('ody-tile')
    expect(w.get('[data-test=radius-value]').text()).toBe('2 km')
    expect(w.text()).toContain('≈ 25 min on foot · adjustable')
    expect(w.find('[data-test=radius-popover]').exists()).toBe(false)
  })

  it('sub-label: on foot only when walking a walkable radius, by car when driving, else just "adjustable"', async () => {
    const w = mount(RadiusControl, { props: { radius: { value: 40, unit: 'km' }, mode: 'walk' } })
    expect(w.get('[data-test=radius-hint]').text()).toBe('adjustable')
    await w.setProps({ mode: 'drive' })
    expect(w.get('[data-test=radius-hint]').text()).toBe('≈ 48 min by car · adjustable')
    await w.setProps({ radius: km2, mode: 'walk' })
    expect(w.get('[data-test=radius-hint]').text()).toBe('≈ 25 min on foot · adjustable')
  })

  it('chip variant for the mobile sheet', () => {
    const w = mount(RadiusControl, { props: { radius: { value: 1.2, unit: 'mi' }, variant: 'chip' } })
    expect(w.get('[data-test=radius-trigger]').classes()).toContain('ody-chip2')
    expect(w.get('[data-test=radius-value]').text()).toBe('1.2 mi')
  })

  it('slider runs over the positions of the non-linear scale, labelled with the real radius', async () => {
    const w = await open()
    const range = w.get('[data-test=radius-range]')
    const last = radiusScale('km').length - 1
    expect(range.attributes()).toMatchObject({ min: '0', max: String(last), step: '1', 'aria-valuetext': '2 km' })
    expect((range.element as HTMLInputElement).value).toBe(String(radiusToSlider(2, 'km')))
    expect(w.text()).toContain('0.5 km')
    expect(w.text()).toContain('160 km')
    expect(w.get('[data-test=unit-km]').attributes('aria-pressed')).toBe('true')
  })

  it('dragging previews; releasing commits once', async () => {
    const w = await open()
    const range = w.get('[data-test=radius-range]')
    ;(range.element as HTMLInputElement).value = String(radiusToSlider(7.5, 'km'))
    await range.trigger('input')
    expect(w.get('[data-test=radius-draft]').text()).toBe('7.5 km')
    expect(w.emitted('update')).toBeUndefined()
    expect(w.emitted('preview')).toEqual([[{ value: 7.5, unit: 'km' }]]) // the radar follows the thumb live

    await range.trigger('change')
    expect(w.emitted('update')).toEqual([[{ value: 7.5, unit: 'km' }]])
  })

  it('switching unit asks for the unit system — it never commits a new radius (no re-search)', async () => {
    const w = await open()
    await w.get('[data-test=unit-mi]').trigger('click')
    expect(w.emitted('units')).toEqual([['imperial']])
    expect(w.emitted('update')).toBeUndefined()
    expect(w.get('[data-test=radius-draft]').text()).toBe('1.2 mi')
    expect(w.get('[data-test=radius-range]').attributes('max')).toBe(String(radiusScale('mi').length - 1))
    expect(w.text()).toContain('100 mi')

    await w.get('[data-test=unit-mi]').trigger('click') // already mi → nothing
    expect(w.emitted('units')).toHaveLength(1)
  })

  it('follows the prop when the store changes it', async () => {
    const w = await open()
    await w.setProps({ radius: { value: 10, unit: 'km' } })
    expect(w.get('[data-test=radius-value]').text()).toBe('10 km')
    expect(w.get('[data-test=radius-draft]').text()).toBe('10 km')
  })
})
