<script setup lang="ts">
import type { AgentStep } from '~/lib/planner'

// State D — the agent shows its work while the search runs.
defineProps<{ steps: AgentStep[] }>()
</script>

<template>
  <div role="status" aria-live="polite" style="display: flex; flex-direction: column; gap: 10px">
    <div v-for="(step, i) in steps" :key="i" class="ody-step" :style="{ animationDelay: `${i * 90}ms` }">
      <span class="ody-step-ring" :class="{ 'is-active': step.active }" />{{ step.text }}
    </div>
    <div class="ody-shimmer" style="margin-top: 6px" />
  </div>
</template>
