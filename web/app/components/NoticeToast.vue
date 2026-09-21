<script setup lang="ts">
import { onBeforeUnmount, watch } from 'vue'
import type { Notice } from '~/lib/planner'

// Errors stay quiet: a glass toast with an amber mono label, gone after a few seconds.
const props = defineProps<{ notice: Notice | null }>()
const emit = defineEmits<{ dismiss: [] }>()

let timer: ReturnType<typeof setTimeout> | undefined
watch(
  () => props.notice,
  (next) => {
    clearTimeout(timer)
    if (next) timer = setTimeout(() => emit('dismiss'), 6000)
  },
  { immediate: true },
)
onBeforeUnmount(() => clearTimeout(timer))
</script>

<template>
  <div v-if="notice" class="ody-glass ody-toast ody-fx" role="alert">
    <div style="min-width: 0">
      <div class="ody-mono" style="color: #e4c78a">● {{ notice.label }}</div>
      <div style="font-size: 13px; color: #cfd3e5; line-height: 1.5; margin-top: 2px">{{ notice.message }}</div>
    </div>
    <button type="button" class="btn btn-ghost" aria-label="Dismiss" style="font-size: 12px; color: #b2b6ca; padding: 4px 8px" @click="$emit('dismiss')">✕</button>
  </div>
</template>
