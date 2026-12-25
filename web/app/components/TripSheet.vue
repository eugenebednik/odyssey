<script setup lang="ts">
import { computed, onBeforeUnmount, onMounted } from 'vue'
import ChoiceSheet from '~/components/ChoiceSheet.vue'
import { usePlannerStore } from '~/stores/planner'
import { useTripStore } from '~/stores/trip'

// Asked once, before something in a group trip that cannot be taken back or that the others notice:
// leaving it, ending it, taking the day off, removing somebody. When it is done, the trip's page sees to the rest.
const planner = usePlannerStore()
const trips = useTripStore()

const QUESTIONS = {
  leaveTrip: {
    // Nobody gets into a trip that is over: then there is no way back.
    title: 'Leave this trip?', text: () => (trips.over ? 'Your name is deleted from the trip.' : 'Your name and place on the map are deleted. You can join again with the same link.'),
    no: 'Stay', yes: 'Leave the trip', run: trips.leave,
  },
  endTrip: {
    title: 'End the trip for everyone?', text: () => "The link stops working, and everyone's place on the map is deleted. This can't be undone.",
    no: 'Keep the trip', yes: 'End it for everyone', run: trips.end,
  },
  removePerson: {
    title: `Remove ${trips.person?.displayName} from the trip?`,
    text: () => `${trips.person?.displayName}'s name and place on the map are deleted. The link lets nobody new in until you open it again.`,
    no: `Keep ${trips.person?.displayName}`, yes: `Remove ${trips.person?.displayName}`, run: async () => { if (trips.person) await trips.removeMember(trips.person) },
  },
  removePlan: { title: 'Take the day off for everyone?', text: () => null, no: 'Keep it', yes: 'Take it off', run: trips.unsharePlan },
}
const asked = QUESTIONS[planner.sheet as keyof typeof QUESTIONS]
const wrong = computed(() => (trips.error ? `That didn't work. ${trips.error}` : null))

// What went wrong here is said here, and nowhere else.
onMounted(() => trips.dismissError())
onBeforeUnmount(() => trips.dismissError())

async function yes() {
  if (trips.busy) return
  await asked.run()
  // Still in the trip: the day was taken off, or it did not work, which is said right here.
  if (trips.trip && !trips.error) planner.closeSheet()
}
</script>

<template>
  <ChoiceSheet :title="asked.title">
    <p v-if="asked.text()" class="ody-sub">{{ asked.text() }}</p>
    <p v-if="wrong" class="ody-wrong" role="alert" data-test="question-wrong">{{ wrong }}</p>
    <template #foot>
      <button type="button" class="btn" data-test="question-no" @click="planner.closeSheet()">{{ asked.no }}</button>
      <button type="button" class="btn is-danger" :aria-disabled="trips.busy || undefined" data-test="question-yes" @click="yes">{{ asked.yes }}</button>
    </template>
  </ChoiceSheet>
</template>
