import { describe, expect, it, vi } from 'vitest'
import { BUNDLED_LEGAL } from '~/lib/legalBundle'
import { createLegalLoader, isLegalContent, localLegalStore, LEGAL_KEY, type LegalContent, type LegalStore } from '~/lib/legal'

const CONTENT: LegalContent = {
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

function memoryStore(initial: { etag: string | null; content: LegalContent } | null = null): LegalStore & { entry: typeof initial } {
  const store = {
    entry: initial,
    read: () => store.entry,
    write: (entry: { etag: string | null; content: LegalContent }) => void (store.entry = entry),
  }
  return store
}

const json = (status: number, body: unknown, headers: Record<string, string> = {}) =>
  new Response(status === 304 ? null : JSON.stringify(body), { status, headers: { 'Content-Type': 'application/json', ...headers } })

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
    const stored = setup([], memoryStore({ etag: 'W/"1"', content: CONTENT }))
    expect(stored.loader.cached()).toEqual({ content: CONTENT, source: 'cache' })
  })

  it('fetches the public endpoint with no Authorization header and no credentials', async () => {
    const { loader, calls } = setup([json(200, CONTENT, { ETag: 'W/"abc"' })])
    await loader.refresh()
    expect(calls).toHaveLength(1)
    expect(calls[0]!.url).toBe('http://api.test/v1/legal')
    expect(calls[0]!.init.method).toBe('GET')
    const headers = calls[0]!.init.headers as Record<string, string>
    expect(Object.keys(headers).map((k) => k.toLowerCase())).not.toContain('authorization')
    expect(calls[0]!.init.credentials).toBe('omit')
  })

  it('stores the payload with its ETag, then revalidates with If-None-Match', async () => {
    const { loader, store } = setup([json(200, CONTENT, { ETag: 'W/"abc"' })])
    await expect(loader.refresh()).resolves.toEqual({ content: CONTENT, source: 'network' })
    expect(store.entry).toEqual({ etag: 'W/"abc"', content: CONTENT })

    const next = setup([json(304, null)], memoryStore(store.entry))
    await expect(next.loader.refresh()).resolves.toEqual({ content: CONTENT, source: 'cache' })
    expect((next.calls[0]!.init.headers as Record<string, string>)['If-None-Match']).toBe('W/"abc"')
  })

  it('sends no If-None-Match when nothing is stored', async () => {
    const { loader, calls } = setup([json(200, CONTENT)])
    await loader.refresh()
    expect(calls[0]!.init.headers as Record<string, string>).not.toHaveProperty('If-None-Match')
  })

  it('fetches at most once per app load', async () => {
    const { loader, fetchMock } = setup([json(200, CONTENT)])
    const [a, b] = await Promise.all([loader.refresh(), loader.refresh()])
    await loader.refresh()
    expect(fetchMock).toHaveBeenCalledTimes(1)
    expect(a).toEqual(b)
  })

  it('falls back to the stored copy on a network error or a bad status, and keeps it stored', async () => {
    const store = memoryStore({ etag: 'W/"1"', content: CONTENT })
    const offline = setup([new TypeError('Failed to fetch')], store)
    await expect(offline.loader.refresh()).resolves.toEqual({ content: CONTENT, source: 'cache' })
    expect(store.entry?.content).toEqual(CONTENT)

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

  it('a 304 with nothing stored still yields something to render', async () => {
    const { loader } = setup([json(304, null)])
    await expect(loader.refresh()).resolves.toEqual({ content: BUNDLED_LEGAL, source: 'bundle' })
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
    localLegalStore.write({ etag: 'W/"x"', content: CONTENT })
    expect(localLegalStore.read()).toEqual({ etag: 'W/"x"', content: CONTENT })
    expect(Object.keys(localStorage)).toEqual([LEGAL_KEY])

    localStorage.setItem(LEGAL_KEY, 'not json')
    expect(localLegalStore.read()).toBeNull()
    localStorage.setItem(LEGAL_KEY, JSON.stringify({ etag: 1, content: { app: 'x' } }))
    expect(localLegalStore.read()).toBeNull()
    localStorage.clear()
  })

  it('a missing ETag is stored as null, not as the string "null"', async () => {
    const { loader, store } = setup([json(200, CONTENT)])
    await loader.refresh()
    expect(store.entry?.etag).toBeNull()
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
