<script setup lang="ts">
import { onMounted, watch } from 'vue'
import ChoiceSheet from '~/components/ChoiceSheet.vue'
import SignInButtons from '~/components/SignInButtons.vue'
import { usePlannerStore } from '~/stores/planner'
import { useTripStore } from '~/stores/trip'

// "Go together as a group", signed out. Once it is known who this is, the next question comes by
// itself: what the trip is called.
const planner = usePlannerStore()
const trips = useTripStore()

onMounted(() => {
  trips.dismissError()
  void trips.start()
  watch(() => trips.isSignedIn, (signedIn) => {
    if (signedIn) planner.openSheet('tripName')
  }, { immediate: true })
})
</script>

<template>
  <ChoiceSheet title="Sign in to start the trip">
    <p class="ody-sub">Only the person who starts a trip signs in. Your day stays right here.</p>
    <SignInButtons class="ody-sign-in-first" />
    <p class="ody-mut">I keep your name and email for the account.</p>
  </ChoiceSheet>
</template>

<style>
.ody-sign-in-first { margin: 0.75rem 0; }
</style>
