<script setup lang="ts">
// "Plan my day". Needs at least two ticked places; until then it stays focusable (so the tooltip
// and screen readers can explain why) but dimmed, glow-less and inert.
const props = defineProps<{ count: number; ready: boolean }>()
const emit = defineEmits<{ plan: [] }>()

function onClick() {
  if (props.ready) emit('plan')
}
</script>

<template>
  <button
    type="button" class="ody-glowbtn" data-test="plan-button" :aria-disabled="!ready" :title="ready ? undefined : 'Pick at least two places'"
    @click="onClick"
  >
    Plan my day<span v-if="count > 0" class="ody-mono" data-test="plan-count" style="color: inherit; opacity: 0.85">· {{ count }}</span>
  </button>
</template>
