import { mount } from '@vue/test-utils'
import { describe, expect, it } from 'vitest'
import TimeSetter from '~/components/TimeSetter.vue'

const live = { localTime: '2026-09-20T14:20', overridden: false }

describe('TimeSetter', () => {
  it('shows the clock tagged "device" and keeps the popover closed', () => {
    const w = mount(TimeSetter, { props: live })
    expect(w.get('[data-test=time-trigger]').text()).toContain('14:20')
    expect(w.get('[data-test=source]').text()).toBe('device')
    expect(w.get('[data-test=source]').classes()).toContain('ody-src-device')
    expect(w.find('[data-test=time-popover]').exists()).toBe(false)
  })

  it('an override is tagged "set by you" in amber, like the location pill', () => {
    const w = mount(TimeSetter, { props: { localTime: '2026-09-20T17:00', overridden: true } })
    expect(w.get('[data-test=source]').text()).toBe('set by you')
    expect(w.get('[data-test=source]').classes()).toContain('ody-src-manual')
  })

  it('opens a "Planning for" popover with the current date and time', async () => {
    const w = mount(TimeSetter, { props: live })
    await w.get('[data-test=time-trigger]').trigger('click')
    expect(w.get('[data-test=time-popover]').text()).toContain('Planning for')
    expect((w.get('[data-test=date-input]').element as HTMLInputElement).value).toBe('2026-09-20')
    expect((w.get('[data-test=time-input]').element as HTMLInputElement).value).toBe('14:20')
    expect(w.get('[data-test=time-trigger]').attributes('aria-expanded')).toBe('true')
  })

  it('emits a full local time when the time or the date changes', async () => {
    const w = mount(TimeSetter, { props: live })
    await w.get('[data-test=time-trigger]').trigger('click')

    const time = w.get('[data-test=time-input]')
    ;(time.element as HTMLInputElement).value = '18:45'
    await time.trigger('change')
    const date = w.get('[data-test=date-input]')
    ;(date.element as HTMLInputElement).value = '2026-09-22'
    await date.trigger('change')

    expect(w.emitted('set')).toEqual([['2026-09-20T18:45'], ['2026-09-22T14:20']])
  })

  it('ignores a cleared / invalid field and an unchanged value', async () => {
    const w = mount(TimeSetter, { props: live })
    await w.get('[data-test=time-trigger]').trigger('click')
    const time = w.get('[data-test=time-input]')
    ;(time.element as HTMLInputElement).value = ''
    await time.trigger('change')
    ;(time.element as HTMLInputElement).value = '14:20'
    await time.trigger('change')
    expect(w.emitted('set')).toBeUndefined()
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

  it('mobile: a pill that only shows the tag once overridden', () => {
    const w = mount(TimeSetter, { props: { ...live, mobile: true } })
    expect(w.get('[data-test=time-trigger]').classes()).toContain('ody-pill')
    expect(w.find('[data-test=source]').exists()).toBe(false)
    const set = mount(TimeSetter, { props: { localTime: '2026-09-20T17:00', overridden: true, mobile: true } })
    expect(set.get('[data-test=source]').text()).toBe('set by you')
  })
})
