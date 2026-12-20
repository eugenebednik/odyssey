<script setup lang="ts">
import { computed } from 'vue'
import type { DistanceUnit, PlanResponse, PlanStop } from '~/types/api'
import { formatDistance, formatDuration, formatPlanDate, formatWalk } from '~/utils/format'
import { addMinutes, formatClock, type TimeFormat } from '~/utils/time'

// The day, as a loop: headline, four summary tiles, then a timeline of legs and numbered stops that
// ends back where the traveller started. Replaces the results list (desktop console / mobile sheet).
const props = withDefaults(
  defineProps<{
    plan: PlanResponse; unit: DistanceUnit; timeFormat?: TimeFormat; stale?: boolean; exporting?: boolean
    focusedId?: string | null
    /** The group trip this can be handed to, if one is open. */
    tripName?: string | null
    /** True when a trip could be started from here — signed in, but not in one yet. */
    canStartTrip?: boolean
    /** True once this very plan is the one the trip is sharing. */
    sharedWithTrip?: boolean
    sharing?: boolean
  }>(),
  { timeFormat: '24h' },
)
defineEmits<{ export: []; back: []; replan: []; focus: [id: string]; share: [] }>()

const verb = computed(() => (props.plan.mode === 'drive' ? 'Drive' : 'Walk'))
const leg = (minutes: number, meters: number) => `${verb.value} ${formatWalk(minutes)} · ${formatDistance(meters, props.unit)}`
const clock = (hhmm: string) => formatClock(hhmm, props.timeFormat)
/**
 * The API wrote its warning in the clock format of the moment the plan was made. A long wait is
 * re-worded here so it follows the current preference; any other warning is shown as sent.
 */
function warningFor(stop: PlanStop): string | null {
  if (!stop.warning) return null
  if (stop.waitMinutes >= 20 && /^Opens at /.test(stop.warning)) {
    return `Opens at ${clock(addMinutes(stop.arrive, stop.waitMinutes))} — you will wait about ${stop.waitMinutes} min.`
  }
  return stop.warning
}
const n2 = (n: number) => String(n).padStart(2, '0')
</script>

