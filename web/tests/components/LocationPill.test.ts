import { mount } from '@vue/test-utils'
import { describe, expect, it } from 'vitest'
import LocationPill from '~/components/LocationPill.vue'

describe('LocationPill', () => {
  it('leaves a device fix untagged — the default needs no label', () => {
    const w = mount(LocationPill, { props: { label: 'Alfama · Lisbon', source: 'device' } })
    expect(w.text()).toContain('Alfama · Lisbon')
    expect(w.find('[data-test=source]').exists()).toBe(false)
    expect(w.text()).not.toContain('device')
    expect(w.text()).toContain('Change')
  })

  it('tints a manually set location amber, with one pencil rather than two', () => {
    const w = mount(LocationPill, { props: { label: 'Porto', source: 'manual', mobile: true } })
    expect(w.get('[data-test=name]').classes()).toContain('is-edited')
    expect(w.text().match(/✎/g)).toHaveLength(1)
    expect(w.attributes('aria-label')).toContain('edited')
  })

  it('no place name: shows the position itself, explicitly labelled, then the source tag', () => {
    const w = mount(LocationPill, { props: { label: '42.2076, -83.3608', coords: { lat: 42.20761, lng: -83.36084 }, source: 'device' } })
    expect(w.get('[data-test=coords]').text().replace(/\s+/g, ' ')).toBe('Lat 42.2076 · Lng -83.3608')
    expect(w.get('[data-test=coords]').classes()).toContain('ody-mono')
    expect(w.find('[data-test=name]').exists()).toBe(false)
    expect(w.find('[data-test=source]').exists()).toBe(false)
  })

  it('a known place keeps showing its name', () => {
    const w = mount(LocationPill, { props: { label: 'Romulus', coords: null, source: 'device' } })
    expect(w.get('[data-test=name]').text()).toBe('Romulus')
    expect(w.find('[data-test=coords]').exists()).toBe(false)
  })

  it('is a button that asks to change the location', async () => {
    const w = mount(LocationPill, { props: { label: 'Porto', source: 'manual', mobile: true } })
    expect(w.element.tagName).toBe('BUTTON')
    expect(w.text()).not.toContain('Change') // mobile shows the pencil only
    await w.trigger('click')
    expect(w.emitted('change')).toHaveLength(1)
  })

  it('renders the label as text, never as markup', () => {
    const w = mount(LocationPill, { props: { label: '<img src=x onerror=alert(1)>', source: 'manual' } })
    expect(w.find('img').exists()).toBe(false)
    expect(w.text()).toContain('<img src=x')
  })
})
