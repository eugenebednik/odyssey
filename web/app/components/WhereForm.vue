<script setup lang="ts">
import { computed, nextTick, ref, watch } from 'vue'
import AppIcon from '~/components/AppIcon.vue'
import type { NamedLocation } from '~/types/api'
import { usePlannerStore } from '~/stores/planner'

// Where to look: from the device, or typed. The same form on the page "Where" and in the sheet of
// the Where cell. One button glows: "Use my location", until something is typed or it cannot help.
const planner = usePlannerStore()

/** What was typed for the place there is now is no answer to where to look next. */
const text = ref(planner.placeError || planner.choices ? planner.typed : '')
const root = ref<HTMLElement | null>(null)
const input = ref<HTMLInputElement | null>(null)

const blocked = computed(() => planner.locationBlocked || planner.permission === 'denied')
/** The place is where the device is: there is nothing to ask it a second time. After a reload it may be somewhere else by now. */
const here = computed(() => planner.place !== null && planner.placeSource === 'device' && planner.here !== null)
const noFix = computed(() => planner.placeError?.kind === 'noFix')
/** The field comes first when the device cannot tell, or has told. */
const fieldOnly = computed(() => blocked.value || here.value || noFix.value)
const fieldGlows = computed(() => fieldOnly.value || text.value.trim() !== '')

function submit() {
  void planner.typePlace(text.value)
}
/** Something is wrong with what was typed: back to it. */
watch(() => planner.placeError, (error) => {
  if (error) void nextTick(() => input.value?.focus({ preventScroll: true }))
})
/** What was asked is answered, or asked in another way: the page has changed under the focus. */
watch([() => planner.choices, () => planner.locating], ([choices, locating], [, before]) => {
  // On the new question, "Which Springfield?", so that it is heard before the answers.
  if (choices) void nextTick(() => root.value?.closest('[data-test=where], [role=dialog]')?.querySelector<HTMLElement>('h1, h2')?.focus({ preventScroll: true }))
  // The button that was pressed is gone; what is read out instead says what to do.
  else if (before === 'no' && locating !== 'no') void nextTick(() => root.value?.querySelector<HTMLElement>('[role=status]')?.focus({ preventScroll: true }))
  else if (before !== 'no' && locating === 'no' && !planner.placeError) void nextTick(() => input.value?.focus({ preventScroll: true }))
})
function another() {
  text.value = ''
  planner.typeAnother()
  void nextTick(() => input.value?.focus())
}

/** "Springfield, Illinois" over "United States". */
function nameOf(place: NamedLocation): { name: string; region: string } {
  const [name, ...rest] = [place.label.split(' · ').join(', '), ...(place.detail?.split(', ') ?? [])]
  const region = rest.length > 1 ? rest.pop()! : ''
  return { name: [name, ...rest].join(', '), region }
}
</script>

<template>
  <div ref="root" class="ody-where">
    <template v-if="planner.choices">
      <ul class="ody-list" data-test="choices">
        <li v-for="(place, i) in planner.choices" :key="i">
          <button type="button" class="ody-list-row" data-test="choice" @click="planner.setPlace(place)">
            <AppIcon name="pin" /><span>{{ nameOf(place).name }}<small v-if="nameOf(place).region">{{ nameOf(place).region }}</small></span><AppIcon name="forward" small />
          </button>
        </li>
      </ul>
      <button type="button" class="ody-link" data-test="another" @click="another">Type another place</button>
    </template>

    <template v-else-if="planner.locating !== 'no'">
      <p class="ody-strip" role="status" tabindex="-1" data-test="finding"><span>Finding you. If your browser asks, choose <b>Allow</b>.</span></p>
      <button type="button" class="ody-link" data-test="stop-finding" @click="planner.stopFinding()">Type a place instead</button>
    </template>

    <template v-else>
      <template v-if="!fieldOnly">
        <button type="button" class="btn" :class="{ glow: !fieldGlows }" data-test="use-location" @click="planner.useDevice()"><AppIcon name="target" />Use my location</button>
        <p class="ody-mut ody-where-why">Your browser asks first. I use it to search. If you make a day, its start stays only in this browser.</p>
      </template>
      <form @submit.prevent="submit">
        <label class="ody-label" for="ody-place">{{ fieldOnly ? 'City, area or address' : 'Or type a place' }}</label>
        <div class="ody-field">
          <input
            id="ody-place" ref="input" v-model="text" class="ody-input" type="text" name="place" :placeholder="fieldOnly ? 'For example: Lisbon' : 'City, area or address'"
            autocomplete="off" enterkeyhint="go" maxlength="200" :aria-invalid="planner.placeError !== null || undefined" aria-describedby="ody-place-wrong" data-test="place"
          >
          <button type="submit" class="btn" :class="{ glow: fieldGlows }" data-test="look">Look here</button>
        </div>
        <div v-if="planner.placeBusy" class="ody-busy" role="status" :aria-label="`Looking for ${planner.typed}`" />
        <p v-if="planner.placeErrorText" id="ody-place-wrong" class="ody-wrong" role="alert" data-test="place-wrong">
          {{ planner.placeErrorText }}
          <button v-if="noFix || planner.placeError?.kind === 'failed'" type="button" class="ody-inline" :disabled="planner.retryIn > 0" data-test="place-retry" @click="planner.retry()">Try again</button>
        </p>
      </form>
      <details v-if="blocked" class="ody-where-help">
        <summary class="ody-link">I'd rather share my location</summary>
        <p class="ody-sub">Tap the icon beside the web address, find Location and choose Allow. I'll notice and carry on by myself.</p>
      </details>
    </template>
  </div>
</template>

<style>
.ody-where { --ody-field-button: 7rem; }
.ody-where b { font-weight: 500; color: var(--ody-text); }
.ody-where-why { margin: 0.5rem 0 1.125rem; }
.ody-where-help { margin-top: 0.625rem; }
.ody-where-help > summary { list-style: none; cursor: pointer; }
.ody-where-help > summary::-webkit-details-marker { display: none; }
</style>
