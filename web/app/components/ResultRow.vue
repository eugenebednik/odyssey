<script setup lang="ts">
import type { VenueView } from '~/lib/planner'
import type { TravelMode } from '~/types/api'

// State E result row. `compact` is the mobile sheet variant (no hours bar, walk time on the right).
defineProps<{ view: VenueView; nowX: number; mode: TravelMode; compact?: boolean }>()
defineEmits<{ select: [id: string] }>()
</script>

<template>
  <button
    type="button" class="ody-row ody-fx" :class="{ 'is-selected': view.selected, 'is-compact': compact }"
    :aria-pressed="view.selected" :style="{ animationDelay: `${view.index * 70}ms` }" @click="$emit('select', view.venue.id)"
  >
    <span class="ody-num">{{ view.n2 }}</span>

    <template v-if="compact">
      <span style="flex: 1; min-width: 0">
        <span style="display: block; font-weight: 500; font-size: 14px; overflow: hidden; text-overflow: ellipsis; white-space: nowrap">{{ view.venue.name }}</span>
        <span style="font-size: 12px; color: #9397ab; display: flex; gap: 6px; align-items: center; margin-top: 2px">
          <span class="ody-status-dot" data-test="dot" :style="{ color: view.status.dot, width: '5px', height: '5px' }" />
          <span data-test="status">{{ view.status.statusText }}</span> · {{ view.hoursText }}
        </span>
      </span>
      <span class="ody-mono" style="letter-spacing: 0.04em; white-space: nowrap; display: inline-flex; align-items: center; gap: 5px" data-test="meta"><TravelGlyph :mode="mode" />{{ view.travel }}</span>
    </template>

    <span v-else style="flex: 1; min-width: 0">
      <span style="display: flex; justify-content: space-between; gap: 8px; align-items: baseline">
        <span style="font-weight: 500; font-size: 14.5px; min-width: 0; overflow: hidden; text-overflow: ellipsis">{{ view.venue.name }}</span>
        <span class="ody-mono" style="letter-spacing: 0.04em; white-space: nowrap; display: inline-flex; align-items: center; gap: 5px" data-test="meta">{{ view.dist }} · {{ view.travel }}<TravelGlyph :mode="mode" /></span>
      </span>
      <span style="display: block; font-size: 12px; color: #9397ab; margin-top: 2px">{{ view.venue.kind }}</span>
      <span style="display: flex; align-items: center; gap: 8px; margin-top: 8px">
        <span class="ody-track" data-test="track">
          <span
            v-for="(seg, i) in view.segments" :key="i" class="ody-track-seg" :class="{ 'is-closed': view.status.isClosed }"
            :style="{ left: `${seg.left}%`, width: `${seg.width}%` }"
          />
          <span class="ody-track-now" data-test="now" :style="{ left: `${nowX}%` }" />
        </span>
        <span style="font-size: 11px; white-space: nowrap" :style="{ color: view.status.color }" data-test="status">{{ view.status.statusText }}</span>
      </span>
    </span>
  </button>
</template>
