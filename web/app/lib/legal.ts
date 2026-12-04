import { BUNDLED_LEGAL } from './legalBundle'

// About / Legal text, held server-side so the web and iPhone apps cannot drift apart. It changes
// about never, so it is fetched at most once per load, kept with its ETag, and revalidated in the
// background — a 304 costs nothing and keeps the copyright year current on its own.

export interface LegalContent {
  app: string
  tagline: string
  authors: string[]
  year: number
  copyright: string
  about: string[]
  /** The contact form privacy requests go to; an https address, linked wherever the text names it. */
  contactUrl: string
  privacy: { summary: string[]; sections: { heading: string; body: string }[] }
  cookies: { summary: string[]; items: { name: string; kind: string; purpose: string; retention: string }[] }
  disclaimer: { heading: string; body: string }[]
  attributions: { name: string; detail: string }[]
}

export const LEGAL_KEY = 'odyssey.legal'

interface Cached {
  etag: string | null
  content: LegalContent
}

/** Storage can throw (private mode, blocked site data); the panel must work regardless. */
export interface LegalStore {
  read: () => Cached | null
  write: (entry: Cached) => void
}

export const localLegalStore: LegalStore = {
  read() {
    try {
      const raw = localStorage.getItem(LEGAL_KEY)
      const parsed = raw ? (JSON.parse(raw) as Partial<Cached>) : null
      return isLegalContent(parsed?.content) ? { etag: typeof parsed!.etag === 'string' ? parsed!.etag : null, content: parsed!.content! } : null
    } catch {
      return null
    }
  },
  write(entry) {
    try {
      localStorage.setItem(LEGAL_KEY, JSON.stringify(entry))
    } catch {
      // ignore
    }
  },
}

const strings = (value: unknown): boolean => Array.isArray(value) && value.every((item) => typeof item === 'string')

/** Anything from storage or the network is untrusted: only render a payload of the right shape. */
export function isLegalContent(value: unknown): value is LegalContent {
  const c = value as LegalContent | null
  return (
    !!c &&
    typeof c.app === 'string' &&
    typeof c.tagline === 'string' &&
    typeof c.copyright === 'string' &&
    typeof c.year === 'number' &&
    strings(c.about) &&
    // It becomes a link's href, so it has to be a plain https address and nothing else.
    typeof c.contactUrl === 'string' && /^https:\/\/[^\s"'<>]+$/.test(c.contactUrl) &&
    !!c.privacy && strings(c.privacy.summary) &&
    Array.isArray(c.privacy.sections) &&
    c.privacy.sections.every((x) => typeof x?.heading === 'string' && typeof x?.body === 'string') &&
    !!c.cookies && strings(c.cookies.summary) &&
    Array.isArray(c.cookies.items) &&
    c.cookies.items.every((i) => typeof i?.name === 'string' && typeof i?.kind === 'string'
      && typeof i?.purpose === 'string' && typeof i?.retention === 'string') &&
    strings(c.authors) &&
    Array.isArray(c.disclaimer) &&
    c.disclaimer.every((d) => typeof d?.heading === 'string' && typeof d?.body === 'string') &&
    Array.isArray(c.attributions) &&
    c.attributions.every((a) => typeof a?.name === 'string' && typeof a?.detail === 'string')
  )
}

export interface LegalLoad {
  /** What to render right now — never null, so the panel always opens. */
  content: LegalContent
  /** Where it came from. */
  source: 'network' | 'cache' | 'bundle'
}

export interface LegalLoaderOptions {
  baseUrl: string
  fetch?: typeof fetch
  store?: LegalStore
}

/**
 * Renders instantly from the stored copy (or the bundle), then revalidates in the background.
 * Public endpoint: no session token is ever attached.
 */
export function createLegalLoader(options: LegalLoaderOptions) {
  const baseUrl = options.baseUrl.replace(/\/+$/, '')
  const fetchImpl = options.fetch ?? ((...args: Parameters<typeof fetch>) => globalThis.fetch(...args))
  const store = options.store ?? localLegalStore
  let inFlight: Promise<LegalLoad> | null = null

  /** The copy to show immediately, without waiting for the network. */
  function cached(): LegalLoad {
    const entry = store.read()
    return entry ? { content: entry.content, source: 'cache' } : { content: BUNDLED_LEGAL, source: 'bundle' }
  }

  /** At most one request per app load; later calls reuse it. */
  function refresh(): Promise<LegalLoad> {
    inFlight ??= revalidate().catch(() => cached())
    return inFlight
  }

  async function revalidate(): Promise<LegalLoad> {
    const entry = store.read()
    const response = await fetchImpl(`${baseUrl}/v1/legal`, {
      method: 'GET',
      headers: { Accept: 'application/json', ...(entry?.etag ? { 'If-None-Match': entry.etag } : {}) },
      credentials: 'omit',
    })
    // 304: what we hold is still current.
    if (response.status === 304 && entry) return { content: entry.content, source: 'cache' }
    if (!response.ok) return cached()

    const payload: unknown = await response.json().catch(() => null)
    if (!isLegalContent(payload)) return cached()
    store.write({ etag: response.headers.get('ETag'), content: payload })
    return { content: payload, source: 'network' }
  }

  return { cached, refresh }
}

export type LegalLoader = ReturnType<typeof createLegalLoader>
