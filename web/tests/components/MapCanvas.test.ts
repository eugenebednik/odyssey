import { mount } from '@vue/test-utils'
import { beforeEach, describe, expect, it, vi } from 'vitest'
import MapCanvas from '~/components/MapCanvas.vue'

const props = (bottom: number) => ({
  user: { lat: 38.7118, lng: -9.13 }, center: { lat: 38.7118, lng: -9.13 }, venues: [],
  radius: { value: 1, unit: 'km' as const }, radiusMeters: 1000, areaMoved: false, planPath: [],
  padding: { top: 190, right: 28, bottom, left: 28 }, mobile: true,
})

describe('map controls on a phone', () => {
  beforeEach(() => {
    vi.stubGlobal('useRuntimeConfig', () => ({ public: { googleMapsKey: '', googleMapsMapId: '' } }))
    Object.defineProperty(window, 'innerHeight', { value: 780, configurable: true })
  })

  it('ride on top of the sheet while there is room above it', async () => {
    const w = mount(MapCanvas, { props: props(412 + 28) })
    await w.vm.$nextTick()
    expect(w.find('[aria-label="Map controls"]').exists()).toBe(true)
  })

  // A plan pulls the sheet up to 640px: the buttons used to land on the search bar's own button.
  it('step aside when the sheet leaves no room for them', async () => {
    const w = mount(MapCanvas, { props: props(640 + 28) })
    await w.vm.$nextTick()
    expect(w.find('[aria-label="Map controls"]').exists()).toBe(false)
  })
})
