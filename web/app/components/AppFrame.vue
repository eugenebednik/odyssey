<script lang="ts">
import { lazy } from '~/lib/lazy'

/** Another page with a frame was on screen since the site was opened. Set in a browser only. */
let visited = false

// Its code comes once there is something to show on it, which is not on the first question. The page
// works without: no line for "on its way", and nothing in its place if it never comes.
const MapCanvas = lazy(() => import('~/components/MapCanvas.vue'), { quiet: true })
</script>

<script setup lang="ts">
import { computed, nextTick, onBeforeUnmount, onMounted, ref, shallowRef, watch } from 'vue'
import EarlyNotes from '~/components/EarlyNotes.vue'
import MessageStrip from '~/components/MessageStrip.vue'
import SheetHandle, { type SheetSize } from '~/components/SheetHandle.vue'
import SheetLayer from '~/components/SheetLayer.vue'
import { focusFirst, focusOn, openerNow, reveal, scrollBox, usePressed } from '~/composables/useFocus'
import { useFrame } from '~/composables/useFrame'
import { takeOver } from '~/lib/early'
import { freeArea, type Padding, type Rect } from '~/lib/mapCamera'
import type { MapScene } from '~/lib/mapScene'
import { usePlannerStore } from '~/stores/planner'

// The frame of every page with a panel: the step bar, the panel with its bar, the map behind them
// and the sheet over them. On a phone the panel is a sheet at the bottom; from 700 px on it is a
// column on the left. A page fills in what it shows; everything that has to be the same on all of
// them is here: one message, one live region, Escape and Back, where the focus goes, and which part
// of the map is free.
const props = withDefaults(defineProps<{
  /**
   * `sheet`: over the map, at one of three heights on a phone. `content`: as high as what is in it.
   * `card`: the same, under the step bar. `middle`: a page without a map, its card in the middle.
   */
  shape: 'sheet' | 'content' | 'card' | 'middle'
  /** Null = nothing to show on a map, so none is loaded. */
  scene?: MapScene | null
  /** The step on screen. When it changes, the focus goes to its heading. */
  step: string
  /** What is scrolled: each list keeps its place. */
  scrollKey?: string
  /** Share of a phone's height the sheet takes, and on one that is not higher than 700 px. */
  share?: [number, number]
  /** What has the focus instead of the heading, in this order: selectors inside the panel. */
  focus?: string[]
}>(), { scene: null, scrollKey: '', share: () => [0.67, 0.69], focus: () => [] })
defineEmits<{ press: [id: string]; hot: [id: string | null] }>()
const slots = defineSlots<{ top?: () => unknown; default?: () => unknown; bar?: () => unknown }>()

const planner = usePlannerStore()
const { wide } = useFrame()
usePressed()

const root = ref<HTMLElement | null>(null)
const top = ref<HTMLElement | null>(null)
const panel = ref<HTMLElement | null>(null)
const body = ref<HTMLElement | null>(null)

// — the sheet of a phone —
const size = ref<SheetSize>('half')
/** While a finger holds it. */
const held = ref<number | null>(null)
const heights = (): Record<SheetSize, number> => {
  const all = root.value?.clientHeight || window.innerHeight
  const half = all * props.share[all > 700 ? 0 : 1]
  return { map: Math.min(230, all * 0.34), half, full: Math.max(half, all - (top.value?.offsetHeight ?? 52) - 18) }
}
const panelStyle = computed(() => ({
  '--ody-share': `${props.share[0] * 100}dvh`, '--ody-share-short': `${props.share[1] * 100}dvh`, ...(held.value === null ? {} : { height: `${held.value}px` }),
}))

/** A pin was pressed while the sheet was out of the way: what it opens has to be seen. */
function show() {
  if (size.value === 'map') size.value = 'half'
}
/** Somebody wants to see something on the map: the sheet lets go of it. */
function showMap() {
  if (size.value === 'full') size.value = 'half'
}

// — the free part of the map —
const free = shallowRef<Padding>({ top: 0, right: 0, bottom: 0, left: 0 })
/** With less than this left over there is no map to speak of; it stays as it was, for when it is back. */
const LEAST_FREE = 90
/**
 * The map ends where the sheet begins. Under one that is being pulled down it has to go on at once, as
 * far down as the sheet can go: px from the bottom. Null = nothing is being uncovered.
 */
const uncovered = ref<number | null>(null)

/** A plain object: the fields of a DOMRect are not its own, so `{ ...rect }` has none of them. */
function rectOf(el: HTMLElement): Rect {
  const { left, top: above, right, bottom } = el.getBoundingClientRect()
  return { left, top: above, right, bottom }
}

