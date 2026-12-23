import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { DEAD_CLASS, EARLY_SCRIPT, KEPT_CLASS, takeOver } from '~/lib/early'

// The page as the server sends it, with the script in its head and nothing else running yet.
const PAGE = `
  <form><input name="q"><button type="submit" id="search">Search</button></form>
  <button type="button" id="museums"><span id="icon"></span>Museums</button>
  <a href="/privacy" id="privacy">Privacy</a>`

const root = document.documentElement
const el = (id: string) => document.getElementById(id)!
const field = () => document.querySelector<HTMLInputElement>('[name=q]')!
const run = () => new Function(EARLY_SCRIPT)()
const type = (words: string) => {
  field().value = words
  field().dispatchEvent(new Event('input', { bubbles: true }))
}
/** Whether the browser would still do what it does by itself. */
const press = (id: string) => el(id).dispatchEvent(new MouseEvent('click', { bubbles: true, cancelable: true }))
const keep = (day: unknown) => localStorage.setItem('odyssey.day', JSON.stringify(day))
const at = (path: string) => { window.location.href = `http://localhost:3000${path}` }

beforeEach(() => {
  at('/')
  document.body.innerHTML = PAGE
})
afterEach(() => {
  takeOver()
  root.className = ''
  document.head.innerHTML = ''
  localStorage.clear()
})

describe('before the code is there', () => {
  it('Enter does not send the words anywhere: they would be in the address', () => {
    run()
    const sent = new Event('submit', { bubbles: true, cancelable: true })
    document.querySelector('form')!.dispatchEvent(sent)
    expect(sent.defaultPrevented).toBe(true)
  })

  it('a pressed button looks pressed, and is pressed when it can do something', () => {
    const pressed = vi.fn()
    run()
    // Part of the app may be listening already: it must not hear one press twice.
    el('museums').addEventListener('click', pressed)
    expect(press('icon')).toBe(false)
    expect(el('museums').hasAttribute('data-early')).toBe(true)
    expect(pressed).not.toHaveBeenCalled()
    takeOver()
    expect(pressed).toHaveBeenCalledOnce()
    expect(el('museums').hasAttribute('data-early')).toBe(false)
  })

  it('only the last press counts, and typing takes it back', () => {
    const museums = vi.fn()
    const search = vi.fn()
    run()
    el('museums').addEventListener('click', museums)
    el('search').addEventListener('click', search)
    press('museums')
    press('search')
    expect(el('museums').hasAttribute('data-early')).toBe(false)
    type('a park')
    expect(el('search').hasAttribute('data-early')).toBe(false)
    takeOver()
    expect(museums).not.toHaveBeenCalled()
    expect(search).not.toHaveBeenCalled()
  })

  it('a button that is gone by then is not pressed', () => {
    const pressed = vi.fn()
    run()
    press('museums')
    el('museums').addEventListener('click', pressed)
    el('museums').remove()
    takeOver()
    expect(pressed).not.toHaveBeenCalled()
  })

  it('a link stays a link', () => {
    run()
    expect(press('privacy')).toBe(true)
  })

  it('afterwards it holds nothing back', () => {
    run()
    takeOver()
    expect(press('museums')).toBe(true)
    expect(el('museums').hasAttribute('data-early')).toBe(false)
  })
})

describe('a day this browser keeps', () => {
  it('covers the question until the app has taken over', () => {
    keep({ picks: [{ id: 'a' }] })
    run()
    expect(root.classList.contains(KEPT_CLASS)).toBe(true)
    takeOver()
    expect(root.classList.contains(KEPT_CLASS)).toBe(false)
  })

  it('has the code of the other steps fetched at once', () => {
    document.head.innerHTML = '<template data-nuxt-prefetch><link rel="prefetch" as="script" href="/_nuxt/a.js"><link rel="prefetch" as="style" href="/_nuxt/a.css"></template>'
    keep({ picks: [{ id: 'a' }] })
    run()
    document.dispatchEvent(new Event('readystatechange'))
    expect([...document.head.querySelectorAll('link')].map((link) => `${link.rel} ${link.getAttribute('href')}`))
      .toEqual(['modulepreload /_nuxt/a.js', 'preload /_nuxt/a.css'])
  })

  it.each([
    ['nothing kept', () => {}],
    ['a kept day without a place', () => keep({ picks: [] })],
    ['a note that it was forgotten', () => localStorage.setItem('odyssey.day', '0')],
    ['something unreadable', () => localStorage.setItem('odyssey.day', '{"picks":')],
    ['storage that is blocked', () => vi.spyOn(Storage.prototype, 'getItem').mockImplementation(() => { throw new Error('blocked') })],
  ])('shows the question with %s', (_, prepare) => {
    prepare()
    run()
    expect(root.className).toBe('')
    expect(window.__odyssey).toBeDefined()
  })

  it('does not cover another page', () => {
    keep({ picks: [{ id: 'a' }] })
    at('/privacy')
    run()
    expect(root.className).toBe('')
  })
})

describe('when the code does not come', () => {
  const failed = (src: string) => {
    const script = document.createElement('script')
    script.type = 'module'
    Object.defineProperty(script, 'src', { value: src })
    document.head.append(script)
    script.dispatchEvent(new Event('error'))
  }

  it('the page says so', () => {
    run()
    failed('http://localhost:3000/_nuxt/entry.js')
    expect(root.classList.contains(DEAD_CLASS)).toBe(true)
  })

  it("but not for somebody else's script", () => {
    run()
    failed('https://static.cloudflareinsights.com/beacon.js')
    expect(root.className).toBe('')
  })
})
