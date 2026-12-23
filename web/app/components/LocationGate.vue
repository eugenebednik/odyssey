<script setup lang="ts">
import { computed, nextTick, onBeforeUnmount, onMounted, ref } from 'vue'
import type { LocationSource } from '~/lib/planner'

// One dialog, two modes.
//  · First run (no `current`): State A of the design — "Where are you right now?", amber
//    "Location unavailable", and no way out: the app cannot work without a place.
//  · Change (`current` given): opened from the location pill over a live screen. It states where you
//    are now, and can be dismissed (Cancel / Esc / scrim) without touching anything.
// Desktop: centred glass card. Mobile: bottom sheet.
const props = defineProps<{
  modelValue: string
  busy?: boolean
  mobile?: boolean
  current?: { name: string; source: LocationSource } | null
  copyright?: string
  /**
   * True while the About panel is open on top of this dialog. Two dialogs each pulling Tab
   * back into themselves left the key doing nothing at all; only the top one may hold focus.
   */
  covered?: boolean
}>()
const emit = defineEmits<{ 'update:modelValue': [value: string]; submit: [text: string]; 'use-device': []; cancel: []; about: [section: 'about' | 'privacy' | 'cookies' | 'legal'] }>()

const DESKTOP_CHIPS = ['Lisbon · Alfama', 'Porto · Ribeira', 'Barcelona · Gràcia']
const MOBILE_CHIPS = ['Lisbon', 'Porto', 'Barcelona']

const changing = computed(() => !!props.current)
const chips = computed(() => (props.mobile ? MOBILE_CHIPS : DESKTOP_CHIPS))
const dialog = ref<HTMLElement | null>(null)
const input = ref<HTMLInputElement | null>(null)

function submit() {
  const text = props.modelValue.trim()
  if (text) emit('submit', text)
}

function onInput(event: Event) {
  emit('update:modelValue', (event.target as HTMLInputElement).value)
}

const focusable = () =>
  Array.from(dialog.value?.querySelectorAll<HTMLElement>('input, button, a[href], [tabindex]:not([tabindex="-1"])') ?? []).filter(
    (el) => !el.hasAttribute('disabled'),
  )

/** Esc dismisses (change mode only); Tab cycles inside the dialog. */
function onKeydown(event: KeyboardEvent) {
  if (props.covered) return
  if (event.key === 'Escape' && changing.value) {
    event.preventDefault()
    event.stopPropagation()
    emit('cancel')
    return
  }
  if (event.key !== 'Tab') return
  const items = focusable()
  if (items.length === 0) return
  const first = items[0]!
  const last = items[items.length - 1]!
  const active = document.activeElement
  if (event.shiftKey && (active === first || !dialog.value?.contains(active))) {
    event.preventDefault()
    last.focus()
  } else if (!event.shiftKey && (active === last || !dialog.value?.contains(active))) {
    event.preventDefault()
    first.focus()
  }
}

onMounted(() => {
  document.addEventListener('keydown', onKeydown, true)
  void nextTick(() => input.value?.focus())
})
onBeforeUnmount(() => document.removeEventListener('keydown', onKeydown, true))
</script>

