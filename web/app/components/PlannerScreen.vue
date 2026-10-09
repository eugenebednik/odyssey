<script setup lang="ts">
import { computed, nextTick, onBeforeUnmount, onMounted, watch } from 'vue'
import { useIsMobile } from '~/composables/useIsMobile'
import { panelPadding } from '~/lib/mapCamera'
import { usePlannerStore } from '~/stores/planner'
import { useTripStore } from '~/stores/trip'

// One screen, one state machine (lib/planner.ts). 2a and 2b differ only in chrome.
const planner = usePlannerStore()
const isMobile = useIsMobile()
// Group-trip pins ride on the same map as everything else.
const trips = useTripStore()

const padding = computed(() =>
  panelPadding({ mobile: isMobile.value, sheetHeight: planner.sheetHeight, hasDetail: planner.hasSel, hasLocation: planner.hasLoc }),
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
  void nextTick(() => document.querySelector<HTMLElement>('.ody-pill[title="Change location"]')?.focus())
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
      :copyright="planner.legal.copyright"
      @submit="planner.submitLocation" @use-device="planner.useDevice()" @cancel="cancelLocationDialog"
      @about="planner.openAbout"
    />

    <div
      v-if="planner.locating" class="ody-glass ody-fx" role="status"
      style="position: absolute; left: 50%; top: 50%; translate: -50% -50%; padding: 18px 26px; border-radius: 14px; display: flex; align-items: center; gap: 12px; font-size: 14px; color: #cfd3e5; white-space: nowrap; z-index: 5"
    >
      <span class="ody-dot" /><span class="ody-dot" /><span class="ody-dot" />Acquiring GPS fix…
    </div>

    <template v-if="planner.hasLoc && planner.loc">
      <MobileChrome v-if="isMobile" />
      <template v-else>
        <DesktopConsole />
        <GroupTripDock />
        <LocationPill
          :label="planner.loc.label" :coords="planner.locNamed ? null : planner.loc" :source="planner.locSource" class="ody-fx"
          style="position: absolute; left: 50%; top: 20px; translate: -50% 0; z-index: 3; max-width: min(420px, calc(100% - 40px))"
          @change="planner.changeLocation()"
        />
        <DetailCard
          v-if="planner.selected" :key="planner.selected.venue.id" :view="planner.selected" :mode="planner.travelMode"
          @change-mode="planner.setTravelMode" @pick="planner.togglePick" @notify="planner.notify"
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
