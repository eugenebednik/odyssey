import { mount } from '@vue/test-utils'
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import GoogleSignInButton from '~/components/GoogleSignInButton.vue'

const CLIENT_ID = '123-abc.apps.googleusercontent.com'

/**
 * An identity token shaped like Google's: header.payload.signature, with the nonce as a claim.
 * The nonce is NOT echoed in the fragment — assuming it was is exactly the bug these tests
 * failed to catch, because they asserted the assumption rather than the shape Google returns.
 */
function idTokenWithNonce(nonce: string): string {
  const payload = btoa(JSON.stringify({ sub: '1', email: 'a@b.c', nonce }))
    .replace(/\+/g, '-').replace(/\//g, '_').replace(/=+$/, '')
  return `header.${payload}.signature`
}

describe('Sign in with Google', () => {
  let opened: { url: string, closed: boolean } | null

  beforeEach(() => {
    opened = null
    vi.stubGlobal('open', (url: string) => {
      opened = { url, closed: false }
      const record = opened
      return {
        close: () => { record.closed = true },
        get closed() { return record.closed },
      } as unknown as Window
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
    // Both: state is echoed back to match the window, nonce rides inside the token.
    expect(url.searchParams.get('state')).toMatch(/^[0-9a-f]{32}$/)
    expect(url.searchParams.get('nonce')).toMatch(/^[0-9a-f]{32}$/)
    expect(url.searchParams.get('state')).not.toBe(url.searchParams.get('nonce'))
  })

  // Closing Google's window sends nothing back. The button used to stay on "Waiting for Google…"
  // until a reload.
  it('is pressable again once the person is back and the Google window is gone', async () => {
    vi.useFakeTimers()
    try {
      const w = mount(GoogleSignInButton, { props: { clientId: CLIENT_ID } })
      await w.get('[data-test=sign-in-google]').trigger('click')
      expect(w.get('[data-test=sign-in-google]').text()).toBe('Waiting for Google…')

      opened!.closed = true
      window.dispatchEvent(new Event('focus'))
      await vi.advanceTimersByTimeAsync(1500)

      expect(w.get('[data-test=sign-in-google]').text()).toBe('Sign in with Google')
      expect(w.get('[data-test=sign-in-google]').attributes('disabled')).toBeUndefined()
      // Not an error: closing the window was the person's choice.
      expect(w.emitted('failed')).toBeUndefined()
    } finally {
      vi.useRealTimers()
    }
  })

  it('stays waiting while the Google window is still open behind this one', async () => {
    vi.useFakeTimers()
    try {
      const w = mount(GoogleSignInButton, { props: { clientId: CLIENT_ID } })
      await w.get('[data-test=sign-in-google]').trigger('click')
      window.dispatchEvent(new Event('focus'))
      await vi.advanceTimersByTimeAsync(1500)
      expect(w.get('[data-test=sign-in-google]').text()).toBe('Waiting for Google…')
    } finally {
      vi.useRealTimers()
    }
  })

  it('accepts a token that answers this attempt', async () => {
    const w = mount(GoogleSignInButton, { props: { clientId: CLIENT_ID } })
    await w.get('[data-test=sign-in-google]').trigger('click')
    const params = new URL(opened!.url).searchParams
    const token = idTokenWithNonce(params.get('nonce')!)

    window.dispatchEvent(new MessageEvent('message', {
      origin: window.location.origin,
      data: { source: 'odyssey-google-auth', idToken: token, state: params.get('state') },
    }))
    await w.vm.$nextTick()

    expect(w.emitted('credential')?.[0]).toEqual([token])
  })

  // Right window, wrong token: a replay carrying somebody else's nonce claim.
  it('drops a token whose nonce claim is not ours, even with the right state', async () => {
    const w = mount(GoogleSignInButton, { props: { clientId: CLIENT_ID } })
    await w.get('[data-test=sign-in-google]').trigger('click')
    const state = new URL(opened!.url).searchParams.get('state')

    window.dispatchEvent(new MessageEvent('message', {
      origin: window.location.origin,
      data: { source: 'odyssey-google-auth', idToken: idTokenWithNonce('someone-elses'), state },
    }))
    await w.vm.$nextTick()

    expect(w.emitted('credential')).toBeUndefined()
    expect(w.emitted('failed')?.[0]?.[0]).toContain('different attempt')
  })

  // An unreadable token and a mismatched one are different faults and must say so — one vague
  // sentence for both made a stale-cache problem look like a security check working correctly.
  it('distinguishes a token it cannot read from one that answers another attempt', async () => {
    const w = mount(GoogleSignInButton, { props: { clientId: CLIENT_ID } })
    await w.get('[data-test=sign-in-google]').trigger('click')
    const state = new URL(opened!.url).searchParams.get('state')

    window.dispatchEvent(new MessageEvent('message', {
      origin: window.location.origin,
      data: { source: 'odyssey-google-auth', idToken: 'not-a-jwt', state },
    }))
    await w.vm.$nextTick()

    expect(w.emitted('failed')?.[0]?.[0]).toContain('could not be read')
  })

  // A reply belonging to a different attempt is simply not ours to act on.
  it('ignores a reply whose state belongs to another attempt', async () => {
    const w = mount(GoogleSignInButton, { props: { clientId: CLIENT_ID } })
    await w.get('[data-test=sign-in-google]').trigger('click')
    const nonce = new URL(opened!.url).searchParams.get('nonce')!

    window.dispatchEvent(new MessageEvent('message', {
      origin: window.location.origin,
      data: { source: 'odyssey-google-auth', idToken: idTokenWithNonce(nonce), state: 'another-window' },
    }))
    await w.vm.$nextTick()

    expect(w.emitted('credential')).toBeUndefined()
    expect(w.emitted('failed')).toBeUndefined()
  })

  // Anything can postMessage at a window; only our own callback page is listened to.
  it('ignores messages from another origin', async () => {
    const w = mount(GoogleSignInButton, { props: { clientId: CLIENT_ID } })
    await w.get('[data-test=sign-in-google]').trigger('click')
    const params = new URL(opened!.url).searchParams

    window.dispatchEvent(new MessageEvent('message', {
      origin: 'https://evil.example',
      data: { source: 'odyssey-google-auth', idToken: idTokenWithNonce(params.get('nonce')!), state: params.get('state') },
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
