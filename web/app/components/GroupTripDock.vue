<script setup lang="ts">
import { computed } from 'vue'
import { useTripStore } from '~/stores/trip'

/**
 * Group trips, in a panel of their own, right of the map.
 *
 * They used to live at the bottom of the planner console, sharing its vertical budget. That
 * worked until a trip had people in it: fifteen members is a list taller than the space left
 * over, and because the console clips its overflow, the plan header and the trip panel ended up
 * drawn on top of each other with "End trip" somewhere below the fold.
 *
 * The right-hand column is shared with the venue card, so the dock folds into a small button
 * while a card is open instead of sitting underneath it. It also starts folded for somebody who
 * is not signed in, so a first visit shows one place to start (the prompt) rather than two.
 */
const props = defineProps<{ collapsed: boolean }>()
const emit = defineEmits<{ expand: [], collapse: [] }>()

const trips = useTripStore()
const config = useRuntimeConfig()

onMounted(() => void trips.restore())

/**
 * Reached only in development without an Apple Services ID, where the API's mock verifier
 * accepts it. GroupTripPanel hides the button elsewhere.
 */
function signIn(provider: 'apple' | 'google'): void {
  void trips.signIn(provider, `mock:${provider}-local:local@example.com:Traveller`)
}

/** A real identity token from Apple, with the name Apple sends only the first time. */
function signInWithApple(idToken: string, name: string | undefined): void {
  void trips.signIn('apple', idToken, name)
}

/** A real identity token from Google's button; the API verifies it before believing it. */
function signInWithGoogle(idToken: string): void {
  void trips.signIn('google', idToken)
}

/** One line on the folded button: what the trip is doing, or what the panel is for. */
const summary = computed(() => {
  if (trips.trip) {
    return `${trips.trip.name} · ${trips.pins.length} of ${trips.trip.members.length} on the map`
  }
  if (trips.account) return 'Start a trip and invite people'
  return 'See where everyone is'
})
</script>

<template>
  <button
    v-if="props.collapsed" type="button" class="ody-glass ody-fx ody-trip-dock-pill" data-test="trip-dock-pill"
    :aria-label="`Group trip: ${summary}. Open the group trip panel`" @click="emit('expand')"
  >
    <span class="ody-trip-dot" :class="{ 'is-on': trips.sharing ? !trips.awaitingFix : trips.stillOnMap }" />
    <span class="ody-mono" style="color: #b2b6ca">Group trip</span>
    <span class="ody-trip-dock-pill-summary">{{ summary }}</span>
  </button>
  <aside
    v-else class="ody-glass ody-fx ody-trip-dock" aria-label="Group trip" data-test="trip-dock"
  >
    <GroupTripPanel
      :account="trips.account" :trip="trips.trip" :my-trips="trips.myTrips" :sharing="trips.sharing" :awaiting-fix="trips.awaitingFix" :still-on-map="trips.stillOnMap"
      :busy="trips.busy" :error="trips.error" :notice="trips.notice" :joining="trips.joining" :panel-hidden="false" :left="trips.left" :providers="trips.providers"
      :google-client-id="config.public.googleClientId" :apple-services-id="config.public.appleServicesId" collapsible
      @sign-in="signIn" @google-credential="signInWithGoogle" @apple-credential="signInWithApple" @sign-out="trips.signOut" @show="emit('expand')" @create="trips.create" @join="trips.join"
      @cancel-join="trips.cancelJoining" @open="trips.open"
      @start-sharing="trips.startSharing" @stop-sharing="trips.stopSharing"
      @leave="trips.leave" @end="trips.end" @close="emit('collapse')" @dismiss-notice="trips.dismissNotice"
      @unshare-plan="trips.unsharePlan" @rejoin="trips.rejoin" @forget-left="trips.forgetLeftTrip"
    />
  </aside>
</template>