function measure() {
  if (!root.value || held.value !== null) return
  const all = rectOf(root.value)
  if (all.right <= all.left) return
  const covers = [top.value, panel.value].flatMap((el) => (el ? [rectOf(el)] : []))
  const next = freeArea(all, covers, 0)
  if (all.bottom - all.top - next.top - next.bottom < LEAST_FREE) return
  const old = free.value
  if (Math.abs(next.top - old.top) + Math.abs(next.right - old.right) + Math.abs(next.bottom - old.bottom) + Math.abs(next.left - old.left) > 1) free.value = next
}

let sizes: ResizeObserver | undefined
let settled: ReturnType<typeof setTimeout> | undefined
function settle() {
  clearTimeout(settled)
  settled = setTimeout(() => {
    measure()
    if (held.value === null) uncovered.value = null
    keepPlace()
  }, 80)
}
// Pulled all the way, the sheet has its new height while the finger still holds it, and changes no more
// when it lets go.
watch(held, (height) => {
  if (height === null) settle()
  else if (height < free.value.bottom) uncovered.value ??= heights().map
})
onMounted(() => {
  measure()
  if (typeof ResizeObserver === 'undefined') return
  // Once it stands still: a map that follows every frame of a moving sheet is busy for nothing.
  sizes = new ResizeObserver(settle)
  for (const el of [root.value, top.value, panel.value]) if (el) sizes.observe(el)
})
onBeforeUnmount(() => {
  sizes?.disconnect()
  clearTimeout(settled)
})

// — scrolling: a list is where it was when it is on screen again —
const scrolled = new Map<string, number>()
watch(() => props.scrollKey, (_, before) => scrolled.set(before, scrollBox(body.value)?.scrollTop ?? 0), { flush: 'pre' })
watch(() => props.scrollKey, (key) => {
  const box = scrollBox(body.value)
  if (box) box.scrollTop = scrolled.get(key) ?? 0
}, { flush: 'post' })

// A phone that is turned has other line breaks and another panel. What was being read is still there:
// the open row as a whole, or else the row that was at the top.
let atTop: { row: HTMLElement; above: number } | null = null
let width = 0
let resting: ReturnType<typeof setTimeout> | undefined
function onScroll() {
  clearTimeout(resting)
  resting = setTimeout(notePlace, 120)
}
function notePlace() {
  const box = scrollBox(body.value)
  atTop = null
  if (!box || box.scrollTop < 8) return
  const { top: edge } = box.getBoundingClientRect()
  for (const row of box.querySelectorAll<HTMLElement>('[data-row], [data-stop]')) {
    const at = row.getBoundingClientRect()
    if (at.bottom > edge) return void (atTop = { row, above: at.top - edge })
  }
}
function keepPlace() {
  const now = root.value?.clientWidth ?? 0
  const turned = width !== 0 && now !== width
  width = now
  const box = scrollBox(body.value)
  if (!turned || !box) return
  const open = box.querySelector<HTMLElement>(':is([data-row], [data-stop]) [aria-expanded="true"]')?.closest<HTMLElement>('[data-row], [data-stop]')
  if (open) reveal(open, false)
  else if (atTop?.row.isConnected) box.scrollTop += atTop.row.getBoundingClientRect().top - box.getBoundingClientRect().top - atTop.above
}
onBeforeUnmount(() => clearTimeout(resting))

// — focus —
const inPanel = () => panel.value
/**
 * The code of a step may still be on its way, on its first visit. With it comes a heading, or the words that it did not load.
 * False: the page was closed meanwhile, and has no say any more in what the next one does.
 */
async function drawn(): Promise<boolean> {
  await nextTick()
  while (panel.value && !panel.value.querySelector('h1')) await new Promise((resolve) => setTimeout(resolve, 50))
  return panel.value !== null
}
async function toStep() {
  const { step } = props
  const from = document.activeElement
  if (!(await drawn())) return
  // Somebody was quicker, and is somewhere on the new step by now: they stay there.
  const now = document.activeElement
  if (now !== null && now !== from && now !== document.body) return
  if (step === props.step && planner.sheet === null) await focusFirst(inPanel, ...props.focus, 'h1')
}
watch(() => props.step, () => {
  // What is new is shown at the usual height, whatever the last step was pulled to.
  size.value = 'half'
  if (planner.sheet === null) void toStep()
})
/** The one that opened the sheet on screen. */
let opener: HTMLElement | null = null
watch(() => planner.sheet, (sheet, before) => {
  // One sheet after the other: the way back is to where the first was opened.
  if (sheet !== null && before === null) opener = openerNow()
  if (sheet !== null) return
  const back = opener
  opener = null
  const step = props.step
  void nextTick(() => {
    // The answer led on to another step, which has seen to it.
    if (step === props.step && !focusOn(back)) void toStep()
  })
}, { flush: 'pre' })
/** The code of the page is there, and hears what is pressed. Not yet, on the page as the server sends it. */
const live = ref(visited)
onMounted(async () => {
  const first = !visited
  visited = true
  // The page itself is mounted after its frame, and puts on screen what this browser keeps.
  if (!(await drawn())) return
  takeOver()
  live.value = true
  // A page of Odyssey after another one is a step like any other. The first page of a visit leaves
  // the focus where the browser put it, but for a field that waits for the answer.
  if (!first || props.focus.length > 0) void toStep()
})

