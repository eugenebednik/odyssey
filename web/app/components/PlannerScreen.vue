<script setup lang="ts">
import { computed, nextTick, onBeforeUnmount, onMounted, ref, watch } from 'vue'
import { useIsMobile } from '~/composables/useIsMobile'
import { panelPadding } from '~/lib/mapCamera'
import { usePlannerStore } from '~/stores/planner'
import { useTripStore } from '~/stores/trip'

// One screen, one state machine (lib/planner.ts). 2a and 2b differ only in chrome.
const planner = usePlannerStore()
const isMobile = useIsMobile()
// Group-trip pins ride on the same map as everything else.
const trips = useTripStore()

/**
 * The desktop trip dock, folded or open. It shares the right-hand column with the venue card,
 * so it folds while a card is open. Otherwise a trip remembers its own "Hide", and with no trip
 * it starts folded for somebody who is not signed in: a first visit gets one place to start.
 * `null` means nobody has chosen yet.
 */
const dockHiddenByHand = ref<boolean | null>(null)
const dockQuiet = computed(() => !trips.account && !trips.trip && !trips.joining && !trips.left && !trips.notice && !trips.error)
const dockCollapsed = computed(() => {
  if (planner.hasSel) return true
  if (trips.trip) return trips.panelHidden
  return dockHiddenByHand.value ?? dockQuiet.value
})
// Something the dock has to say (an invite opened, a problem, a trip ending) opens it again.
watch(() => [trips.joining, trips.error, trips.notice], (next) => {
  if (next.some(Boolean)) {
    dockHiddenByHand.value = false
    trips.showPanel()
  }
})

function expandDock(): void {
  if (planner.hasSel) planner.clearSelection()
  if (trips.trip) trips.showPanel()
  dockHiddenByHand.value = false
}

function collapseDock(): void {
  if (trips.trip) trips.hidePanel()
  else dockHiddenByHand.value = true
}

const padding = computed(() =>
  panelPadding({
    mobile: isMobile.value, sheetHeight: planner.sheetHeight, hasDetail: planner.hasSel, hasLocation: planner.hasLoc,
    hasDock: !isMobile.value && !dockCollapsed.value,
  }),
)

// On small screens the radar has no handles and always sits on the user: the slider resizes it.
// Shrinking the window while the search area is moved snaps it back.
watch(isMobile, (mobile) => {
  if (mobile) planner.recenterSearchArea()
})

/** Focus goes back to whichever "About" / "Legal" button opened the panel. */
function closeAbout() {
  const section = planner.aboutSection
  planner.closeAbout()
  void nextTick(() => document.querySelector<HTMLElement>(`[data-test=open-${section}]`)?.focus())
}

/** Cancel / Esc / scrim: nothing changed, and focus goes back to the pill that opened the dialog. */
function cancelLocationDialog() {
  planner.cancelLocationDialog()
  void nextTick(() => document.querySelector<HTMLElement>('[data-test=location-pill]')?.focus())
}

let clock: ReturnType<typeof setInterval> | undefined
onMounted(() => {
  void planner.init()
  clock = setInterval(() => void planner.tick(), 15_000)
})
onBeforeUnmount(() => clearInterval(clock))
</script>

<template>
  <main class="ody-app" :class="{ 'is-mobile': isMobile }">
    <!-- Every page gets a heading; the wordmark is drawn, not marked up as one. -->
    <h1 class="ody-sr">Odyssey: what is open around you, planned into a day</h1>
    <MapCanvas
      :user="planner.loc" :center="planner.center" :venues="planner.venues" :radius="planner.radius" :radius-meters="planner.radiusMeters"
      :area-moved="planner.areaMoved" :plan-path="trips.isMember ? trips.routePath : planner.planPath"
      :stops="trips.isMember ? trips.sharedStops : undefined" :heading-for="trips.route?.stop.index ?? null"
      :padding="padding" :dimmed="!planner.hasLoc" :mobile="isMobile"
      :members="trips.pins" @select="planner.select"
      @preview-radius="planner.previewRadius" @preview-center="planner.previewSearchCenter" @commit-area="planner.commitSearchArea()"
      @recenter-area="planner.recenterSearchArea()"
    />

    <!-- First run: no location, not dismissible. From the pill: over the live screen, dismissible, changes nothing until a new place resolves. -->
    <LocationGate
      v-if="planner.needsLoc || (planner.locDialog && !planner.locating)" v-model="planner.locText" :busy="planner.locBusy" :mobile="isMobile"
      :current="planner.loc ? { name: planner.locNamed ? planner.loc.label : planner.placeName, source: planner.locSource } : null"
      :copyright="planner.legal.copyright" :covered="!!planner.aboutSection"
      @submit="planner.submitLocation" @use-device="planner.useDevice()" @cancel="cancelLocationDialog"
      @about="planner.openAbout"
    />

    <!-- The wait can be twelve seconds, and the browser may be showing its own permission
         prompt, so there is always a way to stop waiting and type the place instead. -->
    <div
      v-if="planner.locating" class="ody-glass ody-fx ody-locating" role="status" data-test="locating"
    >
      <span class="ody-locating-line"><span class="ody-dot" /><span class="ody-dot" /><span class="ody-dot" />Finding where you are…</span>
      <button type="button" class="btn btn-ghost" data-test="type-instead" @click="planner.stopLocating()">Type a place instead</button>
    </div>

    <template v-if="planner.hasLoc && planner.loc">
      <MobileChrome v-if="isMobile" />
      <template v-else>
        <DesktopConsole />
        <GroupTripDock :collapsed="dockCollapsed" @expand="expandDock" @collapse="collapseDock" />
        <!-- Centred on the map between the console (430px) and the right-hand column (380px),
             not on the window, which put it over the console's own controls below 1100px. -->
        <LocationPill
          :label="planner.naming ? planner.placeName : planner.loc.label" :coords="planner.locNamed || planner.naming ? null : planner.loc" :source="planner.locSource" class="ody-fx ody-desk-pill"
          @change="planner.changeLocation()"
        />
        <DetailCard
          v-if="planner.selected" :key="planner.selected.venue.id" :view="planner.selected" :mode="planner.travelMode" class="ody-detail-under-dock"
          @change-mode="planner.setTravelMode" @pick="planner.togglePick" @notify="planner.notify" @close="planner.clearSelection()"
        />
      </template>
    </template>

    <AboutPanel
      v-if="planner.aboutSection" :content="planner.legal" :section="planner.aboutSection" @close="closeAbout"
    />

    <!-- Popovers that must escape a clipping panel (mobile sheet) teleport here. -->
    <div id="ody-overlays" style="position: absolute; inset: 0; pointer-events: none; z-index: 30" />
    <NoticeToast :notice="planner.notice" @dismiss="planner.dismissNotice()" />
  </main>
</template>
