import { mount } from '@vue/test-utils'
import { describe, expect, it } from 'vitest'
import TravelToggle from '~/components/TravelToggle.vue'
import UnitToggle from '~/components/UnitToggle.vue'
import UserPin from '~/components/UserPin.vue'

describe('UnitToggle', () => {
  it('shows KM · MI with the active side pressed', () => {
    const w = mount(UnitToggle, { props: { units: 'metric' } })
    expect(w.findAll('button').map((b) => b.text())).toEqual(['km', 'mi'])
    expect(w.get('[data-test=units-metric]').attributes('aria-pressed')).toBe('true')
    expect(w.get('[data-test=units-imperial]').attributes('aria-pressed')).toBe('false')
    expect(w.attributes('aria-label')).toBe('Units')
  })

  it('asks for the other system', async () => {
    const w = mount(UnitToggle, { props: { units: 'metric' } })
    await w.get('[data-test=units-imperial]').trigger('click')
    expect(w.emitted('change')).toEqual([['imperial']])
    await w.setProps({ units: 'imperial' })
    expect(w.get('[data-test=units-imperial]').attributes('aria-pressed')).toBe('true')
  })
})

describe('TravelToggle', () => {
  it('walker / car glyphs with accessible names, active mode pressed', () => {
    const w = mount(TravelToggle, { props: { mode: 'walk' } })
    expect(w.get('[data-test=travel-walk]').attributes()).toMatchObject({ 'aria-pressed': 'true', 'aria-label': 'Walking times' })
    expect(w.get('[data-test=travel-drive]').attributes()).toMatchObject({ 'aria-pressed': 'false', 'aria-label': 'Driving times' })
    expect(w.findAll('svg').map((s) => s.attributes('data-mode'))).toEqual(['walk', 'drive'])
    expect(w.findAll('svg').every((s) => s.attributes('aria-hidden') === 'true')).toBe(true)
  })

  it('emits the chosen mode', async () => {
    const w = mount(TravelToggle, { props: { mode: 'walk' } })
    await w.get('[data-test=travel-drive]').trigger('click')
    await w.get('[data-test=travel-walk]').trigger('click')
    expect(w.emitted('change')).toEqual([['drive'], ['walk']])
  })
})

describe('UserPin', () => {
  it('desktop: a "YOU" label on a stem down to the pulsing dot', () => {
    const w = mount(UserPin)
    expect(w.get('.ody-youpin-label').text()).toBe('You')
    expect(w.find('.ody-youpin-stem').exists()).toBe(true)
    expect(w.find('.ody-youpin-dot').exists()).toBe(true)
    expect(w.attributes('aria-label')).toBe('You are here')
  })

  it('mobile: a badge with the ring-dot glyph instead of text', () => {
    const w = mount(UserPin, { props: { mobile: true } })
    expect(w.find('.ody-youpin-label').exists()).toBe(false)
    expect(w.find('.ody-youpin-badge .ody-youpin-glyph').exists()).toBe(true)
  })
})