// — Escape is Back, for whatever lies over the screen —
function onKey(event: KeyboardEvent) {
  if (event.key !== 'Escape' || event.defaultPrevented || event.isComposing) return
  if (planner.escape()) event.preventDefault()
}
onMounted(() => window.addEventListener('keydown', onKey))
onBeforeUnmount(() => window.removeEventListener('keydown', onKey))

/** Undo and "Try again" are about one stop: it is shown, and the focus is on it. The button itself is gone. */
async function answer(how: 'undo' | 'retry') {
  const { message } = planner
  const id = message?.stopId
  message?.[how]?.()
  await focusFirst(inPanel, ...(id ? [`[data-stop="${CSS.escape(id)}"] button`, `[data-row="${CSS.escape(id)}"] button`] : []), 'h1')
  const at = document.activeElement?.closest<HTMLElement>('[data-stop], [data-row]')
  if (at) reveal(at)
}

/** What is about the person's own day waits until they are back there: "Undo" would do nothing they could see. */
const message = computed(() => (planner.message?.own && !planner.onSteps ? null : planner.message))

defineExpose({ show, showMap })
</script>

<template>
  <div ref="root" class="ody-frame" :class="[`is-${shape}`, `is-${size}`]" data-test="frame">
    <div class="ody-column" :inert="planner.sheet !== null" @scroll.passive="onScroll">
      <header v-if="slots.top" ref="top" class="ody-top ody-glass"><slot name="top" /></header>
      <main ref="panel" class="ody-panel ody-glass" :class="{ 'is-held': held !== null }" :style="panelStyle">
        <div class="ody-hairline" aria-hidden="true" />
        <SheetHandle v-if="shape === 'sheet' && !wide" :size="size" :heights="heights" @size="size = $event" @drag="held = $event" />
        <div ref="body" class="ody-body" data-scroll @scroll.passive="onScroll"><slot /></div>
        <footer v-if="slots.bar || message" class="ody-foot">
          <MessageStrip v-if="message" :message="message" @undo="answer('undo')" @retry="answer('retry')" />
          <slot name="bar" />
        </footer>
      </main>
    </div>
    <MapCanvas v-if="scene" :scene="scene" :free="free" :uncovered="uncovered" :inert="planner.sheet !== null" @press="$emit('press', $event)" @hot="$emit('hot', $event)" />
    <SheetLayer />
    <EarlyNotes v-if="!live" />
    <p class="ody-sr" role="status" aria-live="polite" data-test="announcement">{{ planner.announcement }}</p>
  </div>
</template>

