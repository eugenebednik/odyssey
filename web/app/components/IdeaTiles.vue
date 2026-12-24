<script setup lang="ts">
import AppIcon, { type IconName } from '~/components/AppIcon.vue'
import type { IDEAS } from '~/lib/planner'

// One tap instead of typing: each searches with exactly the words on it.
type Idea = (typeof IDEAS)[number]
defineProps<{ ideas: readonly Idea[] }>()
defineEmits<{ pick: [words: Idea]; begin: [] }>()

const ICONS: Record<Idea, IconName> = { 'Museums': 'museum', 'Food': 'fork', 'A bike ride': 'bike', 'Just explore': 'compass' }
</script>

<template>
  <div class="ody-ideas">
    <div>
      <button v-for="idea in ideas" :key="idea" type="button" data-test="idea" @pointerdown="$emit('begin')" @click="$emit('pick', idea)">
        <AppIcon :name="ICONS[idea]" />{{ idea }}
      </button>
    </div>
  </div>
</template>

<style>
.ody-ideas { container-type: inline-size; }
.ody-ideas > div { display: grid; grid-template-columns: 1fr 1fr; gap: 8px; }
.ody-ideas button {
  display: flex; align-items: center; gap: 0.625rem; min-height: 3.25rem; padding: 0.375rem 0.8125rem; border: 1px solid rgba(145, 132, 217, 0.35); border-radius: 13px;
  background: rgba(145, 132, 217, 0.06); color: var(--ody-accent-300); font-size: 0.90625rem; line-height: 1.2; transition: background 0.15s, border-color 0.15s;
}
.ody-ideas button:hover { border-color: var(--ody-accent); background: rgba(145, 132, 217, 0.14); }
@container (max-width: 15rem) { .ody-ideas > div { grid-template-columns: 1fr; } }
@media (min-width: 700px) and (max-height: 520px) {
  .ody-ideas button { min-height: 2.875rem; }
  @container (min-width: 34rem) { .ody-ideas > div { grid-template-columns: repeat(4, 1fr); } }
}
</style>
