<script setup lang="ts">
import type { ScenePin } from '~/lib/mapScene'
import type { PlacedPin } from '~/lib/pinLabels'

// A place or a stop on the map: its number, and its name where there is room for it. One that
// would cover a more important one is a dot, which opens its row all the same. The map puts this
// element's origin on the place itself; MapCanvas hears the presses, by `data-pin`.
defineProps<{ pin: ScenePin; placed: PlacedPin; hot?: boolean }>()
</script>

<template>
  <div
    class="ody-pin" data-test="pin"
    :class="{ 'is-open': pin.rank === 'open', 'is-hot': hot, 'is-picked': pin.picked, 'is-closed': pin.closed, 'is-dot': placed.dot }"
  >
    <!-- The map is one stop for the Tab key; from there the arrow keys go from pin to pin. -->
    <button
      type="button" tabindex="-1" :data-pin="pin.id" :aria-label="`${pin.name}, ${pin.status}`"
      :style="placed.nameShift ? { transform: `translateX(calc(-50% + ${placed.nameShift}px))` } : undefined"
    >
      <i v-if="!placed.dot" class="ody-num">{{ pin.label }}</i>
      <span v-if="placed.nameShift !== null && !placed.dot" class="ody-pin-name">{{ pin.name }}</span>
    </button>
  </div>
</template>

<style>
/* Sizes in px: lib/pinLabels.ts reckons with them. */
.ody-pin { position: absolute; width: 0; height: 0; z-index: 2; }
.ody-pin > button {
  position: absolute; left: 0; bottom: 12px; transform: translateX(-50%); display: flex; align-items: center; justify-content: center; gap: 7px;
  min-width: 30px; height: 30px; padding: 0 7px; border-radius: 9px; background: #1a1c2a; color: var(--ody-text-2); font-size: 12.5px; font-weight: 500;
  white-space: nowrap; box-shadow: 0 0 0 1px rgba(233, 233, 237, 0.26), 0 6px 16px rgba(0, 0, 0, 0.5); pointer-events: auto;
}
.ody-pin > button > i { font-size: 12px; }
/* A finger needs 44 px. */
.ody-pin > button::before { content: ""; position: absolute; inset: -7px; }
.ody-pin::after {
  content: ""; position: absolute; left: 0; bottom: 0; width: 1px; height: 12px; background: linear-gradient(rgba(233, 233, 237, 0.7), rgba(233, 233, 237, 0.1));
  pointer-events: none;
}
.ody-pin-name { max-width: 210px; overflow: hidden; text-overflow: ellipsis; }
.ody-pin.is-closed > button { background: var(--ody-off); color: #b8bccb; box-shadow: 0 0 0 1px rgba(233, 233, 237, 0.12); }
.ody-pin.is-picked { z-index: 3; }
.ody-pin.is-picked > button { color: var(--ody-accent-300); box-shadow: 0 0 0 2px var(--ody-accent), 0 6px 16px rgba(0, 0, 0, 0.5); }
.ody-pin.is-open { z-index: 6; }
.ody-pin.is-hot { z-index: 7; }
.ody-pin.is-open > button, .ody-pin.is-hot > button { background: var(--ody-accent); color: var(--ody-canvas); }
.ody-pin.is-dot { z-index: 1; }
.ody-pin.is-dot::after { display: none; }
.ody-pin.is-dot > button {
  bottom: -7px; min-width: 14px; width: 14px; height: 14px; padding: 0; border-radius: 50%; background: #565b70; box-shadow: 0 0 0 2px var(--ody-ground);
}
.ody-pin.is-dot > button::before { inset: -15px; }
.ody-pin.is-dot.is-closed > button { background: var(--ody-off); }
.ody-pin.is-dot.is-hot > button { background: var(--ody-accent); }
</style>
