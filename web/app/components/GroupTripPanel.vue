<script setup lang="ts">
import { computed, ref, watch } from 'vue'
import { useInviteShare } from '~/composables/useInviteShare'
import type { Account, Trip, TripMember } from '~/types/api'

const props = defineProps<{
  account: Account | null
  trip: Trip | null
  myTrips: Trip[]
  sharing: boolean
  /** Asked to share, but no position has reached the server yet. */
  awaitingFix?: boolean
  /** The others see a position of yours that this page is not keeping current. */
  stillOnMap?: boolean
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
  /** The desktop dock can fold away even with no trip open; it offers "Hide" then too. */
  collapsible?: boolean
}>()

const emit = defineEmits<{
  'sign-in': [provider: 'apple' | 'google']
  /** An identity token straight from Google, for the API to verify. */
  'google-credential': [idToken: string]
  /** An identity token from Apple, and the name Apple sends only on a first sign-in. */
  'apple-credential': [idToken: string, name: string | undefined]
  'create': [name: string]
  'join': [code: string, displayName: string]
  /** "Not now" on an invite. */
  'cancel-join': []
  'open': [code: string]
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
const invite = useInviteShare()

/**
 * Ending a trip deletes it for everyone, every member and every last position, and cannot be
 * undone. Leaving removes you. Taking the plan off changes what everyone sees. None of them
 * should happen by brushing a button, so each asks once, inline, and the same way: it says what
 * is about to happen, with the action and a Cancel beside it. Inline because a modal thrown over
 * a map is worse, and the same way so nobody has to learn three patterns.
 */
type Confirmable = 'end' | 'leave' | 'unshare'
const confirming = ref<Confirmable | null>(null)
watch(() => props.trip?.code, () => {
  confirming.value = null
  invite.showLink.value = false
})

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

/** On, and really so: this page is sending, or the last position is still on everyone's map. */
const switchedOn = computed(() => (props.sharing ? !props.awaitingFix : !!props.stillOnMap))

const shareLabel = computed(() => {
  if (props.sharing) return props.awaitingFix ? 'Finding your position…' : 'You are on the map'
  return props.stillOnMap ? 'The others still see you' : 'Put me on the map'
})

const shareNote = computed(() => {
  if (props.awaitingFix) {
    return props.stillOnMap
      ? 'Waiting for your device. Until then, the others see your last position.'
      : 'Waiting for your device. The others cannot see you yet.'
  }
  return !props.sharing && props.stillOnMap
    ? 'This page has stopped sending where you are, so they see where you were. Press to take yourself off the map. Press again to share where you are now.'
    : 'Only while this page is open. Switch it off and your position is erased.'
})

function statusOf(member: TripMember): string {
  if (member.position !== null) return 'On the map'
  if (member.sharing) return 'No recent position'
  return 'Not sharing'
}

function shareLink(): void {
  if (props.trip) void invite.share(props.trip)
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

function carryOut(action: Confirmable): void {
  confirming.value = null
  // Narrowed explicitly: the emit overloads do not accept a union of event names.
  if (action === 'end') emit('end')
  else if (action === 'leave') emit('leave')
  else emit('unshare-plan')
}
</script>

<template>
  <section class="ody-trip" data-test="group-trip">
    <div class="ody-trip-head">
      <span class="ody-mono">Group trip</span>
      <!-- Closing the panel is not leaving the trip, and the old "Close" did not say which. -->
      <span class="ody-trip-head-actions">
        <!-- Signing out lives here, by the account it belongs to, and deliberately nowhere near
             "End trip": one forgets this browser, the other deletes a trip for everyone. -->
        <button
          v-if="account && !trip" type="button" class="ody-trip-action" data-test="sign-out"
          :title="`Signed in as ${account.displayName}`" @click="emit('sign-out')"
        >
          Sign out
        </button>
        <button
          v-if="trip || collapsible" type="button" class="ody-trip-action" data-test="trip-close"
          :title="trip ? (panelHidden ? 'Show the trip panel' : 'Fold this panel away. The trip keeps running and the pins keep moving.') : 'Fold this panel away'"
          @click="panelHidden ? emit('show') : emit('close')"
        >
          {{ panelHidden ? 'Show' : 'Hide' }}
        </button>
      </span>
    </div>

    <!-- Set apart from the error line on purpose: nothing went wrong, the trip is simply over,
         and this has to stay on screen after the panel has let go of it. -->
    <div v-if="notice" class="ody-trip-notice" data-test="trip-notice" role="status">
      <p>{{ notice }}</p>
      <button type="button" class="ody-trip-action" data-test="trip-notice-dismiss" @click="emit('dismiss-notice')">
        Dismiss
      </button>
    </div>

    <p v-if="error || signInProblem" class="ody-trip-error" role="alert" data-test="trip-error">{{ error ?? signInProblem }}</p>

    <!-- Offered before anything else when no trip is open: somebody who just left is the
         likeliest person to want back in, and without this the only way back is whoever still
         has the link. -->
    <div v-if="!trip && !joining && left" class="ody-trip-rejoin" data-test="trip-rejoin">
      <div class="ody-mono ody-trip-invite-label">You left this trip</div>
      <div class="ody-trip-title">
        <strong>{{ left.name }}</strong>
        <button type="button" class="ody-trip-action" data-test="trip-forget-left" @click="emit('forget-left')">Forget it</button>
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
      <p class="ody-trip-lead">You’re invited to a trip</p>
      <p class="ody-trip-copy">Say what to call you. The others see this name next to your pin.</p>
      <div class="ody-trip-row">
        <input
          v-model="joinName" class="ody-in-sm" maxlength="40" placeholder="Your name"
          aria-label="Your name" autocomplete="given-name" data-test="join-name"
        >
        <button type="submit" class="ody-glowbtn" :disabled="busy || !joinName.trim()" data-test="join-submit">{{ busy ? 'Joining…' : 'Join trip' }}</button>
      </div>
      <p class="ody-trip-note">Joining shares nothing. Putting yourself on the map is a separate switch.</p>
      <button type="button" class="ody-trip-action is-quiet" data-test="join-cancel" @click="emit('cancel-join')">Not now</button>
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
        <!-- Inviting is what a new trip needs first, so this is the panel's one glowing button. -->
        <button type="button" class="ody-glowbtn ody-trip-copybtn" data-test="trip-copy" @click="shareLink()">
          {{ invite.label.value }}
        </button>
      </div>
      <template v-if="invite.showLink.value">
        <input
          class="ody-in-sm ody-trip-linkfield" readonly :value="trip.shareUrl" aria-label="Invite link"
          data-test="trip-link-field" @focus="invite.selectAll" @click="invite.selectAll"
        >
        <p class="ody-trip-note" role="status">Couldn’t copy it for you. Select the link above and copy it.</p>
      </template>
      <p v-else class="ody-trip-note" data-test="trip-link" :title="trip.shareUrl">
        Anyone with the link can join and see the map until the trip ends.
      </p>

      <!-- The label follows what has actually reached the server: a switch claiming you are on
           the map when you are not is worse than one that admits it failed. -->
      <button
        type="button" class="ody-trip-share" :class="{ 'is-on': sharing || stillOnMap, 'is-waiting': awaitingFix }" :disabled="busy"
        :aria-pressed="switchedOn" data-test="trip-share-toggle"
        @click="sharing || stillOnMap ? emit('stop-sharing') : emit('start-sharing')"
      >
        <span class="ody-trip-dot" />
        <span>{{ shareLabel }}</span>
      </button>
      <p class="ody-trip-note" data-test="trip-share-note">{{ shareNote }}</p>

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
        <div v-if="confirming === 'unshare'" class="ody-trip-confirm" data-test="unshare-confirm">
          <p class="ody-trip-note">Nobody in the trip will see this plan any more. You can add one again at any time.</p>
          <div class="ody-trip-confirm-actions">
            <button type="button" class="ody-trip-confirm-go" data-test="trip-plan-remove-confirm" @click="carryOut('unshare')">Take it off</button>
            <button type="button" class="ody-trip-action" data-test="confirm-cancel" @click="confirming = null">Cancel</button>
          </div>
        </div>
        <div v-else class="ody-trip-plan-foot">
          <span class="ody-trip-note">Added by {{ trip.sharedPlan.setBy }}</span>
          <button type="button" class="ody-trip-action" data-test="trip-plan-remove" @click="confirming = 'unshare'">Take off trip</button>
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
        <div v-if="confirming === 'end' || confirming === 'leave'" class="ody-trip-confirm">
          <p class="ody-trip-note" data-test="danger-note">
            <template v-if="confirming === 'end'">
              Deletes the trip, everyone in it and their positions, and tells them it has ended. This cannot be undone.
            </template>
            <template v-else>
              Your pin and your name go. The trip carries on without you, and you can rejoin from this browser.
            </template>
          </p>
          <div class="ody-trip-confirm-actions">
            <button
              type="button" class="ody-trip-confirm-go" :data-test="confirming === 'end' ? 'trip-end-confirm' : 'trip-leave-confirm'"
              :disabled="busy" @click="carryOut(confirming)"
            >
              {{ confirming === 'end' ? 'End it for everyone' : 'Leave trip' }}
            </button>
            <button type="button" class="ody-trip-action" data-test="confirm-cancel" @click="confirming = null">Cancel</button>
          </div>
        </div>
        <button
          v-else-if="trip.youAreHost" type="button" class="ody-trip-destructive" data-test="trip-end" @click="confirming = 'end'"
        >
          End trip
        </button>
        <button
          v-else type="button" class="ody-trip-destructive" data-test="trip-leave" @click="confirming = 'leave'"
        >
          Leave trip
        </button>
      </div>
    </div>

    <!-- 3. Signed in, not in a trip. -->
    <div v-else-if="account" class="ody-trip-body" data-test="trip-create">
      <form class="ody-trip-row" @submit.prevent="submitCreate">
        <input
          v-model="tripName" class="ody-in-sm" maxlength="60" placeholder="Trip name, like Lisbon weekend"
          aria-label="Trip name" data-test="trip-name"
        >
        <button type="submit" class="ody-glowbtn" :disabled="busy || !tripName.trim()" data-test="trip-create-submit">{{ busy ? 'Starting…' : 'Start trip' }}</button>
      </form>
      <p class="ody-trip-note">You get a link to send. It works for 30 days, then the trip deletes itself.</p>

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
      <p v-else class="ody-trip-note" data-test="no-providers">Group trips aren’t available here yet. Everything else works as usual.</p>
    </div>
  </section>
</template>
