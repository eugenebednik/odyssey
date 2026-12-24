<script lang="ts">
const NEVER = -Infinity
/** What the bar on screen does, and when a press last did something. "Plan my day" and "Stop" are two bars at the same place. */
let shown = { action: '', pressed: NEVER, deafSince: NEVER }
/** So long a press still belongs to the button that was there before. */
const DEAF_MS = 700
/** Another button that comes later than this after a press does not come from it. A slow phone takes a moment to draw one. */
const CAUSED_MS = 2_000
</script>

<script setup lang="ts">
import { computed, onBeforeUpdate, onMounted, onUpdated, ref, watch } from 'vue'
import AppIcon, { type IconName } from '~/components/AppIcon.vue'

// The bottom bar: the one next action, or one plain sentence that says what to do first. Every
// screen with something to do next has it at the same place.
const props = defineProps<{
  text: string
  /** What a press does, in one word. When a press has made it another one, a second press meant for the old one does nothing. */
  action?: string
  /** Under the text, smaller: the name of the stop. */
  detail?: string
  icon?: IconName
  glow?: boolean
  /** It leads out of Odyssey: a link in a tab of its own. */
  href?: string
  disabled?: boolean
  /** No button but a sentence, with a circle for each place: so many are filled. */
  hint?: number
}>()
const emit = defineEmits<{ press: [] }>()

/** "Add 2 or more places", which is what to do; the rest says why. */
const said = computed(() => {
  const at = props.text.search(/ to plan|(?<=added\.) /)
  return at < 0 ? { first: '', rest: props.text } : { first: props.text.slice(0, at), rest: props.text.slice(at) }
})
const DOTS = [22, 48]

// The second half of a double tap on "Plan my day" would press "Stop", and one on "Send the invite"
// leave for Google Maps. Only a press on the bar itself has a second half: after "Add" it hears at once.
function note() {
  const action = props.hint === undefined ? props.action ?? props.text : ''
  if (action === shown.action) return
  const now = performance.now()
  const { pressed, deafSince } = shown
  shown = { action, pressed: NEVER, deafSince: now - pressed < CAUSED_MS ? now : deafSince }
}
onMounted(note)
watch(() => [props.action, props.text, props.hint], note, { flush: 'post' })
function press(event: MouseEvent) {
  const now = performance.now()
  if (now - shown.deafSince < DEAF_MS) return event.preventDefault()
  shown.pressed = now
  emit('press')
}

// A button that has become a link, or the other way round, is another one to the browser, and the
// focus would fall off it: after "Stop", say, when "Directions" is back.
const el = ref<HTMLElement | null>(null)
let held = false
onBeforeUpdate(() => (held = el.value !== null && el.value === document.activeElement))
onUpdated(() => {
  if (held && document.activeElement === document.body) el.value?.focus({ preventScroll: true })
})
</script>

<template>
  <p v-if="hint !== undefined" class="ody-hint" data-test="hint">
    <svg width="74" height="22" viewBox="0 0 74 22" aria-hidden="true" focusable="false">
      <circle class="is-end" cx="4" cy="11" r="3" />
      <template v-for="(x, i) in DOTS" :key="x">
        <path :d="`M${i ? x - 19 : 8} 11H${x - 8}`" />
        <circle :class="i < hint ? 'is-full' : 'is-empty'" :cx="x" cy="11" r="7" />
        <path v-if="i < hint" class="is-tick" :d="`m${x - 3} 11 2.2 2.3 4-4.6`" />
      </template>
      <path d="M56 11h8" /><circle class="is-end" cx="68" cy="11" r="3" />
    </svg>
    <span><b>{{ said.first }}</b>{{ said.rest }}</span>
  </p>
  <a v-else-if="href" ref="el" class="btn" :class="{ glow }" :href="href" target="_blank" rel="noopener noreferrer" data-test="main" @click="press">
    <AppIcon v-if="icon" :name="icon" /><span>{{ text }}<small v-if="detail">{{ detail }}</small></span>
  </a>
  <button v-else ref="el" type="button" class="btn" :class="{ glow }" :disabled="disabled" data-test="main" @click="press">
    <AppIcon v-if="icon" :name="icon" /><span>{{ text }}<small v-if="detail">{{ detail }}</small></span>
  </button>
</template>

<style>
.ody-hint { display: flex; align-items: center; gap: 0.8125rem; min-height: 3.125rem; padding: 0 0.25rem; font-size: 0.90625rem; line-height: 1.3; color: var(--ody-text-2); }
.ody-hint > span { flex: 1; min-width: 0; }
.ody-hint b { font-weight: 500; color: var(--ody-text); }
.ody-hint > svg { flex: none; }
.ody-hint path { fill: none; stroke: rgba(145, 132, 217, 0.7); stroke-width: 1.2; }
.ody-hint .is-tick { stroke: var(--ody-accent-300); stroke-width: 1.6; }
.ody-hint .is-end { fill: #c6c9d8; }
.ody-hint .is-empty { fill: none; stroke: var(--ody-accent-400); stroke-width: 1.4; stroke-dasharray: 2.6 2.6; }
.ody-hint .is-full { fill: rgba(145, 132, 217, 0.25); stroke: var(--ody-accent); stroke-width: 1.4; }
@container (max-width: 20.5rem) { .ody-hint > svg { display: none; } }
@media (min-width: 700px) and (max-height: 520px) { .ody-hint { min-height: 2.75rem; } }
</style>
