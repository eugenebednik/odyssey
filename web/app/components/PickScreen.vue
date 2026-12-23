<script setup lang="ts">
import { computed, ref, watch } from 'vue'
import AppIcon from '~/components/AppIcon.vue'
import IdeaTiles from '~/components/IdeaTiles.vue'
import PlaceRow from '~/components/PlaceRow.vue'
import SearchField from '~/components/SearchField.vue'
import SettingCells from '~/components/SettingCells.vue'
import { focusFirst, reveal } from '~/composables/useFocus'
import { reachText, type PlaceRow as Row } from '~/lib/planner'
import { usePlannerStore } from '~/stores/planner'
import { plural, yourPlaces } from '~/utils/format'

// Step 2. The list never goes away before there is a new one: while something is looked for, and
// when that fails, the old one stays below, and what is picked stays in any case.
defineProps<{ hot: string | null }>()
defineEmits<{ hot: [id: string | null] }>()

const planner = usePlannerStore()
const root = ref<HTMLElement | null>(null)

const picked = computed(() => planner.picks.length)
const empty = computed(() => planner.current?.state === 'empty')
/** A list is on screen: the one asked for, or an older one under a search or a failure. */
const listed = computed(() => !empty.value && planner.rows.length > 0)
/** A failure without anything to fall back on. */
const lost = computed(() => planner.problem !== null && !planner.problem.boxed)
const problem = computed(() => (planner.searching ? null : planner.problem))

const title = computed(() => {
  if (planner.searching) return listed.value ? `Looking for "${planner.wordsOnScreen}"` : `Looking ${planner.nearText}`
  if (problem.value) return problem.value.title
  if (empty.value) return `Nothing for "${planner.current!.words}" within a ${reachText(planner.current!.reach)}`
  return `${plural(planner.rows.length, 'place')} ${planner.nearText}`
})

const stay = (one: string, many: string) => (picked.value > 0 ? yourPlaces(picked.value, one, many) : '')
const line = computed<string | null>(() => {
  if (planner.searching) {
    if (planner.slow) return 'Still looking. This can take up to 20 seconds.'
    if (!listed.value) return `Finding places for "${planner.wordsOnScreen}", then checking their hours.`
    return [stay('stays.', 'stay.'), 'The old list stays until the new one is here.'].filter(Boolean).join(' ')
  }
  if (problem.value) return problem.value.text
  if (empty.value) {
    const further = planner.wider ? 'It may be further away.' : 'Try other words above, or another place.'
    return [further, stay('is still in your day.', 'are still in your day.')].filter(Boolean).join(' ')
  }
  return planner.pickNote?.text ?? null
})

// Picked in another search: one line, with the rows behind it.
const showEarlier = ref(false)
const isEarlier = (id: string | null) => id !== null && planner.earlierPicks.some((venue) => venue.id === id)

const glows = (row: Row) => row.open && row.canAdd && problem.value === null

// Opened or closed, by a press on the row, on its pin, by Escape or by Back: the focus is on the
// row's own button, and an open row is in view as a whole.
watch(() => planner.openVenueId, (id, before) => {
  if (isEarlier(id)) showEarlier.value = true
  if (planner.sheet !== null || planner.screen !== 'pick') return
  const row = `[data-row="${CSS.escape(id ?? before ?? '')}"]`
  void focusFirst(() => root.value, `${row} button`).then(() => {
    if (id !== null) reveal(root.value?.querySelector<HTMLElement>(row) ?? null)
  })
})
</script>

