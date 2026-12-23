<script setup lang="ts">
import { computed, ref, watch } from 'vue'
import { useDismiss } from '~/composables/useDismiss'
import type { DistanceUnit, Radius } from '~/types/api'
import { convertRadiusTo, radiusScale, radiusToSlider, sliderToRadius, unitsFor, type Units } from '~/lib/radar'
import type { TravelMode } from '~/types/api'
import { RADIUS_LIMITS, formatRadius, radiusHint } from '~/utils/format'

// The mockup's third stat tile reads "Radius · adjustable" — this makes it so. `tile` is the
// desktop stat tile; `chip` is the mobile idle-sheet control (its popover is teleported out of
// the sheet, which clips its children).
const props = withDefaults(defineProps<{ radius: Radius; variant?: 'tile' | 'chip'; mode?: TravelMode }>(), { variant: 'tile', mode: 'walk' })
const emit = defineEmits<{
  /** Thumb released: apply (re-queries when results are showing). */
  update: [radius: Radius]
  /** Thumb moving: the radar follows live, nothing is fetched. */
  preview: [radius: Radius]
  /** KM · MI — converts, never re-queries. */
  units: [units: Units]
}>()

const open = ref(false)
const root = ref<HTMLElement | null>(null)
const panel = ref<HTMLElement | null>(null)
useDismiss([root, panel], open, () => (open.value = false))

// The slider drags a draft; the search only re-runs once the thumb is released.
const draft = ref<Radius>({ ...props.radius })
watch(() => props.radius, (next) => (draft.value = { ...next }), { deep: true })

const limits = computed(() => RADIUS_LIMITS[draft.value.unit])
// The slider runs over the positions of a log-ish scale (0.1 steps near the bottom, 5 near the top),
// so a small radius stays precise even though the range reaches 160 km / 100 mi.
const positions = computed(() => radiusScale(draft.value.unit).length - 1)
const position = computed(() => radiusToSlider(draft.value.value, draft.value.unit))
const fill = computed(() => `${(position.value / positions.value) * 100}%`)
const hint = (r: Radius) => radiusHint(r, props.mode)

function onDrag(event: Event) {
  draft.value = { ...draft.value, value: sliderToRadius(Number((event.target as HTMLInputElement).value), draft.value.unit) }
  emit('preview', { ...draft.value })
}

function commit() {
  emit('update', { ...draft.value })
}

function setUnit(unit: DistanceUnit) {
  if (unit === draft.value.unit) return
  draft.value = convertRadiusTo(draft.value, unit)
  emit('units', unitsFor(unit))
}
</script>

<template>
  <div ref="root" style="position: relative; min-width: 0">
    <button
      v-if="variant === 'tile'" type="button" class="ody-tile" data-test="radius-trigger" aria-haspopup="dialog"
      :aria-expanded="open" title="Change search radius" @click="open = !open"
    >
      <div class="ody-mono">Radius</div>
      <div class="ody-tile-value" data-test="radius-value">{{ formatRadius(radius) }}</div>
      <div class="ody-tile-sub" data-test="radius-hint">{{ hint(radius) ? `${hint(radius)} · adjustable` : 'adjustable' }}</div>
    </button>
    <button
      v-else type="button" class="ody-chip2" data-test="radius-trigger" aria-haspopup="dialog" :aria-expanded="open"
      style="min-height: 36px" title="Change search radius" @click="open = !open"
    >
      <span class="ody-mono" style="color: inherit; opacity: 0.7">Radius</span>
      <span data-test="radius-value">{{ formatRadius(radius) }}</span>
    </button>

    <Teleport defer to="#ody-overlays" :disabled="variant === 'tile'">
      <div
        v-if="open" ref="panel" class="ody-glass ody-pop ody-fx" role="dialog" aria-label="Search radius" data-test="radius-popover"
        :style="variant === 'tile'
          ? { right: 0, top: 'calc(100% + 8px)' }
          : { left: '16px', right: '16px', top: 'calc(178px + env(safe-area-inset-top))', width: 'auto' }"
      >
        <div class="ody-hair" />
        <div style="display: flex; align-items: center; gap: 8px">
          <span class="ody-mono" style="color: #9184d9">Search radius</span>
          <div class="ody-seg" role="group" aria-label="Distance unit" style="margin-left: auto">
            <button type="button" data-test="unit-km" :aria-pressed="draft.unit === 'km'" @click="setUnit('km')">km</button>
            <button type="button" data-test="unit-mi" :aria-pressed="draft.unit === 'mi'" @click="setUnit('mi')">mi</button>
          </div>
        </div>
        <div style="display: flex; align-items: baseline; gap: 8px; margin: 10px 0 2px">
          <span style="font-size: 22px; font-weight: 500; letter-spacing: -0.015em" data-test="radius-draft">{{ formatRadius(draft) }}</span>
          <span v-if="hint(draft)" style="font-size: 12px; color: #9397ab">{{ hint(draft) }}</span>
        </div>
        <input
          class="ody-range" type="range" aria-label="Search radius" data-test="radius-range" min="0" :max="positions"
          step="1" :value="position" :aria-valuetext="formatRadius(draft)" :style="{ '--fill': fill }" @input="onDrag" @change="commit"
        >
        <div class="ody-mono" style="display: flex; justify-content: space-between; letter-spacing: 0.04em">
          <span>{{ limits.min }} {{ draft.unit }}</span><span>{{ limits.max }} {{ draft.unit }}</span>
        </div>
      </div>
    </Teleport>
  </div>
</template>
