import { describe, expect, it, vi } from 'vitest'
import { BUNDLED_LEGAL } from '~/lib/legalBundle'
import { createLegalLoader, isLegalContent, localLegalStore, LEGAL_KEY, type LegalContent, type LegalStore } from '~/lib/legal'

const CONTENT: LegalContent = {
  updated: '2099-01-01',
  app: 'Odyssey',
  tagline: 'What is open around you, right now.',
  authors: ['A', 'B'],
  year: 2026,
  copyright: '© 2026 A and B. All rights reserved.',
  cookies: {
    summary: ['Odyssey sets no cookies.'],
    items: [{ name: 'odyssey.prefs', kind: 'Local storage · first-party', purpose: 'Display choices.', retention: 'Until cleared.' }],
  },
  about: ['About one.', 'About two.'],
  contactUrl: 'https://example.com/contact',
  privacy: { summary: ['No accounts.'], sections: [{ heading: 'Your rights', body: 'Nothing identifies you.' }] },
  disclaimer: [{ heading: 'No warranty', body: 'As is.' }],
  attributions: [{ name: 'Google Maps Platform', detail: 'Maps and places.' }],
}

function memoryStore(initial: LegalContent | null = null): LegalStore & { entry: LegalContent | null } {
  const store = {
    entry: initial,
    read: () => store.entry,
    write: (content: LegalContent) => void (store.entry = content),
  }
  return store
}

const json = (status: number, body: unknown) =>
  new Response(JSON.stringify(body), { status, headers: { 'Content-Type': 'application/json' } })

function setup(responses: (Response | Error)[], store = memoryStore()) {
  const calls: { url: string; init: RequestInit }[] = []
  const fetchMock = vi.fn(async (url: string | URL | Request, init?: RequestInit) => {
    calls.push({ url: String(url), init: init ?? {} })
    const next = responses.shift()
    if (!next) throw new Error('unexpected fetch')
    if (next instanceof Error) throw next
    return next
  })
  return { loader: createLegalLoader({ baseUrl: 'http://api.test/', fetch: fetchMock as unknown as typeof fetch, store }), calls, store, fetchMock }
}

describe('legal loader', () => {
  it('renders instantly: the stored copy first, the bundle when there is nothing stored', () => {
    expect(setup([]).loader.cached()).toEqual({ content: BUNDLED_LEGAL, source: 'bundle' })
    const stored = setup([], memoryStore(CONTENT))
    expect(stored.loader.cached()).toEqual({ content: CONTENT, source: 'cache' })
  })

  it('fetches the public endpoint with no Authorization header and no credentials', async () => {
    const { loader, calls } = setup([json(200, CONTENT)])
    await loader.refresh()
    expect(calls).toHaveLength(1)
    expect(calls[0]!.url).toBe('http://api.test/v1/legal')
    expect(calls[0]!.init.method).toBe('GET')
    const headers = calls[0]!.init.headers as Record<string, string>
    expect(Object.keys(headers).map((k) => k.toLowerCase())).not.toContain('authorization')
    expect(calls[0]!.init.credentials).toBe('omit')
  })

  it('keeps what it got for the next visit, and leaves asking for changes to the browser', async () => {
    const { loader, store, calls } = setup([json(200, CONTENT)])
    await expect(loader.refresh()).resolves.toEqual({ content: CONTENT, source: 'network' })
    expect(store.entry).toEqual(CONTENT)
    // A header of our own would need a permission from the server first, and "max-age" would answer instead of it.
    expect(calls[0]!.init.cache).toBe('no-cache')
    expect(calls[0]!.init.headers).toEqual({ Accept: 'application/json' })
  })

  // Up to December 2026 the privacy text said "nothing stored". Whoever had it kept saw it on the new page.
  it('anOlderCopyOfTheTextsIsNotUsed', async () => {
    const before = { ...CONTENT, updated: '2026-01-01' }
    const { updated: _, ...undated } = CONTENT
    for (const old of [before, undated as LegalContent]) {
      const kept = setup([new TypeError('Failed to fetch')], memoryStore(old))
      if (old === before) expect(kept.loader.cached()).toEqual({ content: BUNDLED_LEGAL, source: 'bundle' })
      // Nor one that a cache on the way still had.
      const received = setup([json(200, old)])
      await expect(received.loader.refresh()).resolves.toEqual({ content: BUNDLED_LEGAL, source: 'bundle' })
      expect(received.store.entry).toBeNull()
    }
    // As the old website kept it.
    localStorage.setItem(LEGAL_KEY, JSON.stringify({ etag: 'W/"1"', content: undated }))
    expect(createLegalLoader({ baseUrl: 'http://api.test' }).cached().source).toBe('bundle')
    localStorage.clear()
    // The same date is the same text, and a later one is news.
    const same = { ...CONTENT, updated: BUNDLED_LEGAL.updated }
    expect(setup([], memoryStore(same)).loader.cached()).toEqual({ content: same, source: 'cache' })
  })

  it('fetches at most once per app load', async () => {
    const { loader, fetchMock } = setup([json(200, CONTENT)])
    const [a, b] = await Promise.all([loader.refresh(), loader.refresh()])
    await loader.refresh()
    expect(fetchMock).toHaveBeenCalledTimes(1)
    expect(a).toEqual(b)
  })

  it('falls back to the stored copy on a network error or a bad status, and keeps it stored', async () => {
    const store = memoryStore(CONTENT)
    const offline = setup([new TypeError('Failed to fetch')], store)
    await expect(offline.loader.refresh()).resolves.toEqual({ content: CONTENT, source: 'cache' })
    expect(store.entry).toEqual(CONTENT)

    const down = setup([json(503, { error: { code: 'server_error', message: 'x' } })], store)
    await expect(down.loader.refresh()).resolves.toEqual({ content: CONTENT, source: 'cache' })
  })

  it('falls back to the bundle when the network and storage both fail', async () => {
    const broken: LegalStore = {
      read: () => { throw new Error('blocked') },
      write: () => { throw new Error('blocked') },
    }
    const guarded: LegalStore = { read: () => { try { return broken.read() } catch { return null } }, write: () => {} }
    const { loader } = setup([new TypeError('Failed to fetch')], guarded as ReturnType<typeof memoryStore>)
    await expect(loader.refresh()).resolves.toEqual({ content: BUNDLED_LEGAL, source: 'bundle' })
  })

  it('ignores a malformed payload rather than rendering it', async () => {
    const { loader, store } = setup([json(200, { app: 'Odyssey', about: 'not an array' })])
    await expect(loader.refresh()).resolves.toEqual({ content: BUNDLED_LEGAL, source: 'bundle' })
    expect(store.entry).toBeNull()
  })
})

