<script setup lang="ts">
import { usePlannerStore } from '~/stores/planner'
import { sharedStopsFrom } from '~/lib/groupTrip'
import { useTripStore } from '~/stores/trip'

// 2a — floating glass console, left of a full-bleed map.
//
// The planner only. Group trips are their own panel (GroupTripDock) rather than a section at
// the bottom of this one: they are a second thing of unbounded height, and sharing one column
// with them meant a roster of fifteen pushed "End trip" past the fold and drew the plan header
// over the trip name.
const planner = usePlannerStore()
// Read only, and for one reason: a finished day plan can be handed to the group trip, so the
// plan view needs to know whether there is one open. Everything else about trips lives in
// GroupTripDock.
const trips = useTripStore()

/** The plan on screen is the one the trip is sharing — compared by the stops, not by identity. */
const sharedWithTrip = computed(() => {
  const shared = trips.trip?.sharedPlan?.plan.stops
  const here = planner.plan?.stops
  if (!shared || !here || shared.length !== here.length) return false
  return here.every((stop, i) => shared[i]?.name === stop.name)
})

/**
 * A name for the plan inside the trip. The group sees "Museums · Mon 5 Oct" rather than "a
 * plan": what you asked for and which day, which is what anyone deciding whether to follow it
 * needs. Falls back to the date alone when the request has been cleared.
 */
function shareWithTrip(): void {
  const plan = planner.plan
  if (!plan) return
  const intent = planner.result?.intent.label
  const day = formatPlanDate(plan.date)
  const title = intent ? `${intent} · ${day}` : day
  const payload = sharedStopsFrom(plan)
  // In a trip, hand it over; otherwise start one around it.
  void (trips.trip ? trips.sharePlan(title, payload) : trips.createAround(title, payload))
}

const QUICK = ['I want to bike today', 'Show me museums', "I'm here and hungry", 'Just exploring']

/** Whose trip this is, for a member. Falls back to the trip's name when the host has no name. */
const hostName = computed(() =>
  trips.trip?.members.find((m) => m.isHost)?.displayName ?? trips.trip?.name ?? 'the host',
)

/** A member changing walk/drive is asking for their route again, in the other mode. */
function changeMode(mode: 'walk' | 'drive'): void {
  planner.setTravelMode(mode)
  void trips.routeToStop(trips.route?.stop.index)
}
</script>

