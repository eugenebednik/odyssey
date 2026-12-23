import { mount } from '@vue/test-utils'
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { nextTick, reactive } from 'vue'
import TripPage from '~/pages/t/[code].vue'

const CODE = 'K7M2PQ4T'
const { store } = vi.hoisted(() => ({ store: { current: null as unknown } }))
vi.mock('~/stores/trip', () => ({ useTripStore: () => store.current }))

/** The parts of the trip store the page goes by. `done` is how opening the link turns out. */
function visit(done: (trips: Record<string, unknown>) => void) {
  let finish!: () => void
  const trips = reactive<Record<string, unknown>>({
    trip: null, joining: null, opening: false, canRetry: false,
    restore: vi.fn(async () => {}),
    open: vi.fn(() => {
      trips.opening = true
      return new Promise<void>((resolve) => {
        finish = () => {
          done(trips)
          trips.opening = false
          resolve()
        }
      })
    }),
  })
  store.current = trips
  mount(TripPage, { global: { stubs: { PlannerScreen: true } } })
  return { trips, finish: async () => { finish(); await nextTick() } }
}

beforeEach(() => {
  vi.stubGlobal('useRoute', () => ({ params: { code: CODE } }))
  vi.stubGlobal('useHead', vi.fn())
  window.history.replaceState({ current: `/t/${CODE}`, position: 3 }, '', `/t/${CODE}`)
})
afterEach(() => vi.unstubAllGlobals())

const address = () => window.location.pathname

describe('the address of a trip', () => {
  it('stays while the trip is being opened, and while it is open', async () => {
    const { trips, finish } = visit((t) => { t.trip = { code: CODE } })
    await nextTick()
    expect(trips.open).toHaveBeenCalledWith(CODE)
    expect(address()).toBe(`/t/${CODE}`)
    await finish()
    expect(address()).toBe(`/t/${CODE}`)
  })

  // Reloading a trip that had ended asked the person to join it.
  it('goes when the trip does, so a reload is not an invitation', async () => {
    const { trips, finish } = visit((t) => { t.trip = { code: CODE } })
    await finish()
    trips.trip = null // left, ended, or signed out
    await nextTick()
    expect(address()).toBe('/')
    expect(window.history.state).toEqual({ current: '/', position: 3 }) // the router keeps its place
  })

  it('goes at once when there is nothing behind it', async () => {
    const { finish } = visit(() => {})
    await finish()
    expect(address()).toBe('/')
  })

  it('stays for an invitation, and for a connection that may come back', async () => {
    const invited = visit((t) => { t.joining = CODE })
    await invited.finish()
    expect(address()).toBe(`/t/${CODE}`)

    const offline = visit((t) => { t.canRetry = true })
    await offline.finish()
    expect(address()).toBe(`/t/${CODE}`)
  })
})
