import { mount } from '@vue/test-utils'
import { createPinia, setActivePinia } from 'pinia'
import { beforeEach, describe, expect, it, vi } from 'vitest'
import GroupTripPanel from '~/components/GroupTripPanel.vue'
import MobileChrome from '~/components/MobileChrome.vue'
import { usePlannerStore } from '~/stores/planner'
import { makeResponse } from '../fixtures'

beforeEach(() => {
  vi.stubGlobal('useRuntimeConfig', () => ({ public: { apiBase: 'http://api.test', googleMapsKey: '', googleMapsMapId: '' } }))
  setActivePinia(createPinia())
})

function mountWith(loc: { label: string; city?: string | null; lat: number; lng: number }, source: 'device' | 'manual', typed = '') {
  const planner = usePlannerStore()
  planner.loc = loc
  planner.locSource = source
  planner.locTyped = typed
  return { planner, w: mount(MobileChrome) }
}

describe('MobileChrome — location naming', () => {
  it('named device fix: name in the pill, nearest town in the "Located" row', () => {
    const { w } = mountWith({ label: 'Alfama · Lisbon', city: 'Lisbon', lat: 38.7118, lng: -9.13 }, 'device')
    expect(w.get('.ody-pill [data-test=name]').text()).toBe('Alfama · Lisbon')
    expect(w.get('[data-test=located]').text()).toBe('Lisbon')
  })

  it('unnamed device fix: labelled coordinates up top, "Current location" below — no duplicate coordinates', () => {
    const { w } = mountWith({ label: '42.2076, -83.3608', city: null, lat: 42.2076, lng: -83.3608 }, 'device')
    expect(w.get('.ody-pill [data-test=coords]').text().replace(/\s+/g, ' ')).toBe('Lat 42.2076 · Lng -83.3608')
    expect(w.get('[data-test=located]').text()).toBe('Current location')
    expect(w.get('[data-test=located]').text()).not.toContain('42.2076')
    expect(w.text()).toContain('Change')
  })

  // The position is in use a second before its name is known. Coordinates that turn into a name
  // under your eyes look like something is still wrong.
  it('a device fix whose name is on its way: "Current location", not its coordinates', async () => {
    const { w, planner } = mountWith({ label: '38.7118, -9.1300', city: null, lat: 38.7118, lng: -9.13 }, 'device')
    planner.naming = true
    await w.vm.$nextTick()
    expect(w.find('.ody-pill [data-test=coords]').exists()).toBe(false)
    expect(w.get('.ody-pill [data-test=name]').text()).toBe('Current location')
  })

  it('manual location: shows what the user picked, in the results header too', async () => {
    const { w, planner } = mountWith({ label: 'Ribeira · Porto', city: 'Porto', lat: 41.14, lng: -8.61 }, 'manual', 'porto')
    expect(w.get('[data-test=located]').text()).toBe('Ribeira · Porto')
    planner.result = makeResponse()
    await w.vm.$nextTick()
    expect(w.get('button[data-test=located]').text()).toContain('Ribeira · Porto')
  })

  // km · mi lives in the radius popover on a phone: three fixed-width controls in one row did not
  // fit a 320–360px screen, and pushed the weather out to "Mostly clo…".
  it('carries the travel-mode switch and the radius control (with km · mi in it) in the sheet', async () => {
    const { w, planner } = mountWith({ label: 'Alfama · Lisbon', city: 'Lisbon', lat: 38.7118, lng: -9.13 }, 'device')
    for (const sel of ['[data-test=travel-toggle]', '[data-test=radius-trigger]']) expect(w.find(sel).exists()).toBe(true)
    expect(w.find('[data-test=unit-toggle]').exists()).toBe(false)
    await w.get('[data-test=radius-trigger]').trigger('click')
    await w.get('[data-test=unit-mi]').trigger('click')
    expect(planner.units).toBe('imperial')
    expect(w.get('[data-test=radius-value]').text()).toBe('1.2 mi')

    planner.result = makeResponse()
    await w.vm.$nextTick()
    for (const sel of ['[data-test=travel-toggle]', '[data-test=radius-trigger]']) expect(w.find(sel).exists()).toBe(true)
  })
})

describe('group trips on a phone browser', () => {
  // The sheet used to show the planner and nothing else, so an invite link opened on a phone —
  // which is where links are opened — reached a page that could not join the trip it named.
  it('carries the group trip panel in the idle sheet', () => {
    const planner = usePlannerStore()
    planner.loc = { label: 'Alfama · Lisbon', city: 'Lisbon', lat: 38.7118, lng: -9.13 }
    planner.locSource = 'device'

    // Registered explicitly: Nuxt auto-imports components in the app, and without it the tag
    // resolves to nothing here and the assertion would pass or fail for the wrong reason.
    const w = mount(MobileChrome, { global: { components: { GroupTripPanel }, stubs: { GoogleSignInButton: true } } })

    expect(w.find('[data-test=trip-signed-out]').exists()).toBe(true)
    expect(w.text()).toContain('Sign in to start a group trip')
  })
})
