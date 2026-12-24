<script setup lang="ts">
import { computed, onBeforeUnmount, onMounted, ref, shallowRef, watch } from 'vue'
import { useRouter } from 'vue-router'
import AppFrame from '~/components/AppFrame.vue'
import BottomBar from '~/components/BottomBar.vue'
import DayLeg from '~/components/DayLeg.vue'
import DayStop, { type ShownStop } from '~/components/DayStop.vue'
import StepBar from '~/components/StepBar.vue'
import { reveal } from '~/composables/useFocus'
import { useFrame } from '~/composables/useFrame'
import { useWayOut } from '~/composables/usePages'
import { ApiError, describeError } from '~/lib/apiClient'
import { browserApi } from '~/lib/browserDeps'
import { minutesInto, nextStopIndex, timeline } from '~/lib/dayPlan'
import { EMPTY_SCENE, type MapScene } from '~/lib/mapScene'
import { waitForZone } from '~/lib/planner'
import { usePlannerStore } from '~/stores/planner'
import { useTripStore } from '~/stores/trip'
import type { PlanLink } from '~/types/api'
import { directionsUrl, plural, TRAVEL_LABEL } from '~/utils/format'
import { formatClockRange, formatDate, isTimeZone, toLocalTime } from '~/utils/time'

// A day somebody sent as a link. It is "Your day" to look at: the stops and their times, without
// anything to change, and without where it started, which a link never says.
const props = defineProps<{ id: string }>()
/** As it was sent, but for what a message adds to it: a full stop or a bracket at the end. */
const id = props.id.replace(/[^A-Za-z0-9]+$/, '')
const emit = defineEmits<{ title: [title: string] }>()

const planner = usePlannerStore()
const trips = useTripStore()
const router = useRouter()
const { touch } = useFrame()
const { out } = useWayOut()
const api = browserApi(useRuntimeConfig().public.apiBase)

const link = shallowRef<PlanLink | null>(null)
const gone = ref(false)
/** Why it could not be opened, when that may be different the next time. */
const trouble = ref<string | null>(null)

async function load() {
  trouble.value = null
  try {
    link.value = (await api.planLink(id)).sharedPlan
    emit('title', link.value.title)
  } catch (err) {
    if (err instanceof ApiError && err.status === 404) gone.value = true
    else trouble.value = describeError(err).message
  }
}

const plan = computed(() => link.value?.plan ?? null)
const stops = computed(() => plan.value?.stops ?? [])
const mode = computed(() => plan.value?.mode ?? 'walk')

// — the clock at the place. The link does not say which one that is, so it is asked for, once it matters. —
const zone = ref<string | null>(null)
let zoneAsked: Promise<void> | null = null
async function askZone(): Promise<void> {
  const first = stops.value[0]
  if (!first || zone.value !== null) return
  // Without an answer the clock of this phone has to do: whoever is there has the right one. The next one
  // who needs it asks again.
  zoneAsked ??= api.context(first, toLocalTime(new Date())).then(({ timeZone }) => {
    if (isTimeZone(timeZone)) zone.value = timeZone
  }, () => {}).finally(() => (zoneAsked = null))
  await zoneAsked
}
/** It moves on with the planner's clock, which may be another one but ticks at the same moments. */
const now = computed(() => {
  void planner.localNow
  return toLocalTime(new Date(), zone.value)
})

/** On the day itself, on a phone: the stop to go to. Null before it, after it and on a computer. */
const next = computed(() => {
  const { date } = plan.value ?? {}
  if (!touch.value || !date) return null
  const at = minutesInto(date, now.value)
  if (at < 0 || at > Math.max(1440, timeline(plan.value!).at(-1)!.depart)) return null
  return nextStopIndex(plan.value!, now.value)
})
watch([plan, touch], () => {
  const { date } = plan.value ?? {}
  // Within a day of it by the clock here, it can be that day there.
  if (touch.value && date && Math.abs(minutesInto(date, toLocalTime(new Date())) - 720) < 2 * 1440) void askZone()
})

// — what is on screen —
const rows = computed(() => stops.value.map((stop, i) => ({
  row: {
    number: i + 1, stop: { id: `stop ${i}`, name: stop.name }, stayText: stop.kind ?? '',
    time: stop.arrive && stop.depart ? formatClockRange(stop.arrive, stop.depart, planner.timeFormat) : '',
  } satisfies ShownStop,
  // The first one from wherever they are, the others from the one before.
  directions: next.value === i ? undefined : directionsUrl(stop, mode.value, stops.value[i - 1]),
})))
const whenText = computed(() => {
  const first = stops.value[0]?.arrive
  const last = stops.value.at(-1)?.depart
  return [plan.value?.date && formatDate(plan.value.date), first && last && formatClockRange(first, last, planner.timeFormat)].filter(Boolean).join(', ')
})

