<script setup lang="ts">
import { onBeforeUnmount, ref } from 'vue'

/**
 * Sign in with Google, in Odyssey's own clothes.
 *
 * Google's `renderButton` was tried first and cannot be used here: it overlays a cross-origin
 * iframe whose document paints an opaque white rectangle, which we have no way to style, and a
 * white box dropped into the glass panel looks broken rather than official.
 *
 * So the button is ours and the flow is the standard OpenID Connect one: a popup to Google's
 * authorization endpoint asking for an `id_token`, which comes back in the fragment of our own
 * callback page and is posted here. Google's branding requirements are still met — their mark,
 * unaltered, their wording, and their dark theme, which stays quiet beside Apple's white button.
 *
 * The token is not trusted by anything here. The API verifies its signature against Google's
 * published keys and checks the audience before believing a word of it; the browser never gets
 * to say who somebody is.
 */
const props = defineProps<{ clientId: string, disabled?: boolean }>()
const emit = defineEmits<{ credential: [idToken: string], failed: [message: string] }>()

const busy = ref(false)
let popup: Window | null = null
let onMessage: ((event: MessageEvent) => void) | null = null
/** Echoed back by Google in the fragment: this is what matches a reply to this window. */
let state = ''
/** Carried *inside* the token as a claim, not echoed — so it is checked against the token. */
let nonce = ''

const AUTH_ENDPOINT = 'https://accounts.google.com/o/oauth2/v2/auth'

function randomToken(): string {
  const bytes = new Uint8Array(16)
  crypto.getRandomValues(bytes)
  return [...bytes].map((b) => b.toString(16).padStart(2, '0')).join('')
}

/**
 * The `nonce` claim out of an identity token, without verifying anything.
 *
 * Reading a token we have not verified is only safe because of what this is used for: checking
 * that the token answers *this* attempt before sending it on. The API is what decides whether
 * the token is genuine, by checking its signature against Google's published keys.
 */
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

/**
 * Closing Google's window sends nothing back, so the button used to wait on "Waiting for Google…"
 * until the page was reloaded. When the person comes back to this page and that window is gone,
 * the button is theirs again. It keeps listening, though: if the window was only behind this one
 * and finishes later, the sign-in still goes through rather than being thrown away.
 */
let releaseTimer: ReturnType<typeof setTimeout> | undefined
let deadline: ReturnType<typeof setTimeout> | undefined

function release(): void {
  clearTimeout(releaseTimer)
  clearTimeout(deadline)
  window.removeEventListener('focus', onReturn)
  busy.value = false
}

function onReturn(): void {
  clearTimeout(releaseTimer)
  // A finished sign-in posts its message and then closes; give it a moment to arrive first.
  releaseTimer = setTimeout(() => {
    if (busy.value && (!popup || popup.closed)) release()
  }, 1200)
}

function cleanUp(): void {
  if (onMessage) window.removeEventListener('message', onMessage)
  onMessage = null
  popup = null
  release()
}

function signIn(): void {
  if (props.disabled || busy.value || !props.clientId) return
  // A new attempt replaces any earlier one still listening.
  if (onMessage) window.removeEventListener('message', onMessage)
  onMessage = null

  state = randomToken()
  nonce = randomToken()
  const redirectUri = `${window.location.origin}/auth/google`
  const url = new URL(AUTH_ENDPOINT)
  url.search = new URLSearchParams({
    client_id: props.clientId,
    response_type: 'id_token',
    scope: 'openid email profile',
    redirect_uri: redirectUri,
    state,
    nonce,
    // Always ask which account, rather than silently reusing one — several people share a
    // laptop and a trip is not something to join as the wrong person.
    prompt: 'select_account',
  }).toString()

  // Opened synchronously inside the click, or the browser treats it as a pop-up.
  popup = window.open(url.toString(), 'odyssey-google-sign-in', 'width=480,height=640,menubar=no,toolbar=no')
  if (!popup) {
    emit('failed', 'Your browser blocked the Google sign-in window. Allow pop-ups for this site and try again.')
    return
  }

  busy.value = true
  window.addEventListener('focus', onReturn)
  // However it went, nobody waits on this button for more than two minutes.
  deadline = setTimeout(release, 120_000)

  onMessage = (event: MessageEvent) => {
    // Only our own callback page may speak, and only about this attempt.
    if (event.origin !== window.location.origin) return
    const data = event.data as { source?: string, idToken?: string, state?: string, error?: string } | null
    if (!data || data.source !== 'odyssey-google-auth') return
    // A reply for a different attempt belongs to a different window; leave it alone.
    if (data.state !== state) return

    popup?.close()

    if (data.error) {
      emit('failed', 'Google sign-in was cancelled.')
      cleanUp()
      return
    }

    if (!data.idToken) {
      emit('failed', 'Google did not return a sign-in token. Try again.')
      cleanUp()
      return
    }

    // The nonce lives inside the token, so a replay fails here even with the right state. The
    // messages are deliberately different: "wrong nonce" and "could not read the token" are
    // different faults, and a single vague sentence for both made a stale-cache problem look
    // identical to a security check doing its job.
    const claim = nonceClaim(data.idToken)
    if (claim === null) {
      emit('failed', 'That sign-in token could not be read. Reload the page and try again.')
      cleanUp()
      return
    }
    if (claim !== nonce) {
      emit('failed', 'That sign-in answered a different attempt. Reload the page and try again.')
      cleanUp()
      return
    }

    emit('credential', data.idToken)
    cleanUp()
  }

  window.addEventListener('message', onMessage)
}

onBeforeUnmount(cleanUp)
</script>

<template>
  <button
    type="button" class="ody-gbtn" :disabled="disabled || busy || !clientId"
    data-test="sign-in-google" @click="signIn()"
  >
    <!-- Google's mark, unaltered, as their branding requires. -->
    <svg class="ody-gbtn-mark" viewBox="0 0 18 18" aria-hidden="true" focusable="false">
      <path fill="#4285F4" d="M17.64 9.2c0-.64-.06-1.25-.16-1.84H9v3.48h4.84a4.14 4.14 0 0 1-1.8 2.72v2.26h2.92c1.7-1.57 2.68-3.88 2.68-6.62z" />
      <path fill="#34A853" d="M9 18c2.43 0 4.47-.8 5.96-2.18l-2.92-2.26c-.8.54-1.84.86-3.04.86-2.34 0-4.32-1.58-5.03-3.7H.96v2.33A9 9 0 0 0 9 18z" />
      <path fill="#FBBC05" d="M3.97 10.72a5.4 5.4 0 0 1 0-3.44V4.95H.96a9 9 0 0 0 0 8.1l3.01-2.33z" />
      <path fill="#EA4335" d="M9 3.58c1.32 0 2.5.45 3.44 1.35l2.58-2.58C13.46.89 11.43 0 9 0A9 9 0 0 0 .96 4.95l3.01 2.33C4.68 5.16 6.66 3.58 9 3.58z" />
    </svg>
    <span>{{ busy ? 'Waiting for Google…' : 'Sign in with Google' }}</span>
  </button>
</template>
