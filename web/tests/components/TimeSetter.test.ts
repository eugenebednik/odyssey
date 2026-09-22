import { mount } from '@vue/test-utils'
import { describe, expect, it } from 'vitest'
import TimeSetter from '~/components/TimeSetter.vue'

const live = { localTime: '2026-09-20T14:20', overridden: false }

describe('TimeSetter', () => {
  it('shows the clock untagged when it is the device clock, and keeps the popover closed', () => {
    const w = mount(TimeSetter, { props: live })
    expect(w.get('[data-test=time-trigger]').text()).toContain('14:20')
    expect(w.find('[data-test=source]').exists()).toBe(false)
    expect(w.find('[data-test=time-popover]').exists()).toBe(false)
  })

  it('tints an overridden clock amber and marks it with a pencil', () => {
    const w = mount(TimeSetter, { props: { localTime: '2026-09-20T17:00', overridden: true } })
    expect(w.get('[data-test=source]').text()).toBe('✎')
    expect(w.get('.ody-clock-time').classes()).toContain('is-edited')
  })

  it('opens a "Planning for" popover with the current date and time', async () => {
    const w = mount(TimeSetter, { props: live })
    await w.get('[data-test=time-trigger]').trigger('click')
    expect(w.get('[data-test=time-popover]').text()).toContain('Planning for')
    expect((w.get('[data-test=date-input]').element as HTMLInputElement).value).toBe('2026-09-20')
    expect((w.get('[data-test=hour]').element as HTMLInputElement).value).toBe('14')
    expect((w.get('[data-test=minute]').element as HTMLInputElement).value).toBe('20')
    expect(w.find('input[type=time]').exists()).toBe(false) // the native field cannot honour 12h / 24h
    expect(w.get('[data-test=time-trigger]').attributes('aria-expanded')).toBe('true')
  })

  it('emits a full local time when the time or the date changes', async () => {
    const w = mount(TimeSetter, { props: live })
    await w.get('[data-test=time-trigger]').trigger('click')

    const hour = w.get('[data-test=hour]')
    ;(hour.element as HTMLInputElement).value = '18'
    await hour.trigger('change')
    const date = w.get('[data-test=date-input]')
    ;(date.element as HTMLInputElement).value = '2026-09-22'
    await date.trigger('change')

    expect(w.emitted('set')).toEqual([['2026-09-20T18:20'], ['2026-09-22T14:20']])
  })

  it('ignores a cleared / invalid field and an unchanged value', async () => {
    const w = mount(TimeSetter, { props: live })
    await w.get('[data-test=time-trigger]').trigger('click')
    const hour = w.get('[data-test=hour]')
    for (const typed of ['', '99', '14']) {
      ;(hour.element as HTMLInputElement).value = typed
      await hour.trigger('change')
    }
    expect(w.emitted('set')).toBeUndefined()
    expect((hour.element as HTMLInputElement).value).toBe('14') // snaps back
  })

  it('"Now" is only offered for an override, returns to device time and closes', async () => {
    const idle = mount(TimeSetter, { props: live })
    await idle.get('[data-test=time-trigger]').trigger('click')
    expect(idle.get('[data-test=now]').attributes('disabled')).toBeDefined()

    const w = mount(TimeSetter, { props: { localTime: '2026-09-20T17:00', overridden: true } })
    await w.get('[data-test=time-trigger]').trigger('click')
    await w.get('[data-test=now]').trigger('click')
    expect(w.emitted('now')).toHaveLength(1)
    expect(w.find('[data-test=time-popover]').exists()).toBe(false)
  })

  it('closes on Escape and on an outside press', async () => {
    const w = mount(TimeSetter, { props: live, attachTo: document.body })
    await w.get('[data-test=time-trigger]').trigger('click')
    document.dispatchEvent(new KeyboardEvent('keydown', { key: 'Escape' }))
    await w.vm.$nextTick()
    expect(w.find('[data-test=time-popover]').exists()).toBe(false)

    await w.get('[data-test=time-trigger]').trigger('click')
    document.body.dispatchEvent(new Event('pointerdown', { bubbles: true }))
    await w.vm.$nextTick()
    expect(w.find('[data-test=time-popover]').exists()).toBe(false)
    w.unmount()
  })

  it('12-hour format: the trigger reads "2:20 PM" and the popover offers the 12H · 24H switch', async () => {
    const w = mount(TimeSetter, { props: { ...live, format: '12h' } })
    expect(w.get('[data-test=time-trigger]').text()).toContain('2:20 PM')
    await w.get('[data-test=time-trigger]').trigger('click')
    expect(w.get('[data-test=format-12h]').attributes('aria-pressed')).toBe('true')
    expect(w.find('[data-test=period]').exists()).toBe(true)
    await w.get('[data-test=format-24h]').trigger('click')
    expect(w.emitted('format')).toEqual([['24h']])

    await w.get('[data-test=am]').trigger('click') // 2:20 PM → 2:20 AM
    expect(w.emitted('set')).toEqual([['2026-09-20T02:20']])
  })

  it('mobile: the pill tints its time once overridden', () => {
    const w = mount(TimeSetter, { props: { ...live, mobile: true } })
    expect(w.get('[data-test=time-trigger]').classes()).toContain('ody-pill')
    expect(w.find('[data-test=source]').exists()).toBe(false)
    // The mobile pill already ends in a pencil, so the tint alone marks an override.
    const set = mount(TimeSetter, { props: { localTime: '2026-09-20T17:00', overridden: true, mobile: true } })
    expect(set.get('.ody-mono').classes()).toContain('is-edited')
  })
})

describe('popover stays inside the console', () => {
  it('anchors to the clock\'s right edge', () => {
    const w = mount(TimeSetter, { props: { localTime: '2026-09-20T14:20', overridden: true } })
    w.get('[data-test=time-trigger]').trigger('click')

    return w.vm.$nextTick().then(() => {
      // The panel clips at 410px and the popover is 304px wide, so it has to grow leftward
      // from the clock's right edge — which means the clock must stay right-aligned.
      expect(w.get('[data-test=time-popover]').attributes('style')).toContain('right: 0')
    })
  })
})
