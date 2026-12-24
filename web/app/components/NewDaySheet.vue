<script setup lang="ts">
import { computed } from 'vue'
import ChoiceSheet from '~/components/ChoiceSheet.vue'
import { shortName } from '~/lib/planner'
import { usePlannerStore } from '~/stores/planner'

// A day can only be in one area. What somebody picked is never thrown away without asking.
const planner = usePlannerStore()
const there = computed(() => shortName(planner.pendingPlace))
const old = computed(() => planner.place?.city?.trim() || planner.placeName || 'the first area')
const count = planner.picks.length
const places = count === 1 ? 'place' : `${count} places`
const goes = planner.day ? `your ${places} and your day in ${old.value}` : `your ${places}`
</script>

<template>
  <ChoiceSheet :title="there ? `Start a new day in ${there}?` : 'Start a new day where you are?'">
    <p class="ody-sub">
      {{ there ? `${there} is` : 'You are' }} far from the {{ places }} you picked in {{ old }}. A day can only be in one area, so a new day {{ there ? 'there' : 'here' }} removes {{ goes }}.
    </p>
    <template #foot>
      <button type="button" class="btn glow" data-test="new-day" @click="planner.startNewDay()">{{ there ? `Start a new day in ${there}` : 'Start a new day here' }}</button>
      <button type="button" class="btn is-ghost" data-test="keep-day" @click="planner.keepDay()">Keep my day in {{ old }}</button>
    </template>
  </ChoiceSheet>
</template>
