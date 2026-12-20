<script setup lang="ts">
import { computed, onBeforeUnmount, onMounted } from 'vue'
import type { Notice, VenueView } from '~/lib/planner'
import type { TravelMode } from '~/types/api'
import { TRAVEL_LABEL, formatPriceLevel, formatRating } from '~/utils/format'

// Venue detail. Desktop: floating glass card top-right. `compact`: the accent-tinted block at
// the top of the mobile sheet.
const props = defineProps<{ view: VenueView; mode: TravelMode; compact?: boolean }>()
const emit = defineEmits<{ 'change-mode': [mode: TravelMode]; pick: [id: string]; notify: [notice: Notice]; close: [] }>()

// A card that can only be closed by finding the same pin again is a card people get stuck with.
// Esc closes it, unless something on top of it (a dialog, a popover) already took the key.
function onKeydown(event: KeyboardEvent) {
  if (event.key === 'Escape' && !event.defaultPrevented) emit('close')
}
onMounted(() => document.addEventListener('keydown', onKeydown))
onBeforeUnmount(() => document.removeEventListener('keydown', onKeydown))

const onCopied = () => emit('notify', { label: 'Copied', message: 'Address copied', tone: 'info' })
const onCopyFailed = () => emit('notify', { label: 'Couldn’t copy', message: 'Your browser blocked the clipboard — select the address instead.' })

const rating = computed(() => {
  const parts = [formatRating(props.view.venue.rating, props.view.venue.ratingCount), formatPriceLevel(props.view.venue.priceLevel)]
  return parts.filter(Boolean).join(' · ') || null
})
</script>

<template>
  <section
    v-if="compact" class="ody-fx" data-test="detail-compact" :aria-label="view.venue.name"
    style="margin: 0 12px 10px; padding: 14px 16px; border-radius: 16px; background: rgba(145, 132, 217, 0.08); box-shadow: inset 0 0 0 1px rgba(145, 132, 217, 0.45), 0 0 24px rgba(145, 132, 217, 0.12)"
  >
    <div style="display: flex; align-items: flex-start; gap: 8px">
      <div style="min-width: 0; flex: 1">
        <div class="ody-mono" style="color: #9184d9">{{ view.venue.kind }}</div>
        <div style="font-weight: 500; font-size: 19px; letter-spacing: -0.01em; margin: 3px 0 5px">{{ view.venue.name }}</div>
      </div>
      <button type="button" class="ody-card-close" aria-label="Close" data-test="detail-close" @click="$emit('close')">✕</button>
    </div>
    <div style="display: flex; align-items: center; gap: 6px; font-size: 12px; flex-wrap: wrap">
      <span class="ody-status-dot" :style="{ color: view.status.dot }" />
      <span :style="{ color: view.status.color }">{{ view.status.statusText }}</span>
      <span style="color: #9397ab; display: inline-flex; align-items: center; gap: 5px">· {{ view.hoursText }} · {{ view.travel }}<TravelGlyph :mode="mode" /></span>
    </div>
    <div v-if="rating" class="ody-mono" data-test="rating" style="margin-top: 6px; letter-spacing: 0.06em">{{ rating }}</div>
    <VenueFacts :venue="view.venue" compact @copied="onCopied" @copy-failed="onCopyFailed" />
    <div style="display: flex; gap: 6px; margin-top: 12px">
      <a class="ody-glowbtn" :href="view.directionsUrl" target="_blank" rel="noopener noreferrer" style="flex: 1; min-height: 44px">Directions</a>
      <button
        type="button" class="btn btn-secondary" data-test="add-to-day" style="min-height: 44px; white-space: nowrap" :aria-pressed="view.picked"
        :disabled="view.pickDisabled" :title="view.pickDisabled ? '8 stops max' : undefined" :style="view.picked ? { color: '#d2cefd', borderColor: '#9184d9' } : undefined"
        @click="$emit('pick', view.venue.id)"
      >
        {{ view.picked ? 'In your day ✓' : 'Add to day' }}
      </button>
    </div>
  </section>

  <section
    v-else class="ody-glass ody-fx" data-test="detail" :aria-label="view.venue.name"
    style="position: absolute; right: 20px; top: 20px; width: 320px; max-height: calc(100% - 40px); border-radius: 18px; overflow: hidden; z-index: 2; display: flex; flex-direction: column"
  >
    <div class="ody-hair" style="position: absolute; left: 0; right: 0; top: 0" />
    <!-- The body scrolls so a long address or a chatty "known for" cannot push the buttons off screen. -->
    <button type="button" class="ody-card-close is-floating" aria-label="Close" data-test="detail-close" @click="$emit('close')">✕</button>
    <div class="ody-scroll" style="padding: 18px 20px 4px; min-height: 0">
    <div class="ody-mono" style="color: #9184d9; padding-right: 32px">{{ view.venue.kind }}</div>
    <h2 style="font-weight: 500; font-size: 22px; letter-spacing: -0.015em; margin: 4px 0 8px; line-height: 1.2">{{ view.venue.name }}</h2>
    <div style="display: flex; align-items: center; gap: 6px; font-size: 12px; margin-bottom: 6px; flex-wrap: wrap">
      <span class="ody-status-dot" :style="{ color: view.status.dot }" />
      <span :style="{ color: view.status.color }">{{ view.status.statusText }}</span>
      <span style="color: #9397ab">· today {{ view.hoursText }}</span>
    </div>
    <div v-if="rating" class="ody-mono" data-test="rating" style="margin-bottom: 10px; letter-spacing: 0.06em">{{ rating }}</div>
    <p style="font-size: 13px; color: #b2b6ca; line-height: 1.5; margin: 0 0 12px">{{ view.venue.blurb }}</p>
    <VenueFacts :venue="view.venue" style="margin-bottom: 14px" @copied="onCopied" @copy-failed="onCopyFailed" />
    <div style="display: flex; align-items: center; gap: 8px; margin-bottom: 8px">
      <span class="ody-mono">Getting there</span>
      <TravelToggle :mode="mode" style="margin-left: auto" @change="$emit('change-mode', $event)" />
    </div>
    <div style="display: grid; grid-template-columns: 1fr 1fr; gap: 8px; margin-bottom: 4px">
      <div class="ody-tile is-sm"><div class="ody-mono">Distance</div><div class="ody-tile-value">{{ view.dist }}</div></div>
      <div class="ody-tile is-sm"><div class="ody-mono" data-test="travel-label">{{ TRAVEL_LABEL[mode] }}</div><div class="ody-tile-value" data-test="travel-value">{{ view.travel }}</div></div>
    </div>
    </div>
    <div style="display: flex; gap: 8px; padding: 10px 20px 18px; flex: none">
      <a class="ody-glowbtn" :href="view.directionsUrl" target="_blank" rel="noopener noreferrer" style="flex: 1">Directions</a>
      <button
        type="button" class="btn btn-secondary" data-test="add-to-day" style="white-space: nowrap" :aria-pressed="view.picked" :disabled="view.pickDisabled"
        :title="view.pickDisabled ? '8 stops max' : undefined" :style="view.picked ? { color: '#d2cefd', borderColor: '#9184d9' } : undefined"
        @click="$emit('pick', view.venue.id)"
      >
        {{ view.picked ? 'In your day ✓' : 'Add to day' }}
      </button>
    </div>
  </section>
</template>
