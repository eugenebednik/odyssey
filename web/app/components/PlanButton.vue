<script setup lang="ts">
import { computed } from 'vue'
import { MIN_STOPS } from '~/lib/planner'

// "Plan my day". Needs at least two ticked places. Until then it stays focusable but dimmed,
// glow-less and inert, and its label says what is missing. The reason used to live in a tooltip,
// which no phone shows: a first visit tapped a dim button and nothing happened, with no word why.
const props = defineProps<{ count: number; ready: boolean }>()
const emit = defineEmits<{ plan: [] }>()

// The button keeps its name and adds what is missing, so it reads as the same control before and
// after, and fits on one line beside "New request" in a 410px console.
const missingLabel = computed(() => {
  const missing = Math.max(1, MIN_STOPS - props.count)
  return props.count === 0 ? `pick ${MIN_STOPS} places` : `pick ${missing} more`
})

function onClick() {
  if (props.ready) emit('plan')
}
</script>

<template>
  <button
    type="button" class="ody-glowbtn" data-test="plan-button" :aria-disabled="!ready" @click="onClick"
  >
    Plan my day<span v-if="count >= MIN_STOPS" class="ody-mono" data-test="plan-count" style="color: inherit; opacity: 0.85">· {{ count }}</span>
    <span v-else data-test="plan-missing" style="font-weight: 400"> · {{ missingLabel }}</span>
  </button>
</template>
