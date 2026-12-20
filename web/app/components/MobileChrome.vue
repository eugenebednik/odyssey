<script setup lang="ts">
import { computed, onMounted } from 'vue'
import { usePlannerStore } from '~/stores/planner'
import { sharedStopsFrom } from '~/lib/groupTrip'
import { useTripStore } from '~/stores/trip'
import { formatPlanDate, formatTemperature } from '~/utils/format'

// 2b — pills + prompt over the map, glass sheet at the bottom.
const planner = usePlannerStore()
/**
 * Group trips on a phone browser, which had none at all: the sheet showed the planner and
 * nothing else, so an invite link opened on a phone — which is where links are opened — reached
 * a page that could not join the trip it named.
 */
const trips = useTripStore()
const config = useRuntimeConfig()

onMounted(() => void trips.restore())

/** No real Apple flow on the web yet: reached only in development, through the mock verifier. */
function signIn(provider: 'apple' | 'google'): void {
  void trips.signIn(provider, `mock:${provider}-local:local@example.com:Traveller`)
}

/** A real identity token from Apple, with the name Apple sends only the first time. */
function signInWithApple(idToken: string, name: string | undefined): void {
  void trips.signIn('apple', idToken, name)
}

function signInWithGoogle(idToken: string): void {
  void trips.signIn('google', idToken)
}

const sharedWithTrip = computed(() => {
  const shared = trips.trip?.sharedPlan?.plan.stops
  const here = planner.plan?.stops
  if (!shared || !here || shared.length !== here.length) return false
  return here.every((stop, i) => shared[i]?.name === stop.name)
})

/** Whose trip this is, for a member. */
const hostName = computed(() =>
  trips.trip?.members.find((m) => m.isHost)?.displayName ?? trips.trip?.name ?? 'the host',
)

/** A member changing walk/drive is asking for their route again, in the other mode. */
function changeMode(mode: 'walk' | 'drive'): void {
  planner.setTravelMode(mode)
  void trips.routeToStop(trips.route?.stop.index)
}

function shareWithTrip(): void {
  const plan = planner.plan
  if (!plan) return
  const intent = planner.result?.intent.label
  const day = formatPlanDate(plan.date)
  const title = intent ? `${intent} · ${day}` : day
  const payload = sharedStopsFrom(plan)
  void (trips.trip ? trips.sharePlan(title, payload) : trips.createAround(title, payload))
}

const weatherText = computed(() => {
  const weather = planner.context?.weather
  return weather ? `${formatTemperature(weather, planner.temperatureUnit)}${planner.temperatureUnit.toUpperCase()} · ${weather.condition}` : ''
})

const QUICK: { label: string; prompt: string }[] = [
  { label: 'Bike', prompt: 'I want to bike today' },
  { label: 'Museums', prompt: 'Show me museums' },
  { label: 'Eat now', prompt: "I'm here and hungry" },
  { label: 'Explore', prompt: 'Just exploring' },
]
</script>