<template>
  <div ref="root" data-test="pick">
    <SearchField :words="planner.wordsOnScreen" @search="planner.say" />
    <SettingCells class="ody-pick-cells" />

    <!-- One heading for all that can become of a search, so that the focus stays on it. -->
    <div :class="{ 'ody-problem': problem?.boxed }" data-test="result">
      <h1 :class="problem?.boxed ? 'ody-h2' : ['ody-h1', { 'is-small': listed, 'ody-low': listed && !planner.searching }]" tabindex="-1">{{ title }}</h1>
      <p v-if="line" :class="problem || !listed ? 'ody-sub' : 'ody-mut'" data-test="line">
        {{ line }}
        <button v-if="!planner.searching && !problem && !empty && planner.pickNote?.link" type="button" class="ody-inline" data-test="choose-day" @click="planner.openSheet('when')">
          {{ planner.pickNote.link }}
        </button>
      </p>
      <button v-if="problem?.boxed" type="button" class="btn" :class="{ glow: planner.retryIn === 0 }" :disabled="planner.retryIn > 0" data-test="retry" @click="planner.retry()">
        {{ planner.retryIn > 0 ? `Try again in ${planner.retryIn} s` : 'Try again' }}
      </button>
    </div>
    <template v-if="planner.searching">
      <div class="ody-busy" />
      <template v-if="!listed"><div v-for="i in 3" :key="i" class="ody-bone" /></template>
    </template>

    <template v-if="!empty && !lost && listed">
      <section v-if="planner.earlierRows.length > 0 && !planner.searching" class="ody-earlier" aria-label="Picked before">
        <button type="button" :aria-expanded="showEarlier" data-test="earlier" @click="showEarlier = !showEarlier">
          <AppIcon name="check" small />
          <span v-if="planner.earlierRows.length === 1"><b>{{ planner.earlierRows[0]!.venue.name }}</b> is in your day</span>
          <span v-else><b>{{ planner.earlierRows.length }} earlier places</b> are in your day</span>
          <em>{{ showEarlier ? 'Hide' : 'Show' }}</em>
        </button>
        <ol v-if="showEarlier">
          <PlaceRow
            v-for="row in planner.earlierRows" :key="row.venue.id" :row="row" earlier :hot="hot === row.venue.id" :glow="glows(row)" @open="planner.openRow(row.venue.id)"
            @toggle="planner.togglePick(row.venue)" @hot="$emit('hot', $event ? row.venue.id : null)"
          />
        </ol>
      </section>
      <ol class="ody-rows" :class="{ 'ody-old': planner.searching }" :inert="planner.searching" data-test="rows">
        <PlaceRow
          v-for="row in planner.rows" :key="row.venue.id" :row="row" :hot="hot === row.venue.id" :glow="glows(row)" @open="planner.openRow(row.venue.id)"
          @toggle="planner.togglePick(row.venue)" @hot="$emit('hot', $event ? row.venue.id : null)"
        />
      </ol>
      <section v-if="!planner.searching" class="ody-else">
        <h2 class="ody-h2">Something else too?</h2>
        <p class="ody-mut">Your places stay in your day.</p>
        <IdeaTiles :ideas="planner.ideas" @pick="planner.say" />
      </section>
    </template>
  </div>
</template>

<style>
.ody-pick-cells { margin: 0.5625rem 0 0.875rem; }
.ody-rows { margin-top: 0.5625rem; }
.ody-earlier { margin-top: 0.625rem; }
.ody-earlier > button {
  display: flex; align-items: center; gap: 0.5625rem; width: 100%; min-height: 2.75rem; padding: 0.375rem 0.75rem; border-radius: 12px; background: rgba(145, 132, 217, 0.09);
  font-size: 0.84375rem; color: var(--ody-text-2);
}
.ody-earlier > button > svg { color: var(--ody-accent-400); }
.ody-earlier > button > span { flex: 1; min-width: 0; }
.ody-earlier b { font-weight: 500; color: var(--ody-text); }
.ody-earlier em { font-style: normal; font-weight: 500; color: var(--ody-accent-400); }
.ody-earlier > ol { margin-top: 7px; }
.ody-else { margin-top: 1.125rem; }
.ody-else > .ody-mut { margin: 0.125rem 0 0.5625rem; }
.ody-bone {
  height: 4.75rem; margin-bottom: 7px; border-radius: 14px;
  background: linear-gradient(90deg, rgba(233, 233, 237, 0.03), rgba(233, 233, 237, 0.07), rgba(233, 233, 237, 0.03));
}
</style>
