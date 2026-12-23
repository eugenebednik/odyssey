<script setup lang="ts">
import { computed } from 'vue'

// Another person of a group trip who has switched themselves on: their name, always, because a dot
// without one says nothing to somebody looking for a friend.
const props = defineProps<{ id: string; name: string; hot?: boolean }>()

const initial = computed(() => [...props.name.trim()][0]?.toUpperCase() ?? '?')
</script>

<template>
  <div class="ody-member" :class="{ 'is-hot': hot }" data-test="member-pin">
    <button type="button" tabindex="-1" :data-pin="id" :aria-label="`${name}, on the map`"><b>{{ initial }}</b></button>
    <span aria-hidden="true">{{ name }}</span>
  </div>
</template>

<style>
.ody-member { position: absolute; width: 0; height: 0; z-index: 5; }
.ody-member > button {
  position: absolute; left: -17px; top: -17px; display: grid; place-items: center; width: 34px; height: 34px; border-radius: 50%; background: #1a1c2a;
  color: var(--ody-accent-300); font-size: 13px; box-shadow: 0 0 0 2px var(--ody-accent-400), 0 6px 16px rgba(0, 0, 0, 0.6); pointer-events: auto;
}
.ody-member > button::before { content: ""; position: absolute; inset: -5px; border-radius: 50%; }
.ody-member > button > b { font-weight: 600; }
.ody-member > span {
  position: absolute; left: 0; top: 20px; transform: translateX(-50%); max-width: 140px; padding: 1px 7px; border-radius: 7px; overflow: hidden;
  text-overflow: ellipsis; white-space: nowrap; background: rgba(26, 28, 42, 0.92); color: var(--ody-accent-300); font-size: 12px; font-weight: 500;
  line-height: 17px; pointer-events: none;
}
.ody-member.is-hot { z-index: 7; }
.ody-member.is-hot > button { background: var(--ody-accent); color: var(--ody-canvas); }
</style>
