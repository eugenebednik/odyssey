<script setup lang="ts">
// State A — location gate. Desktop: centred glass card. Mobile: bottom sheet under a slowly
// rotating "unknown position" ring.
const props = defineProps<{ modelValue: string; busy?: boolean; mobile?: boolean }>()
const emit = defineEmits<{ 'update:modelValue': [value: string]; submit: [text: string]; 'use-device': [] }>()

const DESKTOP_CHIPS = ['Lisbon · Alfama', 'Porto · Ribeira', 'Barcelona · Gràcia']
const MOBILE_CHIPS = ['Lisbon', 'Porto', 'Barcelona']

function submit() {
  const text = props.modelValue.trim()
  if (text) emit('submit', text)
}

function onInput(event: Event) {
  emit('update:modelValue', (event.target as HTMLInputElement).value)
}
</script>

<template>
  <div v-if="mobile" data-test="gate-mobile" style="position: absolute; inset: 0; display: flex; flex-direction: column; justify-content: flex-end">
    <div class="ody-unknown"><span /></div>
    <section class="ody-glass ody-fx" aria-labelledby="gate-title" style="border-radius: 28px 28px 0 0; padding: 24px 22px calc(34px + env(safe-area-inset-bottom)); position: relative">
      <div class="ody-hair" style="position: absolute; left: 0; right: 0; top: 0" />
      <div style="display: flex; align-items: center; gap: 10px; margin-bottom: 18px">
        <div class="ody-logo is-sm" />
        <span style="font-weight: 500; font-size: 16px">Odyssey</span>
        <span class="ody-mono" style="margin-left: auto; color: #e4c78a">● No GPS</span>
      </div>
      <h1 id="gate-title" style="font-weight: 500; font-size: 24px; letter-spacing: -0.02em; line-height: 1.15; margin: 0">Where are you?</h1>
      <p style="font-size: 13.5px; color: #9397ab; margin: 6px 0 16px; line-height: 1.5">
        I couldn’t get your location. Tell me where you are and I’ll plan around it.
      </p>
      <form style="position: relative" @submit.prevent="submit">
        <input
          class="ody-in" :value="modelValue" placeholder="City or neighbourhood" aria-label="Your location"
          autocomplete="off" enterkeyhint="go" maxlength="120" style="padding-right: 80px; min-height: 50px" @input="onInput"
        >
        <button type="submit" class="ody-glowbtn" :disabled="busy" style="position: absolute; right: 6px; top: 5px; padding: 8px 12px; min-height: 40px">Set</button>
      </form>
      <div style="display: flex; flex-wrap: wrap; gap: 6px; margin-top: 10px">
        <button v-for="chip in MOBILE_CHIPS" :key="chip" type="button" class="ody-chip2" :disabled="busy" style="min-height: 36px" @click="$emit('submit', chip)">{{ chip }}</button>
      </div>
      <button type="button" class="btn btn-secondary btn-block" data-test="use-device" style="min-height: 48px; margin-top: 16px; border-radius: 14px" @click="$emit('use-device')">
        Allow location access
      </button>
    </section>
  </div>

  <section
    v-else class="ody-glass ody-fx" data-test="gate-desktop" aria-labelledby="gate-title"
    style="position: absolute; left: 50%; top: 50%; translate: -50% -50%; width: min(520px, calc(100% - 40px)); border-radius: 20px; padding: 28px 30px 26px; overflow: hidden"
  >
    <div class="ody-hair" style="position: absolute; left: 0; right: 0; top: 0" />
    <div style="display: flex; align-items: center; gap: 10px; margin-bottom: 22px">
      <div class="ody-logo" />
      <span style="font-weight: 500; font-size: 17px">Odyssey</span>
      <span class="ody-mono" style="margin-left: auto; color: #e4c78a">● Location unavailable</span>
    </div>
    <h1 id="gate-title" style="font-weight: 500; font-size: 26px; letter-spacing: -0.02em; line-height: 1.15; margin: 0">Where are you right now?</h1>
    <p style="font-size: 14px; color: #9397ab; margin: 8px 0 20px; line-height: 1.5">
      Your device didn’t share a location. Tell me where you are and I’ll plan around what’s open there today. You can
      change it any time — device and VPN locations are often wrong.
    </p>
    <form style="position: relative" @submit.prevent="submit">
      <input
        class="ody-in" :value="modelValue" placeholder="City, neighbourhood or address" aria-label="Your location"
        autocomplete="off" maxlength="120" style="padding-right: 92px" @input="onInput"
      >
      <button type="submit" class="ody-glowbtn" :disabled="busy" style="position: absolute; right: 7px; top: 7px; padding: 8px 14px">Set →</button>
    </form>
    <div style="display: flex; flex-wrap: wrap; gap: 6px; margin-top: 12px">
      <button v-for="chip in DESKTOP_CHIPS" :key="chip" type="button" class="ody-chip2" :disabled="busy" @click="$emit('submit', chip)">{{ chip }}</button>
    </div>
    <div style="display: flex; align-items: center; gap: 12px; margin: 22px 0 14px">
      <span style="flex: 1; height: 1px; background: linear-gradient(to right, transparent, rgba(233, 233, 237, 0.16))" />
      <span class="ody-mono">or</span>
      <span style="flex: 1; height: 1px; background: linear-gradient(to left, transparent, rgba(233, 233, 237, 0.16))" />
    </div>
    <button type="button" class="btn btn-secondary btn-block" data-test="use-device" style="min-height: 44px; margin: 0; border-radius: 12px" @click="$emit('use-device')">
      Try my device location again
    </button>
    <div class="ody-mono" style="text-align: center; margin-top: 12px; letter-spacing: 0.06em; text-transform: none; font-size: 11px">
      On a VPN? Device location may point elsewhere — set it manually.
    </div>
  </section>
</template>
