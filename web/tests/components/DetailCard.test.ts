import { mount } from '@vue/test-utils'
import { describe, expect, it } from 'vitest'
import DetailCard from '~/components/DetailCard.vue'
import { makeVenue, makeView } from '../fixtures'

describe('DetailCard', () => {
  it('desktop card: kind, name, status, hours, blurb, tiles, quiet rating line', () => {
    const w = mount(DetailCard, { props: { view: makeView(), mode: 'walk' } })
    expect(w.find('[data-test=detail]').exists()).toBe(true)
    expect(w.text()).toContain('Art museum')
    expect(w.text()).toContain('today 10:00–18:00')
    expect(w.text()).toContain('Free entry after 16:00 today.')
    expect(w.text()).toContain('450 m')
    expect(w.get('[data-test=rating]').text()).toBe('★ 4.6 · 1,832 · €€')
    expect(w.get('[data-test=rating]').classes()).toContain('ody-mono')
  })

  it('omits the rating line when there is nothing to show', () => {
    const w = mount(DetailCard, { props: { view: makeView(makeVenue({ rating: null, ratingCount: null, priceLevel: null })), mode: 'walk' } })
    expect(w.find('[data-test=rating]').exists()).toBe(false)
  })

  it('Directions opens Google Maps in a new tab without leaking the opener', () => {
    for (const compact of [false, true]) {
      const link = mount(DetailCard, { props: { view: makeView(), mode: 'walk', compact } }).get('a')
      expect(link.text()).toBe('Directions')
      expect(link.attributes()).toMatchObject({ target: '_blank', rel: 'noopener noreferrer' })
      expect(link.attributes('href')).toContain('https://www.google.com/maps/dir/?api=1&origin=38.7118%2C-9.13')
      expect(link.attributes('href')).toContain('travelmode=walking')
    }
  })

  it('the travel tile follows the mode, and the card can switch it', async () => {
    const w = mount(DetailCard, { props: { view: makeView(), mode: 'walk' } })
    expect(w.get('[data-test=travel-label]').text()).toBe('On foot')
    expect(w.get('[data-test=travel-value]').text()).toBe('≈ 6 min')
    await w.get('[data-test=travel-drive]').trigger('click')
    expect(w.emitted('change-mode')).toEqual([['drive']])
    await w.setProps({ mode: 'drive' })
    expect(w.get('[data-test=travel-label]').text()).toBe('By car')
  })

  it('compact variant for the mobile sheet', () => {
    const w = mount(DetailCard, { props: { view: makeView(), mode: 'walk', compact: true } })
    expect(w.find('[data-test=detail-compact]').exists()).toBe(true)
    expect(w.text()).toContain('Save')
    expect(w.text()).toContain('10:00–18:00 · ≈ 6 min')
  })
})
