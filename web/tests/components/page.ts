import { enableAutoUnmount, flushPromises, mount, type VueWrapper } from '@vue/test-utils'
import { createPinia, disposePinia, setActivePinia, type Pinia } from 'pinia'
import { afterEach, expect, vi } from 'vitest'
import { nextTick, type Component } from 'vue'
import { createRouter, createWebHistory } from 'vue-router'
import { usePlannerStore } from '~/stores/planner'
import { useTripStore } from '~/stores/trip'
import type { PlanRequest, Venue } from '~/types/api'
import { ANA, answerPlan, makeContext, makeResponse, MUSEUMS, NOW, SOHO } from '../fixtures'

// A page as a visitor has it: the real stores, the real components and a browser that is told what
// to say. Only the network and the device are played, with answers of the shape the server sends.

export interface PageOptions {
  /** The website's id at Apple. Without one there is a stand-in for Apple. */
  appleServicesId?: string
  /** 700 px and more: the column beside the map. */
  wide?: boolean
  touch?: boolean
  permission?: PermissionState
  /** What the API answers, by path; everything else gets the usual answer. An Error is a dead line. */
  answers?: Record<string, unknown>
  /** What an earlier visit left in the browser. */
  stored?: Record<string, string>
}

type Answer = unknown | ((body: never) => unknown)
export interface Page {
  view: VueWrapper
  planner: ReturnType<typeof usePlannerStore>
  trips: ReturnType<typeof useTripStore>
  /** What was asked of the API: "POST /v1/venues/search". */
  asked: { what: string; body: unknown }[]
  answers: Record<string, Answer>
  /** The device tells where it is, or that it cannot. */
  device: { found: () => void; failed: (code: number) => void; allow: (state: PermissionState) => void }
  settle: () => Promise<void>
  /** The Back button of the browser. False: it leaves Odyssey. */
  back: () => Promise<boolean>
  find: (test: string) => ReturnType<VueWrapper['find']>
  press: (test: string, index?: number) => Promise<void>
  /** The words on screen, without the ones under an open sheet. */
  text: () => string
}

export const failure = (status: number, code: string, headers: Record<string, string> = {}) =>
  new Response(JSON.stringify({ error: { code, message: code } }), { status, headers: { 'Content-Type': 'application/json', ...headers } })
/** An answer that never comes, for what a page shows meanwhile. */
export const NEVER = new Promise<never>(() => {})

/** happy-dom keeps no history of its own. This one goes back and forward, and says so as a browser does. */
class FakeHistory {
  entries: { state: unknown; url: string }[] = [{ state: null, url: '/' }]
  at = 0
  scrollRestoration = 'auto'
  get length() { return this.entries.length }
  get state() { return this.entries[this.at]!.state }
  pushState(state: unknown, _: string, url?: string) {
    this.entries.splice(this.at + 1, Infinity, { state: structuredClone(state), url: url ?? this.entries[this.at]!.url })
    this.at++
    this.show()
  }
  replaceState(state: unknown, _: string, url?: string) {
    this.entries[this.at] = { state: structuredClone(state), url: url ?? this.entries[this.at]!.url }
    this.show()
  }
  go(steps: number) {
    const to = this.at + steps
    if (steps === 0 || !this.entries[to]) return
    setTimeout(() => {
      this.at = to
      this.show()
      window.dispatchEvent(new PopStateEvent('popstate', { state: this.state }))
    })
  }
  back() { this.go(-1) }
  forward() { this.go(1) }
  private show() { window.location.href = new URL(this.entries[this.at]!.url, 'http://localhost:3000').href }
}

// A page listens to the window for as long as it is open, which in a browser is until the tab goes.
// Here one page follows another, and an old one must not answer the Back button of the next.
const listening: Parameters<typeof window.removeEventListener>[] = []
const listen = window.addEventListener.bind(window)

