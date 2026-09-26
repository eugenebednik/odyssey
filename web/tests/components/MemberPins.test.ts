import { mount } from '@vue/test-utils'
import { describe, expect, it } from 'vitest'
import PlaceholderMap from '~/components/PlaceholderMap.vue'

const user = { lat: 38.7118, lng: -9.13 }
const base = {
  user,
  center: user,
  venues: [],
  radius: { value: 2, unit: 'km' as const },
  radiusMeters: 2000,
  areaMoved: false,
  padding: { top: 0, right: 0, bottom: 0, left: 0 },
}

const member = (id: string, name: string, position: { lat: number, lng: number } | null, isHost = false) =>
  ({ id, displayName: name, isHost, position })

describe('group-trip pins on the placeholder map', () => {
  // Without a Google Maps key the placeholder is the map. Skipping the pins there left the
  // panel saying someone was "on the map" while the map showed nothing.
  it('draws a pin for each member who is sharing', () => {
    const w = mount(PlaceholderMap, {
      props: { ...base, members: [member('m1', 'Eugene', { lat: 38.714, lng: -9.133 }), member('m2', 'Ana', { lat: 38.707, lng: -9.137 }, true)] },
    })

    const pins = w.findAll('[data-test=member-pin]')
    expect(pins).toHaveLength(2)
    expect(pins.map((p) => p.text())).toEqual(expect.arrayContaining([expect.stringContaining('Eugene'), expect.stringContaining('Ana')]))
  })

  it('draws nothing for someone who is not sharing or has gone quiet', () => {
    const w = mount(PlaceholderMap, {
      props: { ...base, members: [member('m1', 'Eugene', null), member('m2', 'Ana', null)] },
    })

    expect(w.findAll('[data-test=member-pin]')).toHaveLength(0)
  })

  it('draws nothing at all before there is a user to project from', () => {
    const w = mount(PlaceholderMap, {
      props: { ...base, user: null, center: null, members: [member('m1', 'Eugene', { lat: 38.714, lng: -9.133 })] },
    })

    expect(w.findAll('[data-test=member-pin]')).toHaveLength(0)
  })
})
