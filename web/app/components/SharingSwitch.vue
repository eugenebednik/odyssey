<script setup lang="ts">
import { computed, watch } from 'vue'
import type { SwitchState } from '~/lib/groupTrip'
import { usePlannerStore } from '~/stores/planner'
import { useTripStore } from '~/stores/trip'

// "Show me on the map". It shows what the others see, not what was pressed: "You're on the map" only
// once the server says so, and until it says otherwise.
const planner = usePlannerStore()
const trips = useTripStore()

const STATES: Record<Exclude<SwitchState, 'old'>, { title: string; line: string; on: boolean; waits?: boolean; warns?: boolean }> = {
  off: { title: 'Show me on the map', line: 'Off. The others see only your name.', on: false },
  waiting: { title: 'Show me on the map', line: 'Finding you. Nobody sees you yet.', on: false, waits: true },
  on: { title: "You're on the map", line: 'The others see you while this page is open, until the trip is over.', on: true },
  paused: { title: "You're on the map", line: "Paused: no signal. The others don't see you right now.", on: true, waits: true },
  blocked: {
    title: 'Show me on the map', on: false, warns: true,
    line: 'Off. Your browser is blocking your location. Allow it beside the web address, then switch this on again.',
  },
  stuck: { title: "You're still on the map", line: "I couldn't take you off. Trying again.", on: true, warns: true },
}
const now = computed(() => {
  if (trips.switchState !== 'old') return STATES[trips.switchState]
  return { ...STATES.off, line: `Off since this page was loaded again. The others see your last place until ${trips.seenUntil}.` }
})

function press() {
  // While it is still looking, a second press takes back the first.
  if (now.value.on || trips.wanted) void trips.stopSharing()
  else void trips.startSharing()
}
// It changes a while after the press, and when nobody pressed anything.
watch(() => trips.switchState, () => (planner.announcement = `${now.value.title}. ${now.value.line}`))
</script>

<template>
  <button
    type="button" class="ody-switch" role="switch" :aria-checked="now.on" aria-labelledby="ody-switch-title" aria-describedby="ody-switch-line" data-test="switch" @click="press"
  >
    <span><b id="ody-switch-title">{{ now.title }}</b><small id="ody-switch-line" :class="{ 'ody-warn': now.warns }">{{ now.line }}</small></span>
    <i :class="{ 'is-waiting': now.waits || trips.switching }" aria-hidden="true" />
  </button>
</template>

<style>
.ody-switch {
  display: flex; align-items: center; gap: 0.875rem; width: 100%; min-height: 3.75rem; padding: 0.5625rem 0.8125rem; border-radius: 14px;
  box-shadow: inset 0 0 0 1px rgba(233, 233, 237, 0.13);
}
.ody-switch:hover { background: rgba(233, 233, 237, 0.03); }
.ody-switch > span { flex: 1; min-width: 0; }
.ody-switch b { display: block; font-weight: 500; }
.ody-switch small { display: block; font-size: 0.8125rem; line-height: 1.35; }
.ody-switch small:not(.ody-warn) { color: var(--ody-muted); }
.ody-switch > i { position: relative; flex: none; width: 50px; height: 30px; border-radius: 99px; background: #2b2e3f; box-shadow: inset 0 0 0 1px rgba(233, 233, 237, 0.2); transition: 0.2s; }
.ody-switch > i::after { content: ""; position: absolute; left: 4px; top: 4px; width: 22px; height: 22px; border-radius: 50%; background: #c6c9d8; transition: 0.2s; }
.ody-switch[aria-checked="true"] > i { background: rgba(145, 132, 217, 0.35); box-shadow: inset 0 0 0 1.5px var(--ody-accent); }
.ody-switch[aria-checked="true"] > i::after { left: 24px; background: var(--ody-accent-300); }
.ody-switch > i.is-waiting { animation: ody-pulse 1.1s ease-in-out infinite alternate; }
@keyframes ody-pulse { to { box-shadow: inset 0 0 0 1.5px var(--ody-accent-400); opacity: 0.6; } }
@media (min-width: 700px) and (max-height: 520px) { .ody-switch { min-height: 3.25rem; padding-top: 0.375rem; padding-bottom: 0.375rem; } }
</style>
