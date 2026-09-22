import { mount } from '@vue/test-utils'
import { describe, expect, it } from 'vitest'
import ResultRow from '~/components/ResultRow.vue'
import { makeHours, makeVenue, makeView } from '../fixtures'

describe('ResultRow', () => {
  it('desktop: index badge, name, distance · walk, kind, hours bar and status', () => {
    const w = mount(ResultRow, { props: { view: makeView(), nowX: 39.58, mode: 'walk' } })
    expect(w.get('.ody-num').text()).toBe('01')
    expect(w.text()).toContain('City Museum of Art')
    expect(w.text()).toContain('Art museum')
    expect(w.get('[data-test=meta]').text()).toBe('450 m · ≈ 6 min')
    expect(w.get('[data-test=meta] svg').attributes('data-mode')).toBe('walk')
    expect(w.get('[data-test=status]').text()).toBe('Open until 18:00')
    expect(w.get('[data-test=status]').attributes('style')).toContain('#b5abfc')

    const seg = w.get('.ody-track-seg')
    expect(seg.attributes('style')).toContain('left: 12.5%')
    expect(seg.attributes('style')).toContain('width: 50%')
    expect(w.get('[data-test=now]').attributes('style')).toContain('left: 39.58%')
  })

  it('desktop rows carry the address and nothing else extra — they stay scannable', () => {
    const w = mount(ResultRow, { props: { view: makeView(), nowX: 0, mode: 'walk' } })
    expect(w.get('[data-test=row-address]').text()).toBe('R. Example 1, Lisboa')
    expect(w.text()).not.toContain('Impressionist') // knownFor belongs in the detail card
    expect(w.text()).not.toContain('Water Lilies')
    expect(w.find('[data-test=try-item]').exists()).toBe(false)
    expect(w.get('[data-test=row-address]').attributes('style')).toContain('ellipsis')
  })

  it('no address line when the API has none, and never on mobile rows', () => {
    const noAddress = mount(ResultRow, { props: { view: makeView(makeVenue({ address: null })), nowX: 0, mode: 'walk' } })
    expect(noAddress.find('[data-test=row-address]').exists()).toBe(false)
    const mobile = mount(ResultRow, { props: { view: makeView(), nowX: 0, mode: 'walk', compact: true } })
    expect(mobile.find('[data-test=row-address]').exists()).toBe(false)
    expect(mobile.text()).not.toContain('R. Example 1')
  })

  it('closing soon is amber; closed greys the bar', () => {
    const soon = mount(ResultRow, { props: { view: makeView(makeVenue(), 17 * 60), nowX: 56, mode: 'walk' } })
    expect(soon.get('[data-test=status]').text()).toBe('Closing soon · 18:00')
    expect(soon.get('[data-test=status]').attributes('style')).toContain('#e4c78a')

    const closed = mount(ResultRow, { props: { view: makeView(makeVenue(), 20 * 60), nowX: 75, mode: 'walk' } })
    expect(closed.get('[data-test=status]').text()).toBe('Closed for today')
    expect(closed.get('.ody-track-seg').classes()).toContain('is-closed')
  })

  it('draws one segment per window', () => {
    const venue = makeVenue({ hours: makeHours({ today: [{ open: '12:00', close: '15:00' }, { open: '19:00', close: '23:00' }] }) })
    expect(mount(ResultRow, { props: { view: makeView(venue), nowX: 0, mode: 'walk' } }).findAll('.ody-track-seg')).toHaveLength(2)
  })

  it('selected state + staggered entrance', () => {
    const w = mount(ResultRow, { props: { view: makeView(makeVenue(), 860, { selected: true, index: 2 }), nowX: 0, mode: 'walk' } })
    expect(w.classes()).toContain('is-selected')
    expect(w.get('[data-test=row-main]').attributes('aria-pressed')).toBe('true')
    expect(w.attributes('style')).toContain('animation-delay: 140ms')
  })

  it('emits the venue id on click', async () => {
    const w = mount(ResultRow, { props: { view: makeView(), nowX: 0, mode: 'walk' } })
    await w.get('[data-test=row-main]').trigger('click')
    expect(w.emitted('select')).toEqual([['v1']])
    expect(w.emitted('pick')).toBeUndefined()
  })

  it('the checkbox adds to the day without focusing the row — and vice-versa', async () => {
    const w = mount(ResultRow, { props: { view: makeView(), nowX: 0, mode: 'walk' } })
    const box = w.get('[data-test=pick]')
    expect(box.attributes()).toMatchObject({ role: 'checkbox', 'aria-checked': 'false', 'aria-label': 'Add City Museum of Art to your day' })
    expect(box.find('svg').exists()).toBe(false)
    await box.trigger('click')
    expect(w.emitted('pick')).toEqual([['v1']])
    expect(w.emitted('select')).toBeUndefined()
  })

  it('ticked: accent fill with a tick; full day: further boxes disable with the reason', async () => {
    const picked = mount(ResultRow, { props: { view: makeView(makeVenue(), 860, { picked: true }), nowX: 0, mode: 'walk' } })
    expect(picked.get('[data-test=pick]').attributes('aria-checked')).toBe('true')
    expect(picked.find('[data-test=pick] svg').exists()).toBe(true)
    expect(picked.classes()).toContain('is-picked')

    const full = mount(ResultRow, { props: { view: makeView(makeVenue(), 860, { pickDisabled: true }), nowX: 0, mode: 'walk' } })
    expect(full.get('[data-test=pick]').attributes()).toMatchObject({ disabled: '', title: '8 stops max' })
    await full.get('[data-test=pick]').trigger('click')
    expect(full.emitted('pick')).toBeUndefined()
    await full.get('[data-test=row-main]').trigger('click') // still focusable
    expect(full.emitted('select')).toEqual([['v1']])
  })

  it('compact (mobile): status · hours and walk time, no bar', () => {
    const w = mount(ResultRow, { props: { view: makeView(), nowX: 0, mode: 'drive', compact: true } })
    expect(w.classes()).toContain('is-compact')
    expect(w.find('[data-test=track]').exists()).toBe(false)
    expect(w.text()).toContain('Open until 18:00')
    expect(w.text()).toContain('10:00–18:00')
    expect(w.get('[data-test=meta]').text()).toBe('≈ 6 min')
    expect(w.get('[data-test=meta] svg').attributes('data-mode')).toBe('drive')
  })

  it('renders venue names as text', () => {
    const w = mount(ResultRow, { props: { view: makeView(makeVenue({ name: '<script>alert(1)</script>' })), nowX: 0, mode: 'walk' } })
    expect(w.find('script').exists()).toBe(false)
  })
})
