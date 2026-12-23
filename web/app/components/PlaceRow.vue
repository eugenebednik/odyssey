<script setup lang="ts">
import { computed } from 'vue'
import AppIcon from '~/components/AppIcon.vue'
import type { PlaceRow } from '~/lib/planner'
import { tryText } from '~/utils/format'

// One place: what it is, whether it is open then, how far it is, and "Add". A tap on the rest of the
// row opens it where it stands, with everything one needs to decide.
const props = defineProps<{
  row: PlaceRow
  /** Picked from another list: a tick stands for the number. */
  earlier?: boolean
  /** Its pin is pointed at. */
  hot?: boolean
  /** The next thing to do is to add it. */
  glow?: boolean
}>()
defineEmits<{ open: []; toggle: []; hot: [on: boolean] }>()

/** The arrow stays with the last word when the name takes two lines. */
const name = computed(() => {
  const words = props.row.venue.name.split(' ')
  return { last: words.pop()!, rest: words.length > 0 ? `${words.join(' ')} ` : '' }
})
/** It comes from a place's own entry, so it is a web address only if it looks like one. */
const website = computed(() => (/^https?:\/\//i.test(props.row.venue.websiteUrl ?? '') ? props.row.venue.websiteUrl! : null))
</script>

<template>
  <li
    class="ody-row" :class="{ 'is-picked': row.picked, 'is-open': row.open, 'is-hot': hot }" :data-row="row.venue.id" data-test="row"
    @pointerenter="$event.pointerType === 'mouse' && $emit('hot', true)" @pointerleave="$emit('hot', false)"
  >
    <button type="button" class="ody-row-main" :aria-expanded="row.open" data-test="row-open" @click="$emit('open')">
      <span class="ody-badge ody-num" :class="{ 'is-on': row.picked }"><AppIcon v-if="earlier" name="check" small /><template v-else>{{ row.number }}</template></span>
      <span class="ody-row-text">
        <span class="ody-row-name">{{ name.rest }}<span class="ody-nowrap">{{ name.last }} <AppIcon name="open" small /></span></span><span class="ody-sr">. </span>
        <span class="ody-row-status" :class="`is-${row.status.kind}`">{{ row.statusText }}</span><span class="ody-sr">. </span>
        <span class="ody-row-way">{{ row.way }} · {{ row.venue.kind }}</span>
      </span>
    </button>
    <button
      v-if="row.canAdd || row.picked" type="button" class="ody-add" :class="{ 'is-on': row.picked, glow: glow && !row.picked }" :aria-pressed="row.picked"
      :aria-label="`${row.picked ? 'Added' : 'Add'}: ${row.venue.name}`" data-test="add" @click="$emit('toggle')"
    >
      <AppIcon :name="row.picked ? 'check' : 'plus'" small />{{ row.picked ? 'Added' : 'Add' }}
    </button>
    <div v-if="row.open" class="ody-row-more" data-test="row-more">
      <p v-if="row.venue.blurb">{{ row.venue.blurb }}</p>
      <p v-if="row.venue.knownFor">Known for: {{ row.venue.knownFor }}</p>
      <p v-for="item in row.venue.tryThis.slice(0, 3)" :key="item.name">{{ tryText(item) }}</p>
      <p v-if="row.rating" class="ody-mut">{{ row.rating }}</p>
      <p class="ody-mut">{{ row.venue.address ? `${row.venue.address} · ` : '' }}{{ row.distance }} away</p>
      <p class="ody-row-links">
        <a class="ody-link" :href="row.directions" target="_blank" rel="noopener noreferrer" data-test="row-directions">Directions<span class="ody-sr"> to {{ row.venue.name }}</span></a>
        <a v-if="website" class="ody-link" :href="website" target="_blank" rel="noopener noreferrer" data-test="row-website">Website<span class="ody-sr"> of {{ row.venue.name }}</span></a>
      </p>
    </div>
  </li>
</template>

<style>
.ody-row {
  display: flex; flex-wrap: wrap; align-items: stretch; gap: 0 4px; margin-bottom: 7px; border-radius: 14px; background: rgba(233, 233, 237, 0.028);
  box-shadow: inset 0 0 0 1px rgba(233, 233, 237, 0.08); transition: background 0.15s;
}
.ody-row.is-picked { box-shadow: inset 0 0 0 1px rgba(145, 132, 217, 0.75); }
.ody-row.is-hot, .ody-row.is-open { background: rgba(145, 132, 217, 0.1); box-shadow: inset 0 0 0 1px rgba(145, 132, 217, 0.6); }
.ody-row-main { flex: 1; display: flex; gap: 0.6875rem; min-width: 0; padding: 0.6875rem 0.25rem 0.6875rem 0.6875rem; border-radius: 14px; }
.ody-row-text { flex: 1; min-width: 0; }
.ody-row-name { display: block; font-size: 0.96875rem; font-weight: 500; line-height: 1.25; letter-spacing: -0.005em; overflow-wrap: anywhere; }
.ody-row-name .ody-icon { width: 0.875rem; height: 0.875rem; vertical-align: -0.1875rem; color: var(--ody-accent-400); transition: transform 0.2s; }
.ody-row.is-open .ody-row-name .ody-icon { transform: rotate(180deg); }
.ody-row-status { display: block; margin-top: 3px; font-size: 0.84375rem; color: var(--ody-accent-400); }
.ody-row-status.is-soon { color: var(--ody-warn); }
.ody-row-status.is-later { color: var(--ody-text-2); }
.ody-row-status.is-closed, .ody-row-status.is-unknown { color: var(--ody-muted); }
.ody-row-way { display: block; margin-top: 1px; font-size: 0.8125rem; color: var(--ody-muted); }
.ody-add {
  align-self: center; flex: none; display: flex; align-items: center; justify-content: center; gap: 0.3125rem; min-width: 4.75rem; min-height: 2.75rem; margin-right: 10px;
  padding: 0 0.375rem; border: 1px solid rgba(145, 132, 217, 0.45); border-radius: 11px; color: var(--ody-accent-300); font-size: 0.875rem; font-weight: 500;
}
.ody-add:hover { background: rgba(145, 132, 217, 0.14); }
.ody-add.is-on { border-color: transparent; background: rgba(145, 132, 217, 0.18); }
.ody-add.glow { border-color: var(--ody-accent); background: rgba(145, 132, 217, 0.14); box-shadow: 0 0 20px rgba(145, 132, 217, 0.42); }
.ody-row-more { flex: 1 0 100%; display: grid; gap: 5px; padding: 0 0.875rem 0.375rem 3.25rem; font-size: 0.875rem; color: var(--ody-text-2); overflow-wrap: anywhere; animation: ody-up 0.25s both; }
.ody-row-links { display: flex; flex-wrap: wrap; gap: 0 1.25rem; }
.ody-row-links > .ody-link { padding: 0; }
/* The panel is the container. Large text: "Add" under what it is about. */
@container (max-width: 17rem) {
  .ody-row-main { flex-basis: 100%; }
  .ody-add { flex: 1 0 auto; margin: 0 0.6875rem 0.6875rem; }
  .ody-row-more { padding-left: 0.875rem; }
}
@media (min-width: 700px) and (max-height: 520px) { .ody-row-main { padding-top: 0.5625rem; padding-bottom: 0.5625rem; } }
</style>
