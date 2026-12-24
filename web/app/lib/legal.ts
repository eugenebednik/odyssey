import { BUNDLED_LEGAL } from './legalBundle'

// About / Legal text, held server-side so the website and the apps cannot drift apart. It is fetched at
// most once per load, in the background, and kept for the next visit. The website ships with a copy of
// its own, and it and its privacy text belong together: a copy that is older than that one, kept by an
// earlier visit or by a cache on the way, tells people something that is no longer true. It is not used.

export interface LegalContent {
  /** The date the texts were last changed: which of two copies is the newer one. */
  updated: string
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

/** Storage can throw (private mode, blocked site data); the pages must work regardless. */
export interface LegalStore {
  read: () => LegalContent | null
  write: (content: LegalContent) => void
}

export const localLegalStore: LegalStore = {
  read() {
    try {
      const parsed = JSON.parse(localStorage.getItem(LEGAL_KEY) ?? 'null') as { content?: unknown } | null
      return isLegalContent(parsed?.content) ? parsed.content : null
    } catch {
      return null
    }
  },
  write(content) {
    try {
      localStorage.setItem(LEGAL_KEY, JSON.stringify({ content }))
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
    typeof c.updated === 'string' && /^\d{4}-\d{2}-\d{2}$/.test(c.updated) &&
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

/** Not one from before the texts this website came with. Up to December 2026 they carried no date at all. */
const isCurrent = (content: LegalContent): boolean => content.updated >= BUNDLED_LEGAL.updated

/**
 * Renders instantly from the stored copy (or the bundle), then looks for a newer one in the background.
 * Public endpoint: no session token is ever attached.
 */
export function createLegalLoader(options: LegalLoaderOptions) {
  const baseUrl = options.baseUrl.replace(/\/+$/, '')
  const fetchImpl = options.fetch ?? ((...args: Parameters<typeof fetch>) => globalThis.fetch(...args))
  const store = options.store ?? localLegalStore
  let inFlight: Promise<LegalLoad> | null = null

  /** The copy to show immediately, without waiting for the network. */
  function cached(): LegalLoad {
    const kept = store.read()
    return kept && isCurrent(kept) ? { content: kept, source: 'cache' } : { content: BUNDLED_LEGAL, source: 'bundle' }
  }

  /** At most one request per app load; later calls reuse it. */
  function refresh(): Promise<LegalLoad> {
    inFlight ??= revalidate().catch(() => cached())
    return inFlight
  }

  async function revalidate(): Promise<LegalLoad> {
    const response = await fetchImpl(`${baseUrl}/v1/legal`, {
      method: 'GET',
      headers: { Accept: 'application/json' },
      credentials: 'omit',
      // The browser asks whether its own copy is still the right one, and answers 304 for us.
      cache: 'no-cache',
    })
    if (!response.ok) return cached()

    const payload: unknown = await response.json().catch(() => null)
    if (!isLegalContent(payload) || !isCurrent(payload)) return cached()
    store.write(payload)
    return { content: payload, source: 'network' }
  }

  return { cached, refresh }
}
