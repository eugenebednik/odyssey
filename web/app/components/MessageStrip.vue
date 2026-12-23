<script setup lang="ts">
import { onBeforeUpdate, onUpdated, ref } from 'vue'
import type { Message } from '~/lib/planner'

// The one message, above the bar: what was just done, with the way back; or what went wrong, with
// "Try again". The page's live region reads it out, so it is not announced here a second time.
defineProps<{ message: Message }>()
defineEmits<{ undo: []; retry: [] }>()

// The button of one message is gone with it. When the next one has a button too ("Join again" did not
// work: "Try again"), the focus goes over to that.
const el = ref<HTMLElement | null>(null)
let held = false
onBeforeUpdate(() => (held = el.value?.contains(document.activeElement) ?? false))
onUpdated(() => {
  if (held && document.activeElement === document.body) el.value?.querySelector('button')?.focus({ preventScroll: true })
})
</script>

<template>
  <div ref="el" class="ody-strip" data-test="message">
    <span>{{ message.text }}</span>
    <button v-if="message.undo" type="button" class="ody-link" data-test="undo" @click="$emit('undo')">Undo</button>
    <button v-else-if="message.retry" type="button" class="ody-link" data-test="message-retry" @click="$emit('retry')">Try again</button>
    <button v-else-if="message.action" type="button" class="ody-link" data-test="message-action" @click="message.action.run()">{{ message.action.label }}</button>
  </div>
</template>
