<script lang="ts">
import { lazy } from '~/lib/lazy'

// Not on a first visit, where nothing is picked yet.
const EarlierPlaces = lazy(() => import('~/components/EarlierPlaces.vue'), { quiet: true })
</script>

<script setup lang="ts">
import { computed } from 'vue'
import { RouterLink } from 'vue-router'
import IdeaTiles from '~/components/IdeaTiles.vue'
import SearchField from '~/components/SearchField.vue'
import SettingCells from '~/components/SettingCells.vue'
import { fetchAhead } from '~/lib/lazy'
import { IDEAS } from '~/lib/planner'
import { usePlannerStore } from '~/stores/planner'
import { yourPlaces } from '~/utils/format'

// Step 1. The first visit has one question and nothing else: no map, no location, no settings.
// Later, with a place, the three settings stand under it.
defineProps<{ hot: string | null }>()
defineEmits<{ hot: [id: string | null] }>()
const planner = usePlannerStore()
const first = computed(() => planner.place === null)
const picked = computed(() => planner.picks.length)
</script>

<template>
  <div data-test="say">
    <div v-if="first" class="ody-brand"><span class="ody-logo" aria-hidden="true" />Odyssey</div>
    <h1 class="ody-h1" tabindex="-1">{{ picked > 0 ? 'What else do you feel like?' : 'What do you feel like doing?' }}</h1>
    <EarlierPlaces v-if="picked > 0" :rows="planner.pickedRows" :hot="hot" @hot="$emit('hot', $event)">{{ yourPlaces(picked, 'stays', 'stay') }} in your day.</EarlierPlaces>
    <p v-else-if="first" class="ody-sub ody-say-line">
      Say it in your own words. I'll show what's open nearby, you pick what you like, and I'll put it in order for your day.
    </p>
    <SearchField class="ody-say-field" :words="planner.fieldWords" :glow="!planner.bar.glows" @search="planner.say" @begin="fetchAhead" @type="planner.typeWords" />
    <p class="ody-mut ody-say-or">Or tap one:</p>
    <IdeaTiles :ideas="IDEAS" @pick="planner.say" @begin="fetchAhead" />
    <p v-if="first" class="ody-mut ody-say-foot">
      No account needed. Your searches aren't kept. <RouterLink to="/privacy" class="ody-inline">Privacy</RouterLink>
    </p>
    <template v-else>
      <SettingCells class="ody-say-cells" />
      <p v-if="planner.weatherLine" class="ody-mut ody-low-gone ody-say-sky" data-test="weather">{{ planner.weatherLine }}</p>
    </template>
  </div>
</template>

<style>
.ody-say-line { margin-top: 0.25rem; }
.ody-say-field { margin-top: 0.875rem; }
.ody-say-or { margin: 0.8125rem 0 0.4375rem; }
.ody-say-foot { margin-top: 1rem; }
.ody-say-cells { margin-top: 0.75rem; }
.ody-say-sky { margin-top: 0.6875rem; }
@media (min-width: 700px) and (max-height: 520px) { .is-middle .ody-brand { display: none; } .ody-say-field { margin-top: 0.625rem; } .ody-say-or { margin: 0.5rem 0 0.375rem; } }
</style>
