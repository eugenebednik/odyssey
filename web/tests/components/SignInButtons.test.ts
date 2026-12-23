import { describe, expect, it, vi } from 'vitest'
import SignInButtons from '~/components/SignInButtons.vue'
import { openPage, type Page } from './page'

const buttons = (page: Page) => page.view.findAll('button').map((el) => el.text())
const at = (hostname: string) => vi.spyOn(window, 'location', 'get').mockReturnValue({ ...window.location, hostname } as Location)

describe('signing in', () => {
  it.each([['a phone', false], ['a computer', true]])('is with Apple, then Google, on %s, and with nothing else', async (_, wide) => {
    const page = await openPage(SignInButtons, { wide })
    expect(buttons(page)).toEqual(['Sign in with Apple', 'Sign in with Google'])
    expect(page.view.findAll('input')).toHaveLength(0)
  })

  it.each([['apple', "Signing in with Apple isn't set up on this site yet. Use Google instead."], ['google', "Signing in with Google isn't set up on this site yet. Use Apple instead."]])(
    'a site without an id for %s says so, and sends nothing', async (provider, words) => {
      const page = await openPage(SignInButtons)
      at('odyssey.example')
      await page.press(`sign-in-${provider}`)
      expect(page.find('sign-in-wrong').text()).toBe(words)
      expect(page.asked.map((a) => a.what)).not.toContain('POST /v1/auth/session')
      expect(page.asked.some((a) => a.what.includes('auth'))).toBe(false)
    },
  )
})