<template>
  <div class="ody-gate" :class="{ 'is-mobile-gate': mobile }" data-test="gate">
    <!-- Change mode: a light scrim — the live screen stays readable underneath, and a click on it cancels. -->
    <div v-if="changing" class="ody-scrim" data-test="scrim" @click="$emit('cancel')" />
    <div v-else-if="mobile" class="ody-unknown"><span /></div>

    <section
      ref="dialog" class="ody-glass ody-fx ody-gate-card" role="dialog" aria-modal="true" aria-labelledby="gate-title"
      :data-test="mobile ? 'gate-mobile' : 'gate-desktop'" :data-mode="changing ? 'change' : 'first-run'"
    >
      <div class="ody-hair" style="position: absolute; left: 0; right: 0; top: 0" />
      <div style="display: flex; align-items: center; gap: 10px" :style="{ marginBottom: mobile ? '18px' : '22px' }">
        <div class="ody-logo" :class="{ 'is-sm': mobile }" />
        <span style="font-weight: 500" :style="{ fontSize: mobile ? '16px' : '17px' }">Odyssey</span>
        <span v-if="changing" class="ody-mono" data-test="gate-tag" style="margin-left: auto; color: #9184d9">● Current location</span>
        <span v-else class="ody-mono" data-test="gate-tag" style="margin-left: auto; color: #e4c78a; white-space: nowrap">● Location unavailable</span>
      </div>

      <h1 id="gate-title" class="ody-gate-title">
        <template v-if="changing">Change where you are?</template>
        <template v-else>{{ mobile ? 'Where are you?' : 'Where are you right now?' }}</template>
      </h1>

      <template v-if="changing && current">
        <div class="ody-gate-current" data-test="gate-current">
          <span class="ody-pill-dot" />
          <span
            :class="{ 'is-edited': current.source === 'manual' }"
            style="font-size: 14px; font-weight: 500; min-width: 0; overflow: hidden; text-overflow: ellipsis; white-space: nowrap"
          >{{ current.name }}</span>
        </div>
        <p class="ody-gate-copy">Type a new place and I’ll plan around it instead. Nothing changes until you set one.</p>
      </template>
      <p v-else class="ody-gate-copy">
        <template v-if="mobile">I couldn’t get your location. Tell me where you are and I’ll plan around it.</template>
        <template v-else>
          Your device didn’t share a location. Tell me where you are and I’ll plan around what’s open there today. You can change it any
          time — device and VPN locations are often wrong.
        </template>
      </p>

      <form style="position: relative" @submit.prevent="submit">
        <input
          ref="input" class="ody-in" :value="modelValue" :placeholder="mobile ? 'City or neighbourhood' : 'City, neighbourhood or address'"
          aria-label="Your location" autocomplete="off" data-1p-ignore data-lpignore="true" data-form-type="other" enterkeyhint="go" maxlength="120" :style="{ paddingRight: mobile ? '80px' : '92px', minHeight: mobile ? '50px' : undefined }"
          @input="onInput"
        >
        <button
          type="submit" class="ody-glowbtn" :disabled="busy"
          :style="mobile ? { position: 'absolute', right: '6px', top: '5px', padding: '8px 12px', minHeight: '40px' } : { position: 'absolute', right: '7px', top: '7px', padding: '8px 14px' }"
        >
          {{ mobile ? 'Set' : 'Set →' }}
        </button>
      </form>
      <div style="display: flex; flex-wrap: wrap; gap: 6px" :style="{ marginTop: mobile ? '10px' : '12px' }">
        <button v-for="chip in chips" :key="chip" type="button" class="ody-chip2" :disabled="busy" :style="mobile ? { minHeight: '36px' } : undefined" @click="$emit('submit', chip)">{{ chip }}</button>
      </div>

      <div v-if="!mobile" style="display: flex; align-items: center; gap: 12px; margin: 22px 0 14px">
        <span style="flex: 1; height: 1px; background: linear-gradient(to right, transparent, rgba(233, 233, 237, 0.16))" />
        <span class="ody-mono">or</span>
        <span style="flex: 1; height: 1px; background: linear-gradient(to left, transparent, rgba(233, 233, 237, 0.16))" />
      </div>
      <div style="display: flex; gap: 8px" :style="{ marginTop: mobile ? '16px' : 0 }">
        <button
          type="button" class="btn btn-secondary" data-test="use-device" style="flex: 1; margin: 0"
          :style="mobile ? { minHeight: '48px', borderRadius: '14px' } : { minHeight: '44px', borderRadius: '12px' }" @click="$emit('use-device')"
        >
          <template v-if="changing">Use my device location</template>
          <template v-else>{{ mobile ? 'Allow location access' : 'Try my device location again' }}</template>
        </button>
        <button
          v-if="changing" type="button" class="btn btn-ghost" data-test="gate-cancel" style="padding-inline: 14px"
          :style="{ minHeight: mobile ? '48px' : '44px' }" @click="$emit('cancel')"
        >
          Cancel
        </button>
      </div>
      <div v-if="!mobile" class="ody-mono" style="text-align: center; margin-top: 12px; letter-spacing: 0.06em; text-transform: none; font-size: 11px; color: #9397ab">
        On a VPN? Device location may point elsewhere — set it manually.
      </div>
      <!-- Reachable before a location exists too: nobody should have to hand over their
           whereabouts to read the terms they are agreeing to. -->
      <AboutRow
        :copyright="props.copyright ?? ''" :style="{ marginTop: mobile ? '18px' : '14px', justifyContent: 'center' }"
        @open="section => emit('about', section)"
      />
    </section>
  </div>
</template>