let visits = 0
/** A person takes a moment before the next press; the button at the bottom counts on that. */
let ahead = 0
const clock = performance.now.bind(performance)
let pinia: Pinia | null = null
enableAutoUnmount(afterEach)
afterEach(() => {
  if (pinia) disposePinia(pinia)
  pinia = null
  setActivePinia(undefined)
  for (const [type, listener, options] of listening.splice(0)) window.removeEventListener(type, listener, options)
  vi.unstubAllGlobals()
  vi.unstubAllEnvs()
  vi.useRealTimers()
  localStorage.clear()
  document.body.innerHTML = ''
})

function usual(path: string, body: unknown): unknown {
  switch (path) {
    case '/v1/session': return { token: 'anonymous', tokenType: 'Bearer', expiresAt: '2099-01-01T00:00:00Z', signInProviders: ['apple', 'google'] }
    case '/v1/me': return { account: ANA }
    case '/v1/trips': return { trips: [] }
    case '/v1/locations/reverse': return { location: SOHO }
    case '/v1/locations/search': return { results: [SOHO] }
    case '/v1/context': return makeContext()
    case '/v1/venues/search': return makeResponse(MUSEUMS)
    case '/v1/travel-times': return { mode: 'walk', source: 'estimate', results: [] }
    case '/v1/plans': return answerPlan(body as PlanRequest)
    default: return {}
  }
}

/** Opens a page. It is Wednesday, 12:40 PM, in New York and on the visitor's own clock. */
export async function openPage(component: Component, options: PageOptions = {}, props: Record<string, unknown> = {}): Promise<Page> {
  const { wide = false, touch = !wide, permission = 'prompt' } = options
  for (const [key, value] of Object.entries(options.stored ?? {})) localStorage.setItem(key, value)
  vi.stubEnv('TZ', 'America/New_York')
  vi.useFakeTimers({ now: NOW, toFake: ['Date'] })
  const apiBase = `http://api-${++visits}.test`
  vi.stubGlobal('useRuntimeConfig', () => ({ public: { apiBase, googleMapsKey: '', googleMapsMapId: '', googleClientId: '', appleServicesId: options.appleServicesId ?? '' } }))
  vi.stubGlobal('useHead', () => {})
  vi.spyOn(performance, 'now').mockImplementation(() => clock() + ahead)
  vi.stubGlobal('matchMedia', (query: string) => ({
    matches: query.includes('pointer: coarse') ? touch : query.includes('hover: hover') ? !touch : query.includes('max-height') || query.includes('reduced-motion') ? false : query.includes('min-width: 700px') && wide,
    addEventListener() {}, removeEventListener() {},
  }))

  const answers: Page['answers'] = { ...options.answers }
  const asked: Page['asked'] = []
  vi.stubGlobal('fetch', vi.fn(async (url: string, init?: RequestInit) => {
    // An earlier page is still asking: these answers are not for that one.
    if (!String(url).startsWith(apiBase)) return NEVER
    const path = String(url).replace(apiBase, '')
    const body = init?.body ? JSON.parse(String(init.body)) as unknown : null
    asked.push({ what: `${init?.method ?? 'GET'} ${path}`, body })
    const known = path in answers ? answers[path] : usual(path, body)
    const answer = await (typeof known === 'function' ? (known as (body: unknown) => unknown)(body) : known)
    if (answer instanceof Error) throw answer
    return answer instanceof Response ? answer.clone() : new Response(JSON.stringify(answer), { status: 200, headers: { 'Content-Type': 'application/json' } })
  }))

  const status = Object.assign(new EventTarget(), { state: permission })
  type Listener = { ok: PositionCallback; no: PositionErrorCallback }
  let waiting: Listener | null = null
  let watching: Listener | null = null
  vi.stubGlobal('navigator', {
    language: 'en-US', userAgent: 'test',
    permissions: { query: async () => status },
    geolocation: {
      getCurrentPosition: (ok: PositionCallback, no: PositionErrorCallback) => void (waiting = { ok, no }),
      watchPosition: (ok: PositionCallback, no: PositionErrorCallback) => { watching = { ok, no }; return 1 },
      clearWatch: () => void (watching = null),
    },
  })

  vi.spyOn(window, 'addEventListener').mockImplementation((...args: unknown[]) => {
    listening.push(args as (typeof listening)[number])
    listen(...(args as Parameters<typeof listen>))
  })
  const history = new FakeHistory()
  vi.spyOn(window, 'history', 'get').mockReturnValue(history as unknown as History)
  vi.stubGlobal('history', history)
  const router = createRouter({ history: createWebHistory(), routes: [{ path: '/:all(.*)*', component: { render: () => null } }] })
  // Of a page opened before in the same test, nothing goes on listening or asking.
  if (pinia) disposePinia(pinia)
  pinia = createPinia()
  setActivePinia(pinia)
  const view = mount(component, { attachTo: document.body, props, global: { plugins: [pinia, router] } })
  // The code of the steps is fetched when it is wanted, so it takes a few rounds until all is there.
  const settle = async () => {
    for (let i = 0; i < 4; i++) {
      await flushPromises()
      await new Promise((resolve) => setTimeout(resolve))
      await vi.dynamicImportSettled()
    }
    await nextTick()
  }
  const find = (test: string) => view.find(`[data-test="${test}"]`)
  await settle()
  return {
    view, asked, answers, settle, find,
    back: async () => {
      if (history.at === 0) return false
      history.back()
      await settle()
      return true
    },
    planner: usePlannerStore(),
    trips: useTripStore(),
    device: {
      found: () => { for (const it of [waiting, watching]) it?.ok({ coords: { latitude: SOHO.lat, longitude: SOHO.lng, accuracy: 10 } } as GeolocationPosition) },
      failed: (code) => { for (const it of [waiting, watching]) it?.no({ code } as GeolocationPositionError) },
      allow: (state) => {
        status.state = state
        status.dispatchEvent(new Event('change'))
      },
    },
    press: async (test, index = 0) => {
      const button = view.findAll(`[data-test="${test}"]`)[index]
      if (!button) throw new Error(`Nothing to press: ${test} ${index}`)
      ahead += 1_000
      await button.trigger('click')
      await settle()
    },
    text: () => {
      const seen = view.element.parentElement!.cloneNode(true) as HTMLElement
      for (const hidden of seen.querySelectorAll('[inert], .ody-map')) hidden.remove()
      return (seen.textContent ?? '').replace(/\s+/g, ' ').trim()
    },
  }
}

