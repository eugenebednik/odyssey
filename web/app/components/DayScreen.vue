<script setup lang="ts">
import { computed, ref, watch } from 'vue'
import AppIcon from '~/components/AppIcon.vue'
import DayLeg from '~/components/DayLeg.vue'
import DayStop from '~/components/DayStop.vue'
import SettingCells from '~/components/SettingCells.vue'
import { focusFirst, reveal } from '~/composables/useFocus'
import { usePlannerStore } from '~/stores/planner'
import { directionsUrl, formatDistance, plural, travelText, unitFor } from '~/utils/format'

// Step 3: the day as one line from top to bottom, from leaving to being back. Every change is made at
// once and can be undone; until the server has answered, the times it would move are dim.
defineProps<{ hot: string | null }>()
defineEmits<{ hot: [id: string | null] }>()

const planner = usePlannerStore()
const root = ref<HTMLElement | null>(null)

const making = computed(() => planner.dayWork === 'making')
/** The times around the stops are those from before a change by hand. */
const dim = computed(() => planner.draft !== null)
/** "Share this day" glows at the bottom, or "Share" stands at the top. Never both. */
const canShare = computed(() => ['directions', 'directionsBack', 'sendToGroup', 'newDay'].includes(planner.mainAction?.kind ?? ''))

/** What is shown is not what was asked for: said in words. */
const old = computed(() => {
  if (making.value) return planner.slow ? 'Still working it out. This can take up to 20 seconds.' : 'Working out the new times. This is still the old day.'
  return planner.dayChanged && !planner.problem ? 'This is still the old day.' : null
})

/** "Leave SoHo at " and the time, which stands out. */
function timed(text: string) {
  const at = text.lastIndexOf(' at ') + 4
  return { words: text.slice(0, at), time: text.slice(at) }
}

const wayBack = computed(() => {
  const { day, dayTexts, dayPlace } = planner
  const last = planner.stopRows.at(-1)?.stop
  if (!day || !dayPlace || !last) return null
  const { mode } = day.response
  const leg = dayTexts!.backLeg
  return {
    mode,
    text: leg && `${travelText(leg.minutes, mode)}, ${formatDistance(leg.meters, unitFor(planner.units))}`,
    href: planner.mainAction?.kind === 'directionsBack' ? undefined : directionsUrl(dayPlace, mode, { ...last.location, id: last.id }),
  }
})
/** The glowing button leads to this stop already. */
const isNext = (number: number) => planner.mainAction?.kind === 'directions' && planner.mainAction.number === number
/** Two stops that have just become neighbours. */
const UNKNOWN_WAY = 'Checking the way'

const stopWith = (id: string) => `[data-stop="${CSS.escape(id)}"]`
/**
 * With room under it for the message that the first change brings. Making room only then would pull
 * the button away from under the finger that is about to press it again.
 */
const show = (id: string) => reveal(root.value?.querySelector<HTMLElement>(stopWith(id)) ?? null, true, planner.message ? 10 : MESSAGE_ROOM)
const MESSAGE_ROOM = 72

// Opened or closed, by a press on the stop, on its pin, by Escape or by Back: the focus is on the
// stop's own button, and an open stop is in view as a whole.
watch(() => planner.editStopId, (id, before) => {
  if (planner.sheet !== null || planner.screen !== 'day') return
  void focusFirst(() => root.value, `${stopWith(id ?? before ?? '')} button`).then(() => {
    if (id !== null) show(id)
  })
})

/** A stop that changes its place takes the focus along: the browser drops it when it moves the button. */
function move(id: string, by: 1 | -1) {
  planner.moveStop(id, by)
  void focusFirst(() => root.value, `${stopWith(id)} [data-test="${by < 0 ? 'earlier' : 'later'}"]`).then(() => show(id))
}
function goFirst(id: string) {
  planner.goFirst(id)
  void focusFirst(() => root.value, `${stopWith(id)} button`).then(() => show(id))
}
/** What was pressed goes away with it. */
function startFromNow() {
  planner.startFromNow()
  void focusFirst(() => root.value, 'h1')
}
/** The one that takes its place has the focus. After the last one there is another step, and the frame sees to it. */
function remove(id: string) {
  const ids = planner.stopRows.map((row) => row.stop.id)
  const at = ids.indexOf(id)
  const next = ids[at + 1] ?? ids[at - 1]
  planner.removeStop(id)
  if (next) void focusFirst(() => root.value, `${stopWith(next)} button`, 'h1').then(() => show(next))
}
</script>

