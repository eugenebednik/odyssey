<script setup lang="ts">
import { computed, onBeforeUnmount, onMounted, watch } from 'vue'
import ChoiceSheet from '~/components/ChoiceSheet.vue'
import OptionButton from '~/components/OptionButton.vue'
import { useLegal } from '~/composables/useLegal'
import { reported } from '~/lib/reports'
import { usePlannerStore } from '~/stores/planner'
import { useTripStore } from '~/stores/trip'

// One person in a group trip, and what can be done when they should not be there. Every line says what
// it does before it is pressed.
const planner = usePlannerStore()
const trips = useTripStore()
const legal = useLegal()

const person = computed(() => trips.person)
const name = computed(() => person.value?.displayName ?? '')
const iAmHost = computed(() => trips.trip?.youAreHost === true)
const reports = computed(() => reported(person.value?.reports))
const wrong = computed(() => (trips.error ? `That didn't work. ${trips.error}` : null))

onMounted(() => trips.dismissError())
onBeforeUnmount(() => trips.dismissError())
// They have left meanwhile.
watch(person, (now) => {
  if (now === null) planner.closeSheet()
}, { immediate: true })

async function doIt(what: () => Promise<boolean>) {
  if (!trips.busy && await what()) planner.closeSheet()
}
</script>

<template>
  <ChoiceSheet v-if="person" :title="name">
    <p v-if="reports" class="ody-sub ody-warn" data-test="person-reported">Reported: {{ reports }}.</p>
    <p v-if="wrong" class="ody-wrong" role="alert" data-test="person-wrong">{{ wrong }}</p>
    <div class="ody-options ody-person-can">
      <OptionButton
        v-if="iAmHost" :label="`Remove ${name} from the trip`" :detail="`${name} is out at once, and the link lets nobody new in.`" data-test="remove"
        @click="planner.openSheet('removePerson')"
      />
      <OptionButton v-if="reports" :label="`Keep ${name} in the trip`" detail="Everything is fine. The report is deleted." data-test="keep" @click="doIt(() => trips.dismissReports(person))" />
      <OptionButton
        v-if="!iAmHost && !person.isHost" :label="`Report ${name}`" :detail="`${trips.host?.displayName ?? 'Whoever'} started the trip and reads it. ${name} isn't told.`" data-test="report"
        @click="planner.openSheet('report')"
      />
      <OptionButton
        v-if="person.blocked" :label="`Unblock ${name}`" detail="You see each other on the map again." data-test="unblock" @click="doIt(() => trips.setBlocked(person!, false))"
      />
      <OptionButton
        v-else :label="`Block ${name}`" :detail="`You don't see each other on the map any more. ${name} isn't told.`" data-test="block" @click="doIt(() => trips.setBlocked(person!, true))"
      />
      <a v-if="person.isHost" class="ody-option" :href="legal.contactUrl" target="_blank" rel="noopener noreferrer" data-test="write-to-us">
        <span>Something wrong with {{ name }}?<small>{{ name }} started the trip and would read a report. Write to us instead.</small></span>
      </a>
    </div>
  </ChoiceSheet>
</template>

<style>
.ody-person-can { margin-top: 0.5rem; }
a.ody-option { text-decoration: none; }
</style>
