<script lang="ts">
import { lazy } from '~/lib/lazy'

// Once for the whole site: coming back from another page, the step is there at once.
const WhereScreen = lazy(() => import('~/components/WhereScreen.vue'))
const PickScreen = lazy(() => import('~/components/PickScreen.vue'))
const PickBar = lazy(() => import('~/components/PickBar.vue'))
const DayScreen = lazy(() => import('~/components/DayScreen.vue'))
const DayBar = lazy(() => import('~/components/DayBar.vue'))
const TripRunning = lazy(() => import('~/components/TripRunning.vue'), { quiet: true })
</script>

<script setup lang="ts">
import { computed, onBeforeUnmount, onMounted, ref } from 'vue'
import AppFrame from '~/components/AppFrame.vue'
import SayScreen from '~/components/SayScreen.vue'
import StepBar from '~/components/StepBar.vue'
import { useFrame } from '~/composables/useFrame'
import { fetchAhead } from '~/lib/lazy'
import { plannerScene } from '~/lib/mapScene'
import { usePlannerStore } from '~/stores/planner'

// The three steps. Which one is on screen, how its panel stands and what is on the map: everything
// else is in the frame or in the step itself.
const planner = usePlannerStore()
const { wide, touch } = useFrame()

/** The first question is on screen and can be answered: from now on code may be fetched that it does not need. */
const later = ref(false)
let idle: ReturnType<typeof setTimeout> | undefined
onMounted(() => {
  planner.start()
  planner.enter()
  later.value = true
  idle = setTimeout(fetchAhead, 2000)
})
onBeforeUnmount(() => {
  clearTimeout(idle)
  planner.leave()
})

const frame = ref<InstanceType<typeof AppFrame> | null>(null)
/** Pointed at, in the list or on the map. */
const hot = ref<string | null>(null)

const shape = computed(() => {
  switch (planner.screen) {
    case 'say': return planner.place ? 'card' : 'middle'
    case 'where': return 'middle'
    // Only words and one button: no need to cover the map with an empty sheet.
    case 'pick': return !planner.searching && (planner.current?.state === 'empty' || planner.problem?.boxed === false) ? 'content' : 'sheet'
    case 'day': return 'sheet'
  }
})
/** "Say it" has one only once there is something to plan. */
const hasBar = computed(() => planner.screen === 'pick' || planner.screen === 'day' || (planner.screen === 'say' && planner.bar.kind !== 'none'))
/** Each search is a step of its own. */
const step = computed(() => (planner.screen === 'pick' ? `pick ${planner.current?.id ?? 0}` : planner.screen))
/** Another list, or a day that was worked out anew, begins at its top. */
const scrollKey = computed(() => (planner.screen === 'pick' ? `${step.value} ${planner.searching}` : planner.screen === 'day' ? `day ${planner.plans}` : step.value))
const share = computed<[number, number]>(() => (planner.screen === 'day' ? [0.67, 0.72] : [0.67, 0.69]))
const focus = computed(() => {
  if (planner.screen === 'say' && !touch.value) return ['[name=q]']
  if (planner.screen === 'where' && (planner.locationBlocked || planner.placeError)) return ['#ody-place']
  return []
})
const scene = computed(() => plannerScene(planner, { hot: hot.value, phone: !wide.value }))

function press(id: string) {
  if (planner.screen === 'day') planner.openStop(id)
  // A list that is about to be replaced cannot be opened, on the map as little as in the panel.
  else if (planner.screen === 'pick' && !planner.searching && planner.current?.state !== 'empty') planner.openRow(id)
  else if (planner.screen === 'say') {
    planner.earlierOpen = true
    planner.openRow(id)
  } else return
  frame.value?.show()
}
</script>

<template>
  <!-- As the server sends it, this is the first question. A day this browser keeps comes in its place once it
       is mounted, and until then the question is covered (lib/early.ts). -->
  <AppFrame
    ref="frame" :shape="shape" :scene="scene" :step="step" :scroll-key="scrollKey" :share="share" :focus="focus" @press="press" @hot="hot = $event"
  >
    <template #top><StepBar /></template>
    <TripRunning v-if="later" />
    <SayScreen v-if="planner.screen === 'say'" :hot="hot" @hot="hot = $event" />
    <WhereScreen v-else-if="planner.screen === 'where'" />
    <PickScreen v-else-if="planner.screen === 'pick'" :hot="hot" @hot="hot = $event" />
    <DayScreen v-else :hot="hot" @hot="hot = $event" />
    <template v-if="hasBar" #bar>
      <DayBar v-if="planner.screen === 'day'" />
      <PickBar v-else />
    </template>
  </AppFrame>
</template>
