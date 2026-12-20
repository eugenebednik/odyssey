import { flushPromises, mount } from '@vue/test-utils'
import { afterEach, describe, expect, it, vi } from 'vitest'
import TripInviteStrip from '~/components/TripInviteStrip.vue'
import type { Trip } from '~/types/api'

const trip = { code: 'K7M2PQ4T', name: 'Lisbon weekend', shareUrl: 'https://example.test/t/K7M2PQ4T' } as Trip

describe('the invite under a plan, on a phone', () => {
  afterEach(() => vi.unstubAllGlobals())

  // Starting a trip from a plan used to put the invite in the trip panel, two screens back.
  it('offers the invite right where the trip was started', async () => {
    const writeText = vi.fn(async () => {})
    vi.stubGlobal('navigator', { ...navigator, clipboard: { writeText } })
    const w = mount(TripInviteStrip, { props: { trip, error: null } })
    expect(w.text()).toContain('Lisbon weekend')
    await w.get('[data-test=strip-share]').trigger('click')
    await flushPromises()
    expect(writeText).toHaveBeenCalledWith('https://example.test/t/K7M2PQ4T')
  })

  // Some browsers refuse the clipboard without asking. The link is then shown to copy by hand.
  it('shows the link to copy by hand when the clipboard refuses', async () => {
    vi.stubGlobal('navigator', { ...navigator, clipboard: { writeText: vi.fn(async () => { throw new Error('denied') }) } })
    const w = mount(TripInviteStrip, { props: { trip, error: null } })
    await w.get('[data-test=strip-share]').trigger('click')
    await flushPromises()
    expect((w.get('input').element as HTMLInputElement).value).toBe('https://example.test/t/K7M2PQ4T')
  })

  it('says what went wrong when the trip could not be started', () => {
    const w = mount(TripInviteStrip, { props: { trip: null, error: 'Couldn’t start the trip. Try again.' } })
    expect(w.get('[role=alert]').text()).toContain('Couldn’t start the trip')
    expect(w.find('[data-test=strip-share]').exists()).toBe(false)
  })
})