<style>
.ody-frame { position: fixed; inset: 0; overflow: hidden; background: var(--ody-deep); }
/* Before a place is known there is no map, and nothing is loaded for one. */
.ody-frame::before {
  content: ""; position: absolute; inset: 0;
  background: radial-gradient(90% 60% at 50% 0, rgba(145, 132, 217, 0.13), transparent 70%), radial-gradient(#ffffff0d 1px, transparent 1.4px) 0 0 / 26px 26px, var(--ody-ground);
}
.ody-column { position: absolute; z-index: 10; display: flex; flex-direction: column; gap: 8px; pointer-events: none; }
.ody-column > * { pointer-events: auto; }
.ody-top { position: relative; z-index: 1; flex: none; display: flex; min-height: 53px; padding: 4px; border-radius: 18px; }
.ody-panel { position: relative; display: flex; flex-direction: column; min-height: 0; border-radius: 18px; container-type: inline-size; }
.ody-panel > .ody-hairline { position: absolute; left: 18px; right: 18px; top: 0; z-index: 2; }
.ody-body {
  position: relative; flex: 1 1 auto; min-height: 0; overflow-y: auto; overscroll-behavior: contain; padding: 1rem 1.125rem 0.875rem; scrollbar-width: thin;
  scrollbar-color: var(--ody-off) transparent;
}
.ody-foot { flex: none; padding: 0.625rem 0.875rem calc(0.75rem + env(safe-area-inset-bottom)); border-top: 1px solid var(--ody-hair); }
.ody-foot > .ody-strip { margin-bottom: 0.5625rem; }
.ody-foot > .ody-strip:last-child { margin-bottom: 0; }

/* The handle (SheetHandle): 26 px high inside the sheet; the finger has room above it, over the map. */
.ody-handle { position: relative; z-index: 3; flex: none; display: grid; place-items: center; width: 100%; height: 26px; touch-action: none; cursor: grab; }
.ody-handle::before { content: ""; position: absolute; inset: -20px calc(50% - 90px) 0; }
.ody-handle::after { content: ""; width: 40px; height: 4px; border-radius: 4px; background: #6b6f80; }
.ody-handle:active { cursor: grabbing; }

/* Wide: a column on the left; a card in the middle while there is no map. */
@media (min-width: 700px) {
  .ody-column { left: 20px; top: 20px; bottom: 20px; width: 384px; }
  .is-sheet > .ody-column > .ody-panel { flex: 1 1 auto; }
  .is-middle > .ody-column { left: 50%; width: min(520px, calc(100% - 40px)); transform: translateX(-50%); justify-content: center; }
  .is-middle > .ody-column > .ody-top { align-self: center; width: min(440px, 100%); }
  .is-middle .ody-body { padding: 1.75rem 1.875rem; }
  .is-middle .ody-h1:not(.is-small) { font-size: 1.75rem; }
}
@media (min-width: 1101px) { .ody-column { width: 410px; } .is-middle > .ody-column { width: 520px; } }
/* A phone held sideways. */
@media (min-width: 700px) and (max-height: 520px) {
  .ody-column { left: max(8px, env(safe-area-inset-left)); top: 8px; bottom: 8px; width: 432px; gap: 6px; }
  .is-middle > .ody-column { width: min(640px, calc(100% - 16px)); }
  .ody-top { min-height: 46px; padding: 1px 4px; border-radius: 14px; }
  .ody-panel { border-radius: 14px; }
  .ody-body { padding: 0.5625rem 0.875rem 0.625rem; }
  .ody-foot { padding: 0.4375rem 0.625rem 0.5rem; }
  .is-middle .ody-body { padding: 0.75rem 1.25rem; }
  .is-middle .ody-h1:not(.is-small) { font-size: 1.25rem; }
  .ody-h1:not(.is-small) { font-size: 1.125rem; }
  .ody-frame .btn { min-height: 2.875rem; }
  .ody-frame .ody-input { min-height: 3.125rem; }
  .ody-frame .ody-field > .btn { min-height: 2.75rem; }
  /* Said to a screen reader, and left out to look at: there is no room for it. */
  .ody-low { position: absolute; width: 1px; height: 1px; overflow: hidden; clip-path: inset(50%); }
  .ody-low-gone { display: none; }
}

/* A phone: the step bar at the top, the panel at the bottom. */
@media (max-width: 699px) {
  .ody-column { inset: 0; padding: max(10px, env(safe-area-inset-top)) 10px 0; }
  .ody-top { min-height: 52px; border-radius: 16px; }
  .ody-body { padding: 1rem 1rem 0.875rem; }
  .is-sheet > .ody-column > .ody-panel, .is-content > .ody-column > .ody-panel { flex: 0 1 auto; margin: auto -10px 0; border-radius: 24px 24px 0 0; }
  /* As high as this, or as the step bar leaves room for. */
  .is-sheet > .ody-column > .ody-panel { height: var(--ody-share); transition: height 0.28s var(--ody-ease); }
  .is-sheet.is-map > .ody-column > .ody-panel { height: min(230px, 34dvh); }
  .is-sheet.is-full > .ody-column > .ody-panel { height: 100dvh; }
  .is-sheet > .ody-column > .ody-panel.is-held { transition: none; }
  .is-sheet .ody-body { padding-top: 0.25rem; }
  .is-content > .ody-column > .ody-panel { max-height: 75dvh; }
}
@media (max-width: 699px) and (max-height: 700px) { .is-sheet > .ody-column > .ody-panel { height: var(--ody-share-short); } }
/* Text twice as large as usual: all of the height is needed to read. */
@media (max-width: 13.5em) {
  .is-sheet > .ody-column > .ody-panel, .is-sheet.is-map > .ody-column > .ody-panel { height: 100dvh; }
  .is-content > .ody-column > .ody-panel { max-height: none; }
}
/* A small window, or a page enlarged to twice its size: step bar, panel and button scroll away together. */
@media (max-width: 699px) and (max-height: 400px) {
  .ody-column { display: block; overflow-y: auto; }
  .ody-column > .ody-top { margin-bottom: 8px; }
  .ody-frame > .ody-column > .ody-panel, .is-sheet.is-map > .ody-column > .ody-panel, .is-sheet.is-full > .ody-column > .ody-panel { height: auto !important; max-height: none; }
  .ody-body { overflow: visible; }
  .ody-handle { display: none; }
}
@media (max-width: 380px) { .ody-h1:not(.is-small) { font-size: 1.3125rem; } }
</style>