/** Types words and looks for them. */
export async function say(page: Page, words: string): Promise<void> {
  await page.find('words').setValue(words)
  await page.view.find('form.ody-ask').trigger('submit')
  await page.settle()
}

/** A page with a place, and a list to pick from. */
export async function withList(page: Page, venues: Venue[] = MUSEUMS): Promise<Page> {
  page.answers['/v1/venues/search'] = makeResponse(venues)
  page.planner.setPlace(SOHO)
  await page.settle()
  await say(page, 'museums')
  // As a person would: not before the list is there and has the focus.
  await focused(page.view.get('h1').text())
  return page
}

/** The text of something, with single spaces. */
export const words = (el: { text: () => string }) => el.text().replace(/\s+/g, ' ').trim()

/** Everything that glows and can be pressed. */
export const glowing = (page: Page) => page.view.findAll('.glow').filter((el) => !el.element.closest('[inert]')).map(words)

/** What has the focus, by its `data-test` or else its text. The frame looks for a new step every 50 ms while its code is on its way. */
export async function focused(expected: string): Promise<void> {
  const name = () => {
    const el = document.activeElement
    return el === document.body || !el ? 'nothing' : el.getAttribute('data-test') ?? el.textContent!.replace(/\s+/g, ' ').trim()
  }
  for (let i = 0; i < 40 && name() !== expected; i++) await new Promise((resolve) => setTimeout(resolve, 10))
  expect(name()).toBe(expected)
}
