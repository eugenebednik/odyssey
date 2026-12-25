// Apple's own popup, for signing in and for deleting an account that came from there. Its script hands
// the result straight back to this window, so there is no callback page of ours in between.

const SDK_URL = 'https://appleid.cdn-apple.com/appleauth/static/jsapi/appleid/1/en_US/appleid.auth.js'

interface AppleSignInResponse {
  authorization?: { code?: string, id_token?: string, state?: string }
  user?: { name?: { firstName?: string, lastName?: string } }
}
interface AppleIdGlobal {
  auth: {
    init: (config: Record<string, unknown>) => void
    signIn: () => Promise<AppleSignInResponse>
  }
}
declare global {
  interface Window { AppleID?: AppleIdGlobal }
}

function randomToken(): string {
  const bytes = new Uint8Array(16)
  crypto.getRandomValues(bytes)
  return [...bytes].map((b) => b.toString(16).padStart(2, '0')).join('')
}

/** The `nonce` claim, read without verifying anything — see GoogleSignInButton for why that is safe. */
function nonceClaim(idToken: string): string | null {
  try {
    const payload = idToken.split('.')[1]
    if (!payload) return null
    const json = atob(payload.replace(/-/g, '+').replace(/_/g, '/'))
    return (JSON.parse(json) as { nonce?: string }).nonce ?? null
  } catch {
    return null
  }
}

/** Apple sends the name once, on the very first authorisation, and never inside the token. */
function fullName(response: AppleSignInResponse): string | undefined {
  const name = [response.user?.name?.firstName, response.user?.name?.lastName]
    .filter((part) => part && part.trim()).join(' ').trim()
  return name || undefined
}

/** The popup has to open inside the click itself, so this comes long before it. */
export function loadApple(): Promise<void> {
  if (window.AppleID) return Promise.resolve()
  return new Promise((resolve, reject) => {
    const existing = document.querySelector<HTMLScriptElement>(`script[src="${SDK_URL}"]`)
    const script = existing ?? document.createElement('script')
    script.addEventListener('load', () => resolve(), { once: true })
    script.addEventListener('error', () => reject(new Error('load failed')), { once: true })
    if (!existing) {
      script.src = SDK_URL
      script.async = true
      document.head.appendChild(script)
    }
  })
}

export interface AppleAnswer {
  idToken: string
  /** Good once and for five minutes: the API ends the sign-in at Apple with it. */
  code: string | null
  name: string | undefined
}

/** Null = Apple's window was closed, which is a choice and not a fault. An error says what to do, in words for the person. */
export async function askApple(servicesId: string): Promise<AppleAnswer | null> {
  const apple = window.AppleID
  if (!apple) throw new Error('Could not sign in with Apple. Try again.')
  const state = randomToken()
  const nonce = randomToken()
  // Initialised every time, so each attempt carries its own state and nonce.
  apple.auth.init({
    clientId: servicesId,
    scope: 'name email',
    // Must be one of the Services ID's return URLs; with a popup Apple never navigates there.
    redirectURI: `${window.location.origin}/`,
    state,
    nonce,
    usePopup: true,
  })

  let response: AppleSignInResponse
  try {
    response = await apple.auth.signIn()
  } catch (error) {
    const code = (error as { error?: string } | null)?.error
    if (code === 'popup_closed_by_user' || code === 'user_cancelled_authorize') return null
    throw new Error(code === 'popup_blocked_by_browser'
      ? 'Your browser blocked the Apple sign-in window. Allow pop-ups for this site and try again.'
      : 'Could not sign in with Apple. Try again.')
  }
  const idToken = response.authorization?.id_token
  if (!idToken) throw new Error('Apple did not return a sign-in token. Try again.')
  if (response.authorization?.state !== state || nonceClaim(idToken) !== nonce) throw new Error('That sign-in answered a different attempt. Reload the page and try again.')

  return { idToken, code: response.authorization?.code ?? null, name: fullName(response) }
}