<template>
  <section class="ody-fx" data-test="plan" aria-label="Your day" style="display: flex; flex-direction: column; min-height: 0; flex: 1">
    <div class="ody-scroll" style="flex: 1; min-height: 0; padding: 0 12px 12px">
      <!-- Back sits where back is expected: top left, before the thing it leaves. It used to be
           the third of four buttons crowded into the footer. -->
      <button type="button" class="btn btn-ghost ody-plan-back" data-test="back" aria-label="Back to results" @click="$emit('back')">
        ‹ Results
      </button>
      <div style="display: flex; align-items: center; gap: 10px; padding: 2px 10px 10px">
        <span class="ody-mono" style="color: #9184d9" data-test="plan-title">Your day · {{ formatPlanDate(plan.date) }}</span>
        <span style="flex: 1; height: 1px; background: linear-gradient(to right, rgba(145, 132, 217, 0.5), transparent)" />
        <span class="ody-mono">{{ plan.stops.length }} stops</span>
      </div>

      <div v-if="stale" class="ody-stale" role="status" data-test="plan-stale">
        <span class="ody-mono" style="color: #e4c78a">● Plan is out of date</span>
        <button type="button" class="btn btn-ghost" data-test="replan" style="margin-left: auto; font-size: 12px" @click="$emit('replan')">Re-plan</button>
      </div>

      <p style="padding: 0 10px 12px; font-size: 13.5px; line-height: 1.55; color: #cfd3e5" data-test="plan-headline">{{ plan.headline }}</p>

      <div class="ody-plan-tiles" data-test="plan-tiles">
        <div class="ody-tile is-sm">
          <div class="ody-mono">Start → back</div>
          <div class="ody-tile-value">{{ clock(plan.startTime) }}–{{ clock(plan.endTime) }}<sup v-if="plan.endsNextDay" class="ody-mono" style="margin-left: 3px">+1</sup></div>
        </div>
        <div class="ody-tile is-sm"><div class="ody-mono">Total</div><div class="ody-tile-value">{{ formatDuration(plan.totalMinutes) }}</div></div>
        <div class="ody-tile is-sm"><div class="ody-mono">{{ plan.mode === 'drive' ? 'Driving' : 'Walking' }}</div><div class="ody-tile-value">{{ formatDuration(plan.travelMinutes) }}</div></div>
        <div class="ody-tile is-sm"><div class="ody-mono">Distance</div><div class="ody-tile-value">{{ formatDistance(plan.distanceMeters, unit) }}</div></div>
      </div>

      <ol class="ody-timeline" data-test="plan-timeline">
        <li class="ody-tl-end"><span class="ody-tl-dot" /><span class="ody-mono">Set off · {{ clock(plan.startTime) }}</span></li>
        <template v-for="(stop, i) in plan.stops" :key="stop.id">
          <li class="ody-tl-leg ody-mono" data-test="plan-leg">{{ leg(stop.travelMinutes, stop.distanceMeters) }}</li>
          <li>
            <button
              type="button" class="ody-tl-stop ody-fx" :class="{ 'is-selected': focusedId === stop.id }" data-test="plan-stop"
              :style="{ animationDelay: `${i * 70}ms` }" @click="$emit('focus', stop.id)"
            >
              <span class="ody-num is-order">{{ n2(stop.order ?? i + 1) }}</span>
              <span style="flex: 1; min-width: 0">
                <span style="display: flex; justify-content: space-between; gap: 8px; align-items: baseline">
                  <span style="font-weight: 500; font-size: 14.5px; min-width: 0; overflow: hidden; text-overflow: ellipsis">{{ stop.name }}</span>
                  <span style="font-size: 12px; color: #b5abfc; white-space: nowrap; font-variant-numeric: tabular-nums" data-test="plan-times">{{ clock(stop.arrive) }}–{{ clock(stop.depart) }}</span>
                </span>
                <span style="display: flex; justify-content: space-between; gap: 8px; margin-top: 2px">
                  <span style="font-size: 12px; color: #9397ab">{{ stop.kind }}</span>
                  <span class="ody-mono" style="letter-spacing: 0.04em; white-space: nowrap">{{ formatDuration(stop.dwellMinutes) }} here</span>
                </span>
                <span v-if="stop.address" data-test="plan-address" style="display: block; font-size: 12px; color: #9397ab; margin-top: 3px; overflow: hidden; text-overflow: ellipsis; white-space: nowrap">{{ stop.address }}</span>
                <span v-if="stop.note" style="display: block; font-size: 12.5px; color: #b2b6ca; line-height: 1.5; margin-top: 6px">{{ stop.note }}</span>
                <!-- Compact here (no chips): the timeline is for reading in order. -->
                <span v-if="stop.knownFor" data-test="plan-known-for" style="display: block; font-size: 12.5px; color: #cfd3e5; line-height: 1.45; margin-top: 4px">
                  <span class="ody-mono" style="color: #9184d9">Known for</span> {{ stop.knownFor }}
                </span>
                <span v-if="stop.tryThis?.length" data-test="plan-try" style="display: block; font-size: 12.5px; color: #cfd3e5; line-height: 1.45; margin-top: 4px">
                  <span class="ody-mono" style="color: #9184d9">Try</span> {{ stop.tryThis.map((item) => item.name).join(' · ') }}
                </span>
                <span v-if="warningFor(stop)" class="ody-tl-warn" data-test="plan-warning">▲ {{ warningFor(stop) }}</span>
              </span>
            </button>
          </li>
        </template>
        <li class="ody-tl-leg ody-mono" data-test="plan-return">{{ leg(plan.returnLeg.travelMinutes, plan.returnLeg.distanceMeters) }} · home by {{ clock(plan.returnLeg.arrive) }}</li>
        <li class="ody-tl-end"><span class="ody-tl-dot" /><span class="ody-mono">Back where you started</span></li>
      </ol>
    </div>

    <!-- Two actions, one of them primary: keep the plan, or hand it to the group. Starting over is
         one step back, on the results, where it belongs. -->
    <div class="ody-plan-footer">
      <button type="button" class="ody-glowbtn" data-test="export" style="flex: 1; min-height: 40px; white-space: nowrap" :disabled="exporting" :aria-busy="exporting" @click="$emit('export')">
        <span v-if="exporting" class="ody-spinner" aria-hidden="true" />{{ exporting ? 'Preparing PDF…' : 'Export PDF' }}
      </button>
      <!-- A plan is worth more to a group than to one person, so handing it over sits beside
           the PDF rather than behind it.
           Shown without a trip too: most people plan the day first and think about who is coming
           second, and a button that is simply absent until you happen to have started a trip
           teaches nobody that this exists. -->
      <button
        v-if="tripName || canStartTrip" type="button" class="btn btn-secondary" data-test="plan-share-trip"
        style="flex: 1; min-height: 40px; white-space: nowrap" :disabled="sharing || sharedWithTrip"
        :title="tripName ? `Everyone in ${tripName} sees this plan` : 'Start a group trip around this plan'"
        @click="$emit('share')"
      >
        {{ sharedWithTrip
          ? `Shared with ${tripName}`
          : sharing
            ? 'Sharing…'
            : tripName ? 'Add to group trip' : 'Start a group trip' }}
      </button>
    </div>
    <!-- What starting or adding to a trip produced (the invite, or what went wrong), where the
         button was pressed. -->
    <slot name="after-actions" />
  </section>
</template>
