<script setup lang="ts">
import { computed, ref } from 'vue'
import type { Padding } from '~/lib/mapCamera'
import type { VenueView } from '~/lib/planner'
import type { Coordinates, Radius } from '~/types/api'

// One interface over both maps: the live Google map when a browser key is configured, the
// mockup's CSS map otherwise (or if Google fails to load). Both pan and zoom freely.
const props = defineProps<{
  /** Group-trip members currently on the map; passed straight through to the map. */
  members?: { id: string, displayName: string, isHost: boolean, position: { lat: number, lng: number } | null }[]
  user: Coordinates | null
  center: Coordinates | null
  venues: VenueView[]
  radius: Radius
  radiusMeters: number
  areaMoved?: boolean
  /** The day plan's loop, when one is showing. */
  planPath?: Coordinates[] | null
  /** A shared plan's stops, drawn for members who have no venues of their own. */
  stops?: { name: string, lat: number, lng: number }[]
  headingFor?: number | null
  padding: Padding
  dimmed?: boolean
  mobile?: boolean
}>()
const emit = defineEmits<{
  select: [id: string]
  'preview-radius': [radius: Radius]
  'preview-center': [center: Coordinates]
  'commit-area': []
  'recenter-area': []
}>()

interface MapHandle {
  zoomIn: () => void
  zoomOut: () => void
  recenter: () => void
}

const config = useRuntimeConfig()
const googleFailed = ref(false)
const live = computed(() => !!config.public.googleMapsKey && !googleFailed.value)
const panned = ref(false)
const handle = ref<MapHandle | null>(null)

// Re-centre returns the camera to the user — and a moved search area with it.
function recenter() {
  if (props.areaMoved) emit('recenter-area')
  handle.value?.recenter()
}

const controlsStyle = computed(() =>
  props.mobile ? { right: '16px', bottom: `${props.padding.bottom - 12}px` } : { right: '20px', bottom: '20px' },
)
</script>

<template>
  <div class="ody-map-layer" :class="{ 'is-dimmed': dimmed }">
    <template v-if="live">
      <GoogleMap
        ref="handle" :api-key="config.public.googleMapsKey" :map-id="config.public.googleMapsMapId || undefined" :user="user" :center="center"
        :venues="venues" :radius="radius" :radius-meters="radiusMeters" :area-moved="areaMoved" :plan-path="planPath" :stops="stops" :heading-for="headingFor" :padding="padding" :mobile="mobile" :members="members"
        @select="$emit('select', $event)" @failed="googleFailed = true" @update:panned="panned = $event"
        @preview-radius="$emit('preview-radius', $event)" @preview-center="$emit('preview-center', $event)" @commit-area="$emit('commit-area')"
      />
      <!-- Nocturne atmosphere over the live tiles: translucent, never intercepts the map's gestures. -->
      <div class="ody-atmos" aria-hidden="true" />
    </template>
    <PlaceholderMap
      v-else ref="handle" :user="user" :center="center" :venues="venues" :radius="radius" :radius-meters="radiusMeters" :area-moved="areaMoved" :members="members"
      :plan-path="planPath" :padding="padding" :mobile="mobile" @select="$emit('select', $event)" @update:panned="panned = $event"
      @preview-radius="$emit('preview-radius', $event)" @preview-center="$emit('preview-center', $event)" @commit-area="$emit('commit-area')"
    />
  </div>

  <div v-if="user" class="ody-mapctl" :style="controlsStyle" role="group" aria-label="Map controls">
    <button v-if="panned || areaMoved" type="button" class="ody-glass ody-mapbtn ody-fx" data-test="recenter" aria-label="Back to my position" title="Back to my position" @click="recenter">
      <span class="ody-recenter-icon" />
    </button>
    <button type="button" class="ody-glass ody-mapbtn" aria-label="Zoom in" @click="handle?.zoomIn()">+</button>
    <button type="button" class="ody-glass ody-mapbtn" aria-label="Zoom out" @click="handle?.zoomOut()">−</button>
  </div>
</template>
