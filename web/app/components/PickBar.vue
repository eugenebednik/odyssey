<script setup lang="ts">
import { computed } from 'vue'
import BottomBar from '~/components/BottomBar.vue'
import { focusFirst } from '~/composables/useFocus'
import { usePlannerStore } from '~/stores/planner'

// Step 2: from "Add 2 or more places" to "Plan my day". The planner says what is next; here it gets
// its button. Step 1 has it too, once there is something to plan.
const planner = usePlannerStore()

const wait = computed(() => (planner.bar.kind === 'retry' ? planner.retryIn : 0))
function press() {
  switch (planner.bar.kind) {
    case 'stop': return planner.stop()
    case 'retry': return planner.retry()
    case 'widen': return planner.widen()
    case 'anotherDay':
      planner.setWhen({ kind: 'at', local: planner.openAgain! })
      // The button is gone: what it has changed is under the heading.
      return void focusFirst(() => document.querySelector('.ody-panel'), 'h1')
    case 'plan': case 'update': case 'back': return planner.openDay()
  }
}
</script>

<template>
  <BottomBar
    v-if="planner.bar.kind !== 'none'" :action="planner.bar.kind" :text="wait > 0 ? `Try again in ${wait} s` : planner.bar.text" :glow="planner.bar.glows && planner.bar.kind !== 'stop' && wait === 0"
    :disabled="wait > 0" @press="press"
  />
  <!-- With nothing further out to look at, the list says what else to try. -->
  <BottomBar v-else-if="planner.current?.state !== 'empty'" :text="planner.bar.text" :hint="planner.picks.length" />
</template>
