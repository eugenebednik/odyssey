<script lang="ts">
import type { StopRow } from '~/lib/planner'

/** What is on screen of a stop. A day that somebody sent has no more than the first four. */
export type ShownStop = Pick<StopRow, 'number' | 'time'> & { stop: { id: string; name: string; note?: string }; stayText: string }
  & Partial<Pick<StopRow, 'dim' | 'stay' | 'canStayLonger' | 'canStayShorter' | 'canGoEarlier' | 'canGoLater' | 'warning' | 'warningFix' | 'open'>>
</script>

<script setup lang="ts">
import AppIcon from '~/components/AppIcon.vue'
import { formatMinutes } from '~/utils/format'

// One stop: when, how long, and what is in the way of it, with the one press that puts it right.
// "Change" opens it where it stands. A dimmed button there stays a button, so that the focus does not
// fall off it when a stop has become the first one or the stay cannot be longer.
defineProps<{
  row: ShownStop
  /** It can be opened and changed. */
  editable?: boolean
  /** Its pin is pointed at. */
  hot?: boolean
}>()
defineEmits<{ open: []; stay: [by: number]; move: [by: 1 | -1]; first: []; time: []; remove: []; hot: [on: boolean] }>()
</script>

<template>
  <li>
    <slot name="leg" />
    <div
      class="ody-stop ody-thread" :class="{ 'is-open': row.open, 'is-hot': hot }" :data-stop="row.stop.id" data-test="stop"
      @pointerenter="$event.pointerType === 'mouse' && $emit('hot', true)" @pointerleave="$emit('hot', false)"
    >
      <component
        :is="editable ? 'button' : 'div'" :type="editable ? 'button' : undefined" class="ody-stop-main" :aria-expanded="editable ? row.open === true : undefined"
        data-test="stop-open" v-on="editable ? { click: () => $emit('open') } : {}"
      >
        <span class="ody-badge ody-num is-on"><span class="ody-sr">Stop </span>{{ row.number }}</span>
        <span class="ody-stop-text">
          <b>{{ row.stop.name }}</b><span class="ody-sr">. </span>
          <span v-if="row.time" class="ody-stop-time" :class="{ 'is-dim': row.dim }" data-test="stop-time">{{ row.time }}</span><span class="ody-sr">. </span>
          <span v-if="row.stayText" class="ody-stop-stay" data-test="stop-stay">{{ row.stayText }}</span>
        </span>
        <span v-if="editable" class="ody-stop-change"><span class="ody-sr">. </span>{{ row.open ? 'Done' : 'Change' }}</span>
      </component>
      <div v-if="row.warning" class="ody-stop-warning" data-test="stop-warning">
        <p><AppIcon name="clock" small />{{ row.warning }}</p>
        <button v-if="editable && row.warningFix === 'goFirst'" type="button" class="ody-link" data-test="stop-fix" @click="$emit('first')">Go here first</button>
        <button v-else-if="editable && row.warningFix === 'anotherTime'" type="button" class="ody-link" data-test="stop-fix" @click="$emit('time')">Choose another time</button>
        <!-- Opened, it has "Remove" already. -->
        <button v-else-if="editable && row.warningFix === 'remove' && !row.open" type="button" class="ody-link" data-test="stop-fix" @click="$emit('remove')">Remove it</button>
      </div>
      <div v-if="editable && row.open" class="ody-stop-edit" data-test="stop-edit">
        <p v-if="row.stop.note">{{ row.stop.note }}</p>
        <div class="ody-stay" role="group" aria-label="How long to stay">
          <button type="button" aria-label="Stay 15 minutes less" :aria-disabled="!row.canStayShorter" data-test="stay-less" @click="$emit('stay', -15)"><AppIcon name="minus" /></button>
          <span>Stay <b>{{ formatMinutes(row.stay ?? 0) }}</b></span>
          <button type="button" aria-label="Stay 15 minutes longer" :aria-disabled="!row.canStayLonger" data-test="stay-longer" @click="$emit('stay', 15)"><AppIcon name="plus" /></button>
        </div>
        <div class="ody-stop-moves">
          <button type="button" class="btn" :aria-disabled="!row.canGoEarlier" data-test="earlier" @click="$emit('move', -1)">Go earlier</button>
          <button type="button" class="btn" :aria-disabled="!row.canGoLater" data-test="later" @click="$emit('move', 1)">Go later</button>
          <button type="button" class="btn" data-test="stop-remove" @click="$emit('remove')">Remove</button>
        </div>
      </div>
    </div>
  </li>
