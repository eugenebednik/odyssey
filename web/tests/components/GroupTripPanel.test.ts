import { mount } from '@vue/test-utils'
import { describe, expect, it } from 'vitest'
import GroupTripPanel from '~/components/GroupTripPanel.vue'
import type { Trip } from '~/types/api'

const trip = (overrides: Partial<Trip> = {}): Trip => ({
  code: 'K7M2PQ4T',
  name: 'Lisbon weekend',
  shareUrl: 'https://odyssey-web.fly.dev/t/K7M2PQ4T',
  expiresAt: new Date(Date.now() + 30 * 86_400_000).toISOString(),
  youAreHost: true,
  members: [
    { id: 'm1', displayName: 'Roman', isHost: true, isYou: true, sharing: true, position: { lat: 1, lng: 2, accuracyM: 8, at: 'now' } },
    { id: 'm2', displayName: 'Eugene', isHost: false, isYou: false, sharing: false, position: null },
  ],
  ...overrides,
})

const base = { account: null, trip: null, myTrips: [], sharing: false, busy: false, error: null, joining: null }

const inTrip = (overrides: Partial<Trip> = {}) =>
  mount(GroupTripPanel, { props: { ...base, trip: trip(overrides) }, global: { stubs: { GoogleSignInButton: true } } })

describe('ending a trip', () => {
  // It deletes the trip, everyone in it and every last position, and cannot be undone. One
  // stray tap used to do it.
  it('asks twice before ending a trip for everyone', async () => {
    const w = inTrip()

    await w.get('[data-test=trip-end]').trigger('click')

    expect(w.emitted('end')).toBeUndefined()
    expect(w.get('[data-test=trip-end]').text()).toContain('Tap again')
    expect(w.get('[data-test=danger-note]').text()).toContain('cannot be undone')

    await w.get('[data-test=trip-end]').trigger('click')
    expect(w.emitted('end')).toHaveLength(1)
  })

  it('asks twice before leaving, and shows only leaving to a guest', async () => {
    const w = inTrip({ youAreHost: false })

    expect(w.find('[data-test=trip-end]').exists()).toBe(false)
    await w.get('[data-test=trip-leave]').trigger('click')
    expect(w.emitted('leave')).toBeUndefined()

    await w.get('[data-test=trip-leave]').trigger('click')
    expect(w.emitted('leave')).toHaveLength(1)
  })

  // Hiding the panel is not leaving the trip; the old label said neither.
  it('keeps hiding the panel separate from leaving', async () => {
    const w = inTrip()

    await w.get('[data-test=trip-close]').trigger('click')

    expect(w.emitted('close')).toHaveLength(1)
    expect(w.emitted('leave')).toBeUndefined()
    expect(w.emitted('end')).toBeUndefined()
  })
})

describe('what the panel tells you', () => {
  it('shows the code to read aloud, and keeps the long link behind the copy button', () => {
    const w = inTrip()

    expect(w.get('[data-test=trip-code]').text()).toBe('K7M2PQ4T')
    expect(w.get('[data-test=trip-copy]').text()).toContain('Copy invite link')
    // The URL is a title, not a wall of characters in the middle of the panel.
    expect(w.get('[data-test=trip-link]').attributes('title')).toBe('https://odyssey-web.fly.dev/t/K7M2PQ4T')
  })

  it('counts who is actually on the map, not just who joined', () => {
    const w = inTrip()

    expect(w.get('[data-test=trip-count]').text()).toBe('1 of 2 on the map')
  })

  it('does not claim you are on the map while it is still looking', () => {
    const w = mount(GroupTripPanel, {
      props: { ...base, trip: trip(), sharing: true, awaitingFix: true },
      global: { stubs: { GoogleSignInButton: true } },
    })

    const toggle = w.get('[data-test=trip-share-toggle]')
    expect(toggle.text()).toContain('Finding your position')
    expect(toggle.attributes('aria-pressed')).toBe('false')
  })
})
