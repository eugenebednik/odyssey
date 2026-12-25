<script setup lang="ts">
import { computed, nextTick, ref, watch } from 'vue'
import AppIcon from '~/components/AppIcon.vue'
import SharingSwitch from '~/components/SharingSwitch.vue'
import { focusOn, reveal } from '~/composables/useFocus'
import { reported } from '~/lib/reports'
import { personPin, stopPin } from '~/lib/tripScene'
import { usePlannerStore } from '~/stores/planner'
import { useTripStore } from '~/stores/trip'
import type { TripMember, TripStop } from '~/types/api'
import { plural } from '~/utils/format'
import { datePart, formatClockRange, formatDate, isTimeZone, toLocalTime } from '~/utils/time'

// A group trip, from the most to the least urgent: where the group is next, whether the others see
// this person, who is in it, the rest of the day, and the ways out.
const props = defineProps<{
  hot: string | null
  /** This person has a day of their own; the way to it is in the bar at the top. */
  ownDay: boolean
  /** Only the host is in it, and the next thing to do is to invite somebody. */
  alone: boolean
  /** The invite could be neither shared nor copied. */
  link: string | null
}>()
const emit = defineEmits<{ hot: [id: string | null]; person: [id: string]; everyone: []; stop: [index: number]; invite: []; leave: [] }>()

const planner = usePlannerStore()
const trips = useTripStore()
const trip = computed(() => trips.trip!)

const cardEl = ref<HTMLElement | null>(null)
const linkEl = ref<HTMLInputElement | null>(null)
// The button that was pressed may be far from the field: the link is brought into view, and marked.
watch(() => props.link, async (link) => {
  if (link === null) return
  await nextTick()
  focusOn(linkEl.value)
  reveal(linkEl.value)
})

/** The clock of the day, which need not be the one on this device. */
const today = computed(() => {
  void planner.localNow // looks again when the clock moves on
  const zone = trips.plan?.timeZone
  return datePart(toLocalTime(new Date(), isTimeZone(zone) ? zone : null))
})
const rangeOf = (stop: TripStop) => (stop.arrive && stop.depart ? formatClockRange(stop.arrive, stop.depart, planner.timeFormat) : null)

const hasTimes = computed(() => trips.stopRows.some((row) => row.time !== null))

const card = computed(() => {
  const of = trips.card
  if (!of) return null
  const date = trips.plan?.date
  const range = rangeOf(of.stop)
  const done = trips.stopRows[of.index]?.state === 'done'
  return {
    label: of.isNext ? 'Next stop for everyone' : `Stop ${of.number}`,
    name: of.stop.name,
    verb: done ? 'The group was there' : 'The group is there',
    // Without the day, somebody would set out for tomorrow's stop now.
    range: range && (date && date !== today.value ? `${formatDate(date)}, ${range}` : range),
    way: of.way,
    // By car it is no nearer on foot.
    otherWay: !of.far || trips.mode === 'walk',
    isNext: of.isNext,
  }
})
const other = computed(() => (trips.mode === 'walk' ? 'drive' : 'walk'))

/** What a message about something that went wrong is about, where it does not say so itself. */
const problem = computed(() => {
  if (!trips.error || planner.sheet !== null) return null
  const lead = trips.errorAbout === 'action' ? "That didn't work." : trips.errorAbout === 'route' ? "I couldn't work out your way there." : ''
  return `${lead} ${trips.error}`.trim()
})

const onMap = (member: TripMember) => member.position !== null
const state = (member: TripMember) => (member.blocked ? 'Blocked' : onMap(member) ? 'On the map' : 'Not on the map')
const dayReported = computed(() => reported(trip.value.sharedPlan?.reports))
// It happens by itself, and what said "on the map" a moment ago is not there any more.
watch(() => trips.over, (over) => {
  if (over) planner.announcement = 'The trip is over. Nobody is on the map any more.'
})
const lastDay = computed(() => (trip.value.lastDay ? formatDate(trip.value.lastDay) : 'not set'))
const dayTitle = computed(() => (trips.plan?.date ? `The day, ${formatDate(trips.plan.date)}` : 'The day'))

async function showStop(index: number) {
  emit('stop', index)
  await nextTick()
  focusOn(cardEl.value?.querySelector<HTMLElement>('h3') ?? cardEl.value?.querySelector<HTMLElement>('h2'))
  reveal(cardEl.value)
}
defineExpose({ showStop })
</script>

