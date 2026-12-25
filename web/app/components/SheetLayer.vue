<script lang="ts">
import type { Component } from 'vue'
import { lazy } from '~/lib/lazy'
import type { Sheet } from '~/lib/trail'

// Once for the whole site, not once for each page: otherwise a sheet that has long been here is
// fetched and waited for again on the next page.
const ShareSheet = lazy(() => import('~/components/ShareSheet.vue'))
const MenuSheet = lazy(() => import('~/components/MenuSheet.vue'))
const PersonSheet = lazy(() => import('~/components/PersonSheet.vue'))
const ReportSheet = lazy(() => import('~/components/ReportSheet.vue'))
const TripSheet = lazy(() => import('~/components/TripSheet.vue'))
const SHEETS: Record<Sheet, Component> = {
  where: lazy(() => import('~/components/WhereSheet.vue')),
  when: lazy(() => import('~/components/WhenSheet.vue')),
  reach: lazy(() => import('~/components/ReachSheet.vue')),
  mode: lazy(() => import('~/components/ModeSheet.vue')),
  newDay: lazy(() => import('~/components/NewDaySheet.vue')),
  share: ShareSheet, sent: ShareSheet,
  // "Go together as a group", and what that asks for on the way.
  signIn: lazy(() => import('~/components/SignInSheet.vue')),
  tripName: lazy(() => import('~/components/TripNameSheet.vue')),
  menu: MenuSheet, deleteAccount: MenuSheet,
  lastDay: lazy(() => import('~/components/LastDaySheet.vue')),
  // Questions asked once, before something in a trip that others would notice.
  leaveTrip: TripSheet, endTrip: TripSheet, removePlan: TripSheet, removePerson: TripSheet,
  // Somebody who should not be in the trip, or a day that should not.
  person: PersonSheet, report: ReportSheet, reportDay: ReportSheet,
}
</script>

<script setup lang="ts">
import { computed } from 'vue'
import { usePlannerStore } from '~/stores/planner'

// Which component answers which sheet. One is open at a time, over whichever page it was opened on.
const planner = usePlannerStore()

const sheet = computed(() => (planner.sheet ? SHEETS[planner.sheet] : null))
</script>

<template>
  <!-- A key, so that one sheet after another is a new one: it takes the focus, and starts at its top. -->
  <component :is="sheet" v-if="sheet" :key="planner.sheet!" />
</template>
