import { flushPromises } from '@vue/test-utils'
import { createPinia, setActivePinia } from 'pinia'
import { afterEach, describe, expect, it, vi } from 'vitest'
import { createSSRApp, type App } from 'vue'
import { renderToString } from 'vue/server-renderer'
import PlannerScreen from '~/components/PlannerScreen.vue'
import TripScreen from '~/components/TripScreen.vue'
import { EARLY_SCRIPT, KEPT_CLASS } from '~/lib/early'
import { openPage, withList, type Page } from './page'

// The page as it comes from the server, used before its code is there, and then taken over by it.

let app: App | null = null
let place: HTMLElement
const warnings = vi.spyOn(console, 'warn')
const errors = vi.spyOn(console, 'error')
afterEach(() => {
  app?.unmount()
  app = null
  document.documentElement.className = ''
})

/** What the server sent is on screen; `arrive` is the moment the code is there. */
async function served(page: Page, component = PlannerScreen as typeof PlannerScreen | typeof TripScreen, props = {}) {
  const router = page.view.vm.$router
  page.view.unmount()
  const day = localStorage.getItem('odyssey.day')
  place = document.createElement('div')
  place.innerHTML = await renderToString(createSSRApp(component, props).use(createPinia()).use(router))
  document.body.append(place)
  expect(localStorage.getItem('odyssey.day')).toBe(day)
  new Function(EARLY_SCRIPT)()
  warnings.mockClear()
  errors.mockClear()
  return async () => {
    const pinia = createPinia()
    setActivePinia(pinia)
    app = createSSRApp(component, props).use(pinia).use(router)
    app.mount(place)
    for (let i = 0; i < 6; i++) {
      await flushPromises()
      await new Promise((resolve) => setTimeout(resolve))
      await vi.dynamicImportSettled()
    }
  }
}

const field = () => place.querySelector<HTMLInputElement>('[name=q]')!
const title = () => place.querySelector('h1')!.textContent
const type = (words: string) => {
  field().value = words
  field().dispatchEvent(new Event('input', { bubbles: true }))
}
/** Vue says so in the console when the page of the server is not the one it would have made. */
const calm = () => expect([...warnings.mock.calls, ...errors.mock.calls]).toEqual([])

describe('a first visit', () => {
  it('words typed before the code was there stay, in the same field', async () => {
    const arrive = await served(await openPage(PlannerScreen))
    const before = field()
    type('coffee and books')
    await arrive()
    expect(field()).toBe(before)
    expect(field().value).toBe('coffee and books')
    expect(title()).toBe('What do you feel like doing?')
    calm()
  })

  it('and they are looked for, when Search was pressed before the code was there', async () => {
    const arrive = await served(await openPage(PlannerScreen))
    type('coffee and books')
    place.querySelector<HTMLElement>('[data-test="search"]')!.click()
    expect(title()).toBe('What do you feel like doing?')
    await arrive()
    expect(title()).toBe('Where should I look?')
    expect(place.textContent).toContain('I\'ll look for "coffee and books" around there.')
    calm()
  })

  it('a tapped idea counts, once', async () => {
    const arrive = await served(await openPage(PlannerScreen))
    place.querySelectorAll<HTMLElement>('[data-test="idea"]')[2]!.click()
    await arrive()
    expect(place.textContent).toContain('I\'ll look for "A bike ride" around there.')
    calm()
  })
})

describe('a visitor with a kept day', () => {
  it('never sees the question: it is covered until the day is there', async () => {
    const page = await withList(await openPage(PlannerScreen))
    await page.press('add', 0)
    await page.press('add', 1)
    await vi.waitFor(() => expect(JSON.parse(localStorage.getItem('odyssey.day')!).picks).toHaveLength(2))
    const arrive = await served(page)
    const { classList } = document.documentElement
    expect(classList.contains(KEPT_CLASS)).toBe(true)
    // What could be seen: every heading that stood there while nothing covered it.
    const seen: (string | null)[] = []
    const look = () => { if (!classList.contains(KEPT_CLASS)) seen.push(title()) }
    const remove = classList.remove.bind(classList)
    vi.spyOn(classList, 'remove').mockImplementation((...names) => { remove(...names); look() })
    const observer = new MutationObserver(look)
    observer.observe(place, { childList: true, subtree: true, characterData: true })
    await arrive()
    observer.disconnect()
    expect(classList.contains(KEPT_CLASS)).toBe(false)
    expect(seen.length).toBeGreaterThan(0)
    expect(seen).not.toContain('What do you feel like doing?')
    calm()
  })
})

it('a trip says that it is being opened, and then opens', async () => {
  const arrive = await served(await openPage(PlannerScreen), TripScreen, { code: 'ABCDEFGH' })
  expect(title()).toBe('Opening the trip')
  await arrive()
  expect(title()).not.toBe('Opening the trip')
  calm()
})
