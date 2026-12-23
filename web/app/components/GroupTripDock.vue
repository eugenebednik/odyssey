<script setup lang="ts">
import { useTripStore } from '~/stores/trip'

/**
 * Group trips, in a panel of their own.
 *
 * They used to live at the bottom of the planner console, sharing its vertical budget. That
 * worked until a trip had people in it: fifteen members is a list taller than the space left
 * over, and because the console clips its overflow, the plan header and the trip panel ended up
 * drawn on top of each other with "End trip" somewhere below the fold.
 *
 * A group is not a footnote to the planner anyway — it is the other half of the app — so it
 * gets its own glass panel on the right, bounded by the viewport, with the roster scrolling
 * inside it. However many people join, nothing else on screen moves.
 */
const trips = useTripStore()
const config = useRuntimeConfig()

onMounted(() => void trips.restore())

/**
 * The web has no real Apple flow yet (it needs an Apple Services ID), so this is reached only in
 * development, where the API's mock verifier accepts it. GroupTripPanel hides the button elsewhere.
 */
function signIn(provider: 'apple' | 'google'): void {
  void trips.signIn(provider, `mock:${provider}-local:local@example.com:Traveller`)
}

/** A real identity token from Google's button; the API verifies it before believing it. */
/** A real identity token from Apple, with the name Apple sends only the first time. */
function signInWithApple(idToken: string, name: string | undefined): void {
  void trips.signIn('apple', idToken, name)
}

function signInWithGoogle(idToken: string): void {
  void trips.signIn('google', idToken)
}
</script>

<template>
  <aside
    class="ody-glass ody-fx ody-trip-dock" aria-label="Group trip" data-test="trip-dock"
  >
    <GroupTripPanel
      :account="trips.account" :trip="trips.trip" :my-trips="trips.myTrips" :sharing="trips.sharing" :awaiting-fix="trips.awaitingFix"
      :busy="trips.busy" :error="trips.error" :notice="trips.notice" :joining="trips.joining" :panel-hidden="trips.panelHidden" :left="trips.left" :providers="trips.providers"
      :google-client-id="config.public.googleClientId" :apple-services-id="config.public.appleServicesId"
      @sign-in="signIn" @google-credential="signInWithGoogle" @apple-credential="signInWithApple" @sign-out="trips.signOut" @show="trips.showPanel" @create="trips.create" @join="trips.join" @open="trips.open"
      @start-sharing="trips.startSharing" @stop-sharing="trips.stopSharing"
      @leave="trips.leave" @end="trips.end" @close="trips.hidePanel" @dismiss-notice="trips.dismissNotice"
      @unshare-plan="trips.unsharePlan" @rejoin="trips.rejoin" @forget-left="trips.forgetLeftTrip"
    />
  </aside>
</template>
