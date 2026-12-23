import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { browserTrail, memoryTrail, parseEntry, type Entry } from '~/lib/trail'

const entry = (part: Partial<Entry> = {}): Entry => ({ run: 7, screen: 'pick', n: 1, open: false, edit: false, sheet: null, ...part })
const settle = () => vi.advanceTimersByTimeAsync(0)

describe('an entry', () => {
  it('is read back as it was written', () => {
    expect(parseEntry(JSON.parse(JSON.stringify(entry({ sheet: 'when' }))))).toEqual(entry({ sheet: 'when' }))
  })

  it('of somebody else is none', () => {
    for (const other of [
      null, undefined, 'pick', 3, {}, [], entry({ screen: 'results' as never }), entry({ sheet: 'about' as never }), entry({ n: -1 }), entry({ n: 1.5 }),
      { ...entry(), open: 'yes' }, { ...entry(), run: '7' },
    ]) expect(parseEntry(other)).toBeNull()
  })

  it('takes nothing along that does not belong in a history', () => {
    expect(parseEntry({ ...entry(), words: 'museums', lat: 40.7 })).toEqual(entry())
  })
})

describe('memoryTrail', () => {
  it('goes back one step at a time and not beyond the first', () => {
    const trail = memoryTrail()
    const shown: (Entry | null)[] = []
    trail.listen((e) => shown.push(e))
    expect(trail.back()).toBe(false)
    trail.push(entry({ screen: 'say', n: 0 }))
    trail.push(entry())
    trail.replace(entry({ n: 2 }))
    expect(trail.canGoBack).toBe(true)
    expect(trail.current()).toEqual(entry({ n: 2 }))
    expect(trail.back()).toBe(true)
    expect(trail.back()).toBe(false)
    expect(shown).toEqual([entry({ screen: 'say', n: 0 })])
  })
})

describe('browserTrail', () => {
  /** Vue Router as far as it matters here: it needs a moment, and drops a step that another one overtakes. */
  function setup(path = '/') {
    const entries: { path: string; state: unknown }[] = [{ path, state: null }]
    let index = 0
    let running = 0
    const state = vi.spyOn(window.history, 'state', 'get').mockImplementation(() => entries[index]!.state)
    const back = vi.spyOn(window.history, 'back').mockImplementation(() => {
      if (index === 0) return
      setTimeout(() => {
        index--
        window.dispatchEvent(new PopStateEvent('popstate'))
      }, 10)
    })
    const go = (how: 'push' | 'replace') => async (to: { path: string; force: true; state: { odyssey: unknown } }) => {
      const mine = ++running
      await new Promise((resolve) => setTimeout(resolve, 5))
      if (mine !== running) return
      const next = { path: to.path, state: JSON.parse(JSON.stringify({ back: null, ...to.state })) }
      if (how === 'push') entries.splice(++index, Infinity, next)
      else entries[index] = next
    }
    const router = { push: vi.fn(go('push')), replace: vi.fn(go('replace')), currentRoute: { value: { path } } }
    return { trail: browserTrail(router), router, entries, back, state }
  }

  beforeEach(() => {
    vi.useFakeTimers()
  })
  afterEach(() => {
    vi.useRealTimers()
  })

  it('takes one step after the other, so that none is lost', async () => {
    const { trail, entries } = setup()
    trail.replace(entry({ screen: 'say', n: 0 }))
    trail.push(entry())
    trail.push(entry({ open: true }))
    trail.back()
    trail.push(entry({ n: 2 }))
    await vi.advanceTimersByTimeAsync(100)
    expect(entries.map((e) => parseEntry((e.state as { odyssey: unknown }).odyssey))).toEqual([entry({ screen: 'say', n: 0 }), entry(), entry({ n: 2 })])
  })

  it('tells what was gone back to', async () => {
    const { trail } = setup()
    const shown: (Entry | null)[] = []
    const stop = trail.listen((e) => shown.push(e))
    trail.push(entry())
    trail.push(entry({ sheet: 'when' }))
    trail.back()
    await vi.advanceTimersByTimeAsync(100)
    expect(shown).toEqual([entry()])
    trail.back()
    await vi.advanceTimersByTimeAsync(100)
    // Where the page was before Odyssey wrote anything.
    expect(shown).toEqual([entry(), null])
    stop()
    trail.push(entry())
    trail.back()
    await vi.advanceTimersByTimeAsync(100)
    expect(shown).toHaveLength(2)
  })

  it('the address stays "/", and a sheet over a trip stays over the trip', async () => {
    const { trail, router } = setup('/t/K7M2PQ4T')
    trail.push(entry({ sheet: 'leaveTrip' }))
    trail.push(entry())
    await vi.advanceTimersByTimeAsync(100)
    expect(router.push.mock.calls.map(([to]) => to.path)).toEqual(['/t/K7M2PQ4T', '/'])
  })

  it('a step back with nowhere to go does not hold up the next one for ever', async () => {
    const { trail, router } = setup()
    trail.back()
    trail.push(entry())
    await settle()
    expect(router.push).not.toHaveBeenCalled()
    await vi.advanceTimersByTimeAsync(600)
    expect(router.push).toHaveBeenCalledTimes(1)
  })

  it('a step the router refuses does not stop the ones after it', async () => {
    const { trail, router } = setup()
    router.push.mockRejectedValueOnce(new Error('aborted'))
    trail.push(entry())
    trail.push(entry({ n: 2 }))
    await vi.advanceTimersByTimeAsync(100)
    expect(trail.current()).toEqual(entry({ n: 2 }))
  })
})