<template>
  <div ref="root" data-test="day">
    <!-- One heading for the wait and for the day, so that the focus stays on it. -->
    <header class="ody-day-head">
      <h1 class="ody-h1" :class="{ 'ody-low': planner.day }" tabindex="-1">{{ planner.day ? 'Your day' : `Putting your ${plural(planner.picks.length, 'place')} in order` }}</h1>
      <button v-if="canShare" type="button" class="ody-link" aria-haspopup="dialog" data-test="share" @click="planner.openSheet('share')"><AppIcon name="share" small />Share</button>
      <p v-if="planner.dayTexts" class="ody-sub" :class="{ 'is-dim': dim }" data-test="day-when">{{ planner.dayTexts.when }}</p>
    </header>

    <template v-if="planner.day && planner.dayTexts">
      <p class="ody-mut ody-low" data-test="day-summary">{{ planner.dayTexts.summary }}</p>
      <SettingCells day class="ody-day-cells" />

      <p v-if="planner.dayTexts.late && !planner.problem" class="ody-sub ody-day-late" data-test="day-late">
        {{ planner.dayTexts.late }} <button type="button" class="ody-inline" data-test="start-now" @click="startFromNow">Start from now</button>
      </p>
      <div v-if="planner.problem" class="ody-problem ody-day-note" data-test="problem">
        <h2 class="ody-h2">{{ planner.problem.title }}</h2>
        <p>{{ planner.problem.text }}{{ planner.dayChanged ? ' This is still the old day.' : '' }}</p>
      </div>
      <p v-if="old" class="ody-strip ody-day-note" data-test="day-old"><span>{{ old }}</span></p>
      <div v-if="making" class="ody-busy" />

      <div :class="{ 'ody-old': making }" :inert="making" data-test="line">
        <p class="ody-end ody-thread is-first" data-test="leave"><i aria-hidden="true" /><span>{{ timed(planner.dayTexts.leave).words }}<b>{{ timed(planner.dayTexts.leave).time }}</b></span></p>
        <p v-if="planner.dayTexts.leaveNote" class="ody-mut ody-end-note ody-thread" data-test="leave-note">{{ planner.dayTexts.leaveNote }}</p>
        <ol>
          <DayStop
            v-for="row in planner.stopRows" :key="row.stop.id" :row="row" :editable="planner.canEdit" :hot="hot === row.stop.id" @open="planner.openStop(row.stop.id)"
            @stay="planner.changeStay(row.stop.id, $event)" @move="move(row.stop.id, $event)" @first="goFirst(row.stop.id)" @time="planner.openSheet('when')" @remove="remove(row.stop.id)"
            @hot="$emit('hot', $event ? row.stop.id : null)"
          >
            <template #leg>
              <DayLeg
                :mode="planner.day.response.mode" :text="row.leg?.text ?? UNKNOWN_WAY" :href="isNext(row.number) ? undefined : row.directions" :to="row.stop.name"
                @go="planner.setOff()"
              />
            </template>
          </DayStop>
        </ol>
        <DayLeg v-if="wayBack" :mode="wayBack.mode" :text="wayBack.text ?? UNKNOWN_WAY" :href="wayBack.href" to="the start" @go="planner.setOff()" />
        <p class="ody-end ody-thread is-last" data-test="back"><i aria-hidden="true" /><span>{{ timed(planner.dayTexts.back).words }}<b :class="{ 'is-dim': dim }">{{ timed(planner.dayTexts.back).time }}</b></span></p>
      </div>
      <!-- After a reload there is no list to go back to, so it starts with what they feel like. -->
      <button type="button" class="ody-link ody-day-add" data-test="add-place" @click="planner.goTo(planner.canOpen.pick ? 'pick' : 'say')"><AppIcon name="plus" small />Add another place</button>
      <p v-if="planner.keptUntil" class="ody-mut ody-day-kept" data-test="kept">
        Kept in this browser until {{ planner.keptUntil }}. <button type="button" class="ody-inline" data-test="clear-day" @click="planner.clearDay()">Clear my day</button>
      </p>
    </template>

    <template v-else>
      <p class="ody-sub" data-test="day-waiting">{{ planner.slow ? 'Still working it out. This can take up to 20 seconds.' : "Checking the way between them, and when they're open." }}</p>
      <div class="ody-busy" />
      <ul class="ody-names" data-test="names"><li v-for="venue in planner.picks" :key="venue.id">{{ venue.name }}</li></ul>
    </template>
  </div>
</template>

<style>
.ody-day-head { display: grid; grid-template-columns: minmax(0, 1fr) auto; align-items: center; gap: 0 0.75rem; }
.ody-day-head > .ody-link { margin: -0.5rem 0; }
.ody-day-head > .ody-sub { grid-column: 1 / -1; margin-top: 2px; font-variant-numeric: tabular-nums; transition: opacity 0.2s; }
.ody-day-cells { margin: 0.6875rem 0 0.875rem; }
.ody-day-late { margin: 0 0 0.875rem; }
.ody-day-note { margin-bottom: 0.75rem; }
.ody-end.is-first::before { top: 50%; }
.ody-end.is-last::before { bottom: 50%; }
.ody-end { display: flex; align-items: center; gap: 0.875rem; min-height: 1.875rem; font-size: 0.875rem; color: var(--ody-text-2); }
.ody-end > i { position: relative; flex: none; width: 0.875rem; height: 0.875rem; margin: 0 0.5rem; border-radius: 50%; background: #fff; box-shadow: 0 0 0 4px #4d4875; }
.ody-end b { font-weight: 500; font-variant-numeric: tabular-nums; color: var(--ody-text); transition: opacity 0.2s; }
.ody-end-note { padding-left: 2.75rem; }
.ody-day-add { margin: 0.5rem 0 0 2.375rem; }
.ody-day-kept { margin-top: 0.75rem; padding-top: 0.75rem; border-top: 1px solid var(--ody-hair); }
.ody-names { display: grid; gap: 0.75rem; margin-top: 1rem; }
.ody-names > li { display: flex; align-items: baseline; gap: 0.6875rem; color: var(--ody-text-2); overflow-wrap: anywhere; }
.ody-names > li::before { content: ""; flex: none; width: 0.5625rem; height: 0.5625rem; border-radius: 50%; background: var(--ody-accent); }
/* Sideways the date takes the place of the heading, beside "Share". */
@media (min-width: 700px) and (max-height: 520px) {
  .ody-day-head > .ody-sub { grid-column: 1; grid-row: 1; margin: 0; }
  .ody-day-cells { margin: 0.5rem 0 0.625rem; }
}
</style>