<template>
  <div data-test="trip">
    <h1 class="ody-sr" tabindex="-1">Group trip: {{ trip.name }}</h1>

    <section ref="cardEl" class="ody-next" data-test="card">
      <template v-if="trips.over">
        <h2 class="ody-next-name" tabindex="-1">The trip is over.</h2>
        <p class="ody-sub">Nobody is on the map any more.</p>
        <p v-if="trip.youAreHost" class="ody-sub">
          Going on? <button type="button" class="ody-inline" data-test="go-on" @click="planner.openSheet('lastDay')">Change the last day.</button>
        </p>
      </template>
      <template v-else-if="alone && (!card || card.isNext || trips.dayDone)">
        <h2 class="ody-next-name" tabindex="-1">Your trip is ready</h2>
        <p class="ody-sub">Send the link to the people coming with you. They only type a name.</p>
        <label v-if="link" class="ody-next-link">
          <span class="ody-label">Copy this link and send it:</span>
          <input ref="linkEl" class="ody-input" readonly :value="link" data-test="invite-link" @focus="($event.target as HTMLInputElement).select()">
        </label>
      </template>
      <template v-else-if="card && !trips.dayDone">
        <p class="ody-mut">{{ card.label }}</p>
        <h2 class="ody-next-name" tabindex="-1">{{ card.name }}</h2>
        <p v-if="card.range" class="ody-sub">{{ card.verb }} <b>{{ card.range }}</b>.</p>
        <p v-if="card.way || trips.routing" class="ody-sub" data-test="way">
          {{ card.way ?? 'Working out your way.' }} <button v-if="card.otherWay" type="button" class="ody-inline" data-test="way-mode" @click="trips.setMode(other)">{{ other === 'drive' ? 'Go by car' : 'Go on foot' }}</button>
        </p>
      </template>
      <template v-else-if="trips.awaitsNextDay">
        <h2 class="ody-next-name" tabindex="-1">This day is over.</h2>
        <p class="ody-sub">The next one shows here once it is added.</p>
      </template>
      <template v-else-if="trips.dayDone"><h2 class="ody-next-name" tabindex="-1">The day is done</h2></template>
      <template v-else>
        <h2 class="ody-next-name" tabindex="-1">No plan yet</h2>
        <p class="ody-sub">{{ trip.youAreHost ? 'Plan a day and send it to the group.' : 'It shows here by itself when someone adds one.' }}</p>
      </template>
      <!-- Looking back at a stop of a day that is done. -->
      <div v-if="card && trips.dayDone && !trips.over" class="ody-looked" data-test="looked">
        <p class="ody-mut">{{ card.label }}</p>
        <h3 class="ody-looked-name" tabindex="-1">{{ card.name }}</h3>
        <p v-if="card.range" class="ody-sub">{{ card.verb }} <b>{{ card.range }}</b>.</p>
        <a :href="trips.card!.directions" class="ody-link" target="_blank" rel="noopener noreferrer" data-test="looked-directions"><AppIcon name="go" small />Directions</a>
      </div>
    </section>
    <p v-if="hasTimes && trips.clockThere" class="ody-mut ody-there" data-test="there">These are the times there. It's {{ trips.clockThere }} there now.</p>

    <SharingSwitch v-if="!trips.over" />

    <div v-if="problem" class="ody-problem ody-trip-problem" role="alert" data-test="trip-problem">
      <p>{{ problem }}</p>
      <button v-if="trips.canRetry" type="button" class="ody-link" data-test="trip-retry" @click="trips.retry()">Try again</button>
    </div>

    <section class="ody-group">
      <div class="ody-trip-head">
        <h2 class="ody-h3">{{ plural(trip.members.length, 'person', 'people') }}</h2>
        <button v-if="trips.pins.length >= 2" type="button" class="ody-link" data-test="show-everyone" @click="$emit('everyone')">Show everyone</button>
      </div>
      <ul class="ody-list ody-people">
        <li
          v-for="member in trips.members" :key="member.id" :data-row="personPin(member.id)" :class="{ 'is-hot': hot === personPin(member.id) }" data-test="person"
          @pointerenter="$event.pointerType === 'mouse' && $emit('hot', personPin(member.id))" @pointerleave="$emit('hot', null)"
        >
          <!-- Somebody who is not on the map cannot be shown there, so they are no button. -->
          <component :is="onMap(member) ? 'button' : 'div'" :type="onMap(member) ? 'button' : undefined" class="ody-list-row" v-on="onMap(member) ? { click: () => $emit('person', member.id) } : {}">
            <i class="ody-face" :class="{ 'is-on': onMap(member) }" aria-hidden="true">{{ [...member.displayName.trim()][0]?.toUpperCase() ?? '?' }}</i>
            <span>{{ member.displayName }}{{ member.isYou ? ' (you)' : '' }}{{ member.isHost ? ', started the trip' : '' }}<small>{{ state(member) }}</small><small v-if="member.reports?.length" class="ody-warn" data-test="reported">Reported: {{ reported(member.reports) }}</small></span>
            <em v-if="onMap(member)">Show</em>
          </component>
          <button v-if="!member.isYou && !trips.over" type="button" class="ody-more" :aria-label="`More about ${member.displayName}`" data-test="more" @click="trips.openPerson(member.id)"><AppIcon name="more" /></button>
        </li>
      </ul>
      <template v-if="!alone && !trips.over">
        <button v-if="trips.inviteOpen" type="button" class="ody-link" data-test="invite-more" @click="$emit('invite')"><AppIcon name="plus" small />Invite more people</button>
        <p v-else-if="trip.youAreHost" class="ody-sub" data-test="invite-closed">
          The link lets nobody new in. <button type="button" class="ody-inline" data-test="open-invite" @click="trips.openInvite()">Let people join again</button>
        </p>
        <label v-if="link" class="ody-next-link">
          <span class="ody-label">Copy this link and send it:</span>
          <input ref="linkEl" class="ody-input" readonly :value="link" data-test="invite-link" @focus="($event.target as HTMLInputElement).select()">
        </label>
      </template>
    </section>

    <p v-if="trip.lastDay || trip.youAreHost" class="ody-sub ody-until" data-test="last-day">
      Last day: {{ lastDay }} <button v-if="trip.youAreHost" type="button" class="ody-inline" aria-label="Change the last day" data-test="change-last-day" @click="planner.openSheet('lastDay')">Change</button>
    </p>

    <section v-if="trips.stopRows.length > 0" class="ody-group">
      <div class="ody-trip-head"><h2 class="ody-h3">{{ dayTitle }}</h2></div>
      <div v-if="dayReported" class="ody-problem ody-day-reported" data-test="day-reported">
        <p>This day was reported: {{ dayReported }}.</p>
        <button type="button" class="ody-link" data-test="reported-take-off" @click="planner.openSheet('removePlan')">Take this day off the trip</button>
        <button type="button" class="ody-link" data-test="reported-keep" @click="trips.dismissReports(null)">Keep it</button>
      </div>
      <ol class="ody-list ody-trip-day">
        <li
          v-for="row in trips.stopRows" :key="row.index" :data-stop="stopPin(row.index)" :class="{ 'is-hot': hot === stopPin(row.index) }" data-test="trip-stop"
          @pointerenter="$event.pointerType === 'mouse' && $emit('hot', stopPin(row.index))" @pointerleave="$emit('hot', null)"
        >
          <button type="button" class="ody-list-row" :class="{ 'is-shown': row.shown }" :aria-current="row.shown ? 'true' : undefined" @click="showStop(row.index)">
            <i class="ody-badge ody-num" :class="{ 'is-on': row.shown }">{{ row.number }}</i>
            <span>{{ row.stop.name }}<small v-if="rangeOf(row.stop) || row.state !== 'later'">{{ [rangeOf(row.stop), row.state === 'later' ? null : row.state].filter(Boolean).join(', ') }}</small></span>
          </button>
        </li>
      </ol>
    </section>

    <div class="ody-trip-out">
      <button v-if="!trip.youAreHost && !ownDay && !trips.over" type="button" class="ody-link" data-test="own-day" @click="$emit('leave')">Plan a day of my own</button>
      <button v-if="trips.canTakeOff" type="button" class="ody-link" data-test="take-off" @click="planner.openSheet('removePlan')">Take this day off the trip</button>
      <button v-if="trips.plan && !trip.youAreHost && !trips.canTakeOff && !trips.over" type="button" class="ody-link" data-test="report-day" @click="planner.openSheet('reportDay')">Report this day</button>
      <button v-if="trip.youAreHost" type="button" class="ody-link" data-test="end" @click="planner.openSheet('endTrip')">End the trip for everyone</button>
      <button v-else type="button" class="ody-link" data-test="leave" @click="planner.openSheet('leaveTrip')">Leave the trip</button>
    </div>
  </div>
