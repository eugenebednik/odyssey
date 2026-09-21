<script setup lang="ts">
import { computed, ref } from 'vue'
import { useDismiss } from '~/composables/useDismiss'
import { datePart, isLocalTime, joinLocalTime, timePart, type LocalTime } from '~/utils/time'

// Not in the mockups: the planned time must be changeable, exactly like the location. It borrows
// the location pill's language — live clock is tagged "device" (accent), an override "set by you"
// (amber) — so it reads as part of the same design.
const props = defineProps<{ localTime: LocalTime; overridden: boolean; mobile?: boolean; compact?: boolean }>()
const emit = defineEmits<{ set: [value: LocalTime]; now: [] }>()

const open = ref(false)
const root = ref<HTMLElement | null>(null)
useDismiss(root, open, () => (open.value = false))

const date = computed(() => datePart(props.localTime))
const time = computed(() => timePart(props.localTime))

function update(nextDate: string, nextTime: string) {
  const next = joinLocalTime(nextDate, nextTime)
  if (isLocalTime(next) && next !== props.localTime) emit('set', next)
}

function onDate(event: Event) {
  update((event.target as HTMLInputElement).value, time.value)
}

function onTime(event: Event) {
  update(date.value, (event.target as HTMLInputElement).value.slice(0, 5))
}

function backToNow() {
  emit('now')
  open.value = false
}
</script>

<template>
  <div ref="root" style="position: relative" :style="mobile ? undefined : { marginLeft: 'auto' }">
    <button
      v-if="mobile" type="button" class="ody-glass ody-pill" data-test="time-trigger" aria-haspopup="dialog"
      :aria-expanded="open" title="Change time" @click="open = !open"
    >
      <span class="ody-mono" style="color: #9184d9; font-size: 11px">{{ time }}</span>
      <span v-if="overridden" class="ody-mono ody-src-manual" data-test="source">set by you</span>
      <span class="ody-pill-action">✎</span>
    </button>
    <button
      v-else type="button" class="ody-clock" data-test="time-trigger" aria-haspopup="dialog" :aria-expanded="open"
      title="Change time" @click="open = !open"
    >
      <span class="ody-mono ody-clock-time">{{ time }}</span>
      <span class="ody-mono" :class="overridden ? 'ody-src-manual' : 'ody-src-device'" data-test="source">
        {{ overridden ? (compact ? 'set' : 'set by you') : 'device' }}
      </span>
    </button>

    <div
      v-if="open" class="ody-glass ody-pop ody-fx" role="dialog" aria-label="Planning time" data-test="time-popover"
      style="right: 0; top: calc(100% + 8px)"
    >
      <div class="ody-hair" />
      <div style="display: flex; align-items: center; gap: 8px; margin-bottom: 12px">
        <span class="ody-mono" style="color: #9184d9">Planning for</span>
        <span class="ody-mono" :class="overridden ? 'ody-src-manual' : 'ody-src-device'" style="margin-left: auto">
          {{ overridden ? 'set by you' : 'device time' }}
        </span>
      </div>
      <div style="display: grid; grid-template-columns: repeat(auto-fit, minmax(140px, 1fr)); gap: 8px">
        <label>
          <span class="ody-sr">Date</span>
          <input class="ody-in-sm" type="date" :value="date" data-test="date-input" @change="onDate">
        </label>
        <label>
          <span class="ody-sr">Time</span>
          <input class="ody-in-sm" type="time" :value="time" data-test="time-input" @change="onTime">
        </label>
      </div>
      <p style="font-size: 12px; color: #9397ab; line-height: 1.5; margin-top: 10px">
        Opening hours are checked against this time at the place you’re searching.
      </p>
      <div style="display: flex; align-items: center; margin-top: 10px">
        <button type="button" class="btn btn-ghost" data-test="now" :disabled="!overridden" style="font-size: 12px; min-height: 32px" @click="backToNow">
          ↺ Now
        </button>
        <button type="button" class="btn btn-secondary" style="margin-left: auto; font-size: 12px; min-height: 32px" @click="open = false">Done</button>
      </div>
    </div>
  </div>
</template>
