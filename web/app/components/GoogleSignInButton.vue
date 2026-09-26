<script setup lang="ts">
import { onMounted, ref } from 'vue'

/**
 * Google's own Sign in with Google button.
 *
 * Rendered by Google rather than styled by us: their branding guidelines require it, and the
 * ID-token flow only hands back a credential through a button they rendered or One Tap. What
 * comes back is an identity token, which the API verifies against Google's published keys —
 * the browser is never trusted to say who someone is.
 */
const props = defineProps<{ clientId: string, disabled?: boolean }>()
const emit = defineEmits<{ credential: [idToken: string] }>()

const host = ref<HTMLElement | null>(null)
const failed = ref(false)

const SCRIPT = 'https://accounts.google.com/gsi/client'

function loadScript(): Promise<void> {
  if (document.querySelector(`script[src="${SCRIPT}"]`)) return Promise.resolve()
  return new Promise((resolve, reject) => {
    const tag = document.createElement('script')
    tag.src = SCRIPT
    tag.async = true
    tag.defer = true
    tag.onload = () => resolve()
    tag.onerror = () => reject(new Error('Could not load Google sign-in'))
    document.head.append(tag)
  })
}

onMounted(async () => {
  if (!props.clientId) return
  try {
    await loadScript()
    // The script defines window.google asynchronously after load in some browsers.
    const google = (window as unknown as { google?: any }).google
    if (!google?.accounts?.id || !host.value) throw new Error('Google sign-in unavailable')

    google.accounts.id.initialize({
      client_id: props.clientId,
      callback: (response: { credential?: string }) => {
        if (response.credential) emit('credential', response.credential)
      },
      // The button is the only entry point; One Tap appearing unbidden over a map is worse.
      auto_select: false,
      cancel_on_tap_outside: true,
    })

    google.accounts.id.renderButton(host.value, {
      theme: 'filled_black',
      size: 'medium',
      shape: 'pill',
      text: 'signin_with',
      width: 210,
    })
  } catch {
    failed.value = true
  }
})
</script>

<template>
  <div v-if="!failed" ref="host" class="ody-gsi" :class="{ 'is-disabled': disabled }" data-test="google-signin" />
  <p v-else class="ody-trip-note" data-test="google-signin-failed">
    Google sign-in could not load. Check your connection, or an extension blocking it.
  </p>
</template>
