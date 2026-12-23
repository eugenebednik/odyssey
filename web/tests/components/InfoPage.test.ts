import { describe, expect, it } from 'vitest'
import ErrorPage from '~/error.vue'
import InfoPage from '~/components/InfoPage.vue'
import { BUNDLED_LEGAL } from '~/lib/legalBundle'
import { focused, glowing, openPage, words } from './page'

// Without an answer from the API the pages show the copy that came with the site.
const open = (page: string) => openPage(InfoPage, { answers: { '/v1/legal': new Error('offline') } }, { page })

describe('the four pages about Odyssey', () => {
  it.each([
    ['about', 'How it works', []],
    ['privacy', 'Privacy', ['In short', ...BUNDLED_LEGAL.privacy.sections.map((s) => s.heading), 'Data and services']],
    ['cookies', 'Cookies', ['In short', 'What is kept, and for how long']],
    ['terms', 'Terms', [...BUNDLED_LEGAL.disclaimer.map((s) => s.heading), 'Data and services']],
  ])('%s: one title, its own headings as a table of contents, and the way back', async (name, title, headings) => {
    const page = await open(name)
    expect(page.view.findAll('h1').map(words)).toEqual([title])
    expect(page.view.findAll('h2').map(words)).toEqual(headings)
    expect(page.view.findAll('[data-test=contents] a').map(words)).toEqual(headings)
    for (const link of page.view.findAll('[data-test=contents] a')) expect(page.view.find(link.attributes('href')!).element.tagName).toBe('H2')
    expect(words(page.find('info-back'))).toBe('Back to Odyssey')
    await focused(title)
    await page.press('info-back')
    expect(window.location.pathname).toBe('/')
  })

  it('goes to a part without a new step in the history, and the focus goes along', async () => {
    const page = await open('privacy')
    const before = window.history.length
    await page.view.findAll('[data-test=contents] a')[3]!.trigger('click')
    await focused(BUNDLED_LEGAL.privacy.sections[2]!.heading)
    expect(window.history.length).toBe(before)
  })

  it('names every thing that is kept, with its reason and for how long', async () => {
    const page = await open('cookies')
    expect(page.view.findAll('.ody-info-items h3').map(words)).toEqual(BUNDLED_LEGAL.cookies.items.map((item) => item.name))
    for (const item of BUNDLED_LEGAL.cookies.items) expect(page.text()).toContain(item.retention)
  })

  it('makes a link of the address to write to, and of nothing else', async () => {
    const page = await open('privacy')
    const links = page.view.findAll('section a').map((a) => a.attributes('href'))
    expect(links.length).toBeGreaterThan(0)
    expect(new Set(links)).toEqual(new Set([BUNDLED_LEGAL.contactUrl]))
  })

  it('shows what the API says once it has come, as text', async () => {
    const page = await openPage(InfoPage, { answers: { '/v1/legal': { ...BUNDLED_LEGAL, about: ['<b>New</b> words.'] } } }, { page: 'about' })
    expect(page.view.findAll('section p').map(words)).toEqual(['<b>New</b> words.'])
  })
})

describe('an address that leads nowhere', () => {
  it('says so, and leads to the first page', async () => {
    const page = await openPage(ErrorPage, {}, { error: { statusCode: 404 } })
    expect(words(page.find('lost'))).toBe("OdysseyThis page doesn't existThe address may be mistyped.Plan a day")
    expect(glowing(page)).toEqual(['Plan a day'])
    expect(page.view.get('.glow').attributes('href')).toBe('/')
  })

  it('is not what a page is called that broke', async () => {
    const page = await openPage(ErrorPage, {}, { error: { statusCode: 500 } })
    expect(words(page.view.get('h1'))).toBe('Something went wrong on our side')
    expect(glowing(page)).toEqual(['Load it again'])
  })
})
