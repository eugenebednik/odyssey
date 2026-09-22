import { mount } from '@vue/test-utils'
import { describe, expect, it } from 'vitest'
import StatTiles from '~/components/StatTiles.vue'

const context = {
  weather: { temperatureC: 16.2, temperatureF: 61.2, condition: 'Cloudy' },
  daylight: { sunrise: '07:21', sunset: '19:48', remainingMinutes: 328 },
  timeZone: 'Europe/Lisbon',
}
const base = { context, radius: { value: 2, unit: 'km' as const }, nowMinutes: 14 * 60 + 20 }
const text = (w: { text: () => string }) => w.text().replace(/\s+/g, ' ')

describe('StatTiles', () => {
  it('the Weather tile is the °C · °F switch: header control and the value itself', async () => {
    const w = mount(StatTiles, { props: { ...base, temperatureUnit: 'c' } })
    expect(w.get('[data-test=temp-value]').text()).toBe('16°')
    expect(w.get('[data-test=temp-c]').attributes('aria-pressed')).toBe('true')
    await w.get('[data-test=temp-f]').trigger('click')
    await w.get('[data-test=temp-value]').trigger('click')
    expect(w.emitted('update-temperature')).toEqual([['f'], ['f']])
    await w.setProps({ temperatureUnit: 'f' })
    expect(w.get('[data-test=temp-value]').text()).toBe('61°')
    await w.get('[data-test=temp-value]').trigger('click')
    expect(w.emitted('update-temperature')?.at(-1)).toEqual(['c'])
  })

  // Regression: the switch used to sit inline after the number, so its position followed the
  // number's width — 100°F pushed it 31px past the tile, over the Daylight tile next door.
  it('the °C · °F switch is pinned to the tile, not laid out after the number', () => {
    const w = mount(StatTiles, { props: { ...base, temperatureUnit: 'f' } })
    const tile = w.get('[data-test=tile-weather]')
    // .ody-tile-wx is the positioning context the pinned switch resolves against.
    expect(tile.classes()).toContain('ody-tile-wx')
    const toggle = w.get('[data-test=temp-toggle]')
    // A direct child of the tile: no shared row with the value, so the value cannot displace it.
    expect(toggle.element.parentElement).toBe(tile.element)
    expect(w.get('[data-test=temp-value]').element.parentElement).toBe(tile.element)
  })

  it('temperature does NOT follow the distance unit', async () => {
    const w = mount(StatTiles, { props: { ...base, radius: { value: 1.2, unit: 'mi' }, temperatureUnit: 'c' } })
    expect(w.get('[data-test=temp-value]').text()).toBe('16°')
    expect(w.get('[data-test=radius-value]').text()).toBe('1.2 mi')
  })

  it('sunset follows the clock format; nulls show dashes', async () => {
    const w = mount(StatTiles, { props: { ...base, timeFormat: '12h' } })
    expect(text(w.get('[data-test=tile-daylight]'))).toBe('Daylight5h 28mSunset 7:48 PM')
    await w.setProps({ timeFormat: '24h' })
    expect(text(w.get('[data-test=tile-daylight]'))).toContain('Sunset 19:48')
    await w.setProps({ context: null })
    expect(w.get('[data-test=temp-value]').text()).toBe('—')
    expect(text(w.get('[data-test=tile-daylight]'))).toBe('Daylight——')
  })
})
