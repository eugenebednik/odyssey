import { mount } from '@vue/test-utils'
import { describe, expect, it } from 'vitest'
import LocationGate from '~/components/LocationGate.vue'

describe('LocationGate', () => {
  it('desktop: final copy, three neighbourhood chips, retry button', () => {
    const w = mount(LocationGate, { props: { modelValue: '' } })
    expect(w.find('[data-test=gate-desktop]').exists()).toBe(true)
    expect(w.text()).toContain('Where are you right now?')
    expect(w.text()).toContain('Location unavailable')
    expect(w.text()).toContain('On a VPN?')
    expect(w.findAll('.ody-chip2').map((c) => c.text())).toEqual(['Lisbon · Alfama', 'Porto · Ribeira', 'Barcelona · Gràcia'])
    expect(w.get('[data-test=use-device]').text()).toBe('Try my device location again')
  })

  it('mobile: compressed sheet with the unknown-position ring', () => {
    const w = mount(LocationGate, { props: { modelValue: '', mobile: true } })
    expect(w.find('[data-test=gate-mobile]').exists()).toBe(true)
    expect(w.text()).toContain('Where are you?')
    expect(w.text()).toContain('No GPS')
    expect(w.find('.ody-unknown').exists()).toBe(true)
    expect(w.findAll('.ody-chip2').map((c) => c.text())).toEqual(['Lisbon', 'Porto', 'Barcelona'])
    expect(w.get('[data-test=use-device]').text()).toBe('Allow location access')
  })

  it('v-model: typing updates the text', async () => {
    const w = mount(LocationGate, { props: { modelValue: '' } })
    await w.get('input').setValue('Porto')
    expect(w.emitted('update:modelValue')?.[0]).toEqual(['Porto'])
  })

  it('submits the trimmed text on Enter / Set, ignoring blanks', async () => {
    const w = mount(LocationGate, { props: { modelValue: '  Porto · Ribeira ' } })
    await w.get('form').trigger('submit')
    expect(w.emitted('submit')?.[0]).toEqual(['Porto · Ribeira'])

    const blank = mount(LocationGate, { props: { modelValue: '   ' } })
    await blank.get('form').trigger('submit')
    expect(blank.emitted('submit')).toBeUndefined()
  })

  it('a chip submits its place immediately', async () => {
    const w = mount(LocationGate, { props: { modelValue: '' } })
    await w.findAll('.ody-chip2')[1]!.trigger('click')
    expect(w.emitted('submit')?.[0]).toEqual(['Porto · Ribeira'])
  })

  it('asks for the device location', async () => {
    const w = mount(LocationGate, { props: { modelValue: '' } })
    await w.get('[data-test=use-device]').trigger('click')
    expect(w.emitted('use-device')).toHaveLength(1)
  })

  it('disables Set and chips while a lookup is running', () => {
    const w = mount(LocationGate, { props: { modelValue: 'Porto', busy: true } })
    expect(w.get('button[type=submit]').attributes('disabled')).toBeDefined()
    expect(w.findAll('.ody-chip2').every((c) => c.attributes('disabled') !== undefined)).toBe(true)
  })
})
