import { flushPromises, mount } from '@vue/test-utils'
import { describe, expect, it, vi } from 'vitest'
import GroupTripPanel from '~/components/GroupTripPanel.vue'
import type { Trip } from '~/types/api'

const trip = (overrides: Partial<Trip> = {}): Trip => ({
  code: 'K7M2PQ4T',
  name: 'Lisbon weekend',
  shareUrl: 'https://odyssey.eugenebednik.com/t/K7M2PQ4T',
  expiresAt: new Date(Date.now() + 30 * 86_400_000).toISOString(),
  youAreHost: true,
  sharedPlan: null,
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
  // The second press is now a different button with its own words, next to a way back. "Tap
  // again" in the same spot was easy to do by accident and gave no way to change one's mind.
  it('asks before ending a trip for everyone, with a way back', async () => {
    const w = inTrip()

    await w.get('[data-test=trip-end]').trigger('click')

    expect(w.emitted('end')).toBeUndefined()
    expect(w.get('[data-test=danger-note]').text()).toContain('cannot be undone')
    expect(w.get('[data-test=trip-end-confirm]').text()).toBe('End it for everyone')

    await w.get('[data-test=confirm-cancel]').trigger('click')
    expect(w.find('[data-test=trip-end-confirm]').exists()).toBe(false)
    expect(w.emitted('end')).toBeUndefined()

    await w.get('[data-test=trip-end]').trigger('click')
    await w.get('[data-test=trip-end-confirm]').trigger('click')
    expect(w.emitted('end')).toHaveLength(1)
  })

  it('asks before leaving, and shows only leaving to a guest', async () => {
    const w = inTrip({ youAreHost: false })

    expect(w.find('[data-test=trip-end]').exists()).toBe(false)
    await w.get('[data-test=trip-leave]').trigger('click')
    expect(w.emitted('leave')).toBeUndefined()

    await w.get('[data-test=trip-leave-confirm]').trigger('click')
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

describe('signing out', () => {
  const account = { id: 'u1', displayName: 'Eugene', email: 'e@x.c', provider: 'google' as const }

  it('offers a way out when signed in and not in a trip', async () => {
    const w = mount(GroupTripPanel, { props: { ...base, account }, global: { stubs: { GoogleSignInButton: true } } })

    await w.get('[data-test=sign-out]').trigger('click')

    expect(w.emitted('sign-out')).toHaveLength(1)
    expect(w.get('[data-test=sign-out]').attributes('title')).toContain('Eugene')
  })

  // Signing out and ending a trip must never sit next to each other: one forgets this browser,
  // the other deletes a trip for everyone.
  it('keeps sign out away from the trip view, where End trip lives', () => {
    const w = mount(GroupTripPanel, { props: { ...base, account, trip: trip() }, global: { stubs: { GoogleSignInButton: true } } })

    expect(w.find('[data-test=sign-out]').exists()).toBe(false)
    expect(w.find('[data-test=trip-end]').exists()).toBe(true)
  })

  it('shows nothing to sign out of when signed out', () => {
    const w = mount(GroupTripPanel, { props: base, global: { stubs: { GoogleSignInButton: true } } })

    expect(w.find('[data-test=sign-out]').exists()).toBe(false)
  })
})

describe('what the panel tells you', () => {
  it('shows the code to read aloud, and keeps the long link behind the copy button', () => {
    const w = inTrip()

    expect(w.get('[data-test=trip-code]').text()).toBe('K7M2PQ4T')
    expect(w.get('[data-test=trip-copy]').text()).toContain('Copy invite link')
    // The URL is a title, not a wall of characters in the middle of the panel.
    expect(w.get('[data-test=trip-link]').attributes('title')).toBe('https://odyssey.eugenebednik.com/t/K7M2PQ4T')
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

  // After a reload: the server still shows the last position, and this page sends nothing. The
  // switch used to say "You are on the map" and, pressed, did what the person did not expect.
  it('says so when the others still see you and this page is not sending', async () => {
    const w = mount(GroupTripPanel, {
      props: { ...base, trip: trip(), sharing: false, stillOnMap: true },
      global: { stubs: { GoogleSignInButton: true } },
    })

    const toggle = w.get('[data-test=trip-share-toggle]')
    expect(toggle.text()).toBe('The others still see you')
    expect(toggle.attributes('aria-pressed')).toBe('true')
    expect(w.get('[data-test=trip-share-note]').text()).toContain('has stopped sending')

    await toggle.trigger('click')
    expect(w.emitted('stop-sharing')).toHaveLength(1)
    expect(w.emitted('start-sharing')).toBeUndefined()
  })

  it('says what the others see while it is still looking', async () => {
    const w = mount(GroupTripPanel, {
      props: { ...base, trip: trip(), sharing: true, awaitingFix: true, stillOnMap: true },
      global: { stubs: { GoogleSignInButton: true } },
    })
    expect(w.get('[data-test=trip-share-note]').text()).toContain('the others see your last position')

    await w.setProps({ stillOnMap: false })
    expect(w.get('[data-test=trip-share-note]').text()).toContain('cannot see you yet')
  })
})

describe('the plan the group agreed on', () => {
  const shared = {
    title: 'Museums · Mon 5 Oct',
    setBy: 'Ana',
    setAt: '2026-10-05T09:20:00Z',
    plan: { stops: [
      { name: 'Montreal Museum of Fine Arts', lat: 45.4986, lng: -73.5795 },
      { name: 'Mount Royal', lat: 45.5048, lng: -73.5878 },
    ] },
  }

  it('shows the stops and who added them', () => {
    const w = inTrip({ sharedPlan: shared })

    const panel = w.get('[data-test=trip-plan]')
    expect(panel.text()).toContain('Museums · Mon 5 Oct')
    expect(panel.text()).toContain('Montreal Museum of Fine Arts')
    expect(panel.text()).toContain('Mount Royal')
    expect(panel.text()).toContain('2 stops')
    // Naming who changed the group's day is what makes a surprise change answerable.
    expect(panel.text()).toContain('Added by Ana')
  })

  it('is absent entirely when nobody has shared one', () => {
    expect(inTrip().find('[data-test=trip-plan]').exists()).toBe(false)
  })

  // It is the whole group's plan: one press took it off everybody's map.
  it('can be taken back off, after a confirm', async () => {
    const w = inTrip({ sharedPlan: shared })

    await w.get('[data-test=trip-plan-remove]').trigger('click')
    expect(w.emitted('unshare-plan')).toBeUndefined()
    expect(w.get('[data-test=unshare-confirm]').text()).toContain('Nobody in the trip')

    await w.get('[data-test=trip-plan-remove-confirm]').trigger('click')
    expect(w.emitted('unshare-plan')).toHaveLength(1)
  })
})

describe('a trip you left', () => {
  const left = { code: 'K7M2PQ4T', name: 'Lisbon weekend' }
  const mountPanel = (props = {}) =>
    mount(GroupTripPanel, { props: { ...base, left, ...props }, global: { stubs: { GoogleSignInButton: true } } })

  it('offers it back by name', () => {
    const w = mountPanel()

    expect(w.get('[data-test=trip-rejoin]').text()).toContain('Lisbon weekend')
  })

  // A guest has no account to take a name from, so they give one again.
  it('asks a guest what to call them', async () => {
    const w = mountPanel()

    await w.get('[data-test=rejoin-name]').setValue('Ana')
    await w.get('[data-test=trip-rejoin-submit]').trigger('submit')

    expect(w.emitted('rejoin')?.[0]).toEqual(['Ana'])
  })

  it('uses the account name when there is one', async () => {
    const w = mountPanel({ account: { id: 'u1', displayName: 'Roman', email: null, provider: 'apple' } })

    expect(w.find('[data-test=rejoin-name]').exists()).toBe(false)
    await w.get('[data-test=trip-rejoin-submit]').trigger('submit')

    expect(w.emitted('rejoin')?.[0]).toEqual(['Roman'])
  })

  it('can be forgotten', async () => {
    const w = mountPanel()

    await w.get('[data-test=trip-forget-left]').trigger('click')

    expect(w.emitted('forget-left')).toHaveLength(1)
  })

  // You are in a trip: the offer would be noise.
  it('is absent while a trip is open', () => {
    const w = mount(GroupTripPanel, {
      props: { ...base, left, trip: trip() },
      global: { stubs: { GoogleSignInButton: true } },
    })

    expect(w.find('[data-test=trip-rejoin]').exists()).toBe(false)
  })
})

describe('signing in', () => {
  const signedOut = (providers: ('apple' | 'google')[], appleServicesId = '') =>
    mount(GroupTripPanel, {
      props: { ...base, providers, googleClientId: 'web-client.apps.googleusercontent.com', appleServicesId },
      global: { stubs: { GoogleSignInButton: true, AppleSignInButton: true } },
    })

  it('offers Apple above Google, one per line, when the web has a Services ID', () => {
    const w = signedOut(['apple', 'google'], 'com.eugenebednik.odyssey.web')

    const stack = w.get('.ody-signin-stack')
    const names = stack.findAllComponents({ name: 'AppleSignInButton' }).map(() => 'apple')
      .concat(stack.findAllComponents({ name: 'GoogleSignInButton' }).map(() => 'google'))
    expect(names).toEqual(['apple', 'google'])
    expect(stack.element.firstElementChild?.tagName.toLowerCase()).toContain('apple')
  })

  // The API lists Apple once the iPhone app can use it; without a Services ID the web's
  // button could only fail, so outside development it is not offered.
  it('does not offer Apple on the web without a Services ID', () => {
    const w = signedOut(['apple', 'google'])

    expect(w.findComponent({ name: 'AppleSignInButton' }).exists()).toBe(false)
    expect(w.find('[data-test=sign-in-apple]').exists()).toBe(false)
    expect(w.findComponent({ name: 'GoogleSignInButton' }).exists()).toBe(true)
    expect(w.find('[data-test=no-providers]').exists()).toBe(false)
  })

  it('says signing in is not set up when Apple is all there is', () => {
    const w = signedOut(['apple'])

    expect(w.find('[data-test=sign-in-apple]').exists()).toBe(false)
    expect(w.find('[data-test=no-providers]').exists()).toBe(true)
  })
})

describe('an invite link, opened', () => {
  const invited = () =>
    mount(GroupTripPanel, { props: { ...base, joining: 'K7M2PQ4T' }, global: { stubs: { GoogleSignInButton: true } } })

  it('asks for one thing, a name, and has a way to decline', async () => {
    const w = invited()
    expect(w.get('[data-test=join-submit]').attributes('disabled')).toBeDefined()
    await w.get('[data-test=join-name]').setValue('Ana')
    expect(w.get('[data-test=join-submit]').attributes('disabled')).toBeUndefined()

    await w.get('[data-test=join-cancel]').trigger('click')
    expect(w.emitted('cancel-join')).toHaveLength(1)
    expect(w.emitted('join')).toBeUndefined()
  })
})

describe('sending the invite', () => {
  // Some browsers refuse the clipboard without asking; a button that did nothing left no way to
  // invite anyone.
  it('shows the link to copy by hand when the clipboard refuses', async () => {
    vi.stubGlobal('navigator', { ...navigator, clipboard: { writeText: vi.fn(async () => { throw new Error('denied') }) } })
    try {
      const w = inTrip()
      expect(w.find('[data-test=trip-link-field]').exists()).toBe(false)
      await w.get('[data-test=trip-copy]').trigger('click')
      await flushPromises()
      expect((w.get('[data-test=trip-link-field]').element as HTMLInputElement).value).toBe('https://odyssey.eugenebednik.com/t/K7M2PQ4T')
    } finally {
      vi.unstubAllGlobals()
    }
  })
})
