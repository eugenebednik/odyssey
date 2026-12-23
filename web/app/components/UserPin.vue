<script setup lang="ts">
// The white dot: "You", or "Start" for a place that was typed. The host puts this element's origin
// on the spot. It takes no presses.
defineProps<{ label: string }>()
</script>

<template>
  <div class="ody-mark" data-test="mark">
    <b />
    <span>{{ label }}</span>
  </div>
</template>

<style>
.ody-mark { position: absolute; width: 0; height: 0; z-index: 4; pointer-events: none; }
.ody-mark > b {
  position: absolute; left: -7px; top: -7px; width: 14px; height: 14px; border-radius: 50%; background: #fff;
  box-shadow: 0 0 0 4px rgba(145, 132, 217, 0.45), 0 0 18px rgba(145, 132, 217, 0.9);
}
.ody-mark > span {
  position: absolute; left: 0; top: 12px; transform: translateX(-50%); padding: 1px 7px; border-radius: 7px; background: var(--ody-text); color: var(--ody-canvas);
  font-size: 12px; font-weight: 500; line-height: 17px; white-space: nowrap;
}
</style>