const frame = ref<InstanceType<typeof AppFrame> | null>(null)
const list = ref<HTMLElement | null>(null)
/** Pointed at, in the list or on the map. */
const hot = ref<string | null>(null)
const scene = computed<MapScene | null>(() => (link.value && stops.value.length > 0
  ? {
      ...EMPTY_SCENE,
      step: `link ${link.value.id}`,
      fit: stops.value.map(({ lat, lng }) => ({ lat, lng })),
      hot: hot.value,
      pins: stops.value.map(({ name, lat, lng }, i) => ({ id: `stop ${i}`, label: String(i + 1), name, status: `Stop ${i + 1}`, rank: 'picked', picked: true, closed: false, lat, lng })),
      // A link holds no roads, only which stop comes after which.
      path: stops.value.length > 1 ? stops.value.map(({ lat, lng }) => ({ lat, lng })) : null,
      sketch: true,
    }
  : null))
function press(id: string) {
  hot.value = id
  frame.value?.show()
  reveal(list.value?.querySelector<HTMLElement>(`[data-stop="${id}"]`) ?? null)
}

// — on from here —
/** Somebody with a day of their own goes back to it, rather than being asked to make one. */
const own = computed(() => (planner.day ? 'Back to my day' : 'Plan a day of my own'))
const toOwn = () => void router.push('/')

function startTrip() {
  // The people in it see which stop is next by the clock there.
  void askZone()
  planner.openSheet(trips.isSignedIn ? 'tripName' : 'signIn')
}
// What a trip that is started from here is about.
watch([link, zone], () => {
  if (!link.value) return
  const { title, plan: { date, stops: all } } = link.value
  trips.startWith = { name: title.slice(0, 60), title, plan: { date: date ?? null, mode: mode.value, timeZone: zone.value, stops: all }, clock: () => waitForZone(askZone()) }
})

onMounted(() => {
  planner.start()
  void trips.start()
  void load()
})
onBeforeUnmount(() => (trips.startWith = null))
</script>

<template>
  <AppFrame v-if="link" ref="frame" shape="sheet" :scene="scene" step="link" :share="[0.67, 0.72]" @press="press" @hot="hot = $event">
    <template #top><StepBar trip="Odyssey" no-day /></template>
    <div ref="list" data-test="shared-day">
      <h1 class="ody-h1" tabindex="-1">{{ link.title }}</h1>
      <p v-if="whenText" class="ody-sub" data-test="day-when">{{ whenText }}</p>
      <p class="ody-mut">{{ plural(stops.length, 'stop') }}, {{ TRAVEL_LABEL[mode].toLowerCase() }}.</p>
      <ol class="ody-shared-line">
        <DayStop v-for="{ row, directions } in rows" :key="row.stop.id" :row="row" :hot="hot === row.stop.id" @hot="hot = $event ? row.stop.id : null">
          <template #leg>
            <DayLeg v-if="row.number > 1 || directions" :mode="mode" :text="row.number > 1 ? TRAVEL_LABEL[mode] : 'Getting there'" :href="directions" :to="row.stop.name" />
          </template>
        </DayStop>
      </ol>
      <p class="ody-shared-more">
        <button type="button" class="ody-link" aria-haspopup="dialog" data-test="start-group" @click="startTrip">Start a group trip with this day</button>
        <button v-if="next !== null" type="button" class="ody-link" data-test="own-day" @click="toOwn">{{ own }}</button>
      </p>
    </div>
    <template #bar>
      <BottomBar v-if="next !== null" :text="`Directions to stop ${next + 1}`" :detail="stops[next]!.name" icon="go" :href="directionsUrl(stops[next]!, mode)" glow />
      <BottomBar v-else :text="own" glow @press="toOwn" />
    </template>
  </AppFrame>

  <AppFrame v-else shape="middle" :step="gone ? 'gone' : trouble ? 'trouble' : 'opening'">
    <div class="ody-brand"><span class="ody-logo" aria-hidden="true" />Odyssey</div>
    <template v-if="gone">
      <h1 class="ody-h1" tabindex="-1">This link doesn't work any more</h1>
      <p class="ody-sub ody-shared-why">Shared days are deleted after 30 days. Ask your friend to send it again.</p>
      <button type="button" class="btn glow" data-test="own-day" @click="out">{{ own }}</button>
    </template>
    <template v-else-if="trouble">
      <h1 class="ody-h1" tabindex="-1">I couldn't open this day</h1>
      <p class="ody-sub ody-shared-why" data-test="link-trouble">{{ trouble }}</p>
      <button type="button" class="btn glow" data-test="link-retry" @click="load">Try again</button>
    </template>
    <template v-else>
      <h1 class="ody-h1" tabindex="-1">Opening the day</h1>
      <div class="ody-busy" />
    </template>
  </AppFrame>
</template>

<style>
.ody-shared-line { margin-top: 0.875rem; }
/* It ends at the last stop: where they went back to is nobody's business. */
.ody-shared-line > li:last-child > .ody-stop::before { display: none; }
.ody-shared-more { display: grid; justify-items: start; margin-top: 0.75rem; padding-top: 0.375rem; border-top: 1px solid var(--ody-hair); }
.ody-shared-more > .ody-link { margin-left: -0.25rem; text-align: left; }
.ody-shared-why { margin: 0.25rem 0 1rem; }
</style>
