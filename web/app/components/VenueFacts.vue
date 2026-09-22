<script setup lang="ts">
import { computed } from 'vue'
import type { Venue } from '~/types/api'

// The three things people want when they are standing in front of a place: where it is, what it is
// known for, and what to try. Shared by both detail cards. Each part hides when there is nothing.
const props = defineProps<{ venue: Venue; compact?: boolean }>()
const emit = defineEmits<{ copied: []; 'copy-failed': [] }>()

const tryThis = computed(() => props.venue.tryThis ?? [])
/** The API only returns verified items; say which kind of evidence backs them. */
const provenance = computed(() => (tryThis.value.some((item) => item.source === 'reviews') ? 'Praised in visitor reviews' : 'Widely known'))

async function copyAddress() {
  const address = props.venue.address
  if (!address) return
  try {
    await navigator.clipboard.writeText(address)
    emit('copied')
  } catch {
    emit('copy-failed')
  }
}
</script>

<template>
  <div class="ody-facts" :class="{ 'is-compact': compact }">
    <div v-if="venue.address" class="ody-facts-address" data-test="address">
      <span data-test="address-text">{{ venue.address }}</span>
      <button type="button" class="btn btn-ghost ody-copy" data-test="copy-address" aria-label="Copy address" title="Copy address" @click="copyAddress">
        <svg width="13" height="13" viewBox="0 0 16 16" fill="none" stroke="currentColor" stroke-width="1.3" stroke-linejoin="round" aria-hidden="true">
          <rect x="5.5" y="5.5" width="8" height="9" rx="1.6" /><path d="M10.5 3.2A1.7 1.7 0 0 0 8.9 2H4a1.7 1.7 0 0 0-1.7 1.7v6.1c0 .74.47 1.37 1.13 1.6" />
        </svg>
      </button>
    </div>

    <div v-if="venue.knownFor" data-test="known-for" style="margin-top: 10px">
      <div class="ody-mono" style="color: #9184d9">Known for</div>
      <p style="font-size: 13px; color: #cfd3e5; line-height: 1.5; margin-top: 3px">{{ venue.knownFor }}</p>
    </div>

    <div v-if="tryThis.length" data-test="try-this" style="margin-top: 10px">
      <div class="ody-mono" style="color: #9184d9">Try</div>
      <div style="display: flex; flex-wrap: wrap; gap: 6px; margin-top: 5px">
        <span v-for="item in tryThis" :key="item.name" class="ody-chip2 is-static" data-test="try-item">{{ item.name }}</span>
      </div>
      <div class="ody-mono" data-test="try-source" style="margin-top: 6px; text-transform: none; letter-spacing: 0.06em">{{ provenance }}</div>
    </div>
  </div>
</template>
