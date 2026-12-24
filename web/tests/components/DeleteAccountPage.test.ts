import { readFileSync } from 'node:fs'
import { describe, expect, it } from 'vitest'
import DeleteAccountPage from '~/pages/delete-account.vue'
import { BUNDLED_LEGAL } from '~/lib/legalBundle'
import { focused, glowing, openPage, words } from './page'

// The address of this page stands in Google Play's data safety form. It has to name Odyssey, show the
// steps, and say what goes and what stays for how long.
const open = () => openPage(DeleteAccountPage, { answers: { '/v1/legal': new Error('offline') } })
const source = (path: string) => readFileSync(`app/${path}`, 'utf8')

describe('the page about deleting an account', () => {
  it('names Odyssey, shows the steps in order, and has one thing to press', async () => {
    const page = await open()
    expect(page.view.findAll('h1').map(words)).toEqual(['Delete your Odyssey account'])
    expect(page.view.findAll('ol li')).toHaveLength(4)
    expect(glowing(page)).toEqual(['Open Odyssey'])
    expect(page.find('open-odyssey').attributes('href')).toBe('/')
    await focused('Delete your Odyssey account')
  })

  it('says what is deleted, what stays and for how long, and whom to write to', async () => {
    const text = (await open()).text()
    for (const part of ['What is deleted at once', 'What stays a little longer', 'Delete something and keep your account', '30 days']) expect(text).toContain(part)
    expect((await open()).view.findAll('a').map((a) => a.attributes('href'))).toContain(BUNDLED_LEGAL.contactUrl)
  })

  it('calls every button by the name it has', async () => {
    const text = (await open()).text()
    for (const [name, path] of [
      ['Delete my account', 'components/MenuSheet.vue'], ['Delete it', 'components/MenuSheet.vue'], ['Your account', 'components/MenuSheet.vue'],
      ['Clear my day', 'components/MenuSheet.vue'], ['Show me on the map', 'components/SharingSwitch.vue'],
      ['Leave the trip', 'components/TripPanel.vue'], ['End the trip for everyone', 'components/TripPanel.vue'],
    ] as const) {
      expect(text).toContain(name)
      expect(source(path)).toContain(name)
    }
  })

  it('is in the site map', () => {
    expect(readFileSync('public/sitemap.xml', 'utf8')).toContain('https://odyssey.eugenebednik.com/delete-account')
  })
})