</template>

<style>
.ody-stop { padding: 2px 0; border-radius: 14px; transition: background 0.15s; }
.ody-stop.is-open { margin: 4px 0; padding: 10px 10px 12px; background: #1b1d2d; box-shadow: inset 0 0 0 1px rgba(145, 132, 217, 0.6); }
.ody-stop-main { display: flex; align-items: flex-start; gap: 0.875rem; width: 100%; min-height: 2.75rem; border-radius: 12px; }
.ody-stop.is-open::before { display: none; }
.ody-stop .ody-badge { position: relative; background: #191b29; box-shadow: 0 0 0 1px var(--ody-accent); }
/* As its pin does. */
.ody-stop.is-hot .ody-badge { background: var(--ody-accent); color: var(--ody-canvas); }
.ody-stop-text { flex: 1; min-width: 0; overflow-wrap: anywhere; }
.ody-stop-text > b { display: block; font-size: 0.96875rem; font-weight: 500; line-height: 1.25; }
.ody-stop-time { display: block; margin-top: 2px; font-size: 0.875rem; font-variant-numeric: tabular-nums; color: var(--ody-accent-400); transition: opacity 0.2s; }
.ody-stop-stay { display: block; font-size: 0.8125rem; color: var(--ody-muted); }
.ody-stop-change { flex: none; padding: 0 2px; font-size: 0.875rem; font-weight: 500; line-height: 1.375rem; color: var(--ody-accent-400); }
.ody-stop-main:hover .ody-stop-change { color: var(--ody-accent-300); }
/* A time from before a change that is still being worked out. */
.is-dim { opacity: 0.45; }
.ody-stop-warning { padding-left: 2.75rem; }
.ody-stop-warning > p { display: flex; align-items: flex-start; gap: 0.4375rem; margin-top: 0.375rem; font-size: 0.84375rem; line-height: 1.35; color: var(--ody-warn); }
.ody-stop-warning > .ody-link { margin: 0 0 -0.25rem -0.25rem; }
.ody-stop-warning svg { margin-top: 0.0625rem; }
.ody-stop-edit { display: grid; gap: 0.5rem; margin-top: 0.25rem; }
.ody-stop-edit > p { padding-left: 2.75rem; font-size: 0.8125rem; color: var(--ody-text-3); }
.ody-stay { display: grid; grid-template-columns: 3.25rem 1fr 3.25rem; align-items: center; margin-top: 0.25rem; border-radius: 12px; box-shadow: inset 0 0 0 1px rgba(233, 233, 237, 0.12); text-align: center; }
.ody-stay b { font-weight: 500; }
.ody-stay > button { display: grid; place-items: center; min-height: 3rem; border-radius: 12px; color: var(--ody-accent-300); }
.ody-stay > button:not([aria-disabled="true"]):hover { background: rgba(145, 132, 217, 0.12); }
.ody-stay > button[aria-disabled="true"] { opacity: 0.35; cursor: default; }
.ody-stop-moves { display: grid; grid-template-columns: 1fr 1fr 1fr; gap: 0.5rem; }
.ody-stop-moves > .btn { min-height: 2.875rem; padding: 0.25rem; border-radius: 12px; font-size: 0.875rem; }
/* The panel is the container. Large text: one under the other. */
@container (max-width: 17rem) {
  .ody-stop-moves { grid-template-columns: 1fr; }
  .ody-stop-main { flex-wrap: wrap; }
  .ody-stop-text { flex-basis: calc(100% - 2.75rem); }
  .ody-stop-change { margin-left: 2.75rem; padding: 0.375rem 0; }
}
</style>
