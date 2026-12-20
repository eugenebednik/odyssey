<script setup lang="ts">
import { onBeforeUnmount, onMounted, ref } from 'vue'

/**
 * Sign in with Apple on the web, through Apple's own popup.
 *
 * Apple's JS (`appleid.auth.js`) opens the popup and hands the result straight back to this
 * window, so there is no callback page of ours in between. The button itself is ours, built to
 * Apple's guidelines for a custom button: their logo, unaltered, the words "Sign in with Apple",
 * and the white style, which is the one Apple allows on a dark background, at the same size and
 * shape as the Google button beside it.
 *
 * As with Google, the token is not trusted here. The API verifies its signature against Apple's
 * published keys and checks that its audience is our Services ID.
 */
const props = defineProps<{ servicesId: string, disabled?: boolean }>()
const emit = defineEmits<{ credential: [idToken: string, name: string | undefined], failed: [message: string] }>()

const SDK_URL = 'https://appleid.cdn-apple.com/appleauth/static/jsapi/appleid/1/en_US/appleid.auth.js'

interface AppleSignInResponse {
  authorization?: { id_token?: string, state?: string }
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

/** Apple's script loads when the button appears: the popup must open inside the click itself. */
const ready = ref(false)
const busy = ref(false)
let alive = true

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

function loadSdk(): Promise<void> {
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

onMounted(async () => {
  try {
    await loadSdk()
    if (alive) ready.value = Boolean(window.AppleID)
  } catch {
    if (alive) emit('failed', 'Sign in with Apple could not load. Check your connection, or turn off a content blocker for this site, then reload.')
  }
})

onBeforeUnmount(() => { alive = false })

async function signIn(): Promise<void> {
  const apple = window.AppleID
  if (props.disabled || busy.value || !ready.value || !apple || !props.servicesId) return

  const state = randomToken()
  const nonce = randomToken()
  // Initialised on every click, so each attempt carries its own state and nonce.
  apple.auth.init({
    clientId: props.servicesId,
    scope: 'name email',
    // Must be one of the Services ID's return URLs; with a popup Apple never navigates there.
    redirectURI: `${window.location.origin}/`,
    state,
    nonce,
    usePopup: true,
  })

  busy.value = true
  try {
    const response = await apple.auth.signIn()
    const idToken = response.authorization?.id_token
    if (!idToken) {
      emit('failed', 'Apple did not return a sign-in token. Try again.')
      return
    }
    if (response.authorization?.state !== state || nonceClaim(idToken) !== nonce) {
      emit('failed', 'That sign-in answered a different attempt. Reload the page and try again.')
      return
    }
    emit('credential', idToken, fullName(response))
  } catch (error) {
    const code = (error as { error?: string } | null)?.error
    // Closing Apple's window is a choice, not a fault: say nothing.
    if (code === 'popup_closed_by_user' || code === 'user_cancelled_authorize') return
    emit('failed', code === 'popup_blocked_by_browser'
      ? 'Your browser blocked the Apple sign-in window. Allow pop-ups for this site and try again.'
      : 'Could not sign in with Apple. Try again.')
  } finally {
    if (alive) busy.value = false
  }
}
</script>

<template>
  <button
    type="button" class="ody-gbtn ody-abtn" :disabled="disabled || busy || !ready"
    data-test="sign-in-apple" @click="signIn()"
  >
    <!-- Apple's logo, unaltered, as their guidelines for a custom button require. -->
    <svg class="ody-gbtn-mark" viewBox="0 0 24 24" aria-hidden="true" focusable="false">
      <path
        fill="currentColor"
        d="M12.152 6.896c-.948 0-2.415-1.078-3.96-1.04-2.04.027-3.91 1.183-4.961 3.014-2.117 3.675-.546 9.103 1.519 12.09 1.013 1.454 2.208 3.09 3.792 3.039 1.52-.065 2.09-.987 3.935-.987 1.831 0 2.35.987 3.96.948 1.637-.026 2.676-1.48 3.676-2.948 1.156-1.688 1.636-3.325 1.662-3.415-.039-.013-3.182-1.221-3.22-4.857-.026-3.04 2.48-4.494 2.597-4.559-1.429-2.09-3.623-2.324-4.39-2.376-2-.156-3.675 1.09-4.61 1.09zM15.53 3.83c.843-1.012 1.4-2.427 1.245-3.83-1.207.052-2.662.805-3.532 1.818-.78.896-1.454 2.338-1.273 3.714 1.338.104 2.715-.688 3.559-1.701"
      />
    </svg>
    <span>{{ busy ? 'Waiting for Apple…' : 'Sign in with Apple' }}</span>
  </button>
</template>
