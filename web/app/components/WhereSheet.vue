<script setup lang="ts">
import { computed } from 'vue'
import ChoiceSheet from '~/components/ChoiceSheet.vue'
import WhereForm from '~/components/WhereForm.vue'
import { useWhere } from '~/composables/useWhere'
import { longName } from '~/lib/planner'
import { usePlannerStore } from '~/stores/planner'

// Another place for the same words, behind the Where cell.
const planner = usePlannerStore()
const { title } = useWhere()
const now = computed(() => longName(planner.place))
const words = computed(() => (planner.screen === 'pick' ? planner.wordsOnScreen : ''))
</script>

<template>
  <ChoiceSheet :title="title" focus="input">
    <p class="ody-sub ody-where-now">
      <template v-if="planner.choices">There is more than one.</template>
      <template v-else>
        {{ now ? `Now: ${now}.` : 'Now: where you are.' }}<template v-if="words"> I'll look for "{{ words }}" at the new place.</template>
      </template>
    </p>
    <WhereForm />
  </ChoiceSheet>
</template>

<style>
.ody-where-now { margin-bottom: 0.875rem; overflow-wrap: anywhere; }
</style>
