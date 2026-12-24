<script setup lang="ts">
import { computed, onBeforeUnmount, onMounted, ref, watch } from 'vue'
import AppFrame from '~/components/AppFrame.vue'
import BottomBar from '~/components/BottomBar.vue'
import InviteScreen from '~/components/InviteScreen.vue'
import StepBar from '~/components/StepBar.vue'
import TripPanel from '~/components/TripPanel.vue'
import { focusFirst } from '~/composables/useFocus'
import { useFrame } from '~/composables/useFrame'
import { useInviteShare } from '~/composables/useInviteShare'
import { useWayOut } from '~/composables/usePages'
import { fetchAhead } from '~/lib/lazy'
import { pinned, tripScene, type TripFocus } from '~/lib/tripScene'
import { usePlannerStore } from '~/stores/planner'
import { useTripStore } from '~/stores/trip'

// The page behind a trip's link. Whoever is in the trip sees it at once, everybody else the
// invitation, and a link that leads nowhere says so before anybody types a name for it.
const props = defineProps<{ code: string }>()
const planner = usePlannerStore()
const trips = useTripStore()
const way = useWayOut()
const invite = useInviteShare()
const { touch } = useFrame()

/** As it was sent, but for what a message adds to it: another case, a full stop at the end. */
const code = props.code.toUpperCase().replace(/[^A-Z0-9]/g, '')
const asked = ref(false)

let idle: ReturnType<typeof setTimeout> | undefined
onMounted(() => {
  planner.start()
  void trips.start()
  void trips.open(code)
  asked.value = true
  // The questions of the trip have to be there without a signal, too, and the way to a day of one's own.
  idle = setTimeout(() => {
    fetchAhead()
    void import('~/components/PlannerScreen.vue').then(fetchAhead, () => {})
  }, 2000)
})
onBeforeUnmount(() => {
  clearTimeout(idle)
  trips.leaveView()
})

const state = computed(() => {
  if (trips.trip?.code === code) return 'trip'
  if (!asked.value || trips.opening) return 'opening'
  if (trips.joining === code) return 'invite'
  if (trips.dead) return 'dead'
  return trips.error ? 'failed' : 'gone'
})
/** They were in it a moment ago: for them it is no invite that does not work. */
const wasIn = ref(false)
/** What the strip said before the trip was here. What the trip itself has to say comes with it, and stays. */
let earlier = planner.message
watch(state, (now, before) => {
  console.log('STATE', before, now)
  if (now === 'trip') {
    wasIn.value = true
    // "Join again" has been done, whichever way.
    if (planner.message?.action && planner.message === earlier) planner.dismissMessage()
  } else {
    earlier = planner.message
  }
  // The page says it itself.
  if (now === 'dead' && before === 'trip') planner.dismissMessage()
  // Left, ended or signed out of. The address goes as well, or a reload would invite them again.
  if (now === 'gone') void way.out()
}, { flush: 'post' })

/** The host of a trip that goes on after the day on it, or that has none: planning one is what comes next. */
const plansNext = computed(() => trips.trip?.youAreHost === true && !trips.over && (trips.awaitsNextDay || trips.plan === null))
const alone = computed(() => trips.members.length === 1 && trips.trip?.youAreHost === true && !trips.over && !plansNext.value && trips.inviteOpen)
const ownDay = computed(() => planner.day !== null || planner.picks.length > 0)
function myDay() {
  if (planner.day && planner.screen !== 'day') planner.goTo('day')
  else way.toPlanner()
}

// — the map —
const frame = ref<InstanceType<typeof AppFrame> | null>(null)
const panel = ref<InstanceType<typeof TripPanel> | null>(null)
const hot = ref<string | null>(null)
const focus = ref<TripFocus | null>(null)
const times = ref(0)
watch(() => trips.trip?.sharedPlan?.setAt, () => (focus.value = null))

