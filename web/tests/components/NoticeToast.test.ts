import { mount } from '@vue/test-utils'
import { afterEach, describe, expect, it, vi } from 'vitest'
import NoticeToast from '~/components/NoticeToast.vue'

describe('NoticeToast', () => {
  afterEach(() => vi.useRealTimers())

  // Good news is polite and goes by itself.
  it('a confirmation is a status that dismisses itself', async () => {
    vi.useFakeTimers()
    const w = mount(NoticeToast, { props: { notice: { label: 'Copied', message: 'Address copied', tone: 'info' } } })
    expect(w.get('[data-test=toast]').attributes('role')).toBe('status')
    expect(w.get('[data-test=toast]').classes()).toContain('is-info')
    vi.advanceTimersByTime(4100)
    expect(w.emitted('dismiss')).toHaveLength(1)
  })

  // A problem that vanishes after a few seconds is gone before a slow reader knows what to do.
  it('a problem is an alert that stays until it is dismissed', async () => {
    vi.useFakeTimers()
    const w = mount(NoticeToast, { props: { notice: { label: 'Location unavailable', message: 'Type where you are instead.' } } })
    expect(w.get('[data-test=toast]').attributes('role')).toBe('alert')
    vi.advanceTimersByTime(60_000)
    expect(w.emitted('dismiss')).toBeUndefined()
    await w.get('[data-test=toast-dismiss]').trigger('click')
    expect(w.emitted('dismiss')).toHaveLength(1)
  })
})