<template>
  <div style="position: absolute; top: calc(12px + env(safe-area-inset-top)); left: 0; right: 0; padding: 0 16px; display: flex; flex-direction: column; gap: 10px; align-items: stretch; z-index: 3">
    <div style="display: flex; justify-content: center; gap: 8px; min-width: 0">
      <LocationPill v-if="planner.loc" :label="planner.loc.label" :coords="planner.locNamed ? null : planner.loc" :source="planner.locSource" mobile style="min-width: 0" @change="planner.changeLocation()" />
      <TimeSetter :local-time="planner.localTime" :overridden="planner.timeOverridden" :format="planner.timeFormat" mobile style="flex: none" @set="planner.setTime" @now="planner.useNow" @format="planner.setTimeFormat" />
    </div>
    <form v-if="!trips.isMember" style="position: relative" @submit.prevent="planner.submitPrompt()">
      <input
        v-model="planner.prompt" class="ody-in" placeholder="What do you feel like?" aria-label="What do you feel like?"
        autocomplete="off" data-1p-ignore data-lpignore="true" data-form-type="other" enterkeyhint="search" maxlength="200"
        style="padding-right: 56px; background: rgba(22, 24, 38, 0.85); backdrop-filter: blur(12px); -webkit-backdrop-filter: blur(12px)"
      >
      <button type="submit" class="ody-glowbtn" aria-label="Plan" :disabled="planner.thinking" style="position: absolute; right: 6px; top: 6px; width: 40px; height: 40px; padding: 0; border-radius: 11px">→</button>
    </form>
    <div v-if="planner.idle && !trips.isMember" style="display: flex; gap: 6px; flex-wrap: wrap">
      <button v-for="q in QUICK" :key="q.label" type="button" class="ody-chip2 is-solid" style="min-height: 36px" @click="planner.submitPrompt(q.prompt)">{{ q.label }}</button>
    </div>
  </div>

  <section
    class="ody-glass" aria-label="Results"
    style="position: absolute; left: 0; right: 0; bottom: 0; border-radius: 28px 28px 0 0; transition: height 0.35s cubic-bezier(0.2, 0.8, 0.2, 1); display: flex; flex-direction: column; overflow: hidden; z-index: 2; max-height: calc(100dvh - 150px)"
    :style="{ height: `calc(${planner.sheetHeight}px + env(safe-area-inset-bottom))`, background: planner.showingPlan ? 'rgba(20, 22, 35, 0.9)' : undefined }"
  >
    <div class="ody-hair" style="position: absolute; left: 0; right: 0; top: 0" />
    <button
      type="button" :aria-label="planner.sheet === 'full' ? 'Collapse results' : 'Expand results'"
      style="padding: 12px 0 6px; display: grid; place-items: center; cursor: pointer; background: none; border: 0; width: 100%; min-height: 28px"
      @click="planner.toggleSheet()"
    >
      <span style="width: 36px; height: 4px; border-radius: 2px; background: #595d6c" />
    </button>

    <div v-if="planner.idle" style="padding: 4px 20px 20px">
      <div style="display: flex; align-items: center; gap: 8px; margin-bottom: 8px">
        <UnitToggle :units="planner.units" style="flex: none" @change="planner.setUnits" />
        <TravelToggle :mode="planner.travelMode" style="flex: none" @change="planner.setTravelMode" />
        <!-- Weather has no tile on mobile: a compact chip, which is also the °C · °F switch. -->
        <button
          v-if="planner.context?.weather" type="button" class="ody-chip2" data-test="weather-chip" style="margin-left: auto; min-height: 36px; min-width: 0"
          :aria-label="`${weatherText} — switch to ${planner.temperatureUnit === 'c' ? 'Fahrenheit' : 'Celsius'}`"
          @click="planner.setTemperatureUnit(planner.temperatureUnit === 'c' ? 'f' : 'c')"
        >
          <span style="overflow: hidden; text-overflow: ellipsis; white-space: nowrap">{{ weatherText }}</span>
        </button>
      </div>
      <div style="display: flex; align-items: center; gap: 8px; margin-bottom: 8px">
        <span class="ody-mono" style="color: #9184d9">Located</span>
        <span
          class="ody-mono-none" :class="{ 'is-edited': planner.locSource === 'manual' }" data-test="located"
          style="font-size: 13px; font-weight: 500; min-width: 0; overflow: hidden; text-overflow: ellipsis; white-space: nowrap"
        >{{ planner.placeName }}</span>
        <RadiusControl
          :radius="planner.radius" :mode="planner.travelMode" variant="chip" style="margin-left: auto; flex: none" @update="planner.setRadius" @preview="planner.previewRadius"
          @units="planner.setUnits"
        />
        <button type="button" class="btn btn-ghost" style="font-size: 12px; min-height: 36px" @click="planner.changeLocation()">Change</button>
      </div>
      <p style="font-size: 13px; color: #9397ab; line-height: 1.5">
        Tell me what you feel like doing and I’ll show what’s open around you today. Not where you actually are (VPN)? Tap Change.
      </p>
      <MemberTripView
        v-if="trips.isMember"
        :host-name="hostName" :trip-name="trips.trip?.sharedPlan?.title ?? trips.trip?.name ?? ''"
        :stops="trips.sharedStops" :route="trips.route" :routing="trips.routing"
        :mode="planner.travelMode" :unit="planner.radius.unit"
        style="padding-left: 0; padding-right: 0"
        @go-to="trips.routeToStop" @change-mode="changeMode" @leave="trips.leave"
      />

      <!-- Idle only: in the results and plan states the sheet belongs to the list. -->
      <div class="ody-hair" style="opacity: 0.35; margin-top: 12px" />
      <GroupTripPanel
        :account="trips.account" :trip="trips.trip" :my-trips="trips.myTrips" :sharing="trips.sharing" :awaiting-fix="trips.awaitingFix"
        :busy="trips.busy" :error="trips.error" :notice="trips.notice" :joining="trips.joining" :panel-hidden="trips.panelHidden" :left="trips.left" :providers="trips.providers"
        :google-client-id="config.public.googleClientId" :apple-services-id="config.public.appleServicesId" style="padding-left: 0; padding-right: 0"
        @sign-in="signIn" @google-credential="signInWithGoogle" @apple-credential="signInWithApple" @sign-out="trips.signOut" @show="trips.showPanel" @create="trips.create" @join="trips.join" @open="trips.open"
        @start-sharing="trips.startSharing" @stop-sharing="trips.stopSharing"
        @leave="trips.leave" @end="trips.end" @close="trips.hidePanel" @dismiss-notice="trips.dismissNotice"
        @unshare-plan="trips.unsharePlan" @rejoin="trips.rejoin" @forget-left="trips.forgetLeftTrip"
      />
      <AboutRow :copyright="planner.legal.copyright" style="margin-top: 12px" @open="planner.openAbout" />
    </div>

    <AgentSteps v-if="planner.thinking" :steps="planner.steps" style="padding: 6px 20px 16px; gap: 9px" />
    <AgentSteps v-else-if="planner.planning" :steps="planner.planSteps" style="padding: 6px 20px 16px; gap: 9px" />

    <div v-if="planner.showingPlan" style="padding: 0 20px 8px; display: flex; align-items: center; gap: 8px">
      <UnitToggle :units="planner.units" style="flex: none" @change="planner.setUnits" />
      <TravelToggle :mode="planner.travelMode" style="flex: none" @change="planner.setTravelMode" />
    </div>
    <PlanView
      v-if="planner.showingPlan && planner.plan" :plan="planner.plan" :unit="planner.radius.unit" :time-format="planner.timeFormat" :stale="planner.planStale"
      :exporting="planner.exporting" :focused-id="planner.selectedId"
      :trip-name="trips.trip?.name ?? null" :can-start-trip="trips.isSignedIn" :shared-with-trip="sharedWithTrip" :sharing="trips.busy"
      @export="planner.exportPlan()" @back="planner.closePlan()"
      @reset="planner.reset()" @replan="planner.planDay()" @focus="planner.focusVenue" @share="shareWithTrip"
    />

    <template v-else-if="planner.hasResults && planner.result && !planner.planning">
      <div style="padding: 0 20px 2px; display: flex; align-items: center; gap: 8px">
        <span class="ody-mono" style="color: #9184d9; white-space: nowrap">{{ planner.result.intent.label }}</span>
        <button
          type="button" class="btn btn-ghost" data-test="located"
          style="font: 10px ui-monospace, Menlo, monospace; letter-spacing: 0.12em; text-transform: uppercase; color: #b2b6ca; padding: 2px 4px; min-width: 0; min-height: 36px"
          @click="planner.changeLocation()"
        >
          <span :class="{ 'is-edited': planner.locSource === 'manual' }" style="overflow: hidden; text-overflow: ellipsis; white-space: nowrap">{{ planner.placeName }}</span>&nbsp;✎
        </button>
        <button type="button" class="btn btn-ghost" style="margin-left: auto; font-size: 12px; white-space: nowrap; min-height: 36px" @click="planner.reset()">New request</button>
      </div>
      <div style="padding: 0 20px 10px; display: flex; align-items: center; gap: 8px">
        <UnitToggle :units="planner.units" style="flex: none" @change="planner.setUnits" />
        <TravelToggle :mode="planner.travelMode" style="flex: none" @change="planner.setTravelMode" />
        <RadiusControl
          :radius="planner.radius" :mode="planner.travelMode" variant="chip" style="margin-left: auto; flex: none" @update="planner.setRadius" @preview="planner.previewRadius"
          @units="planner.setUnits"
        />
      </div>
      <DetailCard v-if="planner.selected" :view="planner.selected" :mode="planner.travelMode" compact @pick="planner.togglePick" @notify="planner.notify" />
      <div class="ody-scroll" style="flex: 1; min-height: 0; padding: 0 8px 8px">
        <p v-if="!planner.venues.length || planner.sheet === 'full'" style="padding: 0 12px 10px; font-size: 13px; line-height: 1.5; color: #cfd3e5">
          {{ planner.result.summary }}
        </p>
        <ResultRow v-for="view in planner.venues" :key="view.venue.id" :view="view" :now-x="planner.nowX" :mode="planner.travelMode" compact @select="planner.select" @pick="planner.togglePick" />
        <div v-if="!planner.canPickMore" class="ody-mono ody-pick-hint" data-test="pick-hint">8 stops max</div>
      </div>
      <!-- Outside the scroller: always in reach, however long the list is. -->
      <div v-if="planner.venues.length" style="padding: 8px 12px calc(12px + env(safe-area-inset-bottom)); flex: none">
        <PlanButton :count="planner.pickedCount" :ready="planner.canPlan" style="width: 100%; min-height: 44px" @plan="planner.planDay()" />
      </div>
    </template>
  </section>
</template>
