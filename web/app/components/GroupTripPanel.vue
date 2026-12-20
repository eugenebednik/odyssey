<script setup lang="ts">
import { computed, ref, watch } from 'vue'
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
  /** What became of a trip that is no longer here — an event, not a failure. */
  notice?: string | null
  /** Set when a share link was opened but no name has been given yet. */
  joining: string | null
  /** Which sign-in buttons can actually work on this deployment. */
  providers?: ('apple' | 'google')[]
  /** The Google Web OAuth client id; empty hides the Google button. */
  googleClientId?: string
  /** The Apple Services ID for the web; empty hides the Apple button outside development. */
  appleServicesId?: string
  /** Panel collapsed — the trip is still open and the pins are still moving. */
  panelHidden?: boolean
  /** A trip this browser left, offered back. Leaving is a decision about today. */
  left?: { code: string, name: string } | null
}>()

const emit = defineEmits<{
  'sign-in': [provider: 'apple' | 'google']
  /** An identity token straight from Google, for the API to verify. */
  'google-credential': [idToken: string]
  /** An identity token from Apple, and the name Apple sends only on a first sign-in. */
  'apple-credential': [idToken: string, name: string | undefined]
  'create': [name: string]
  'join': [code: string, displayName: string]
  'open': [code: string]
  'share': [trip: Trip]
  'start-sharing': []
  'stop-sharing': []
  'leave': []
  'end': []
  'unshare-plan': []
  'close': []
  'show': []
  'sign-out': []
  'dismiss-notice': []
  'rejoin': [displayName: string]
  'forget-left': []
}>()

const available = computed(() => props.providers ?? [])
/**
 * Apple on the web needs a Services ID. The API lists Apple whenever the iPhone app can use it,
 * so without one the button could only fail and is hidden — except in development, where it
 * reaches the API's mock verifier instead of Apple.
 */
const offersApple = computed(() => available.value.includes('apple') && (!!props.appleServicesId || import.meta.dev))
const offersGoogle = computed(() => available.value.includes('google') && !!props.googleClientId)
/** A problem getting as far as Google — a blocked pop-up, say — rather than an API error. */
const signInProblem = ref<string | null>(null)

const tripName = ref('')
const rejoinName = ref('')
const joinName = ref('')
const copied = ref(false)

/**
 * Ending a trip deletes it for everyone, every member and every last position, and cannot be
 * undone. Leaving removes you. Neither should happen by brushing a button, so both ask once —
 * inline, because a modal thrown over a map is worse than a second tap.
 */
const confirming = ref<'end' | 'leave' | null>(null)
watch(() => props.trip?.code, () => (confirming.value = null))

const expiresIn = computed(() => {
  if (!props.trip) return ''
  const days = Math.max(0, Math.ceil((Date.parse(props.trip.expiresAt) - Date.now()) / 86_400_000))
  return days <= 1 ? 'Ends tomorrow' : `Ends in ${days} days`
})

/** People on the map first: that is what the list is read for. */
const ordered = computed<TripMember[]>(() =>
  [...(props.trip?.members ?? [])].sort((a, b) => Number(b.position !== null) - Number(a.position !== null)),
)

