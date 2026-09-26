import { mount } from '@vue/test-utils'
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import GoogleSignInButton from '~/components/GoogleSignInButton.vue'

const CLIENT_ID = '123-abc.apps.googleusercontent.com'

describe('Sign in with Google', () => {
  let opened: { url: string, closed: boolean } | null

  beforeEach(() => {
    opened = null
    vi.stubGlobal('open', (url: string) => {
      opened = { url, closed: false }
      return { close: () => { if (opened) opened.closed = true } } as unknown as Window
    })
  })

  afterEach(() => vi.unstubAllGlobals())

  it('asks Google for an identity token, not an access token', async () => {
    const w = mount(GoogleSignInButton, { props: { clientId: CLIENT_ID } })

    await w.get('[data-test=sign-in-google]').trigger('click')

    const url = new URL(opened!.url)
    expect(url.origin + url.pathname).toBe('https://accounts.google.com/o/oauth2/v2/auth')
    expect(url.searchParams.get('response_type')).toBe('id_token')
    expect(url.searchParams.get('client_id')).toBe(CLIENT_ID)
    expect(url.searchParams.get('scope')).toBe('openid email profile')
    // Always ask which account: laptops get shared, and joining a trip as the wrong person is worse
    // than one extra tap.
    expect(url.searchParams.get('prompt')).toBe('select_account')
    expect(url.searchParams.get('nonce')).toMatch(/^[0-9a-f]{32}$/)
  })

  it('accepts a token that answers this attempt', async () => {
    const w = mount(GoogleSignInButton, { props: { clientId: CLIENT_ID } })
    await w.get('[data-test=sign-in-google]').trigger('click')
    const nonce = new URL(opened!.url).searchParams.get('nonce')

    window.dispatchEvent(new MessageEvent('message', {
      origin: window.location.origin,
      data: { source: 'odyssey-google-auth', idToken: 'token', nonce },
    }))
    await w.vm.$nextTick()

    expect(w.emitted('credential')?.[0]).toEqual(['token'])
  })

  // A token minted for another attempt, or replayed later, must not be accepted.
  it('drops a token whose nonce does not match', async () => {
    const w = mount(GoogleSignInButton, { props: { clientId: CLIENT_ID } })
    await w.get('[data-test=sign-in-google]').trigger('click')

    window.dispatchEvent(new MessageEvent('message', {
      origin: window.location.origin,
      data: { source: 'odyssey-google-auth', idToken: 'token', nonce: 'someone-elses' },
    }))
    await w.vm.$nextTick()

    expect(w.emitted('credential')).toBeUndefined()
    expect(w.emitted('failed')).toBeTruthy()
  })

  // Anything can postMessage at a window; only our own callback page is listened to.
  it('ignores messages from another origin', async () => {
    const w = mount(GoogleSignInButton, { props: { clientId: CLIENT_ID } })
    await w.get('[data-test=sign-in-google]').trigger('click')
    const nonce = new URL(opened!.url).searchParams.get('nonce')

    window.dispatchEvent(new MessageEvent('message', {
      origin: 'https://evil.example',
      data: { source: 'odyssey-google-auth', idToken: 'token', nonce },
    }))
    await w.vm.$nextTick()

    expect(w.emitted('credential')).toBeUndefined()
  })

  it('says so when the browser blocks the pop-up', async () => {
    vi.stubGlobal('open', () => null)
    const w = mount(GoogleSignInButton, { props: { clientId: CLIENT_ID } })

    await w.get('[data-test=sign-in-google]').trigger('click')

    expect(w.emitted('failed')?.[0]?.[0]).toContain('blocked')
  })
})
