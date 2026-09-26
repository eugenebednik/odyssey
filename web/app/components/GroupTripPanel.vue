<script setup lang="ts">
import { computed, ref } from 'vue'
import type { Account, Trip, TripMember } from '~/types/api'

const props = defineProps<{
  account: Account | null
  trip: Trip | null
  myTrips: Trip[]
  sharing: boolean
  /** Asked to share, but no position has reached the server yet. */
  awaitingFix?: boolean
  busy: boolean
  error: string | null
  /** Set when a share link was opened but no name has been given yet. */
  joining: string | null
  /** Which sign-in buttons can actually work on this deployment. */
  providers?: ('apple' | 'google')[]
  /** The Google Web OAuth client id; empty hides the Google button. */
  googleClientId?: string
}>()

const emit = defineEmits<{
  'sign-in': [provider: 'apple' | 'google']
  /** An identity token straight from Google, for the API to verify. */
  'google-credential': [idToken: string]
  'create': [name: string]
  'join': [code: string, displayName: string]
  'open': [code: string]
  'share': [trip: Trip]
  'start-sharing': []
  'stop-sharing': []
  'leave': []
  'end': []
  'close': []
}>()

const available = computed(() => props.providers ?? [])
/** A problem getting as far as Google — a blocked pop-up, say — rather than an API error. */
const signInProblem = ref<string | null>(null)

const tripName = ref('')
const joinName = ref('')
const copied = ref(false)

const expiresIn = computed(() => {
  if (!props.trip) return ''
  const days = Math.max(0, Math.ceil((Date.parse(props.trip.expiresAt) - Date.now()) / 86_400_000))
  return days === 1 ? 'Expires tomorrow' : `Expires in ${days} days`
})

/** Everyone in the list, with the people on the map first — that is what the host is reading for. */
const ordered = computed<TripMember[]>(() =>
  [...(props.trip?.members ?? [])].sort((a, b) => Number(b.position !== null) - Number(a.position !== null)),
)

function statusOf(member: TripMember): string {
  if (member.position !== null) return 'On the map'
  if (member.sharing) return 'Gone quiet'
  return 'Not sharing'
}

async function copyLink(): Promise<void> {
  if (!props.trip) return
  try {
    await navigator.clipboard.writeText(props.trip.shareUrl)
    copied.value = true
    setTimeout(() => (copied.value = false), 1800)
  } catch {
    // No clipboard permission: the link is on screen and selectable anyway.
    emit('share', props.trip)
  }
}

function submitCreate(): void {
  const name = tripName.value.trim()
  if (name) emit('create', name)
  tripName.value = ''
}

function submitJoin(): void {
  const name = joinName.value.trim()
  if (name && props.joining) emit('join', props.joining, name)
}
</script>

