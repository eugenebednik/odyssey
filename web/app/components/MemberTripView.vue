<script setup lang="ts">
import type { MemberRoute, SavedPlanPayload } from '~/types/api'
import { formatDistance } from '~/utils/format'

/**
 * What the app is for somebody who joined a trip rather than made one.
 *
 * No prompt, no results, no "Plan my day": they are on a day somebody else planned, and a
 * second planner would only invite them to make a plan nobody else is following. What replaces
 * it is the question they actually have — where am I supposed to be, and how do I get there
 * from here.
 */
const props = defineProps<{
  hostName: string
  tripName: string
  stops: SavedPlanPayload['stops']
  /** This member's own way there. Null until a position and a plan both exist. */
  route: MemberRoute | null
  routing?: boolean
  mode: 'walk' | 'drive'
  unit: 'km' | 'mi'
}>()

const emit = defineEmits<{
  'go-to': [index: number]
  'change-mode': [mode: 'walk' | 'drive']
  'leave': []
}>()

/**
 * Leaving is not a thing to do by brushing a button, and not a thing to hide either: it is how
 * somebody gets their own app back. One click arms it, the second does it.
 */
const confirmingLeave = ref(false)

/** The stop being routed to, so the itinerary can mark where you are headed. */
const heading = computed(() => props.route?.stop.index ?? null)

const eta = computed(() => {
  if (!props.route) return null
  const prefix = props.route.estimated ? '≈' : ''
  return `${prefix}${props.route.minutes} min · ${formatDistance(props.route.distanceMeters, props.unit)}`
})
</script>

<template>
  <section class="ody-member" data-test="member-view" aria-label="Your way to the group">
    <div class="ody-member-head">
      <span class="ody-mono">On {{ hostName }}'s trip</span>
    </div>

    <!-- The one thing a member wants: where to go now, and how long it takes them. -->
    <div v-if="route" class="ody-member-next" data-test="member-next">
      <div class="ody-mono ody-member-label">Head for</div>
      <strong>{{ route.stop.name }}</strong>
      <div class="ody-member-eta">
        <span class="ody-mono" data-test="member-eta">{{ eta }}</span>
        <span v-if="route.stop.arrive" class="ody-mono ody-member-due">group there {{ route.stop.arrive }}</span>
      </div>
      <TravelToggle :mode="mode" @change="emit('change-mode', $event)" />
    </div>

    <p v-else-if="routing" class="ody-trip-note" data-test="member-routing">Working out your way there…</p>

    <p v-else-if="!stops.length" class="ody-trip-copy" data-test="member-waiting">
      {{ hostName }} has not shared a plan yet. You will see it here, and everyone's pins on the map.
    </p>

    <p v-else class="ody-trip-note" data-test="member-no-fix">
      Odyssey needs to know where you are before it can show you the way there.
    </p>

    <template v-if="stops.length">
      <div class="ody-trip-section">
        <span class="ody-mono">{{ tripName }}</span>
        <span class="ody-mono ody-trip-count">{{ stops.length }} {{ stops.length === 1 ? 'stop' : 'stops' }}</span>
      </div>
      <!-- Tappable, because "next by the clock" is a good default and a bad rule: people
           double back, skip ahead, and arrive out of order. -->
      <ol class="ody-member-stops" data-test="member-stops">
        <li v-for="(stop, i) in stops" :key="`${stop.name}-${i}`" :class="{ 'is-heading': heading === i }">
          <button type="button" :data-test="`member-stop-${i}`" :aria-current="heading === i ? 'step' : undefined" @click="emit('go-to', i)">
            <span class="ody-mono ody-member-index">{{ String(i + 1).padStart(2, '0') }}</span>
            <span class="ody-member-name">{{ stop.name }}</span>
            <span v-if="stop.arrive" class="ody-mono ody-member-time">{{ stop.arrive }}</span>
          </button>
        </li>
      </ol>
    </template>

    <!-- Apart from everything else, as "End trip" is for a host. -->
    <div class="ody-member-leave">
      <button
        type="button" class="ody-trip-destructive" :class="{ 'is-armed': confirmingLeave }"
        data-test="member-leave" @click="confirmingLeave ? emit('leave') : (confirmingLeave = true)"
      >
        {{ confirmingLeave ? 'Click again to leave' : 'Leave trip' }}
      </button>
      <p v-if="confirmingLeave" class="ody-trip-note" data-test="member-leave-note">
        Your pin and your name go. The trip carries on without you, and you can rejoin from here.
      </p>
    </div>
  </section>
</template>
