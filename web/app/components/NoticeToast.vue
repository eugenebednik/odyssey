<script setup lang="ts">
import { computed, onBeforeUnmount, watch } from 'vue'
import type { Notice } from '~/lib/planner'

// A glass toast. Two kinds, told apart because they ask different things of the reader:
//  · a confirmation ("Address copied") is accent, polite, and goes by itself;
//  · a problem is amber, interrupts a screen reader, and stays until it is dismissed: a message
//    that vanishes after six seconds is gone before a slow reader has read what to do about it.
const props = defineProps<{ notice: Notice | null }>()
const emit = defineEmits<{ dismiss: [] }>()

const isInfo = computed(() => props.notice?.tone === 'info')

let timer: ReturnType<typeof setTimeout> | undefined
watch(
  () => props.notice,
  (next) => {
    clearTimeout(timer)
    if (next?.tone === 'info') timer = setTimeout(() => emit('dismiss'), 4000)
  },
  { immediate: true },
)
onBeforeUnmount(() => clearTimeout(timer))
</script>

<template>
  <div
    v-if="notice" class="ody-glass ody-toast ody-fx" :class="{ 'is-info': isInfo }" data-test="toast"
    :role="isInfo ? 'status' : 'alert'"
  >
    <div style="min-width: 0">
      <div class="ody-mono" :style="{ color: isInfo ? '#9184d9' : '#e4c78a' }">● {{ notice.label }}</div>
      <div style="font-size: 13px; color: #cfd3e5; line-height: 1.5; margin-top: 2px">{{ notice.message }}</div>
    </div>
    <button type="button" class="btn btn-ghost ody-toast-close" aria-label="Dismiss" data-test="toast-dismiss" @click="$emit('dismiss')">✕</button>
  </div>
</template>