<template>
  <section class="ody-trip" data-test="group-trip">
    <div class="ody-trip-head">
      <span class="ody-mono">Group trip</span>
      <button v-if="trip" type="button" class="ody-about-link" data-test="trip-close" @click="emit('close')">Close</button>
    </div>

    <p v-if="error || signInProblem" class="ody-trip-error" data-test="trip-error">{{ error ?? signInProblem }}</p>

    <!-- 1. Someone opened a share link and we do not know what to call them yet. -->
    <form v-if="joining && !trip" class="ody-trip-body" data-test="trip-join" @submit.prevent="submitJoin">
      <p class="ody-trip-copy">You have been invited to a trip. What should the others call you?</p>
      <div class="ody-trip-row">
        <input
          v-model="joinName" class="ody-in-sm" maxlength="40" placeholder="Your name"
          aria-label="Your name" data-test="join-name"
        >
        <button type="submit" class="ody-glowbtn" :disabled="busy || !joinName.trim()" data-test="join-submit">Join</button>
      </div>
      <p class="ody-trip-note">Joining does not share where you are. That is a separate switch.</p>
    </form>

    <!-- 2. In a trip: the link, who is here, and the one switch that matters. -->
    <div v-else-if="trip" class="ody-trip-body" data-test="trip-live">
      <div class="ody-trip-title">
        <strong>{{ trip.name }}</strong>
        <span class="ody-mono ody-trip-expiry">{{ expiresIn }}</span>
      </div>

      <div class="ody-trip-row">
        <code class="ody-trip-link" data-test="trip-link">{{ trip.shareUrl }}</code>
        <button type="button" class="ody-chip2" data-test="trip-copy" @click="copyLink()">
          {{ copied ? 'Copied' : 'Copy' }}
        </button>
      </div>
      <p class="ody-trip-note">Anyone with this link can join and see the map. It stops working when the trip expires.</p>

      <!-- The label follows what has actually reached the server, not what was asked for:
           permission can be granted and still yield no position, and a switch that says you
           are on the map when you are not is worse than one that says nothing. -->
      <button
        type="button" class="ody-trip-share" :class="{ 'is-on': sharing, 'is-waiting': awaitingFix }" :disabled="busy"
        :aria-pressed="sharing && !awaitingFix" data-test="trip-share-toggle"
        @click="sharing ? emit('stop-sharing') : emit('start-sharing')"
      >
        <span class="ody-trip-dot" />
        {{ !sharing ? 'Share where you are' : awaitingFix ? 'Finding your position…' : 'Sharing where you are' }}
      </button>
      <p class="ody-trip-note">
        {{ !sharing
          ? 'Your position updates as you move, and only while this page is open.'
          : awaitingFix
            ? 'Waiting for your device. Nothing has been shared yet.'
            : 'Only while Odyssey is open. Switching this off erases your position.' }}
      </p>

      <ul class="ody-trip-members" data-test="trip-members">
        <li v-for="member in ordered" :key="member.id" :class="{ 'is-live': member.position !== null }">
          <span class="ody-trip-name">
            {{ member.displayName }}
            <span v-if="member.isYou" class="ody-mono ody-trip-tag">you</span>
            <span v-else-if="member.isHost" class="ody-mono ody-trip-tag">host</span>
          </span>
          <span class="ody-mono ody-trip-status">{{ statusOf(member) }}</span>
        </li>
      </ul>

      <div class="ody-trip-row">
        <button v-if="trip.youAreHost" type="button" class="ody-about-link" data-test="trip-end" @click="emit('end')">End trip for everyone</button>
        <button v-else type="button" class="ody-about-link" data-test="trip-leave" @click="emit('leave')">Leave trip</button>
      </div>
    </div>

    <!-- 3. Signed in, not in a trip: start one, or reopen one. -->
    <form v-else-if="account" class="ody-trip-body" data-test="trip-create" @submit.prevent="submitCreate">
      <div class="ody-trip-row">
        <input
          v-model="tripName" class="ody-in-sm" maxlength="60" placeholder="Name this trip"
          aria-label="Name this trip" data-test="trip-name"
        >
        <button type="submit" class="ody-glowbtn" :disabled="busy || !tripName.trim()" data-test="trip-create-submit">Start</button>
      </div>
      <p class="ody-trip-note">You will get a link to share. It works for 30 days, then deletes itself.</p>

      <ul v-if="myTrips.length" class="ody-trip-members" data-test="my-trips">
        <li v-for="t in myTrips" :key="t.code">
          <button type="button" class="ody-trip-name ody-trip-reopen" @click="emit('open', t.code)">{{ t.name }}</button>
          <span class="ody-mono ody-trip-status">{{ t.code }}</span>
        </li>
      </ul>
    </form>

    <!-- 4. Signed out. Everything else in Odyssey works without this. -->
    <div v-else class="ody-trip-body" data-test="trip-signed-out">
      <p class="ody-trip-copy">Planning works without an account. Sign in to start a group trip and see where everyone is.</p>
      <!-- Only the providers this deployment can actually use. Sign in with Apple needs a paid
           Apple developer enrolment, so a button that can only fail is not offered at all. -->
      <div v-if="available.length" class="ody-trip-row">
        <button
          v-if="available.includes('apple')" type="button" class="ody-chip2 ody-trip-provider"
          :disabled="busy" data-test="sign-in-apple" @click="emit('sign-in', 'apple')"
        >
           Sign in with Apple
        </button>
        <GoogleSignInButton
          v-if="available.includes('google') && googleClientId"
          :client-id="googleClientId" :disabled="busy"
          @credential="emit('google-credential', $event)" @failed="signInProblem = $event"
        />
      </div>
      <p v-if="available.length" class="ody-trip-note">No password. We keep your name, and your email if the provider gives us one.</p>
      <p v-else class="ody-trip-note" data-test="no-providers">Signing in is not set up on this deployment yet, so group trips are unavailable. Everything else works as usual.</p>
    </div>
  </section>
</template>
