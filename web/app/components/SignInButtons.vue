<script setup lang="ts">
import { computed, ref } from 'vue'
import AppleSignInButton from '~/components/AppleSignInButton.vue'
import GoogleSignInButton from '~/components/GoogleSignInButton.vue'
import { useTripStore } from '~/stores/trip'

// The only two ways to sign in: Apple first, Google second, the same size, and both on every
// device. Their scripts are loaded when these buttons appear, so not before somebody needs them.
const trips = useTripStore()
const config = useRuntimeConfig()

/** Something before the API was asked: a blocked window, a script that did not load. */
const problem = ref<string | null>(null)
const wrong = computed(() => problem.value ?? trips.error)

function signIn(provider: 'apple' | 'google', idToken: string, name?: string) {
  problem.value = null
  void trips.signIn(provider, idToken, name)
}

/** Without an id for the provider there is nobody to ask. The API of a development machine has a stand-in for them. */
function withoutId(provider: 'apple' | 'google') {
  if (['localhost', '127.0.0.1'].includes(window.location.hostname)) return signIn(provider, `mock:${provider}-local:local@example.com:Traveller`)
  const [name, other] = provider === 'apple' ? ['Apple', 'Google'] : ['Google', 'Apple']
  problem.value = `Signing in with ${name} isn't set up on this site yet. Use ${other} instead.`
}
</script>

<template>
  <div class="ody-sign-in" data-test="sign-in">
    <AppleSignInButton
      v-if="config.public.appleServicesId" :services-id="config.public.appleServicesId" :disabled="trips.busy"
      @credential="(token, name) => signIn('apple', token, name)" @failed="problem = $event"
    />
    <button v-else type="button" class="ody-gbtn ody-abtn" :disabled="trips.busy" data-test="sign-in-apple" @click="withoutId('apple')">Sign in with Apple</button>
    <GoogleSignInButton
      v-if="config.public.googleClientId" :client-id="config.public.googleClientId" :disabled="trips.busy" @credential="signIn('google', $event)" @failed="problem = $event"
    />
    <button v-else type="button" class="ody-gbtn" :disabled="trips.busy" data-test="sign-in-google" @click="withoutId('google')">Sign in with Google</button>
    <p v-if="wrong" class="ody-wrong" role="alert" data-test="sign-in-wrong">{{ wrong }}</p>
  </div>
</template>

<style>
.ody-sign-in { display: grid; gap: 9px; }
/* What both providers ask for on a dark page: Apple's white button, and Google's dark one. */
.ody-gbtn {
  display: flex; align-items: center; justify-content: center; gap: 0.625rem; width: 100%; min-height: 3.125rem; padding: 0.4375rem 1rem; border: 1px solid #8e918f;
  border-radius: 13px; background: #131314; color: #e3e3e3; font-size: 0.96875rem; font-weight: 500; line-height: 1.25; text-align: center;
}
.ody-gbtn:hover:not(:disabled) { background: #1f1f22; }
.ody-gbtn:disabled { opacity: 0.55; cursor: default; }
.ody-gbtn-mark { flex: none; width: 1.125rem; height: 1.125rem; }
.ody-abtn { border-color: #fff; background: #fff; color: #000; }
.ody-abtn:hover:not(:disabled) { background: #ececef; }
</style>
