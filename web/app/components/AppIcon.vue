<script lang="ts">
// Hairline icons on a 20 px grid. They stand beside words and never replace them, so they are
// hidden from screen readers. On foot and by car have their own: TravelGlyph.
const PATHS = {
  back: '<path d="M12 4.5 6.5 10l5.5 5.5"/>',
  forward: '<path d="M8 4.5 13.5 10 8 15.5"/>',
  open: '<path d="m5.5 8 4.5 4.5L14.5 8"/>',
  close: '<path d="m5 5 10 10M15 5 5 15"/>',
  check: '<path d="m4.5 10.5 3.5 3.5 7.5-8"/>',
  more: '<circle cx="4.5" cy="10" r="0.6"/><circle cx="10" cy="10" r="0.6"/><circle cx="15.5" cy="10" r="0.6"/>',
  plus: '<path d="M10 4.5v11M4.5 10h11"/>',
  minus: '<path d="M4.5 10h11"/>',
  pin: '<path d="M10 18s6-5.4 6-10a6 6 0 0 0-12 0c0 4.6 6 10 6 10Z"/><circle cx="10" cy="8" r="2.2"/>',
  target: '<circle cx="10" cy="10" r="5.5"/><circle cx="10" cy="10" r="1.5"/><path d="M10 1.5v3M10 15.5v3M1.5 10h3M15.5 10h3"/>',
  clock: '<circle cx="10" cy="10" r="7.5"/><path d="M10 5.5V10l3 2"/>',
  museum: '<path d="M3 7.5 10 3l7 4.5zM4.5 8v7M8 8v7M12 8v7M15.5 8v7M3 16.5h14"/>',
  fork: '<path d="M6 2.5V8a2 2 0 0 0 2 2v7.5M4 2.5V8a2 2 0 0 0 2 2h2a2 2 0 0 0 2-2V2.5M7 2.5V7M14 17.5V2.5c-2 1-2.5 4-2.5 7.5H14"/>',
  bike: '<circle cx="5" cy="13" r="3.2"/><circle cx="15" cy="13" r="3.2"/><path d="M5 13 8 7h5l2 6M8 7l3 6h-6M7 5h2.5M13 7l-.5-2.5H15"/>',
  compass: '<circle cx="10" cy="10" r="7.5"/><path d="m13 7-1.8 4.2L7 13l1.8-4.2z"/>',
  go: '<path d="M17 3 9.5 17l-1.7-6.3L2 8.5zM7.8 10.7 17 3"/>',
  share: '<path d="M10 12V2.5M6.5 5.5 10 2.5l3.5 3M5.5 9H4v8.5h12V9h-1.5"/>',
  link: '<path d="M8.5 11.5a3 3 0 0 0 4.3 0l3-3a3 3 0 0 0-4.3-4.3l-1 1M11.5 8.5a3 3 0 0 0-4.3 0l-3 3a3 3 0 0 0 4.3 4.3l1-1"/>',
  file: '<path d="M5 2.5h6.5L15 6v11.5H5zM11 2.5V6.5h4M7.5 10.5h5M7.5 13.5h5"/>',
  group: '<circle cx="7" cy="7" r="2.7"/><path d="M2 16.5c0-3 2-5 5-5s5 2 5 5M13 4.5a2.7 2.7 0 0 1 0 5M14.5 11.8c2.2.6 3.5 2.3 3.5 4.7"/>',
} as const
export type IconName = keyof typeof PATHS
</script>

<script setup lang="ts">
defineProps<{ name: IconName; small?: boolean }>()
</script>

<template>
  <svg class="ody-icon" :class="{ 'is-small': small }" viewBox="0 0 20 20" aria-hidden="true" focusable="false" v-html="PATHS[name]" />
</template>

<style>
.ody-icon {
  flex: none; width: 1.25rem; height: 1.25rem; fill: none; stroke: currentColor; stroke-width: 1.6; stroke-linecap: round; stroke-linejoin: round;
}
.ody-icon.is-small { width: 1rem; height: 1rem; }
</style>