const scene = computed(() => {
  const { trip } = trips
  if (!trip) return null
  return tripScene({
    code: trip.code, members: trips.members, plan: trips.plan, setAt: trip.sharedPlan?.setAt ?? null, stops: trips.stopRows, cardIndex: trips.cardIndex,
    here: planner.here, path: trips.routePath, straight: !trips.route?.encodedPolyline,
  }, { focus: focus.value, times: times.value, hot: hot.value })
})
function look(at: TripFocus) {
  focus.value = at
  times.value++
  frame.value?.showMap()
}
function openStop(index: number) {
  void trips.showStop(index)
  focus.value = { kind: 'stop', index }
  times.value++
}
function press(id: string) {
  const at = pinned(id)
  if (!at) return
  frame.value?.show()
  if (at.kind === 'stop') return void panel.value?.showStop(at.index)
  look(at)
  void focusFirst(() => frame.value?.$el as HTMLElement, `[data-row="${CSS.escape(id)}"] button`)
}

const send = () => trips.trip && void invite.share(trips.trip)
const again = () => void (trips.canRetry ? trips.retry() : trips.open(code))
</script>

<template>
  <AppFrame
    v-if="state === 'trip'" ref="frame" shape="sheet" :scene="scene" step="trip" :share="[0.62, 0.66]" @press="press" @hot="hot = $event"
  >
    <template #top><StepBar :trip="trips.trip!.name" @day="myDay" /></template>
    <TripPanel
      ref="panel" :hot="hot" :own-day="ownDay" :alone="alone" :link="invite.link.value" @hot="hot = $event" @person="look({ kind: 'person', id: $event })"
      @everyone="look({ kind: 'everyone' })" @stop="openStop" @invite="send" @leave="way.toPlanner"
    />
    <template v-if="trips.over || alone || plansNext || (trips.card && !trips.dayDone)" #bar>
      <BottomBar v-if="trips.over" text="Plan a day of my own" glow @press="way.toNewDay()" />
      <BottomBar v-else-if="alone" text="Send the invite" icon="share" glow @press="send" />
      <BottomBar v-else-if="plansNext" :text="trips.plan ? 'Plan the next day' : 'Plan a day'" glow @press="way.toNewDay(trips.plan ? trips.nextWhen : null)" />
      <BottomBar
        v-else-if="trips.card" :text="trips.card.isNext ? 'Directions to the group' : `Directions to stop ${trips.card.number}`" :detail="trips.card.stop.name"
        :href="trips.card.directions" icon="go" glow
      />
    </template>
  </AppFrame>
  <AppFrame v-else shape="middle" :step="state" :focus="touch ? [] : ['#ody-name']">
    <template v-if="state !== 'gone'">
      <div class="ody-brand"><span class="ody-logo" aria-hidden="true" />Odyssey</div>
      <InviteScreen v-if="state === 'invite'" :code="code" />
      <!-- This is what the server sends: which of the others it is, only this browser can tell. -->
      <template v-else-if="state === 'opening'">
        <h1 class="ody-h1" tabindex="-1">Opening the trip</h1>
        <div class="ody-busy" />
      </template>
      <div v-else-if="state === 'failed'" data-test="trip-failed">
        <h1 class="ody-h1" tabindex="-1">I couldn't open this trip</h1>
        <p class="ody-sub ody-gone-line">{{ trips.error }}</p>
        <button type="button" class="btn glow" data-test="open-again" @click="again">Try again</button>
      </div>
      <div v-else data-test="invite-dead">
        <h1 class="ody-h1" tabindex="-1">{{ !wasIn ? "This invite doesn't work any more" : trips.removed ? "You're not in this trip any more" : trips.endedByHost ? 'The host ended this trip' : 'This trip has ended' }}</h1>
        <p class="ody-sub ody-gone-line">
          {{ wasIn && trips.removed ? 'Your name and your place on the map are deleted.' : wasIn ? "Everyone's place on the map is deleted, and the link doesn't work any more." : 'The trip has ended, or part of the link is missing. Ask your friend to send it again.' }}
        </p>
        <button type="button" class="btn glow" data-test="own-day" @click="way.out">Plan a day of my own</button>
      </div>
    </template>
  </AppFrame>
</template>

<style>
.ody-gone-line { margin: 0.25rem 0 1rem; }
</style>
