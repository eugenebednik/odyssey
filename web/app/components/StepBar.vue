<script setup lang="ts">
import { computed } from 'vue'
import AppIcon from '~/components/AppIcon.vue'
import { usePlannerStore } from '~/stores/planner'

// The three steps, and the menu. A step that can be opened is a button; one that cannot is words, so
// that nobody presses something dead. On the page of a group trip its name stands here instead.
const props = defineProps<{
  trip?: string
  /** The page has a way to the visitor's own day of its own. */
  noDay?: boolean
}>()
const emit = defineEmits<{ day: [] }>()

const planner = usePlannerStore()
const LABELS = ['Say it', 'Pick places', 'Your day'] as const
const GO = ['say', 'pick', 'day'] as const

const at = computed(() => (planner.screen === 'pick' ? 1 : planner.screen === 'day' ? 2 : 0))
const steps = computed(() => LABELS.map((label, i) => ({
  label, number: i + 1, now: i === at.value, done: i < at.value,
  opens: i !== at.value && (i === 0 || (i === 1 ? planner.canOpen.pick : planner.canOpen.day)),
})))
const before = computed(() => (at.value > 0 && steps.value[at.value - 1]!.opens ? at.value - 1 : null))
const after = computed(() => (at.value < 2 && steps.value[at.value + 1]!.opens ? at.value + 1 : null))
const go = (i: number) => planner.goTo(GO[i]!)
/** Somebody in a trip who has a day of their own has a way back to it. */
const ownDay = computed(() => props.trip !== undefined && !props.noDay && (planner.day !== null || planner.picks.length > 0))
</script>

<template>
  <div class="ody-steps">
    <div v-if="trip !== undefined" class="ody-steps-trip">
      <button v-if="ownDay" type="button" class="ody-link" data-test="my-day" @click="emit('day')"><AppIcon name="back" small />My day</button>
      <span v-else class="ody-logo" aria-hidden="true" />
      <b>{{ trip }}</b>
    </div>
    <template v-else>
      <ol aria-label="Steps" data-test="steps">
        <li v-for="(step, i) in steps" :key="step.label">
          <component
            :is="step.opens ? 'button' : 'span'" :type="step.opens ? 'button' : undefined" class="ody-step"
            :class="{ 'is-now': step.now, 'is-done': step.done, 'is-open': step.opens }" :aria-current="step.now ? 'step' : undefined" :data-test="`step-${step.number}`"
            v-on="step.opens ? { click: () => go(i) } : {}"
          >
            <AppIcon v-if="step.done" name="check" small />
            <i v-else aria-hidden="true">{{ step.number }}</i>
            <span class="ody-sr">Step {{ step.number }}{{ step.done ? ', done' : '' }}: </span>{{ step.label }}
          </component>
        </li>
      </ol>
      <!-- With large text there is room for one of them. -->
      <div class="ody-steps-one">
        <button v-if="before !== null" type="button" :aria-label="`Back to ${LABELS[before]}`" @click="go(before)"><AppIcon name="back" /></button>
        <b aria-current="step">{{ at + 1 }} of 3: {{ LABELS[at] }}</b>
        <button v-if="after !== null" type="button" :aria-label="`On to ${LABELS[after]}`" @click="go(after)"><AppIcon name="forward" /></button>
      </div>
    </template>
    <button type="button" class="ody-menu" aria-haspopup="dialog" data-test="menu" @click="planner.openSheet('menu')">Menu</button>
  </div>
</template>

<style>
.ody-steps { flex: 1; min-width: 0; display: flex; align-items: stretch; container-type: inline-size; font-size: 0.84375rem; }
.ody-steps > ol { flex: 1; display: flex; min-width: 0; }
.ody-steps li { flex: 1 1 auto; display: flex; min-width: 0; }
.ody-steps li + li::before { content: ""; flex: none; align-self: center; width: 9px; height: 1px; background: rgba(145, 132, 217, 0.45); }
.ody-step {
  position: relative; flex: 1 1 auto; display: flex; align-items: center; justify-content: center; gap: 0.375rem; min-width: 0; min-height: 44px; padding: 0 0.3125rem;
  border-radius: 12px; color: var(--ody-muted); white-space: nowrap;
}
.ody-step > i {
  flex: none; display: grid; place-items: center; width: 1.25rem; height: 1.25rem; border-radius: 50%; box-shadow: inset 0 0 0 1.3px #595d6c;
  font-style: normal; font-weight: 600; font-size: 0.75rem;
}
.ody-step.is-done, .ody-step.is-open { color: var(--ody-text-2); }
.ody-step.is-done > svg { color: var(--ody-accent-400); }
button.ody-step:hover { background: rgba(145, 132, 217, 0.12); color: #fff; }
.ody-step.is-now { color: var(--ody-accent-300); font-weight: 500; }
.ody-step.is-now > i { box-shadow: inset 0 0 0 1.5px var(--ody-accent-300); }
.ody-menu {
  flex: none; min-width: 3.5rem; min-height: 44px; padding: 0 0.5rem; border-left: 1px solid var(--ody-hair); border-radius: 0 12px 12px 0; color: var(--ody-text-2);
  text-align: center;
}
.ody-menu:hover { color: #fff; }
.ody-steps-one { display: none; flex: 1; align-items: center; min-width: 0; }
.ody-steps-one > b { flex: 1; padding: 0.25rem 0.375rem; font-weight: 500; line-height: 1.2; color: var(--ody-accent-300); }
.ody-steps-one > button { flex: none; display: grid; place-items: center; width: 44px; min-height: 44px; border-radius: 12px; }
.ody-steps-trip { flex: 1; display: flex; align-items: center; gap: 0.5rem; min-width: 0; padding: 0 0.375rem; }
.ody-steps-trip > .ody-link { flex: none; }
.ody-steps-trip > .ody-logo { margin-left: 0.25rem; }
.ody-steps-trip > b { min-width: 0; font-weight: 500; line-height: 1.2; overflow-wrap: break-word; }
/* Large text: the name has a line of its own, under the way back and the menu. */
@container (max-width: 15rem) {
  .ody-steps-trip { flex-wrap: wrap; padding-bottom: 0.375rem; }
  .ody-steps-trip > b { flex: 1 0 100%; }
}
@container (max-width: 21.5rem) {
  .ody-step { gap: 0.25rem; padding: 0 0.125rem; font-size: 0.8125rem; }
  .ody-step > i { width: 1.125rem; height: 1.125rem; }
  .ody-steps li + li::before { width: 5px; }
  .ody-menu { min-width: 3rem; padding: 0 0.25rem; font-size: 0.8125rem; }
}
@container (max-width: 19rem) {
  .ody-steps > ol { display: none; }
  .ody-steps-one { display: flex; }
}
</style>
