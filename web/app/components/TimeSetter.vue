<script setup lang="ts">
import { computed, ref } from 'vue'
import { useDismiss } from '~/composables/useDismiss'
import { datePart, formatClock, isLocalTime, joinLocalTime, timePart, type LocalTime, type TimeFormat } from '~/utils/time'

// Not in the mockups: the planned time must be changeable, exactly like the location. It borrows
// the location pill's language — anything the user set is tinted amber; anything the app
// worked out is left in accent or plain text
// (amber) — so it reads as part of the same design.
const props = withDefaults(defineProps<{ localTime: LocalTime; overridden: boolean; format?: TimeFormat; mobile?: boolean }>(), { format: '24h' })
const emit = defineEmits<{ set: [value: LocalTime]; now: []; format: [format: TimeFormat] }>()

const open = ref(false)
const root = ref<HTMLElement | null>(null)
const panel = ref<HTMLElement | null>(null)
useDismiss([root, panel], open, () => (open.value = false))

const date = computed(() => datePart(props.localTime))
const time = computed(() => timePart(props.localTime))
/** What the trigger shows: the same time, in the user's clock. */
const shown = computed(() => formatClock(time.value, props.format))

function update(nextDate: string, nextTime: string) {
  const next = joinLocalTime(nextDate, nextTime)
  if (isLocalTime(next) && next !== props.localTime) emit('set', next)
}

function onDate(event: Event) {
  update((event.target as HTMLInputElement).value, time.value)
}

function onTime(next: string) {
  update(date.value, next)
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
      :aria-expanded="open" :title="overridden ? 'Change time (edited)' : 'Change time'"
      :aria-label="`Planning time ${shown}${overridden ? ', edited' : ''}. Change time`" @click="open = !open"
    >
      <span class="ody-mono" :class="{ 'is-edited': overridden }" style="color: #9184d9; font-size: 11px">{{ shown }}</span>
      <span class="ody-pill-action">✎</span>
    </button>
    <button
      v-else type="button" class="ody-clock" data-test="time-trigger" aria-haspopup="dialog" :aria-expanded="open"
      :title="overridden ? 'Change time (edited)' : 'Change time'"
      :aria-label="`Planning time ${shown}${overridden ? ', edited' : ''}. Change time`" @click="open = !open"
    >
      <!-- An override is shown by tinting the time amber and adding a pencil, rather than
           spelling it out: the words cost ~70px the 410px panel does not have. Screen
           readers still get it, from the button's label. -->
      <span class="ody-mono ody-clock-time" :class="{ 'is-edited': overridden }">{{ shown }}</span>
      <span v-if="overridden" class="ody-clock-edited" data-test="source" aria-hidden="true">✎</span>
    </button>

    <!-- On a phone it spans the screen, as the radius popover does. Anchored to the pill's right
         edge it started off the left of a 360px screen, with the date field cut in half. -->
    <Teleport defer to="#ody-overlays" :disabled="!mobile">
    <div
      v-if="open" ref="panel" class="ody-glass ody-pop ody-fx" role="dialog" aria-label="Planning time" data-test="time-popover"
      :style="mobile
        ? { left: '16px', right: '16px', top: 'calc(64px + env(safe-area-inset-top))', width: 'auto' }
        : { right: 0, top: 'calc(100% + 8px)' }"
    >
      <div class="ody-hair" />
      <div style="display: flex; align-items: center; gap: 8px; margin-bottom: 12px">
        <span class="ody-mono" style="color: #9184d9">Planning for</span>
        <span v-if="overridden" class="ody-mono is-edited" style="margin-left: auto">edited</span>
      </div>
      <div style="display: grid; grid-template-columns: repeat(auto-fit, minmax(140px, 1fr)); gap: 8px">
        <label>
          <span class="ody-sr">Date</span>
          <input class="ody-in-sm" type="date" :value="date" data-test="date-input" @change="onDate">
        </label>
        <TimeField :model-value="time" :format="format" @update:model-value="onTime" />
      </div>
      <p style="font-size: 12px; color: #9397ab; line-height: 1.5; margin-top: 10px">
        Opening hours are checked against this time at the place you’re searching.
      </p>
      <div style="display: flex; align-items: center; margin-top: 10px">
        <button type="button" class="btn btn-ghost" data-test="now" :disabled="!overridden" style="font-size: 12px; min-height: 32px" @click="backToNow">
          ↺ Now
        </button>
        <div class="ody-seg ody-units" role="group" aria-label="Clock format" data-test="format-toggle" style="margin-left: 8px">
          <button type="button" data-test="format-12h" :aria-pressed="format === '12h'" @click="$emit('format', '12h')">12h</button>
          <button type="button" data-test="format-24h" :aria-pressed="format === '24h'" @click="$emit('format', '24h')">24h</button>
        </div>
        <button type="button" class="btn btn-secondary" style="margin-left: auto; font-size: 12px; min-height: 32px" @click="open = false">Done</button>
      </div>
    </div>
    </Teleport>
  </div>
</template>
