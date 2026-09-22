import { mount } from '@vue/test-utils'
import { describe, expect, it } from 'vitest'
import TimeField from '~/components/TimeField.vue'

const value = (w: ReturnType<typeof mount>, part: 'hour' | 'minute') => (w.get(`[data-test=${part}]`).element as HTMLInputElement).value
async function type(w: ReturnType<typeof mount>, part: 'hour' | 'minute', typed: string) {
  const field = w.get(`[data-test=${part}]`)
  ;(field.element as HTMLInputElement).value = typed
  await field.trigger('change')
}

describe('TimeField', () => {
  it('24-hour: zero-padded hour, no AM · PM', () => {
    const w = mount(TimeField, { props: { modelValue: '09:05', format: '24h' } })
    expect([value(w, 'hour'), value(w, 'minute')]).toEqual(['09', '05'])
    expect(w.find('[data-test=period]').exists()).toBe(false)
    expect(w.find('input[type=time]').exists()).toBe(false)
  })

  it('12-hour: 1–12 with AM · PM, both twelves right', async () => {
    const w = mount(TimeField, { props: { modelValue: '00:30', format: '12h' } })
    expect([value(w, 'hour'), value(w, 'minute')]).toEqual(['12', '30'])
    expect(w.get('[data-test=am]').attributes('aria-pressed')).toBe('true')
    await w.setProps({ modelValue: '12:30' })
    expect(value(w, 'hour')).toBe('12')
    expect(w.get('[data-test=pm]').attributes('aria-pressed')).toBe('true')
    await w.setProps({ modelValue: '18:45' })
    expect(value(w, 'hour')).toBe('6')
  })

  it('always emits 24-hour HH:mm: typing, and flipping AM · PM', async () => {
    const w = mount(TimeField, { props: { modelValue: '14:20', format: '12h' } })
    await type(w, 'hour', '7')
    await type(w, 'minute', '5')
    await w.get('[data-test=am]').trigger('click')
    expect(w.emitted('update:modelValue')).toEqual([['19:20'], ['14:05'], ['02:20']])

    const noon = mount(TimeField, { props: { modelValue: '12:00', format: '12h' } })
    await noon.get('[data-test=am]').trigger('click')
    expect(noon.emitted('update:modelValue')).toEqual([['00:00']]) // 12 PM → 12 AM
    const midnight = mount(TimeField, { props: { modelValue: '00:00', format: '12h' } })
    await midnight.get('[data-test=pm]').trigger('click')
    expect(midnight.emitted('update:modelValue')).toEqual([['12:00']])
  })

  it('rejects what is not a time in the current format and restores the field', async () => {
    const w = mount(TimeField, { props: { modelValue: '14:20', format: '12h' } })
    for (const bad of ['0', '13', '', 'ab']) await type(w, 'hour', bad)
    await type(w, 'minute', '75')
    expect(w.emitted('update:modelValue')).toBeUndefined()
    expect([value(w, 'hour'), value(w, 'minute')]).toEqual(['2', '20'])

    const h24 = mount(TimeField, { props: { modelValue: '14:20', format: '24h' } })
    await type(h24, 'hour', '0')
    await type(h24, 'hour', '24')
    expect(h24.emitted('update:modelValue')).toEqual([['00:20']])
  })

  it('keyboard: ↑/↓ step the hour by 1 and the minute by 5, wrapping', async () => {
    const w = mount(TimeField, { props: { modelValue: '23:55', format: '24h' } })
    await w.get('[data-test=hour]').trigger('keydown', { key: 'ArrowUp' })
    await w.get('[data-test=minute]').trigger('keydown', { key: 'ArrowUp' })
    await w.get('[data-test=minute]').trigger('keydown', { key: 'ArrowDown' })
    await w.get('[data-test=hour]').trigger('keydown', { key: 'a' })
    expect(w.emitted('update:modelValue')).toEqual([['00:55'], ['23:00'], ['23:50']])
  })

  it('tab order is hour → minute → AM/PM, each labelled', () => {
    const w = mount(TimeField, { props: { modelValue: '14:20', format: '12h' } })
    const order = w.findAll('input, button').map((el) => el.attributes('aria-label') ?? el.text())
    expect(order).toEqual(['Hour', 'Minute', 'AM', 'PM'])
    expect(w.get('[data-test=hour]').attributes()).toMatchObject({ role: 'spinbutton', 'aria-valuemin': '1', 'aria-valuemax': '12', 'aria-valuenow': '2' })
  })
})
