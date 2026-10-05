<script setup lang="ts">
import { usePlannerStore } from '~/stores/planner'
import { useTripStore } from '~/stores/trip'

// 2a — floating glass console, left of a full-bleed map.
const planner = usePlannerStore()
// Group trips sit below the planner rather than replacing it: you can still search and plan
// while a trip is open, which is the point of having the map underneath.
const trips = useTripStore()

onMounted(() => void trips.restore())

const config = useRuntimeConfig()

/**
 * Apple's flow is not wired yet — it needs a paid developer enrolment we do not have — so this
 * is only reached when a provider is configured without a real client flow, which today means
 * the local mock verifier.
 */
function signIn(provider: 'apple' | 'google'): void {
  void trips.signIn(provider, `mock:${provider}-local:local@example.com:Traveller`)
}

/** A real identity token from Google's button; the API verifies it before believing it. */
function signInWithGoogle(idToken: string): void {
  void trips.signIn('google', idToken)
}

const QUICK = ['I want to bike today', 'Show me museums', "I'm here and hungry", 'Just exploring']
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

    <div style="padding: 4px 22px 14px">
      <form style="position: relative" @submit.prevent="planner.submitPrompt()">
        <input
          v-model="planner.prompt" class="ody-in" placeholder="What do you feel like today?" aria-label="What do you feel like today?"
          autocomplete="off" data-1p-ignore data-lpignore="true" data-form-type="other" maxlength="200" style="padding-right: 136px"
        >
        <div style="position: absolute; right: 7px; top: 7px; display: flex; gap: 4px">
          <button type="button" class="btn btn-ghost" style="font-size: 12px" @click="planner.reset()">Clear</button>
          <button type="submit" class="ody-glowbtn" style="padding: 8px 14px" :disabled="planner.thinking">Plan →</button>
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
      :exporting="planner.exporting" :focused-id="planner.selectedId" @export="planner.exportPlan()" @back="planner.closePlan()"
      @reset="planner.reset()" @replan="planner.planDay()" @focus="planner.focusVenue"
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

    <div class="ody-hair" style="opacity: 0.35; margin-top: auto" />
    <GroupTripPanel
      :account="trips.account" :trip="trips.trip" :my-trips="trips.myTrips" :sharing="trips.sharing" :awaiting-fix="trips.awaitingFix"
      :busy="trips.busy" :error="trips.error" :notice="trips.notice" :joining="trips.joining" :panel-hidden="trips.panelHidden" :providers="trips.providers"
      :google-client-id="config.public.googleClientId"
      @sign-in="signIn" @google-credential="signInWithGoogle" @sign-out="trips.signOut" @show="trips.showPanel" @create="trips.create" @join="trips.join" @open="trips.open"
      @start-sharing="trips.startSharing" @stop-sharing="trips.stopSharing"
      @leave="trips.leave" @end="trips.end" @close="trips.hidePanel" @dismiss-notice="trips.dismissNotice"
    />
    <div class="ody-hair" style="opacity: 0.35" />
    <AboutRow :copyright="planner.legal.copyright" style="padding: 8px 22px 10px" @open="planner.openAbout" />
  </aside>
</template>