<template>
  <aside
    class="ody-glass ody-fx" aria-label="Planner"
    style="position: absolute; left: 20px; top: 20px; bottom: 20px; width: 410px; border-radius: 18px; display: flex; flex-direction: column; overflow: hidden; z-index: 2"
  >
    <div class="ody-hair" style="opacity: 0.7" />
    <!-- One line, always: an overridden clock is tinted rather than captioned, which keeps
         the row inside the 410px panel with the wordmark intact. -->
    <header style="display: flex; align-items: center; gap: 8px; padding: 14px 12px 10px 20px; white-space: nowrap">
      <div class="ody-logo" />
      <div style="font-weight: 500; font-size: 17px; letter-spacing: -0.01em">Odyssey</div>
      <UnitToggle :units="planner.units" style="margin-left: auto" @change="planner.setUnits" />
      <!-- Results carry their own WALK · DRIVE next to the intent label; idle and the plan view get it here. -->
      <TravelToggle v-if="planner.idle || planner.showingPlan" :mode="planner.travelMode" @change="planner.setTravelMode" />
      <TimeSetter :local-time="planner.localTime" :overridden="planner.timeOverridden" :format="planner.timeFormat" style="margin-left: auto" @set="planner.setTime" @now="planner.useNow" @format="planner.setTimeFormat" />
    </header>

    <!-- On somebody else's trip the planner is not yours to use. What replaces it is the
         question a member actually has: where am I supposed to be, and how do I get there. -->
    <MemberTripView
      v-if="trips.isMember"
      :host-name="hostName" :trip-name="trips.trip?.sharedPlan?.title ?? trips.trip?.name ?? ''"
      :stops="trips.sharedStops" :route="trips.route" :routing="trips.routing"
      :mode="planner.travelMode" :unit="planner.radius.unit" :time-format="planner.timeFormat"
      @go-to="trips.routeToStop" @change-mode="changeMode"
    />

    <template v-else>
    <div style="padding: 4px 22px 14px">
      <form style="position: relative" @submit.prevent="planner.submitPrompt()">
        <input
          v-model="planner.prompt" class="ody-in" placeholder="What do you feel like today?" aria-label="What do you feel like today?"
          autocomplete="off" data-1p-ignore data-lpignore="true" data-form-type="other" maxlength="200" style="padding-right: 136px"
        >
        <div style="position: absolute; right: 7px; top: 7px; display: flex; gap: 4px">
          <!-- The words only. It used to wipe the results, the ticks and a built plan too, which is
               "New request" under a smaller name. -->
          <button v-if="planner.prompt" type="button" class="btn btn-ghost" data-test="clear-prompt" style="font-size: 12px" @click="planner.clearPrompt()">Clear</button>
          <!-- "Search", not "Plan": it finds what is open. "Plan my day" is the thing that plans. -->
          <button type="submit" class="ody-glowbtn" data-test="search" style="padding: 8px 14px" :disabled="planner.thinking">Search →</button>
        </div>
      </form>

      <template v-if="planner.idle">
        <div style="display: flex; flex-wrap: wrap; gap: 6px; margin-top: 12px">
          <button v-for="q in QUICK" :key="q" type="button" class="ody-chip2" @click="planner.submitPrompt(q)">{{ q }}</button>
        </div>
        <StatTiles
          :context="planner.context" :radius="planner.radius" :now-minutes="planner.nowMinutes" :mode="planner.travelMode" :temperature-unit="planner.temperatureUnit" :time-format="planner.timeFormat"
          @update-temperature="planner.setTemperatureUnit" @update-radius="planner.setRadius"
          @preview-radius="planner.previewRadius" @update-units="planner.setUnits"
        />
      </template>
    </div>

    <AgentSteps v-if="planner.thinking" :steps="planner.steps" style="padding: 6px 22px" />
    <AgentSteps v-else-if="planner.planning" :steps="planner.planSteps" style="padding: 6px 22px" />

    <PlanView
      v-else-if="planner.showingPlan && planner.plan" :plan="planner.plan" :unit="planner.radius.unit" :time-format="planner.timeFormat" :stale="planner.planStale"
      :exporting="planner.exporting" :focused-id="planner.selectedId"
      :trip-name="trips.trip?.name ?? null" :can-start-trip="trips.isSignedIn" :shared-with-trip="sharedWithTrip" :sharing="trips.busy"
      @export="planner.exportPlan()" @back="planner.closePlan()"
      @replan="planner.planDay()" @focus="planner.focusVenue" @share="shareWithTrip"
    />

    <template v-else-if="planner.hasResults && planner.result">
    <div class="ody-scroll ody-fx" style="flex: 1; min-height: 0; padding: 0 12px 8px">
      <p style="padding: 4px 10px 12px; font-size: 13.5px; line-height: 1.55; color: #cfd3e5">{{ planner.result.summary }}</p>
      <div style="display: flex; align-items: center; gap: 10px; padding: 0 10px 10px">
        <span class="ody-mono" style="color: #9184d9">{{ planner.result.intent.label }}</span>
        <TravelToggle :mode="planner.travelMode" @change="planner.setTravelMode" />
        <span style="flex: 1; height: 1px; background: linear-gradient(to right, rgba(145, 132, 217, 0.5), transparent)" />
        <span class="ody-mono">{{ planner.venues.length }} {{ planner.venues.length === 1 ? 'result' : 'results' }}</span>
      </div>
      <ResultRow v-for="view in planner.venues" :key="view.venue.id" :view="view" :now-x="planner.nowX" :mode="planner.travelMode" @select="planner.select" @pick="planner.togglePick" />
      <div v-if="!planner.canPickMore" class="ody-mono ody-pick-hint" data-test="pick-hint">8 stops max</div>
    </div>
      <!-- Outside the scroller: "Plan my day" stays in reach however long the list is. -->
      <div style="padding: 10px 22px 14px; display: flex; gap: 8px">
        <PlanButton v-if="planner.venues.length" :count="planner.pickedCount" :ready="planner.canPlan" style="flex: 1" @plan="planner.planDay()" />
        <button type="button" class="btn btn-secondary" @click="planner.reset()">New request</button>
      </div>
    </template>

    </template>

    <div class="ody-hair" style="opacity: 0.35; margin-top: auto" />
    <AboutRow :copyright="planner.legal.copyright" style="padding: 8px 22px 10px" @open="planner.openAbout" />
  </aside>
</template>