describe('content validation and browser storage', () => {
  it('accepts the bundle and rejects anything mis-shaped', () => {
    expect(isLegalContent(BUNDLED_LEGAL)).toBe(true)
    expect(isLegalContent(CONTENT)).toBe(true)
    expect(isLegalContent(null)).toBe(false)
    expect(isLegalContent({ ...CONTENT, about: [1, 2] })).toBe(false)
    expect(isLegalContent({ ...CONTENT, disclaimer: [{ heading: 'x' }] })).toBe(false)
    expect(isLegalContent({ ...CONTENT, attributions: 'none' })).toBe(false)
    expect(isLegalContent({ ...CONTENT, year: '2026' })).toBe(false)
    expect(isLegalContent({ ...CONTENT, updated: undefined })).toBe(false)
  })

  it('takes a contact link only when it is a plain https address', () => {
    // It ends up as a link's href, and the payload may come from storage or the network.
    expect(isLegalContent({ ...CONTENT, contactUrl: 'https://eugenebednik.com/#contact' })).toBe(true)
    expect(isLegalContent({ ...CONTENT, contactUrl: 'javascript:alert(1)' })).toBe(false)
    expect(isLegalContent({ ...CONTENT, contactUrl: 'mailto:someone@example.com' })).toBe(false)
    expect(isLegalContent({ ...CONTENT, contactUrl: 'http://example.com/contact' })).toBe(false)
    expect(isLegalContent({ ...CONTENT, contactUrl: 'https://example.com/" onclick="x' })).toBe(false)
    expect(isLegalContent({ ...CONTENT, contactUrl: undefined })).toBe(false)
  })

  it('round-trips through localStorage and survives junk', () => {
    localStorage.clear()
    expect(localLegalStore.read()).toBeNull()
    localLegalStore.write(CONTENT)
    expect(localLegalStore.read()).toEqual(CONTENT)
    expect(Object.keys(localStorage)).toEqual([LEGAL_KEY])

    localStorage.setItem(LEGAL_KEY, 'not json')
    expect(localLegalStore.read()).toBeNull()
    localStorage.setItem(LEGAL_KEY, JSON.stringify({ etag: 1, content: { app: 'x' } }))
    expect(localLegalStore.read()).toBeNull()
    localStorage.clear()
  })

  it('the bundled copy is complete — the panel works offline on a first run', () => {
    expect(BUNDLED_LEGAL.about.length).toBeGreaterThan(0)
    expect(BUNDLED_LEGAL.privacy.summary.length).toBeGreaterThan(0)
    expect(BUNDLED_LEGAL.privacy.sections.length).toBeGreaterThan(0)
    expect(BUNDLED_LEGAL.cookies.summary.length).toBeGreaterThan(0)
    expect(BUNDLED_LEGAL.cookies.items.length).toBeGreaterThan(0)
    expect(BUNDLED_LEGAL.disclaimer.length).toBeGreaterThan(0)
    expect(BUNDLED_LEGAL.attributions.length).toBeGreaterThan(0)
    expect(BUNDLED_LEGAL.copyright).toContain('©')
  })
})
