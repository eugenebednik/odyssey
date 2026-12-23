import { flushPromises, mount } from '@vue/test-utils'
import { afterEach, describe, expect, it, vi } from 'vitest'
import DetailCard from '~/components/DetailCard.vue'
import { makeVenue, makeView } from '../fixtures'

afterEach(() => vi.unstubAllGlobals())

describe('DetailCard', () => {
  it('desktop card: kind, name, status, hours, blurb, tiles, quiet rating line', () => {
    const w = mount(DetailCard, { props: { view: makeView(), mode: 'walk' } })
    expect(w.find('[data-test=detail]').exists()).toBe(true)
    expect(w.text()).toContain('Art museum')
    expect(w.text()).toContain('today 10:00–18:00')
    expect(w.text()).toContain('Free entry after 16:00 today.')
    expect(w.text()).toContain('450 m')
    expect(w.get('[data-test=rating]').text()).toBe('★ 4.6 · 1,832 reviews · Moderate prices')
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

  it('"Add to day" toggles the pick and reads back "In your day ✓"', async () => {
    const w = mount(DetailCard, { props: { view: makeView(), mode: 'walk' } })
    const button = w.get('[data-test=add-to-day]')
    expect(button.attributes('aria-pressed')).toBe('false')
    await button.trigger('click')
    expect(w.emitted('pick')).toEqual([['v1']])
    await w.setProps({ view: makeView(makeVenue(), 860, { picked: true }) })
    expect(w.get('[data-test=add-to-day]').text()).toBe('In your day ✓')
    expect(w.get('[data-test=add-to-day]').attributes('aria-pressed')).toBe('true')
    await w.setProps({ view: makeView(makeVenue(), 860, { pickDisabled: true }) })
    expect(w.get('[data-test=add-to-day]').attributes()).toMatchObject({ disabled: '', title: '8 stops max' })
  })

  it('shows the address with a copy button that writes exactly it to the clipboard', async () => {
    const writeText = vi.fn().mockResolvedValue(undefined)
    vi.stubGlobal('navigator', { clipboard: { writeText } })
    for (const compact of [false, true]) {
      const w = mount(DetailCard, { props: { view: makeView(), mode: 'walk', compact } })
      expect(w.get('[data-test=address-text]').text()).toBe('R. Example 1, Lisboa')
      const button = w.get('[data-test=copy-address]')
      expect(button.attributes('aria-label')).toBe('Copy address')
      await button.trigger('click')
      await flushPromises()
      expect(writeText).toHaveBeenLastCalledWith('R. Example 1, Lisboa')
      // Good news, so it goes away by itself rather than waiting to be closed.
      expect(w.emitted('notify')?.[0]).toEqual([{ label: 'Copied', message: 'Address copied', tone: 'info' }])
    }
    expect(writeText).toHaveBeenCalledTimes(2)
  })

  it('a blocked clipboard says so instead of throwing', async () => {
    vi.stubGlobal('navigator', { clipboard: { writeText: vi.fn().mockRejectedValue(new Error('denied')) } })
    const w = mount(DetailCard, { props: { view: makeView(), mode: 'walk' } })
    await w.get('[data-test=copy-address]').trigger('click')
    await flushPromises()
    expect((w.emitted('notify')?.[0]?.[0] as { label: string }).label).toBe('Couldn’t copy')
  })

  it('shows what the place is known for and what to try, with the evidence behind it', () => {
    const w = mount(DetailCard, { props: { view: makeView(), mode: 'walk' } })
    expect(w.get('[data-test=known-for]').text()).toContain('Impressionist collection and rooftop view')
    expect(w.get('[data-test=known-for]').text()).toContain('Known for')
    expect(w.findAll('[data-test=try-item]').map((c) => c.text())).toEqual(['Water Lilies room'])
    expect(w.get('[data-test=try-item]').classes()).toContain('ody-chip2')
    expect(w.get('[data-test=try-source]').text()).toBe('Praised in visitor reviews')
  })

  it('"widely known" when no item comes from reviews', () => {
    const venue = makeVenue({ tryThis: [{ name: 'The dome', source: 'well_known' }, { name: 'Sunset terrace', source: 'well_known' }] })
    const w = mount(DetailCard, { props: { view: makeView(venue), mode: 'walk' } })
    expect(w.get('[data-test=try-source]').text()).toBe('Widely known')
    expect(w.findAll('[data-test=try-item]')).toHaveLength(2)
  })

  it('a mixed list counts as review-backed', () => {
    const venue = makeVenue({ tryThis: [{ name: 'The dome', source: 'well_known' }, { name: 'Tile room', source: 'reviews' }] })
    const w = mount(DetailCard, { props: { view: makeView(venue), mode: 'walk' } })
    expect(w.get('[data-test=try-source]').text()).toBe('Praised in visitor reviews')
  })

  it('each part hides on its own when the API has nothing', () => {
    const bare = makeVenue({ address: null, knownFor: null, tryThis: [] })
    for (const compact of [false, true]) {
      const w = mount(DetailCard, { props: { view: makeView(bare), mode: 'walk', compact } })
      for (const sel of ['[data-test=address]', '[data-test=copy-address]', '[data-test=known-for]', '[data-test=try-this]', '[data-test=try-source]']) {
        expect(w.find(sel).exists()).toBe(false)
      }
      expect(w.text()).toContain('City Museum of Art') // the card itself is fine
    }
    const partial = mount(DetailCard, { props: { view: makeView(makeVenue({ knownFor: null })), mode: 'walk' } })
    expect(partial.find('[data-test=known-for]').exists()).toBe(false)
    expect(partial.find('[data-test=try-this]').exists()).toBe(true)
    expect(partial.find('[data-test=address]').exists()).toBe(true)
  })

  it('the desktop card scrolls its body so the buttons stay put', () => {
    const w = mount(DetailCard, { props: { view: makeView(), mode: 'walk' } })
    const scroller = w.get('.ody-scroll')
    expect(scroller.text()).toContain('Impressionist collection')
    expect(scroller.find('[data-test=add-to-day]').exists()).toBe(false) // pinned outside the scroller
    expect(scroller.find('a').exists()).toBe(false)
    expect(w.attributes('style')).toContain('max-height')
  })

  it('compact variant for the mobile sheet', () => {
    const w = mount(DetailCard, { props: { view: makeView(), mode: 'walk', compact: true } })
    expect(w.find('[data-test=detail-compact]').exists()).toBe(true)
    expect(w.text()).not.toContain('Save')
    expect(w.get('[data-test=add-to-day]').text()).toBe('Add to day')
    expect(w.text()).toContain('10:00–18:00 · ≈ 6 min')
  })
})
