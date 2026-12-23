import { mount } from '@vue/test-utils'
import { describe, expect, it } from 'vitest'
import LocationGate from '~/components/LocationGate.vue'

describe('LocationGate — first run (no location)', () => {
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
    // The design's own words, on a phone too: "No GPS" was jargon, and only half the story.
    expect(w.text()).toContain('Location unavailable')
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

describe('LocationGate — dialog modes', () => {
  const current = { name: 'Alfama · Lisbon', source: 'device' as const }

  it('first run: amber "Location unavailable", the original title, and no way out', async () => {
    const w = mount(LocationGate, { props: { modelValue: '' }, attachTo: document.body })
    expect(w.get('[data-test=gate-tag]').text()).toBe('● Location unavailable')
    expect(w.get('[data-test=gate-tag]').attributes('style')).toContain('#e4c78a')
    expect(w.get('h1').text()).toBe('Where are you right now?')
    expect(w.get('[role=dialog]').attributes('data-mode')).toBe('first-run')
    expect(w.find('[data-test=gate-cancel]').exists()).toBe(false)
    expect(w.find('[data-test=scrim]').exists()).toBe(false)
    expect(w.find('[data-test=gate-current]').exists()).toBe(false)

    document.dispatchEvent(new KeyboardEvent('keydown', { key: 'Escape', bubbles: true }))
    await w.vm.$nextTick()
    expect(w.emitted('cancel')).toBeUndefined()
    w.unmount()
  })

  it('change: accent "Current location", the new title, and the current place (untagged when from the device)', () => {
    const w = mount(LocationGate, { props: { modelValue: '', current } })
    expect(w.get('[data-test=gate-tag]').text()).toBe('● Current location')
    expect(w.get('[data-test=gate-tag]').attributes('style')).toContain('#9184d9')
    expect(w.text()).not.toContain('Location unavailable')
    expect(w.get('h1').text()).toBe('Change where you are?')
    expect(w.get('[data-test=gate-current]').text()).toContain('Alfama · Lisbon')
    // No tag at all for a device fix — only an override is labelled.
    expect(w.find('[data-test=gate-current] .ody-mono').exists()).toBe(false)
    expect(w.get('[data-test=gate-current]').text()).toBe('Alfama · Lisbon')
    expect(w.get('[role=dialog]').attributes()).toMatchObject({ 'aria-modal': 'true', 'data-mode': 'change' })

    const manual = mount(LocationGate, { props: { modelValue: '', current: { name: 'Porto', source: 'manual' } } })
    expect(manual.get('[data-test=gate-current] span:nth-child(2)').classes()).toContain('is-edited')
  })

  it('change: Cancel, Esc and the scrim all just cancel — nothing is submitted', async () => {
    const w = mount(LocationGate, { props: { modelValue: 'Por', current }, attachTo: document.body })
    await w.get('[data-test=gate-cancel]').trigger('click')
    document.dispatchEvent(new KeyboardEvent('keydown', { key: 'Escape', bubbles: true }))
    await w.get('[data-test=scrim]').trigger('click')
    expect(w.emitted('cancel')).toHaveLength(3)
    expect(w.emitted('submit')).toBeUndefined()
    expect(w.emitted('use-device')).toBeUndefined()
    w.unmount()
  })

  it('autofocuses the input and keeps Tab inside the dialog', async () => {
    const outside = document.createElement('button')
    document.body.append(outside)
    const w = mount(LocationGate, { props: { modelValue: '', current }, attachTo: document.body })
    await w.vm.$nextTick()
    await w.vm.$nextTick()
    expect(document.activeElement).toBe(w.get('input').element)

    const buttons = w.findAll('button')
    const last = buttons[buttons.length - 1]!.element as HTMLElement
    last.focus()
    document.dispatchEvent(new KeyboardEvent('keydown', { key: 'Tab', bubbles: true, cancelable: true }))
    expect(document.activeElement).toBe(w.get('input').element) // wrapped to the first control

    document.dispatchEvent(new KeyboardEvent('keydown', { key: 'Tab', shiftKey: true, bubbles: true, cancelable: true }))
    expect(document.activeElement).toBe(last)

    outside.focus() // focus escaped somehow → Tab pulls it back in
    document.dispatchEvent(new KeyboardEvent('keydown', { key: 'Tab', bubbles: true, cancelable: true }))
    expect(w.element.contains(document.activeElement)).toBe(true)
    w.unmount()
    outside.remove()
  })

  // About opened from the gate's own footer sits on top of it. Two dialogs both pulling Tab
  // into themselves left the key doing nothing, so the gate lets go while it is covered.
  it('lets go of Tab and Esc while another dialog is on top of it', async () => {
    const outside = document.createElement('button')
    document.body.appendChild(outside)
    const w = mount(LocationGate, { props: { modelValue: '', current, covered: true }, attachTo: document.body })
    outside.focus()
    document.dispatchEvent(new KeyboardEvent('keydown', { key: 'Tab', bubbles: true, cancelable: true }))
    expect(document.activeElement).toBe(outside)
    document.dispatchEvent(new KeyboardEvent('keydown', { key: 'Escape', bubbles: true, cancelable: true }))
    expect(w.emitted('cancel')).toBeUndefined()
    w.unmount()
    outside.remove()
  })

  it('mobile change mode is a dismissible sheet too', () => {
    const w = mount(LocationGate, { props: { modelValue: '', current, mobile: true } })
    expect(w.find('[data-test=gate-mobile]').exists()).toBe(true)
    expect(w.find('[data-test=gate-cancel]').exists()).toBe(true)
    expect(w.find('.ody-unknown').exists()).toBe(false) // the position is known
    expect(w.get('h1').text()).toBe('Change where you are?')
  })
})