</template>

<style>
.ody-next { margin-bottom: 0.5625rem; padding: 0.75rem 0.875rem; border-radius: 14px; box-shadow: inset 0 0 0 1px rgba(145, 132, 217, 0.6); }
.ody-next-name { margin: 0.125rem 0; font-size: 1.25rem; font-weight: 500; letter-spacing: -0.02em; line-height: 1.25; overflow-wrap: anywhere; }
.ody-looked { margin-top: 0.625rem; padding-top: 0.625rem; border-top: 1px solid var(--ody-hair); }
.ody-looked-name { font-size: 1.0625rem; font-weight: 500; overflow-wrap: anywhere; }
.ody-next b { font-weight: 500; color: var(--ody-text); }
.ody-next-link { display: block; margin-top: 0.625rem; }
.ody-trip-problem { display: flex; flex-wrap: wrap; align-items: center; gap: 0 0.75rem; margin-top: 0.5625rem; }
.ody-trip-problem > p { flex: 1 1 12rem; }
.ody-trip-head { display: flex; flex-wrap: wrap; align-items: center; justify-content: space-between; gap: 0 0.75rem; min-height: 2.125rem; }
.ody-trip-head > .ody-link { margin: -0.3125rem 0; }
.ody-there { margin: 0 0 0.5625rem; padding: 0 0.875rem; }
.ody-until { margin: 0.375rem 0; }
.ody-people > .is-hot, .ody-trip-day > .is-hot { background: rgba(145, 132, 217, 0.1); box-shadow: -8px 0 rgba(145, 132, 217, 0.1), 8px 0 rgba(145, 132, 217, 0.1); }
.ody-people .ody-list-row, .ody-trip-day .ody-list-row { gap: 0.75rem; min-height: 3.375rem; }
.ody-people > li { display: flex; align-items: center; }
.ody-people .ody-list-row { flex: 1; min-width: 0; }
/* One's own row has no such button: "Show" stands under the others all the same. */
.ody-people:has(.ody-more) > li:not(:has(.ody-more)) { padding-right: 2.125rem; }
.ody-more { flex: none; display: grid; place-items: center; width: 44px; height: 44px; margin-right: -0.625rem; border-radius: 12px; color: var(--ody-text-3); }
.ody-more:hover { background: rgba(233, 233, 237, 0.07); }
.ody-people small.ody-warn { color: var(--ody-warn); }
.ody-day-reported { margin: 0.25rem 0 0.375rem; }
.ody-day-reported > .ody-link { margin-right: 1.125rem; }
.ody-people div.ody-list-row:hover { color: var(--ody-text); }
.ody-people span, .ody-trip-day span { overflow-wrap: anywhere; }
.ody-people em { font-style: normal; font-size: 0.875rem; font-weight: 500; color: var(--ody-accent-400); }
.ody-trip-day .is-shown { color: var(--ody-accent-300); }
.ody-trip-day i { font-style: normal; }
.ody-face {
  flex: none; display: grid; place-items: center; width: 2rem; height: 2rem; border-radius: 50%; box-shadow: inset 0 0 0 1.5px #595d6c; color: var(--ody-muted);
  font-style: normal; font-weight: 600; font-size: 0.8125rem;
}
.ody-face.is-on { box-shadow: inset 0 0 0 1.5px var(--ody-accent-400); color: var(--ody-accent-300); }
.ody-trip-out { display: flex; flex-wrap: wrap; gap: 0 1.125rem; margin-top: 0.875rem; padding-top: 0.375rem; border-top: 1px solid var(--ody-hair); }
@media (min-width: 700px) and (max-height: 520px) {
  .ody-next { margin-bottom: 0.4375rem; padding: 0.5rem 0.75rem; }
  .ody-next-name { font-size: 1.125rem; }
}
</style>