const onMap = computed(() => ordered.value.filter((m) => m.position !== null).length)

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
    setTimeout(() => (copied.value = false), 2000)
  } catch {
    // No clipboard permission: hand it up, so the link is still gettable.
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

function confirmDestructive(action: 'end' | 'leave'): void {
  if (confirming.value !== action) {
    confirming.value = action
    return
  }
  confirming.value = null
  // Narrowed explicitly: the emit overloads do not accept a union of event names.
  if (action === 'end') emit('end')
  else emit('leave')
}
</script>

<template>
  <section class="ody-trip" data-test="group-trip">
    <div class="ody-trip-head">
      <span class="ody-mono">Group trip</span>
      <!-- Closing the panel is not leaving the trip, and the old "Close" did not say which. -->
      <button
        v-if="trip" type="button" class="ody-about-link" data-test="trip-close"
        :title="panelHidden ? 'Show the trip panel' : 'Collapse this panel. The trip keeps running and the pins keep moving.'"
        @click="panelHidden ? emit('show') : emit('close')"
      >
        {{ panelHidden ? 'Show' : 'Hide' }}
      </button>
      <!-- Signing out lives here, by the account it belongs to, and deliberately nowhere near
           "End trip": one forgets this browser, the other deletes a trip for everyone. -->
      <button
        v-else-if="account" type="button" class="ody-about-link" data-test="sign-out"
        :title="`Signed in as ${account.displayName}`" @click="emit('sign-out')"
      >
        Sign out
      </button>
    </div>

    <!-- Set apart from the error line on purpose: nothing went wrong, the trip is simply over,
         and this has to stay on screen after the panel has let go of it. -->
    <div v-if="notice" class="ody-trip-notice" data-test="trip-notice" role="status">
      <p>{{ notice }}</p>
      <button type="button" class="ody-about-link" data-test="trip-notice-dismiss" @click="emit('dismiss-notice')">
        Dismiss
      </button>
    </div>

    <p v-if="error || signInProblem" class="ody-trip-error" data-test="trip-error">{{ error ?? signInProblem }}</p>

    <!-- Offered before anything else when no trip is open: somebody who just left is the
         likeliest person to want back in, and without this the only way back is whoever still
         has the link. -->
    <div v-if="!trip && !joining && left" class="ody-trip-rejoin" data-test="trip-rejoin">
      <div class="ody-mono ody-trip-invite-label">You left this trip</div>
      <div class="ody-trip-title">
        <strong>{{ left.name }}</strong>
        <button type="button" class="ody-about-link" data-test="trip-forget-left" @click="emit('forget-left')">Forget</button>
      </div>
      <form class="ody-trip-row" @submit.prevent="emit('rejoin', account?.displayName ?? rejoinName.trim())">
        <!-- A guest has no account to take a name from, so they give one again. -->
        <input
          v-if="!account" v-model="rejoinName" class="ody-in-sm" maxlength="40"
          placeholder="What should we call you?" aria-label="What should we call you?" data-test="rejoin-name"
        >
        <button type="submit" class="ody-glowbtn" :disabled="busy || (!account && !rejoinName.trim())" data-test="trip-rejoin-submit">
          Rejoin
        </button>
      </form>
    </div>

    <!-- 1. A share link was opened and we do not know what to call this person yet. -->
    <form v-if="joining && !trip" class="ody-trip-body" data-test="trip-join" @submit.prevent="submitJoin">
      <p class="ody-trip-copy">You have been invited to a trip.</p>
      <div class="ody-trip-row">
        <input
          v-model="joinName" class="ody-in-sm" maxlength="40" placeholder="What should we call you?"
          aria-label="What should we call you?" data-test="join-name"
        >
        <button type="submit" class="ody-glowbtn" :disabled="busy || !joinName.trim()" data-test="join-submit">Join</button>
      </div>
      <p class="ody-trip-note">Joining shares nothing. Putting yourself on the map is a separate switch.</p>
    </form>

    <!-- 2. In a trip. Three things, in the order they are needed: invite people, put yourself
         on the map, see where everyone is. -->
    <div v-else-if="trip && panelHidden" class="ody-trip-body" data-test="trip-collapsed">
      <div class="ody-trip-title">
        <strong>{{ trip.name }}</strong>
        <span class="ody-mono ody-trip-count">{{ onMap }} of {{ ordered.length }} on the map</span>
      </div>
      <p class="ody-trip-note">Still running. The pins keep moving while this is collapsed.</p>
    </div>

    <div v-else-if="trip" class="ody-trip-body is-live-trip" data-test="trip-live">
      <div class="ody-trip-title">
        <strong>{{ trip.name }}</strong>
        <span class="ody-mono ody-trip-expiry">{{ expiresIn }}</span>
      </div>

      <!-- The code is what gets read down a phone; the link is what gets sent. The raw URL was
           neither — long, unreadable, and the thing beside it was the actual action. -->
      <div class="ody-trip-invite">
        <div class="ody-trip-invite-code">
          <div class="ody-mono ody-trip-invite-label">Invite code</div>
          <div class="ody-trip-code" data-test="trip-code">{{ trip.code }}</div>
        </div>
        <button type="button" class="ody-chip2 ody-trip-copybtn" data-test="trip-copy" @click="copyLink()">
          {{ copied ? 'Link copied' : 'Copy invite link' }}
        </button>
      </div>
      <p class="ody-trip-note" data-test="trip-link" :title="trip.shareUrl">
        Anyone with the link can join and see the map, until the trip ends.
      </p>

      <!-- The label follows what has actually reached the server: a switch claiming you are on
           the map when you are not is worse than one that admits it failed. -->
      <button
        type="button" class="ody-trip-share" :class="{ 'is-on': sharing, 'is-waiting': awaitingFix }" :disabled="busy"
        :aria-pressed="sharing && !awaitingFix" data-test="trip-share-toggle"
        @click="sharing ? emit('stop-sharing') : emit('start-sharing')"
      >
        <span class="ody-trip-dot" />
        <span>{{ !sharing ? 'Put me on the map' : awaitingFix ? 'Finding your position…' : 'You are on the map' }}</span>
      </button>
      <p class="ody-trip-note">
        {{ awaitingFix
          ? 'Waiting for your device. Nothing has been shared yet.'
          : 'Only while this page is open. Switch it off and your position is erased.' }}
      </p>

      <!-- What the group agreed to do, if anyone has said. Above the roster because a plan is
           the reason to look at the panel; the roster is who is coming. -->
      <div v-if="trip.sharedPlan" class="ody-trip-plan" data-test="trip-plan">
        <div class="ody-trip-plan-head">
          <strong>{{ trip.sharedPlan.title }}</strong>
          <span class="ody-mono">{{ trip.sharedPlan.plan.stops.length }} {{ trip.sharedPlan.plan.stops.length === 1 ? 'stop' : 'stops' }}</span>
        </div>
        <ol class="ody-trip-plan-stops">
          <li v-for="(stop, i) in trip.sharedPlan.plan.stops" :key="`${stop.name}-${i}`">
            <span class="ody-mono">{{ String(i + 1).padStart(2, '0') }}</span>{{ stop.name }}
          </li>
        </ol>
        <div class="ody-trip-plan-foot">
          <span class="ody-trip-note">Added by {{ trip.sharedPlan.setBy }}</span>
          <button type="button" class="ody-about-link" data-test="trip-plan-remove" @click="emit('unshare-plan')">Remove</button>
        </div>
      </div>

      <div class="ody-trip-section">
        <span class="ody-mono">Who's here</span>
        <span class="ody-mono ody-trip-count" data-test="trip-count">{{ onMap }} of {{ ordered.length }} on the map</span>
      </div>
      <ul class="ody-trip-members ody-scroll" data-test="trip-members">
        <li v-for="member in ordered" :key="member.id" :class="{ 'is-live': member.position !== null }">
          <span class="ody-trip-name">
            {{ member.displayName }}
            <span v-if="member.isYou" class="ody-mono ody-trip-tag">you</span>
            <span v-else-if="member.isHost" class="ody-mono ody-trip-tag">host</span>
          </span>
          <span class="ody-mono ody-trip-status">{{ statusOf(member) }}</span>
        </li>
      </ul>

      <!-- The only irreversible thing in the panel, kept apart from everything else. -->
      <div class="ody-trip-danger">
        <button
          v-if="trip.youAreHost" type="button" class="ody-trip-destructive"
          :class="{ 'is-armed': confirming === 'end' }" data-test="trip-end" @click="confirmDestructive('end')"
        >
          {{ confirming === 'end' ? 'Tap again to end it for everyone' : 'End trip' }}
        </button>
        <button
          v-else type="button" class="ody-trip-destructive"
          :class="{ 'is-armed': confirming === 'leave' }" data-test="trip-leave" @click="confirmDestructive('leave')"
        >
          {{ confirming === 'leave' ? 'Tap again to leave' : 'Leave trip' }}
        </button>
        <p v-if="confirming === 'end'" class="ody-trip-note" data-test="danger-note">
          Deletes the trip, everyone in it and their positions, and tells them it has ended.
          This cannot be undone.
        </p>
        <p v-else-if="confirming === 'leave'" class="ody-trip-note" data-test="danger-note">
          Removes you and your last position from this trip.
        </p>
      </div>
    </div>

    <!-- 3. Signed in, not in a trip. -->
    <div v-else-if="account" class="ody-trip-body" data-test="trip-create">
      <form class="ody-trip-row" @submit.prevent="submitCreate">
        <input
          v-model="tripName" class="ody-in-sm" maxlength="60" placeholder="Name a new trip"
          aria-label="Name a new trip" data-test="trip-name"
        >
        <button type="submit" class="ody-glowbtn" :disabled="busy || !tripName.trim()" data-test="trip-create-submit">Start</button>
      </form>
      <p class="ody-trip-note">You get a link to share. It works for 30 days, then deletes itself.</p>

      <!-- Unlabelled, this list read as debris: a name and eight characters, meaning nothing. -->
      <template v-if="myTrips.length">
        <div class="ody-trip-section">
          <span class="ody-mono">Your trips</span>
        </div>
        <ul class="ody-trip-members" data-test="my-trips">
          <li v-for="t in myTrips" :key="t.code">
            <button type="button" class="ody-trip-name ody-trip-reopen" @click="emit('open', t.code)">{{ t.name }}</button>
            <span class="ody-mono ody-trip-status">{{ t.code }}</span>
          </li>
        </ul>
      </template>
    </div>

    <!-- 4. Signed out. Everything else in Odyssey works without this. -->
    <div v-else class="ody-trip-body" data-test="trip-signed-out">
      <p class="ody-trip-copy">Planning works without an account. Sign in to start a group trip and see where everyone is.</p>
      <!-- Stacked, full width and the same size: two ways to do one thing, neither squeezed.
           Apple first, as App Review expects of the iPhone app, so both apps read the same. -->
      <div v-if="offersApple || offersGoogle" class="ody-signin-stack">
        <AppleSignInButton
          v-if="offersApple && appleServicesId"
          :services-id="appleServicesId" :disabled="busy"
          @credential="(idToken, name) => emit('apple-credential', idToken, name)" @failed="signInProblem = $event"
        />
        <!-- Development without a Services ID: the API's mock verifier, dressed the same. -->
        <button
          v-else-if="offersApple" type="button" class="ody-gbtn ody-abtn"
          :disabled="busy" data-test="sign-in-apple" @click="emit('sign-in', 'apple')"
        >
          Sign in with Apple (local test)
        </button>
        <GoogleSignInButton
          v-if="offersGoogle && googleClientId"
          :client-id="googleClientId" :disabled="busy"
          @credential="emit('google-credential', $event)" @failed="signInProblem = $event"
        />
      </div>
      <p v-if="offersApple || offersGoogle" class="ody-trip-note">No password. We keep your name, and your email if the provider gives us one.</p>
      <p v-else class="ody-trip-note" data-test="no-providers">Signing in is not set up on this deployment yet, so group trips are unavailable. Everything else works as usual.</p>
    </div>
  </section>
</template>
