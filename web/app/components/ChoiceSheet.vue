<script setup lang="ts">
import { onMounted, ref, useId } from 'vue'
import AppIcon from '~/components/AppIcon.vue'
import { focusFirst } from '~/composables/useFocus'
import { usePlannerStore } from '~/stores/planner'

// Every sheet: from the bottom of a phone, a dialog in the middle of anything wider. It has a cross,
// and closes with Escape, Back or a press outside. The page under it is inert (AppFrame), so the Tab
// key stays here; closing it puts the focus back where it was opened.
const props = defineProps<{
  title: string
  /** Has the focus instead of the title: a field that is there to be filled in. */
  focus?: string
}>()
const slots = defineSlots<{ default?: () => unknown; foot?: () => unknown }>()
const planner = usePlannerStore()
const id = useId()
const el = ref<HTMLElement | null>(null)

onMounted(() => {
  // A field only where a keyboard is at hand: on a phone it would cover half of what it is about.
  const field = props.focus && window.matchMedia?.('(hover: hover)').matches ? props.focus : null
  void focusFirst(() => el.value, field, 'h2')
})
</script>

<template>
  <div class="ody-layer" data-test="layer" @click.self="planner.closeSheet()">
    <section ref="el" class="ody-sheet ody-glass" role="dialog" aria-modal="true" :aria-labelledby="id" data-test="sheet">
      <div class="ody-hairline" aria-hidden="true" />
      <header>
        <h2 :id="id" tabindex="-1">{{ title }}</h2>
        <button type="button" aria-label="Close" data-test="close" @click="planner.closeSheet()"><AppIcon name="close" /></button>
      </header>
      <div class="ody-sheet-body" data-scroll><slot /></div>
      <footer v-if="slots.foot"><slot name="foot" /></footer>
    </section>
  </div>
</template>

<style>
.ody-layer { position: absolute; inset: 0; z-index: 30; display: flex; align-items: center; justify-content: center; padding: 16px; background: rgba(5, 6, 12, 0.62); }
.ody-sheet {
  position: relative; display: flex; flex-direction: column; width: 100%; max-width: 440px; max-height: 100%; border-radius: 20px; overflow: hidden;
  animation: ody-up 0.25s var(--ody-ease) both;
}
.ody-sheet > .ody-hairline { position: absolute; left: 0; right: 0; top: 0; }
.ody-sheet > header { flex: none; display: flex; align-items: flex-start; gap: 0.5rem; padding: 1rem 0.5rem 0.375rem 1.25rem; }
.ody-sheet > header > h2 { flex: 1; min-width: 0; padding-top: 0.5rem; font-size: 1.25rem; font-weight: 500; letter-spacing: -0.02em; line-height: 1.2; text-wrap: balance; overflow-wrap: anywhere; }
.ody-sheet > header > button { flex: none; display: grid; place-items: center; width: 44px; height: 44px; border-radius: 12px; color: var(--ody-text-3); }
.ody-sheet > header > button:hover { background: rgba(233, 233, 237, 0.07); }
.ody-sheet-body { min-height: 0; padding: 0.25rem 1.25rem 1.125rem; overflow-y: auto; overscroll-behavior: contain; container-type: inline-size; scrollbar-width: thin; scrollbar-color: var(--ody-off) transparent; }
.ody-sheet-body:last-child { padding-bottom: calc(1.125rem + env(safe-area-inset-bottom)); }
.ody-sheet > footer { flex: none; display: grid; gap: 0.375rem; padding: 0.75rem 1.25rem calc(1rem + env(safe-area-inset-bottom)); border-top: 1px solid var(--ody-hair); }
@media (max-width: 699px) {
  .ody-layer { align-items: flex-end; padding: 28px 0 0; }
  .ody-sheet { max-width: none; border-radius: 24px 24px 0 0; }
}
</style>
