<script setup lang="ts">
import { onMounted } from 'vue'

/**
 * Where Google's sign-in popup lands.
 *
 * It reads the identity token out of the fragment, hands it to the window that opened it and
 * closes. The token only ever travels between two windows of the same origin — never through a
 * URL we navigate to, a query string or a log line.
 *
 * Nothing here trusts the token. It is passed to the API, which verifies it against Google's
 * published keys.
 */
definePageMeta({ layout: false })

onMounted(() => {
  const fragment = new URLSearchParams(window.location.hash.replace(/^#/, ''))
  // Google echoes `state`; the nonce travels inside the token as a claim, so it is not here.
  const message = {
    source: 'odyssey-google-auth',
    idToken: fragment.get('id_token') ?? undefined,
    state: fragment.get('state') ?? undefined,
    error: fragment.get('error') ?? (fragment.get('id_token') ? undefined : 'no_token'),
  }

  // Strip the token from the address bar before anything else can read it back.
  window.history.replaceState(null, '', window.location.pathname)
  window.opener?.postMessage(message, window.location.origin)
  window.close()
})

useHead({ title: 'Odyssey | Signing in', meta: [{ name: 'robots', content: 'noindex' }] })
</script>

<template>
  <main class="ody-auth-return">
    <p>Finishing sign-in…</p>
    <p class="ody-auth-hint">You can close this window.</p>
  </main>
</template>
