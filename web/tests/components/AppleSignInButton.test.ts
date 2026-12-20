import { flushPromises, mount } from '@vue/test-utils'
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import AppleSignInButton from '~/components/AppleSignInButton.vue'

const SERVICES_ID = 'com.eugenebednik.odyssey.web'

/** An identity token shaped like Apple's: header.payload.signature, with the nonce as a claim. */
function idTokenWithNonce(nonce: string): string {
  const payload = btoa(JSON.stringify({ sub: '001234.abcd', nonce }))
    .replace(/\+/g, '-').replace(/\//g, '_').replace(/=+$/, '')
  return `header.${payload}.signature`
}

describe('Sign in with Apple', () => {
  let config: Record<string, unknown> | null
  let answer: (cfg: Record<string, unknown>) => Promise<unknown>

  beforeEach(() => {
    config = null
    answer = (cfg) => Promise.resolve({
      authorization: { id_token: idTokenWithNonce(cfg.nonce as string), state: cfg.state },
      user: { name: { firstName: 'Roman', lastName: 'Ivanov' } },
    })
    // Apple's script is already on the page: the button must not wait for a network load.
    vi.stubGlobal('AppleID', {
      auth: {
        init: (cfg: Record<string, unknown>) => { config = cfg },
        signIn: () => answer(config!),
      },
    })
  })

  afterEach(() => vi.unstubAllGlobals())

  const mounted = async () => {
    const w = mount(AppleSignInButton, { props: { servicesId: SERVICES_ID } })
    await flushPromises()
    return w
  }

  it('asks Apple, in a popup, for the name and email under our Services ID', async () => {
    const w = await mounted()

    await w.get('[data-test=sign-in-apple]').trigger('click')
    await flushPromises()

    expect(config).toMatchObject({ clientId: SERVICES_ID, scope: 'name email', usePopup: true })
    expect(config!.redirectURI).toBe(`${window.location.origin}/`)
  })

  it('hands on the token and the name Apple sends the first time', async () => {
    const w = await mounted()

    await w.get('[data-test=sign-in-apple]').trigger('click')
    await flushPromises()

    const [idToken, name] = w.emitted('credential')![0] as [string, string | undefined]
    expect(idToken.split('.')).toHaveLength(3)
    expect(name).toBe('Roman Ivanov')
  })

  it('sends no name when Apple sends none, as on every sign-in after the first', async () => {
    answer = (cfg) => Promise.resolve({ authorization: { id_token: idTokenWithNonce(cfg.nonce as string), state: cfg.state } })
    const w = await mounted()

    await w.get('[data-test=sign-in-apple]').trigger('click')
    await flushPromises()

    expect(w.emitted('credential')![0]).toEqual([expect.any(String), undefined])
  })

  it('refuses a token that answers a different attempt', async () => {
    answer = (cfg) => Promise.resolve({ authorization: { id_token: idTokenWithNonce('someone-else'), state: cfg.state } })
    const w = await mounted()

    await w.get('[data-test=sign-in-apple]').trigger('click')
    await flushPromises()

    expect(w.emitted('credential')).toBeUndefined()
    expect(w.emitted('failed')![0]![0]).toMatch(/different attempt/)
  })

  it('says nothing when the person closes Apple’s window', async () => {
    answer = () => Promise.reject({ error: 'popup_closed_by_user' })
    const w = await mounted()

    await w.get('[data-test=sign-in-apple]').trigger('click')
    await flushPromises()

    expect(w.emitted('failed')).toBeUndefined()
    expect(w.emitted('credential')).toBeUndefined()
  })

  it('says what to do when the browser blocks the popup', async () => {
    answer = () => Promise.reject({ error: 'popup_blocked_by_browser' })
    const w = await mounted()

    await w.get('[data-test=sign-in-apple]').trigger('click')
    await flushPromises()

    expect(w.emitted('failed')![0]![0]).toMatch(/Allow pop-ups/)
  })

  it('uses Apple’s wording and logo', async () => {
    const w = await mounted()

    expect(w.get('[data-test=sign-in-apple]').text()).toBe('Sign in with Apple')
    expect(w.find('svg').exists()).toBe(true)
  })
})
